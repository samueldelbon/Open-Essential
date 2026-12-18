package com.craft.capturespace.ai

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Base64
import com.craft.capturespace.App
import com.craft.capturespace.data.CalendarSync
import com.craft.capturespace.data.Card
import com.craft.capturespace.data.Detail
import com.craft.capturespace.data.Json
import com.craft.capturespace.data.Meta
import com.craft.capturespace.data.Notices
import com.craft.capturespace.data.Notifications
import com.craft.capturespace.data.Reminders
import com.craft.capturespace.data.Status
import com.craft.capturespace.data.Suggestion
import com.craft.capturespace.data.TYPE_IMAGE
import com.craft.capturespace.data.TYPE_NOTE
import com.craft.capturespace.data.TYPE_VOICE
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Values the pipeline works with; see MECHANICS.md for where each comes from. */
object Limits {
    const val MIN_AUDIO_MS = 2_000L          // "Audio is too short to generate summary"
    const val MAX_AUDIO_BYTES = 18L * 1024 * 1024 // inline request limit of the AI service
    const val IMAGE_MAX_PX = 1600
    const val RELATED_MIN = 0.62f
    const val SUGGEST_ADD_MIN = 0.72f
    const val SUGGEST_CREATE_MIN = 0.72f
    const val SUGGEST_CREATE_COUNT = 2
    const val SEARCH_MIN = 0.50f
    const val SMART_COLLECTION_MIN = 0.55f
    /** Length of a key moment after its mark (original: Flip2RecordEngine.getTranscriptsAtKeyTimestamps). */
    const val KEY_MOMENT_WINDOW_MS = 30_000L
}

/**
 * Key-moment ranges from the marks, by the original's rule: a range runs from a mark to
 * min(mark + 30 s, duration); a later mark at or before the current end extends it, otherwise
 * a new range starts.
 */
fun keyMomentWindows(marks: List<Long>, durationMs: Long): List<Pair<Long, Long>> {
    val end = { k: Long -> if (durationMs > 0) minOf(k + Limits.KEY_MOMENT_WINDOW_MS, durationMs) else k + Limits.KEY_MOMENT_WINDOW_MS }
    val out = ArrayList<Pair<Long, Long>>()
    var start = -1L; var stop = -1L
    for (k in marks.sorted()) {
        if (start < 0) { start = k; stop = end(k) }
        else if (k <= stop) stop = end(k)
        else { out.add(start to stop); start = k; stop = end(k) }
    }
    if (start >= 0) out.add(start to stop)
    return out
}

/**
 * Capture → understand → organise, the same flow the original runs on its server:
 * a capture is saved at once, analysed in the background into a title, summary, tags,
 * key details, tasks and events (voice: transcript, main topics, action items and key
 * moments), indexed for meaning-based search, and offered to a matching collection.
 */
object Pipeline {
    private val running = mutableSetOf<Long>()
    /** Cards asked to be analysed again while an analysis of them was running: run once more after it. */
    private val again = mutableSetOf<Long>()
    /** Bumped on every request to analyse a card again; a result from an older request is not saved. */
    private val revision = java.util.concurrent.ConcurrentHashMap<Long, Int>()
    /** True when the notes saved for the current analysis came from CloudAi (not a local rule/model). */
    private val cloudReplyUsed = ThreadLocal<Boolean>()

    fun enqueue(ctx: Context, id: Long) {
        AnalysisRetry.cancel(ctx.applicationContext, id)
        App.instance.scope.launch { process(ctx.applicationContext, id) }
    }

    /**
     * Analyse a card again (after a rename, a note edit or "Analyse again"). A card that already has
     * notes keeps showing them as "Updating…"; several requests within [delayMs] become one run, and
     * a request made while a run is going starts one more run after it (that run's result is dropped).
     */
    fun reanalyse(ctx: Context, id: Long, delayMs: Long = 0) {
        val app = App.instance
        AnalysisRetry.cancel(ctx.applicationContext, id)
        val rev = revision.merge(id, 1, Int::plus)!!
        app.scope.launch {
            if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
            if (revision[id] != rev) return@launch
            val c = app.repo.card(id) ?: return@launch
            val hasNotes = c.status in setOf(Status.DONE, Status.UPDATING) && (c.summary.isNotBlank() || c.details.isNotEmpty() || c.title.isNotBlank())
            app.repo.setStatus(id, if (hasNotes) Status.UPDATING else Status.PENDING)
            val busy = synchronized(running) { (id in running).also { if (it) again.add(id) } }
            if (!busy) process(ctx.applicationContext, id)
        }
    }

    suspend fun resumePending(ctx: Context) {
        val repo = App.instance.repo
        repo.cardsWithStatus(Status.PENDING, Status.PROCESSING, Status.UPDATING, Status.OFFLINE).forEach { process(ctx, it.id) }
        if (LocalAi.ready || CloudAi.configured || CloudAi.canTranscribe) repo.cardsWithStatus(Status.NO_KEY).forEach { process(ctx, it.id) }
    }

    suspend fun process(ctx: Context, id: Long) = process(ctx, id, allowRetrySchedule = true)

    /** Entry point for the WorkManager retry worker: the worker itself owns the backoff retry. */
    internal fun processFromWorker(ctx: Context, id: Long) {
        runBlocking { process(ctx, id, allowRetrySchedule = false) }
    }

    private suspend fun process(ctx: Context, id: Long, allowRetrySchedule: Boolean) {
        synchronized(running) { if (!running.add(id)) return }
        try {
            do {
                synchronized(running) { again.remove(id) }
                run(ctx, id, allowRetrySchedule)
            } while (synchronized(running) { again.remove(id) })
        } finally {
            synchronized(running) { running.remove(id); again.remove(id) }
        }
    }

    private val runMutex = Mutex()

    private suspend fun run(ctx: Context, id: Long, allowRetrySchedule: Boolean = true) {
        runMutex.withLock { runLocked(ctx, id, allowRetrySchedule) }
    }

