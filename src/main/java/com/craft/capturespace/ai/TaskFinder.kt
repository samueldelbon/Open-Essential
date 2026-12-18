package com.craft.capturespace.ai

import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

object TaskFinder {
    data class Pending(
        val title: String,
        val due: String,
        val autoCreate: Boolean = false,
        val kind: String = "task",
    )

    // No parte abreviaturas comunes (a.m., p.m., Dr., Sr., etc.) ni decimales horarios (8.30)
    private val sentences = Regex("""(?i)(?<!\b(?:a|p)\.m)(?<!\b(?:dr|dra|sr|sra|srta|etc|ej|tel|nro|no|ud|uds))(?<=[.!?;])\s+|\n+""")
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
    private val anaphoricCommand = Regex(
        """(?i)\b(?:agéndalo|agendalo|agéndala|agendala|agéndalos|agendalos|agéndalas|agendalas|""" +
            """guárdalo|guardalo|guárdala|guardala|anótalo|anotalo|anótala|anotala|apúntalo|apuntalo|apúntala|apuntala|""" +
            """recuérdalo|recordalo|recuérdala|recordala)\b"""
    )
    private val fillerWrappers = Regex("""(?i)\b(?:por\s+favor|vale|oye|eh|bueno|sí|si)\b""")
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
            """(?:(?:de|del|para|que)\s*[:\-]?\s*|[:\-]\s*)?"""
    )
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
    private val timeRangeOfDay = Regex(
        """(?i)\b(?:de\s+|desde\s+)?(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\s*(?:a|al|hasta)\s*(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\s*(?:horas?|hrs?|h)?\s*(?:de\s+la\s+|de\s+)(mañana|manana|tarde|noche)\b"""
    )
    private val timeOfDay = Regex(
        """(?i)\b(\d{1,2})(?::(\d{2}))?\s*(?:horas?|hrs?|h)?\s*(?:de\s+la\s+|de\s+)(mañana|manana|tarde|noche)\b"""
    )
    private val timePm = Regex("""(?i)\b(\d{1,2})(?:[:.](\d{2}))?\s*(a\.?\s?m\.?|p\.?\s?m\.?)(?![a-z])""")
    private val clock = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")
    private val timeRange = Regex(
        """(?i)\b(?:de\s+|desde\s+)?(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\s*(?:a|al|hasta)\s*(?:las?\s+)?(\d{1,2})(?::(\d{2}))?\b(?!\s*(?:días|dias|semanas|meses|años|anos|minutos|segundos|personas|cosas|veces|euros|dólares|dolares|pesos|kg|km|cm|m|páginas|paginas)\b)"""
    )
    private val noon = Regex("""(?i)\b(mediodía|mediodia|medianoche)\b""")

    private fun splitSentences(text: String): List<String> =
        text.split(sentences).map { it.trim().trim('-', '*', '"', '“', '”', ' ') }.filter { it.isNotEmpty() }

    private fun isPureAnaphoricCommand(sentence: String): Boolean =
        anaphoricCommand.containsMatchIn(sentence) &&
            sentence.replace(anaphoricCommand, "").replace(fillerWrappers, "")
                .trim { it in " .,;:!?-" }.isEmpty()

    private fun findFutureWord(sentence: String): MatchResult? =
        future.findAll(sentence).firstOrNull { m ->
            val word = m.value.lowercase(Locale.ROOT)
            !(word == "mañana" && WhenFinder.isMorningMañana(sentence, m.range.first))
        }

    fun find(text: String, now: LocalDateTime): List<Pending> {
        val out = LinkedHashMap<String, Pending>()
        val parts = splitSentences(text)
        for ((index, sentence) in parts.withIndex()) {
            if (sentence.length < 4) continue
            val nextIsAnaphora = parts.getOrNull(index + 1)?.let(::isPureAnaphoricCommand) == true
            val date = findFutureWord(sentence)
            val hasExplicitDate = date != null || WhenFinder.find(sentence, now, 1).isNotEmpty()
            val explicit = explicitCommand.containsMatchIn(sentence) || (nextIsAnaphora && hasExplicitDate)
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
                    val schedule = timeRange.containsMatchIn(sentence)
                    val time = nearbyTime(parts, index)
                    when {
                        actionAfter && !actionBefore -> Pending(title(after, stripLead = true), due(sentence, now, time), explicit)
                        actionBefore && !actionAfter -> {
                            // Si after no tiene otro verbo/acción, conservar complemento útil (ej. "en el proyecto X") quitando rango horario si sobra
                            val cleanAfter = after.replace(timeRange, "").trim { it in " ,.;:-" }
                            val combined = if (cleanAfter.isNotBlank() && !cleanAfter.matches(Regex("""(?i)^a\s+las?\s+\d.*"""))) {
                                "$before $cleanAfter"
                            } else before
                            Pending(title(combined, stripLead = true), due(sentence, now, time), explicit)
                        }
                        actionBefore && actionAfter -> Pending(title(after, stripLead = true), due(sentence, now, time), explicit)
                        schedule -> Pending(title(sentence), due(sentence, now, time), explicit)
                        else -> continue
                    }
                }
                hasExplicitDate && action.containsMatchIn(sentence) -> {
                    Pending(title(sentence, stripLead = true), due(sentence, now, nearbyTime(parts, index)), explicit)
                }
                else -> continue
            }
            if (pending.title.isNotBlank() && !isCommandIntro(pending.title)) {
                val kind = if (pending.autoCreate && pending.due.isNotBlank() &&
                    (eventNoun.containsMatchIn(sentence) || nextIsAnaphora ||
                        anaphoricCommand.containsMatchIn(sentence) || notifyAsk.containsMatchIn(sentence))
                ) "event" else "task"
                out.putIfAbsent(TextSearch.normalise(pending.title), pending.copy(kind = kind))
            }
        }
        return out.values.toList()
    }

    fun hasTime(text: String): Boolean = timeIn(text) != null

    fun isCommandIntro(text: String): Boolean = commandIntro.matches(text.trim())

    fun isEventLike(text: String): Boolean = eventNoun.containsMatchIn(text)

    private fun nearbyTime(parts: List<String>, index: Int): LocalTime? {
        timeIn(parts[index])?.let { return it }
        val prev = parts.getOrNull(index - 1)?.takeIf { it.isNotBlank() && findFutureWord(it) == null }
        val next = parts.getOrNull(index + 1)?.takeIf { it.isNotBlank() && findFutureWord(it) == null }
        return prev?.let(::timeIn) ?: next?.let(::timeIn)
    }

    fun hasExplicitCommand(text: String): Boolean =
        splitSentences(text).any { explicitCommand.containsMatchIn(it) }

    fun isExplicitFor(text: String, title: String): Boolean {
        val parts = splitSentences(text)
        if (parts.none { explicitCommand.containsMatchIn(it) }) return false
        val words = TextSearch.normalise(title).split(' ').filter { it.length > 2 }
        if (words.isEmpty()) return true
        // Evaluar oración por oración para que un comando en una frase no active autoCreate en otra distinta
        return parts.withIndex().any { (idx, sentence) ->
            val nextIsAnaphora = parts.getOrNull(idx + 1)?.let(::isPureAnaphoricCommand) == true
            val sentenceExplicit = explicitCommand.containsMatchIn(sentence) || nextIsAnaphora
            if (!sentenceExplicit) return@any false
            val sWords = TextSearch.normalise(sentence).split(' ')
            words.any { w -> sWords.any { s -> s == w || TextSearch.stem(s) == TextSearch.stem(w) } } ||
                (nextIsAnaphora && eventNoun.containsMatchIn(sentence))
        }
    }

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
        t = t.replace(Regex("""(?i)^(agenda|agéndame|agendame|agéndalo|agendalo|agéndala|agendala)\s*[:\-]?\s*"""), "")
        t = t.replace(
            Regex("""(?i)^(?:a\s+las?\s+|a\s+la\s+)(?:\d{1,2}(?::\d{2})?|una)\s*(?:horas?|hrs?|h)?\s*(?:de\s+la\s+(?:mañana|manana|tarde|noche))?\s*"""),
            "",
        )
        t = t.replace(Regex("""(?i)^(?:horas?|hrs?)[, ]+"""), "")
        t = t.replace(Regex("""(?i)^(?:tengo|tienes)\s+(?:(?:un|una)\s+)?(?=(?:turno|turnos|cita|citas|reunión|reunion|evento|eventos|clase|clases|guardia|entrenamiento|partido|examen|compromiso|reserva|entrevista)\b)"""), "")
        if (stripLead) {
            t = t.replace(
                Regex("""(?i)^(tengo\s+que|tienes\s+que|hay\s+que|debo|debería|deberia|voy\s+a|vamos\s+a|quiero|necesito)\s+"""),
                "",
            )
        }
        t = t.replace(
            Regex("""(?i)(?:[\s,.;:\-]+\b(?:agéndalo|agendalo|agéndala|agendala|agéndalos|agendalos|guárdalo|guardalo|guárdala|guardala|anótalo|anotalo|anótala|anotala|apúntalo|apuntalo|apúntala|apuntala|recuérdalo|recordalo|avísame|avisame|por\s+favor)\b)+[\s,.;:\-]*$"""),
            "",
        )
        t = t.replace(Regex("""(?i)^(?:de\s+la\s+)?(?:mañana|manana|tarde|noche)[\s,.;:\-]*$"""), "")
        t = t.replace(Regex("""^[:\-,\s]+"""), "").replace(Regex("""\s+"""), " ").trim()
        if (t.matches(Regex("""(?i)^(de|del|para|que|a)(?:\s+[:\-])?[\s:,-]*$"""))) t = ""
        if (t.isBlank() && fallbackOriginal) {
            t = Regex("""(?i)\b(recordatorio|alarma|evento|cita|reunión|reunion|tarea|aviso)\b""")
                .find(original)?.value ?: original
        }
        if (t.length > 140) {
            val cut = t.take(140)
            val space = cut.lastIndexOf(' ')
            t = (if (space >= 40) cut.substring(0, space) else cut).trimEnd() + "…"
        }
        return if (t.isBlank()) "" else t.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
    }

    private fun due(sentence: String, now: LocalDateTime, nearbyTime: LocalTime? = null): String {
        val found = WhenFinder.find(sentence, now).firstOrNull()
        val date = found?.date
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
        timeRangeOfDay.find(text)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            val h2 = m.groupValues[3].toInt()
            if (h !in 1..12 || h2 !in 1..12 || min > 59) return null
            val period = m.groupValues[5].lowercase(Locale.ROOT)
            when (period) {
                "noche" -> h = if (h == 12) 0 else h + 12
                "tarde" -> if (!(h > h2 && h in 7..11)) h += 12
            }
            return time(h, min)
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
            val pm = m.groupValues[3].lowercase(Locale.ROOT).replace(Regex("\\s+"), "").startsWith("p")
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