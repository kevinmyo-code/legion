package com.kevin.legion.service.cascade

import com.kevin.legion.memory.MemoryOutcome

/**
 * The engine's `/api/agents/brain` in memory: off until chosen, and [answering] stands for the
 * engine's turn switch. [failWith] makes every call fail that way instead.
 */
class FakeEngineBrainBackend(
    var answering: Boolean = true,
    var override: String? = null,
) : EngineBrainBackend {
    var asked: String? = null
    var failWith: MemoryOutcome<Nothing>? = null
    val calls = mutableListOf<String>()

    override suspend fun read(): MemoryOutcome<BrainSetting> {
        calls += "read"
        return failWith ?: MemoryOutcome.Ok(setting())
    }

    override suspend fun choose(onEngine: Boolean): MemoryOutcome<BrainSetting> {
        calls += if (onEngine) "choose engine" else "choose phone"
        failWith?.let { return it }
        asked = if (onEngine) BrainSetting.ENGINE else BrainSetting.PHONE
        return MemoryOutcome.Ok(setting())
    }

    private fun setting(): BrainSetting {
        val brain = override ?: asked ?: BrainSetting.PHONE
        val onEngine = brain == BrainSetting.ENGINE && answering
        return BrainSetting(
            asked = asked,
            brain = brain,
            reason = if (override != null) "override" else if (asked != null) "asked" else "default",
            engineAnswering = answering,
            answerOnEngine = onEngine,
            words = if (onEngine) ON else OFF,
        )
    }

    companion object {
        const val ON = "Answered on the engine from the next one."
        const val OFF = "Answered on the phone from the next one."
    }
}
