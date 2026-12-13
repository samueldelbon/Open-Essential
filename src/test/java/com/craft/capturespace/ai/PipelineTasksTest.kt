package com.craft.capturespace.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * A picture's notes are read by code when the visual model lists no task of its own: a
 * photographed timetable or shift roster still produces a pending suggestion.
 */
class PipelineTasksTest {
    private val now = LocalDateTime.of(2026, 12, 12, 9, 0)

    @Test fun pendingActionInTheKeyPointsBecomesTask() {
        val tasks = Pipeline.imageFallbackTasks(
            summary = "Cartel con el turno del domingo.",
            keyPoints = listOf("mañana tengo que llamar a Ana para confirmar"),
            modelTitles = emptyList(),
            now = now,
        )
        assertEquals(1, tasks.size)
        assertEquals("Llamar a Ana para confirmar", tasks[0].title)
        assertEquals("2026-12-13", tasks[0].due)
    }

    @Test fun pendingActionInTheSummaryBecomesTask() {
        val tasks = Pipeline.imageFallbackTasks(
            summary = "Una nota con la lista del sábado. El lunes tengo que pagar la luz.",
            keyPoints = emptyList(),
            modelTitles = emptyList(),
            now = now,
        )
        assertEquals(1, tasks.size)
        assertEquals("2026-12-14", tasks[0].due)
    }

    @Test fun pictureNotesWithSpanishScheduleBecomesTask() {
        val tasks = Pipeline.imageFallbackTasks(
            summary = "Pagar el domingo de 10 a 18.",
            keyPoints = emptyList(),
            modelTitles = emptyList(),
            now = now,
        )
        assertEquals(1, tasks.size)
        assertEquals("2026-12-13T10:00", tasks[0].due)
    }

    @Test fun pictureSummaryAndKeyPointShareTheSchedule() {
        val tasks = Pipeline.imageFallbackTasks(
            summary = "Pagar el domingo.",
            keyPoints = listOf("10 a 18"),
            modelTitles = emptyList(),
            now = now,
        )
        assertEquals(1, tasks.size)
        assertEquals("2026-12-13T10:00", tasks[0].due)
    }

    @Test fun noFallbackWhenTheModelAlreadyListedATask() {
        assertTrue(
            Pipeline.imageFallbackTasks(
                summary = "mañana tengo que llamar a Ana",
                keyPoints = emptyList(),
                modelTitles = listOf("Llamar a Ana"),
                now = now,
            ).isEmpty()
        )
    }

    @Test fun blankNotesGiveNothing() {
        assertTrue(Pipeline.imageFallbackTasks("", emptyList(), emptyList(), now).isEmpty())
        assertTrue(Pipeline.imageFallbackTasks("un paisaje al atardecer", listOf("cielo naranja"), emptyList(), now).isEmpty())
    }
}
