package com.kevin.legion.service.cascade

import java.io.ByteArrayOutputStream

/**
 * The speech half of a cascade conversation: where his words become text and the reply becomes
 * sound. Everything else in [CascadeSession] (wake word, mic, turn taking, barge-in, the Gemini text
 * loop, tools, context cache, history) is the same whichever backend runs.
 *
 * Two backends (Kevin, 2026-11-15: "lets change the fallback to the text+gemini voice, so that we
 * save costs from the sts"): the laptop voice service ([LaptopSpeech]) first, then Gemini in the
 * cloud ([CloudSpeech]: Gemini speech-to-text, the Puck voice). Gemini Live is used only when the
 * cloud voice itself cannot start or fails.
 */
internal interface SpeechBackend {
    val kind: Kind
    val stt: SpeechToText
    val tts: TextToSpeech

    /** How long the final text may take after the phone ends a turn. */
    val sttFinalTimeoutMs: Long

    /** How long one clip's first audio may take. */
    val ttsFirstAudioTimeoutMs: Long

    /** Releases the backend; every wait still pending ends at once. Idempotent. */
    fun close(reason: String)

    /**
     * Who hears him and who speaks the reply. Both are [kind] but on a [MixedSpeech] (Kevin, 2026-12-07:
     * "let me manually switch the components in the pipeline"), where [kind] stays the laptop's: the
     * laptop is the part that can drop mid-conversation, and its fallback, the whole cloud voice, is
     * the right one whichever part fails.
     */
    val hears: Kind get() = kind
    val speaks: Kind get() = kind

    /** True when [other] is this backend or one of its parts: a part's failure is the backend's. */
    fun holds(other: SpeechBackend): Boolean = other === this

    /** [token] is what the logs and `session_start model=` carry. */
    enum class Kind(val token: String) {
        LAPTOP("laptop"),
        CLOUD("cloud"),
    }
}

/**
 * The laptop and the cloud voice, one part each (Settings > Voice engine > Laptop pipeline > Parts,
 * [LaptopParts]): the laptop hears him and the cloud voice speaks ([laptopHears]), or Gemini hears him
 * and the laptop speaks. [kind] is [SpeechBackend.Kind.LAPTOP], so a failure of either part swaps the
 * conversation to the whole cloud voice, as a laptop failure always has.
 */
internal class MixedSpeech(
    val laptop: LaptopSpeech,
    val cloud: SpeechBackend,
    val laptopHears: Boolean,
) : SpeechBackend {
    override val kind = SpeechBackend.Kind.LAPTOP
    override val hears = if (laptopHears) SpeechBackend.Kind.LAPTOP else SpeechBackend.Kind.CLOUD
    override val speaks = if (laptopHears) SpeechBackend.Kind.CLOUD else SpeechBackend.Kind.LAPTOP
    override val stt: SpeechToText get() = if (laptopHears) laptop.stt else cloud.stt
    override val tts: TextToSpeech get() = if (laptopHears) cloud.tts else laptop.tts
    override val sttFinalTimeoutMs = if (laptopHears) laptop.sttFinalTimeoutMs else cloud.sttFinalTimeoutMs
    override val ttsFirstAudioTimeoutMs =
        if (laptopHears) cloud.ttsFirstAudioTimeoutMs else laptop.ttsFirstAudioTimeoutMs

    override fun holds(other: SpeechBackend): Boolean = other === this || other === laptop || other === cloud

    override fun close(reason: String) {
        laptop.close(reason)
        cloud.close(reason)
    }

    /** The open line's words: `hears=laptop speaks=cloud`. */
    val token: String get() = "hears=${hears.token} speaks=${speaks.token}"
}

/** The laptop voice service (Kyutai STT and TTS over Tailscale) as a [SpeechBackend]. */
internal class LaptopSpeech(val connection: LaptopVoiceConnection) : SpeechBackend {
    override val kind = SpeechBackend.Kind.LAPTOP
    override val stt: SpeechToText get() = connection
    override val tts: TextToSpeech get() = connection
    override val sttFinalTimeoutMs = CascadeTimings.STT_FINAL_TIMEOUT_MS
    override val ttsFirstAudioTimeoutMs = CascadeTimings.TTS_FIRST_AUDIO_TIMEOUT_MS

    override fun close(reason: String) = connection.close(reason)
}

/**
 * One user turn's utterance, tagged with the backend it went to, so a failure is charged to the
 * backend that produced it (a laptop failure that arrives after the swap to the cloud must not read
 * as a cloud failure and escalate to Live).
 *
 * With [keepAudio] the phone also keeps the audio it sent (capped at [capBytes]), so words sent to a
 * laptop that then fails are transcribed again by the cloud instead of being lost.
 */
