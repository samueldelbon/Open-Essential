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

    private val monthNames = "jan|ene|feb|mar|apr|abr|may|jun|jul|aug|ago|sep|sept|oct|nov|dec|dic"
    private val days = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    private val shortDays = setOf(
        "mon", "tue", "tues", "wed", "thu", "thur", "thurs", "fri", "sat", "sun",
        "lun", "mar", "mié", "mie", "jue", "vie", "sáb", "sab", "dom",
    )
    private val iso = Regex("""\b(20\d{2})-(\d{1,2})-(\d{1,2})\b""")
    private val dmy = Regex("""\b(\d{1,2})[/.](\d{1,2})[/.](20\d{2})\b""")
    private val dMon = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+|de\s+)?($monthNames)[a-z]*\.?(?:,?\s+(20\d{2}))?\b""", RegexOption.IGNORE_CASE)
    private val monD = Regex("""\b($monthNames)[a-z]*\.?\s+(\d{1,2})(?:st|nd|rd|th)?\b(?:,?\s+(20\d{2}))?""", RegexOption.IGNORE_CASE)
    private val rel = Regex("""\b(day after tomorrow|pasado\s+mañana|esta\s+mañana|esta\s+tarde|today|tonight|tomorrow|tmrw|hoy|mañana|esta\s+noche)\b""", RegexOption.IGNORE_CASE)
    private val weekday = Regex("""\b(?:(next|this|on|coming|próximo|proximo|este|el|la)\s+)?(?:(?:próximo|proximo)\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|lunes|martes|miércoles|miercoles|jueves|viernes|sábado|sabado|domingo|mon|tues?|wed|thurs?|fri|sat|sun|lun|mié|mie|jue|vie|sáb|sab|dom)\b""", RegexOption.IGNORE_CASE)
    private val time12 = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(a\.?\s?m\.?|p\.?\s?m\.?)(?![a-z])""", RegexOption.IGNORE_CASE)
    private val time24 = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")
    /** "10 de la noche" = 22:00, never 10:00. */
    private val timeOfDay = Regex(
        """\b(\d{1,2})(?::(\d{2}))?\s*(?:horas?|hrs?|h)?\s*(?:de\s+la\s+|de\s+)(mañana|manana|tarde|noche)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val timeA = Regex("""\b(?:a\s+las?\s+)(\d{1,2})(?::(\d{2}))?\b""", RegexOption.IGNORE_CASE)
    private val timeH = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(?:h|hrs?|horas?)\b""", RegexOption.IGNORE_CASE)
    private val timeRange = Regex(
        """\b(?:de\s+|desde\s+)?(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\s*(?:a|al|hasta)\s*(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\b""",
        RegexOption.IGNORE_CASE,
    )
    private val noon = Regex("""\b(noon|midday|midnight|mediodía|mediodia|medianoche)\b""", RegexOption.IGNORE_CASE)

    fun find(text: String, now: LocalDateTime, limit: Int = 6): List<Found> = scan(text, now).map { it.first }.distinct().take(limit)

    /**
     * The same, with the words each date was read from, for the prompt:
     * "next Tuesday at 1pm" = Tuesday, 24 November 2026, 13:00.
     */
    fun hints(text: String, now: LocalDateTime, limit: Int = 6): String =
        scan(text, now).distinctBy { it.first }.take(limit).joinToString("; ") { (f, phrase) ->
            "\"$phrase\" = " + f.date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH)) +
                (f.time?.let { ", " + it.toString() } ?: "")
        }

    private fun scan(text: String, now: LocalDateTime): List<Pair<Found, String>> {
        val today = now.toLocalDate()
        val dates = ArrayList<Pair<IntRange, LocalDate>>()
        fun add(r: IntRange, d: LocalDate?) { if (d != null && dates.none { it.first.first <= r.last && r.first <= it.first.last }) dates += r to d }
        fun safe(y: Int, m: Int, d: Int) = try { LocalDate.of(y, m, d) } catch (_: Exception) { null }
        fun mon(s: String) = when (s.lowercase(Locale.ROOT).take(3)) {
            "jan", "ene" -> 1
            "feb" -> 2
            "mar" -> 3
            "apr", "abr" -> 4
            "may" -> 5
            "jun" -> 6
            "jul" -> 7
            "aug", "ago" -> 8
            "sep" -> 9
            "oct" -> 10
            "nov" -> 11
            "dec", "dic" -> 12
            else -> 0
        }
        fun dayIndex(w: String): Int = when {
            w == "lunes" || w == "lun" -> 0
            w == "martes" || w == "mar" -> 1
            w == "miércoles" || w == "miercoles" || w == "mié" || w == "mie" -> 2
            w == "jueves" || w == "jue" -> 3
            w == "viernes" || w == "vie" -> 4
            w == "sábado" || w == "sabado" || w == "sáb" || w == "sab" -> 5
            w == "domingo" || w == "dom" -> 6
            else -> days.indexOfFirst { it.startsWith(w.take(3)) }
        }
        // No year written: the next time that day comes round (today counts).
        fun upcoming(m: Int, d: Int): LocalDate? = safe(today.year, m, d)?.let { if (it < today) safe(today.year + 1, m, d) else it }

        iso.findAll(text).forEach { add(it.range, safe(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt())) }
        dmy.findAll(text).forEach { add(it.range, safe(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1].toInt())) }
        dMon.findAll(text).forEach { m ->
            val y = m.groupValues[3]; val mo = mon(m.groupValues[2]); val d = m.groupValues[1].toInt()
            add(m.range, if (y.isNotEmpty()) safe(y.toInt(), mo, d) else upcoming(mo, d))
        }
        monD.findAll(text).forEach { m ->
            // "martes 5" is a weekday, not the month "mar" followed by a number.
            if (m.value.lowercase(Locale.ROOT).startsWith("martes")) return@forEach
            val y = m.groupValues[3]; val mo = mon(m.groupValues[1]); val d = m.groupValues[2].toInt()
            add(m.range, if (y.isNotEmpty()) safe(y.toInt(), mo, d) else upcoming(mo, d))
        }
        rel.findAll(text).forEach { m ->
            add(m.range, when (m.groupValues[1].lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")) {
                "today", "tonight", "hoy", "esta mañana", "esta tarde", "esta noche" -> today
                "day after tomorrow", "pasado mañana" -> today.plusDays(2)
                else -> today.plusDays(1)
            })
        }
        weekday.findAll(text).forEach { m ->
            val w = m.groupValues[2].lowercase(Locale.ROOT)
            // Short forms only count with a lead word ("on Sat"), so "sun" or "wed" in a sentence aren't dates.
            if (w in shortDays && m.groupValues[1].isEmpty()) return@forEach
            val idx = dayIndex(w)
            if (idx < 0) return@forEach
            var ahead = (idx + 1 - today.dayOfWeek.value + 7) % 7
            if (ahead == 0) ahead = 7 // "Tuesday" said on a Tuesday means next week's
            add(m.range, today.plusDays(ahead.toLong()))
        }

        val times = ArrayList<Pair<IntRange, LocalTime>>()
        fun addTime(range: IntRange, time: LocalTime) {
            if (times.none { it.first.first <= range.last && range.first <= it.first.last }) times += range to time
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
        timeOfDay.findAll(text).forEach { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 1..12 || min > 59) return@forEach
            when (m.groupValues[3].lowercase(Locale.ROOT)) {
                "noche" -> h = if (h == 12) 0 else h + 12
                "tarde" -> if (h in 1..11) h += 12
            }
            addTime(m.range, LocalTime.of(h, min))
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
        // A timetable shift ("10 a 18") starts at the first hour; that is the useful due time.
        timeRange.findAll(text).forEach { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 0..23 || min > 59) return@forEach
            addTime(m.range, LocalTime.of(h, min))
        }
        noon.findAll(text).forEach { m ->
            val word = m.value.lowercase(Locale.ROOT)
            addTime(m.range, if (word == "midnight" || word == "medianoche") LocalTime.MIDNIGHT else LocalTime.NOON)
        }

        dates.sortBy { it.first.first }
        return dates.map { (r, d) ->
            // The time written closest to the date (within about a sentence) belongs to it.
            val near = times.map { it to minOf(Math.abs(it.first.first - r.last), Math.abs(r.first - it.first.last)) }
                .filter { it.second <= 80 }.minByOrNull { it.second }?.first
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
