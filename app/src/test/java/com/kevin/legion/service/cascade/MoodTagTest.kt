package com.kevin.legion.service.cascade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** [MoodTag] and [MoodHold]: the tag comes off, the words never change, the mood is checked. Pure. */
class MoodTagTest {

    /** [deltas] through one round of a [MoodHold]: the first mood it reported (null: none) and the words. */
    private fun hold(vararg deltas: String): Pair<Mood?, String> =
        run(listOf(deltas.toList())).let { it.first to it.words }

    /**
     * What one [MoodHold] did with [rounds]: each stretch of words with the mood in force when it went on.
     * The first mood comes before any words, and a later one is only neutral ([ReplySpeaker.mood]).
     */
    private class Run(val first: Mood?, val tones: List<Pair<Mood?, String>>) {
        val words = tones.joinToString("") { it.second }

        /** The words said in [mood]. */
        fun said(mood: Mood) = tones.filter { it.first == mood }.joinToString("") { it.second }
    }

    private fun run(rounds: List<List<String>>): Run {
        val h = MoodHold()
        val tones = mutableListOf<Pair<Mood?, String>>()
        var first: Mood? = null
        var mood: Mood? = null
        fun take(t: String) {
            h.takeMood()?.let {
                if (mood == null) {
                    first = it
                    assertEquals("the mood comes before any words", "", tones.joinToString("") { p -> p.second })
                } else {
                    assertEquals("only neutral follows the first mood", Mood.NEUTRAL, it)
                }
                mood = it
            }
            if (t.isNotEmpty()) tones += mood to t
        }
        for (deltas in rounds) {
            deltas.forEach { take(h.feed(it)) }
            take(h.endRound())
        }
        return Run(first, tones)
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
        // An unclosed tag loses only its head and a mood word after it (review 12-04 r3): every other word stays.
        assertEquals(Mood.UPBEAT to "Sure thing, done.", hold("[mood:upbeat Sure thing, done."))
        assertEquals(Mood.UPBEAT to "Sure thing, done. All set.", hold("[mood:upbeat Sure thing, done. All set."))
        assertEquals(Mood.WARM to "", hold("[mood:warm"))
    }

    /** [text] fed whole, split in two at every index, and one char at a time: every way it may stream. */
    private fun everyStream(text: String): List<Pair<Mood?, String>> =
        listOf(hold(text)) +
            (1 until text.length).map { hold(text.substring(0, it), text.substring(it)) } +
            listOf(hold(*text.map(Char::toString).toTypedArray()))

    /** Spaces as the voice hears them: a split tag may leave one more between two words. */
    private fun heard(words: String) = words.replace(Regex("\\s+"), " ").trim()

    /** Tags the model wrote that are not a mood word (review 12-04, F1): any of them leaked as words. */
    private val oddTags = listOf("[mood: very warm]", "[mood:upbeat, warm]", "[mood:up-beat]", "[mood:ex03_happy]")

    @Test
    fun `a tag with anything inside is removed whole and is neutral, however it streams`() {
        for (tag in oddTags) {
            for ((mood, words) in everyStream("$tag Hello.")) {
                assertEquals(tag, Mood.NEUTRAL, mood)
                assertEquals(tag, "Hello.", heard(words))
            }
        }
    }

    @Test
    fun `a tag with anything inside is removed mid-reply too, however it streams`() {
        for (tag in oddTags + "[mood:warm]") {
            for ((mood, words) in everyStream("Done. $tag And that's it.")) {
                assertEquals(tag, Mood.NEUTRAL, mood)
                assertEquals(tag, "Done. And that's it.", heard(words))
            }
        }
    }

