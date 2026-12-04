package com.kevin.legion.service.cascade

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Barge-in turned off under a reply that played on after a held fire (review r2 L1): leaving call
 * audio rebuilds the player, and that waits for the reply's end, so the rest of the reply is heard.
 * [ReplyPlayerPauseTest.StillHead] keeps what was written ahead of the ear.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ReplyPlayerPauseTest.StillHead::class])
class AtReplyEndTest {

    private val rate = 16_000

    @Test
    fun `a rebuild asked for while a reply plays waits for its end, so the rest of it plays`() {
        var playing = true
        val p = ReplyPlayer(rate, { false })
        p.write(ByteArray(rate / MS_PER_S * REST_MS * 2), p.generation())
        val atEnd = AtReplyEnd { playing }
        atEnd.run { p.rebuild() }
        assertEquals("the rest of the reply is still ahead of the ear", REST_MS.toLong(), p.aheadMs())
        playing = false
        atEnd.ended()
        assertEquals("rebuilt at the reply's end", 0L, p.aheadMs())
    }

    @Test
    fun `with no reply playing the work runs at once, and owed work runs once`() {
        var playing = false
        var runs = 0
        val atEnd = AtReplyEnd { playing }
        atEnd.run { runs++ }
        assertEquals(1, runs)
        playing = true
        atEnd.run { runs++ }
        assertEquals("owed, not run", 1, runs)
        atEnd.ended()
        atEnd.ended()
        assertEquals("run once at the end", 2, runs)
    }

    private companion object {
        const val MS_PER_S = 1_000
        const val REST_MS = 500
    }
}
