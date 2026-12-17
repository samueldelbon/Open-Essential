package com.craft.capturespace.ai

import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/**
 * Finds the pending tasks a voice note asks for with code, so a small or cut-off model reply
 * can't lose them. Only explicit requests are kept:
 *
 * - a reminder asked for by name ("pon una alarma a las 10", "recuérdame llamar a Ana mañana");
 * - a future date next to an action or commitment, in either order ("mañana trabajar en X",
 *   "el lunes tengo que pagar la luz", "pagar el domingo");
 * - a schedule with a time range ("el domingo 10 a 18", "trabajar el domingo de 10 a 18").
 *
 * The result has the same shape as the model's "tasks" entries and is stored as a suggestion:
 * nothing is created and no reminder is set until the person taps "Añadir".
 */
object TaskFinder {
    /**
     * [due] is an ISO date or date/time, or "" when the note gives no date and no time.
     * [autoCreate] is true only when the text explicitly asks for the reminder/task/event
     * ("recuérdame…", "crea un recordatorio…", "agenda…"); an implicit mention is false.
     */
    data class Pending(
        val title: String,
        val due: String,
        val autoCreate: Boolean = false,
        /** "event" when the item is an appointment/reminder with an explicit command, else "task". */
        val kind: String = "task",
    )

    private val sentences = Regex("""(?<=[.!?;])\s+|\n+""")
    private val future = Regex(
        """(?i)\b(pasado\s+mañana|esta\s+mañana|esta\s+tarde|mañana|hoy|esta\s+noche|el\s+(?:próximo\s+|proximo\s+)?(lunes|martes|miércoles|miercoles|jueves|viernes|sábado|sabado|domingo))\b"""
    )
    private val action = Regex(
        """(?i)\b(tengo\s+que|tienes\s+que|hay\s+que|debo|debería|deberia|voy\s+a|vamos\s+a|quiero|necesito|""" +
            """trabajar|hacer|llamar|comprar|enviar|escribir|ir\s+a|ir\s+al|recoger|pagar|reservar|preparar|""" +
            """terminar|revisar|estudiar|limpiar|cocinar|hablar|mandar|buscar|reunirme|visitar|entregar|""" +
            """presentar|organizar|comenzar|empezar|continuar|actualizar|responder|confirmar|""" +
            """turno|turnos|cita|reunión|reunion|clase|clases|guardia|entrenamiento|partido|examen|compromiso|evento)\b"""
    )
    private val asks = Regex(
        """(?i)\b(pon(?:me|er|ga)?|crea(?:me)?|añade|anade|agrega|programa|establece|recuérdame|recuerdame|recordar|avísame|avisame|""" +
            """guarda(?:me)?|guardo|guardar|anota(?:me)?|anoto|anotar|apunta(?:me)?|apunto|apuntar)\b"""
    )
    private val rememberAsk = Regex("""(?i)\b(recuérdame|recuerdame|recordatorio|avísame|avisame)\b""")
    /** Explicit command to create something, not just a mention of a date or a plan. */
    private val explicitCommand = Regex(
        """(?i)(?:\b(?:recuérdame|recuerdame|recordarme|que\s+me\s+recuerdes|avísame|avisame|agéndame|agendame|agéndalo|agendalo|""" +
            """agéndala|agendala|agéndalos|agendalos|agéndalas|agendalas|""" +
            """guárdalo|guardalo|guárdala|guardala|anótalo|anotalo|anótala|anotala|apúntalo|apuntalo|apúntala|apuntala|""" +
            """recuérdalo|recordalo|recuérdala|recordala|agendar)\b|""" +
            """(?:^|[.!?;]\s*|\b(?:por\s+favor|oye|vale)\s+)agenda\b|""" +
            """\b(?:crea|crear|créame|creame|añade|anade|añádeme|anádeme|agrega|agrégame|agregame|pon|ponme|programa|programame|""" +
            """guarda|guardo|guardar|guárdame|guardame|anota|anoto|anotar|anótame|anotame|apunta|apunto|apuntar|apúntame|apuntame)\b""" +
            """(?:\s+\S+){0,3}?\s+(?:recordatorio|tarea|evento|cita|reunión|reunion|alarma|aviso)\b)"""
    )
    /** A command that points back to something already said ("tengo un turno…, agéndalo"). */
    private val anaphoricCommand = Regex(
        """(?i)\b(?:agéndalo|agendalo|agéndala|agendala|agéndalos|agendalos|agéndalas|agendalas|""" +
            """guárdalo|guardalo|guárdala|guardala|anótalo|anotalo|anótala|anotala|apúntalo|apuntalo|apúntala|apuntala|""" +
            """recuérdalo|recordalo|recuérdala|recordala)\b"""
    )
    private val eventNoun = Regex(
        """(?i)\b(turno|turnos|cita|citas|reunión|reunion|reuniones|evento|eventos|clase|clases|guardia|entrenamiento|""" +
            """partido|examen|compromiso|reserva|entrevista|recordatorio|alarma|aviso)\b"""
    )
    private val notifyAsk = Regex("""(?i)\b(avísame|avisame)\b""")
    private val commandTitle = Regex(
        """(?i)^(?:crea(?:me)?|crear|añade(?:me)?|anade(?:me)?|añadir|agrega(?:me)?|agregar|pon(?:me)?|poner|programa(?:me)?|""" +
            """guarda(?:me)?|guardo|guardar|guárdame|guardame|anota(?:me)?|anoto|anotar|anótame|anotame|apunta(?:me)?|apunto|apuntar|apúntame|apuntame|""" +
            """agendar|agenda|agéndame|agendame|reserva(?:me)?)\s+""" +
            """(?:(?:un|una|el|la|mi)\s+)?(?:recordatorio|tarea|evento|cita|reunión|reunion|alarma|aviso)\s*""" +
            """(?:(?:de|del|para|que)\s*[:\-]?\s*)?"""
    )
    /** A sentence that is only the command wrapper ("Guardo un evento de", "Anota un recordatorio"). */
    private val commandIntro = Regex(
        """(?i)^(?:(?:oye|eh|vale|bueno|por\s+favor)[, ]+)?(?:""" +
            """(?:recuérdame|recuerdame|recordarme|avísame|avisame|agéndame|agendame|agenda)\b(?:\s+(?:que|de|para))?\s*""" +
            """|(?:crea(?:me)?|crear|añade(?:me)?|anade(?:me)?|añadir|agrega(?:me)?|agregar|pon(?:me)?|poner|programa(?:me)?|""" +
            """guarda(?:me)?|guardo|guardar|guárdame|guardame|anota(?:me)?|anoto|anotar|anótame|anotame|apunta(?:me)?|apunto|apuntar|apúntame|apuntame)\s+""" +
            """(?:(?:un|una|el|la|mi)\s+)?(?:recordatorio|tarea|evento|cita|reunión|reunion|alarma|aviso)\s*(?:(?:de|del|para|que|a)\b)?\s*""" +
            """|(?:recuérdame|recuerdame|recordarme|avísame|avisame)\s+""" +
            """)(?:[.!?;,:]|\s)*$"""
    )
    private val alarmNoun = Regex("""(?i)\b(alarma|recordatorio)\b""")
    private val timeA = Regex("""(?i)\b(?:a\s+las?\s+)(\d{1,2})(?::(\d{2}))?\b""")
    private val timeH = Regex("""(?i)\b(\d{1,2})(?::(\d{2}))?\s*(?:h|hrs?|horas?)\b""")
    /** "10 de la noche" = 22:00, "10 de la tarde" = 22:00, "10 de la mañana" = 10:00. */
    private val timeOfDay = Regex(
        """(?i)\b(\d{1,2})(?::(\d{2}))?\s*(?:horas?|hrs?|h)?\s*(?:de\s+la\s+|de\s+)(mañana|manana|tarde|noche)\b"""
    )
    private val timePm = Regex("""(?i)\b(\d{1,2})(?::(\d{2}))?\s*(a\.?\s?m\.?|p\.?\s?m\.?)\b""")
    private val clock = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")
    /** "10 a 18", "de 10 a 18", "desde las 10 hasta las 18": the start time is the task's due. */
    private val timeRange = Regex(
        """(?i)\b(?:de\s+|desde\s+)?(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\s*(?:a|al|hasta)\s*(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\b"""
    )
    private val noon = Regex("""(?i)\b(mediodía|mediodia|medianoche)\b""")