    @Test
    fun `a known mood word parses with spaces or no colon, and a word that only starts with mood is text`() {
        for (tag in listOf("[mood: warm]", "[ mood : Warm ]", "[mood warm]", "[mood=warm]")) {
            for ((mood, words) in everyStream("$tag Hello.")) {
                assertEquals(tag, Mood.WARM, mood)
                assertEquals(tag, "Hello.", heard(words))
            }
        }
        for (tag in listOf("[mood_upbeat]", "[mood-upbeat]", "[mood_upbeat")) {
            for ((mood, words) in everyStream("$tag Hello.")) {
                assertEquals(tag, Mood.UPBEAT to "Hello.", mood to heard(words))
            }
        }
        assertEquals(Mood.NEUTRAL to "[moody] Hello.", hold("[moody] Hello."))
        assertEquals("[moody] Hello.", MoodTag.strip("[moody] Hello."))
    }

    @Test
    fun `the expression tag strip and the voice's text agree with the hold on every tag`() {
        for (tag in oddTags + "[mood:warm]") {
            assertEquals(tag, "Hello.", TtsTags.strip("$tag Hello."))
            assertEquals(tag, "Done. And that's it.", TtsTags.strip("Done. $tag And that's it."))
            assertEquals(tag, "Hello.", TtsTags.forSpeech("$tag Hello.", TtsTags.Budget()))
            assertEquals(tag, "Done. And.", TtsTags.forSpeech("Done. $tag And.", TtsTags.Budget()))
        }
    }

    /** [rounds] through one [MoodHold], each round's text fed as the given deltas then ended: first mood, words. */
    private fun rounds(vararg rounds: List<String>): Pair<Mood?, String> =
        run(rounds.toList()).let { it.first to it.words }

    /** Every way [text] may stream as the last round after [before]: whole, split at each index, char by char. */
    private fun everyRun(before: List<String>, text: String): List<Run> {
        val earlier = before.map(::listOf)
        return listOf(run(earlier + listOf(listOf(text)))) +
            (1 until text.length).map { run(earlier + listOf(listOf(text.substring(0, it), text.substring(it)))) } +
            listOf(run(earlier + listOf(text.map(Char::toString))))
    }

    private fun everySplit(before: List<String>, text: String): List<Pair<Mood?, String>> =
        everyRun(before, text).map { it.first to it.words }

    /** Nothing said dry holds a figure or bad news ([TtsTags.mustBePlain]); nothing said upbeat holds bad news. */
    private fun assertNoPlainWordsInTone(case: String, run: Run) {
        val dry = run.said(Mood.DRY)
        assertFalse("$case: said dry: \"$dry\"", TtsTags.mustBePlain(dry))
        val upbeat = run.said(Mood.UPBEAT)
        assertFalse("$case: said upbeat: \"$upbeat\"", TtsTags.badNews(upbeat))
    }

    /** Not "mood" in any case, and no bracket: nothing of a tag is said. */
    private fun assertNoTag(case: String, words: String) {
        assertFalse("$case -> $words", words.contains("mood", ignoreCase = true))
        assertFalse("$case -> $words", '[' in words || ']' in words)
    }

    /** Review 12-04 r2: a long or unclosed tag after the first words, or at the head of round 2, went out whole. */
    @Test
    fun `an unclosed or long tag is never said, after words, at the head, or at round 2's head`() {
        val unclosed = "[mood: warm Your quiz is due tonight, sir."
        val long = "[mood: very long and rambling tag that goes on and on] Hello."
        val cases = listOf(
            emptyList<String>() to "The car is fine. $unclosed",
            emptyList<String>() to "Done. $long",
            emptyList<String>() to unclosed,
            emptyList<String>() to long,
            emptyList<String>() to "[mood: apologetic and very sorry about all of that] Okay.",
            listOf("[mood:warm] The car is fine. ") to unclosed,
            listOf("[mood:warm] The car is fine. ") to long,
            listOf("Done. ") to "[MOOD = up-beat, 42 and more words that run past the reach",
        )
        for ((before, text) in cases) {
            for ((_, words) in everySplit(before, text)) assertNoTag(text, words)
        }
        val after = rounds(listOf("The car is fine. $unclosed")).second
        assertEquals("The car is fine. Your quiz is due tonight, sir.", after)
        val round2 = rounds(listOf("[mood:warm] The car is fine. "), listOf(long))
        assertEquals("The car is fine. Hello.", heard(round2.second))
        assertEquals("Your quiz is due tonight, sir.", TtsTags.strip(unclosed))
        assertEquals("Done. Hello.", TtsTags.strip("Done. $long"))
    }

