package com.kevin.legion.service.cascade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "Transcribe while I speak" ([VoiceEngineSettings.streamStt]): on for an install that never touched it. */
@RunWith(RobolectricTestRunner::class)
class StreamSttSettingTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `an install that never touched the switch streams, and off stays off`() {
        assertTrue(VoiceEngineSettings.streamStt(ctx))
        assertEquals(CascadeRules.STREAM_ON, CascadeSession.streamSttState(ctx))
        VoiceEngineSettings.setStreamStt(ctx, false)
        assertFalse(VoiceEngineSettings.streamStt(ctx))
        assertEquals(CascadeRules.STREAM_OFF, CascadeSession.streamSttState(ctx))
    }

    @Test
    fun `on by default still sends the whole clip when he speaks more than English`() {
        SpokenLanguages.save(ctx, SpokenLanguages.OFFERED.take(1).map { it.name })
        assertEquals(CascadeRules.STREAM_LANGUAGES, CascadeSession.streamSttState(ctx))
    }
}
