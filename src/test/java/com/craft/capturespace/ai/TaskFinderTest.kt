package com.craft.capturespace.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class TaskFinderTest {
    private val now = LocalDateTime.of(2026, 12, 12, 9, 0)

    @Test fun futurePhraseWithActionBecomesTask() {
        val tasks = TaskFinder.find("mañana trabajar en el proyecto X", now)
        assertEquals(1, tasks.size)
        assertTrue(tasks[0].title.contains("trabajar", ignoreCase = true))
        assertEquals("2026-12-13", tasks[0].due)
    }

    @Test fun alarmAtTenGetsTodayWhenStillAhead() {
        val tasks = TaskFinder.find("pon una alarma a las 10", now)
        assertEquals(1, tasks.size)
        assertTrue(tasks[0].title.contains("alarma", ignoreCase = true))
        assertEquals("2026-12-12T10:00", tasks[0].due)
    }

    @Test fun alarmAtTenMovesToTomorrowWhenTenHasPassed() {
        val tasks = TaskFinder.find("pon una alarma a las 10", now.withHour(11))
        assertEquals(1, tasks.size)
        assertEquals("2026-12-13T10:00", tasks[0].due)
    }

    @Test fun weekdayWithActionBecomesTask() {
        // Saturday 12 December 2026: the next Monday is the 14th.
        val tasks = TaskFinder.find("el lunes tengo que pagar la luz", now)
        assertEquals(1, tasks.size)
        assertEquals("Pagar la luz", tasks[0].title)
        assertEquals("2026-12-14", tasks[0].due)
    }

    @Test fun actionBeforeWeekdayBecomesTask() {
        // The date may come after the action ("pagar el domingo"), not only before it.
        val tasks = TaskFinder.find("pagar el domingo", now)
        assertEquals(1, tasks.size)
        assertEquals("Pagar", tasks[0].title)
        assertEquals("2026-12-13", tasks[0].due)
    }

    @Test fun weekdayWithSpanishTimeRangeUsesStartTime() {
        val tasks = TaskFinder.find("trabajar el domingo de 10 a 18", now)
        assertEquals(1, tasks.size)
        assertEquals("Trabajar", tasks[0].title)
        assertEquals("2026-12-13T10:00", tasks[0].due)
    }

    @Test fun dateAndTimeRangeAloneBecomesAgendaTask() {
        val tasks = TaskFinder.find("el domingo 10 a 18", now)
        assertEquals(1, tasks.size)
        assertEquals("2026-12-13T10:00", tasks[0].due)
    }

    @Test fun rememberPhraseBecomesTask() {
        val tasks = TaskFinder.find("recuérdame llamar a Ana mañana", now)
        assertEquals(1, tasks.size)
        assertEquals("Llamar a Ana mañana", tasks[0].title)
        assertEquals("2026-12-13", tasks[0].due)
    }

    @Test fun ordinarySentenceDoesNotBecomeTask() {
        assertTrue(TaskFinder.find("mañana es un día soleado", now).isEmpty())
        assertTrue(TaskFinder.find("la alarma suena fuerte", now).isEmpty())
    }

    @Test fun spanishesWeekdayIsReadByWhenFinder() {
        assertEquals(LocalDate.of(2026, 12, 13), WhenFinder.find("mañana trabajar en X", now)[0].date)
        val f = WhenFinder.find("el próximo lunes a las 10", now)[0]
        assertEquals(LocalDate.of(2026, 12, 14), f.date)
        assertEquals(java.time.LocalTime.of(10, 0), f.time)
    }

    @Test fun explicitReminderWithOnlyATimeUsesTodayOrTomorrow() {
        val today = TaskFinder.find("recuérdame llamar al banco a las 10", now)
        assertEquals(1, today.size)
        assertEquals("Llamar al banco a las 10", today[0].title)
        assertEquals("2026-12-12T10:00", today[0].due)
        assertTrue(today[0].autoCreate)

        val tomorrow = TaskFinder.find("recuérdame llamar al banco a las 10", now.withHour(11))
        assertEquals(1, tomorrow.size)
        assertEquals("2026-12-13T10:00", tomorrow[0].due)
        assertTrue(tomorrow[0].autoCreate)
    }

    @Test fun alarmWithOnlyATimeBecomesAPendingTask() {
        val tasks = TaskFinder.find("alarma a las 7", now)
        assertEquals(1, tasks.size)
        assertEquals("Alarma a las 7", tasks[0].title)
        assertEquals("2026-12-13T07:00", tasks[0].due)
        assertFalse(tasks[0].autoCreate)
    }

    @Test fun bareTimeOrDateAndTimeWithoutActionDoesNotBecomeTask() {
        assertTrue(TaskFinder.find("a las 10", now).isEmpty())
        assertTrue(TaskFinder.find("el lunes a las 10", now).isEmpty())
    }

    @Test fun explicitReminderCommandIsCleanedAndScheduled() {
        val tasks = TaskFinder.find("crea un recordatorio para llamar al médico mañana a las 9", now)
        assertEquals(1, tasks.size)
        assertEquals("Llamar al médico mañana a las 9", tasks[0].title)
        assertEquals("2026-12-13T09:00", tasks[0].due)
        assertTrue(tasks[0].autoCreate)
        assertEquals("event", tasks[0].kind)
    }

    @Test fun explicitReminderWithWeekdayAndNoTime() {
        val tasks = TaskFinder.find("pon un recordatorio para pagar la luz el lunes", now)
        assertEquals(1, tasks.size)
        assertEquals("Pagar la luz el lunes", tasks[0].title)
        assertEquals("2026-12-14", tasks[0].due)
        assertTrue(tasks[0].autoCreate)
    }
}
