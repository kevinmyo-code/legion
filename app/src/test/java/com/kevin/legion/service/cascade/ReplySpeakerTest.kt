@file:Suppress("MaxLineLength", "ReturnCount", "EmptyFunctionBlock") // test fixtures: invented JSON and wire frames read best on one line

package com.kevin.legion.service.cascade

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** [ReplySpeaker] against a fake voice: order, streaming, first-audio deadline, failure, interrupt. */
class ReplySpeakerTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * A fake voice. Each clip sends one frame per word (the word's bytes) and then completes. With
     * [streamLive] a streamed clip speaks each word as it is appended, as the laptop's does, so its
     * audio plays while its text is still growing.
     */
    private class FakeVoice(
        override val streamsText: Boolean = false,
        val silentFor: Set<String> = emptySet(),
        val failFor: Set<String> = emptySet(),
        val refuseStream: Boolean = false,
        val frameDelayMs: Long = 0,
        groups: Boolean = false,
        val streamLive: Boolean = false,
        override val moods: Set<Mood> = emptySet(),
    ) : TextToSpeech {
        override val sampleRate = 24_000
        override val groupsSentences = groups
        val asked = Collections.synchronizedList(mutableListOf<String>())

        /** Each clip's tone, in the order asked. */
        val tones = Collections.synchronizedList(mutableListOf<Mood>())
        private var nextId = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        inner class Clip(override val id: Int, initial: String, val streamed: Boolean) : StreamingSpeechClip {
            override val frames = Channel<ByteArray>(Channel.UNLIMITED)
            private val done = CompletableDeferred<TtsOutcome>()
            private val sb = StringBuffer(initial)
            override val text: String get() = sb.toString()

            fun produce() = scope.launch {
                val t = text.trim()
                if (t in failFor) {
                    done.complete(TtsOutcome.Failed("internal"))
                    frames.close()
                    return@launch
                }
                if (t in silentFor) return@launch // never answers: the first-audio deadline must catch it
                for (w in t.split(" ")) {
                    if (done.isCompleted) break
                    delay(frameDelayMs)
                    frames.trySend(w.toByteArray())
                }
                if (done.complete(TtsOutcome.Done(10, 5))) frames.close()
            }

            override fun append(text: String) {
                sb.append(text)
                if (streamLive) text.split(" ").filter { it.isNotBlank() }.forEach { frames.trySend(it.toByteArray()) }
            }

            override fun finish() {
                if (streamLive) {
                    if (done.complete(TtsOutcome.Done(10, 5))) frames.close()
                } else if (refuseStream) {
                    done.complete(TtsOutcome.Failed("bad_request"))
                    frames.close()
                } else {
                    produce()
                }
            }

            override fun cancel() {
                if (done.complete(TtsOutcome.Cancelled)) frames.close()
            }

            override suspend fun outcome() = done.await()
        }

        override fun speak(text: String): SpeechClip = speak(text, Mood.NEUTRAL)

        override fun speak(text: String, mood: Mood): SpeechClip {
            asked.add(text)
            tones.add(mood)
            return Clip(nextId++, text, false).also { it.produce() }
        }

        override fun openStream(): StreamingSpeechClip = openStream(Mood.NEUTRAL)

        override fun openStream(mood: Mood): StreamingSpeechClip {
            asked.add("<stream>")
            tones.add(mood)
            return Clip(nextId++, "", true)
        }
    }

    private class Ear {
        val heard = Collections.synchronizedList(mutableListOf<String>())
        var firstAudio = 0
        var fillerAudio = 0
        var fillerPlayed = 0
        suspend fun play(pcm: ByteArray): Boolean {
            heard.add(String(pcm))
            return true
        }
    }

    private fun speaker(voice: FakeVoice, ear: Ear, timeoutMs: Long = 500) = ReplySpeaker(
        tts = voice,
        scope = scope,
        play = { ear.play(it) },
        firstFrameTimeoutMs = timeoutMs,
        onFirstAudio = { _, filler -> if (filler) ear.fillerAudio++ else ear.firstAudio++ },
        onClipStarted = {},
        normalise = { it },
        onFillerPlayed = { ear.fillerPlayed++ },
    )

    @Test
    fun `tags reach only a voice that performs them, never the caption or the transcript`() = runBlocking<Unit> {
        val captions = Collections.synchronizedList(mutableListOf<String>())
        for (performs in listOf(true, false)) {
            captions.clear()
            val voice = object : TextToSpeech by FakeVoice() {
                val asked = Collections.synchronizedList(mutableListOf<String>())
                override val performsTags = performs
                override fun speak(text: String): SpeechClip {
                    asked.add(text)
                    return FakeVoice().speak(text)
                }
            }
            val s = ReplySpeaker(
                tts = voice, scope = scope, play = { true }, firstFrameTimeoutMs = 500,
                onFirstAudio = { _, _ -> }, onClipStarted = { captions.add(it) }, normalise = { it },
            )
            s.text("That was a good one <chuckle>. ")
            s.text("You owe 12 <sigh> dollars. ")
            s.text("Done for tonight <long pause>.")
            s.finishText()
            assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
            val toVoice = voice.asked.joinToString(" ")
            assertEquals(performs, toVoice.contains("<chuckle>"))
            assertFalse(toVoice.contains("<sigh>"))
            assertFalse(toVoice.contains("<long pause>"))
            assertTrue(captions.none { it.contains('<') })
            assertFalse(s.spoken().contains('<'))
        }
    }

    @Test
    fun `sentences are spoken one clip each, in order`() = runBlocking<Unit> {
        val voice = FakeVoice()
        val ear = Ear()
        val s = speaker(voice, ear)
        "Done. The timer is set. Anything else?".chunked(4).forEach { s.text(it) }
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("Done.", "The timer is set.", "Anything else?"), voice.asked)
        assertEquals(listOf("Done.", "The", "timer", "is", "set.", "Anything", "else?"), ear.heard)
        assertEquals(1, ear.firstAudio)
        assertEquals("Done. The timer is set. Anything else?", s.spoken())
    }

    // --- breath grouping (Gemini TTS) -------------------------------------------------------------

    @Test
    fun `a grouping voice gets the first piece alone, then the sentences after it together`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true)
        val ear = Ear()
        val s = speaker(voice, ear)
        s.text("Your next service is due soon. The oil was changed in March. ")
        s.text("The tyres were rotated then too. The brakes look fine. Anything else?")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(
            listOf(
                "Your next service is due soon.",
                "The oil was changed in March. The tyres were rotated then too. The brakes look fine.",
                "Anything else?",
            ),
            voice.asked,
        )
        assertEquals(
            "Your next service is due soon. The oil was changed in March. The tyres were rotated then too. " +
                "The brakes look fine. Anything else?",
            s.spoken(),
        )
    }

    @Test
    fun `a long first sentence's first clause goes alone, the rest of it joins the group`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true)
        val s = speaker(voice, Ear())
        // Streamed: the clause mark arrives before the sentence's end does.
        s.text("Looking at the week ahead for you, there are")
        s.text(" three things worth knowing. The first is Tuesday.")
        s.finishText()
        withTimeout(2_000) { s.await() }
        assertEquals(
            listOf("Looking at the week ahead for you,", "there are three things worth knowing. The first is Tuesday."),
            voice.asked,
        )
    }

    @Test
    fun `a group goes at the char cap before three sentences`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true)
        val s = speaker(voice, Ear())
        // 210 chars each: one is under the cap, two pass it.
        val long = "word ".repeat(42).trim() + "."
        s.text("First. $long $long Last one.")
        // The two long sentences pass 400 chars together: they go before the reply is finished.
        while (voice.asked.size < 2) delay(5)
        assertEquals(listOf("First.", "$long $long"), voice.asked.toList())
        s.finishText()
        withTimeout(2_000) { s.await() }
        assertEquals("Last one.", voice.asked.last())
    }

    @Test
    fun `a one-sentence reply is one request, a non-grouping voice still one per sentence`() = runBlocking<Unit> {
        val grouping = FakeVoice(groups = true)
        val s = speaker(grouping, Ear())
        s.text("All done.")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("All done."), grouping.asked)

        val plain = FakeVoice()
        val p = speaker(plain, Ear())
        p.text("One. Two. Three.")
        p.finishText()
        withTimeout(2_000) { p.await() }
        assertEquals(listOf("One.", "Two.", "Three."), plain.asked)
    }

    @Test
    fun `a speaker told not to group sends each sentence alone, even to a grouping voice`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true)
        val s = ReplySpeaker(
            tts = voice, scope = scope, play = { true }, firstFrameTimeoutMs = 500,
            onFirstAudio = { _, _ -> }, onClipStarted = {}, normalise = { it }, groupSentences = false,
        )
        s.text("One. Two. Three.")
        s.finishText()
        withTimeout(2_000) { s.await() }
        assertEquals(listOf("One.", "Two.", "Three."), voice.asked)
    }

    @Test
    fun `what is held goes when a round of tools starts, not after it`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true)
        val s = speaker(voice, Ear())
        s.text("Sure thing. Let me look that up for you. ")
        assertEquals(listOf("Sure thing."), voice.asked.toList())
        s.roundEnded()
        assertEquals(listOf("Sure thing.", "Let me look that up for you."), voice.asked.toList())
        s.text("It is on Friday.")
        s.finishText()
        withTimeout(2_000) { s.await() }
        assertEquals("It is on Friday.", voice.asked.last())
    }

    @Test
    fun `a code line between the model's text sends what is held first`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true)
        val s = speaker(voice, Ear())
        s.text("Adding it now. One moment please. ")
        s.line("Done: added milk to Groceries.") {}
        s.text("Anything else?")
        s.finishText()
        withTimeout(2_000) { s.await() }
        assertEquals(
            listOf("Adding it now.", "One moment please.", "Done: added milk to Groceries.", "Anything else?"),
            voice.asked,
        )
    }

    @Test
    fun `a barge-in while sentences are held drops them unasked`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true, frameDelayMs = 60)
        val ear = Ear()
        val s = speaker(voice, ear)
        s.text("One two three four. Held back here. ")
        while (ear.heard.isEmpty()) delay(5)
        s.interrupt()
        s.finishText()
        s.roundEnded()
        assertEquals(ReplySpeaker.Outcome.Interrupted, withTimeout(2_000) { s.await() })
        assertEquals(listOf("One two three four."), voice.asked.toList())
        assertEquals("One two three four.", s.spoken())
    }

    @Test
    fun `a barge-in mid-group cuts its clip, and only the sentences that started count as heard`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true, frameDelayMs = 60)
        val ear = Ear()
        val s = speaker(voice, ear)
        s.text("Right. First of the group. Second of the group. Third of the group. Never asked.")
        // "Right." plays, then the group's first word.
        while (ear.heard.size < 2) delay(5)
        s.interrupt()
        assertEquals(ReplySpeaker.Outcome.Interrupted, withTimeout(2_000) { s.await() })
        val group = "First of the group. Second of the group. Third of the group."
        assertEquals(listOf("Right.", group), voice.asked.toList())
        assertTrue(ear.heard.size < 2 + 12)
        assertEquals("Right. First of the group.", s.spoken())
    }

    /** A speaker on a grouping voice that is cut off when the word [cutAt] is handed to the player. */
    private fun cutSpeaker(
        voice: FakeVoice,
        captions: MutableList<String>,
        cutAt: String?,
        aheadMs: Long = 0,
    ): ReplySpeaker {
        lateinit var s: ReplySpeaker
        s = ReplySpeaker(
            tts = voice, scope = scope, firstFrameTimeoutMs = 500, normalise = { it },
            play = { pcm ->
                if (String(pcm) == cutAt) s.interrupt()
                true
            },
            onFirstAudio = { _, _ -> }, onClipStarted = { captions.add(it) }, aheadMs = { aheadMs },
        )
        return s
    }

    private val cutReply = "Right, here we are now. First of the group is long enough. " +
        "Second of the group runs on a while. Shall I go on?"

    @Test
    fun `a question in a cut group's unplayed sentence is not history and opens no follow-up`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true)
        val captions = Collections.synchronizedList(mutableListOf<String>())
        val s = cutSpeaker(voice, captions, cutAt = "runs")
        s.text(cutReply)
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Interrupted, withTimeout(2_000) { s.await() })
        assertEquals(
            listOf(
                "Right, here we are now.",
                "First of the group is long enough. Second of the group runs on a while. Shall I go on?",
            ),
            voice.asked.toList(),
        )
        // The caption moved sentence by sentence as each started, and stopped where he cut in.
        assertEquals(
            listOf(
                "Right, here we are now.", "First of the group is long enough.", "Second of the group runs on a while.",
            ),
            captions.toList(),
        )
        assertEquals(
            "Right, here we are now. First of the group is long enough. Second of the group runs on a while.",
            s.spoken(),
        )
        assertFalse(s.spoken().contains("Shall I go on?"))
        // The session's lastClipText is the last caption: the follow-up window reads it.
        assertFalse(com.kevin.legion.service.FollowUpWindow.isQuestion(captions.last()))
    }

    @Test
    fun `a group played to its end captions each sentence in order, and its question opens the follow-up`() =
        runBlocking<Unit> {
            val voice = FakeVoice(groups = true)
            val captions = Collections.synchronizedList(mutableListOf<String>())
            val s = cutSpeaker(voice, captions, cutAt = null)
            s.text(cutReply)
            s.finishText()
            assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
            assertEquals(
                listOf(
                    "Right, here we are now.", "First of the group is long enough.",
                    "Second of the group runs on a while.", "Shall I go on?",
                ),
                captions.toList(),
            )
            assertEquals(cutReply, s.spoken())
            assertTrue(com.kevin.legion.service.FollowUpWindow.isQuestion(captions.last()))
        }

    @Test
    fun `audio still in the player's buffer is not heard yet, so a cut counts the group first sentence only`() =
        runBlocking<Unit> {
            val voice = FakeVoice(groups = true)
            val captions = Collections.synchronizedList(mutableListOf<String>())
            // Ten seconds ahead of the speaker: nothing past the group's first sentence is out yet.
            val s = cutSpeaker(voice, captions, cutAt = "runs", aheadMs = 10_000)
            s.text(cutReply)
            s.finishText()
            assertEquals(ReplySpeaker.Outcome.Interrupted, withTimeout(2_000) { s.await() })
            assertEquals("Right, here we are now. First of the group is long enough.", s.spoken())
            assertEquals("First of the group is long enough.", captions.last())
        }

    @Test
    fun `a round of tools speaks the tail before it, unspaced, and the first sentence after it alone`() =
        runBlocking<Unit> {
            val voice = FakeVoice(groups = true)
            val s = speaker(voice, Ear())
            s.text("Sure thing. Let me check.")
            assertEquals(listOf("Sure thing."), voice.asked.toList())
            // Twice, as the session calls it (the tool calls, then their start): the second does nothing.
            s.roundEnded()
            s.roundEnded()
            assertEquals(listOf("Sure thing.", "Let me check."), voice.asked.toList())
            s.text("It is on Friday. The time is noon.")
            // At once, not held for a group behind the reply's first piece.
            assertEquals(listOf("Sure thing.", "Let me check.", "It is on Friday."), voice.asked.toList())
            s.text(" Want a reminder? ")
            assertEquals(3, voice.asked.size)
            s.finishText()
            assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
            assertEquals("The time is noon. Want a reminder?", voice.asked.last())
            assertEquals("Sure thing. Let me check. It is on Friday. The time is noon. Want a reminder?", s.spoken())

            // A voice that does not group speaks the tail before the tools too.
            val plain = FakeVoice()
            val p = speaker(plain, Ear())
            p.text("Let me check.")
            p.roundEnded()
            assertEquals(listOf("Let me check."), plain.asked.toList())
            p.finishText()
            withTimeout(2_000) { p.await() }
        }

    @Test
    fun `after a round of tools a long first sentence may be cut at a clause again`() = runBlocking<Unit> {
        val voice = FakeVoice(groups = true)
        val s = speaker(voice, Ear())
        s.text("Let me look at the calendar. Then the weather.")
        s.roundEnded()
        s.text("Looking at the week ahead for you, there are")
        assertEquals("Looking at the week ahead for you,", voice.asked.last())
        s.text(" three things. The first is Tuesday.")
        s.finishText()
        withTimeout(2_000) { s.await() }
    }

    @Test
    fun `a streaming voice gets one clip fed whole words`() = runBlocking<Unit> {
        val voice = FakeVoice(streamsText = true)
        val ear = Ear()
        val s = speaker(voice, ear)
        listOf("It is ", "\$1,2", "84.17 to", "day.").forEach { s.text(it) }
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("<stream>"), voice.asked)
        assertEquals(listOf("It", "is", "\$1,284.17", "today."), ear.heard)
    }

    @Test
    fun `a streamed clip heard while its text still grows is heard whole, played out or cut off`() = runBlocking<Unit> {
        for (cut in listOf(false, true)) {
            val voice = FakeVoice(streamsText = true, streamLive = true)
            val ear = Ear()
            val captions = Collections.synchronizedList(mutableListOf<String>())
            val s = ReplySpeaker(
                tts = voice, scope = scope, play = { ear.play(it) }, firstFrameTimeoutMs = 500,
                onFirstAudio = { _, _ -> }, onClipStarted = { captions.add(it) }, normalise = { it },
            )
            s.text("Your balance is ")
            // Its first words are out of the speaker before the rest of its text is written.
            withTimeout(2_000) { while (ear.heard.size < 3) delay(5) }
            s.text("four dollars. ")
            withTimeout(2_000) { while (ear.heard.size < 5) delay(5) }
            if (cut) {
                s.interrupt()
                s.text("Never said. ")
                s.finishText()
                assertEquals(ReplySpeaker.Outcome.Interrupted, withTimeout(2_000) { s.await() })
            } else {
                s.finishText()
                assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
            }
            assertEquals(listOf("<stream>"), voice.asked.toList())
            assertEquals(listOf("Your", "balance", "is", "four", "dollars."), ear.heard.toList())
            assertEquals("cut=$cut", "Your balance is four dollars.", s.spoken())
            assertEquals(1, captions.size)
        }
    }

    @Test
    fun `a grouped sentence counts as heard only once the audio is a little past its estimated start`() {
        // Ten bytes a char: the second sentence starts at char 6 (the joining space counts), byte 60
        // by the pace, about 69 placed late (SentencePlayhead.LATE).
        val head = SentencePlayhead(listOf("Abcd.", "Efgh."), bytesPerChar = 10.0)
        assertEquals(listOf("Abcd."), head.advance(0))
        assertEquals(emptyList<String>(), head.advance(61))
        assertEquals(emptyList<String>(), head.advance(67))
        assertEquals(listOf("Efgh."), head.advance(70))
        assertEquals(emptyList<String>(), head.finish())
    }

    @Test
    fun `a long streamed reply goes on in a new clip before the service's per-id cap`() = runBlocking<Unit> {
        val voice = FakeVoice(streamsText = true)
        val ear = Ear()
        val s = speaker(voice, ear)
        val words = List(400) { "word$it" } // about 3,000 chars
        words.forEach { s.text("$it ") }
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(5_000) { s.await() })
        assertTrue("expected several clips, got ${voice.asked}", voice.asked.count { it == "<stream>" } >= 3)
        assertEquals(words, ear.heard)
    }

    @Test
    fun `a voice that never starts fails at the first-audio deadline`() = runBlocking<Unit> {
        val voice = FakeVoice(silentFor = setOf("Hello."))
        val s = speaker(voice, Ear(), timeoutMs = 150)
        s.say("Hello.")
        assertEquals(ReplySpeaker.Outcome.Failed("first_audio_timeout"), withTimeout(2_000) { s.await() })
    }

    @Test
    fun `a voice that fails mid-reply is a failure, after what was already heard`() = runBlocking<Unit> {
        val voice = FakeVoice(failFor = setOf("Second part."))
        val ear = Ear()
        val s = speaker(voice, ear)
        s.text("First part. Second part. Third part.")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Failed("tts_internal"), withTimeout(2_000) { s.await() })
        assertEquals("First part.", s.spoken())
    }

    @Test
    fun `an interruption stops the reply and history keeps only what was heard`() = runBlocking<Unit> {
        val voice = FakeVoice(frameDelayMs = 60)
        val ear = Ear()
        val s = speaker(voice, ear)
        s.text("One two three four five six. Never heard at all.")
        s.finishText()
        while (ear.heard.size < 2) delay(10)
        s.interrupt()
        assertEquals(ReplySpeaker.Outcome.Interrupted, withTimeout(2_000) { s.await() })
        assertTrue(ear.heard.size < 6)
        assertEquals("One two three four five six.", s.spoken())
    }

    /** [BargeHold]: a barge-in may pause a reply only once its turn has nothing left to write. */
    @Test
    fun `the text is done only once the reply has all of it, never after an interruption alone`() = runBlocking<Unit> {
        val s = speaker(FakeVoice(frameDelayMs = 60), Ear())
        s.text("Still writing. ")
        assertFalse(s.textDone)
        s.finishText()
        assertTrue(s.textDone)
        val line = speaker(FakeVoice(), Ear())
        line.say("I'm here.")
        assertTrue(line.textDone)
        val cut = speaker(FakeVoice(), Ear())
        cut.text("Half a ")
        cut.interrupt()
        cut.finishText()
        assertFalse(cut.textDone)
    }

    @Test
    fun `a short scripted line is one whole clip even on a voice that streams`() = runBlocking<Unit> {
        val voice = FakeVoice(streamsText = true)
        val ear = Ear()
        val s = speaker(voice, ear)
        s.say("I'm here.")
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("I'm here."), voice.asked)
        assertEquals("I'm here.", s.spoken())
    }

    @Test
    fun `a filler plays first, is not part of what the reply said, and has its own first-audio report`() = runBlocking<Unit> {
        val voice = FakeVoice(streamsText = true)
        val ear = Ear()
        val s = speaker(voice, ear)
        assertTrue(s.filler("One moment."))
        // The filler's audio is out before the answer's text arrives (from memory, it always is).
        withTimeout(2_000) { while (ear.fillerAudio == 0) delay(5) }
        s.text("Your balance is four dollars. ")
        assertFalse("no second filler once the answer has text", s.filler("One moment."))
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("One moment.", "<stream>"), voice.asked)
        assertEquals(listOf("One", "moment.", "Your", "balance", "is", "four", "dollars."), ear.heard)
        assertEquals("Your balance is four dollars.", s.spoken())
        assertEquals(1, ear.fillerAudio)
        assertEquals(1, ear.firstAudio)
    }

    @Test
    fun `a filler that played whole before the answer says so once, so half-duplex can listen again`() = runBlocking<Unit> {
        val voice = FakeVoice()
        val ear = Ear()
        val s = speaker(voice, ear)
        var unheard = 0
        assertTrue(s.filler("One moment.", onUnheard = { unheard++ }))
        withTimeout(2_000) { while (ear.fillerPlayed == 0) delay(5) }
        s.text("Invented answer.")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(1, ear.fillerPlayed)
        assertEquals("heard: its filler slot stays taken", 0, unheard)
    }

    @Test
    fun `a filler whose voice never starts is dropped unheard, and the answer still plays`() = runBlocking<Unit> {
        // Review finding 4: the timeout failed the whole reply and never told the filler's owner, so the
        // task line's flags stayed set and no wait line played for the rest of the turn.
        val voice = FakeVoice(silentFor = setOf("One moment."))
        val ear = Ear()
        val s = speaker(voice, ear, timeoutMs = 150)
        var unheard = 0
        assertTrue(s.filler("One moment.", onUnheard = { unheard++ }))
        s.text("Invented answer. ")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(1, unheard)
        assertEquals(listOf("Invented", "answer."), ear.heard)
        assertEquals(0, ear.fillerAudio)
    }

    @Test
    fun `a working line whose work ended before its first audio is dropped unheard`() = runBlocking<Unit> {
        // Review F3: true when it was built, not when it would play. Its audio comes 150 ms on.
        val voice = FakeVoice(frameDelayMs = 150)
        val ear = Ear()
        val s = speaker(voice, ear, timeoutMs = 2_000)
        var unheard = 0
        var running = true
        assertTrue(s.filler("Checking.", onUnheard = { unheard++ }) { running })
        running = false
        withTimeout(2_000) { while (unheard == 0) delay(5) }
        assertEquals("dropped before any answer text came", 0, ear.fillerAudio)
        assertTrue(ear.heard.isEmpty())
        s.text("Invented answer. ")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(3_000) { s.await() })
        assertEquals(listOf("Invented", "answer."), ear.heard)
        assertEquals(1, unheard)
    }

    @Test
    fun `a filler whose audio comes after the answer's text is dropped unheard`() = runBlocking<Unit> {
        // Every frame is late: the answer's text is in before the filler's first audio.
        val voice = FakeVoice(frameDelayMs = 150)
        val ear = Ear()
        val s = speaker(voice, ear, timeoutMs = 2_000)
        var unheard = 0
        assertTrue(s.filler("One moment.", onUnheard = { unheard++ }))
        s.text("Invented answer. ")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(3_000) { s.await() })
        assertEquals(listOf("Invented", "answer."), ear.heard)
        assertEquals(0, ear.fillerAudio)
        // Review r2: dropped unheard, its filler slot is given back once.
        assertEquals(1, unheard)
        assertEquals(1, ear.firstAudio)
        assertEquals("Invented answer.", s.spoken())
    }

    @Test
    fun `the filler set is the five approved claim-nothing lines, all kept in memory`() {
        // Kevin, 2026-11-16: three more beside the first two, his own words "on it" and "a moment".
        assertEquals(
            listOf("One moment.", "Just a moment.", "On it.", "Checking.", "Let me look."),
            ScriptedLines.FILLERS,
        )
        assertTrue(ScriptedLines.KEEP.containsAll(ScriptedLines.FILLERS))
        assertTrue(ScriptedLines.KEEP.containsAll(AckLines.DEFAULT))
    }

    @Test
    fun `the filler never says the same line twice running`() {
        val lines = AckLines(ScriptedLines.FILLERS)
        val said = List(12) { lines.next() }
        for (k in 1 until said.size) assertTrue(said[k] != said[k - 1])
        assertTrue(said.all { it in ScriptedLines.FILLERS })
    }

    @Test
    fun `the filler lines are scripted, kept in memory and claim no outcome`() {
        // Scripted, short, kept in memory by both voices, and never an outcome.
        for (line in ScriptedLines.FILLERS) {
            assertTrue(line in ScriptedLines.KEEP)
            for (verb in listOf("done", "sent", "set", "added", "booked", "found", "checked")) {
                assertFalse("$line must not claim $verb", line.lowercase().contains(verb))
            }
        }
    }

    @Test
    fun `a refused stream replays the reply sentence by sentence`() = runBlocking<Unit> {
        val voice = FakeVoice(streamsText = true, refuseStream = true)
        val ear = Ear()
        val s = speaker(voice, ear)
        s.text("Short one. Another. ")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("<stream>", "Short one.", "Another."), voice.asked)
        assertEquals(listOf("Short", "one.", "Another."), ear.heard)
    }

    // --- the model's own leading filler sentence (2026-11-16, LeadingFiller) ---------------------

    private fun dropSpeaker(voice: FakeVoice, ear: Ear, drops: MutableList<Unit>, clips: MutableList<String>) =
        ReplySpeaker(
            tts = voice,
            scope = scope,
            play = { ear.play(it) },
            firstFrameTimeoutMs = 500,
            onFirstAudio = { _, filler -> if (filler) ear.fillerAudio++ else ear.firstAudio++ },
            onClipStarted = { clips.add(it) },
            normalise = { it },
            onFillerDropped = { drops.add(Unit) },
        )

    @Test
    fun `a leading scripted filler sentence is dropped from what is spoken, logged and kept`() = runBlocking<Unit> {
        val voice = FakeVoice()
        val ear = Ear()
        val drops = mutableListOf<Unit>()
        val clips = Collections.synchronizedList(mutableListOf<String>())
        val s = dropSpeaker(voice, ear, drops, clips)
        // Streamed in pieces, and joined to the answer with no space, as the agenda gate saw it.
        listOf("Chec", "king.", "Math 110 homework 7 ", "is overdue.").forEach { s.text(it) }
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("Math 110 homework 7 is overdue."), voice.asked)
        assertEquals(listOf("Math 110 homework 7 is overdue."), clips)
        assertEquals("Math 110 homework 7 is overdue.", s.spoken())
        assertEquals(1, drops.size)
    }

    @Test
    fun `case, spacing and the final punctuation do not matter, a streaming voice is stripped too`() = runBlocking<Unit> {
        val voice = FakeVoice(streamsText = true)
        val ear = Ear()
        val drops = mutableListOf<Unit>()
        val s = dropSpeaker(voice, ear, drops, Collections.synchronizedList(mutableListOf()))
        listOf("  one MOMENT! ", " Invented answer ", "here.").forEach { s.text(it) }
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("Invented", "answer", "here."), ear.heard)
        assertEquals(1, drops.size)
    }

    @Test
    fun `a sentence that only starts like a filler line is kept`() = runBlocking<Unit> {
        val voice = FakeVoice()
        val ear = Ear()
        val drops = mutableListOf<Unit>()
        val s = dropSpeaker(voice, ear, drops, Collections.synchronizedList(mutableListOf()))
        s.text("Checking the calendar now. Invented answer.")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("Checking the calendar now.", "Invented answer."), voice.asked)
        assertEquals(0, drops.size)
    }

    @Test
    fun `a reply that is only a filler line is spoken as it is`() = runBlocking<Unit> {
        val voice = FakeVoice()
        val ear = Ear()
        val drops = mutableListOf<Unit>()
        val s = dropSpeaker(voice, ear, drops, Collections.synchronizedList(mutableListOf()))
        s.text("On it.")
        s.text("  ")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("On it."), voice.asked.map { it.trim() })
        assertEquals("On it.", s.spoken())
        assertEquals(0, drops.size)
    }

    @Test
    fun `with no scripted filler played, a leading Checking is still dropped`() = runBlocking<Unit> {
        val voice = FakeVoice()
        val ear = Ear()
        val drops = mutableListOf<Unit>()
        val s = dropSpeaker(voice, ear, drops, Collections.synchronizedList(mutableListOf()))
        s.text("Checking. ")
        // Held, not yet reply text: the scripted filler could still play for it.
        assertFalse(s.anyText)
        s.text("Invented answer.")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("Invented answer."), voice.asked)
        assertEquals(0, ear.fillerAudio)
        assertEquals(1, drops.size)
    }

    @Test
    fun `only the leading sentence, and only an exact scripted line, is ever dropped`() {
        assertEquals("Math 110 is due.", LeadingFiller.strip("Checking.Math 110 is due."))
        assertEquals("Invented answer.", LeadingFiller.strip("Let me look...  Invented answer."))
        assertEquals("Invented answer. Checking.", LeadingFiller.strip("Invented answer. Checking."))
        assertEquals("Checking. Checking. Done.".substringAfter(" "), LeadingFiller.strip("Checking. Checking. Done."))
        assertEquals("Just a moment, I will look.", LeadingFiller.strip("Just a moment, I will look."))
        assertEquals("Online it says yes.", LeadingFiller.strip("Online it says yes."))
        assertEquals("One thing first.", LeadingFiller.strip("One thing first."))
        assertEquals("Checking.", LeadingFiller.strip("Checking."))
        // Every scripted line is covered, by its own words.
        for (line in ScriptedLines.FILLERS) {
            assertEquals("Invented.", LeadingFiller.strip("$line Invented."))
        }
    }

    // --- a code line mid-reply (2026-11-19: a completed write is said by code, ScriptedLines.doneLine) ---

    @Test
    fun `a code line is its own clip between the model's text, and reports played once`() = runBlocking<Unit> {
        val voice = FakeVoice()
        val ear = Ear()
        val s = speaker(voice, ear)
        var played = 0
        s.text("Sure. On the list")
        s.line("Done: added milk to Groceries.") { played++ }
        s.text("Anything else?")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("Sure.", "On the list", "Done: added milk to Groceries.", "Anything else?"), voice.asked)
        assertEquals(1, played)
        assertEquals("Sure. On the list Done: added milk to Groceries. Anything else?", s.spoken())
    }

    @Test
    fun `on a streaming voice the line closes the stream and the model goes on in a new one`() = runBlocking<Unit> {
        val voice = FakeVoice(streamsText = true)
        val ear = Ear()
        val s = speaker(voice, ear)
        var played = 0
        s.text("Adding it now. ")
        s.line("Done: added milk to Groceries.") { played++ }
        s.text("Anything else?")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        // Three clips where there was one: the measured cost of a write's line on a streaming voice.
        assertEquals(listOf("<stream>", "Done: added milk to Groceries.", "<stream>"), voice.asked)
        assertEquals(listOf("Adding", "it", "now.", "Done:", "added", "milk", "to", "Groceries.", "Anything", "else?"), ear.heard)
        assertEquals(1, played)
    }

    @Test
    fun `a line cut off, failed or never started is never reported played`() = runBlocking<Unit> {
        // Interrupted while it plays.
        val slow = FakeVoice(frameDelayMs = 200)
        val s1 = speaker(slow, Ear())
        var played1 = 0
        s1.line("Done: added milk to Groceries.") { played1++ }
        s1.finishText()
        delay(250)
        s1.interrupt()
        assertEquals(ReplySpeaker.Outcome.Interrupted, withTimeout(2_000) { s1.await() })
        // Its voice failed.
        val failing = FakeVoice(failFor = setOf("Done: added milk to Groceries."))
        val s2 = speaker(failing, Ear())
        var played2 = 0
        s2.line("Done: added milk to Groceries.") { played2++ }
        s2.finishText()
        assertEquals(ReplySpeaker.Outcome.Failed("tts_internal"), withTimeout(2_000) { s2.await() })
        // Too late: the reply was already finished.
        val s3 = speaker(FakeVoice(), Ear())
        var played3 = 0
        s3.finishText()
        s3.line("Done: added milk to Groceries.") { played3++ }
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s3.await() })
        assertEquals(listOf(0, 0, 0), listOf(played1, played2, played3))
    }

    @Test
    fun `a code line is not the model's text, so a failure line may still follow it`() = runBlocking<Unit> {
        val s = speaker(FakeVoice(), Ear())
        s.line("Done: added milk to Groceries.") {}
        assertFalse(s.anyText)
        s.say("Sorry, that broke.")
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals("Done: added milk to Groceries. Sorry, that broke.", s.spoken())
    }

    @Test
    fun `the model's own leading filler before a write is still dropped, never spoken after the line`() = runBlocking<Unit> {
        val voice = FakeVoice()
        var dropped = 0
        val s = ReplySpeaker(
            tts = voice, scope = scope, play = { true }, firstFrameTimeoutMs = 500,
            onFirstAudio = { _, _ -> }, onClipStarted = {}, normalise = { it }, onFillerDropped = { dropped++ },
        )
        s.text("Checking.")
        s.line("Done: added milk to Groceries.") {}
        s.text("Anything else?")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("Done: added milk to Groceries.", "Anything else?"), voice.asked)
        assertEquals(1, dropped)
    }

    // --- mood per reply (Voice 8) -------------------------------------------------------------------

    @Test
    fun `the model's clips carry the reply's mood, a filler before them never does`() = runBlocking<Unit> {
        val voice = FakeVoice(moods = Mood.entries.toSet())
        val s = speaker(voice, Ear())
        s.filler("One moment.")
        assertTrue(s.mood(Mood.UPBEAT))
        s.text("Great news. It passed.")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("One moment.", "Great news.", "It passed."), voice.asked)
        assertEquals(listOf(Mood.NEUTRAL, Mood.UPBEAT, Mood.UPBEAT), voice.tones)
    }

    @Test
    fun `a streamed reply opens in its mood`() = runBlocking<Unit> {
        val voice = FakeVoice(streamsText = true, moods = Mood.entries.toSet())
        val s = speaker(voice, Ear())
        assertTrue(s.mood(Mood.DRY))
        s.text("Bold choice, skipping leg day. ")
        s.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("<stream>"), voice.asked)
        assertEquals(listOf(Mood.DRY), voice.tones)
        assertEquals("Bold choice, skipping leg day.", s.spoken())
    }

    @Test
    fun `a mood after the first words, or one the voice lacks, is not taken`() = runBlocking<Unit> {
        val plain = FakeVoice()
        val a = speaker(plain, Ear())
        assertFalse(a.mood(Mood.UPBEAT))
        a.text("Done.")
        a.finishText()
        withTimeout(2_000) { a.await() }
        assertEquals(listOf(Mood.NEUTRAL), plain.tones)

        val toned = FakeVoice(moods = Mood.entries.toSet())
        val b = speaker(toned, Ear())
        b.text("Done. ")
        assertFalse(b.mood(Mood.UPBEAT))
        b.text("All of it.")
        b.finishText()
        withTimeout(2_000) { b.await() }
        assertEquals(listOf(Mood.NEUTRAL, Mood.NEUTRAL), toned.tones)
    }

    @Test
    fun `a failure line after the model's words, and a scripted line, are said in no mood`() = runBlocking<Unit> {
        for (streams in listOf(false, true)) {
            val voice = FakeVoice(streamsText = streams, moods = Mood.entries.toSet())
            val s = speaker(voice, Ear())
            assertTrue(s.mood(Mood.UPBEAT))
            s.text("The light is on. ")
            s.plainFromHere()
            s.text(" I could not save the note.")
            s.finishText()
            assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
            assertEquals(listOf(Mood.UPBEAT, Mood.NEUTRAL), voice.tones)
        }
        val voice = FakeVoice(moods = Mood.entries.toSet())
        val s = speaker(voice, Ear())
        assertTrue(s.mood(Mood.WARM))
        s.say("That did not go through.")
        withTimeout(2_000) { s.await() }
        assertEquals(listOf(Mood.NEUTRAL), voice.tones)
    }

    @Test
    fun `a figure the phone says itself, and the model's words after it, are said in no mood`() = runBlocking<Unit> {
        for (streams in listOf(false, true)) {
            // Words in a mood, then the figure: the words keep their tone, the rest is plain.
            val a = FakeVoice(streamsText = streams, moods = Mood.entries.toSet())
            val s = speaker(a, Ear())
            assertTrue(s.mood(Mood.UPBEAT))
            s.text("The car is fine. ")
            s.roundEnded()
            assertTrue(s.mood(Mood.NEUTRAL))
            s.text("Net cash is forty-five dollars. ")
            assertFalse(s.mood(Mood.UPBEAT))
            s.text("Your quiz is due tonight.")
            s.finishText()
            assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
            // Streamed: one clip to the figure, one after. Sentences: one clip each.
            val plainClips = if (streams) 1 else 2
            assertEquals("streams=$streams", listOf(Mood.UPBEAT) + List(plainClips) { Mood.NEUTRAL }, a.tones)

            // A mood with no words yet, then the figure: nothing is said in that mood.
            val b = FakeVoice(streamsText = streams, moods = Mood.entries.toSet())
            val t = speaker(b, Ear())
            assertTrue(t.mood(Mood.WARM))
            t.mood(Mood.NEUTRAL)
            t.text("Net cash is forty-five dollars. ")
            t.text("Your quiz is due tonight.")
            t.finishText()
            withTimeout(2_000) { t.await() }
            assertTrue("streams=$streams ${b.tones}", b.tones.isNotEmpty() && b.tones.all { it == Mood.NEUTRAL })

            // The figure first, then the model's tag: too late, the reply stays plain.
            val c = FakeVoice(streamsText = streams, moods = Mood.entries.toSet())
            val u = speaker(c, Ear())
            u.mood(Mood.NEUTRAL)
            u.text("Net cash is forty-five dollars. ")
            assertFalse(u.mood(Mood.UPBEAT))
            u.text("Your quiz is due tonight.")
            u.finishText()
            withTimeout(2_000) { u.await() }
            assertTrue("streams=$streams ${c.tones}", c.tones.isNotEmpty() && c.tones.all { it == Mood.NEUTRAL })
        }
    }
}
