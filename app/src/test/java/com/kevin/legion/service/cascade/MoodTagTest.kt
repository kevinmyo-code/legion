package com.kevin.legion.service.cascade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [MoodTag] and [MoodHold]: the tag comes off, the words never change, the mood is checked. Pure. */
class MoodTagTest {

    /** [deltas] through one round of a [MoodHold]: the mood it reported (null: none) and the text it let through. */
    private fun hold(vararg deltas: String): Pair<Mood?, String> {
        val h = MoodHold()
        val out = StringBuilder()
        var mood: Mood? = null
        fun take(t: String) {
            h.takeMood()?.let {
                assertNull("the mood is reported once", mood)
                assertEquals("the mood comes before any words", "", out.toString())
                mood = it
            }
            out.append(t)
        }
        deltas.forEach { take(h.feed(it)) }
        take(h.endRound())
        return mood to out.toString()
    }

    @Test
    fun `each mood parses and its tag never reaches the words`() {
        for (m in Mood.entries) {
            assertEquals(m to "Right then.", hold("[mood:${m.word}] Right then."))
        }
    }

    @Test
    fun `no tag is neutral at once, and the words are exactly as written`() {
        val h = MoodHold()
        assertEquals("Sure, ", h.feed("Sure, "))
        assertEquals(Mood.NEUTRAL, h.takeMood())
        assertNull(h.takeMood())
        assertEquals(Mood.NEUTRAL to "  Your timer is set.", hold("  Your timer is set."))
    }

    @Test
    fun `any other bracket is left exactly as written`() {
        assertEquals(Mood.NEUTRAL to "[1] The oil change.", hold("[", "1] The oil change."))
        assertEquals(Mood.NEUTRAL to "[note] buy milk", hold("[note] buy milk"))
        assertEquals(Mood.NEUTRAL to "[mo", hold("[mo"))
        assertEquals(Mood.NEUTRAL to "Pick [a] or [b].", hold("Pick [a] or [b]."))
    }

    @Test
    fun `unknown, malformed and empty tags are neutral and removed`() {
        assertEquals(Mood.NEUTRAL to "Hi.", hold("[mood:angry] Hi."))
        assertEquals(Mood.NEUTRAL to "Hi.", hold("[mood:] Hi."))
        assertEquals(Mood.NEUTRAL to "Sure thing, done.", hold("[mood:upbeat Sure thing, done."))
        assertEquals(Mood.NEUTRAL to "", hold("[mood:warm"))
    }

    @Test
    fun `a tag split across deltas is held until it closes`() {
        val h = MoodHold()
        assertEquals("", h.feed("["))
        assertEquals("", h.feed("mo"))
        assertEquals("", h.feed("od: Warm"))
        assertNull(h.takeMood())
        assertEquals("All ", h.feed("] All "))
        assertEquals(Mood.WARM, h.takeMood())
        assertEquals("good.", h.feed("good."))
    }

    @Test
    fun `a tag after the start is removed and ignored`() {
        assertEquals(Mood.NEUTRAL to "Done. And that's it.", hold("Done. [mood:dry]And that's it."))
        assertEquals(Mood.WARM to "Done. And that's it.", hold("[mood:warm] Done. [mo", "od:upbeat] And that's it."))
    }

    @Test
    fun `whatever is held at a round's end goes on, an unclosed tag head dropped`() {
        val h = MoodHold()
        assertEquals("Okay ", h.feed("Okay "))
        assertEquals("", h.feed("[mood:dr"))
        assertEquals("", h.endRound())
    }

    @Test
    fun `dry on a figure or bad news is neutral, upbeat on bad news is sympathetic`() {
        val spent = "You spent 40 dollars on coffee."
        assertEquals(Mood.NEUTRAL to spent, hold("[mood:dry] $spent"))
        assertEquals(Mood.NEUTRAL to "That payment failed.", hold("[mood:dry] That payment failed."))
        assertEquals(Mood.DRY to "Bold choice, skipping leg day.", hold("[mood:dry] Bold choice, skipping leg day."))
        val failed = "Sorry, the car failed inspection."
        assertEquals(Mood.SYMPATHETIC to failed, hold("[mood:upbeat] $failed"))
        assertEquals(Mood.UPBEAT to "Great news, it passed.", hold("[mood:upbeat] Great news, it passed."))
    }

    @Test
    fun `a guarded mood waits for the first sentence only, then lets the words through`() {
        val h = MoodHold()
        assertEquals("", h.feed("[mood:upbeat] It "))
        assertEquals("", h.feed("passed"))
        assertNull(h.takeMood())
        assertEquals("It passed. Nice", h.feed(". Nice"))
        assertEquals(Mood.UPBEAT, h.takeMood())
        assertEquals(" work.", h.feed(" work."))
    }

    @Test
    fun `a guarded mood with no words yet waits through a round of tools`() {
        val h = MoodHold()
        assertEquals("", h.feed("[mood:dry]"))
        assertEquals("", h.endRound())
        assertNull(h.takeMood())
        assertEquals("", h.feed("Twelve dollars, "))
        assertEquals("", h.feed("gone."))
        assertEquals("Twelve dollars, gone.", h.endRound())
        assertEquals(Mood.NEUTRAL, h.takeMood())
    }

    @Test
    fun `a long first sentence is judged at the cap`() {
        val long = "a".repeat(MoodTag.JUDGE_CAP)
        val h = MoodHold()
        assertEquals("", h.feed("[mood:dry] "))
        assertEquals(long, h.feed(long))
        assertEquals(Mood.DRY, h.takeMood())
    }

    @Test
    fun `strip removes whole tags only, and the expression tag strip does too`() {
        assertEquals("Hi there.", MoodTag.strip("[mood:warm] Hi there."))
        assertEquals("[1] item", MoodTag.strip("[1] item"))
        assertEquals("Hi there.", TtsTags.strip("[mood:warm] Hi <chuckle> there."))
        assertEquals("Hi there.", TtsTags.forSpeech("[mood:warm] Hi there.", TtsTags.Budget()))
    }

    @Test
    fun `moods are offered only on the ex03 neutral voice, and only those the service lists`() {
        val all = Mood.entries.mapNotNull { it.voice }
        assertEquals(Mood.entries.toSet(), Mood.offered(Mood.NEUTRAL_VOICE, all))
        assertEquals(emptySet<Mood>(), Mood.offered("ears_p039", all))
        assertEquals(emptySet<Mood>(), Mood.offered(null, all))
        assertEquals(setOf(Mood.NEUTRAL, Mood.WARM), Mood.offered(Mood.NEUTRAL_VOICE, listOf("ex03_calm")))
    }

    @Test
    fun `the prompt line is there only for a voice with moods, and names only those`() {
        assertEquals("", MoodTag.promptNote(emptySet()))
        assertEquals("", MoodTag.promptNote(setOf(Mood.NEUTRAL)))
        val note = MoodTag.promptNote(setOf(Mood.NEUTRAL, Mood.WARM))
        assertTrue(note.contains("[mood:neutral]") && note.contains("[mood:warm]"))
        assertTrue(!note.contains("[mood:dry]"))
        assertTrue(note.contains("never changes what you say"))
    }
}
