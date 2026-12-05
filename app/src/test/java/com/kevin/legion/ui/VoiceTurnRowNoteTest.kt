package com.kevin.legion.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.kevin.legion.service.cascade.SttStreamBreaker
import com.kevin.legion.ui.theme.LegionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneOffset

/**
 * A paused streaming transcriber is visible under its switch (stream review r3, F9): the breaker's
 * own words, on the row; and a row with nothing to say shows only its explanation.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VoiceTurnRowNoteTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `a pause after faults is said under the switch, in words, with the time it is tried again`() {
        val breaker = SttStreamBreaker()
        breaker.settle("socket_closed", 0)
        breaker.settle("socket_closed", 0)
        val wall = Instant.parse("2026-12-05T09:30:00Z").toEpochMilli()
        val note = breaker.pausedWords(0, wall, ZoneOffset.UTC, hour24 = true)
        rule.setContent {
            LegionTheme {
                VoiceTurnRow(
                    title = "Transcribe while I speak",
                    explanation = "invented.",
                    enabled = true,
                    onToggle = {},
                    note = note,
                )
            }
        }
        rule.onNodeWithText("Paused after dropped connections, trying again at 10:30").assertIsDisplayed()
    }

    @Test
    fun `with no note the row shows only its explanation`() {
        rule.setContent {
            LegionTheme {
                VoiceTurnRow(title = "Streaming", explanation = "invented.", enabled = true, onToggle = {})
            }
        }
        rule.onNodeWithText("On - invented.").assertIsDisplayed()
        rule.onNodeWithText("Paused", substring = true).assertDoesNotExist()
    }
}