    fun find(text: String, now: LocalDateTime): List<Pending> {
        val out = LinkedHashMap<String, Pending>()
        val parts = text.split(sentences).map { it.trim().trim('-', '*', '"', '“', '”', ' ') }
        // "Tengo un turno… . Agéndalo": a standalone anaphoric command applies to the item before it.
        val anaphoraAt = parts.indexOfFirst { p ->
            anaphoricCommand.containsMatchIn(p) && p.replace(anaphoricCommand, "").trim { it in " .,;:!?-" }.isEmpty()
        }
        for ((index, sentence) in parts.withIndex()) {
            if (sentence.length < 4) continue
            val explicit = explicitCommand.containsMatchIn(sentence) ||
                (anaphoraAt > index && future.find(sentence) != null)
            val date = future.find(sentence)
            val asked = (alarmNoun.containsMatchIn(sentence) &&
                (asks.containsMatchIn(sentence) || timeIn(sentence) != null)) ||
                rememberAsk.containsMatchIn(sentence)
            val pending = when {
                asked -> Pending(title(sentence), due(sentence, now, nearbyTime(parts, index)), explicit)
                date != null -> {
                    val before = sentence.substring(0, date.range.first).trim()
                    val after = sentence.substring(date.range.last + 1).trim()
                    val actionBefore = action.containsMatchIn(before)
                    val actionAfter = action.containsMatchIn(after)
                    // A schedule with a full time range ("el domingo 10 a 18") is a commitment
                    // even when the sentence has no verb.
                    val schedule = timeRange.containsMatchIn(sentence)
                    val time = nearbyTime(parts, index)
                    when {
                        actionAfter -> Pending(title(after, stripLead = true), due(sentence, now, time), explicit)
                        actionBefore -> Pending(title(before, stripLead = true), due(sentence, now, time), explicit)
                        schedule -> Pending(title(sentence), due(sentence, now, time), explicit)
                        else -> continue
                    }
                }
                else -> continue
            }
            if (pending.title.isNotBlank() && !isCommandIntro(pending.title)) {
                val kind = if (pending.autoCreate && pending.due.isNotBlank() &&
                    (eventNoun.containsMatchIn(sentence) || anaphoricCommand.containsMatchIn(sentence) ||
                        notifyAsk.containsMatchIn(sentence))
                ) "event" else "task"
                out.putIfAbsent(TextSearch.normalise(pending.title), pending.copy(kind = kind))
            }
        }
        return out.values.toList()
    }

