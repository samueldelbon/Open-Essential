package com.craft.capturespace.ai

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Splits long text into parts that fit the model's 4,096-token window with room for the prompt and
 * the reply. 3,500 characters stays under about 2,500 tokens even for scripts that tokenise densely.
 */
object Chunker {
    const val CHUNK_CHARS = 3_500
    const val MAX_CHUNKS = 12

    /** All of [text] in parts of about [size] characters, cut at a paragraph or sentence end where possible. */
    fun split(text: String, size: Int): List<String> {
        val t = text.trim()
        val out = ArrayList<String>()
        var i = 0
        while (i < t.length) {
            var end = minOf(t.length, i + size)
            if (end < t.length) {
                val para = t.lastIndexOf("\n\n", end).takeIf { it > i + size / 2 }
                val sentence = t.lastIndexOf(". ", end).takeIf { it > i + size / 2 }?.plus(1)
                end = para ?: sentence ?: end
            }
            t.substring(i, end).trim().takeIf { it.isNotEmpty() }?.let { out += it }
            i = end
        }
        return out
    }

    fun chunks(text: String): List<String> {
        val t = text.trim()
        if (t.length <= CHUNK_CHARS) return listOf(t)
        val out = ArrayList<String>()
        var i = 0
        while (i < t.length && out.size < MAX_CHUNKS) {
            var end = minOf(t.length, i + CHUNK_CHARS)
            if (end < t.length) {
                val para = t.lastIndexOf("\n\n", end).takeIf { it > i + CHUNK_CHARS / 2 }
                val sentence = t.lastIndexOf(". ", end).takeIf { it > i + CHUNK_CHARS / 2 }?.plus(1)
                end = para ?: sentence ?: end
            }
            out += t.substring(i, end).trim()
            i = end
        }
        if (i < t.length) out[out.size - 1] = out.last() + "\n[The rest of this document (${t.length - i} characters) was not analysed.]"
        return out.filter { it.isNotBlank() }
    }
}

/**
 * Finds places written out in text with code (not the model): street addresses ("221 Baker Street",
 * "12 MG Road") and named venues after "at", "in", "to" or "near" ("at Green Street clinic",
 * "to Central Station"). Only what is literally written is returned; nothing is looked up online.
 */
object PlaceFinder {
    private const val NAME = """(?:[A-Z][\w'&.-]*\s+){1,4}"""
    private const val STREET = """(?:Street|St|Road|Rd|Avenue|Ave|Lane|Ln|Boulevard|Blvd|Drive|Dr|Way|Nagar|Marg|Square|Court|Highway)"""
    private const val VENUE = """(?i:street|road|clinic|hospital|hotel|cafe|café|restaurant|station|airport|mall|park|school|college|university|office|centre|center|cinema|theatre|theater|bank|market|church|temple|mosque|library|museum|stadium|gym|pharmacy|salon)"""
    private val address = Regex("""\b\d{1,5}[A-Za-z]?,?\s+$NAME?$STREET\b\.?""")
    private val venue = Regex("""\b(?:at|in|to|near)\s+(?:the\s+)?($NAME$VENUE)\b""")

    fun find(text: String, limit: Int = 4): List<String> {
        val out = ArrayList<String>()
        fun add(raw: String) {
            val p = raw.trim().trimEnd('.', ',')
            if (p.length < 4) return
            // Keep the longer form when one place is part of another ("Green Street" in "Green Street clinic").
            if (out.any { it.contains(p, true) }) return
            out.removeAll { p.contains(it, true) }
            out += p
        }
        address.findAll(text).forEach { add(it.value) }
        venue.findAll(text).forEach { add(it.groupValues[1]) }
        return out.take(limit)
    }
}

/**
 * Finds when something happens, written in the text, with code (not the model): absolute dates
 * (with or without a year), "today", "tonight", "tomorrow", "day after tomorrow" (and Spanish
 * "hoy", "mañana", "pasado mañana", "esta noche"), weekdays ("Tuesday", "next Tuesday",
 * "el próximo lunes"), and a time near the date ("1pm", "10:30 am", "13:00", "a las 10", "noon",
 * "mediodía"). Relative words count from [now], the moment the capture was made. Used to check the
 * model's dates, which a small model sometimes guesses.
 */
object WhenFinder {
    data class Found(val date: LocalDate, val time: LocalTime?) {
        fun toIso(): String = if (time == null) date.toString() else LocalDateTime.of(date, time).toString().take(16)
    }

