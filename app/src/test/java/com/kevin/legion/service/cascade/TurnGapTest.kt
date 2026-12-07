@file:Suppress("MaxLineLength") // test fixtures read best on one line

package com.kevin.legion.service.cascade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bench's per-turn gap line ([TurnGap]): the longest silence before the answer's first audio. */
class TurnGapTest {
    /** The line up to the #521 T1 fields (tts_first_ms included); the two `facts` tests below pin those. */
    private fun gap(line: String?): String = line!!.substringBefore(" first_sentence_at_ms=")

    @Test
    fun `a reply of the turn before is not this gap's answer, so its own first sound can still come`() {
        // Turn-timing review r2, 8: a turn queued behind a reply still sounding had that reply marked as its answer.
        val queued = TurnGap(eotAtMs = 5_000)
        assertTrue(queued.answers(5_000))
        assertFalse("the reply ends the turn of 1_000, not this one", queued.answers(1_000))
        queued.started(TurnGap.BACKCHANNEL, 5_300)
        queued.heard(5_350)
        val line = queued.firstSoundLine()!!
        assertEquals("first_sound_ms=350 handed_ms=300", line.substringBefore(" first_sound_after"))
    }

    @Test
    fun `facts - the answer's first text and audio and the turn's first tool, from his end of turn`() {
        val g = TurnGap(eotAtMs = 1_000)
        g.facts.toolStarted("list_events", "local", "list_events", 2_200)
        // Only the first tool and the first text count.
        g.facts.toolStarted("web_search", "slow", "web_search", 2_500)
        g.facts.firstText(3_100)
        g.facts.firstText(3_300)
        val line = g.line(3_900)!!
        assertEquals(
            "first_sentence_at_ms=2100 answer_audio_at_ms=2900 " +
                "tool_known_at_ms=1200 tool=list_events tool_kind=local key=list_events",
            line.substringAfter("first_sound_ms=2900 tts_first_ms=none "),
        )
    }

    @Test
    fun `facts - code's read taken back is not the turn's first tool, the model's own call is`() {
        val f = TurnFacts(eotAtMs = 1_000)
        f.toolStarted("money", "phone", "last_bought", 1_100)
        // Another tool's name takes nothing back.
        f.toolWithdrawn("day")
        assertEquals("tool_known_at_ms=100 tool=money tool_kind=phone key=last_bought", f.toolFields())
        f.toolWithdrawn("money")
        assertEquals(TurnFacts.NO_TOOL, f.toolFields())
        f.toolStarted("money", "phone", "last_bought", 2_400)
        assertEquals("tool_known_at_ms=1400 tool=money tool_kind=phone key=last_bought", f.toolFields())
    }

    @Test
    fun `facts - a turn with no tool and no text says none, never a number`() {
        val line = TurnGap(eotAtMs = 0).line(1_500)!!
        assertTrue(line, line.endsWith(
            "first_sentence_at_ms=none answer_audio_at_ms=1500 tool_known_at_ms=none tool=none tool_kind=none key=none",
        ))
        // A name off the wire is a token: nothing but letters, digits, `_` and `:`.
        assertEquals("ask:ask_fleet", TurnFacts.token("ask:ask_fleet"))
        assertEquals("rmrf_", TurnFacts.token("rm -rf\"\n_"))
        assertEquals("none", TurnFacts.token(" "))
    }

    @Test
    fun `tonight's shape - a backchannel then 3,9 s of nothing`() {
        val g = TurnGap(eotAtMs = 10_000)
        val bc = g.started(TurnGap.BACKCHANNEL, 10_600)
        g.ended(bc, 11_000)
        assertEquals(
            "gap_max_ms=3900 gap_after=backchannel fillers=backchannel answer_ms=4900 " +
                "first_sound_ms=600 tts_first_ms=none",
            gap(g.line(14_900)),
        )
    }

    @Test
    fun `wait lines fill the gap, and the longest stretch is named by what came before it`() {
        val g = TurnGap(eotAtMs = 0)
        g.ended(g.started(TurnGap.BACKCHANNEL, 600), 1_000)
        g.ended(g.started(TurnGap.WAIT, 2_800), 3_600)
        g.ended(g.started(TurnGap.TOOL, 3_700), 4_500)
        val line = gap(g.line(5_000))
        assertEquals(
            "gap_max_ms=1800 gap_after=backchannel fillers=backchannel+wait+tool answer_ms=5000 " +
                "first_sound_ms=600 tts_first_ms=none",
            line,
        )
    }

