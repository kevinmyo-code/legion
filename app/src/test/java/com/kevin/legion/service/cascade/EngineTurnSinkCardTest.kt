package com.kevin.legion.service.cascade

import com.kevin.legion.assistant.cards.ConversationCard
import com.kevin.legion.assistant.cards.ConversationCards
import com.kevin.legion.service.cascade.FakeEngineWire.Companion.event
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * LAB-517 T1b: a card on an engine turn's `tool` event reaches the conversation's cards through
 * [EngineTurnSink], and an event without one (an engine from before it) changes nothing.
 */
@RunWith(RobolectricTestRunner::class)
class EngineTurnSinkCardTest {

    @After
    fun closeTheStack() = ConversationCards.end()

    private fun read(vararg events: String): List<EngineEvent> = runBlocking {
        val out = mutableListOf<EngineEvent>()
        for (e in FakeEngineWire.sse(events.joinToString("\n")).events) out.add(e)
        out
    }

    private fun readings(cpu: Int, key: String? = null) =
        """{"card": "readings", "title": "Laptop"${if (key != null) ", \"key\": \"$key\"" else ""},
        "items": [{"label": "CPU", "value": $cpu, "unit": "C"}]}""".replace("\n", " ")

    private fun tool(card: String?): String {
        val extra = if (card != null) ", \"card\": $card" else ""
        return event("tool", """{"name": "laptop_status", "ok": true, "outcome": "ok", "guard": null$extra}""")
    }

    private fun sink(published: MutableList<ConversationCard>) =
        EngineTurnSink(object : GeminiTextLoop.Listener {}, { 0L }, published::add)

    @Test
    fun `a tool event's card is parsed and published`() {
        val published = mutableListOf<ConversationCard>()
        val sink = sink(published)
        read(tool(readings(70))).forEach(sink::event)
        val card = published.single() as ConversationCard.Readings
        assertEquals("Laptop", card.title)
    }

    @Test
    fun `a tool event with no card publishes nothing and still counts the tool`() {
        val published = mutableListOf<ConversationCard>()
        val ran = mutableListOf<String>()
        val sink = EngineTurnSink(
            object : GeminiTextLoop.Listener {
                override fun onToolCalls(names: List<String>) {
                    ran.addAll(names)
                }
            },
            { 0L },
            published::add,
        )
        read(tool(null)).forEach(sink::event)
        assertTrue(published.isEmpty())
        assertEquals(listOf("laptop_status"), ran)
        assertNull((read(tool(null)).single() as EngineEvent.Tool).card)
    }

    @Test
    fun `an unknown field on a tool event is ignored and a card we cannot read is dropped`() {
        val published = mutableListOf<ConversationCard>()
        val sink = sink(published)
        read(
            event("tool", """{"name": "x", "ok": true, "outcome": "ok", "guard": null, "future": 1}"""),
            tool("""{"card": "no_such_kind", "title": "t"}"""),
        ).forEach(sink::event)
        assertTrue(published.isEmpty())
    }

    @Test
    fun `two keyed cards on the real stack leave one, the newest`() {
        // The stack is a process singleton: start this test from a closed one.
        ConversationCards.end()
        ConversationCards.begin()
        val sink = EngineTurnSink(object : GeminiTextLoop.Listener {}, { 0L })
        read(tool(readings(70, "laptop")), tool(readings(80, "laptop"))).forEach(sink::event)
        val keyed = ConversationCards.state.value.cards.filter { it.key == "laptop" }
        assertEquals(1, keyed.size)
        val item = (keyed.single() as ConversationCard.Readings).items.single()
        assertEquals(80.0, item.value!!.toDouble(), 0.0)
    }
}
