package com.craft.capturespace.ai

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import com.craft.capturespace.App
import com.craft.capturespace.data.CloudPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Cloud AI over the OpenAI-compatible `/chat/completions` API (Gemini, Groq, OpenRouter).
 *
 * Every call tries the preferred provider first and then the other configured providers.
 * Any failure (HTTP error, timeout, no network, malformed reply) returns null, so the caller
 * can fall back to the on-device engine in [LocalAi].
 */
object CloudAi {
    private const val TAG = "OE-cloud"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 90_000
    private const val IMAGE_READ_TIMEOUT_MS = 120_000
    /** How long the settings screen waits for each provider when testing the connection. */
    private const val TEST_TIMEOUT_MS = 15_000
    /**
     * Output budget for every cloud reply. 1024 tokens is enough for the complete Spanish JSON
     * notes (title, summary, details, tasks and events) so a reply is never cut mid-object.
     */
    private const val MAX_TOKENS = 1024
    private const val JPEG_QUALITY = 85

    private val prefs: CloudPrefs get() = App.instance.cloud

    /** True when at least one provider has an API key and the cloud is not set to local only. */
    val configured: Boolean get() = prefs.candidates().isNotEmpty()

    /** Text in, text out, or null when every provider fails (or none is configured). */
    fun summariseText(systemPrompt: String, userPrompt: String): String? =
        request(systemPrompt, userPrompt, READ_TIMEOUT_MS)

    /**
     * Checks every provider at the same time and stores a per-provider status in [CloudPrefs].
     * Each check is limited to [TEST_TIMEOUT_MS]. With no key it stores "Sin API cargada";
     * otherwise "Conectado" or "Desconectado (...)". Returns the closing line for the screen.
     */
    suspend fun testAllConnections(): String {
        CloudPrefs.PROVIDERS.forEach { prefs.setStatus(it, "Probando...") }
        prefs.lastStatus = "Probando..."
        coroutineScope {
            CloudPrefs.PROVIDERS.map { p ->
                async(Dispatchers.IO) {
                    val status = withTimeoutOrNull(TEST_TIMEOUT_MS.toLong()) { probe(p) }
                        ?: "Desconectado (tiempo de espera agotado)"
                    prefs.setStatus(p, status)
                }
            }.awaitAll()
        }
        val done = "Comprobación completada (" +
            LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + ")"
        prefs.lastStatus = done
        return done
    }

    private fun probe(p: CloudPrefs.Provider): String {
        if (!prefs.hasKey(p)) return "Sin API cargada"
        return try {
            // The probe uses the same POST and the same exact endpoint as a real analysis.
            val reply = post(
                p,
                "Responde solo con la palabra OK.",
                "Responde solo con la palabra OK.",
                TEST_TIMEOUT_MS,
                TEST_TIMEOUT_MS,
            )
            when {
                reply.code !in 200..299 -> {
                    // A 404 from Groq usually means a wrong base URL: show what the API answered.
                    val detail = if (p.id == CloudPrefs.GROQ.id && reply.code == 404) {
                        reply.body.replace(Regex("\\s+"), " ").trim().take(120)
                    } else ""
                    "Desconectado (HTTP ${reply.code}" + (if (detail.isNotBlank()) ": $detail" else "") + ")"
                }
                parseReply(reply.body).isNullOrBlank() -> "Desconectado (respuesta vacía)"
                else -> "Conectado"
            }
        } catch (e: Exception) {
            "Desconectado (${errorBrief(e)})"
        }
    }

    /** Reads a picture given as RGB bytes; the image is sent inline as a Base64 JPEG. */
    fun analyseImage(
        systemPrompt: String,
        userPrompt: String,
        rgbBytes: ByteArray,
        width: Int,
        height: Int,
    ): String? {
        if (width <= 0 || height <= 0 || rgbBytes.size < width * height * 3) return null
        val url = jpegDataUrl(rgbBytes, width, height) ?: return null
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", userPrompt))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
        return request(systemPrompt, content, IMAGE_READ_TIMEOUT_MS)
    }

