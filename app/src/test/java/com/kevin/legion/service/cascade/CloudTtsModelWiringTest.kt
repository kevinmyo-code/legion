package com.kevin.legion.service.cascade

import com.kevin.legion.testutil.MainSource
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cloud voice's model choice reaches the voice, and the per-reply line's two exclusion marks reach
 * the line, read from source: the session needs a live Context, a socket and a mic to construct. What
 * each piece does with them is tested on its own ([CloudTtsModelTest], [ReplySpeakerFirstAudioMarksTest]).
 * Fragments, not the lambda's shape, so a merge that reshapes the factory still passes and one that
 * drops the model does not.
 */
class CloudTtsModelWiringTest {

    private val session = MainSource.read(MainSource.CASCADE_SESSION)

    @Test
    fun `the session hands the setting's model to the cloud voice it builds`() {
        assertTrue(
            "the cloud voice is built with the model Settings picked",
            session.contains("model = VoiceEngineSettings.cloudModel(context)"),
        )
        val factory = session.substring(session.indexOf("fun defaultCloudSpeech("))
        val create = factory.substring(factory.indexOf("CloudSpeech.create("))
        assertTrue("the factory passes it on to the voice", create.substringBefore("\n\n").contains("model = model"))
    }

    @Test
    fun `the streaming setting still reaches the cloud voice beside the model`() {
        assertTrue(session.contains("cloudSpeech(scope, ::noteUsage, streamStt == CascadeRules.STREAM_ON)"))
        assertTrue("the lambda hands it to the factory", session.contains("streaming = stream,"))
        val factory = session.substring(session.indexOf("fun defaultCloudSpeech("))
        val create = factory.substring(factory.indexOf("CloudSpeech.create(")).substringBefore("\n\n")
        assertTrue("the factory passes it on", create.contains("streaming = streaming"))
    }

    @Test
    fun `the per-reply line carries the reply's from-memory and filler marks`() {
        val audio = session.substring(session.indexOf("private fun answerAudioIn("))
        val marks = audio.substring(audio.indexOf("TtsFirstAudio("), audio.indexOf("answerInHandAtMs = now"))
        assertTrue(marks.contains("fromMemory = reply?.firstAudioFromMemory == true"))
        assertTrue(marks.contains("reply?.fillerAhead == true"))
        assertTrue("an acknowledgement or wait line holding the speaker counts", marks.contains("playGate.isLocked"))
    }
}
