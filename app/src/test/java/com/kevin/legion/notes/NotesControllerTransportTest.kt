package com.kevin.legion.notes

import com.kevin.legion.backend.engine.EngineBackends
import com.kevin.legion.backend.engine.EngineTransport
import com.kevin.legion.backend.engine.Transport
import com.kevin.legion.testutil.RoomTestReset
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * A REMINDER's write has exactly one path, the engine's, and never reaches for Supabase.
 *
 * **History, since the defect is why this exists.** Found on the A25 2026-09-06: `NotesController.backend`
 * was hardcoded to a Supabase client while `EventsAppointmentWriter.backend` had already moved onto
 * [EngineBackends], so with `events` on Django one table's writes split across two servers from
 * one file. #508 deleted the Supabase events backend altogether, so the split cannot recur; what
 * stays worth pinning is that an old stored SUPABASE `events` row changes nothing about where a
 * reminder goes.
 *
 * **How this is observable in a JVM test.** A signed-in engine cannot be faked here -
 * `EngineConfig`'s production `decrypt` is `KeyVault::decrypt` and there is no Android Keystore in a
 * JVM test - so the engine answer is "no backend" and what is asserted is that getting there never
 * reaches for a second transport (#516 removed supabase-kt from the build). Before
 * #508 an `events` row on Supabase threw there; now it must answer a clean `false`.
 */
@RunWith(RobolectricTestRunner::class)
class NotesControllerTransportTest {

    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        RoomTestReset.resetCarDatabaseSingleton()
        NotesController.backendOverride = null
    }

    @After
    fun tearDown() {
        NotesController.backendOverride = null
        RoomTestReset.drainArchDiskIoPool()
    }

    @Test
    fun `a reminder with no engine token has no backend and never reaches for Supabase`() {
        // No engine token on this device, so there is no backend - and, the load-bearing half,
        // there is no Supabase client left to construct (#516), so nothing can resolve to one.
        assertFalse(NotesController.isBackendConfigured(context))
        // The appointment writer's own resolution, called the same way it calls it, agrees.
        assertNull(EngineBackends(context).eventsBackendNow())
    }

    @Test
    fun `an old stored SUPABASE events row is ignored, not followed`() {
        EngineTransport(context).setTransport(EngineBackends.ASPECT_EVENTS, Transport.SUPABASE)

        assertFalse(NotesController.isBackendConfigured(context))
        assertNull(EngineBackends(context).eventsBackendNow())
    }
}
