@file:Suppress("FunctionNaming") // @Composable convention is PascalCase; detekt's rule does not know it.

package com.kevin.legion.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kevin.legion.service.cascade.EngineBrainController
import com.kevin.legion.ui.common.DeckSwitch
import com.kevin.legion.ui.theme.LegionType
import com.kevin.legion.ui.theme.LocalLegionSemantics
import kotlinx.coroutines.launch

/** What the row shows: his choice, whether the engine could be read, and the latest sentence. */
data class EngineBrainUi(
    val loaded: Boolean = false,
    /** The engine answered, so the switch can be used. */
    val readable: Boolean = false,
    /** His own choice, never the operator's override. */
    val asked: Boolean = false,
    val note: String? = null,
)

/**
 * Settings > Assistant > "Answer on the engine" (engine-brain ticket 04): the hands path (ADR 0035)
 * for the member's engine-brain setting, which lives on the engine and follows him to every device.
 * Off until he turns it on. Every read and tap goes through [EngineBrainController], the controller
 * the app-start refresh and the adb door use. Self-loading, re-read each time Settings resumes.
 */
@Composable
fun EngineBrainRow(
    controllerFor: (android.content.Context) -> EngineBrainController = EngineBrainController::forContext,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { controllerFor(context) }
    var ui by remember { mutableStateOf(EngineBrainUi()) }

    fun show(answer: EngineBrainController.Answer, before: Boolean = ui.asked) {
        ui = EngineBrainUi(
            loaded = true,
            readable = answer.setting != null || ui.readable,
            // A refused or unreadable change never leaves the switch showing what did not happen.
            asked = answer.setting?.askedEngine ?: before,
            note = answer.words,
        )
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { show(controller.read()) } }

    EngineBrainRowContent(
        ui = ui,
        onToggle = { on ->
            val before = ui.asked
            ui = ui.copy(asked = on, note = null)
            scope.launch { show(controller.set(on), before) }
        },
    )
}

/** Stateless, so a test can render it with fakes. */
@Composable
fun EngineBrainRowContent(ui: EngineBrainUi, onToggle: (Boolean) -> Unit) {
    val sem = LocalLegionSemantics.current
    Surface(Modifier.fillMaxWidth(), tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        ENGINE_BRAIN_TITLE,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(ENGINE_BRAIN_EXPLANATION, style = LegionType.stamp, color = sem.faint)
                }
                DeckSwitch(checked = ui.asked, onCheckedChange = onToggle, enabled = ui.readable)
            }
            val note = if (ui.loaded) ui.note else "Checking the engine..."
            note?.let { Text(it, style = LegionType.stamp, color = sem.faint) }
        }
    }
}

internal const val ENGINE_BRAIN_TITLE = "Answer on the engine"

/** Says plainly that his voice AUDIO goes to the engine and the engine keeps the transcript. */
internal const val ENGINE_BRAIN_EXPLANATION =
    "Your conversations are answered by your household's engine instead of this phone. While this " +
        "is on, your voice audio is sent to the engine and the engine keeps the transcript. If the " +
        "engine cannot be reached, the phone answers. This is set for you, not this phone, so it " +
        "follows you to every device. Applies from the next conversation."
