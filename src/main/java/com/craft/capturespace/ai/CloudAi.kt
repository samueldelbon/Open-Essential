package com.craft.capturespace.ai

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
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
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Cloud AI over the OpenAI-compatible `/chat/completions` API (Gemini, Groq, OpenRouter), plus
 * Groq's Whisper transcription endpoint for recordings.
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
    private const val TRANSCRIBE_READ_TIMEOUT_MS = 180_000
    /** How long the settings screen waits for each provider when testing the connection. */
    private const val TEST_TIMEOUT_MS = 15_000
    private const val GROQ_TRANSCRIPTION_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
    private const val GROQ_TRANSCRIPTION_MODEL = "whisper-large-v3-turbo"
    /** Audio container extensions Groq's transcription endpoint accepts directly. */
    private val GROQ_AUDIO_EXTENSIONS = setOf("flac", "mp3", "mp4", "mpeg", "mpga", "m4a", "ogg", "wav", "webm")
    /**
     * Output budget for every cloud reply. Voice transcripts can be long and the complete Spanish
     * JSON notes (title, summary, details, key points, tasks/reminders and events) need more room:
     * 2048 tokens keeps a reply from being cut mid-object.
     */
    private const val MAX_TOKENS = 2048
    /**
     * Pictures carry a long timetable or roster: ask for the full reply budget so the JSON object
     * (tasks/reminders/events included) is not cut before the closing brace.
     */
    private const val IMAGE_MAX_TOKENS = 2048
    private const val JPEG_QUALITY = 85

    private val prefs: CloudPrefs get() = App.instance.cloud

    /**
     * True when the last cloud call on this thread failed for a retryable reason
     * (HTTP 429/503, timeout or network error). Thread-local so two concurrent analyses
     * can't overwrite each other's failure classification.
     */
    private val retryableFailure = ThreadLocal<Boolean>()
    var lastRetryableFailure: Boolean
        get() = retryableFailure.get() ?: false
        private set(value) { retryableFailure.set(value) }

    private fun retryableStatus(code: Int): Boolean = code == 429 || code == 503 || code == 408 || code == 504

    private fun isRetryableException(e: Exception): Boolean =
        e is java.io.IOException || e is java.util.concurrent.TimeoutException ||
            (e is java.net.SocketTimeoutException || e.cause is java.io.IOException || e.cause is java.net.SocketTimeoutException)

    /** True when at least one provider has an API key and the cloud is not set to local only. */
    val configured: Boolean get() = prefs.candidates().isNotEmpty()

    /**
     * True when recordings should be transcribed by Groq instead of the on-device speech model.
     * The person must have pasted a Groq key and not chosen "Solo Local".
     */
    val canTranscribe: Boolean
        get() = prefs.provider != CloudPrefs.LOCAL && prefs.hasKey(CloudPrefs.GROQ)

    /** Text in, text out, or null when every provider fails (or none is configured). */
    fun summariseText(systemPrompt: String, userPrompt: String, json: Boolean = true): String? =
        request(systemPrompt, userPrompt, READ_TIMEOUT_MS, json = json)

    /** True when the person explicitly asks to schedule/save/remember something. */
    fun hasExplicitCreateIntent(text: String): Boolean = TaskFinder.hasExplicitCommand(text)

    /**
     * Reconciles the cloud reply with the person's own words. Models sometimes return
     * "autoCreate": false even for an explicit command ("agéndalo", "guarda un evento",
     * "pon un recordatorio", "avísame") and then Pipeline would keep the item only as a
     * suggestion. When the source text explicitly commands the item, force autoCreate = true
     * so Pipeline inserts the clean item (and, for an event/cita, syncs it as an event).
     */
    fun applyExplicitAutoCreate(o: JSONObject, sourceText: String) {
        if (sourceText.isBlank() || !hasExplicitCreateIntent(sourceText)) return
        for (key in listOf("tasks", "reminders", "events")) {
            val array = o.optJSONArray(key) ?: continue
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val rawTitle = item.optString("title")
                val title = TaskFinder.cleanCommandTitle(NotesCleaner.text(rawTitle)).ifBlank { rawTitle }
                if (title.isNotBlank() && TaskFinder.isExplicitFor(sourceText, title)) {
                    item.put("autoCreate", true)
                }
            }
        }
    }

    /**
     * Speech to text through Groq's Whisper endpoint. Returns null when there is no Groq key or
     * the request fails; the caller decides whether to use the local speech model as a fallback.
     * [language] is a whisper code ("es", "en"...) or "auto".
     */
    fun transcribeAudio(path: String, language: String = "es"): LocalAi.Transcript? {
        if (!canTranscribe) return null
        lastRetryableFailure = false
        val source = File(path)
        if (!source.isFile || source.length() == 0L) {
            prefs.lastStatus = "Error Groq: el archivo de audio no existe o está vacío"
            return null
        }
        var temporary: File? = null
        return try {
            // Android records AAC ADTS (.aac), which Groq doesn't list; shared audio is often
            // stored with a generic extension. Remux AAC into an MP4 container (same compressed
            // audio, no local AI model), or decode other formats to 16 kHz mono WAV.
            val upload = if (source.extension.lowercase(Locale.ROOT) in GROQ_AUDIO_EXTENSIONS) {
                source
            } else {
                (remuxToM4a(source) ?: toWav(source))?.also { temporary = it } ?: run {
                    prefs.lastStatus = "Error Groq: no se pudo preparar el audio"
                    return null
                }
            }
            val reply = postTranscription(upload, language)
            if (reply.code !in 200..299) {
                if (retryableStatus(reply.code)) lastRetryableFailure = true
                val detail = reply.body.replace(Regex("\\s+"), " ").trim().take(160)
                prefs.lastStatus = "Error Groq HTTP ${reply.code}" + (if (detail.isNotBlank()) ": $detail" else "")
                Log.w(TAG, "groq transcription HTTP ${reply.code}")
                return null
            }
            val text = try {
                JSONObject(reply.body).optString("text").trim()
            } catch (_: Exception) {
                ""
            }
            if (text.isBlank()) {
                prefs.lastStatus = "Error Groq: respuesta vacía"
                return null
            }
            lastRetryableFailure = false
            prefs.lastStatus = "OK (Groq · transcripción)"
            LocalAi.Transcript(language, text)
        } catch (e: OutOfMemoryError) {
            prefs.lastStatus = "Error Groq: falta de memoria para preparar el audio"
            Log.w(TAG, "groq transcription: out of memory")
            null
        } catch (e: Exception) {
            if (isRetryableException(e)) lastRetryableFailure = true
            Log.w(TAG, "groq transcription unavailable: ${e.javaClass.simpleName}")
            prefs.lastStatus = "Error Groq: ${errorBrief(e)}"
            null
        } finally {
            temporary?.delete()
        }
    }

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
                    val reason = when (reply.code) {
                        429 -> "429: Límite de cuota alcanzado"
                        503 -> "503: Servidor ocupado, reintenta"
                        else -> {
                            // A 404 from Groq usually means a wrong base URL: show what the API answered.
                            val detail = if (p.id == CloudPrefs.GROQ.id && reply.code == 404) {
                                reply.body.replace(Regex("\\s+"), " ").trim().take(120)
                            } else ""
                            "HTTP ${reply.code}" + (if (detail.isNotBlank()) ": $detail" else "")
                        }
                    }
                    "Desconectado ($reason)"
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
        return request(
            systemPrompt,
            content,
            IMAGE_READ_TIMEOUT_MS,
            json = false,
            maxTokens = IMAGE_MAX_TOKENS,
        )
    }

    private fun request(
        systemPrompt: String,
        userContent: Any,
        readTimeoutMs: Int,
        json: Boolean = false,
        maxTokens: Int = MAX_TOKENS,
    ): String? {
        lastRetryableFailure = false
        for (p in prefs.candidates()) {
            val out = try {
                call(p, systemPrompt, userContent, readTimeoutMs, json, maxTokens)
            } catch (e: Exception) {
                if (isRetryableException(e)) lastRetryableFailure = true
                Log.w(TAG, "${p.id} unavailable: ${e.javaClass.simpleName}")
                prefs.lastStatus = "Error ${p.label}: ${e.javaClass.simpleName}" +
                    (e.message?.takeIf { it.isNotBlank() }?.let { ": " + it.take(120) } ?: "")
                null
            }
            if (!out.isNullOrBlank()) {
                lastRetryableFailure = false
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
        json: Boolean,
        maxTokens: Int,
    ): String? {
        val reply = post(p, systemPrompt, userContent, readTimeoutMs, json = json, maxTokens = maxTokens)
        if (reply.code !in 200..299) {
            if (retryableStatus(reply.code)) lastRetryableFailure = true
            val reason = when (reply.code) {
                429 -> "429: Límite de cuota alcanzado"
                503 -> "503: Servidor ocupado, reintenta"
                else -> null
            }
            if (reason != null) {
                prefs.lastStatus = "Error ${p.label}: $reason"
            } else {
                val detail = reply.body.replace(Regex("\\s+"), " ").trim().take(160)
                prefs.lastStatus = "Error ${p.label} HTTP ${reply.code}" + (if (detail.isNotBlank()) ": $detail" else "")
            }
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
        json: Boolean = false,
        maxTokens: Int = MAX_TOKENS,
    ): HttpReply {
        val body = JSONObject().apply {
            put("model", prefs.model(p).trim())
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
            put("temperature", 0.2)
            // Groq deprecated max_tokens in favour of max_completion_tokens; Gemini and OpenRouter
            // still take max_tokens (Gemini maps its native maxOutputTokens to this field). Either
            // way the reply budget is the same, and pictures use their own full-size budget.
            if (p.id == CloudPrefs.GROQ.id) put("max_completion_tokens", maxTokens)
            else put("max_tokens", maxTokens)
            // The notes pipeline needs one JSON object. Asking the provider to enforce it (in
            // addition to the prompt's schema) stops markdown fences and prose before/after it.
            if (json) put("response_format", JSONObject().put("type", "json_object"))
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

    /** POSTs one audio file as multipart/form-data to Groq's Whisper endpoint. */
    private fun postTranscription(file: File, language: String): HttpReply {
        val boundary = "----OpenEssential" + System.nanoTime().toString(16)
        val modelPart = fieldBytes(boundary, "model", GROQ_TRANSCRIPTION_MODEL)
        val languagePart = fieldBytes(boundary, "language", language)
        val fileHeader = ("--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"file\"; filename=\"${file.name}\"\r\n" +
            "Content-Type: ${audioMime(file.name)}\r\n\r\n").toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val length = modelPart.size.toLong() + languagePart.size + fileHeader.size + file.length() + tail.size

        val c = URL(GROQ_TRANSCRIPTION_URL).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = CONNECT_TIMEOUT_MS
            c.readTimeout = TRANSCRIBE_READ_TIMEOUT_MS
            c.doOutput = true
            c.useCaches = false
            c.setRequestProperty("Authorization", "Bearer ${prefs.key(CloudPrefs.GROQ).trim()}")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.setFixedLengthStreamingMode(length)
            c.outputStream.buffered().use { out ->
                out.write(modelPart)
                out.write(languagePart)
                out.write(fileHeader)
                file.inputStream().use { it.copyTo(out) }
                out.write(tail)
            }

            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return HttpReply(code, text)
        } finally {
            c.disconnect()
        }
    }

    private fun fieldBytes(boundary: String, name: String, value: String): ByteArray =
        ("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
            .toByteArray(Charsets.UTF_8)

    /** Puts an AAC audio track into an MP4 container without re-encoding it. Null when not AAC. */
    private fun remuxToM4a(source: File): File? {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        var out: File? = null
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
            } ?: return null
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            out = File.createTempFile("groq-", ".m4a", App.instance.cacheDir)
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrack = muxer.addTrack(format)
            muxer.start()
            started = true
            val buffer = ByteBuffer.allocateDirect(1 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                info.set(0, size, extractor.sampleTime.coerceAtLeast(0L), flags)
                muxer.writeSampleData(outTrack, buffer, info)
                extractor.advance()
            }
            return out
        } catch (_: Exception) {
            out?.delete()
            return null
        } finally {
            if (started) try { muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }

    /** Converts any audio Android can decode to a 16 kHz mono 16-bit WAV file for Groq. */
    private fun toWav(source: File): File? {
        val pcm = AudioDecode.to16kMono(source.path)
        if (pcm.isEmpty()) return null
        val out = File.createTempFile("groq-", ".wav", App.instance.cacheDir)
        try {
            BufferedOutputStream(FileOutputStream(out)).use { o ->
                val dataBytes = pcm.size * 2
                fun le16(v: Int) {
                    o.write(v and 0xFF)
                    o.write((v ushr 8) and 0xFF)
                }
                fun le32(v: Int) {
                    le16(v and 0xFFFF)
                    le16((v ushr 16) and 0xFFFF)
                }
                o.write("RIFF".toByteArray(Charsets.US_ASCII)); le32(36 + dataBytes)
                o.write("WAVE".toByteArray(Charsets.US_ASCII))
                o.write("fmt ".toByteArray(Charsets.US_ASCII)); le32(16)
                le16(1) // PCM
                le16(1) // mono
                le32(AudioDecode.RATE)
                le32(AudioDecode.RATE * 2)
                le16(2) // block align
                le16(16) // bits per sample
                o.write("data".toByteArray(Charsets.US_ASCII)); le32(dataBytes)
                for (s in pcm) le16((s.coerceIn(-1f, 1f) * 32767f).toInt())
            }
            return out
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
    }

    private fun audioMime(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "wav" -> "audio/wav"
        "mp3", "mpeg", "mpga" -> "audio/mpeg"
        "mp4", "m4a" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        "webm" -> "audio/webm"
        else -> "application/octet-stream"
    }

    /** A short human-readable reason for a failed round-trip. */
    private fun errorBrief(e: Exception): String =
        e.message?.replace(Regex("\\s+"), " ")?.trim()?.take(60)?.takeIf { it.isNotBlank() }
            ?: e.javaClass.simpleName

    private val THINK_BLOCK = Regex("""(?is)<(?:think|thought)>[\s\S]*?(?:</(?:think|thought)>|$)""")

    /** Extracts `choices[0].message.content` from an OpenAI-compatible reply. */
    private fun parseReply(json: String): String? = try {
        val content = JSONObject(json).optJSONArray("choices")
            ?.optJSONObject(0)?.optJSONObject("message")?.opt("content")
        val raw = when (content) {
            is String -> content
            is JSONArray -> (0 until content.length()).mapNotNull { i ->
                content.optJSONObject(i)?.optString("text")?.takeIf { it.isNotBlank() }
            }.joinToString("\n")
            else -> null
        }
        raw?.replace(THINK_BLOCK, "")?.trim()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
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
