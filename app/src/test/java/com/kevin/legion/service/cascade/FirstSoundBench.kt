// A timing harness: its sizes and latencies are the measurement, not tuning knobs.
@file:Suppress("MagicNumber")

package com.kevin.legion.service.cascade

import com.kevin.legion.service.turn.AudioRoute
import com.kevin.legion.service.turn.BargeInGate
import com.kevin.legion.service.turn.EndOfTurnPolicy
import com.kevin.legion.service.turn.SpeechProbStream
import com.kevin.legion.service.turn.TurnEndModel
import com.kevin.legion.service.turn.TurnTaker
import com.kevin.legion.service.turn.VoiceTurnSettings
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/**
 * How long Kevin waits for the first sound after his last word, as the cloud voice's end of turn runs
 * on the phone: the turn plan ([CascadeRules.turnPlan]), [TurnTaker] with its [EndOfTurnPolicy], then the
 * session's acknowledgement skips and [AckRun] with [AckClips.pick] from memory. Not part of the suite:
 * skipped unless `LEGION_FIRST_SOUND_BENCH` names the file to write. The first-sound gate reads that file.
 *
 * Audio time is deterministic: 100 ms mic chunks fed unpaced, Silero scripted by window, and Smart Turn's
 * verdict landing [VERDICT_LATENCY_MS] of audio after the chunk that asked for it, so the policy has seen
 * [VERDICT_CHUNKS] more chunks (the A25's first verdict, 2026-11-20 cloud session n=23, lands at 288 to
 * 416 ms of silence when asked at [EndOfTurnPolicy.GATE_MS]; 224 is the slowest). Only the acknowledgement
 * runs on the wall clock, measured to the first sample handed to the player, not heard: there is no
 * AudioTrack in a JVM.
 *
 * Not measured: the phone's CPU for Silero, the mel features and Smart Turn's inference; the laptop
 * voice's service end of turn; and skips that live only in [CascadeSession], such as the cue wait.
 */
@RunWith(RobolectricTestRunner::class)
class FirstSoundBench {
    private class Scenario(val name: String, val speechMs: Int, val score: Float?)

    private class Turn(
        val eotAfterSpeechMs: Int?,
        val handedMs: Long?,
        val skip: String?,
        val detail: String,
    ) {
        fun line(s: Scenario, run: Int): String {
            val after = if (eotAfterSpeechMs != null && handedMs != null) eotAfterSpeechMs + handedMs else null
            return "$TAG scenario=${s.name} run=$run speech_ms=${s.speechMs} " +
                "eot_after_speech_ms=${eotAfterSpeechMs ?: NONE} handed_ms=${handedMs ?: NONE} " +
                "handed_after_speech_ms=${after ?: NONE} kind=${if (handedMs != null) "ack" else NONE} " +
                "skip=${skip ?: "-"}"
        }
    }

    @Test
    @Suppress("TooGenericExceptionCaught") // a turn that throws still gets its line; the first is rethrown
    fun `first sound after his last word, per scenario`() {
        val out = System.getenv(ENV).orEmpty()
        assumeTrue("$ENV not set: skipped", out.isNotBlank())
        val early = VoiceTurnSettings.earlyEndOfTurn(RuntimeEnvironment.getApplication())
        // One turn unrecorded: class loading and the JIT would otherwise land on the first row.
        runCatching { runTurn(SCENARIOS.first(), early) }
        val turns = SCENARIOS.size * RUNS
        val lines = mutableListOf("$TAG begin turns=$turns")
        var failure: Exception? = null
        for (s in SCENARIOS) {
            for (run in 1..RUNS) {
                val t = try {
                    runTurn(s, early)
                } catch (e: Exception) {
                    failure = failure ?: e
                    Turn(null, null, "error", "error=${e.javaClass.simpleName}")
                }
                lines += t.line(s, run)
                println("$DETAIL_TAG scenario=${s.name} run=$run ${t.detail}")
            }
        }
        lines += "$TAG end turns=$turns"
        lines.forEach(::println)
        File(out).absoluteFile.parentFile?.mkdirs()
        File(out).writeText(lines.joinToString("\n", postfix = "\n"))
        failure?.let { throw it }
    }

