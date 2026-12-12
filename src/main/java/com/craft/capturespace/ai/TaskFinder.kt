package com.craft.capturespace.ai

import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/**
 * Finds the pending tasks a voice note asks for with code, so a small or cut-off model reply
 * can't lose them. Only explicit requests are kept:
 *
 * - a reminder asked for by name ("pon una alarma a las 10", "recuérdame llamar a Ana mañana");
 * - a future date followed by an action ("mañana trabajar en X", "el lunes tengo que pagar la luz").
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
            """presentar|organizar|comenzar|empezar|continuar|actualizar|responder|confirmar)\b"""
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
    private val noon = Regex("""(?i)\b(mediodía|mediodia|medianoche)\b""")

    fun find(text: String, now: LocalDateTime): List<Pending> {
        val out = LinkedHashMap<String, Pending>()
        for (raw in text.split(sentences)) {
            val sentence = raw.trim().trim('-', '*', '"', '“', '”', ' ')
            if (sentence.length < 4) continue
            val date = future.find(sentence)
            val asked = (alarmNoun.containsMatchIn(sentence) &&
                (asks.containsMatchIn(sentence) || timeIn(sentence) != null)) ||
                rememberAsk.containsMatchIn(sentence)
            val pending = when {
                asked -> Pending(title(sentence), due(sentence, now))
                date != null -> {
                    val after = sentence.substring(date.range.last + 1).trim()
                    if (after.isEmpty() || !action.containsMatchIn(after)) continue
                    Pending(title(after, stripLead = true), due(sentence, now))
                }
                else -> continue
            }
            if (pending.title.isNotBlank()) out.putIfAbsent(TextSearch.normalise(pending.title), pending)
        }
        return out.values.toList()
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

    private fun due(sentence: String, now: LocalDateTime): String {
        val found = WhenFinder.find(sentence, now).firstOrNull()
        val date = found?.date
        val time = found?.time ?: timeIn(sentence)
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
