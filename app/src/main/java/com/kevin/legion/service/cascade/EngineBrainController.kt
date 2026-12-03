package com.kevin.legion.service.cascade

import android.content.Context
import com.kevin.legion.backend.engine.DjangoEngineBrainBackend
import com.kevin.legion.backend.engine.EngineConfig
import com.kevin.legion.backend.engine.EngineHttp
import com.kevin.legion.memory.MemoryOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The member's "answer on the engine" setting (engine-brain ticket 04), as the engine reports it.
 * [asked] is his own choice (null: never chosen, which is off); [answerOnEngine] is what the
 * engine will actually do with his next conversation, after the operator's override, the force
 * switch and whether the engine answers turns at all. [words] is the engine's own sentence.
 */
data class BrainSetting(
    val asked: String?,
    val brain: String,
    val reason: String,
    val engineAnswering: Boolean,
    val answerOnEngine: Boolean,
    val words: String,
) {
    /** The switch shows his choice, not the outcome: an override never flips his switch for him. */
    val askedEngine: Boolean get() = asked == ENGINE

    companion object {
        const val ENGINE = "engine"
        const val PHONE = "phone"
    }
}

/** The seam to `/api/agents/brain`; the one implementation is [DjangoEngineBrainBackend]. */
interface EngineBrainBackend {
    suspend fun read(): MemoryOutcome<BrainSetting>
    suspend fun choose(onEngine: Boolean): MemoryOutcome<BrainSetting>
}

/**
 * One controller for every way in (ADR 0035): the Settings row, the app-start refresh and the adb
 * door. Each engine answer is copied into [EngineBrainSettings] through [remember], so the switch a
 * conversation reads is always the engine's word, never a local guess.
 *
 * What is copied when the engine does not answer: signed out, or an engine from before this route
 * (404), copies OFF, because neither can give this phone an engine turn. Unreachable or an
 * unreadable reply copies nothing: the last answer stands, and a conversation that opens while the
 * engine is still unreachable fails its attach and the phone answers.
 */
class EngineBrainController(
    private val backend: () -> EngineBrainBackend?,
    private val remember: (Boolean) -> Unit,
) {
    data class Answer(val ok: Boolean, val words: String, val setting: BrainSetting? = null)

    /** Reads the engine's answer and keeps the copy current. */
    suspend fun read(): Answer {
        val engine = backend() ?: return signedOut()
        return settle(engine.read(), changing = false)
    }

    /** His choice, sent to the engine; the copy follows the engine's answer, never the tap. */
    suspend fun set(onEngine: Boolean): Answer {
        val engine = backend() ?: return signedOut()
        return settle(engine.choose(onEngine), changing = true)
    }

    private fun signedOut(): Answer {
        remember(false)
        return Answer(false, NO_ENGINE)
    }

    private fun settle(got: MemoryOutcome<BrainSetting>, changing: Boolean): Answer = when (got) {
        is MemoryOutcome.Ok -> {
            remember(got.value.answerOnEngine)
            Answer(true, got.value.words, got.value)
        }
        is MemoryOutcome.Refused -> {
            if (got.sentence == NOT_ON_ENGINE) remember(false)
            Answer(false, got.sentence)
        }
        is MemoryOutcome.Unreachable -> Answer(
            false,
            (if (changing) "Nothing was changed. " else "") + "The engine could not be reached: ${got.sentence}",
        )
        is MemoryOutcome.Unconfirmed -> Answer(
            false,
            (if (changing) "It is not known whether that took: " else "The engine's answer could not be read: ") +
                got.sentence,
        )
    }

    companion object {
        const val NO_ENGINE = "This phone is not signed in to the engine, so the phone answers."
        const val NOT_ON_ENGINE =
            "This engine is older than this setting, so the phone answers. It appears once the engine is updated."

        fun forContext(context: Context): EngineBrainController {
            val app = context.applicationContext
            return EngineBrainController(
                backend = {
                    EngineHttp(EngineConfig(app)).takeIf { it.isUsable() }?.let { DjangoEngineBrainBackend(it) }
                },
                remember = { on -> EngineBrainSettings.setOn(app, on) },
            )
        }

        /** App start: refresh the copy, quietly. Never throws; a failure keeps the last answer. */
        suspend fun refresh(context: Context) {
            withContext(Dispatchers.IO) { forContext(context).read() }
        }
    }
}