    private fun runLocked(ctx: Context, id: Long, allowRetrySchedule: Boolean = true) {
        val app = App.instance
        val repo = app.repo
        val card = repo.card(id) ?: return
        if (card.deletedAt != null) return
        val rev = revision[id]
        // A card with notes is updated in place: its old notes stay until the new ones are saved.
        val retrying = card.status == Status.RETRYING
        val hadNotes = card.summary.isNotBlank() || card.details.isNotEmpty() || card.title.isNotBlank()
        val updating = card.status == Status.UPDATING || (retrying && hadNotes)
        // Waits as "Not analysed" (with the reason) until the engine and its models are on the phone.
        if (!LocalAi.ready && !CloudAi.configured && !CloudAi.canTranscribe) {
            if (updating) repo.setStatus(id, Status.DONE, "Couldn't update: " + LocalAi.statusLine)
            else repo.setStatus(id, Status.NO_KEY, LocalAi.statusLine)
            return
        }
        // A retrying card keeps its amber state (and the worker's backoff) while it is tried again.
        if (!updating && !retrying) repo.setStatus(id, Status.PROCESSING)
        // A time limit for one analysis, so a capture never stays "Analysing" for ever.
        val limitMs = when (card.type) { TYPE_VOICE -> 25 * 60_000L; TYPE_IMAGE -> 6 * 60_000L; else -> 12 * 60_000L }
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        current = id
        val dog = app.scope.launch { kotlinx.coroutines.delay(limitMs); timedOut.set(true); LocalAi.cancel() }
        val fail: (String, Boolean, Boolean) -> Unit = { raw, offline, retryable ->
            val wasStopped = synchronized(stopped) { stopped.remove(id) }
            val wasTimedOut = timedOut.get()
            val msg = when {
                wasStopped -> "Stopped. Tap Retry to analyse it."
                wasTimedOut -> "Stopped: the analysis took longer than ${limitMs / 60_000} minutes. Tap Retry to try again, or close other apps first."
                else -> raw
            }
            val canRetry = retryable && !wasStopped && !wasTimedOut
            when {
                revision[id] != rev -> {} // a newer request will run next
                canRetry -> {
                    repo.setStatus(id, Status.RETRYING, msg)
                    if (allowRetrySchedule) AnalysisRetry.schedule(ctx, id)
                }
                updating -> repo.setStatus(id, Status.DONE, "Couldn't update: $msg")
                else -> repo.setStatus(id, if (offline) Status.OFFLINE else Status.FAILED, msg)
            }
        }
        try {
            var transcript: LocalAi.Transcript? = null
            val ask: (String) -> String = when (card.type) {
                TYPE_IMAGE -> {
                    val path = card.file ?: throw AiException("The image file is missing.")
                    val detail = (card.mime ?: "").contains("png") || card.sourceApp != null
                    // A voice note held down on the capture screen: transcribed first (Whisper frees
                    // its memory afterwards), then given to the picture model as the person's words.
                    val spoken = card.audio?.let { File(it) }?.takeIf { it.exists() && card.audioMs >= Limits.MIN_AUDIO_MS }?.let { a ->
                        transcribe(ctx, a.path).takeIf { it.text.isNotBlank() }
                    }
                    transcript = spoken
                    val (rgb, w, h) = loadRgb(path, if (detail) ImagePolicy.DETAIL_SIDE else ImagePolicy.DEFAULT_SIDE)
                    val p = imagePrompt(card) + (spoken?.let {
                        "\nJunto con la imagen, la persona grabó esta nota de voz (transcripción automática, puede contener errores): \"${it.text.take(3000)}\"\n" +
                            "Usa lo que dijo para decidir el título, las tareas y los recordatorios."
                    } ?: "");
                    { extra -> analyseImage(ctx, p + extra, rgb, w, h, NotesGrammar.build(false)) }
                }
                TYPE_VOICE -> {
                    val f = File(card.file ?: throw AiException("The audio file is missing."))
                    if (!f.exists()) throw AiException("The audio file is missing.")
                    if (card.durationMs in 1 until Limits.MIN_AUDIO_MS) throw AiException("Audio is too short to generate summary")
                    // On-device speech check (original's rule); a file that can't be checked goes on.
                    val speech = SpeechCheck.check(f.path)
                    if (speech != null && !speech.speech) throw AiException("No voice detected")
                    val t = transcribe(ctx, f.path)
                    if (t.text.isBlank()) throw AiException("No speech was recognised in this recording.")
                    transcript = t
                    val p = voicePrompt(card, t.text);
                    { extra -> summarise(ctx, p + extra, NotesGrammar.MAX_TOKENS, grammar = NotesGrammar.build(true)) }
                }
                else -> {
                    if (card.note.isBlank()) throw AiException("Nothing to analyse yet.")
                    val link = Meta.link(card.meta)
                    val picture = link?.takeIf { it.ok }?.image?.let { File(it) }?.takeIf { it.exists() }
                    when {
                        // A shared AI chat whose page carries no text: the small model can't read the fine
                        // print in its preview picture (tested on the phone with a ChatGPT share: it wrote
                        // about the screen and the prompt instead). The card shows that picture, which
                        // already displays the chat's first lines; nothing is made up.
                        link != null && link.kind == "AI chat" && link.description == null &&
                            card.note.trim().let { it == link.url || it == link.finalUrl } -> {
                            { _ -> JSONObject().put("title", linkLabel(link)).put("summary", "").toString() }
                        }
                        // A shared link with a public preview picture: the picture model reads it with the page's tags.
                        link != null && picture != null -> {
                            // A shared chat's picture is mostly text: read at the higher detail.
                            val (rgb, w, h) = loadRgb(picture.path, if (link.kind == "AI chat") ImagePolicy.DETAIL_SIDE else ImagePolicy.DEFAULT_SIDE)
                            val p = linkPrompt(card, link, true);
                            { extra -> analyseImage(ctx, p + extra, rgb, w, h, NotesGrammar.build(false)) }
                        }
                        // A link that couldn't be read and nothing but its address was shared: there is
                        // nothing for the model to describe (seen on the phone: "User requested login").
                        // The card shows the site and "Preview not available" instead.
                        // Same for a shared AI chat whose page gives no text: a title alone would be guessed from.
                        link != null && card.note.trim().let { it == link.url || it == link.finalUrl } &&
                            (!link.ok || (link.kind == "AI chat" && link.description == null)) -> {
                            { _ -> JSONObject().put("title", linkLabel(link)).put("summary", "").toString() }
                        }
                        link != null -> {
                            val p = linkPrompt(card, link, false);
                            { extra -> summarise(ctx, p + extra, NotesGrammar.MAX_TOKENS, grammar = NotesGrammar.build(false)) }
                        }
                        else -> {
                            val digest = digest(ctx, card.note) { stopCheck(id, timedOut) }
                            // If the final prompt still doesn't fit the model's window, try once with a shorter digest.
                            val notes = { body: String, extra: String -> summarise(ctx, notePrompt(card, body, digest.second) + extra, NotesGrammar.MAX_TOKENS, grammar = NotesGrammar.build(false)) };
                            { extra ->
                                try { notes(digest.first, extra) } catch (e: AiException) {
                                    if (!e.userMessage.contains("too long", true)) throw e
                                    notes(digest.first.take(digest.first.length / 2) + "\n[Shortened to fit the model.]", extra)
                                }
                            }
                        }
                    }
                }
            }
            cloudReplyUsed.set(false)
            // Ask for the notes; if the reply isn't valid, ask once more, then keep it as plain text.
            var raw = ask("")
            var o = parseNotes(raw)
            if (o == null) {
                raw = ask("\nTu respuesta anterior no era JSON válido. Responde solo con el objeto JSON, nada más.")
                o = parseNotes(raw)
            }
            if (o == null) {
                o = salvageNotes(raw)
            }
            transcript?.let { o.put("transcript", it.text); if (o.optString("language").isBlank()) o.put("language", it.language) }
            // A newer rename or edit came in while this ran: its run replaces this result.
            if (revision[id] != rev) return
            // Re-read: the person may have renamed it or deleted it while the model was working.
            val now = repo.card(id) ?: return
            if (now.deletedAt != null) return
            save(ctx, card.copy(userTitle = now.userTitle, title = now.title), o)
        } catch (e: AiException) {
            val retryable = e.retryable || (CloudAi.configured && CloudAi.lastRetryableFailure)
            fail(e.userMessage, e.offline, retryable)
        } catch (e: OutOfMemoryError) {
            fail("Not enough free memory on the phone to analyse this. Close other apps and tap Retry.", false, false)
        } catch (e: Exception) {
            val retryable = CloudAi.configured && CloudAi.lastRetryableFailure
            fail("Analysis failed (${e.javaClass.simpleName}${e.message?.takeIf { it.isNotBlank() }?.let { ": " + it.take(120) } ?: ""}).", false, retryable)
        } finally {
            dog.cancel(); current = 0L
            cloudReplyUsed.remove()
            synchronized(stopped) { stopped.remove(id) }
        }
    }

    @Volatile private var current = 0L
    private val stopped = mutableSetOf<Long>()

    /** The capture being analysed right now (0 when none). */
    fun analysing(): Long = current

    /** Stops the analysis of [id] if it is running; the card shows "Stopped" with Retry. */
    fun stop(id: Long) {
        if (current != id) return
        synchronized(stopped) { stopped.add(id) }
        if (current == id) LocalAi.cancel()
    }

    private fun stopCheck(id: Long, timedOut: java.util.concurrent.atomic.AtomicBoolean) {
        if (timedOut.get() || synchronized(stopped) { id in stopped }) throw AiException("Cancelled.")
    }

    /**
     * The same notes rules plus an explicit, machine-friendly JSON-only reply for cloud models.
     * [prioritiseSchedule] puts tasks, reminders and events before the long prose fields: a model
     * that runs out of tokens still leaves the schedule in the reply, which is what a picture of
     * a timetable or shift roster needs most.
     */
    private fun cloudSystemPrompt(suggestions: Boolean = true, prioritiseSchedule: Boolean = false): String {
        val schema = if (prioritiseSchedule) {
            """{"title":"","tasks":[{"title":"","due":"","autoCreate":false}],"reminders":[{"title":"","due":"","autoCreate":false}],"events":[{"title":"","start":"","end":"","all_day":false,"location":"","autoCreate":false}],"summary":"","details":[{"label":"","value":""}],"keyPoints":[],"tags":[],"action_items":[],"transcript":"","topics":[],"key_moments":[]}"""
        } else {
            """{"title":"","summary":"","details":[{"label":"","value":""}],"keyPoints":[],"tags":[],"tasks":[{"title":"","due":"","autoCreate":false}],"reminders":[{"title":"","due":"","autoCreate":false}],"events":[{"title":"","start":"","end":"","all_day":false,"location":"","autoCreate":false}],"action_items":[],"transcript":"","topics":[],"key_moments":[]}"""
        }
        return systemPrompt() +
            "\nResponde únicamente con un objeto JSON válido, sin bloques de código markdown ni texto antes o después." +
            "\nEsquema completo (incluye todas las claves; usa \"\" o [] cuando no haya dato): " + schema +
            (if (suggestions) "\n" + cloudSuggestionsRules() else "")
    }

    /**
     * The tasks/reminders/events rules, shared by the cloud text and picture prompts, so a chat, a
     * photographed timetable and a screenshot of a shift roster all produce the same suggestions.
     * Dates are ISO, worked out from the current date and time the prompt gives.
     */
    private fun cloudSuggestionsRules(): String =
        "Sugerencias con fecha y hora en formato ISO (\"yyyy-MM-dd\" o \"yyyy-MM-ddTHH:mm\"), calculadas " +
            "a partir de la fecha y hora actuales del teléfono:\n" +
            "- \"tasks\": una entrada {\"title\", \"due\", \"autoCreate\"} por cada cosa pendiente que el contenido pida hacer " +
            "(una fecha límite, un trabajo, una compra, una gestión); si el contenido no da fecha ni hora, \"due\" va vacío.\n" +
            "- \"reminders\": lo mismo para lo que tenga una hora concreta (una alarma, una cita, \"a las 10\").\n" +
            "- \"events\": acontecimientos programados como {\"title\", \"start\", \"end\", \"all_day\", \"location\", \"autoCreate\"}. " +
            "En una foto de un horario, un turno o un calendario, incluye cada turno, cita o clase como un evento con su fecha: " +
            "por ejemplo, \"el domingo 10 a 18\" → start con la fecha ISO del próximo domingo a las 10:00 y end ese mismo día a las 18:00.\n" +
            "- \"autoCreate\": solo true cuando el texto o audio pide explícitamente crear el recordatorio, la tarea o el evento " +
            "(\"recuérdame…\", \"crea un recordatorio…\", \"crea un evento…\", \"agenda…\", \"agéndalo…\", \"guarda un evento…\", \"guardo un evento…\", " +
            "\"anota un evento…\", \"guarda un recordatorio…\", \"pon un recordatorio…\", \"avísame…\" o similar); false si es una mención implícita. " +
            "Cuando autoCreate sea true, escribe \"title\" limpio, sin la muletilla del comando (\"recuérdame llamar a Ana\" → \"Llamar a Ana\", " +
            "\"Guardo un evento de reunión mañana\" → \"Reunión\", \"Tengo un turno con el dentista, agéndalo\" → \"Turno con el dentista\"). " +
            "Si es una cita, turno, reunión o evento con fecha u hora y autoCreate es true, ponlo en \"events\" (no en \"tasks\"). " +
            "Las horas de la noche/tarde son 24 h: \"10 de la noche\" → \"22:00\". " +
            "NUNCA crees una tarea o un evento adicional con la frase introductoria del comando " +
            "ni con fragmentos como \"Guardo un evento de\": crea una sola entrada con el contenido real.\n" +
            "No inventes tareas, recordatorios ni fechas que el contenido no diga: si no hay ninguno, deja las listas vacías."

