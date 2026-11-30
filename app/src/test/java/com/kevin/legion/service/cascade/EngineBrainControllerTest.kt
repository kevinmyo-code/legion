package com.kevin.legion.service.cascade

import com.kevin.legion.memory.MemoryOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Engine-brain ticket 04: the member's "answer on the engine" setting. The phone's copy (what a
 * conversation reads) only ever holds the engine's own answer, never a tap or a guess.
 */
class EngineBrainControllerTest {

    private val engine = FakeEngineBrainBackend()
    private var copy: Boolean? = null
    private val controller = EngineBrainController({ engine }) { copy = it }

    @Test
    fun `off until he turns it on`() = runBlocking {
        val got = controller.read()
        assertTrue(got.ok)
        assertEquals(false, copy)
        assertFalse(checkNotNull(got.setting).askedEngine)
        assertEquals(FakeEngineBrainBackend.OFF, got.words)
    }

    @Test
    fun `turning it on and off reaches the engine and the copy follows its answer`() = runBlocking {
        assertTrue(controller.set(true).ok)
        assertEquals("engine", engine.asked)
        assertEquals(true, copy)
        assertTrue(controller.set(false).ok)
        assertEquals("phone", engine.asked)
        assertEquals(false, copy)
    }

    @Test
    fun `his choice saved while the engine answers no turns keeps the phone answering`() = runBlocking {
        engine.answering = false
        val got = controller.set(true)
        assertTrue(got.ok)
        assertTrue(checkNotNull(got.setting).askedEngine)
        assertEquals(false, copy)
    }

    @Test
    fun `an operator override wins over his choice, and his switch still shows his choice`() = runBlocking {
        engine.override = "phone"
        val got = controller.set(true)
        assertTrue(checkNotNull(got.setting).askedEngine)
        assertEquals(false, copy)
    }

    @Test
    fun `signed out, nothing is asked and the copy is off`() = runBlocking {
        copy = true
        val signedOut = EngineBrainController({ null }) { copy = it }
        val got = signedOut.set(true)
        assertFalse(got.ok)
        assertEquals(EngineBrainController.NO_ENGINE, got.words)
        assertEquals(false, copy)
    }

    @Test
    fun `an engine older than the route turns the copy off and says so`() = runBlocking {
        copy = true
        engine.failWith = MemoryOutcome.Refused(EngineBrainController.NOT_ON_ENGINE, 404)
        val got = controller.read()
        assertFalse(got.ok)
        assertEquals(EngineBrainController.NOT_ON_ENGINE, got.words)
        assertEquals(false, copy)
    }

    @Test
    fun `unreachable keeps the last answer and says nothing changed`() = runBlocking {
        controller.set(true)
        engine.failWith = MemoryOutcome.Unreachable("no route to host")
        val got = controller.set(false)
        assertFalse(got.ok)
        assertTrue(got.words.startsWith("Nothing was changed."))
        assertNull(got.setting)
        assertEquals(true, copy)
    }

    @Test
    fun `an unreadable reply to a change says it is not known whether it took`() = runBlocking {
        engine.failWith = MemoryOutcome.Unconfirmed("bad json")
        val got = controller.set(true)
        assertFalse(got.ok)
        assertTrue(got.words.startsWith("It is not known whether that took"))
        assertNull(copy)
    }
}