    @Suppress("ReturnCount") // one exit per way the turn ends: no end, a skip, the acknowledgement
    private fun runTurn(s: Scenario, early: Boolean): Turn {
        val p = CascadeRules.turnPlan(
            serviceEndsTurns = false,
            smartSetting = true,
            smartTurnReady = s.score != null,
            bargeSetting = false,
            route = AudioRoute.PHONE_SPEAKER,
            inCall = false,
            earlySetting = early,
        )
        val model = s.score?.let { HeldVerdict(it) }?.takeIf { p.config.smartTurn }
        // TurnTaker builds its policy from these four values; this shadow tells the feeder when a check is asked.
        val smart = p.config.smartTurn && model != null
        val shadow = EndOfTurnPolicy(smart, p.endBaseMs, p.endFinishedMs, p.config.earlyEnd)
        val speechToMs = LEAD_MS + s.speechMs
        val vad = ScriptedVad(LEAD_MS, speechToMs, shadow)
        val sink = BenchSink()
        val taker = TurnTaker(p.config, vad, model, sink, p.endBaseMs, p.endFinishedMs)
        try {
            feed(taker, vad, sink, model, (speechToMs + SILENCE_CAP_MS) / CHUNK_MS)
        } finally {
            model?.go?.release(RELEASE_ALL)
        }
        val end = sink.end
        val arrive = end?.scores?.firstOrNull()?.arrivedAtMs
        val detail = "reason=${end?.reason?.wire ?: NONE} st_arrive_ms=${arrive ?: NONE} " +
            "turn_speech_ms=${taker.turnSpeechMs}"
        val endChunks = sink.endChunks ?: return Turn(null, null, "no_end", detail)
        val eotAfterSpeech = endChunks * CHUNK_MS - speechToMs
        val his = Backchannel.Turn(fromUser = true, overReplyOrTurn = false, quiet = false, onCall = false)
        val skip = Backchannel.decide(his)
            ?: Backchannel.speechSkip(taker.turnSpeechMs, cloud = true)
            // The cloud voice has no words at end of turn: its transcript comes after.
            ?: Backchannel.wordsSkip(null, goodbye = { false }, crisis = { false })
        if (skip != null) return Turn(eotAfterSpeech, null, skip.token, detail)
        val handed = runBlocking { handedMs(sink.endWallMs) }
        return Turn(eotAfterSpeech, handed, if (handed == null) "no_clip_fits" else null, detail)
    }

    /**
     * Feeds chunks until the turn ends or [lastChunk]. A check asked in chunk n is released after chunk
     * n + [VERDICT_CHUNKS], and the next chunk waits for its `st_score=` line, so the verdict always lands
     * at the same audio time.
     */
    private fun feed(
        taker: TurnTaker,
        vad: ScriptedVad,
        sink: BenchSink,
        model: HeldVerdict?,
        lastChunk: Int,
    ) {
        val chunk = ByteArray(CHUNK_BYTES)
        var asked: Int? = null
        var landsAfter = 0
        while (sink.fed.get() < lastChunk) {
            // Counted before the feed: an end inside this chunk and one from a verdict both read chunks x 100 ms.
            val n = sink.fed.incrementAndGet()
            taker.feed(chunk, chunk.size, playing = false)
            sink.failure?.let { error(it) }
            if (sink.endChunks != null) return
            vad.takeAsked()?.let {
                check(asked == null) { "a second check was asked before the first landed" }
                asked = it
                landsAfter = n + VERDICT_CHUNKS
            }
            val id = asked
            if (id != null && n >= landsAfter) {
                land(checkNotNull(model), sink, taker)
                vad.onResult(id, model.score)
                asked = vad.takeAsked()
                landsAfter = n + VERDICT_CHUNKS
                if (sink.endChunks != null) return
            }
        }
    }

    private fun land(model: HeldVerdict, sink: BenchSink, taker: TurnTaker) {
        check(model.entered.tryAcquire(WAIT_S, TimeUnit.SECONDS)) { "Smart Turn was never called" }
        model.go.release()
        check(sink.scored.tryAcquire(WAIT_S, TimeUnit.SECONDS)) { "no st_score line" }
        // The verdict's actions ran under the lock with that line: once this read has the lock, they are done.
        check(taker.inActivity == (sink.endChunks == null)) { "the sink and the turn disagree" }
    }

    /** The session's [AckRun] on the wall clock from [eotAtMs]: ms to the first sample handed, null with no clip. */
    private suspend fun handedMs(eotAtMs: Long): Long? {
        var handedAt: Long? = null
        val voice = MemoryVoice(Backchannel.LINES.map { SpokenText.forSpeech(it) }.toSet())
        val steps = object : AckRun.Steps {
            override suspend fun stillDue(): (() -> Boolean)? = { true }
            override suspend fun pick() = AckClips.pick(voice, RecentLines(Backchannel.ROTATION), 0)
            override fun noClip() = Unit
            override fun started(picked: AckClips.Picked) = Unit
            override suspend fun play(pcm: ByteArray) {
                if (pcm.isNotEmpty()) handedAt = System.currentTimeMillis()
            }
            override suspend fun after() = Unit
        }
        AckRun(System::currentTimeMillis, Mutex(), steps).run(eotAtMs)
        return handedAt?.let { it - eotAtMs }
    }