    /**
     * Text analysis: the selected cloud provider first when one is configured, then the on-device
     * model. [json] adds the JSON-only instruction to the cloud system prompt (off for free-form answers).
     */
    private fun summarise(
        ctx: Context,
        prompt: String,
        maxTokens: Int = NotesGrammar.MAX_TOKENS,
        sampling: Sampling = Sampling.NOTES,
        grammar: String? = null,
        json: Boolean = true,
    ): String {
        if (CloudAi.configured) {
            val cloud = CloudAi.summariseText(if (json) cloudSystemPrompt() else systemPrompt(), prompt, json)
            if (!cloud.isNullOrBlank()) {
                if (json) cloudReplyUsed.set(true)
                return cloud.trim()
            }
        }
        try {
            return LocalAi.summariseText(ctx, systemPrompt(), prompt, maxTokens, sampling, grammar)
        } catch (e: AiException) {
            if (CloudAi.configured && CloudAi.lastRetryableFailure && !e.retryable) {
                throw AiException(e.userMessage, e.offline, e, code = e.code, retryable = true)
            }
            throw e
        }
    }

    /** Picture analysis: the cloud first when configured, then the on-device picture model. */
    private fun analyseImage(
        ctx: Context,
        prompt: String,
        rgb: ByteArray,
        w: Int,
        h: Int,
        grammar: String? = null,
    ): String {
        if (CloudAi.configured) {
            // The picture prompt carries the same task/reminder/event rules as the text one: a
            // photographed timetable or a shift roster then produces suggestions, not just prose.
            val cloud = CloudAi.analyseImage(
                cloudSystemPrompt(suggestions = false, prioritiseSchedule = true),
                prompt + "\n" + cloudSuggestionsRules(),
                rgb,
                w,
                h,
            )
            if (!cloud.isNullOrBlank()) {
                cloudReplyUsed.set(true)
                return cloud.trim()
            }
        }
        try {
            return LocalAi.analyseImage(ctx, systemPrompt(), prompt, rgb, w, h, NotesGrammar.MAX_TOKENS, grammar = grammar)
        } catch (e: AiException) {
            if (CloudAi.configured && CloudAi.lastRetryableFailure && !e.retryable) {
                throw AiException(e.userMessage, e.offline, e, code = e.code, retryable = true)
            }
            throw e
        }
    }

    /**
     * The text the notes are made from. A short text is used as it is. A long document is read the
     * way a person skims one: its beginning as written (title, authors, abstract or introduction),
     * then short summaries of up to [DIGEST_PARTS] parts spread over the rest. Returns the text and
     * whether it is a digest. Sized to fit the model's 4096-token window with the notes it writes.
     */
    private fun digest(ctx: Context, text: String, check: () -> Unit): Pair<String, Boolean> {
        val t = text.trim()
        if (t.length <= DIGEST_SINGLE) return t to false
        val headEnd = t.lastIndexOf("\n\n", DIGEST_HEAD).takeIf { it > DIGEST_HEAD / 2 } ?: DIGEST_HEAD
        val head = t.substring(0, headEnd).trim()
        val parts = Chunker.split(t.substring(headEnd), 3_000)
        val pick = if (parts.size <= DIGEST_PARTS) parts.indices.toList()
            else (0 until DIGEST_PARTS).map { (it * (parts.size - 1).toDouble() / (DIGEST_PARTS - 1)).toInt() }.distinct()
        val sb = StringBuilder("El comienzo del documento:\n").append(head).append("\n\nResúmenes de las partes posteriores:\n")
        val t0 = android.os.SystemClock.elapsedRealtime()
        var read = 0
        for (i in pick) {
            check()
            if (android.os.SystemClock.elapsedRealtime() - t0 > DIGEST_BUDGET_MS) break
            val s = summarise(ctx, "Resume esta parte de un documento más largo en 2-4 frases factuales. Conserva nombres, fechas, números y decisiones; no añadas nada. Escribe en español.\n\"\"\"\n${parts[i]}\n\"\"\"", 180, json = false)
            sb.append("Parte ${i + 2} de ${parts.size + 1}: ").append(NotesCleaner.text(s).take(600)).append('\n')
            read++
        }
        if (read < parts.size) sb.append("(Este es un documento largo: las notas cubren su comienzo y ${read} de sus ${parts.size} partes posteriores.)\n")
        return sb.toString() to true
    }

    private const val DIGEST_SINGLE = 6_000
    private const val DIGEST_HEAD = 2_400
    private const val DIGEST_PARTS = 5
    private const val DIGEST_BUDGET_MS = 5 * 60_000L

    /** The app works in Spanish: speech is recognised as Spanish. */
    private fun whisperLanguage(): String = "es"

    /**
     * Speech to text: Groq's Whisper endpoint when its API key is configured, otherwise the
     * on-device speech model. With a Groq key the local model is never required, so a phone
     * without the speech model can still analyse recordings.
     */
    private fun transcribe(ctx: Context, path: String): LocalAi.Transcript {
        if (CloudAi.canTranscribe) {
            return CloudAi.transcribeAudio(path, whisperLanguage())
                ?: throw AiException(
                    "No se pudo transcribir la grabación con Groq. Revisa la conexión y la API key en Ajustes.",
                    offline = true,
                    retryable = CloudAi.lastRetryableFailure,
                )
        }
        return LocalAi.transcribeAudio(ctx, path, whisperLanguage())
    }

    private val THINK_RX = Regex("""(?is)<(?:think|thought)>[\s\S]*?(?:</(?:think|thought)>|$)""")

    /** The model's reply as a JSON object with meaningful notes, or null. */
    internal fun parseNotes(text: String): JSONObject? {
        val t = text
            .replace(THINK_RX, "")
            .replace(Regex("(?is)```(?:json)?"), "")
        val start = t.indexOf('{')
        if (start < 0) return null
        val candidate = t.substring(start)
        val end = candidate.lastIndexOf('}')
        if (end > 0) parseNotesObject(candidate.substring(0, end + 1))?.let { return it }
        val repaired = repairTruncatedJson(candidate) ?: return null
        return parseNotesObject(repaired)
    }

    private fun parseNotesObject(json: String): JSONObject? = try {
        JSONObject(json).takeIf { hasNotes(it) }
    } catch (_: Exception) {
        null
    }

    /**
     * Last resort for a reply that isn't JSON at all: keep its readable text as the summary, and
     * pull a title/summary out of a broken JSON object by hand. The raw JSON is never shown as a
     * title (or copied wholesale into the summary).
     */
    private fun salvageNotes(raw: String): JSONObject {
        val text = raw
            .replace(THINK_RX, "")
            .replace(Regex("(?is)```(?:json)?"), "")
            .trim()
        fun field(key: String): String {
            val m = Regex("""\"$key\"\s*:\s*\"((?:\\.|[^\"\\])*)""").find(text) ?: return ""
            val value = m.groupValues[1].replace(Regex("""\\u[0-9a-fA-F]{0,3}$"""), "")
            return try {
                JSONObject("""{"v":"$value"}""").optString("v")
            } catch (_: Exception) {
                value.replace("\\n", "\n").replace("\\r", "").replace("\\t", " ")
                    .replace("\\\"", "\"").replace("\\\\", "\\")
            }
        }
        val looksJson = text.startsWith("{")
        val title = field("title").trim()
        val summary = field("summary").trim().ifBlank { if (looksJson) "" else text.take(4000) }
        return JSONObject()
            .put("title", title.take(120))
            .put("summary", summary)
            .put("format_note", "format not recognised")
    }

    /** A parsed object is useful when it says something, even without a title or summary. */
    private fun hasNotes(o: JSONObject): Boolean {
        if (o.optString("title").isNotBlank() || o.optString("summary").isNotBlank()) return true
        if (o.optString("transcript").isNotBlank()) return true
        return listOf(
            "details", "tasks", "reminders", "events", "highlights", "keyPoints", "key_points",
            "key_moments", "topics", "action_items", "actionItems",
        ).any { (o.optJSONArray(it)?.length() ?: 0) > 0 }
    }

    /**
     * Closes the quotes, arrays and objects a token-limited reply left open. Complete replies are
     * returned unchanged. When a dangling key or separator makes the first repair invalid, the
     * last incomplete item is dropped and the same repair is tried again.
     */
    internal fun repairTruncatedJson(input: String): String? {
        val start = input.indexOf('{')
        if (start < 0) return null
        var cursor = input.substring(start).trim()
        var attempt = closeOpenJson(cursor)
        repeat(10) {
            if (isJsonObject(attempt)) return attempt
            // Si falló justo tras abrir un objeto dentro de un array ("tasks":[{"tit"), quita solo ese último '{'
            val openObjInArr = Regex("""(?s),\s*\{[^}\[\]]*$""").find(cursor)
            val firstObjInArr = Regex("""(?s)\[\s*\{[^}\[\]]*$""").find(cursor)
            cursor = when {
                openObjInArr != null -> cursor.substring(0, openObjInArr.range.first)
                firstObjInArr != null -> cursor.substring(0, firstObjInArr.range.first + 1)
                else -> {
                    val comma = lastCommaOutsideString(attempt) ?: return null
                    attempt.substring(0, comma)
                }
            }
            attempt = closeOpenJson(cursor)
        }
        return attempt.takeIf { isJsonObject(it) }
    }

