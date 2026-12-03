package com.kevin.legion.service

import android.Manifest
import android.app.Application
import android.content.Context
import android.media.AudioManager
import com.kevin.legion.ai.CompanionProfile
import com.kevin.legion.ai.GeminiKeyProvider
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.ProactiveRaiseRow
import com.kevin.legion.testutil.RoomTestReset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.LocalTime

/**
 * A raise the bus recorded as spoken that the engine then did not say (T5): the phone posts it, the
 * history row says notified, and his next words are not read as brushing off a line he never heard.
 * Made-up facts only.
 */
@RunWith(RobolectricTestRunner::class)
class ProactiveUnsaidTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var collector: Job? = null
    private val noon = LocalTime.of(12, 0)

    @Before
    fun setUp() {
        RoomTestReset.resetCarDatabaseSingleton()
        CompanionProfile.saveGeminiKey(context, "test-key")
        GeminiKeyProvider.init(context)
        ConversationState.setBusy(false)
        ProactiveSettings.overrideForTest(master = true, on = setOf(ProactiveCategory.WATCHES))
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL
        collector = scope.launch { ProactiveBus.requestSpeak.collect { } }
        runBlocking { withTimeout(WAIT_MS) { ProactiveBus.listeners.first { it > 0 } } }
    }

    @After
    fun tearDown() {
        runBlocking {
            collector?.cancelAndJoin()
            withTimeout(WAIT_MS) { ProactiveBus.listeners.first { it == 0 } }
        }
        scope.cancel()
        context.getSharedPreferences("companion_profile", Context.MODE_PRIVATE).edit().clear().apply()
        GeminiKeyProvider.init(context)
        ProactiveSettings.resetForTest()
        RoomTestReset.drainArchDiskIoPool()
    }

    private fun raise(rule: String) = ProactiveRaise(
        ruleId = rule, category = ProactiveCategory.WATCHES, reason = "A watched page changed.",
        facts = "The example page changed.", prompt = "(System: never sent)",
    )

    private fun row(rule: String): ProactiveRaiseRow = runBlocking {
        checkNotNull(CarDatabase.getDatabase(context).proactiveRaiseDao().lastForRule(rule))
    }

    @Test
    fun `a posted raise is recorded as notified and his next words do not count as declining it`() = runBlocking {
        val r = raise("watch_a")
        assertTrue(ProactiveBus.speakIfAllowed(context, r, time = noon) is ProactiveBus.RaiseOutcome.Raised)
        assertEquals(ProactiveRaiseRow.DELIVERY_SPOKEN, row("watch_a").delivery)

        ProactiveBus.noteUnsaid(context, r)
        ProactiveBus.noteReply(context, "no")

        assertEquals(ProactiveRaiseRow.DELIVERY_NOTIFIED, row("watch_a").delivery)
        assertFalse("he never heard it, so his next 'no' is not a brush-off", row("watch_a").declined)
    }

    @Test
    fun `a raise that was spoken still has its brush-off read (the control)`() = runBlocking {
        val r = raise("watch_b")
        ProactiveBus.speakIfAllowed(context, r, time = noon)
        ProactiveBus.noteReply(context, "no")
        assertTrue(row("watch_b").declined)
    }

    private companion object {
        const val WAIT_MS = 5_000L
    }
}