    @Test
    fun `a sentence end inside a short closed tag does not cut it`() {
        for (tag in listOf("[mood: warm.]", "[mood:upbeat!]", "[mood: so warm? yes]")) {
            for ((_, words) in everySplit(emptyList(), "$tag Hello.")) assertEquals(tag, "Hello.", heard(words))
        }
    }

    @Test
    fun `a tag past every bound loses only its head, and every word after it is said`() {
        val rest = "on and ".repeat(40) + "on] Hello."
        for ((_, words) in everySplit(emptyList(), "Done. [mood: $rest")) assertEquals("Done. $rest", words)
    }

    /**
     * Review 12-04 r3: an unclosed tag was cut at its first `.`, `!` or `?`, so "$42.17" was said "17" and a
     * refusal went unsaid. Each is said whole, at the head, after words and at round 2's head.
     */
    @Test
    fun `an unclosed tag keeps every word, figure and line break, however it streams`() {
        val cases = listOf(
            "[mood:neutral You spent \$42.17 on groceries this week." to Mood.NEUTRAL,
            "[mood:warm Your checking balance is \$1,234.56 as of today." to Mood.WARM,
            "[mood:warm Dr. Lee moved your appointment to 3 p.m. Friday." to Mood.WARM,
            "[mood:sympathetic I can't send that, sir.\nAnything else?" to Mood.SYMPATHETIC,
            // Past [MoodTag.CAP], no `]` after a sentence end closes the tag.
            "[mood:sympathetic I can't send that, sir. Reply a] or b]." to Mood.SYMPATHETIC,
            "[mood:sympathetic Please call or text 988 right now, or 911 if you are in danger" to Mood.SYMPATHETIC,
            "[mood: Dr. Lee called." to Mood.NEUTRAL,
            "[mood: -5 degrees out there." to Mood.NEUTRAL,
            // Figures stay neutral: a dry tag with no `]` is still checked on its first sentence.
            "[mood:dry You spent \$42.17 on coffee." to Mood.NEUTRAL,
        )
        for ((text, mood) in cases) {
            val said = text.substringAfter(' ')
            for (got in everySplit(emptyList(), text)) assertEquals(text, mood to said, got)
            for (got in everySplit(listOf("Done. "), text)) assertEquals(text, Mood.NEUTRAL to "Done. $said", got)
            for ((_, words) in everySplit(emptyList(), "Done. $text")) assertEquals(text, "Done. $said", words)
            assertEquals(text, said, TtsTags.strip(text))
        }
    }

    @Test
    fun `an unclosed tag goes on at its first sentence end, or at the runaway bound with none`() {
        val h = MoodHold()
        val spent = "You spent \$42.17 on groceries this week. "
        assertEquals(spent, h.feed("[mood:neutral $spent"))
        assertEquals(Mood.NEUTRAL, h.takeMood())
        val plea = "please call or text nine eight eight right now ".repeat(4).trim()
        assertTrue(plea.length > MoodTag.RUNAWAY)
        val long = MoodHold()
        assertEquals(plea, long.feed("[mood:sympathetic $plea"))
        assertEquals(Mood.SYMPATHETIC, long.takeMood())
        assertEquals("", long.endRound())
    }

    @Test
    fun `a no-break space, a line separator or a non-ASCII digit after an unclosed tag's head reads as ASCII would`() {
        for (sp in listOf("\u00A0", "\u2028", "\u2009")) {
            val text = "[mood:${sp}warm Your quiz is due tonight, sir."
            for (got in everySplit(emptyList(), text)) {
                assertEquals(text, Mood.WARM to "Your quiz is due tonight, sir.", got)
            }
        }
        // A `-` before a figure is its sign, in any script's digits.
        val minus = "[mood: -\u0665 degrees out there."
        for (got in everySplit(emptyList(), minus)) assertEquals(Mood.NEUTRAL to "-\u0665 degrees out there.", got)
        // A no-break space after a sentence end is a sentence end.
        assertEquals(6, MoodTag.lastSentenceEnd("Done.\u00A0And"))
    }

