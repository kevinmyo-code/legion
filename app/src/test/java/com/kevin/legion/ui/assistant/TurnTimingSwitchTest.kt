package com.kevin.legion.ui.assistant

import android.app.Application
import com.kevin.legion.service.cascade.TurnMark
import com.kevin.legion.service.cascade.TurnTimingReadout
import com.kevin.legion.service.cascade.TurnTimingSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * "Show turn timing" flipped while a conversation is open: the conversation's session already holds
 * the feed, and the screen's ViewModel follows the switch at once. On, the first turn after the switch
 * is timed whole (nothing partial before it); off, the page is the normal one again at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TurnTimingSwitchTest {
    private val dispatcher = StandardTestDispatcher()
    private val app get() = RuntimeEnvironment.getApplication() as Application

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        TurnTimingSettings.setShow(app, false)
    }

    @After
    fun tearDown() {
        TurnTimingSettings.setShow(app, false)
        Dispatchers.resetMain()
    }

    @Test
    fun `flipped on and off in an open conversation, the readout follows at once`() = runTest(dispatcher) {
        val vm = AssistantChatViewModel(app)
        backgroundScope.launch { vm.state.collect {} }
        // The session took its feed when the conversation opened, with the setting off.
        val feed = TurnTimingReadout.forConversation(app)
        advanceUntilIdle()
        assertNull(vm.state.value.timing)

        // A turn already under way when it is switched on is never shown in part.
        val before = feed.start(DECIDED, DECIDED - 340, "cloud")
        assertNull(before)
        TurnTimingSettings.setShow(app, true)
        advanceUntilIdle()
        assertEquals(TurnTimingUi(latest = null, earlier = emptyList()), vm.state.value.timing)

        // The next turn is timed from its start: the end of his speech is there.
        val next = checkNotNull(feed.start(DECIDED + 20_000, DECIDED + 19_660, "cloud"))
        next.mark(TurnMark.AnswerHeard(DECIDED + 21_460))
        advanceUntilIdle()
        val latest = vm.state.value.timing!!.latest!!
        assertEquals(TurnReadout.Origin.SPEECH_END, latest.origin)
        assertEquals(TurnReadout.Counter.Answer(1_800), latest.counter)

        // Off mid-turn: gone at once, and the turn's later marks do not bring it back.
        TurnTimingSettings.setShow(app, false)
        advanceUntilIdle()
        assertNull(vm.state.value.timing)
        next.mark(TurnMark.ReplyEnded(DECIDED + 25_000))
        TurnTimingSettings.setShow(app, true)
        advanceUntilIdle()
        assertEquals(TurnTimingUi(latest = null, earlier = emptyList()), vm.state.value.timing)
    }

    @Test
    fun `a new conversation opens on an empty readout, never the last one's figures`() = runTest(dispatcher) {
        TurnTimingSettings.setShow(app, true)
        val vm = AssistantChatViewModel(app)
        backgroundScope.launch { vm.state.collect {} }
        val last = checkNotNull(TurnTimingReadout.forConversation(app).start(DECIDED, DECIDED - 340, "cloud"))
        last.mark(TurnMark.AnswerHeard(DECIDED + 1_460))
        advanceUntilIdle()
        assertEquals(TurnReadout.Counter.Answer(1_800), vm.state.value.timing!!.latest!!.counter)

        // The next conversation's session takes its feed as it opens.
        TurnTimingReadout.forConversation(app)
        advanceUntilIdle()
        assertEquals(TurnTimingUi(latest = null, earlier = emptyList()), vm.state.value.timing)
        // The last conversation's reply ending late does not bring it back.
        last.mark(TurnMark.ReplyEnded(DECIDED + 5_000))
        advanceUntilIdle()
        assertEquals(TurnTimingUi(latest = null, earlier = emptyList()), vm.state.value.timing)
    }

    private companion object {
        const val DECIDED = 100_000L
    }
}
