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
    /** [due] is an ISO date or date/time, or "" when the note gives no date and no time. */
    data class Pending(val title: String, val due: String)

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
        """(?i)\b(pon(?:me|er|ga)?|crea(?:me)?|añade|agrega|programa|establece|recuérdame|recuerdame|recordar)\b"""
    )
    private val rememberAsk = Regex("""(?i)\b(recuérdame|recuerdame|recordatorio)\b""")
    private val alarmNoun = Regex("""(?i)\b(alarma|recordatorio)\b""")
    private val timeA = Regex("""(?i)\b(?:a\s+las?\s+)(\d{1,2})(?::(\d{2}))?\b""")
    private val timeH = Regex("""(?i)\b(\d{1,2})(?::(\d{2}))?\s*(?:h|hrs?|horas?)\b""")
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
        for ((index, sentence) in parts.withIndex()) {
            if (sentence.length < 4) continue
            val date = future.find(sentence)
            val asked = (alarmNoun.containsMatchIn(sentence) &&
                (asks.containsMatchIn(sentence) || timeIn(sentence) != null)) ||
                rememberAsk.containsMatchIn(sentence)
            val pending = when {
                asked -> Pending(title(sentence), due(sentence, now, nearbyTime(parts, index)))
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
                        actionAfter -> Pending(title(after, stripLead = true), due(sentence, now, time))
                        actionBefore -> Pending(title(before, stripLead = true), due(sentence, now, time))
                        schedule -> Pending(title(sentence), due(sentence, now, time))
                        else -> continue
                    }
                }
                else -> continue
            }
            if (pending.title.isNotBlank()) out.putIfAbsent(TextSearch.normalise(pending.title), pending)
        }
        return out.values.toList()
    }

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

    private fun title(raw: String, stripLead: Boolean = false): String {
        var t = raw.trim().trimEnd('.', '!', '?', ';', ',', ':')
        t = t.replace(Regex("""(?i)^(oye|eh|vale|bueno|por\s+favor)[, ]+"""), "")
        t = t.replace(Regex("""(?i)^(recuérdame|recuerdame|que\s+me\s+recuerdes|recordarme)\s+"""), "")
        t = t.replace(Regex("""(?i)^(?:a\s+las?\s+\d{1,2}(?::\d{2})?|a\s+la\s+una)\s+"""), "")
        if (stripLead) {
            t = t.replace(
                Regex("""(?i)^(tengo\s+que|tienes\s+que|hay\s+que|debo|debería|deberia|voy\s+a|vamos\s+a|quiero|necesito)\s+"""),
                "",
            )
        }
        t = t.replace(Regex("""\s+"""), " ").trim()
        if (t.length > 140) t = t.take(140).substringBeforeLast(' ').trimEnd() + "…"
        return t.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
    }

    private fun due(sentence: String, now: LocalDateTime, nearbyTime: LocalTime? = null): String {
        val found = WhenFinder.find(sentence, now).firstOrNull()
        val date = found?.date
        val time = found?.time ?: nearbyTime ?: timeIn(sentence)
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