    /** Silero's stand-in: speech by window index. Every window also goes to [shadow], so a check asked is seen. */
    private class ScriptedVad(
        private val speechFromMs: Int,
        private val speechToMs: Int,
        private val shadow: EndOfTurnPolicy,
    ) : SpeechProbStream {
        private var index = 0
        private var asked: Int? = null

        override fun prob(window: FloatArray): Float {
            val from = index++ * EndOfTurnPolicy.WINDOW_MS
            val voiced = from < speechToMs && from + EndOfTurnPolicy.WINDOW_MS > speechFromMs
            val p = if (voiced) SPEECH_PROB else SILENCE_PROB
            note(shadow.onWindow(p))
            return p
        }

        override fun reset() = Unit

        fun onResult(id: Int, score: Float) = note(shadow.onCheckResult(id, score))

        fun takeAsked(): Int? = asked.also { asked = null }

        private fun note(actions: List<EndOfTurnPolicy.Action>) {
            actions.filterIsInstance<EndOfTurnPolicy.Action.RequestCheck>().lastOrNull()?.let { asked = it.checkId }
        }
    }

    /** Smart Turn's stand-in: [score], held until the feeder releases it. */
    private class HeldVerdict(val score: Float) : TurnEndModel {
        val entered = Semaphore(0)
        val go = Semaphore(0)

        override fun probability(features: FloatArray): Float {
            entered.release()
            check(go.tryAcquire(WAIT_S, TimeUnit.SECONDS)) { "the verdict was never released" }
            return score
        }
    }

    private class BenchSink : TurnTaker.Sink {
        val fed = AtomicInteger(0)
        @Volatile var endChunks: Int? = null
        @Volatile var endWallMs = 0L
        @Volatile var end: EndOfTurnPolicy.Action.EndActivity? = null
        @Volatile var failure: String? = null
        val scored = Semaphore(0)

        override fun sendActivityEnd() {
            endWallMs = System.currentTimeMillis()
            endChunks = fed.get()
        }

        override fun onEndOfTurn(end: EndOfTurnPolicy.Action.EndActivity) {
            this.end = end
        }

        override fun log(tag: String, message: String) {
            if (message.startsWith("st_score=")) scored.release()
        }

        override fun onSileroFailed(reason: String) {
            failure = "silero: $reason"
        }

        override fun onSmartTurnFailed(reason: String) {
            failure = "smart turn: $reason"
        }

        override fun sendActivityStart() = Unit
        override fun sendAudio(pcm: ByteArray, offset: Int, length: Int) = Unit
        override fun onUserTurnStart(bargeIn: Boolean) = Unit
        override fun onBargeIn(fire: BargeInGate.Event.Fire) = Unit
        override fun onBargeInDisabled(selfInterrupts: Int) = Unit
        override fun onLocalSpeech() = Unit
    }

    /** A voice whose clips are already in memory, as the cloud voice's kept lines are (as in `AckTimingTest`). */
    private class MemoryVoice(private val lines: Set<String>) : TextToSpeech {
        override val sampleRate = 24_000
        override val streamsText = false
        override fun inHand(text: String) = text in lines
        override fun speak(text: String): SpeechClip = object : SpeechClip {
            override val id = 2
            override val text = text
            override val frames: ReceiveChannel<ByteArray> = Channel<ByteArray>(1).also {
                it.trySend(tone())
                it.close()
            }
            override fun cancel() = Unit
            override suspend fun outcome(): TtsOutcome = TtsOutcome.Done(300, 0)
        }
        override fun openStream(): StreamingSpeechClip = error("not used")

        /** 300 ms of an invented tone at 24 kHz: a clip that passes the length gate once trimmed. */
        private fun tone(): ByteArray {
            val n = 7_200
            val out = ByteArray(n * 2)
            for (i in 0 until n) {
                val v = (sin(2 * PI * 300.0 * i / 24_000) * 6_000).toInt()
                out[2 * i] = (v and 0xff).toByte()
                out[2 * i + 1] = (v shr 8).toByte()
            }
            return out
        }
    }

    private companion object {
        const val ENV = "LEGION_FIRST_SOUND_BENCH"
        const val TAG = "FIRST_SOUND_BENCH"
        const val DETAIL_TAG = "FIRST_SOUND_DETAIL"
        const val NONE = "none"
        const val RUNS = 5
        const val LEAD_MS = 500
        const val SILENCE_CAP_MS = 3_000
        const val CHUNK_MS = 100

        /** 100 ms at 16 kHz PCM16, the mic's buffer (`CascadeMic.CHUNK_BYTES`, private there). */
        const val CHUNK_BYTES = 3_200
        const val VERDICT_LATENCY_MS = 224

        /** Whole chunks the policy sees before the verdict lands: it lands inside the next one. */
        const val VERDICT_CHUNKS = VERDICT_LATENCY_MS / CHUNK_MS
        const val SPEECH_PROB = 0.9f
        const val SILENCE_PROB = 0.05f
        const val WAIT_S = 30L
        const val RELEASE_ALL = 1_000

        val SCENARIOS = listOf(
            Scenario("clear", 1_500, 0.98f),
            Scenario("done", 1_500, 0.70f),
            Scenario("silence_only", 1_500, null),
            Scenario("short_yes", 400, 0.98f),
        )
    }
}
