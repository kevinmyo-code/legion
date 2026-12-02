package com.kevin.legion.backend.engine

import com.kevin.legion.backend.BODY_NO_ENGINE
import com.kevin.legion.backend.FLEET_NO_ENGINE
import com.kevin.legion.backend.LEDGER_NO_ENGINE
import com.kevin.legion.backend.MEMORY_NO_ENGINE
import com.kevin.legion.backend.PANTRY_NO_ENGINE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The SYNC NOW row's "not synced" lines on a device with no engine address or sign-in (#516).
 *
 * The engine is the only backend, so with none every aspect syncs nothing. **A silent no-op is
 * indistinguishable from a setting that never took effect**, and the Setup screen is the one
 * surface that answers "is this phone actually talking to the engine" in words - so each aspect
 * says what did NOT happen. (The old "Django is this aspect's default now" fallback clause went
 * with the transport switch.)
 */
@RunWith(RobolectricTestRunner::class)
class EngineSyncNowFallbackTest {

    private val context = RuntimeEnvironment.getApplication()

    private fun signedOutConfig() = EngineConfig(
        context = context,
        encrypt = { plain -> "ENC($plain)" },
        decrypt = { blob -> blob.removePrefix("ENC(").removeSuffix(")") },
    ).also { it.clearSession() }

    @Test
    fun `with no engine signed in, events and checklists say in words that they sync nothing`() = runBlocking {
        val config = signedOutConfig()
        val syncNow = EngineSyncNow(context, EngineBackends(context, config))

        val text = syncNow.run()

        assertTrue(text, text.contains("Events: not synced. This device has no engine address or sign-in"))
        assertTrue(text, text.contains("Checklists: not synced. This device has no engine address or sign-in"))
    }

    @Test
    fun `with no engine signed in, the fleet line says in words that nothing synced`() = runBlocking {
        val syncNow = EngineSyncNow(context, EngineBackends(context, signedOutConfig()))

        val report = syncNow.run()

        assertTrue(report, report.lines().contains(FLEET_NO_ENGINE))
        assertTrue(FLEET_NO_ENGINE.contains("stay on this phone"))
        // #556: a car added or changed with no engine is queued now, so the line says so. It used to
        // assert the opposite (fleet had no outbox); only cars queue, hence the "A car" wording.
        assertTrue(FLEET_NO_ENGINE.contains("A car added or changed meanwhile is queued"))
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
}
