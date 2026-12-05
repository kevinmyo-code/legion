package com.kevin.legion.service.cascade

import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * A reply paused by a suspected barge-in ([BargeHold]) on the real player (review r1 L4). Robolectric's
 * track takes every write at once and reports it all played; [StillHead] holds its head at zero where
 * a test needs audio still ahead of the ear.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReplyPlayerPauseTest {

    /** A track whose head never moves: everything written stays ahead of the ear. */
    @Implements(AudioTrack::class)
    class StillHead : ShadowAudioTrack() {
        @Implementation
        override fun getPlaybackHeadPosition(): Int = 0
    }

    private val rate = 16_000

    /** [ms] of PCM16 mono at [rate]. */
    private fun pcm(ms: Int) = ByteArray(rate / MS_PER_S * ms * 2)

    /** A player with its track built and playing. */
    private fun started(): ReplyPlayer {
        val p = ReplyPlayer(rate, { false })
        assertTrue(p.write(pcm(20), p.generation()))
        return p
    }

    /** [p] writes [ms] on its own thread, as the speaker's writer does; the result lands in the reference. */
    private fun writeAside(p: ReplyPlayer, ms: Int): Pair<Thread, AtomicReference<Boolean?>> {
        val result = AtomicReference<Boolean?>(null)
        val gen = p.generation()
        return thread { result.set(p.write(pcm(ms), gen)) } to result
    }

    @Test
    fun `a rebuild ends every writer and head watch from before it, as a flush does`() = runBlocking<Unit> {
        // Turn-timing review r2, 4: the new track counts frames from zero, so a watch from before would
        // read the next reply's audio as its own.
        val p = started()
        val gen = p.generation()
        p.rebuild()
        assertFalse("a writer from before the rebuild writes nothing", p.write(pcm(20), gen))
        assertTrue("a writer after it builds the new track", p.write(pcm(20), p.generation()))
        val stale = HeadPast.await(
            0, p::headFrames, watchMs = DONE_MS, pollMs = 10, watching = { p.generation() == gen },
        )
        assertNull("the old watch ends, unheard", stale)
    }

    @Test
    fun `a write while paused waits for the resume, then finishes`() {
        val p = started()
        assertTrue(p.pause(p.generation()))
        val (writer, result) = writeAside(p, 200)
        writer.join(WAIT_MS)
        assertTrue("a paused write waits, it does not end the reply", writer.isAlive)
        assertTrue(p.resume())
        writer.join(DONE_MS)
        assertEquals(true, result.get())
        assertFalse("nothing is paused any more", p.resume())
    }

    @Test
    fun `a flush while a write waits on the pause ends that write`() {
        val p = started()
        assertTrue(p.pause(p.generation()))
        val (writer, result) = writeAside(p, 200)
        writer.join(WAIT_MS)
        assertTrue(writer.isAlive)
        p.flush()
        writer.join(DONE_MS)
        assertEquals("the cut reply's write is a no-op", false, result.get())
        assertFalse("a flush clears the pause", p.resume())
    }

    @Test
    fun `a pause that comes after a flush holds nothing, so the next reply plays`() {
        val p = started()
        // The fire read the generation, then a tap flushed before the pause landed (review r2 L2).
        val gen = p.generation()
        p.flush()
        assertFalse("nothing is paused", p.pause(gen))
        val (writer, result) = writeAside(p, 200)
        writer.join(DONE_MS)
        assertEquals("the next reply's write never waits on a pause", true, result.get())
        assertFalse(p.resume())
    }

    @Test
    fun `a pause longer than the drain's timeout does not end the drain`() = runBlocking {
        val p = started()
        assertTrue(p.pause(p.generation()))
        val drain = launch(Dispatchers.Default) { p.awaitDrained(timeoutMs = SHORT_DRAIN_MS) }
        delay(SHORT_DRAIN_MS * 5)
        assertTrue("held, not drained", drain.isActive)
        p.resume()
        withTimeout(DONE_MS) { drain.join() }
    }

    @Test
    @Config(shadows = [StillHead::class])
    fun `paused, what was written is still ahead of the ear`() {
        val p = ReplyPlayer(rate, { false })
        assertTrue(p.write(pcm(500), p.generation()))
        assertEquals(500L, p.aheadMs())
        assertTrue(p.pause(p.generation()))
        assertEquals("not heard while paused", 500L, p.aheadMs())
        p.resume()
        assertEquals(500L, p.aheadMs())
        p.flush()
        assertEquals(0L, p.aheadMs())
    }

    private companion object {
        const val MS_PER_S = 1_000
        const val WAIT_MS = 300L
        const val DONE_MS = 5_000L
        const val SHORT_DRAIN_MS = 200L
    }
}