    /** True for a leftover command wrapper such as "Guardo un evento de" with no real content. */
    fun isCommandIntro(text: String): Boolean = commandIntro.matches(text.trim())

    /** True when the title names an appointment, event or reminder. */
    fun isEventLike(text: String): Boolean = eventNoun.containsMatchIn(text)

    /**
     * A picture's notes often put the date in one line ("Turno del domingo") and the hours in the
     * next one ("10 a 18"). Use a time from an adjacent line only when that line has no date of
     * its own, so two different appointments are never mixed.
     */
    private fun nearbyTime(parts: List<String>, index: Int): LocalTime? {
        timeIn(parts[index])?.let { return it }
        val prev = parts.getOrNull(index - 1)?.takeIf { it.isNotBlank() && future.find(it) == null }
        val next = parts.getOrNull(index + 1)?.takeIf { it.isNotBlank() && future.find(it) == null }
        return prev?.let(::timeIn) ?: next?.let(::timeIn)
    }

    /** True when the text explicitly asks to create a reminder, task or event. */
    fun hasExplicitCommand(text: String): Boolean =
        text.split(sentences).any { explicitCommand.containsMatchIn(it) }

    /**
     * True when the text has an explicit creation command in a sentence that names this item.
     * Used to validate the model's autoCreate flag on a clean title.
     */
    fun isExplicitFor(text: String, title: String): Boolean {
        if (!hasExplicitCommand(text)) return false
        val words = TextSearch.normalise(title).split(' ').filter { it.length > 2 }
        if (words.isEmpty()) return true
        val sourceWords = TextSearch.normalise(text).split(' ')
        if (words.any { w -> sourceWords.any { s -> s == w || TextSearch.stem(s) == TextSearch.stem(w) } }) return true
        // "Tengo un turno con el dentista. Agéndalo.": the command may be in another sentence and
        // the clean title can paraphrase the content, but the text still names the event.
        return text.split(sentences).any { anaphoricCommand.containsMatchIn(it) } && eventNoun.containsMatchIn(text)
    }

