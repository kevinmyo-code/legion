package com.kevin.legion.service.cascade

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What he heard of an engine reply (`heard_until`) after a held barge-in (review r1 M3): a cut the
 * hold noted and then took back sends nothing, so the engine never trims a reply he heard in full.
 */
class EnginePhoneContextCutTest {

    @Test
    fun `a held cut taken back sends nothing as heard, and a later real cut still reports`() {
        val c = EnginePhoneContext { 0L }
        c.lastEngineTurn = "t1"
        assertEquals("t1", c.cutOff(12))
        assertTrue(c.facts().has("heard_until"))
        c.uncut("t1")
        assertFalse("the reply played on: nothing was cut", c.facts().has("heard_until"))
        assertEquals("t1", c.lastEngineTurn)
        // His real interruption later in the same reply.
        assertEquals("t1", c.cutOff(30))
        val heard = c.facts().getJSONObject("heard_until")
        assertEquals("t1", heard.getString("turn_id"))
        assertEquals(30, heard.getInt("chars"))
    }

    @Test
    fun `what he heard is sent until a turn that carried it is answered, never lost to a turn that was not`() {
        // Review r2 L4: a take then a repost, a go after the engine's hold ran out.
        val c = EnginePhoneContext { 0L }
        c.lastEngineTurn = "t1"
        c.cutOff(12)
        c.engineAnswering()
        assertEquals("t1", c.facts().getJSONObject("heard_until").getString("turn_id"))
        assertEquals("t1", c.heard?.getString("turn_id"))
        c.lastEngineTurn = "t2"
        c.cutOff(7)
        assertEquals("t2", c.heard?.getString("turn_id"))
        // A turn that carried another note was answered: the one noted now stays.
        c.delivered(JSONObject().put("turn_id", "t2").put("chars", 7))
        assertEquals("t2", c.heard?.getString("turn_id"))
        c.delivered(c.heard)
        assertNull(c.heard)
    }

    @Test
    fun `taking back a cut leaves another turn's cut alone`() {
        val c = EnginePhoneContext { 0L }
        c.lastEngineTurn = "t1"
        c.cutOff(5)
        assertNull("no engine reply playing: nothing noted", c.cutOff(9))
        c.uncut("t2")
        assertEquals("t1", c.facts().getJSONObject("heard_until").getString("turn_id"))
        assertNull(c.lastEngineTurn)
    }
}