    @Test
    fun `a line break inside a short tag still closes it at its bracket, however it streams`() {
        for (tag in listOf("[mood:\nwarm]", "[mood: warm\n]", "[mood:\r\nwarm]", "[\nmood:\r\nwarm\r\n]")) {
            for (got in everySplit(emptyList(), "$tag Hi.")) {
                assertEquals(tag, Mood.WARM to "Hi.", got.first to heard(got.second))
            }
            for ((_, words) in everySplit(listOf("Done. "), "$tag Hi.")) assertEquals(tag, "Done. Hi.", heard(words))
        }
    }

    @Test
    fun `any spaces, tabs or a line break before mood still open a tag`() {
        for (tag in listOf("[\tmood:warm]", "[    mood:warm]", "[\n mood: warm]")) {
            for ((mood, words) in everySplit(emptyList(), "$tag Hi.")) {
                assertEquals(tag, Mood.WARM to "Hi.", mood to heard(words))
            }
        }
    }

    @Test
    fun `the word mood outside a bracket is just a word`() {
        assertEquals(Mood.NEUTRAL to "I'm in a good mood today.", hold("I'm in a good mood today."))
        assertEquals("Mood: fine.", MoodTag.strip("Mood: fine."))
    }

    /**
     * The first mood as streams agree on it. Where [said] holds a figure or bad news, [MoodTag.guard] may
     * turn dry or upbeat at the first batch of words or at a later one, by how the text streamed, so those
     * fold to neutral; [assertNoPlainWordsInTone] holds every stream to never saying them in that tone.
     */
    private fun guarded(mood: Mood?, said: String) =
        if (TtsTags.mustBePlain(said) && mood in MoodTag.GUARDED + Mood.SYMPATHETIC) Mood.NEUTRAL else mood

    /**
     * Property, through [MoodHold] (guard and judging included): tags of each kind at the head, after words
     * and at round 2's head, split at every index. A closed tag (its `]` within [MoodTag.CAP], or within
     * [MoodTag.RUNAWAY] with no line break, `[` or sentence end before it) goes whole; an unclosed one loses
     * its head only. Never "mood" out, every stream agrees, and the words after the tag survive byte for
     * byte, figures, line breaks and brackets included. Fixed seed, so a failure names its input.
     */
    @Test
    fun `no tag of any shape is said and no word after it is lost, at any position, however it streams`() {
        val cases = TagCases(Random(1204))
        repeat(300) { n ->
            val c = cases.make(n)
            val text = c.lead + c.tag + c.said
            val case = "#$n ${c.before + text}"
            val outside = c.before.joinToString("") + c.lead
            val streams = everyRun(c.before, text)
            for (run in streams) {
                val words = run.words
                assertFalse("$case -> $words", words.contains("mood", ignoreCase = true))
                assertEquals(case, heard(streams.first().words), heard(words))
                assertEquals(case, guarded(streams.first().first, c.said), guarded(run.first, c.said))
                assertNoPlainWordsInTone(case, run)
                assertTrue("$case -> $words", words.startsWith(outside) && words.endsWith(c.said.trimStart()))
                assertEquals(case, heard(outside + c.said), heard(words))
            }
        }
    }