    /** Removes the command phrase from a model title ("Recuérdame llamar a Ana" -> "Llamar a Ana"). */
    fun cleanCommandTitle(raw: String): String {
        val original = raw.trim().trimEnd('.', '!', '?', ';', ',', ':')
        if (original.isEmpty() || isCommandIntro(original)) return ""
        val cleaned = title(original, fallbackOriginal = false)
        return if (cleaned.isBlank() || isCommandIntro(cleaned)) "" else cleaned
    }

    private fun title(raw: String, stripLead: Boolean = false, fallbackOriginal: Boolean = true): String {
        val original = raw.trim().trimEnd('.', '!', '?', ';', ',', ':')
        var t = original
        t = t.replace(Regex("""(?i)^(oye|eh|vale|bueno|por\s+favor)[, ]+"""), "")
        t = t.replace(Regex("""(?i)^(recuérdame|recuerdame|recordarme|avísame|avisame)\s+(?:que\s+)?(?:me\s+recuerdes\s+)?(?:que\s+)?(?:me\s+)?(?=(?:de|para)\s+)"""), "")
        t = t.replace(Regex("""(?i)^(recuérdame|recuerdame|que\s+me\s+recuerdes|recordarme|avísame|avisame)\s+(?:que\s+)?(?:me\s+)?(?:de|para)\s+"""), "")
        t = t.replace(Regex("""(?i)^(recuérdame|recuerdame|que\s+me\s+recuerdes|recordarme|avísame|avisame)\s+(?:que\s+)?"""), "")
        t = t.replace(commandTitle, "")
        t = t.replace(Regex("""(?i)^(agenda|agéndame|agendame|agéndalo|agendalo|agéndala|agendala)\s+(?:que\s+|de\s+|para\s+)?(?:me\s+)?(?=(?:un|una|el|la|mi)\s+(?:recordatorio|tarea|evento|cita|reunión|reunion|alarma)\b)"""), "")
        t = t.replace(Regex("""(?i)^(agenda|agéndame|agendame|agéndalo|agendalo|agéndala|agendala)\s+"""), "")
        // "a las 17:00 horas tengo un turno…": drop the time wrapper including the trailing "horas".
        t = t.replace(
            Regex("""(?i)^(?:a\s+las?\s+|a\s+la\s+)(?:\d{1,2}(?::\d{2})?|una)\s*(?:horas?|hrs?|h)?\s*(?:de\s+la\s+(?:mañana|manana|tarde|noche))?\s*"""),
            "",
        )
        // Transcribed lead-in residue ("Horas tengo un turno…").
        t = t.replace(Regex("""(?i)^(?:horas?|hrs?)[, ]+"""), "")
        t = t.replace(Regex("""(?i)^(?:tengo|tienes)\s+(?:(?:un|una)\s+)?(?=(?:turno|turnos|cita|citas|reunión|reunion|evento|eventos|clase|clases|guardia|entrenamiento|partido|examen|compromiso|reserva|entrevista)\b)"""), "")
        if (stripLead) {
            t = t.replace(
                Regex("""(?i)^(tengo\s+que|tienes\s+que|hay\s+que|debo|debería|deberia|voy\s+a|vamos\s+a|quiero|necesito)\s+"""),
                "",
            )
        }
        // Trailing commands ("… agéndalo", "… guárdalo, por favor") are wrappers, not content.
        t = t.replace(
            Regex("""(?i)(?:[\s,.;:\-]+\b(?:agéndalo|agendalo|agéndala|agendala|agéndalos|agendalos|guárdalo|guardalo|guárdala|guardala|anótalo|anotalo|anótala|anotala|apúntalo|apuntalo|apúntala|apuntala|recuérdalo|recordalo|avísame|avisame|por\s+favor)\b)+[\s,.;:\-]*$"""),
            "",
        )
        // A time-of-day phrase left alone after removing the command ("de la noche") is residue.
        t = t.replace(Regex("""(?i)^(?:de\s+la\s+)?(?:mañana|manana|tarde|noche)[\s,.;:\-]*$"""), "")
        t = t.replace(Regex("""\s+"""), " ").trim()
        // Any connector left alone after the command ("Guardo un evento de") is residue, not a title.
        if (t.matches(Regex("""(?i)^(de|del|para|que|a)(?:\s+[:\-])?[\s:,-]*$"""))) t = ""
        // "Pon una alarma a las 10": removing the command and time leaves nothing useful; keep the
        // noun ("Alarma") rather than the whole command phrase.
        if (t.isBlank() && fallbackOriginal) {
            t = Regex("""(?i)\b(recordatorio|alarma|evento|cita|reunión|reunion|tarea|aviso)\b""")
                .find(original)?.value ?: original
        }
        if (t.length > 140) t = t.take(140).substringBeforeLast(' ').trimEnd() + "…"
        return if (t.isBlank()) "" else t.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
    }

