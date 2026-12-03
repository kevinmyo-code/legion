package com.kevin.legion.backend.engine

import com.kevin.legion.memory.MemoryOutcome
import com.kevin.legion.service.cascade.BrainSetting
import com.kevin.legion.service.cascade.EngineBrainBackend
import com.kevin.legion.service.cascade.EngineBrainController
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val PATH = "/api/agents/brain"

/** `BrainSettingSerializer` in `server/agents/legion/limbs.py`. */
@Serializable
private data class BrainRow(
    val asked: String? = null,
    val brain: String = BrainSetting.PHONE,
    @SerialName("brain_reason") val reason: String = "",
    @SerialName("engine_answering") val engineAnswering: Boolean = false,
    @SerialName("answer_on_engine") val answerOnEngine: Boolean = false,
    val words: String = "",
) {
    fun toSetting() = BrainSetting(asked, brain, reason, engineAnswering, answerOnEngine, words)
}

/** [EngineBrainBackend] over `/api/agents/brain` (engine-brain ticket 04). Failures as memory's. */
class DjangoEngineBrainBackend(private val http: EngineHttp) : EngineBrainBackend {

    override suspend fun read(): MemoryOutcome<BrainSetting> = brainOutcome(http.get(PATH))

    override suspend fun choose(onEngine: Boolean): MemoryOutcome<BrainSetting> {
        val body = buildJsonObject {
            put("brain", if (onEngine) BrainSetting.ENGINE else BrainSetting.PHONE)
        }.toString()
        return brainOutcome(http.put(PATH, body))
    }
}

/** An engine from before this route answers Django's own 404: said in words, never its HTML. */
private fun brainOutcome(result: Result<EngineOk>): MemoryOutcome<BrainSetting> =
    if (engineRouteMissing(result)) {
        MemoryOutcome.Refused(EngineBrainController.NOT_ON_ENGINE, HTTP_NOT_FOUND)
    } else {
        memoryOutcome(result) { memoryJson.decodeFromString(BrainRow.serializer(), it).toSetting() }
    }
