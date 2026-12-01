package com.kevin.legion.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kevin.legion.service.cascade.EngineBrainController
import com.kevin.legion.service.cascade.FakeEngineBrainBackend
import com.kevin.legion.ui.theme.soft.SoftTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ADR 0035 for engine-brain ticket 04: the switch reaches the engine through the controller. */
@RunWith(RobolectricTestRunner::class)
class EngineBrainRowTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val engine = FakeEngineBrainBackend()
    private var copy: Boolean? = null

    @Test
    fun `off by default, and a tap turns it on at the engine`() {
        compose.setContent {
            SoftTheme { EngineBrainRow(controllerFor = { EngineBrainController({ engine }) { copy = it } }) }
        }
        compose.waitForIdle()
        compose.onNodeWithText(ENGINE_BRAIN_TITLE).assertIsDisplayed()
        compose.onNode(isToggleable()).assertIsOff()
        compose.onNode(isToggleable()).performClick()
        compose.waitForIdle()
        compose.onNode(isToggleable()).assertIsOn()
        assertEquals("engine", engine.asked)
        assertEquals(true, copy)
        compose.onNodeWithText(FakeEngineBrainBackend.ON).assertIsDisplayed()
    }

    @Test
    fun `signed out, the switch cannot be used and says why`() {
        compose.setContent {
            SoftTheme { EngineBrainRow(controllerFor = { EngineBrainController({ null }) { copy = it } }) }
        }
        compose.waitForIdle()
        compose.onNodeWithText(EngineBrainController.NO_ENGINE).assertIsDisplayed()
        compose.onNode(isToggleable()).assertIsOff()
    }

    @Test
    fun `the words say the voice audio goes to the engine`() {
        assertTrue("voice audio is sent to the engine" in ENGINE_BRAIN_EXPLANATION)
        assertTrue("keeps the transcript" in ENGINE_BRAIN_EXPLANATION)
    }
}