    private fun due(sentence: String, now: LocalDateTime, nearbyTime: LocalTime? = null): String {
        val found = WhenFinder.find(sentence, now).firstOrNull()
        val date = found?.date
        // timeIn reads PM phrases ("10 de la noche" = 22:00) before any plain hour fallback.
        val time = timeIn(sentence) ?: found?.time ?: nearbyTime
        return when {
            date != null && time != null -> LocalDateTime.of(date, time).toString().take(16)
            date != null -> date.toString()
            time != null -> {
                val at = LocalDateTime.of(now.toLocalDate(), time)
                (if (at.isAfter(now)) at else at.plusDays(1)).toString().take(16)
            }
            else -> ""
        }
    }

    private fun timeIn(text: String): LocalTime? {
        clock.find(text)?.let { m ->
            return time(m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
        timeOfDay.find(text)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 1..12 || min > 59) return null
            when (m.groupValues[3].lowercase(Locale.ROOT)) {
                "noche" -> h = if (h == 12) 0 else h + 12
                "tarde" -> if (h in 1..11) h += 12
                "mañana", "manana" -> h = if (h == 12) 12 else h
            }
            return time(h, min)
        }
        timeRange.find(text)?.let { m ->
            return time(m.groupValues[1].toInt(), m.groupValues[2].ifEmpty { "0" }.toInt())
        }
        timeA.find(text)?.let { m ->
            return time(m.groupValues[1].toInt(), m.groupValues[2].ifEmpty { "0" }.toInt())
        }
        timePm.find(text)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 1..12 || min > 59) return null
            val pm = m.groupValues[3].lowercase(Locale.ROOT).startsWith("p")
            if (pm && h != 12) h += 12
            if (!pm && h == 12) h = 0
            return time(h, min)
        }
        timeH.find(text)?.let { m ->
            return time(m.groupValues[1].toInt(), m.groupValues[2].ifEmpty { "0" }.toInt())
        }
        noon.find(text)?.let { m ->
            return if (m.value.lowercase(Locale.ROOT).contains("noche")) LocalTime.MIDNIGHT else LocalTime.NOON
        }
        return null
    }

    private fun time(hour: Int, minute: Int): LocalTime? =
        if (hour in 0..23 && minute in 0..59) LocalTime.of(hour, minute) else null
}