    @Test
    fun `tts_first_ms is the voice's share, from the first clip asked to its first audio`() {
        val g = TurnGap(eotAtMs = 1_000)
        assertEquals(
            "gap_max_ms=2500 gap_after=eot fillers=none answer_ms=2500 first_sound_ms=2500 tts_first_ms=700",
            gap(g.line(answerAtMs = 3_500, ttsAskedAtMs = 2_800)),
        )
    }

    @Test
    fun `no filler at all, the gap is the whole wait from his end of speech`() {
        val g = TurnGap(eotAtMs = 100)
        assertEquals(
            "gap_max_ms=1900 gap_after=eot fillers=none answer_ms=1900 " +
                "first_sound_ms=1900 tts_first_ms=none",
            gap(g.line(2_000)),
        )
    }

    @Test
    fun `a line still playing when the answer's audio is in covers the time up to it, and one line a turn`() {
        val g = TurnGap(eotAtMs = 0)
        g.ended(g.started(TurnGap.BACKCHANNEL, 600), 1_000)
        g.started(TurnGap.WAIT, 2_800)
        assertEquals(
            "gap_max_ms=1800 gap_after=backchannel fillers=backchannel+wait answer_ms=3100 " +
                "first_sound_ms=600 tts_first_ms=none",
            gap(g.line(3_100)),
        )
        assertNull(g.line(3_200))
    }

    @Test
    fun `the first sound is the acknowledgement at end of turn, then the first wait line about 3 s later`() {
        val g = TurnGap(eotAtMs = 0)
        g.ended(g.started(TurnGap.BACKCHANNEL, 40), 500)
        g.ended(g.started(TurnGap.WAIT, 500 + FillerTiming.FIRST_WAIT_GAP_MS), 3_800)
        assertEquals(
            "gap_max_ms=2500 gap_after=backchannel fillers=backchannel+wait answer_ms=4000 " +
                "first_sound_ms=40 tts_first_ms=none",
            gap(g.line(4_000)),
        )
    }

    @Test
    fun `first_sound_ms is when it was heard, handed_ms when it was handed over, every turn`() {
        val ack = TurnGap(eotAtMs = 10_700, speechEndAtMs = 10_000)
        ack.started(TurnGap.BACKCHANNEL, 10_715)
        // Handed over, not yet heard: no line yet.
        assertNull(ack.firstSoundLine())
        ack.heard(10_760)
        assertEquals("first_sound_ms=60 handed_ms=15 first_sound_after_speech_ms=760 kind=ack skip=-", ack.firstSoundLine())
        assertNull("once a turn", ack.firstSoundLine())
        assertNull(ack.silentLine())

        // 2026-11-21: an ack handed over at 15 ms and never heard used to log first_sound_ms=15.
        val stuck = TurnGap(eotAtMs = 0, speechEndAtMs = 0)
        stuck.started(TurnGap.BACKCHANNEL, 15)
        assertNull(stuck.firstSoundLine())
        assertEquals("first_sound_ms=none handed_ms=15 first_sound_after_speech_ms=none kind=ack skip=-", stuck.silentLine())

        val wait = TurnGap(eotAtMs = 0, speechEndAtMs = 0)
        wait.noteSkip("no_clip_fits")
        wait.started(TurnGap.WAIT, 1_500)
        wait.heard(1_560)
        assertEquals("first_sound_ms=1560 handed_ms=1500 first_sound_after_speech_ms=none kind=wait skip=no_clip_fits", wait.firstSoundLine())

        val answer = TurnGap(eotAtMs = 0, speechEndAtMs = 0)
        answer.noteSkip("answer_first")
        answer.answerHeard(900)
        answer.heard(950)
        assertEquals("first_sound_ms=950 handed_ms=900 first_sound_after_speech_ms=none kind=answer skip=answer_first", answer.firstSoundLine())

        val none = TurnGap(eotAtMs = 0)
        none.noteSkip("goodbye")
        none.heard(100)
        assertNull("nothing handed over: nothing to hear", none.firstSoundLine())
        assertEquals("first_sound_ms=none handed_ms=none first_sound_after_speech_ms=none kind=none skip=goodbye", none.silentLine())
        assertNull(none.silentLine())
    }
}
