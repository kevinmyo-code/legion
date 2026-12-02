package com.kevin.legion.backend.engine

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * [EngineBackends]: every aspect resolves to the engine's backend when this device has an engine
 * address and token, and to null when it does not. There is no other path and no per-aspect switch
 * (the Supabase client and the transport switch are both deleted, #516), so what is pinned is the
 * one guard that is left: **an install with no engine syncs nothing and resolves to nothing**,
 * rather than to a backend that cannot send.
 */
@RunWith(RobolectricTestRunner::class)
class EngineBackendsTest {

    private val context = RuntimeEnvironment.getApplication()

    private fun signedIn() = EngineBackends(context, EngineTestSupport.signedInConfig(context))

    private fun signedOut(): EngineBackends {
        val config = EngineConfig(
            context = context,
            encrypt = { plain -> "ENC($plain)" },
            decrypt = { blob -> blob.removePrefix("ENC(").removeSuffix(")") },
        )
        config.clearSession()
        return EngineBackends(context, config)
    }

    @Test
    fun `signed in, every aspect resolves to the engine's backend`() {
        val backends = signedIn()

        assertTrue(backends.engineUsable())
        assertTrue(backends.eventsBackendNow() is DjangoEventsBackend)
        assertNotNull(backends.checklistsBackend())
        assertTrue(backends.placesBackend() is DjangoPlacesBackend)
        assertTrue(backends.voiceNotesBackend() is DjangoVoiceNotesBackend)
        assertTrue(backends.bodyBackend() is DjangoBodyBackend)
        assertTrue(backends.memoryBackend() is DjangoMemoryBackend)
        assertTrue(backends.fleetBackend() is DjangoFleetBackend)
        assertTrue(backends.pantryBackend() is DjangoPantryBackend)
        // `ledger` answers TWO backends (the gated read-only half and the writable config half);
        // both come from the same engine address, so they cannot disagree.
        assertTrue(backends.ledgerBackend() is DjangoLedgerBackend)
        assertTrue(backends.ledgerConfigBackend() is DjangoLedgerConfigBackend)
    }

    @Test
    fun `with no engine token every aspect resolves to nothing, never a backend that cannot send`() {
        val backends = signedOut()

        assertTrue(!backends.engineUsable())
        assertNull(backends.eventsBackendNow())
        assertNull(backends.checklistsBackend())
        assertNull(backends.placesBackend())
        assertNull(backends.voiceNotesBackend())
        assertNull(backends.bodyBackend())
        assertNull(backends.memoryBackend())
        assertNull(backends.fleetBackend())
        assertNull(backends.pantryBackend())
        assertNull(backends.ledgerBackend())
        assertNull(backends.ledgerConfigBackend())
    }

    @Test
    fun `a fresh install with no engine token does not poll`() {
        // The #508 guard: there is no second backend to fall to, so with no engine on the device
        // the poll does not run.
        val backends = signedOut()

        assertTrue(!EnginePoll({ backends.engineUsable() }, {}, {}).shouldPoll())
    }
}