    // Nombres y abreviaturas reales de meses (evita falsos positivos como "dice 10", "abre 2", "junta 3")
    private val monthNames =
        "january|jan|enero|ene|february|febrero|feb|march|marzo|mar|april|abril|abr|apr|" +
            "mayo|may|june|junio|jun|july|julio|jul|august|agosto|ago|aug|" +
            "september|septiembre|setiembre|sept|sep|october|octubre|oct|" +
            "november|noviembre|nov|december|diciembre|dic|dec"

    private val days = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    private val shortDays = setOf(
        "mon", "tue", "tues", "wed", "thu", "thur", "thurs", "fri", "sat", "sun",
        "lun", "mar", "mié", "mie", "jue", "vie", "sáb", "sab", "dom",
    )
    private val iso = Regex("""\b(20\d{2})-(\d{1,2})-(\d{1,2})\b""")
    private val dmy = Regex("""\b(\d{1,2})[/.](\d{1,2})[/.](20\d{2})\b""")
    private val dMon = Regex(
        """\b(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+|de\s+)?($monthNames)\.?(?:,?\s+(?:de\s+|del\s+)?(20\d{2}))?\b""",
        RegexOption.IGNORE_CASE,
    )
    private val monD = Regex(
        """\b($monthNames)\.?\s+(\d{1,2})(?:st|nd|rd|th)?\b(?:,?\s+(?:de\s+|del\s+)?(20\d{2}))?""",
        RegexOption.IGNORE_CASE,
    )
    private val rel = Regex(
        """\b(day after tomorrow|pasado\s+mañana|esta\s+mañana|esta\s+tarde|today|tonight|tomorrow|tmrw|hoy|mañana|esta\s+noche)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val morningContext = Regex("""(?i)(?:^|[\s,.;:])(?:de|por|en|a)\s+la\s+$""")
    private val weekday = Regex(
        """\b(?:(next|this|on|coming|próximo|proximo|este|el|la)\s+)?(?:(?:próximo|proximo)\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|lunes|martes|miércoles|miercoles|jueves|viernes|sábado|sabado|domingo|mon|tues?|wed|thurs?|fri|sat|sun|lun|mié|mie|jue|vie|sáb|sab|dom)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val time12 = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(a\.?\s?m\.?|p\.?\s?m\.?)(?![a-z])""", RegexOption.IGNORE_CASE)
    private val time24 = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")
    private val timeRangeOfDay = Regex(
        """\b(?:de\s+|desde\s+)?(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\s*(?:a|al|hasta)\s*(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\s*(?:horas?|hrs?|h)?\s*(?:de\s+la\s+|de\s+)(mañana|manana|tarde|noche)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val timeOfDay = Regex(
        """\b(\d{1,2})(?::(\d{2}))?\s*(?:horas?|hrs?|h)?\s*(?:de\s+la\s+|de\s+)(mañana|manana|tarde|noche)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val timeA = Regex("""\b(?:a\s+las?\s+)(\d{1,2})(?::(\d{2}))?\b""", RegexOption.IGNORE_CASE)
    private val timeH = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(?:h|hrs?|horas?)\b""", RegexOption.IGNORE_CASE)
    private val timeRange = Regex(
        """\b(?:de\s+|desde\s+)?(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\s*(?:a|al|hasta)\s*(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\b(?!\s*(?:días|dias|semanas|meses|años|anos|minutos|segundos|personas|cosas|veces|euros|dólares|dolares|pesos|kg|km|cm|m|páginas|paginas)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val noon = Regex("""\b(noon|midday|midnight|mediodía|mediodia|medianoche)\b""", RegexOption.IGNORE_CASE)

    fun isMorningMañana(text: String, matchStart: Int): Boolean {
        val prefix = text.substring(maxOf(0, matchStart - 12), matchStart)
        return morningContext.containsMatchIn(prefix)
    }

    fun find(text: String, now: LocalDateTime, limit: Int = 6): List<Found> =
        scan(text, now).map { it.first }.distinct().take(limit)

    fun hints(text: String, now: LocalDateTime, limit: Int = 6): String =
        scan(text, now).distinctBy { it.first }.take(limit).joinToString("; ") { (f, phrase) ->
            "\"$phrase\" = " + f.date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH)) +
                (f.time?.let { ", " + it.toString() } ?: "")
        }

    private fun scan(text: String, now: LocalDateTime): List<Pair<Found, String>> {
        val today = now.toLocalDate()
        val explicitDates = ArrayList<Pair<IntRange, LocalDate>>()
        val dates = ArrayList<Pair<IntRange, LocalDate>>()
        fun add(r: IntRange, d: LocalDate?, explicit: Boolean = false) {
            if (d != null && dates.none { it.first.first <= r.last && r.first <= it.first.last }) {
                dates += r to d
                if (explicit) explicitDates += r to d
            }
        }
        fun safe(y: Int, m: Int, d: Int) = try { LocalDate.of(y, m, d) } catch (_: Exception) { null }
        fun mon(s: String) = when (s.lowercase(Locale.ROOT).take(3)) {
            "jan", "ene" -> 1; "feb" -> 2; "mar" -> 3; "apr", "abr" -> 4
            "may" -> 5; "jun" -> 6; "jul" -> 7; "aug", "ago" -> 8
            "sep", "set" -> 9; "oct" -> 10; "nov" -> 11; "dec", "dic" -> 12
            else -> 0
        }
        fun dayIndex(w: String): Int = when (w) {
            "lunes", "lun" -> 0; "martes", "mar" -> 1
            "miércoles", "miercoles", "mié", "mie" -> 2; "jueves", "jue" -> 3
            "viernes", "vie" -> 4; "sábado", "sabado", "sáb", "sab" -> 5
            "domingo", "dom" -> 6
            else -> days.indexOfFirst { it.startsWith(w.take(3)) }
        }
        fun upcoming(m: Int, d: Int): LocalDate? =
            safe(today.year, m, d)?.let { if (it < today) safe(today.year + 1, m, d) else it }

        iso.findAll(text).forEach {
            add(it.range, safe(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()), explicit = true)
        }
        dmy.findAll(text).forEach {
            add(it.range, safe(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1].toInt()), explicit = true)
        }
        dMon.findAll(text).forEach { m ->
            val y = m.groupValues[3]; val mo = mon(m.groupValues[2]); val d = m.groupValues[1].toInt()
            add(m.range, if (y.isNotEmpty()) safe(y.toInt(), mo, d) else upcoming(mo, d), explicit = true)
        }
        monD.findAll(text).forEach { m ->
            val y = m.groupValues[3]; val mo = mon(m.groupValues[1]); val d = m.groupValues[2].toInt()
            add(m.range, if (y.isNotEmpty()) safe(y.toInt(), mo, d) else upcoming(mo, d), explicit = true)
        }
        rel.findAll(text).forEach { m ->
            val word = m.groupValues[1].lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
            if (word == "mañana" && isMorningMañana(text, m.range.first)) return@forEach
            add(
                m.range,
                when (word) {
                    "today", "tonight", "hoy", "esta mañana", "esta tarde", "esta noche" -> today
                    "day after tomorrow", "pasado mañana" -> today.plusDays(2)
                    else -> today.plusDays(1)
                },
            )
        }
        weekday.findAll(text).forEach { m ->
            val w = m.groupValues[2].lowercase(Locale.ROOT)
            if (w in shortDays && m.groupValues[1].isEmpty()) return@forEach
            // Si el día de la semana precede inmediatamente a una fecha explícita ("viernes 20 de noviembre"), no duplicar
            if (explicitDates.any { (er, _) -> er.first in (m.range.last + 1)..(m.range.last + 4) }) return@forEach
            val idx = dayIndex(w)
            if (idx < 0) return@forEach
            var ahead = (idx + 1 - today.dayOfWeek.value + 7) % 7
            if (ahead == 0) ahead = 7
            add(m.range, today.plusDays(ahead.toLong()))
        }

        val times = ArrayList<Pair<IntRange, LocalTime>>()
        fun addTime(range: IntRange, time: LocalTime) {
            if (times.none { it.first.first <= range.last && range.first <= it.first.last }) times += range to time
        }
        fun applyPeriod(rawHour: Int, period: String): Int = when (period.lowercase(Locale.ROOT)) {
            "noche" -> if (rawHour == 12) 0 else if (rawHour in 1..11) rawHour + 12 else rawHour
            "tarde" -> if (rawHour in 1..11) rawHour + 12 else rawHour
            else -> rawHour
        }

        time12.findAll(text).forEach { m ->
            var h = m.groupValues[1].toInt(); val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 1..12 || min > 59) return@forEach
            val pm = m.groupValues[3].lowercase(Locale.ROOT).replace(Regex("\\s+"), "").startsWith("p")
            if (pm && h != 12) h += 12
            if (!pm && h == 12) h = 0
            addTime(m.range, LocalTime.of(h, min))
        }
        time24.findAll(text).forEach { m ->
            addTime(m.range, LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt()))
        }
        // "de 2 a 4 de la tarde" -> usa la hora de inicio (14:00) y ocupa todo el rango para que timeOfDay no robe las 16:00
        timeRangeOfDay.findAll(text).forEach { m ->
            val h1 = m.groupValues[1].toInt(); val min1 = m.groupValues[2].ifEmpty { "0" }.toInt()
            val h2 = m.groupValues[3].toInt(); val min2 = m.groupValues[4].ifEmpty { "0" }.toInt()
            if (h1 !in 1..12 || h2 !in 1..12 || min1 > 59 || min2 > 59) return@forEach
            val period = m.groupValues[5]
            var startH = applyPeriod(h1, period)
            // Caso "de 10 a 2 de la tarde": si el inicio parece de mañana (10 > 2), mantener 10:00
            if (period.equals("tarde", true) && h1 > h2 && h1 in 7..11) startH = h1
            addTime(m.range, LocalTime.of(startH, min1))
        }
        timeOfDay.findAll(text).forEach { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 1..12 || min > 59) return@forEach
            addTime(m.range, LocalTime.of(applyPeriod(h, m.groupValues[3]), min))
        }
        timeA.findAll(text).forEach { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 0..23 || min > 59) return@forEach
            addTime(m.range, LocalTime.of(h, min))
        }
        timeH.findAll(text).forEach { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 0..23 || min > 59) return@forEach
            addTime(m.range, LocalTime.of(h, min))
        }
        timeRange.findAll(text).forEach { m ->
            val h1 = m.groupValues[1].toInt(); val min1 = m.groupValues[2].ifEmpty { "0" }.toInt()
            val h2 = m.groupValues[3].toInt(); val min2 = m.groupValues[4].ifEmpty { "0" }.toInt()
            if (h1 !in 0..23 || h2 !in 0..23 || min1 > 59 || min2 > 59) return@forEach
            addTime(m.range, LocalTime.of(h1, min1))
        }
        noon.findAll(text).forEach { m ->
            val word = m.value.lowercase(Locale.ROOT)
            addTime(m.range, if (word == "midnight" || word == "medianoche") LocalTime.MIDNIGHT else LocalTime.NOON)
        }

        dates.sortBy { it.first.first }
        return dates.mapIndexed { idx, (r, d) ->
            val prevEnd = dates.getOrNull(idx - 1)?.first?.last ?: -1
            val nextStart = dates.getOrNull(idx + 1)?.first?.first ?: Int.MAX_VALUE
            val near = times.filter { (tr, _) -> tr.first > prevEnd && tr.last < nextStart }
                .map { it to minOf(kotlin.math.abs(it.first.first - r.last), kotlin.math.abs(r.first - it.first.last)) }
                .filter { it.second <= 80 }
                .minByOrNull { it.second }?.first
            val span = if (near == null) r else minOf(r.first, near.first.first)..maxOf(r.last, near.first.last)
            Found(d, near?.second) to text.substring(span.first, span.last + 1).replace(Regex("\\s+"), " ")
        }
    }
}
/** Finds explicit dates in text with code (not the model), shown as yyyy-MM-dd. */
object DateFinder {
    private val iso = Regex("""\b(20\d{2})-(\d{1,2})-(\d{1,2})\b""")
    private val dmy = Regex("""\b(\d{1,2})[/.](\d{1,2})[/.](20\d{2})\b""")
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val dMonY = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\.?,?\s+(20\d{2})\b""", RegexOption.IGNORE_CASE)
    private val monDY = Regex("""\b(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(20\d{2})\b""", RegexOption.IGNORE_CASE)

    fun find(text: String, limit: Int = 6): List<String> {
        val out = LinkedHashSet<String>()
        fun add(y: Int, m: Int, d: Int) {
            try { out += LocalDate.of(y, m, d).format(DateTimeFormatter.ISO_LOCAL_DATE) } catch (_: Exception) {}
        }
        fun mon(s: String) = months.indexOf(s.lowercase(Locale.ROOT).take(3)) + 1
        iso.findAll(text).forEach { add(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }
        // Day first, as in India and most of the world; impossible days are dropped.
        dmy.findAll(text).forEach { add(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1].toInt()) }
        dMonY.findAll(text).forEach { add(it.groupValues[3].toInt(), mon(it.groupValues[2]), it.groupValues[1].toInt()) }
        monDY.findAll(text).forEach { add(it.groupValues[3].toInt(), mon(it.groupValues[1]), it.groupValues[2].toInt()) }
        return out.take(limit)
    }
}
