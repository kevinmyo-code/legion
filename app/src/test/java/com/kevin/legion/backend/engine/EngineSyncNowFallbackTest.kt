package com.kevin.legion.backend.engine

import android.content.Context
import com.kevin.legion.backend.BODY_NO_ENGINE
import com.kevin.legion.backend.FLEET_NO_ENGINE
import com.kevin.legion.backend.LEDGER_NO_ENGINE
import com.kevin.legion.backend.MEMORY_NO_ENGINE
import com.kevin.legion.backend.PANTRY_NO_ENGINE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The SYNC NOW row's clause for the 2026-09-06 default flip's guard.
 *
 * Every aspect that still has a Supabase path defaults to [Transport.DJANGO], but only on a device
 * that holds an engine address and a token; without one it falls back to Supabase rather than
 * resolving to no backend at all. (`events` and `checklists` have no Supabase path since #508:
 * with no engine they say "not synced", asserted in the first case below.) **A fallback nobody is
 * told about is indistinguishable from a setting that never took effect**, and the Setup screen
 * is the one surface that answers "is this phone actually talking to the engine" in words - so
 * the fallback is said there.
 */
@RunWith(RobolectricTestRunner::class)
class EngineSyncNowFallbackTest {

    private val context = RuntimeEnvironment.getApplication()

    private fun signedOutConfig() = EngineConfig(
        context = context,
        encrypt = { plain -> "ENC($plain)" },
        decrypt = { blob -> blob.removePrefix("ENC(").removeSuffix(")") },
    ).also { it.clearSession() }

    /** Robolectric carries SharedPreferences across the tests in one class, and every case here
     * depends on nothing having been flipped by hand. */
    @Before
    fun clearStoredTransports() {
        context.getSharedPreferences("engine_transport", Context.MODE_PRIVATE).edit().clear().apply()
    }

    @Test
    fun `with no engine signed in, events and checklists say in words that they sync nothing`() = runBlocking {
        val config = signedOutConfig()
        val syncNow = EngineSyncNow(context, EngineBackends(context, config))

        val text = syncNow.run()

        assertTrue(text, text.contains("Events: not synced. This device has no engine address or sign-in"))
        assertTrue(text, text.contains("Checklists: not synced. This device has no engine address or sign-in"))
        assertEquals("", syncNow.fallbackNote(EngineBackends.ASPECT_EVENTS))
        assertEquals("", syncNow.fallbackNote(EngineBackends.ASPECT_CHECKLISTS))
    }

    @Test
    fun `with no engine signed in, an aspect that still has a Supabase path says why it is on Supabase`() {
        val syncNow = EngineSyncNow(context, EngineBackends(context, signedOutConfig()))

        // `body` is the example because it is still in EngineTransport.DJANGO_BY_DEFAULT (that set
        // outlived its Supabase client, #511); fleet, the old example, left it in #515. No aspect has
        // a live Supabase backend any more, so what is pinned is the wording of the note.
        val expected = " Django is this aspect's default now, but this device is not signed in " +
            "to an engine, so it is on Supabase."
        assertEquals(expected, syncNow.fallbackNote(EngineBackends.ASPECT_BODY))
    }

    @Test
    fun `with no engine signed in, the fleet line says in words that nothing synced`() = runBlocking {
        val syncNow = EngineSyncNow(context, EngineBackends(context, signedOutConfig()))

        val report = syncNow.run()

        assertTrue(report, report.lines().contains(FLEET_NO_ENGINE))
        assertTrue(FLEET_NO_ENGINE.contains("stay on this phone"))
        assertTrue(!FLEET_NO_ENGINE.contains("queued"))
    }

    @Test
    fun `with no engine signed in, the body line says in words that nothing synced`() = runBlocking {
        val syncNow = EngineSyncNow(context, EngineBackends(context, signedOutConfig()))

        val report = syncNow.run()

        assertTrue(report, report.lines().contains(BODY_NO_ENGINE))
        assertTrue(BODY_NO_ENGINE.contains("stay on this phone"))
    }

    @Test
    fun `with no engine signed in, the money line says in words that nothing synced`() = runBlocking {
        val syncNow = EngineSyncNow(context, EngineBackends(context, signedOutConfig()))

        val report = syncNow.run()

        assertTrue(report, report.lines().contains(LEDGER_NO_ENGINE))
        assertTrue(LEDGER_NO_ENGINE.contains("stay on this phone"))
    }

    @Test
    fun `with no engine signed in, the pantry line says in words that nothing synced`() = runBlocking {
        val syncNow = EngineSyncNow(context, EngineBackends(context, signedOutConfig()))

        val report = syncNow.run()

        assertTrue(report, report.lines().contains(PANTRY_NO_ENGINE))
        assertTrue(PANTRY_NO_ENGINE.contains("stay on this phone"))
    }

    @Test
    fun `with no engine signed in, the memory line says in words that nothing synced`() = runBlocking {
        val syncNow = EngineSyncNow(context, EngineBackends(context, signedOutConfig()))

        val report = syncNow.run()

        assertTrue(report, report.lines().contains(MEMORY_NO_ENGINE))
        assertTrue(MEMORY_NO_ENGINE.contains("wait on this phone"))
    }

    @Test
    fun `an aspect that was never on Django says nothing extra`() {
        // **`ledger` used to be this test's example and stopped being one on 2026-09-10**, when
        // all nine aspects moved into EngineTransport.DJANGO_BY_DEFAULT: ledger now HAS a Django
        // default, so on a signed-out device it genuinely did fall back and the note correctly
        // says so. There is no longer any KNOWN aspect that was never on Django, so the example
        // has to be a name that is not an aspect - which is also the only case the note is really
        // claiming anything about.
        val syncNow = EngineSyncNow(context, EngineBackends(context, signedOutConfig()))

        assertEquals("", syncNow.fallbackNote("some-future-aspect-nobody-named-yet"))
    }

    @Test
    fun `an explicitly flipped aspect says nothing extra, because nothing fell back`() {
        // The fallback covers the shipped default only. An aspect Kevin flipped by hand is
        // honoured verbatim - it resolves to no backend and the line above the note already says
        // so - rather than having its writes quietly re-pointed at Supabase.
        val config = signedOutConfig()
        EngineTransport(context, config).setTransport(EngineBackends.ASPECT_BODY, Transport.DJANGO)
        val syncNow = EngineSyncNow(context, EngineBackends(context, config))

        assertEquals("", syncNow.fallbackNote(EngineBackends.ASPECT_BODY))
    }

    @Test
    fun `signed in to an engine, there is nothing to explain`() {
        val config = EngineTestSupport.signedInConfig(context)
        val syncNow = EngineSyncNow(context, EngineBackends(context, config))

        assertEquals("", syncNow.fallbackNote(EngineBackends.ASPECT_BODY))
        assertEquals("", syncNow.fallbackNote(EngineBackends.ASPECT_EVENTS))
    }
}
