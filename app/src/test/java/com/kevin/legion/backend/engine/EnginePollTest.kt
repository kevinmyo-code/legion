package com.kevin.legion.backend.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [EnginePoll] - the 60 s foreground poll that is the only live-change mechanism for events and
 * checklists since #508 deleted the Supabase Realtime subscription.
 *
 * **The property this exists to prove is a negative: the poll does not run, and pulls nothing,
 * while this device has no usable engine.** With no engine address and sign-in there is nothing to
 * ask, and a poll that starts and pulls nothing and a poll that never starts are the same thing to
 * the server and to the battery, so this is asserted at the level that matters - nothing is
 * PULLED - rather than by inspecting a flag.
 *
 * (This class used to prove the poll stood down for an aspect on Supabase, because Realtime was
 * still subscribed for it and two live mechanisms would double every round trip. There is no
 * Realtime for these two aspects any more, so there is no second mechanism to stand down for.)
 */
@RunWith(RobolectricTestRunner::class)
class EnginePollTest {

    private var eventPulls = 0
    private var checklistPulls = 0
    private var engineUsable = false

    private fun poll() = EnginePoll(
        engineUsable = { engineUsable },
        pullEvents = { eventPulls++ },
        pullChecklists = { checklistPulls++ },
    )

    @Before
    fun setUp() {
        eventPulls = 0
        checklistPulls = 0
        engineUsable = false
    }

    @Test
    fun `the poll does not start, and pulls nothing, while the device has no engine`() = runBlocking {
        val poll = poll()

        assertFalse(poll.shouldPoll())
        poll.pollOnce()

        assertEquals(0, eventPulls)
        assertEquals(0, checklistPulls)
    }

    @Test
    fun `with a usable engine both events and checklists are pulled`() = runBlocking {
        engineUsable = true
        val poll = poll()

        assertTrue(poll.shouldPoll())
        poll.pollOnce()

        assertEquals(1, eventPulls)
        assertEquals(1, checklistPulls)
    }

    @Test
    fun `losing the engine stops it being polled, with no restart`() = runBlocking {
        engineUsable = true
        val poll = poll()
        poll.pollOnce()
        assertEquals(1, eventPulls)

        engineUsable = false
        poll.pollOnce()

        // Read on every tick, not cached at construction - so signing out of the engine takes
        // effect within one interval rather than needing the process restarted.
        assertEquals(1, eventPulls)
        assertEquals(1, checklistPulls)
        assertFalse(poll.shouldPoll())
    }
}