    /**
     * The property's inputs: case n is (earlier rounds, the words before the tag, the tag, the words after it).
     * Its position is n % 3 (head, after words, round 2's head); its kind n / 3 % 3 (closed within
     * [MoodTag.CAP], closed within [MoodTag.RUNAWAY], unclosed).
     */
    private class TagCases(private val rnd: Random) {
        private val vocab = listOf(
            "Done.", "The car is fine.", "Your quiz is due tonight, sir.", "Sure,", "it", "passed",
            "You spent \$42.17 on groceries.", "Your balance is \$1,234.56.", "Dr. Lee moved it to 3 p.m. Friday.",
            "I can't send that, sir.\nAnything else?", "Pick [1] or [2].", "call 988 now",
            "Mr. Moneybags spent forty dollars.", "Sorry, the payment failed.", "Bold choice.",
        )

        /** No line break, `[`, `]` or sentence end: a tag of these closes only at its own `]`. */
        private val bits =
            listOf("very", "warm,", "up-beat", "ex03_happy", "42", "\$42.17", "-", ",", "Dr", "p.m", "1,234.56")
        private val shortBodies = Mood.entries.map { it.word } +
            listOf("", "very warm", "so warm. yes", "upbeat!", "up-beat", "ex03_happy", "warm, dry", "\$42.17")

        data class Case(val before: List<String>, val lead: String, val tag: String, val said: String)

        fun make(n: Int): Case {
            val (before, lead) = when (n % 3) {
                0 -> emptyList<String>() to ""
                1 -> emptyList<String>() to sentence() + " "
                else -> listOf(sentence() + " ") to ""
            }
            val (tag, said) = when (n / 3 % 3) {
                0 -> head() + shortBodies.random(rnd) + "]" to " " + sentence()
                1 -> head().let { it + words(rnd.nextInt(MoodTag.CAP, MoodTag.RUNAWAY) - it.length) }
                    .take(MoodTag.RUNAWAY - 1) + "]" to " " + sentence()
                else -> head() + listOf("", "warm ", "dry ", "neutral ").random(rnd) to
                    sentence() + if (rnd.nextBoolean()) " " + words(rnd.nextInt(20, 220)) else ""
            }
            return Case(before, lead, tag, said)
        }

        private fun sentence() = List(rnd.nextInt(1, 4)) { vocab.random(rnd) }.joinToString(" ")

        private fun words(atLeast: Int) =
            buildString { while (length < atLeast) append(bits.random(rnd)).append(' ') }.trim()

        private fun head() = "[" + List(rnd.nextInt(0, 7)) { listOf(" ", "\t").random(rnd) }.joinToString("") +
            "mood".map { if (rnd.nextBoolean()) it.uppercaseChar() else it }.joinToString("") +
            listOf(":", "=", " : ", ": ", " ", "_", " - ").random(rnd)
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
    fun `a guarded mood lets words through a whole sentence at a time, each checked first`() {
        val h = MoodHold()
        assertEquals("", h.feed("[mood:upbeat] It "))
        assertEquals("", h.feed("passed"))
        assertNull(h.takeMood())
        assertEquals("It passed. ", h.feed(". Nice"))
        assertEquals(Mood.UPBEAT, h.takeMood())
        assertEquals("", h.feed(" work."))
        assertEquals("Nice work. ", h.feed(" The fee"))
        assertNull(h.takeMood())
        assertEquals("", h.feed(" fai"))
        assertEquals("The fee failed. ", h.feed("led. "))
        assertEquals(Mood.NEUTRAL, h.takeMood())
        assertEquals("Sorry.", h.feed("Sorry."))
        assertNull(h.takeMood())
    }

