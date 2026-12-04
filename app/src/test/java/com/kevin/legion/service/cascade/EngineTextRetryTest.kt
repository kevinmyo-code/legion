package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.FakeEngineWire.Companion.event
import com.kevin.legion.service.cascade.FakeEngineWire.Companion.json
import com.kevin.legion.service.cascade.FakeEngineWire.Companion.sse
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * His words as a text turn, posted once more when the engine answers 409 `conversation_busy`
 * (12-04: a merged turn met the taken turn before it still finishing, and his words were lost).
 * Invented data. Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class EngineTextRetryTest {
    private val wire = FakeEngineWire()
    private val body = JSONObject().put("kind", "user").put("transcript", "an invented ask").put("turn_id", "u1")

    @Test
    fun `a busy conversation is asked once more with the same turn`() = runBlocking {
        wire.textAnswers.add(json(409, """{"code": "conversation_busy"}"""))
        wire.textAnswers.add(sse(event("turn", """{"turn_id": "t1", "seq": 2}""")))
        val reply = wire.turnTextOnceMore(body)
        assertTrue(reply is WireReply.Events)
        assertEquals(2, wire.texts.size)
        assertEquals(wire.texts[0].toString(), wire.texts[1].toString())
    }

    @Test
    fun `any other answer is taken as it came`() = runBlocking {
        wire.textAnswers.add(json(409, """{"code": "duplicate"}"""))
        val reply = wire.turnTextOnceMore(body)
        assertEquals("duplicate", (reply as WireReply.Json).code)
        assertEquals(1, wire.texts.size)
    }

    @Test
    fun `a second busy answer is the turn's answer`() = runBlocking {
        repeat(2) { wire.textAnswers.add(json(409, """{"code": "conversation_busy"}""")) }
        val reply = wire.turnTextOnceMore(body)
        assertEquals("conversation_busy", (reply as WireReply.Json).code)
        assertEquals(2, wire.texts.size)
    }
}
