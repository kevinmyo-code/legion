package com.kevin.legion.service.testturn

import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The bounded main-thread hop: a block that returns null (a taken turn) is a result, not a timeout. */
class TestTurnDriverBoundedTest {
    @Test
    fun `a block returning null reports null, not the timeout fallback`() {
        val r: String? = TestTurnDriver.runBounded<String?>("timeout", Dispatchers.Unconfined) { null }
        assertNull(r)
    }

    @Test
    fun `a block returning a value reports it`() {
        assertEquals("not_taken", TestTurnDriver.runBounded<String?>("timeout", Dispatchers.Unconfined) { "not_taken" })
    }

    @Test
    fun `a block that throws reports the fallback`() {
        val r = TestTurnDriver.runBounded<String?>("timeout", Dispatchers.Unconfined) { error("controller gone") }
        assertEquals("timeout", r)
    }
}