    /**
     * Review 12-04 r4: the guard judged only the first batch of words, so a figure or bad news after it went
     * out dry or upbeat by how the text was chunked. Each case at every split, after a tool round too:
     * nothing dry or upbeat holds one, and the words are exactly as written.
     */
    @Test
    fun `no bad news is said dry or upbeat, and no figure dry, however the stream is chunked`() {
        val cases = listOf(
            emptyList<String>() to "[mood:dry] Mr. Moneybags spent \$40.",
            emptyList<String>() to "[mood:dry] Bold choice. That cost \$40.",
            emptyList<String>() to "[mood:dry] Bold choice. That cost forty dollars. Noted. ",
            listOf("[mood:dry] Let me look.") to "You spent \$40 on coffee.",
            listOf("[mood:dry] Let me look. ") to "Bold choice. You spent \$40 on coffee.",
            emptyList<String>() to "[mood:upbeat] Done! Sorry, the payment failed.",
            emptyList<String>() to "[mood:upbeat] Done! The payment failed.",
            emptyList<String>() to "[mood:upbeat] Great news, it passed. It cost \$12.",
            listOf("[mood:upbeat] On it.") to "Your card was declined, an error.",
        )
        for ((before, text) in cases) {
            val said = (before + text).joinToString("") { TtsTags.strip(it) }
            val case = (before + text).toString()
            val streams = everyRun(before, text)
            for (run in streams) {
                assertNoPlainWordsInTone(case, run)
                assertEquals(case, heard(said), heard(run.words))
                assertTrue(case, run.first in MoodTag.GUARDED + Mood.NEUTRAL + Mood.SYMPATHETIC)
            }
            assertTrue("$case: some stream keeps the tone", streams.any { it.first in MoodTag.GUARDED })
        }
    }

    @Test
    fun `a later figure turns a dry reply neutral before it is said, and dry on a good figure is neutral`() {
        val r = run(listOf(listOf("[mood:dry] Mr. ", "Moneybags spent \$40.")))
        assertEquals(listOf(Mood.DRY to "Mr. ", Mood.NEUTRAL to "Moneybags spent \$40."), r.tones)
        assertEquals(Mood.NEUTRAL to "You have 3 events today.", hold("[mood:dry] You have 3 events today."))
    }

    /** Upbeat on a figure with no bad news stays upbeat, first batch or later, after a round of tools too. */
    @Test
    fun `upbeat on good news with a figure stays upbeat, however it streams`() {
        assertEquals(Mood.UPBEAT to "You saved 40 dollars.", hold("[mood:upbeat] You saved 40 dollars."))
        val cases = listOf(
            emptyList<String>() to "[mood:upbeat] Good morning! You have 3 events today.",
            emptyList<String>() to "[mood:upbeat] Happy birthday, sir. You are 41 today.",
            listOf("[mood:upbeat] Good morning. ") to "You have 3 events today.",
        ) + TtsTagsTest.GOOD_WITH_FIGURES.map { emptyList<String>() to "[mood:upbeat] $it" }
        for ((before, text) in cases) {
            val said = (before + text).joinToString("") { TtsTags.strip(it) }
            for (run in everyRun(before, text)) {
                val case = (before + text).toString()
                assertEquals(case, Mood.UPBEAT, run.first)
                assertEquals(case, heard(said), heard(run.said(Mood.UPBEAT)))
            }
        }
    }

    /**
     * Upbeat on a figure with bad news is never upbeat: neutral once upbeat words are out, sympathetic when
     * it is the first batch (as upbeat on any bad news is).
     */
    @Test
    fun `upbeat with a figure and bad news is never upbeat, neutral after upbeat words and sympathetic first`() {
        val overdue = "Your rent of \$1,200 is overdue."
        val r = run(listOf(listOf("[mood:upbeat] Good morning. ", overdue)))
        assertEquals(listOf(Mood.UPBEAT to "Good morning. ", Mood.NEUTRAL to overdue), r.tones)
        assertEquals(Mood.SYMPATHETIC to overdue, hold("[mood:upbeat] $overdue"))
        for (run in everyRun(emptyList(), "[mood:upbeat] Good morning. $overdue")) {
            assertFalse(run.tones.toString(), "overdue" in run.said(Mood.UPBEAT))
        }
    }

