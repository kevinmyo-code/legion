package com.kevin.legion.service.cascade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.LocalDateTime
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.w3c.dom.Element

/**
 * [WaitLineState] (#521 reviews r1 and r2): every conversation is a new session, so what the wait
 * lines carry to the next one goes through real SharedPreferences. Each `WaitLineState(...)` here is
 * a fresh conversation; made-up words and times. Robolectric for SharedPreferences.
 */
@RunWith(RobolectricTestRunner::class)
class WaitLineStateTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val night = LocalDateTime.of(2026, 12, 3, 23, 0)
    private val noon = LocalDateTime.of(2026, 12, 3, 12, 0)
    private val weather = "what's the weather like tomorrow"
    private val againOnly = { line: String, _: Int -> line in WaitLinePools.AGAIN }

    /** A fresh conversation's first wait line at [at] for [words], said; its pool and line. */
    private fun opens(
        at: LocalDateTime,
        words: String,
        persist: Boolean = true,
        inHand: (String, Int) -> Boolean = { _, _ -> true },
    ) = runBlocking {
        val state = WaitLineState(ctx, persist) { at }
        state.heard(words)
        val ask = WaitLineState.Ask(0, words, saidThisTurn = setOf("Mm."))
        state.choose(ask, inHand) { _, _ -> 800L }?.also { (pool, chosen) -> state.said(pool, chosen.line, 0) }
    }

    private fun stored() = ctx.getSharedPreferences(WaitLineState.PREFS, Context.MODE_PRIVATE).all

    @Test
    fun `two fresh conversations in a row open on different lines, and only one on a time-of-day line`() {
        val a = checkNotNull(opens(night, weather))
        val b = checkNotNull(opens(night.plusMinutes(10), weather))
        assertNotEquals(a.second.line, b.second.line)
        // The first may have a time-of-day line; the second's first turn may not.
        assertEquals(WaitLinePools.Pool.TOD, a.first.pool)
        assertNotEquals(WaitLinePools.Pool.TOD, b.first.pool)
    }

    @Test
    fun `with the switch off, fresh conversations still open on different neutral lines`() {
        VoiceEngineSettings.setTimeOfDayLines(ctx, false)
        val firsts = (0 until 8).map { checkNotNull(opens(noon.plusMinutes(it.toLong()), weather)) }
        assertTrue(firsts.all { it.first.pool == WaitLinePools.Pool.NEUTRAL })
        val lines = firsts.map { it.second.line }
        assertTrue(lines.toString(), lines.zipWithNext().none { (x, y) -> x == y })
        // Not one fixed opener: the rotation goes on from where the last conversation left it.
        assertTrue(lines.toString(), lines.toSet().size >= 5)
    }

    @Test
    fun `no first wait line names a subject, whatever he asked`() {
        // Review r2: word lists guessed the subject and each was fooled, so none is guessed.
        val unnamed = WaitFillers.LINES + WaitLinePools.TOD.values.flatten()
        for ((i, words) in (NOT_THE_SUBJECT + PLAINLY_THE_SUBJECT).withIndex()) {
            val (pool, chosen) = checkNotNull(opens(noon.plusMinutes(i.toLong()), words))
            assertTrue(words, pool.pool == WaitLinePools.Pool.TOD || pool.pool == WaitLinePools.Pool.NEUTRAL)
            assertTrue(words, chosen.line in unnamed)
        }
    }

    @Test
    fun `at most one conversation's first turn in three gets a time-of-day line, never two running`() {
        val pools = (0 until 9).map { checkNotNull(opens(noon.plusMinutes(it.toLong()), weather)).first.pool }
        val tod = pools.map { it == WaitLinePools.Pool.TOD }
        assertTrue(tod.toString(), tod.zipWithNext().none { (x, y) -> x && y })
        assertEquals(tod.toString(), 3, tod.count { it })
    }

    @Test
    fun `again is said only after a late conversation the night before`() {
        // He spoke late on the 3rd, with nothing on record before: the "again" line is not offered,
        // and nothing else is in hand.
        assertNull(opens(night, weather, inHand = againOnly))
        // Past midnight on the night of the 4th, the night before is on record: "again".
        val next = opens(night.plusDays(1).plusHours(2), weather, inHand = againOnly)
        assertNotNull(next)
        assertTrue(next!!.second.line in WaitLinePools.AGAIN)
    }

    @Test
    fun `a night skipped is not again`() {
        opens(night, weather)
        opens(noon.plusDays(1), weather)
        opens(noon.plusDays(1).plusMinutes(1), weather)
        // The 3rd was late, the 4th was not: on the night of the 5th there is no "again".
        assertNull(opens(night.plusDays(2), weather, inHand = againOnly))
    }

    @Test
    fun `the time-of-day switch is on by default and off stops the lines`() {
        assertTrue(VoiceEngineSettings.timeOfDayLines(ctx))
        VoiceEngineSettings.setTimeOfDayLines(ctx, false)
        assertFalse(VoiceEngineSettings.timeOfDayLines(ctx))
        // Off: a first turn that would have had one (nothing on record) gets a neutral line.
        assertEquals(WaitLinePools.Pool.NEUTRAL, checkNotNull(opens(night, weather)).first.pool)
        VoiceEngineSettings.setTimeOfDayLines(ctx, true)
        assertEquals(WaitLinePools.Pool.TOD, checkNotNull(opens(night.plusMinutes(1), weather)).first.pool)
    }

    @Test
    fun `a noise at half past eleven goes on no record, so the next night has no again`() {
        // Review r3 F2: a turn with no words (a cough, a blank transcript) is not him up late.
        WaitLineState(ctx) { night.plusMinutes(30) }.heard("")
        WaitLineState(ctx) { night.plusMinutes(31) }.heard("  ")
        assertEquals(stored().toString(), "", stored()["late_nights"] ?: "")
        assertNull(opens(night.plusDays(1), weather, inHand = againOnly))
    }

    @Test
    fun `with the time-of-day lines off, a late night goes on no record`() {
        // Review r2 finding 4.
        VoiceEngineSettings.setTimeOfDayLines(ctx, false)
        opens(night, weather)
        assertEquals(stored().toString(), "", stored()["late_nights"] ?: "")
        // Switched back on the next night: nothing says he was up late the night before.
        VoiceEngineSettings.setTimeOfDayLines(ctx, true)
        assertNull(opens(night.plusDays(1), weather, inHand = againOnly))
    }

    @Test
    fun `a test session reads, keeps and records nothing`() {
        // Review r2 finding 2: adb test turns at night are not his late nights.
        opens(night, weather, persist = false)
        opens(night.plusDays(1), weather, persist = false)
        assertTrue(stored().toString(), stored().isEmpty())
        // His own conversation the night after: no "again" stands on the test turns.
        assertNull(opens(night.plusDays(2), weather, inHand = againOnly))
        // And a test session does not start from his rotation: it opens as a fresh install would.
        val kept = stored().toString()
        val test = checkNotNull(opens(night.plusDays(2), weather, persist = false))
        assertEquals(WaitLinePools.Pool.TOD, test.first.pool)
        assertEquals(kept, stored().toString())
    }

    @Test
    fun `the state has its own file, kept out of every backup, and the old keys are dropped`() {
        // Review r2 finding 3: the file says when he spoke late.
        val old = ctx.getSharedPreferences("voice_engine", Context.MODE_PRIVATE)
        old.edit().putInt("wait_index", 7).putString("late_nights", "2026-12-02").commit()
        VoiceEngineSettings.setSpeculate(ctx, false)
        opens(night, weather)
        assertFalse(old.contains("wait_index"))
        assertFalse(old.contains("late_nights"))
        assertFalse("another setting is left alone", VoiceEngineSettings.speculate(ctx))
        assertTrue(stored().containsKey("late_nights"))
        val file = "${WaitLineState.PREFS}.xml"
        val rules = res("data_extraction_rules.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            assertTrue(section, file in excludedPrefs(rules, section))
        }
        assertTrue("legacy auto backup", file in excludedPrefs(res("backup_rules.xml"), null))
    }

    private fun res(name: String): File =
        listOf("src/main/res/xml", "app/src/main/res/xml").map { File(it, name) }.first { it.isFile }

    /** The `sharedpref` paths excluded under [section] (a tag name, or the root for the legacy file). */
    private fun excludedPrefs(file: File, section: String?): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val root = (if (section == null) doc.documentElement else doc.getElementsByTagName(section).item(0)) as Element
        val nodes = root.getElementsByTagName("exclude")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .filter { it.getAttribute("domain") == "sharedpref" }
            .map { it.getAttribute("path") }
            .toSet()
    }

    private companion object {
        /** Every sentence reviews r1 and r2 caught naming the wrong subject, and the ones they held out. */
        val NOT_THE_SUBJECT = listOf(
            "remind me to call Bill tomorrow", "do you recall what Mia said", "I want to spend the evening with Mia",
            "text Mia I'm in the car", "I spent the day with Mia", "I spent last night with Mia",
            "search my calendar for the car appointment", "play some cartoon music please",
            "I spent this week at my mom's", "we spent this weekend at the lake", "spend this month writing",
            "I spent last week sick", "how much time did I spend sleeping", "how much did I spend sleeping last night",
            "the bank of the river was flooded", "drive me to the bank", "how far is the bank",
            "set a reminder at the bank", "remind me to go to the bank", "remind me to pay the bills",
            "the bills are a band", "play the bills", "where is the car", "is the car locked",
            "the car's in the garage, remind me to grab my bag", "text Mia the car's ready",
            "tell Mia my car's outside", "send Mia a message that my car's here",
            "what time does the car service close", "book the car service for the airport", "call the car service",
            "remind me the car insurance guy is coming", "what's the mpg on a prius in general",
            "check engine light meaning", "read me the news about Tesla recalls", "is the car due",
            "who is the car due to", "can I afford to take a nap", "how much do I owe Mia for lunch",
            "how much money does Elon have", "what's the balance of power", "the balances in yoga",
            "my accounts on twitter", "log into my accounts", "our savings are fine, play music",
            "spent on the couch all day", "I spent on the couch all evening", "what's my schedule like on mpg",
            "what's the odometer of the universe", "my car's playlist please", "play my car's playlist",
            "search my calendar", "look up my schedule", "remind me to look up the bank hours",
            "how much time did I spend on my phone this week", "where did I spend last Christmas",
            "do I need a car in Tokyo", "any good car movies I should watch",
            "when I get to my car turn the heater on", "what's my favourite car movie",
            "what's a good playlist for my car", "what's the weather for my meeting",
            "how many calories in my meeting snack",
        )

        /** Plainly about one subject: still no line names it before a tool says so. */
        val PLAINLY_THE_SUBJECT = listOf(
            "how much did I spend this month", "when's my car due for service", "what's on my calendar tomorrow",
        )
    }
}
