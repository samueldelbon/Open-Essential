package com.craft.capturespace.ai

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import com.craft.capturespace.App
import com.craft.capturespace.data.CloudPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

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
    private const val MAX_TOKENS = 1024
    private const val JPEG_QUALITY = 85

    private val prefs: CloudPrefs get() = App.instance.cloud

    /** True when at least one provider has an API key and the cloud is not set to local only. */
    val configured: Boolean get() = prefs.candidates().isNotEmpty()

    /** Text in, text out, or null when every provider fails (or none is configured). */
    fun summariseText(systemPrompt: String, userPrompt: String): String? =
        request(systemPrompt, userPrompt, READ_TIMEOUT_MS)

    /**
     * A tiny round-trip to the configured providers, to check the keys and network from Settings.
     * Returns the resulting [CloudPrefs.lastStatus] so the screen can show it.
     */
    fun testConnection(): String {
        if (prefs.candidates().isEmpty()) {
            prefs.lastStatus = "Sin proveedores configurados (solo local)"
            return prefs.lastStatus
        }
        prefs.lastStatus = "Probando…"
        request("Responde solo con la palabra OK.", "Responde solo con la palabra OK.", READ_TIMEOUT_MS)
        if (prefs.lastStatus == "Probando…") prefs.lastStatus = "Error: sin respuesta"
        return prefs.lastStatus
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
        val body = JSONObject().apply {
            put("model", prefs.model(p))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
            put("temperature", 0.2)
            put("max_tokens", MAX_TOKENS)
            put("stream", false)
        }.toString().toByteArray(Charsets.UTF_8)

        val c = URL(p.endpoint).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = CONNECT_TIMEOUT_MS
            c.readTimeout = readTimeoutMs
            c.doOutput = true
            c.useCaches = false
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Authorization", "Bearer ${prefs.key(p)}")
            if (p.id == CloudPrefs.OPENROUTER.id) c.setRequestProperty("X-Title", "Open Essential")
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }

            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = text.replace(Regex("\\s+"), " ").trim().take(160)
                prefs.lastStatus = "Error ${p.label} HTTP $code" + (if (detail.isNotBlank()) ": $detail" else "")
                Log.w(TAG, "${p.id} HTTP $code")
                return null
            }
            val reply = parseReply(text)
            if (reply.isNullOrBlank()) {
                prefs.lastStatus = "Error ${p.label}: respuesta vacía"
                return null
            }
            return reply
        } finally {
            c.disconnect()
        }
    }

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
