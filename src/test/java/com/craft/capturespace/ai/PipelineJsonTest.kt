package com.craft.capturespace.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cloud replies cut off by the token limit must still become usable notes, never raw JSON. */
class PipelineJsonTest {
    @Test fun truncatedTitleAndSummaryAreRepaired() {
        val o = Pipeline.parseNotes("""{"title":"Reunión de equipo","summary":"Mañana trabajar en el""")
        assertNotNull(o)
        assertEquals("Reunión de equipo", o!!.optString("title"))
        assertEquals("Mañana trabajar en el", o.optString("summary"))
    }

    @Test fun truncatedTaskArrayKeepsTheCompleteEntries() {
        val o = Pipeline.parseNotes(
            """{"title":"Plan","summary":"Una nota","tasks":[{"title":"Trabajar en X","due":"2026-12-13""""
        )
        assertNotNull(o)
        val tasks = o!!.optJSONArray("tasks")
        assertNotNull(tasks)
        assertEquals(1, tasks!!.length())
        assertEquals("Trabajar en X", tasks.optJSONObject(0)!!.optString("title"))
        assertEquals("2026-12-13", tasks.optJSONObject(0)!!.optString("due"))
    }

    @Test fun truncatedObjectInsideArrayIsClosed() {
        val o = Pipeline.parseNotes("""{"title":"Compra","details":[{"label":"Lugar","value":"Mercado"}""")
        assertNotNull(o)
        assertEquals("Compra", o!!.optString("title"))
        assertEquals(1, o.optJSONArray("details")!!.length())
    }

    @Test fun danglingKeyIsDroppedInsteadOfBreakingTheObject() {
        val o = Pipeline.parseNotes("""{"title":"Nota","summ""")
        assertNotNull(o)
        assertEquals("Nota", o!!.optString("title"))
    }

    @Test fun trailingCommaBeforeTheCutIsRemoved() {
        val o = Pipeline.parseNotes("""{"title":"Idea","tags":["una","""")
        assertNotNull(o)
        assertEquals("Idea", o!!.optString("title"))
        assertTrue(o.optJSONArray("tags")!!.length() >= 1)
    }

    @Test fun markdownFencesAndCompleteJsonStillParse() {
        val o = Pipeline.parseNotes("```json\n{\"title\":\"Hola\",\"summary\":\"Mundo\"}\n```")
        assertNotNull(o)
        assertEquals("Hola", o!!.optString("title"))
    }

    @Test fun rawTextThatOnlyLooksLikeJsonIsNotAcceptedAsNotes() {
        assertEquals(null, Pipeline.parseNotes("esto no es json"))
    }
}