    private fun isJsonObject(s: String): Boolean =
        s.trimStart().startsWith("{") && runCatching { JSONObject(s); true }.getOrDefault(false)

    private fun closeOpenJson(raw: String): String {
        val stack = ArrayList<Char>()
        var inString = false
        var escaped = false
        for (c in raw) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{', '[' -> stack += c
                    '}', ']' -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                }
            }
        }
        val sb = StringBuilder(raw)
        if (inString) {
            // Cortado en \u00... -> eliminar el escape Unicode incompleto
            val m = Regex("""\\u[0-9a-fA-F]{0,3}$""").find(sb)
            if (m != null) {
                sb.setLength(m.range.first)
            } else if (escaped) {
                sb.setLength(sb.length - 1) // quitar '\' suelta al final
            }
            sb.append('"')
        } else {
            // Cortado en literal parcial (:tr, :fal, :nul) -> dejar null o quitar la clave parcial en el loop
            val partialLit = Regex(""":\s*(?:t|tr|tru|f|fa|fal|fals|n|nu|nul)$""").find(sb)
            if (partialLit != null) {
                sb.replace(partialLit.range.first + 1, sb.length, "null")
            }
        }
        while (sb.isNotEmpty() && sb.last().isWhitespace()) sb.deleteCharAt(sb.lastIndex)
        while (sb.isNotEmpty() && sb.last() == ',') sb.deleteCharAt(sb.lastIndex)
        if (sb.isNotEmpty() && sb.last() == ':') sb.append("\"\"")
        while (stack.isNotEmpty()) sb.append(if (stack.removeAt(stack.lastIndex) == '{') '}' else ']')
        return sb.toString()
    }

    private fun lastCommaOutsideString(s: String): Int? {
        var inString = false
        var escaped = false
        var last = -1
        for (i in s.indices) {
            val c = s[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    ',' -> last = i
                }
            }
        }
        return last.takeIf { it >= 0 }
    }

    private fun save(ctx: Context, card: Card, o: JSONObject) {
        val repo = App.instance.repo
        val details = o.optJSONArray("details").objects().mapNotNull {
            val l = it.optString("label").trim(); val v = it.optString("value").trim()
            if (l.isEmpty() || v.isEmpty()) null else Detail(l, v)
        }.toMutableList()
        // Places the model named, and dates found by code in the source text, as details.
        // Places written out in the person's own text or the transcript, found by code first.
        PlaceFinder.find(card.note + "\n" + o.optString("transcript")).forEach { p -> if (details.none { it.value.equals(p, true) }) details += Detail("Place", p) }
        o.optJSONArray("places").strings().forEach { p -> if (details.none { it.value.equals(p, true) || it.value.contains(p, true) }) details += Detail("Place", p) }
        // Dates written in the content, found by code: added once each, in words, and not again
        // when the model already has a row for the same day (in any format).
        run {
            val now = LocalDateTime.now()
            val fmt = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.forLanguageTag("es"))
            val dayOf = { v: String -> WhenFinder.find(v, now, 1).firstOrNull()?.date }
            val isoDay = Regex("""^\d{4}-\d{2}-\d{2}(T\d{2}:\d{2})?$""")
            details.removeAll { d -> isoDay.matches(d.value.trim()) && details.any { o2 -> o2 !== d && !isoDay.matches(o2.value.trim()) && dayOf(o2.value) == dayOf(d.value) } }
            details.replaceAll { d -> if (Regex("""^\d{4}-\d{2}-\d{2}$""").matches(d.value.trim())) runCatching { d.copy(value = LocalDate.parse(d.value.trim()).format(fmt)) }.getOrDefault(d) else d }
            DateFinder.find(card.note.take(20_000) + "\n" + o.optString("transcript")).forEach { iso ->
                val day = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return@forEach
                if (details.none { dayOf(it.value) == day }) details += Detail("Date", day.format(fmt))
            }
        }
        // No "Language"/"Idioma" row: the app works in Spanish only, so it would say the same thing every time.
        if (o.has("format_note")) details += Detail("Note", "Format not recognised: the model's reply is kept as plain text.")
        // One line per fact: the model sometimes repeats the language, or a shorter form of a value
        // under the same label ("Time: 1pm" next to "Time: next Tuesday at 1pm").
        run {
            // The model sometimes copies the prompt's "Current date and time" line as a detail
            // (seen on the phone: "date: Friday 2026-11-20 19:34 GMT+05:30"). That isn't content.
            val promptClock = Regex("""(?i)(monday|tuesday|wednesday|thursday|friday|saturday|sunday|lunes|martes|miércoles|jueves|viernes|sábado|domingo) \d{4}-\d{2}-\d{2} \d{2}:\d{2}""")
            // Also today's date alone in the prompt's own form ("Friday 2026-11-20", seen on the phone).
            val today = java.time.LocalDate.now().toString()
            val promptDay = Regex("""(?i)^((monday|tuesday|wednesday|thursday|friday|saturday|sunday|lunes|martes|miércoles|jueves|viernes|sábado|domingo),?\s+)?${Regex.escape(today)}(\s+\d{2}:\d{2})?(\s+\S+)?$""")
            val todayText = Regex("""(?i)^((today is|hoy es)\s+)?""" + Regex.escape(today()) + """\.?$""")
            details.removeAll { promptClock.containsMatchIn(it.value) || promptDay.matches(it.value.trim()) || todayText.matches(it.value.trim()) }
            details.replaceAll { d -> d.copy(label = d.label.replaceFirstChar { it.titlecase(Locale.ROOT) }) }
            val lang = details.lastOrNull { it.label.equals("Language", true) || it.label.equals("Idioma", true) }
            details.removeAll { (it.label.equals("Language", true) || it.label.equals("Idioma", true)) && it !== lang }
            val keep = details.filter { d ->
                details.none { o2 -> o2 !== d && o2.label.equals(d.label, true) && o2.value.length > d.value.length && o2.value.contains(d.value, true) }
            }.distinctBy { it.label.lowercase(Locale.ROOT) + "\u0000" + it.value.lowercase(Locale.ROOT) }
            details.clear(); details.addAll(NotesCleaner.details(keep))
        }
        val link = Meta.link(card.meta)
        val doc = Meta.doc(card.meta)
        // Who-posted-it rows only when the content names that person or site; the small model
        // otherwise fills them with guesses ("User: User", "Platform: Social media").
        run {
            val source = TextSearch.normalise(listOfNotNull(card.note, o.optString("transcript"), card.title.takeIf { card.userTitle }, link?.title, link?.description, link?.author, link?.site, link?.host).joinToString(" "))
            val who = Regex("""(?i)^(user|username|user name|account|handle|platform|app|author|creator|channel|poster|posted by|uploader|site|website|source)$""")
            details.removeAll { who.matches(it.label.trim()) && !source.contains(TextSearch.normalise(it.value)) }
        }
        // Facts found by code go first, as they are: the file type and pages, the link's site.
        val known = ArrayList<Detail>()
        doc?.let { d ->
            known += Detail("File", d.label)
            d.pages?.let { known += Detail(d.unit.replaceFirstChar { c -> c.titlecase(Locale.ROOT) }.let { u -> if (it == 1) u.removeSuffix("s") else u }, it.toString()) }
        }
        // A photo's own information (EXIF): when it was taken and, if saved by the camera, where.
        if (card.type == TYPE_IMAGE) card.file?.let { PhotoInfo.read(it) }?.let { p ->
            p.taken?.let { known += Detail("Capturada", PhotoInfo.takenText(it)) }
            if (p.hasLocation) known += Detail("Location", PhotoInfo.coords(p.lat!!, p.lon!!))
            p.camera?.let { known += Detail("Camera", it) }
        }
        link?.let { l ->
            known += Detail("Link", l.host)
            if (l.ok) { l.site?.let { known += Detail("Site", it) }; l.author?.let { known += Detail("Author", it) } }
        }
        details.removeAll { d -> known.any { it.label.equals(d.label, true) } || d.label.equals("Language", true) || d.label.equals("Idioma", true) }
        details.addAll(0, known)
        // Domains never carry spaces ("github. com" → "github.com"), and one URL is one row.
        details.replaceAll { d -> d.copy(value = Meta.fixDomainSpaces(d.value)) }
        // No truncar valores que son URLs para no romper el enlace clickable en DetailScreen
        details.replaceAll { d ->
            if (d.value.length <= 90 || Meta.urlOf(d.label, d.value) != null) d
            else {
                val cut = d.value.take(90)
                val space = cut.lastIndexOf(' ')
                val clean = if (space >= 30) cut.substring(0, space) else cut
                d.copy(value = clean.trimEnd(',', ';') + "…")
            }
        }
        val uniqueDetails = Meta.dedupeDetails(details).toMutableList()
        while (uniqueDetails.size > 10) uniqueDetails.removeAt(uniqueDetails.lastIndex)
        val actions = NotesCleaner.lines(o.arrayOf("action_items", "actionItems").strings())
        val v = ContentValues().apply {
            // A title the person typed is theirs: a later analysis never replaces it.
            // A public page's own title is a fact ("Me at the zoo"); the model tends to shorten it ("Zoo").
            val pageTitle = link?.takeIf { it.ok }?.title?.takeIf { it.length in 3..90 }
            // A model title that is only the site's name ("ChatGPT") says nothing about this capture.
            val modelTitle = NotesCleaner.text(o.optString("title")).takeUnless { t ->
                link != null && (t.equals(link.site, true) || t.equals(link.host, true))
            } ?: ""
            if (!card.userTitle) put("title", (doc?.title ?: pageTitle ?: modelTitle).ifBlank {
                // No title from the model: the document's own title, the page's title, or the file name.
                doc?.title ?: link?.title ?: doc?.name?.substringBeforeLast('.') ?: link?.let { linkLabel(it) } ?: ""
            }.take(120))
            // The small model often narrates the sharing ("Jack shared a link to a tweet") instead of
            // the post; then the page's own text says it better (seen on the phone, 2026-11-20).
            // A summary of the screen rather than the chat ("A chat interface showing the first message") is dropped.
            val said = NotesCleaner.text(o.optString("summary")).takeUnless {
                link?.kind == "AI chat" && Regex("""(?i)\bchat interface\b|\bfirst message\b|\bhosted on\b|\bchat (page|window|screen)\b""").containsMatchIn(it)
            } ?: ""
            val narrates = Regex("""(?i)\b(shared?|shares|sharing)\b.{0,40}\blink\b|\ba link to\b|^(the )?(user|person)\b""").containsMatchIn(said)
            // A social post's own words are its best summary; the model adds outside "knowledge"
            // (seen: a Threads post summarised as a biography of its author).
            val postText = link?.takeIf { it.ok && it.site in setOf("X", "Threads", "Instagram", "Facebook") }?.description
                ?.takeIf { it.length >= 3 }?.let { if (it.length <= 240) it else it.take(240).substringBeforeLast(' ') + "…" }
            put("summary", postText ?: if (narrates && link?.ok == true) (link.description?.take(240) ?: link.title ?: said) else said)
            put("tags", Json.strings(NotesCleaner.lines(o.arrayOf("tags").strings(), dropFiller = false).take(6)))
            put("details", Json.details(uniqueDetails))
            put("actions", Json.strings(actions))
            if (card.type == TYPE_VOICE) {
                put("transcript", o.optString("transcript").trim())
                put("topics", Json.strings(NotesCleaner.lines(o.arrayOf("topics").strings(), dropFiller = false)))
                put("key_moments", Json.strings(NotesCleaner.lines(
                    o.arrayOf("key_moments", "keyPoints", "key_points", "highlights").strings()
                )))
            } else {
                put("key_moments", Json.strings(NotesCleaner.lines(
                    o.arrayOf("highlights", "keyPoints", "key_points").strings()
                )))
            }
            put("status", Status.DONE)
            putNull("error")
        }
        repo.update(card.id, v)

        // Tasks and events found in the capture are stored as suggestions by default. When the
        // capture explicitly asks for one ("recuérdame…", "crea un evento…", "agenda…") and the
        // setting is on, it is inserted directly as a real item with its reminder.
        repo.deleteItemsForCard(card.id)
        val zone = ZoneId.systemDefault()
        val transcript = o.optString("transcript")
        val check = DateCheck.forCard(card, transcript, zone)
        val seen = HashSet<String>()
        val whenMade = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(card.created), zone)
        val settings = App.instance.settings
        val autoCreateEnabled = settings.autoCreateVoice
        val deleteSourcePref = settings.autoDeleteCaptureOnComplete
        val sourceText = listOf(card.note, transcript, card.transcript)
            .filter { it.isNotBlank() }.distinct().joinToString("\n")
        val fromCloud = cloudReplyUsed.get() == true
        if (sourceText.isNotBlank()) CloudAi.applyExplicitAutoCreate(o, sourceText)
        var createdReminder = false
        var createdEvent = false
        val shouldAutoCreate = { modelFlag: Boolean, title: String ->
            if (!autoCreateEnabled) false
            else if (sourceText.isBlank()) modelFlag
            else TaskFinder.isExplicitFor(sourceText, title)
        }
        val addPlanItem = { kind: String, title: String, start: Long?, end: Long?, allDay: Boolean, location: String, auto: Boolean ->
            val id = repo.addItem(
                kind, title, start, end, allDay, location,
                cardId = card.id, suggested = !auto,
                sourceCaptureId = card.id.toString(),
                deleteSourceOnComplete = auto && kind == "task" && deleteSourcePref,
            )
            if (auto) {
                val added = repo.item(id)
                if (kind == "event") {
                    createdEvent = true
                    // Auto-created events go straight to the phone calendar when sync is enabled,
                    // and the resulting CalendarContract id is stored on the item.
                    if (added != null && added.calendarEventId == null && CalendarSync.shouldSync(ctx)) {
                        CalendarSync.insertEvent(ctx, added)?.let { eventId -> repo.setCalendarEventId(id, eventId) }
                    }
                } else createdReminder = true
                repo.item(id)?.let { Reminders.schedule(ctx, it) }
            }
        }
        // A task/event found by code is stored exactly like the model's own: once, as a suggestion
        // or, when explicitly commanded, as a real item (EVENT for appointments/reminders).
        val addFound = { found: List<TaskFinder.Pending> ->
            found.forEach { t ->
                val key = t.kind + ":" + t.title.lowercase(Locale.ROOT)
                if (!NotesCleaner.isFiller(t.title) && seen.add(key)) {
                    val due = parseWhen(t.due, zone)
                    addPlanItem(t.kind, t.title, due?.first, null, due?.second ?: false, "", autoCreateEnabled && t.autoCreate)
                }
            }
        }
        // "reminders" is the cloud schema's name for a task with a time; accept both spellings.
        listOfNotNull(o.optJSONArray("tasks"), o.optJSONArray("reminders")).forEach { list ->
            list.objects().forEach { t ->
                val title = TaskFinder.cleanCommandTitle(NotesCleaner.text(t.optString("title")))
                if (title.isEmpty() || TaskFinder.isCommandIntro(title) || NotesCleaner.isFiller(title) ||
                    !seen.add("task:" + title.lowercase(Locale.ROOT))) return@forEach
                val due = check.task(t.optString("due").ifBlank { t.optString("start") })
                val auto = shouldAutoCreate(t.optBoolean("autoCreate", false), title)
                // A cita/turno/reunión with a time is an EVENT even if the model listed it in tasks.
                val kind = if (due != null && TaskFinder.isEventLike(title)) "event" else "task"
                addPlanItem(kind, title, due?.first, null, due?.second ?: false, "", auto)
            }
        }
        o.optJSONArray("events").objects().forEach { e ->
            val title = TaskFinder.cleanCommandTitle(NotesCleaner.text(e.optString("title")))
            if (title.isEmpty() || TaskFinder.isCommandIntro(title) || !seen.add("event:" + title.lowercase(Locale.ROOT))) return@forEach
            val start = check.event(e.optString("start"))
            val end = parseWhen(e.optString("end"), zone)?.takeIf { start != null && !start.second }
            val allDay = start?.second ?: false
            val endMs = end?.first?.takeIf { s -> start == null || s > start.first }
            val auto = shouldAutoCreate(e.optBoolean("autoCreate", false), title)
            addPlanItem("event", title, start?.first, endMs, allDay, e.optString("location").trim(), auto)
        }
        // A voice note often says the task out loud ("mañana trabajar en X", "pon una alarma a
        // las 10"). A small or cut-off model reply can miss it, so the transcript is also read by
        // code and any explicit request becomes the same kind of pending suggestion. When CloudAi
        // returned the notes, its clean result wins and the raw phrase is not inserted again.
        if (card.type == TYPE_VOICE && !fromCloud) {
            val text = listOf(card.note, transcript, card.transcript)
                .filter { it.isNotBlank() }.distinct().joinToString("\n")
            addFound(TaskFinder.find(text, whenMade))
        }
        // A timetable or shift-roster picture ("el domingo 10 a 18") can come back from the picture
        // model with the shift only in its notes. The summary and key points it wrote are read by
        // code too; the titles the model already listed are kept once, without a duplicate.
        if (card.type == TYPE_IMAGE && !fromCloud) {
            val modelTitles = listOfNotNull(o.optJSONArray("tasks"), o.optJSONArray("reminders"), o.optJSONArray("events"))
                .flatMap { it.objects() }
                .map { NotesCleaner.text(it.optString("title")) }
            addFound(
                imageFallbackTasks(
                    summary = o.optString("summary"),
                    keyPoints = o.arrayOf("highlights", "keyPoints", "key_points").strings(),
                    modelTitles = modelTitles,
                    now = whenMade,
                )
            )
        }
        if (createdReminder || createdEvent) {
            if (createdReminder) Notifications.autoCreated(ctx, isEvent = false, detail = card.displayTitle)
            if (createdEvent) Notifications.autoCreated(ctx, isEvent = true, detail = card.displayTitle)
            Notices.show(
                when {
                    createdReminder && createdEvent -> "Recordatorio creado · Evento creado"
                    createdEvent -> "Evento creado"
                    else -> "Recordatorio creado"
                }
            )
        }

        repo.card(card.id)?.let { Notifications.ready(ctx, it) }
    }

    /**
     * Backup task finding for a picture: the picture model sometimes writes a pending action
     * ("mañana tengo que llamar a Ana") only in its notes. The summary and key points are read
     * with the same rules as a voice transcript. [modelTitles] are the tasks/reminders the model
     * already listed: when there is any, nothing is added, so a suggestion is never duplicated.
     */
    internal fun imageFallbackTasks(
        summary: String,
        keyPoints: List<String>,
        modelTitles: List<String>,
        now: LocalDateTime,
    ): List<TaskFinder.Pending> {
        if (modelTitles.any { it.isNotBlank() }) return emptyList()
        val text = (listOf(summary) + keyPoints).filter { it.isNotBlank() }.joinToString("\n")
        return if (text.isBlank()) emptyList() else TaskFinder.find(text, now)
    }

    private fun suggest(cardId: Long, emb: FloatArray, hint: String): Suggestion? {
        val repo = App.instance.repo
        if (repo.cardCollectionIds(cardId).isNotEmpty()) return null
        val all = repo.embeddings().toMap()
        var best: Pair<Long, Float>? = null
        var bestName = ""
        for (col in repo.collections()) {
            val vecs = repo.collectionCards(col.id).mapNotNull { all[it.id] }
            val c = Similarity.centroid(vecs) ?: continue
            val s = Similarity.cosine(emb, c)
            if (best == null || s > best.second) { best = col.id to s; bestName = col.name }
        }
        if (best != null && best.second >= Limits.SUGGEST_ADD_MIN) return Suggestion("add", best.first, bestName)
        if (hint.isNotEmpty() && repo.collections().none { it.name.equals(hint, true) }) {
            val similar = all.count { (id, v) -> id != cardId && Similarity.cosine(emb, v) >= Limits.SUGGEST_CREATE_MIN }
            if (similar >= Limits.SUGGEST_CREATE_COUNT) return Suggestion("create", 0, hint)
        }
        return null
    }

    // ---------- related captures, search, questions ----------

    fun related(card: Card, limit: Int = 4): List<Card> {
        val emb = card.embedding ?: return emptyList()
        val repo = App.instance.repo
        return repo.embeddings().asSequence()
            .filter { it.first != card.id }
            .map { it.first to Similarity.cosine(emb, it.second) }
            .filter { it.second >= Limits.RELATED_MIN }
            .sortedByDescending { it.second }
            .take(limit)
            .mapNotNull { repo.card(it.first) }
            .toList()
    }

    data class SearchResult(
        val cards: List<Card>,
        val answer: String?,
        val semantic: Boolean,
        val note: String?,
        /** Why each capture matched: the field and a snippet. */
        val hits: Map<Long, TextSearch.Hit> = emptyMap(),
    )

    fun isQuestion(q: String): Boolean {
        val s = q.trim().lowercase(Locale.ROOT)
        if (s.endsWith("?")) return true
        val words = listOf("what", "when", "where", "who", "which", "how", "why", "did", "do", "does", "is", "are", "can", "should", "find me", "show me", "remind me")
        return words.any { s.startsWith("$it ") }
    }

    fun search(query: String, allowAnswer: Boolean = true): SearchResult {
        val app = App.instance
        val repo = app.repo
        val q = query.trim()
        if (q.isEmpty()) return SearchResult(emptyList(), null, false, null)
        val cards = repo.cards()
        // Whole-word search over every text a capture holds (see TextSearch). No search by meaning:
        // this version has no verified on-device embedding model, and results must contain the words.
        val colNames = repo.collections().associate { it.id to it.name }
        val hits = HashMap<Long, TextSearch.Hit>()
        val note: String? = null
        // "#tag" (or a bare "#") filters directly by the capture's own tags, case/accent-insensitively.
        val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val tagTerms = tokens.filter { it.startsWith("#") && it.length > 1 }
            .map { TextSearch.normalise(it.drop(1)) }.filter { it.isNotEmpty() }
        val anyTag = tokens.any { it == "#" }
        val textQuery = tokens.filterNot { it.startsWith("#") }.joinToString(" ").trim()
        val tagFilter = tagTerms.isNotEmpty() || (anyTag && textQuery.isEmpty())
        val scored = if (tagFilter) {
            cards.mapNotNull { c ->
                val tagsNorm = c.tags.map { TextSearch.normalise(it) }.filter { it.isNotEmpty() }
                val tagsOk = if (tagTerms.isEmpty()) tagsNorm.isNotEmpty() else tagTerms.all { term ->
                    tagsNorm.any { it == term || it.startsWith(term) }
                }
                if (!tagsOk) return@mapNotNull null
                if (textQuery.isNotEmpty() &&
                    TextSearch.match(textQuery, searchFields(c, repo.cardCollectionIds(c.id).mapNotNull { colNames[it] })) == null
                ) return@mapNotNull null
                c to c.created
            }.sortedByDescending { it.second }.map { it.first }.take(40)
        } else {
            cards.mapNotNull { c ->
                val h = TextSearch.match(q, searchFields(c, repo.cardCollectionIds(c.id).mapNotNull { colNames[it] })) ?: return@mapNotNull null
                hits[c.id] = h
                c to h.score
            }.sortedWith(compareByDescending<Pair<Card, Int>> { it.second }.thenByDescending { it.first.created })
                .map { it.first }
                .take(40)
        }

        var answer: String? = null
        var shownNote = note
        if (allowAnswer && (LocalAi.ready || CloudAi.configured) && isQuestion(q) && scored.isNotEmpty()) {
            answer = try {
                ask(q, scored.take(6))
            } catch (e: AiException) {
                shownNote = e.userMessage
                null
            }
        }
        return SearchResult(scored, answer, false, shownNote, hits)
    }

    /** Every text of a capture that search looks in, with how much a match there counts. */
    internal fun searchFields(c: Card, collections: List<String>): List<TextSearch.Field> = listOf(
        TextSearch.Field("Title", c.title, 60),
        TextSearch.Field("Summary", c.summary, 50),
        TextSearch.Field("Tags", c.tags.joinToString(", "), 45),
        TextSearch.Field("Your note", if (c.type == TYPE_NOTE) "" else c.note, 40),
        TextSearch.Field(if (c.file != null && c.type == TYPE_NOTE) "Document text" else "Text", if (c.type == TYPE_NOTE) c.note else "", 35),
        TextSearch.Field("Transcript", c.transcript, 35),
        TextSearch.Field("Details", c.details.joinToString("\n") { "${it.label}: ${it.value}" }, 30),
        TextSearch.Field("Key points", (c.topics + c.keyMoments).joinToString("\n"), 25),
        TextSearch.Field("Action items", c.actions.joinToString("\n"), 25),
        TextSearch.Field(
            "Link",
            listOfNotNull(Meta.link(c.meta)?.let { l -> listOfNotNull(l.url, l.finalUrl, l.title, l.description, l.host).joinToString(" ") }).joinToString(" ") +
                " " + listOfNotNull(c.sourceApp).joinToString(" "),
            20,
        ),
        TextSearch.Field("Collection", collections.joinToString(", "), 20),
    )

    private fun ask(question: String, cards: List<Card>): String {
        val ctxText = buildString {
            cards.forEachIndexed { i, c ->
                append("[${i + 1}] ${c.displayTitle} (guardada el ${fmtDate(c.created)}, ${c.type})\n")
                if (c.summary.isNotBlank()) append("Resumen: ${c.summary}\n")
                c.details.forEach { append("${it.label}: ${it.value}\n") }
                if (c.note.isNotBlank()) append("Nota: ${c.note.take(1500)}\n")
                if (c.transcript.isNotBlank()) append("Transcripción: ${c.transcript.take(2500)}\n")
                append('\n')
            }
        }
        val prompt = """Responde a la pregunta usando solo las capturas guardadas de la persona que aparecen abajo.
Sé breve y directo (una a tres frases). Menciona qué capturas usaste como [n].
Si las capturas no contienen la respuesta, di que no la encontraste en su espacio.
Hoy es ${now()}.

Pregunta: $question

Capturas:
${ctxText.take(9000)}"""
        return summarise(App.instance, prompt, 200, Sampling.TEXT_CARD, json = false).trim()
    }

    /** Candidate captures for a new collection with this name (smart collection): word matches on this phone. */
    fun smartCollection(name: String): List<Card> {
        val terms = name.lowercase(Locale.ROOT).split(Regex("\\W+")).filter { it.length > 2 }
        if (terms.isEmpty()) return emptyList()
        return App.instance.repo.cards()
            .filter { c -> val t = c.searchText.lowercase(Locale.ROOT); terms.any { t.contains(it) } }
            .take(24)
    }

    // ---------- prompts ----------

    private fun languageLine(): String =
        "Escribe todas las respuestas, resúmenes, títulos y clasificaciones en español."

    // Measured on the phone: when this listed "screenshots, photos, voice recordings and notes", the
    // model echoed them back as tasks ("Save screenshot", "Save photo", "Save voice recording").
    private fun systemPrompt() =
        "Escribes notas breves y factuales sobre una cosa que una persona guardó. " +
            "Indica solo lo que el contenido muestra o dice. No inventes fechas, nombres, números ni tareas. " +
            "Es mejor dejar un campo vacío que adivinar. " +
            "Escribe toda respuesta, resumen, título, etiqueta y clasificación en español."

    /**
     * Plain "Friday, 20 November 2026". Measured on the phone: with a full clock line
     * ("Friday 2026-11-20 19:34 GMT+05:30") the 0.8B model copied it into the details as content.
     */
    private fun today(): String =
        java.time.LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.forLanguageTag("es")))

    private fun now(): String =
        ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' yyyy, HH:mm", Locale.forLanguageTag("es")))

    /**
     * Dates written in [text], worked out by code from when the capture was made. Measured on the
     * phone: told only today's date, the 0.8B model wrote "next Tuesday" as today's date.
     */
    private fun dateHints(card: Card, text: String): String {
        if (text.isBlank()) return ""
        val now = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(card.created), ZoneId.systemDefault())
        val h = WhenFinder.hints(text, now)
        return if (h.isEmpty()) "" else "\nFechas escritas en el contenido, ya calculadas (usa exactamente estas fechas): $h."
    }

    private fun common(card: Card, includeNote: Boolean = true, source: String = card.note) = """
(Para resolver palabras como "mañana", "hoy", "a las 10" o "el próximo viernes", que no forman parte del contenido: la fecha y hora actuales del teléfono son ${now()}.)${dateHints(card, source)}
Las expresiones de tiempo ("mañana", "a las 10", "el viernes") solo sirven para calcular la fecha y la hora; nunca las añadas como una tarea ni como un punto de acción separado.
${languageLine()}
Responde con un único objeto JSON compacto en una sola línea (sin indentación), con estas claves en este orden. Deja un campo vacío ("" o []) cuando el contenido no lo diga; nunca adivines. Si no se menciona un lugar físico concreto en la nota, deja el campo de lugar vacío ("", null o []); nunca inventes un valor por defecto como "casa". Copia nombres, lugares y palabras exactamente como están escritos. Escribe todos los valores en español, pero mantén los nombres de las claves en inglés.
- "title": un título breve (máximo 8 palabras).
- "summary": 1-3 frases sobre qué es esto.
- "highlights": hasta 5 puntos clave del contenido, una frase breve cada uno.
- "tags": hasta 4 categorías de una palabra que encajen con este contenido.
- "details": los datos clave como {"label": ..., "value": ...}: una etiqueta de una palabra y un valor breve de unas pocas palabras (fecha, hora, lugar, precio, personas, objetos, teléfono, enlace, código). Como máximo 8 filas, un dato por fila; ninguna fila cuando el contenido no dé el valor.
- "action_items": solo cosas que el propio contenido pida hacer a alguien (una fecha límite, un recordatorio, una petición, una reserva). Si no pide nada, [].
- "tasks": las mismas acciones como {"title": ..., "due": "yyyy-MM-ddTHH:mm" o "yyyy-MM-dd" o "", "autoCreate": true/false}; la fecha límite solo si el contenido la da. Una frase como "mañana trabajar en X" o "pon una alarma a las 10" debe aparecer aquí como tarea pendiente con su fecha u hora.
- "events": acontecimientos programados como {"title", "start", "end", "all_day", "location", "autoCreate": true/false}; solo cuando el contenido dé la fecha.
- "autoCreate": true solo cuando el texto o el audio pide explícitamente crear el recordatorio, la tarea o el evento ("recuérdame…", "crea un recordatorio…", "crea un evento…", "agenda…", "agéndalo…", "guarda un evento…", "guardo un evento…", "anota un evento…", "guarda un recordatorio…", "pon un recordatorio…", "avísame…" o similar); false si es solo una mención implícita. Si autoCreate es true, escribe el título limpio sin la muletilla del comando ("recuérdame llamar a Ana" → "Llamar a Ana", "Guardo un evento de reunión mañana" → "Reunión", "Tengo un turno con el dentista, agéndalo" → "Turno con el dentista"). Si es una cita, turno, reunión o evento con fecha u hora y autoCreate es true, ponlo en "events" (no en "tasks"); las horas de noche/tarde son 24 h ("10 de la noche" → "22:00"). NUNCA crees una tarea o un evento adicional con la frase introductoria del comando ni con fragmentos como "Guardo un evento de": una sola entrada con el contenido real.
- "places": lugares nombrados en el contenido.
- "language": el idioma del contenido.
""".trim() + (if (includeNote && card.note.isNotBlank()) "\nLa persona añadió esta nota: \"${card.note.take(1500)}\"" else "") +
        (card.sourceApp?.let { "\nSe guardó desde la aplicación \"$it\"." } ?: "") +
        // A typed title is the person's label for it, a hint for the topic and the tags: it is not
        // evidence (titled "youtuber reactions", a screenshot still only shows what it shows).
        // A title the person typed is their correction: they know what they saved. The notes follow
        // it (what it is, who, where), but nothing is added that neither the title nor the content gives.
        (if (card.userTitle && card.title.isNotBlank()) "\nLa persona corrigió el título de esta captura a \"${card.title.take(120)}\". Sabe lo que es: " +
            "trata ese título como correcto y haz que el resumen, las etiquetas y los detalles coincidan con él (usa sus nombres para el tema, las personas y el lugar). " +
            "Di lo que dice el título con claridad (no \"posiblemente\"), y describe solo lo que realmente hay en el contenido: no añadas personas ni cosas que no estén. " +
            "No añadas datos que no den ni el título ni el contenido, y mantén el título exactamente como está escrito." else "")

    private fun imagePrompt(card: Card) =
        "Esta es una captura de pantalla o foto que la persona guardó. Lee con atención el texto visible y describe solo lo que muestra.\n" +
            "Si es una captura de pantalla de una aplicación, un aviso emergente o un mensaje del teléfono (sin conexión, error, permiso, inicio de sesión, descarga), " +
            "descríbela como una captura de esa pantalla; no la presentes como hechos sobre la persona.\n" +
            "Para una foto, di qué hay en ella: añade filas de detalles \"Objetos\" (los objetos principales que se ven, separados por comas), " +
            "\"Personas\" (quién aparece: un nombre solo cuando esté escrito en la imagen o lo dé la persona; si no, descríbelos, p. ej. \"dos niños\"), " +
            "y \"Lugar\" (solo cuando un cartel, texto o un lugar conocido indique dónde es). Nunca adivines quién es una persona por su cara.\n" +
            common(card)

    private fun notePrompt(card: Card, body: String, digest: Boolean): String {
        val doc = Meta.doc(card.meta)
        val what = doc?.let { d ->
            "Este es el texto de un/a ${d.label}" + (d.pages?.let { " (" + Meta.count(it, d.unit) + ")" } ?: "") + (d.name?.let { " llamado \"${it.take(120)}\"" } ?: "") + " que la persona guardó. " +
                (d.title?.let { "Su título guardado es \"${it.take(120)}\". " } ?: "Para el título, usa el título propio del documento (normalmente en sus primeras líneas); no uses el nombre del archivo si el texto tiene un título real. ") + "\n"
        } ?: "Este es un texto que la persona guardó:\n"
        return what + (if (digest) "Es largo, así que recibes su comienzo y resúmenes de las partes posteriores.\n" else "") +
            "\"\"\"\n$body\n\"\"\"\n" + common(card, includeNote = false, source = body)
    }

    /** A plain name for a link that couldn't be read: "Instagram post", "Post on X", or the site's address. */
    internal fun linkLabel(l: Meta.Link): String {
        val h = l.host.lowercase(Locale.ROOT); val u = (l.finalUrl ?: l.url).lowercase(Locale.ROOT)
        if (l.kind == "AI chat") return l.title ?: "Shared ${l.site ?: "AI"} chat"
        return when {
            "instagram.com" in h -> if ("/reel" in u) "Instagram reel" else "Instagram post"
            h == "x.com" || "twitter.com" in h -> "Post on X"
            "facebook.com" in h || h == "fb.watch" -> if ("/reel" in u || "/watch" in u || "fb.watch" in h) "Facebook video" else "Facebook post"
            "tiktok.com" in h -> "TikTok video"
            "threads.net" in h || "threads.com" in h -> "Threads post"
            "linkedin.com" in h -> "LinkedIn post"
            "reddit.com" in h -> "Reddit post"
            "youtube.com" in h || h == "youtu.be" -> "YouTube video"
            else -> "Link from ${l.host}"
        }
    }

    /** A shared link: what the public page says about itself, or only the shared text when it couldn't be read. */
    private fun linkPrompt(card: Card, l: Meta.Link, withPicture: Boolean): String {
        val facts = listOfNotNull(l.site?.let { "Sitio: $it" }, l.kind?.let { "Tipo: $it" }, l.title?.let { "Título: $it" },
            l.author?.let { "Autor: $it" }, l.description?.let { "Descripción: ${it.take(900)}" }).joinToString("\n")
        val page = if (l.ok && facts.isNotEmpty())
            "Detalles públicos de la página, de sus propias etiquetas de vista previa (pueden estar incompletos):\n$facts\n" +
                (if (withPicture && l.kind == "AI chat") "La imagen es la vista previa propia de ${l.site ?: "el asistente"} de este chat compartido: muestra los primeros mensajes del chat. " +
                    "Lee las palabras escritas en la imagen. El título es la primera línea de ese texto, copiada tal cual (sin emoji). " +
                    "El resumen dice de qué trata la conversación, usando las palabras de la imagen. Nunca describas la pantalla en sí (\"una interfaz de chat\", \"el primer mensaje\").\n"
                else if (withPicture) "La imagen es la vista previa de la página (para una publicación, reel o vídeo, normalmente su portada).\n" else "")
        else "La página no se pudo leer (" + (l.message?.removePrefix("Preview not available: ")?.trimEnd('.') ?: "las vistas previas de enlaces están desactivadas") + "). " +
            "Solo tienes el texto compartido: no adivines qué contiene la página, publicación o vídeo.\n"
        return "La persona compartió un enlace (${l.host}).\n" + page +
            "Texto compartido:\n\"\"\"\n${card.note.take(3000)}\n\"\"\"\n" +
            "Di qué es este enlace (por ejemplo una publicación, reel, vídeo, hilo, artículo o página de producto) y de qué trata, usando solo estos detalles. " +
            "El resumen describe la página en sí (por ejemplo \"Un vídeo de YouTube sobre …\", \"Un artículo de Wikipedia sobre …\"), nunca el acto de compartir: no escribas \"El usuario compartió\", \"La persona compartió\" ni \"un enlace a\". " +
            "No añadas filas para el usuario, la cuenta o la plataforma a menos que los detalles anteriores los nombren.\n" +
            common(card, includeNote = false, source = card.note + "\n" + facts)
    }

    private fun voicePrompt(card: Card, transcript: String): String {
        val fmt = { ms: Long -> "%d:%02d".format(ms / 60000, (ms / 1000) % 60) }
        val windows = keyMomentWindows(card.marks, card.durationMs)
        val marks = if (windows.isEmpty()) "" else
            "\nLa persona marcó momentos importantes mientras grababa. Cada momento clave cubre el audio desde la marca " +
                "hasta ${Limits.KEY_MOMENT_WINDOW_MS / 1000} segundos después (los superpuestos se fusionan): " +
                windows.joinToString(", ") { (a, b) -> "${fmt(a)}-${fmt(b)}" } +
                ". Escribe una entrada de key_moments por cada rango, resumiendo lo que se dijo en él."
        return """Esta es la transcripción automática de una grabación de voz (una nota, una reunión o una conversación). Puede contener errores de reconocimiento.
""" + "\"\"\"\n${transcript.take(9000)}\n\"\"\"\n" + """Incluye también:
- "topics": los temas principales, unas pocas palabras cada uno.
- "key_moments": los momentos que merece la pena recordar, una frase cada uno.$marks
""" + common(card, source = card.note + "\n" + transcript)
    }

    private fun schema(type: String): JSONObject {
        fun str() = JSONObject().put("type", "STRING")
        fun arr(item: JSONObject) = JSONObject().put("type", "ARRAY").put("items", item)
        fun obj(props: JSONObject, vararg req: String) = JSONObject().put("type", "OBJECT").put("properties", props)
            .put("required", JSONArray().apply { req.forEach { put(it) } })
        val props = JSONObject()
            .put("title", str())
            .put("summary", str())
            .put("tags", arr(str()))
            .put("details", arr(obj(JSONObject().put("label", str()).put("value", str()), "label", "value")))
            .put("tasks", arr(obj(
                JSONObject().put("title", str()).put("due", str())
                    .put("autoCreate", JSONObject().put("type", "BOOLEAN")), "title")))
            .put("events", arr(obj(
                JSONObject().put("title", str()).put("start", str()).put("end", str())
                    .put("all_day", JSONObject().put("type", "BOOLEAN")).put("location", str())
                    .put("autoCreate", JSONObject().put("type", "BOOLEAN")), "title", "start")))
            .put("collection_name", str())
        val req = mutableListOf("title", "summary", "tags", "details", "tasks", "events")
        if (type == TYPE_VOICE) {
            props.put("transcript", str()).put("topics", arr(str()))
                .put("action_items", arr(str())).put("key_moments", arr(str()))
            req += listOf("transcript", "topics", "action_items")
        }
        return obj(props, *req.toTypedArray())
    }

    // ---------- helpers ----------

    /**
     * Checks the model's dates against the dates written in the capture's own text (typed notes,
     * documents, voice transcripts, a photo's typed or spoken note). A small model sometimes fills
     * in a date that isn't there, often today's.
     * - A date the text also gives is kept (and gets the text's time when the model left it out).
     * - A date the text doesn't give is replaced by the text's date when there is exactly one, else dropped.
     * - With no date in the text: an event with no date written gets none; a task keeps none.
     * Pictures without their own text can't be checked this way, so the model's dates stay.
     */
    internal class DateCheck(
        private val found: List<WhenFinder.Found>?,
        private val zone: ZoneId,
        private val pictureOnly: Boolean,
        private val captureDay: LocalDate? = null,
        private val hasTimeInText: Boolean = false,
    ) {
        private fun ms(f: WhenFinder.Found) = parseWhen(f.toIso(), zone)

        private fun check(model: String, fillWhenEmpty: Boolean): Pair<Long, Boolean>? {
            val m = parseWhen(model, zone)
            if (found == null) return m?.takeIf { v ->
                captureDay == null || java.time.Instant.ofEpochMilli(v.first).atZone(zone).toLocalDate() != captureDay
            }
            val modelDate = model.trim().take(10).let { s -> runCatching { LocalDate.parse(s) }.getOrNull() }
            val match = found.firstOrNull { it.date == modelDate }
            return when {
                match != null -> if (m != null && m.second && match.time != null) ms(match) else m
                pictureOnly && m != null -> m
                // Si el texto tiene una hora explícita sin fecha ("pon una alarma a las 10") y el modelo dio fecha+hora, conservarla
                found.isEmpty() && hasTimeInText && m != null && !m.second -> m
                found.size == 1 && (m != null || fillWhenEmpty) -> ms(found[0])
                else -> null
            }
        }

        fun event(model: String) = check(model, fillWhenEmpty = true)
        fun task(model: String) = check(model, fillWhenEmpty = false)

        companion object {
            fun forCard(card: Card, transcript: String, zone: ZoneId): DateCheck {
                val text = (card.note + "\n" + transcript).trim()
                val now = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(card.created), zone)
                return when {
                    card.type == TYPE_IMAGE && text.isEmpty() -> DateCheck(null, zone, true, now.toLocalDate(), false)
                    else -> DateCheck(WhenFinder.find(text, now), zone, card.type == TYPE_IMAGE, null, TaskFinder.hasTime(text))
                }
            }
        }
    }

    /** Parses "2026-11-20T14:30", "2026-11-20 14:30", "2026-11-20T9:30" or "2026-11-20"; second = all-day. */
    fun parseWhen(s: String?, zone: ZoneId): Pair<Long, Boolean>? {
        val t = s?.trim().orEmpty()
        if (t.isEmpty()) return null
        return try {
            if (t.length <= 10) {
                LocalDate.parse(t).atStartOfDay(zone).toInstant().toEpochMilli() to true
            } else {
                // Normaliza espacio entre fecha y hora y hora de 1 dígito ("2026-12-19 9:30" -> "2026-12-19T09:30")
                val norm = Regex("""^(\d{4}-\d{2}-\d{2})[T ](\d{1,2}):(\d{2})""")
                    .find(t)
                    ?.let { m -> "${m.groupValues[1]}T${m.groupValues[2].padStart(2, '0')}:${m.groupValues[3]}" }
                    ?: t.take(16)
                LocalDateTime.parse(norm).atZone(zone).toInstant().toEpochMilli() to false
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fmtDate(ms: Long) = java.text.DateFormat.getDateInstance().format(java.util.Date(ms))

    /** Internal so the on-device rule measurement can run it. */
    internal fun jpegBase64(path: String): String {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / sample > Limits.IMAGE_MAX_PX * 2) sample *= 2
        val bmp0 = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw AiException("The image couldn't be read.")
        val rot = try {
            when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (_: Exception) { 0f }
        val scale = minOf(1f, Limits.IMAGE_MAX_PX.toFloat() / maxOf(bmp0.width, bmp0.height))
        val m = Matrix().apply { postScale(scale, scale); postRotate(rot) }
        val bmp = try {
            Bitmap.createBitmap(bmp0, 0, 0, bmp0.width, bmp0.height, m, true)
        } catch (e: Exception) {
            bmp0.recycle(); throw e
        }
        if (bmp !== bmp0) bmp0.recycle()
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            bmp.recycle()
        }
    }

    /** Decodes a picture, honours its EXIF rotation and scales it under [maxSide] and the hard cap; RGB bytes. */
    internal fun loadRgb(path: String, maxSide: Int): Triple<ByteArray, Int, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0) throw AiException("The image couldn't be read.")
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val bmp0 = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw AiException("The image couldn't be read.")
        val rot = try {
            when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (_: Exception) { 0f }
        var scale = minOf(1f, maxSide.toFloat() / maxOf(bmp0.width, bmp0.height))
        val px = bmp0.width * scale * bmp0.height * scale
        if (px > ImagePolicy.HARD_CAP_PIXELS) scale *= Math.sqrt(ImagePolicy.HARD_CAP_PIXELS / px.toDouble()).toFloat()
        val m = Matrix().apply { postScale(scale, scale); postRotate(rot) }
        val bmp = try {
            Bitmap.createBitmap(bmp0, 0, 0, bmp0.width, bmp0.height, m, true)
        } catch (e: Exception) {
            bmp0.recycle(); throw e
        }
        if (bmp !== bmp0) bmp0.recycle()
        return try {
            rgb(bmp)
        } finally {
            bmp.recycle()
        }
    }

    /** RGB bytes (no alpha, transparent areas on white) of a bitmap. */
    internal fun rgb(bmp: Bitmap): Triple<ByteArray, Int, Int> {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h * 3)
        for (i in px.indices) {
            val c = px[i]; val a = (c ushr 24) and 0xff
            fun ch(v: Int) = ((v * a + 255 * (255 - a)) / 255).toByte()
            out[i * 3] = ch((c shr 16) and 0xff); out[i * 3 + 1] = ch((c shr 8) and 0xff); out[i * 3 + 2] = ch(c and 0xff)
        }
        return Triple(out, w, h)
    }

    private fun JSONObject.arrayOf(vararg keys: String): JSONArray? =
        keys.firstNotNullOfOrNull { optJSONArray(it) }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).trim().takeIf { s -> s.isNotEmpty() } }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