    /**
     * Review 12-04 r1 F1: bad news with a figure and none of the old marker words went upbeat. Each line,
     * however it streams: sympathetic as the first batch, neutral after upbeat words, and never a word of it
     * said upbeat. The moods are asserted, not read back through [TtsTags.badNews].
     */
    @Test
    fun `bad news with a figure and no old marker word is never said upbeat, first batch or later`() {
        val greeting = "Good morning. "
        for (bad in TtsTagsTest.BAD_WITH_FIGURES) {
            for (run in everyRun(emptyList(), "[mood:upbeat] $bad")) {
                assertEquals(bad, Mood.SYMPATHETIC, run.first)
                assertEquals(bad, heard(bad), heard(run.said(Mood.SYMPATHETIC)))
            }
            for (run in everyRun(emptyList(), "[mood:upbeat] $greeting$bad")) {
                assertEquals(bad, Mood.UPBEAT, run.first)
                assertEquals(bad, heard(greeting), heard(run.said(Mood.UPBEAT)))
                assertEquals(bad, heard(bad), heard(run.said(Mood.NEUTRAL)))
            }
        }
    }

    /** Review 12-04 r1 F1: the tag binds before a tool round, and the bad news comes after it. */
    @Test
    fun `upbeat set before a round of tools is sympathetic on the bad news after it`() {
        val over = "You're \$200 over budget."
        assertEquals(Mood.SYMPATHETIC to over, rounds(listOf("[mood:upbeat]"), listOf(over)))
        for (run in everyRun(listOf("[mood:upbeat]"), over)) {
            assertEquals(run.tones.toString(), Mood.SYMPATHETIC, run.first)
            assertEquals(run.tones.toString(), "", run.said(Mood.UPBEAT))
        }
    }

    /** Once bad news drops the tone, a good figure after it never lifts it back to upbeat. */
    @Test
    fun `the tone never rises again within a reply`() {
        val good = "You have 3 events today."
        val r = run(listOf(listOf("[mood:upbeat] Good morning. ", "That payment failed. ", good)))
        assertEquals(
            listOf(Mood.UPBEAT to "Good morning. ", Mood.NEUTRAL to "That payment failed. ", Mood.NEUTRAL to good),
            r.tones,
        )
        val texts = listOf(
            "[mood:upbeat] Good morning. That payment failed. $good",
            "[mood:upbeat] Sorry, that failed. $good",
        )
        for (text in texts) {
            for (run in everyRun(emptyList(), text)) {
                assertFalse("$text -> ${run.tones}", "events" in run.said(Mood.UPBEAT))
            }
        }
        assertEquals(Mood.SYMPATHETIC to "Sorry, that failed. $good", hold("[mood:upbeat] Sorry, that failed. $good"))
    }

    /** Review 12-04 r1 F7: the drop holds across rounds of tools, whichever round brought the bad news. */
    @Test
    fun `the tone never rises again in a later round`() {
        val good = "You have 3 events today."
        val r = run(listOf(listOf("[mood:upbeat] Good morning. "), listOf("That payment failed. "), listOf(good)))
        assertEquals(
            listOf(Mood.UPBEAT to "Good morning. ", Mood.NEUTRAL to "That payment failed. ", Mood.NEUTRAL to good),
            r.tones,
        )
        val same = run(listOf(listOf("[mood:upbeat] Good morning. ", "That payment failed. "), listOf(good)))
        assertEquals(r.tones, same.tones)
        // Upbeat words out first: the rest is neutral. Bad news first: sympathetic for the whole reply.
        val cases = listOf(
            listOf("[mood:upbeat] Good morning. ", "That payment failed. ") to Mood.UPBEAT,
            listOf("[mood:upbeat] Sorry, that failed. ") to Mood.SYMPATHETIC,
            listOf("[mood:upbeat]", "You're \$200 over budget. ") to Mood.SYMPATHETIC,
        )
        for ((before, first) in cases) {
            for (run in everyRun(before, good)) {
                val case = "$before -> ${run.tones}"
                assertEquals(case, first, run.first)
                assertFalse(case, "events" in run.said(Mood.UPBEAT))
                val later = if (first == Mood.UPBEAT) Mood.NEUTRAL else Mood.SYMPATHETIC
                assertTrue(case, heard(run.said(later)).endsWith(good))
            }
        }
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
