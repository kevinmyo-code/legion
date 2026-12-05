package com.kevin.legion.service.cascade

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two marks a reply gives its `tts_first_audio` line ([TtsFirstAudio]), which the model
 * comparison leaves out: the answer's first audio was a kept line played from memory, or a filler
 * went through the queue ahead of it. A fake voice; invented text only.
 */
class ReplySpeakerFirstAudioMarksTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Every clip is one frame at once; a line in [kept] says it came from memory. */
    private class Voice(val kept: Set<String> = emptySet()) : TextToSpeech {
        override val sampleRate = 24_000
        override val streamsText = false

        override fun speak(text: String): SpeechClip = Clip(text, text in kept)

        override fun openStream(): StreamingSpeechClip = error("never streamed")

        class Clip(override val text: String, override val fromMemory: Boolean) : SpeechClip {
            override val id = 0
            override val frames = Channel<ByteArray>(Channel.UNLIMITED).apply {
                trySend(ByteArray(2))
                close()
            }

            override fun cancel() = Unit

            override suspend fun outcome(): TtsOutcome = TtsOutcome.Done(1, 1)
        }
    }

    private fun speaker(voice: Voice, answers: MutableList<String>) = ReplySpeaker(
        tts = voice,
        scope = scope,
        play = { true },
        firstFrameTimeoutMs = 1_000,
        onFirstAudio = { text, filler -> if (!filler) synchronized(answers) { answers.add(text) } },
        onClipStarted = {},
        normalise = { it },
    )

    @Test
    fun `an answer voiced fresh carries neither mark`() = runBlocking<Unit> {
        val answers = mutableListOf<String>()
        val s = speaker(Voice(), answers)
        s.say("Invented answer.")
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(2_000) { s.await() })
        assertEquals(listOf("Invented answer."), answers)
        assertFalse(s.firstAudioFromMemory)
        assertFalse(s.fillerAhead)
    }

    @Test
    fun `an answer whose first clip was played from memory says so`() = runBlocking<Unit> {
        val answers = mutableListOf<String>()
        val s = speaker(Voice(kept = setOf("Invented kept line.")), answers)
        s.say("Invented kept line.")
        withTimeout(2_000) { s.await() }
        assertEquals(listOf("Invented kept line."), answers)
        assertTrue(s.firstAudioFromMemory)
        assertFalse(s.fillerAhead)
    }

    @Test
    fun `a filler queued ahead of the answer marks it, played or dropped`() = runBlocking<Unit> {
        val answers = mutableListOf<String>()
        val s = speaker(Voice(), answers)
        assertTrue(s.filler("Invented filler."))
        s.text("Invented answer after the filler. ")
        s.finishText()
        withTimeout(2_000) { s.await() }
        assertTrue(answers.single().startsWith("Invented answer after the filler"))
        assertTrue(s.fillerAhead)
        assertFalse(s.firstAudioFromMemory)
    }
}