    private fun request(systemPrompt: String, userContent: Any, readTimeoutMs: Int): String? {
        for (p in prefs.candidates()) {
            val out = try {
                call(p, systemPrompt, userContent, readTimeoutMs)
            } catch (e: Exception) {
                Log.w(TAG, "${p.id} unavailable: ${e.javaClass.simpleName}")
                prefs.lastStatus = "Error ${p.label}: ${e.javaClass.simpleName}" +
                    (e.message?.takeIf { it.isNotBlank() }?.let { ": " + it.take(120) } ?: "")
                null
            }
            if (!out.isNullOrBlank()) {
                prefs.lastStatus = "OK (${p.label})"
                return out.trim()
            }
        }
        return null
    }

    private fun call(
        p: CloudPrefs.Provider,
        systemPrompt: String,
        userContent: Any,
        readTimeoutMs: Int,
    ): String? {
        val reply = post(p, systemPrompt, userContent, readTimeoutMs)
        if (reply.code !in 200..299) {
            val detail = reply.body.replace(Regex("\\s+"), " ").trim().take(160)
            prefs.lastStatus = "Error ${p.label} HTTP ${reply.code}" + (if (detail.isNotBlank()) ": $detail" else "")
            Log.w(TAG, "${p.id} HTTP ${reply.code}")
            return null
        }
        val out = parseReply(reply.body)
        if (out.isNullOrBlank()) {
            prefs.lastStatus = "Error ${p.label}: respuesta vacía"
            return null
        }
        return out
    }

    private data class HttpReply(val code: Int, val body: String)

    private fun post(
        p: CloudPrefs.Provider,
        systemPrompt: String,
        userContent: Any,
        readTimeoutMs: Int,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    ): HttpReply {
        val body = JSONObject().apply {
            put("model", prefs.model(p).trim())
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
            put("temperature", 0.2)
            // Groq deprecated max_tokens in favour of max_completion_tokens; Gemini and OpenRouter
            // still take max_tokens. Either way the full-reply budget is the same.
            if (p.id == CloudPrefs.GROQ.id) put("max_completion_tokens", MAX_TOKENS)
            else put("max_tokens", MAX_TOKENS)
            put("stream", false)
        }.toString().toByteArray(Charsets.UTF_8)

        // The endpoints in CloudPrefs are literal chat-completions URLs (no duplicated slashes).
        val c = URL(p.endpoint.trim()).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = readTimeoutMs
            c.doOutput = true
            c.useCaches = false
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Authorization", "Bearer ${prefs.key(p).trim()}")
            if (p.id == CloudPrefs.OPENROUTER.id) c.setRequestProperty("X-Title", "Open Essential")
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }

            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return HttpReply(code, text)
        } finally {
            c.disconnect()
        }
    }

    /** A short human-readable reason for a failed round-trip. */
    private fun errorBrief(e: Exception): String =
        e.message?.replace(Regex("\\s+"), " ")?.trim()?.take(60)?.takeIf { it.isNotBlank() }
            ?: e.javaClass.simpleName

    /** Extracts `choices[0].message.content` from an OpenAI-compatible reply. */
    private fun parseReply(json: String): String? = try {
        val content = JSONObject(json).optJSONArray("choices")
            ?.optJSONObject(0)?.optJSONObject("message")?.opt("content")
        when (content) {
            is String -> content.takeIf { it.isNotBlank() }
            is JSONArray -> (0 until content.length()).mapNotNull { i ->
                content.optJSONObject(i)?.optString("text")?.takeIf { it.isNotBlank() }
            }.joinToString("\n").takeIf { it.isNotBlank() }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun jpegDataUrl(rgb: ByteArray, width: Int, height: Int): String? = try {
        val pixels = IntArray(width * height)
        var i = 0
        for (at in pixels.indices) {
            val r = rgb[i].toInt() and 0xFF
            val g = rgb[i + 1].toInt() and 0xFF
            val b = rgb[i + 2].toInt() and 0xFF
            pixels[at] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            i += 3
        }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        bitmap.recycle()
        "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: Exception) {
        null
    }
}