internal class TurnUtterance(
    private val inner: SttUtterance,
    val backend: SpeechBackend,
    private val keepAudio: Boolean,
    private val capBytes: Int = KEEP_CAP_BYTES,
) : SttUtterance by inner {
    private val kept = ByteArrayOutputStream()

    /** This utterance continues [resumedFrom], heard through a half-duplex backchannel ([ClipListen]). */
    @Volatile var resumedFrom: TurnUtterance? = null

    /** Cloud drafts started for this utterance (each is a paid transcription and model call). */
    private val cloudDrafts = java.util.concurrent.atomic.AtomicInteger(0)

    /** Another cloud draft may start: fewer than [SpeculationRules.MAX_CLOUD_DRAFTS] have. */
    val cloudDraftBudgetLeft: Boolean get() = cloudDrafts.get() < SpeculationRules.MAX_CLOUD_DRAFTS

    /**
     * Counts one draft against [cap]; false (and not counted) when the cap is spent. One counter: an
     * utterance drafts either from a draft transcription ([SpeculationRules.MAX_CLOUD_DRAFTS]) or, when
     * streamed, from the running guess ([SpeculationRules.MAX_STREAM_DRAFTS]), never both.
     */
    fun spendCloudDraft(cap: Int = SpeculationRules.MAX_CLOUD_DRAFTS): Boolean {
        while (true) {
            val n = cloudDrafts.get()
            if (n >= cap) return false
            if (cloudDrafts.compareAndSet(n, n + 1)) return true
        }
    }

    override fun audio(pcm: ByteArray, offset: Int, length: Int) {
        inner.audio(pcm, offset, length)
        if (!keepAudio || length <= 0) return
        synchronized(kept) {
            val room = capBytes - kept.size()
            if (room > 0) kept.write(pcm, offset, minOf(length, room))
        }
    }

    /** The engine hears this utterance ([EngineBrain]), else null (the phone's own transcriber). */
    val engine: EngineUtterance? get() = inner as? EngineUtterance

    /** Transcribed while he speaks ([StreamingGeminiStt]): no cloud draft may race it ([CascadeRules.cloudDrafts]). */
    val streamed: Boolean get() = (inner as? StreamingGeminiStt.Utterance)?.streaming == true

    /** Answers may be drafted on this utterance's running guess ([SpeculationRules.streamDrafts]); set at its start. */
    @Volatile var draftsOnGuess = false

    /** The streaming transcriber's running guess ([StreamGuess], never a transcript), or null. */
    val guess: StreamGuess? get() = (inner as? StreamingGeminiStt.Utterance)?.takeIf { it.streaming }?.guess

    /** The audio sent so far, or null when this utterance keeps none. */
    fun keptAudio(): ByteArray? = if (keepAudio) synchronized(kept) { kept.toByteArray() } else null

    companion object {
        /** 30 s of 16 kHz PCM16 mono: past the 28 s wall-clock utterance cap. */
        const val KEEP_CAP_BYTES = 30 * 32_000
    }
}

/**
 * A line the model is asked for at the start of a cascade conversation instead of a greeting, or
 * folded into one already open ([CascadeSession.say]): Brief me, a proactive line, a ring
 * announcement. These went to Live until the cascade replaced it (Kevin, 2026-11-15).
 *
 * [prompt] is an instruction to the model ("(System: ...)"), never shown as his words. [listen]
 * false is a speak-only line: no mic, and the session closes once it is said. [readThrough] marks
 * the turn as carrying outside text (ADR 0090). [userInitiated] puts a failure on screen.
 */
data class CascadeOpener(
    val prompt: String,
    val listen: Boolean,
    val readThrough: Boolean = false,
    val userInitiated: Boolean = true,
    /**
     * A listening check-in: after the line, a question gets the cue, the listening mark and the
     * reply window, and silence gets a scripted closer; a statement just closes. An answer gets one
     * reply and then the conversation closes (Kevin, 2026-11-23: a check-in is a single turn). Only
     * on an opener that listens; a line folded into an open conversation ([CascadeSession.say])
     * ignores it.
     */
    val checkIn: com.kevin.legion.service.checkin.CheckInMark? = null,
    /**
     * What the engine is asked for (sprint 3b T5): [TurnKind.Proactive], [TurnKind.CheckIn] or a named
     * [TurnKind.Opener]. With the engine as the brain this, never [prompt], is what goes out. [prompt]
     * stays for the phone loop that answers when the engine is absent (switch off, `brain: phone`).
     * Null only for a line with no engine form (the debug text input): with the engine on it is
     * refused in words, never answered on the phone.
     */
    val kind: TurnKind? = null,
    /**
     * The raise this line came from, when it came from one: a raise the engine cannot speak (it is
     * unreachable, or dropped the line) is posted as a notification with its facts, never lost.
     */
    val raise: com.kevin.legion.service.ProactiveRaise? = null,
)
