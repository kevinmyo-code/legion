package com.kevin.legion.ui.controlroom

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.kevin.legion.claude.ClaudeSessionController
import com.kevin.legion.claude.FakeClaudeBackend
import com.kevin.legion.claude.FakeClaudeBackend.Companion.NOW
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * The control room screen's tab from a Lab row (LAB-517 T2 review): applied once per navigation,
 * so coming back to the screen (Back from the Claude session screen leaves and re-enters
 * composition, as a covered NavHost entry does) keeps the tab he picked, and the caller's tab is
 * cleared so a later link opens plain. The ViewModel is the real one over fakes, held by a store
 * that outlives the composition, as a back stack entry's does. Made-up data only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ControlRoomScreenTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `the Lab's tab is applied once, and his own pick survives coming back`() {
        val viewModel = ControlRoomViewModel(
            RuntimeEnvironment.getApplication() as Application,
            ClaudeSessionController(FakeClaudeBackend()),
            FakeControlRoomBackend(),
            now = { NOW },
        )
        val entry = object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
            override val viewModelStore = ViewModelStore()
            override val defaultViewModelProviderFactory: ViewModelProvider.Factory =
                viewModelFactory { initializer { viewModel } }
        }
        var tab by mutableStateOf<ControlTab?>(ControlTab.APPROVALS)
        var shown by mutableStateOf(true)
        rule.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides entry) {
                if (shown) {
                    ControlRoomScreen(onBack = {}, onOpenTasks = {}, initialTab = tab, onInitialTab = { tab = null })
                }
            }
        }
        rule.waitForIdle()
        assertEquals(ControlTab.APPROVALS, viewModel.state.value.tab)
        assertNull("the caller's tab is cleared once applied", tab)

        viewModel.pick(ControlTab.SESSIONS)
        shown = false
        rule.waitForIdle()
        shown = true
        rule.waitForIdle()
        assertEquals(ControlTab.SESSIONS, viewModel.state.value.tab)
    }
}
