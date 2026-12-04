package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.FakeEngineWire.Companion.event
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A late answer (the engine's `sentence` with `role: "late"`, owed from background work) on the
 * phone: it is spoken and captioned like any sentence, and one built on web pages marks the turn
 * read-through the moment it arrives, so a reply he cuts off before `done` is never kept as clean
 * words (ADR 0090). Invented words. Robolectric for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class EngineTurnSinkLateTest {
    private val spoken = StringBuilder()
    private val marks = mutableListOf<String>()
    private val sink = EngineTurnSink(
        object : GeminiTextLoop.Listener {
            override fun onText(delta: String) {
                spoken.append(delta)
            }

            override fun onReadThrough(source: String) {
                marks += source
            }
        },
        { 0L },
        {},
    )

    private fun read(vararg events: String): List<EngineEvent> = runBlocking {
        val out = mutableListOf<EngineEvent>()
        for (e in FakeEngineWire.sse(events.joinToString("\n")).events) out.add(e)
        out
    }

    @Test
    fun `a late line's taint is read off its sentence, and is false when absent`() {
        val events = read(
            event(
                "sentence",
                """{"text": "About the invented ferry: noon.", "line_id": "1.1.1", "role": "late",
                "owed_id": "o1", "tainted": true}""".replace("\n", " "),
            ),
            event("sentence", """{"text": "Hello again.", "line_id": "1.2.1", "role": "answer"}"""),
        )
        val late = EngineEvent.Sentence("About the invented ferry: noon.", "1.1.1", "late", tainted = true)
        assertEquals(late, events[0])
        assertEquals(EngineEvent.Sentence("Hello again.", "1.2.1", "answer", tainted = false), events[1])
    }

    @Test
    fun `a web-built late line is spoken and marks the turn before done`() {
        sink.event(EngineEvent.Sentence("About the invented ferry: noon.", "1.1.1", "late", tainted = true))
        assertEquals("About the invented ferry: noon. ", spoken.toString())
        assertEquals(listOf(EngineBrain.READ_THROUGH_SOURCE), marks)
        assertTrue(sink.touchedOutside)
    }

    @Test
    fun `a clean late line is spoken first and marks nothing`() {
        sink.event(EngineEvent.Sentence("About the invented ferry: noon.", "1.1.1", "late"))
        sink.event(EngineEvent.Sentence("Hello again.", "1.2.1", "answer"))
        assertEquals("About the invented ferry: noon. Hello again. ", spoken.toString())
        assertEquals(emptyList<String>(), marks)
        assertFalse(sink.touchedOutside)
    }
}
