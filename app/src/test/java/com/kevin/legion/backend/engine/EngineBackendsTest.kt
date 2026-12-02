package com.kevin.legion.backend.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * [EngineBackends] - the transport gate itself.
 *
 * **This class doc used to say the property being pinned was "only when set": an install that has
 * not explicitly flipped an aspect to Django must behave exactly as it did before ticket 09.**
 * That was true until 2026-09-06, when `events` and `checklists` took Django as their default on a
 * device signed in to an engine, and it is emphatically false since 2026-09-10, when **all nine
 * aspects** moved into [EngineTransport.DJANGO_BY_DEFAULT] (`events` and `checklists` left it
 * again in #508, because their Supabase client is deleted and they have no transport to choose).
 * The property NOW is narrower and is the guard on that flip: **an install with no engine behaves
 * exactly as it did before**, whether it
 * flipped anything or not. Most cases below therefore pin their transports explicitly in `setUp`
 * rather than leaning on a default; the ones that exercise the default say so in their names, and
 * they build their transport from the same signed-in config as `backends()` - a default-constructed
 * [EngineTransport] is a signed-OUT device and would answer SUPABASE for every one of them.
 *
 * No Supabase project is configured in this test environment, so the Supabase branch resolves to
 * null for an aspect still on Supabase - which is itself the correct answer for an unconfigured
 * install, and is what the "not Django" assertions below actually check.
 */
@RunWith(RobolectricTestRunner::class)
class EngineBackendsTest {

    private val context = RuntimeEnvironment.getApplication()

    // No explicit `transport`: it now defaults FROM the config passed here, so the transport and
    // the backends agree about whether this device has an engine. See EngineBackends' own note on
    // its parameter order.
    private fun backends() = EngineBackends(
        context = context,
        config = EngineTestSupport.signedInConfig(context),
    )

    @Before
    fun setUp() {
        // Every aspect explicitly PINNED to Supabase before each case - EngineTransport is
        // SharedPreferences-backed and Robolectric carries prefs across tests in a class.
        //
        // This comment used to read "back to the shipped default", which stopped being true on
        // 2026-09-06: events and checklists now default to Django on a device with an engine, and
        // this class's `backends()` is exactly such a device. Pinning is what keeps the
        // "only once the transport is flipped" cases below testing what they say they test -
        // EngineTransportTest owns the defaults themselves.
        val transport = EngineTransport(context)
        EngineTransport.KNOWN_ASPECTS.forEach { transport.setTransport(it, Transport.SUPABASE) }
    }

    @Test
    fun `events and checklists resolve to the engine whatever an old stored transport row says`() {
        // #508: the Supabase events backend is deleted, so there is no transport to choose. A row
        // pinned to Supabase (a debug pin, or a restored backup of one) is tolerated by being
        // ignored: on a signed-in device both aspects still resolve to the engine.
        val transport = EngineTransport(context)
        transport.setTransport(EngineBackends.ASPECT_EVENTS, Transport.SUPABASE)
        transport.setTransport(EngineBackends.ASPECT_CHECKLISTS, Transport.SUPABASE)

        assertTrue(backends().eventsBackendNow() is DjangoEventsBackend)
        assertNotNull(backends().checklistsBackend())
        assertTrue(backends().engineUsable())
        assertTrue(backends().isConfiguredFor(EngineBackends.ASPECT_EVENTS))
        assertTrue(backends().isConfiguredFor(EngineBackends.ASPECT_CHECKLISTS))
    }

    @Test
    fun `events and checklists are not in the transport sets, so no row can be flipped`() {
        assertTrue(EngineBackends.ASPECT_EVENTS !in EngineTransport.KNOWN_ASPECTS)
        assertTrue(EngineBackends.ASPECT_CHECKLISTS !in EngineTransport.KNOWN_ASPECTS)
        assertTrue(EngineBackends.ASPECT_EVENTS !in EngineTransport.DJANGO_BY_DEFAULT)
        assertTrue(EngineBackends.ASPECT_CHECKLISTS !in EngineTransport.DJANGO_BY_DEFAULT)
    }

    @Test
    fun `with no engine token events and checklists resolve to nothing, never a backend that cannot send`() {
        // Even a row explicitly set to DJANGO (the old way to ask for the engine) changes nothing
        // when the device has no sign-in: null, so the caller says so in words and syncs nothing.
        EngineTransport(context).setTransport(EngineBackends.ASPECT_EVENTS, Transport.DJANGO)
        EngineTransport(context).setTransport(EngineBackends.ASPECT_CHECKLISTS, Transport.DJANGO)
        val signedOut = EngineConfig(
            context = context,
            encrypt = { plain -> "ENC($plain)" },
            decrypt = { blob -> blob.removePrefix("ENC(").removeSuffix(")") },
        )
        signedOut.clearSession()
        val backends = EngineBackends(context, signedOut)

        assertNull(backends.eventsBackendNow())
        assertNull(backends.checklistsBackend())
        assertTrue(!backends.engineUsable())
        assertTrue(!backends.isConfiguredFor(EngineBackends.ASPECT_EVENTS))
        // #510: no engine, no voice-notes backend at all (there is no Supabase one to fall to).
        assertNull(backends.voiceNotesBackend())
        assertTrue(!backends.isConfiguredFor(EngineBackends.ASPECT_CHECKLISTS))
    }

    @Test
    fun `a fresh install with no engine token syncs nothing for events and checklists`() {
        // The #508 guard: there is no Supabase fallback any more, so with no engine on the device
        // events and checklists resolve to no backend at all and the poll does not run.
        val signedOut = EngineConfig(
            context = context,
            encrypt = { plain -> "ENC($plain)" },
            decrypt = { blob -> blob.removePrefix("ENC(").removeSuffix(")") },
        )
        signedOut.clearSession()
        context.getSharedPreferences("engine_transport", android.content.Context.MODE_PRIVATE)
            .edit().clear().apply()
        val backends = EngineBackends(context, signedOut)

        assertNull(backends.eventsBackendNow())
        assertNull(backends.checklistsBackend())
        assertTrue(!EnginePoll({ backends.engineUsable() }, {}, {}).shouldPoll())
    }

    @Test
    fun `signed in to an engine, events and checklists resolve to it with nothing flipped by hand`() {
        val config = EngineTestSupport.signedInConfig(context)
        context.getSharedPreferences("engine_transport", android.content.Context.MODE_PRIVATE)
            .edit().clear().apply()
        val backends = EngineBackends(context, config)

        assertTrue(backends.eventsBackendNow() is DjangoEventsBackend)
        assertNotNull(backends.checklistsBackend())
    }

    @Test
    fun `the four Phase 5 aspects are on Django by default and follow their own row`() {
        // **Reversed 2026-09-10, and the direction of the assertions is the whole change.** This
        // test used to prove these four default to SUPABASE and reach a Django backend only once
        // their row is flipped. All nine aspects are in EngineTransport.DJANGO_BY_DEFAULT now, so
        // with no row at all each resolves to Django, and the toggle is proven by flipping one the
        // OTHER way. What is pinned either way is that the ROW decides, never the aspect's name.
        //
        // **The transport is built from the same signedInConfig as `backends()`, and that is
        // load-bearing.** A default-constructed `EngineTransport(context)` is a signed-OUT device,
        // and DJANGO_BY_DEFAULT is conditional on the engine being usable - so a bare
        // `EngineTransport(context)` here answers SUPABASE while `backends()` answers Django, and
        // the two halves of this test would be describing two different devices.
        val transport = EngineTransport(context, EngineTestSupport.signedInConfig(context))
        context.getSharedPreferences("engine_transport", android.content.Context.MODE_PRIVATE)
            .edit().clear().apply()

        assertEquals(Transport.DJANGO, transport.transportFor(EngineBackends.ASPECT_BODY))

        assertTrue(backends().placesBackend() is DjangoPlacesBackend)
        assertTrue(backends().voiceNotesBackend() is DjangoVoiceNotesBackend)
        assertTrue(backends().bodyBackend() is DjangoBodyBackend)
        assertTrue(backends().memoryBackend() is DjangoMemoryBackend)

        // Nor does a default claim to be a fallback: nothing fell back, the aspect is ON Django,
        // and saying otherwise would put a sentence on the Setup screen about a flip that never
        // happened.
        assertTrue(!backends().isFallingBackToSupabase(EngineBackends.ASPECT_BODY))

        // The row still decides, in the direction that can now regress unnoticed: flipped by hand
        // to Supabase, the aspect leaves Django even though Django is the shipped default. (The
        // Supabase branch resolves to null in this environment because no Supabase project is
        // configured, which is itself right for an unconfigured install - so these pin "not
        // Django", never "is Supabase".)
        transport.setTransport(EngineBackends.ASPECT_VOICE_NOTES, Transport.SUPABASE)
        transport.setTransport(EngineBackends.ASPECT_BODY, Transport.SUPABASE)
        transport.setTransport(EngineBackends.ASPECT_MEMORY, Transport.SUPABASE)

        // Places is the exception (#509): its Supabase client is deleted, so an old stored SUPABASE
        // row (a pin made on the debug toggle, or a restored backup of one) is ignored and the
        // engine still answers. Nothing else may be left for it to resolve to.
        transport.setTransport(EngineBackends.ASPECT_PLACES, Transport.SUPABASE)
        assertTrue(backends().placesBackend() is DjangoPlacesBackend)
        // Voice notes are the same (#510): no Supabase path left, a stored SUPABASE row from an old
        // build is tolerated and ignored - the engine still serves them.
        assertTrue(backends().voiceNotesBackend() is DjangoVoiceNotesBackend)
        // #511: body has no Supabase path left, so an old stored SUPABASE row is ignored.
        assertTrue(backends().bodyBackend() is DjangoBodyBackend)
        // #512: memory is the same - its Supabase backend is deleted, the old row is ignored.
        assertTrue(backends().memoryBackend() is DjangoMemoryBackend)
    }

    @Test
    fun `ledger is on Django by default and an old stored row is ignored`() {
        // **Reversed 2026-09-10 with the four above**, and built from the same signedInConfig for
        // the same reason (see that test's note): ledger is in
        // EngineTransport.DJANGO_BY_DEFAULT now, so each resolves to Django with no row set.
        // `ledger` still answers TWO backends - the gated read-only half and the writable config
        // half - and both must move together, which is the property the ledger pair pins in
        // either direction. (Pantry left this case in #514: it has no Supabase path, see below.)
        val transport = EngineTransport(context, EngineTestSupport.signedInConfig(context))
        context.getSharedPreferences("engine_transport", android.content.Context.MODE_PRIVATE)
            .edit().clear().apply()

        assertEquals(Transport.DJANGO, transport.transportFor(EngineBackends.ASPECT_LEDGER))

        assertTrue(backends().ledgerBackend() is DjangoLedgerBackend)
        assertTrue(backends().ledgerConfigBackend() is DjangoLedgerConfigBackend)

        // Both ledger halves stay together when the single `ledger` row is flipped by hand.
        transport.setTransport(EngineBackends.ASPECT_LEDGER, Transport.SUPABASE)

        // #513: ledger has no Supabase path left, so an old stored SUPABASE row is ignored and
        // both halves stay on the engine together.
        assertTrue(backends().ledgerBackend() is DjangoLedgerBackend)
        assertTrue(backends().ledgerConfigBackend() is DjangoLedgerConfigBackend)
    }

    @Test
    fun `fleet resolves to the engine whatever an old stored transport row says`() {
        // #515: the Supabase fleet backend is deleted, so there is no transport to choose. This is
        // the duplicate-cars root cause: that backend read `vehicles` with no household filter
        // under a membership-only RLS policy, so a pin (or the no-engine fallback) pulled every
        // household's cars onto the phone. A row pinned to Supabase (a debug pin, or a restored
        // backup of one) is ignored, and with an engine the fleet backend is the engine's.
        EngineTransport(context).setTransport(EngineBackends.ASPECT_FLEET, Transport.SUPABASE)

        assertTrue(backends().fleetBackend() is DjangoFleetBackend)
        assertTrue(backends().isConfiguredFor(EngineBackends.ASPECT_FLEET))
        assertTrue(EngineBackends.ASPECT_FLEET !in EngineTransport.KNOWN_ASPECTS)
        assertTrue(EngineBackends.ASPECT_FLEET !in EngineTransport.DJANGO_BY_DEFAULT)
    }

    @Test
    fun `pantry resolves to the engine whatever an old stored transport row says`() {
        // #514: the Supabase pantry backend is deleted, so there is no transport to choose. A row
        // pinned to Supabase (a debug pin, or a restored backup of one) is ignored.
        EngineTransport(context).setTransport(EngineBackends.ASPECT_PANTRY, Transport.SUPABASE)

        assertTrue(backends().pantryBackend() is DjangoPantryBackend)
        assertTrue(backends().isConfiguredFor(EngineBackends.ASPECT_PANTRY))
        assertTrue(EngineBackends.ASPECT_PANTRY !in EngineTransport.KNOWN_ASPECTS)
        assertTrue(EngineBackends.ASPECT_PANTRY !in EngineTransport.DJANGO_BY_DEFAULT)
    }

    @Test
    fun `ledger, pantry and fleet with no engine token resolve to nothing`() {
        // Same guard, same reason as the Phase 5 case below: an explicit flip is honoured verbatim
        // even with no token, so a write fails loudly rather than being re-pointed at Supabase.
        // Pantry and fleet need no flip (#514, #515): with no engine they have nothing to resolve to.
        val transport = EngineTransport(context)
        transport.setTransport(EngineBackends.ASPECT_LEDGER, Transport.DJANGO)
        val signedOut = EngineConfig(
            context = context,
            encrypt = { plain -> "ENC($plain)" },
            decrypt = { blob -> blob.removePrefix("ENC(").removeSuffix(")") },
        )
        signedOut.clearSession()
        val backends = EngineBackends(context, signedOut)

        assertNull(backends.ledgerBackend())
        assertNull(backends.ledgerConfigBackend())
        assertNull(backends.pantryBackend())
        assertNull(backends.fleetBackend())
    }

    @Test
    fun `a Phase 5 aspect flipped to Django with no engine token resolves to nothing`() {
        // Same guard the slice aspects have: an explicit flip is honoured verbatim even with no
        // token, so the write fails loudly rather than being re-pointed at Supabase behind the
        // driver's back. See EngineTransport's class doc, third paragraph.
        val transport = EngineTransport(context)
        transport.setTransport(EngineBackends.ASPECT_BODY, Transport.DJANGO)
        transport.setTransport(EngineBackends.ASPECT_MEMORY, Transport.DJANGO)
        transport.setTransport(EngineBackends.ASPECT_PLACES, Transport.DJANGO)
        transport.setTransport(EngineBackends.ASPECT_VOICE_NOTES, Transport.DJANGO)
        val signedOut = EngineConfig(
            context = context,
            encrypt = { plain -> "ENC($plain)" },
            decrypt = { blob -> blob.removePrefix("ENC(").removeSuffix(")") },
        )
        signedOut.clearSession()
        val backends = EngineBackends(context, signedOut)

        assertNull(backends.bodyBackend())
        assertNull(backends.memoryBackend())
        assertNull(backends.placesBackend())
        assertNull(backends.voiceNotesBackend())
    }

    @Test
    fun `isConfiguredFor still answers for the aspect's OWN transport for the aspects that have one`() {
        EngineTransport(context).setTransport(EngineBackends.ASPECT_BODY, Transport.DJANGO)

        // body is on Django and this device has an address and a token, so it is configured; fleet
        // is engine-only (#515) and follows the same address and token.
        assertTrue(backends().isConfiguredFor(EngineBackends.ASPECT_BODY))
        assertTrue(backends().isConfiguredFor(EngineBackends.ASPECT_FLEET))
    }

    @Test
    fun `memory is not in the transport sets, so the debug row cannot flip it`() {
        assertTrue(EngineBackends.ASPECT_MEMORY !in EngineTransport.KNOWN_ASPECTS)
        assertTrue(EngineBackends.ASPECT_MEMORY !in EngineTransport.DJANGO_BY_DEFAULT)
    }
}
