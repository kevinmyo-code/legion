package com.kevin.legion.service.cascade

import android.os.SystemClock
import com.kevin.legion.service.cascade.SttStreamBreaker.Companion.FATAL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Speech-to-text while he speaks: one Live API socket per utterance ([LiveSttWire]), opened at his
 * speech start ([begin]), each mic chunk sent as [SttUtterance.audio] gets it, and `activityEnd` on
 * the phone's own end of turn ([SttUtterance.end]). The final transcript is then usually a few hundred
 * ms away instead of a whole upload. [endsTurns] is false: the phone's detector decides every end.
 *
 * **Every failure is today's batch path on the same audio** ([GeminiStt.transcribe], which brings its
 * own retry and hedge): the utterance holds every byte it was given, and only after the stream is
 * closed and declared failed does the batch request start. Never both at once. A final whose words the
 * audio's voice cannot carry is heard again by that path too ([SttGuard.wantsSecondOpinion]).
 *
 * **A misbehaving service costs little and turns itself off**, across conversations ([breaker], one
 * per process): a refusal trips it at once, two faults in a row or three within the hour trip it, and
 * after a fault the final wait drops from [finalTimeoutMs] to [promptFinalMs]. The breaker hears of a
 * fault before the batch call starts, so an overlapping utterance does not pay it too. A setup refused
 * with `customVocabulary` on it goes again once without it ([SttStreamBreaker.plainSetup]).
 *
 * Interim text is never a transcript: the final is the only text that reaches the model as his words.
 * The running guess ([Utterance.guess], finals so far plus the interim) is read for two things only,
 * as the engine's draft-start reads it (`server/agents/legion/preempt.py`): a speculative answer may
 * START on it, kept only if the final says the same words ([SpeculationRules.sameWords]), and a turn's
 * early end may lean on it ([com.kevin.legion.service.turn.EndOfTurnPolicy.EARLY_THRESHOLD_WORDS]).
 *
 * The key rides on the socket's URL ([LiveSttWire.url]); no log line carries the key, the URL or an
 * upstream message, only the tokens of [LiveSttWire.category] and the ones below.
 *
 * One `stt_stream` line per utterance; `tools/stt_stream_check.py` reads it.
 */
@Suppress("LongParameterList") // the socket, the batch fallback, the key and the seams a test drives
internal class StreamingGeminiStt(
    private val connector: WireConnector,
    private val scope: CoroutineScope,
    private val batch: GeminiStt,
    private val key: () -> String,
    private val log: (String) -> Unit = {},
    private val usage: (CallUsage) -> Unit = {},
    private val meter: (model: String, usage: JSONObject?) -> Unit = { _, _ -> },
    /** Shared by every conversation in production ([SttStreamBreaker.PROCESS]); a test passes its own. */
    private val breaker: SttStreamBreaker = SttStreamBreaker(),
    /** Monotonic ([SystemClock.elapsedRealtime]): the breaker's pause survives a change of the phone's time. */
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val setupTimeoutMs: Long = LiveSttWire.SETUP_TIMEOUT_MS,
    private val finalTimeoutMs: Long = LiveSttWire.FINAL_TIMEOUT_MS,
    private val promptFinalMs: Long = LiveSttWire.PROMPT_FINAL_MS,
    private val capBytes: Int = TurnUtterance.KEEP_CAP_BYTES,
    /** Wall clock, for [StreamGuess.atMs]: compared with the phone's last speech, which is wall clock too. */
    private val wallNow: () -> Long = System::currentTimeMillis,
) : SpeechToText {
    override val endsTurns = false
    private val ids = AtomicInteger(-1)
    private val skipLogged = AtomicBoolean(false)

    override fun begin(onServiceEnd: () -> Unit): SttUtterance {
        val k = runCatching(key).getOrDefault("")
        val id = ids.addAndGet(2)
        val t = now()
        val off = breaker.off(t)
        // Once a conversation: why the breaker keeps streaming off, and when it will be tried again.
        if (off != null && skipLogged.compareAndSet(false, true)) {
            log("stt_stream_skip id=$id reason=${off.reason} retry_in_s=${(off.until - t) / MS_PER_S}")
        }
        return Utterance(id, k.takeIf { off == null && it.isNotBlank() })
    }

    /** How long after the end a final is waited for: shorter while the last streamed outcome was a fault. */
    private fun finalWaitMs(): Long = if (breaker.shortWait()) minOf(finalTimeoutMs, promptFinalMs) else finalTimeoutMs

    inner class Utterance internal constructor(
        override val id: Int,
        private val streamKey: String?,
    ) : SttUtterance {
        /** This utterance goes over a socket: false once the breaker is open, or with no key. */
        val streaming: Boolean = streamKey != null
        private val audioCh = Channel<ByteArray>(Channel.UNLIMITED)
        private val inbox = Channel<LiveSttHeard>(Channel.UNLIMITED)
        private val result = CompletableDeferred<SttResult>()
        private val ended = AtomicBoolean(false)
        @Volatile private var endAt = 0L

        /** Why the utterance was stopped from outside ([cancel], a [result] timeout), for its line. */
        @Volatile private var stopped: String? = null

        /**
         * The running guess of his words while he speaks, or null before the first one. Never his
         * transcript ([StreamGuess]); stops changing once the end goes to the service.
         */
        @Volatile var guess: StreamGuess? = null
            private set

        private val job: Job = scope.launch {
            val onGuess: (String) -> Unit = { text ->
                if (text != guess?.text) guess = StreamGuess(text, wallNow())
            }
            val actor = Actor(id, streamKey, audioCh, inbox, { endAt }, { stopped }, onGuess)
            try {
                val r = try {
                    actor.run()
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    actor.crashed(e)
                    SttResult.Failed("exception_${e.javaClass.simpleName}")
                }
                result.complete(r)
            } finally {
                actor.abandon()
            }
        }.also { j -> j.invokeOnCompletion { result.complete(SttResult.Failed("closed")) } }

        override fun audio(pcm: ByteArray, offset: Int, length: Int) {
            if (ended.get() || length <= 0) return
            audioCh.trySend(pcm.copyOfRange(offset, offset + length))
        }

        override fun end() {
            if (!ended.compareAndSet(false, true)) return
            endAt = now()
            audioCh.trySend(END)
        }

        override fun cancel() {
            if (stopped == null) stopped = CANCELLED
            ended.set(true)
            result.complete(SttResult.Failed(CANCELLED))
            job.cancel()
        }

        override suspend fun result(timeoutMs: Long): SttResult {
            withTimeoutOrNull(timeoutMs) { result.await() }?.let { return it }
            if (stopped == null) stopped = TIMEOUT
            result.complete(SttResult.Failed(TIMEOUT))
            job.cancel()
            return result.await()
        }
    }

    /**
     * One utterance's state, owned by its one coroutine: no callback thread reads or writes any of it.
     * The socket's listener and the mic only put messages on [inbox] and [audioCh].
     */
    @Suppress("TooManyFunctions") // one step of the protocol each
    private inner class Actor(
        private val id: Int,
        private val streamKey: String?,
        private val audioCh: Channel<ByteArray>,
        private val inbox: Channel<LiveSttHeard>,
        private val endAt: () -> Long,
        private val stopped: () -> String?,
        /** The running guess changed (only until the end signal is sent). */
        private val onGuess: (String) -> Unit,
    ) {
        private val held = ByteArrayOutputStream()
        private var socket: WireSocket? = null

        private var socketNo = 0 // the current socket ([LiveSttHeard.socket]): a replaced one's messages are dropped
        private var setupDone = false

        /** The setup goes without `customVocabulary`: the service refused it ([retryPlain]). */
        private var plain = breaker.plainSetup(now())
        private var plainRetried = false

        /** The stream failed (a token); the audio is still held, for the batch path at the end. */
        private var dead: String? = null
        private var sentBytes = 0L
        private var sentBeforeEnd = 0L
        private val finals = mutableListOf<String>()
        private var interim = ""

        /** The interim words not yet final, for the guess: a final ends the interim it settled. */
        private var tail = ""
        private var interimSeen = false
        private val usages = mutableListOf<JSONObject>()
        private var openAt: Long? = null
        private var setupAt: Long? = null
        private var firstSentAt: Long? = null
        private var lastSentAt: Long? = null
        private var endSentAt: Long? = null
        private var finalAt: Long? = null
        private var batchMs: Long? = null
        private var reason: String? = null
        private var fellBack = false
        private var reported = false
        private var settled = false
        private var written = false

        suspend fun run(): SttResult {
            streamKey?.let { open(it) }
            collectUntilEnd()
            return finish().also {
                settle()
                writeLine()
            }
        }

        /** The actor threw: a stream fault, whatever the utterance's own end would have been. */
        fun crashed(e: Exception) {
            if (dead == null) dead = EXCEPTION
            reason = "exception_${e.javaClass.simpleName}"
        }

        /** The job ended before [run] did (a cancel, a timeout, the backend closed): close and account. */
        fun abandon() {
            closeSocket()
            if (written) return
            reason = reason ?: stopped() ?: CANCELLED
            report(failed = false)
            settle()
            writeLine()
        }

        private fun open(k: String) {
            openAt = now()
            socketNo++
            val s = try {
                connector.connect(LiveSttWire.url(k), emptyList(), LiveSttListener(inbox, socketNo))
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                dead = if (e is IOException) "open_network" else "open_error"
                return
            }
            socket = s
            val setup = if (plain) LiveSttWire.setup(vocabulary = emptyList()) else LiveSttWire.setup()
            if (!s.sendText(setup.toString())) fail("open_network")
        }

        /**
         * A setup refused with `customVocabulary` on it (never yet shown accepted live) goes again once
         * without it: one refused setup, not streaming itself. True when it went (or failed to go) again.
         */
        private fun retryPlain(token: String): Boolean {
            val k = streamKey
            val refusedWithVocabulary = !setupDone && !plain && token in PLAIN_RETRY
            if (k == null || !refusedWithVocabulary) return false
            plain = true
            plainRetried = true
            closeSocket()
            open(k)
            return true
        }

        /** Holds and sends audio as it comes, and reads the socket, until the phone's end of turn. */
        private suspend fun collectUntilEnd() {
            while (true) {
                val live = socket != null && dead == null
                val setupLeft = if (live && !setupDone) (openAt ?: 0L) + setupTimeoutMs - now() else null
                if (setupLeft != null && setupLeft <= 0) {
                    fail(SETUP_TIMEOUT)
                    continue
                }
                when (next(live, setupLeft)) {
                    true -> return
                    null -> fail(SETUP_TIMEOUT)
                    false -> Unit
                }
            }
        }

        /**
         * One chunk or one server message, whichever comes first: true at the end-of-turn marker, null
         * when [timeoutMs] passed first. A select, so a timeout never takes a message and drops it.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun next(live: Boolean, timeoutMs: Long?): Boolean? = select<Boolean?> {
            audioCh.onReceive { chunk -> if (chunk === END) true else take(chunk).let { false } }
            if (live) inbox.onReceive { m -> read(m, beforeEnd = true).let { false } }
            if (timeoutMs != null) onTimeout(timeoutMs) { null }
        }

        /** The next server message within [ms], or null; a timeout never takes a message and drops it. */
        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun receiveWithin(ms: Long): LiveSttHeard? {
            if (ms <= 0) return inbox.tryReceive().getOrNull()
            return select<LiveSttHeard?> {
                inbox.onReceive { it }
                onTimeout(ms) { null }
            }
        }

        private fun take(chunk: ByteArray) {
            val room = capBytes - held.size()
            if (room <= 0) return
            val piece = if (chunk.size > room) chunk.copyOf(room) else chunk
            held.write(piece)
            if (setupDone && socket != null && dead == null) send(piece, beforeEnd = true)
        }

        /** [pcm] in [LiveSttWire.SEND_BYTES] pieces; a send the socket refuses fails the stream. */
        private fun send(pcm: ByteArray, beforeEnd: Boolean) {
            var at = 0
            while (at < pcm.size) {
                val s = socket ?: return
                val n = minOf(LiveSttWire.SEND_BYTES, pcm.size - at)
                if (!s.sendText(LiveSttWire.audio(pcm, at, n).toString())) {
                    refused(if (beforeEnd) "feed_network" else "finish_network")
                    return
                }
                at += n
                sentBytes += n
                val t = now()
                // By the clock: a chunk the actor sends only after the phone's end of turn was not streamed.
                val end = endAt()
                if (beforeEnd && (end == 0L || t <= end)) sentBeforeEnd += n
                if (firstSentAt == null) firstSentAt = t
                lastSentAt = t
            }
        }

        /** A message from a socket already replaced ([retryPlain]) is dropped. */
        private fun read(heard: LiveSttHeard, beforeEnd: Boolean): Boolean =
            heard.socket == socketNo && read(heard.msg, beforeEnd)

        private fun setUp(beforeEnd: Boolean) {
            if (setupDone) return
            setupDone = true
            setupAt = now()
            if (plainRetried) {
                breaker.preferPlain(now())
                log("stt_stream_plain id=$id for_s=${SttStreamBreaker.OFF_MS / MS_PER_S}")
            }
            // Manual activity mode: the speech opens before any audio; then what was held.
            if (socket?.sendText(LiveSttWire.activityStart().toString()) != true) {
                refused(if (beforeEnd) "feed_network" else "finish_network")
            } else {
                send(held.toByteArray(), beforeEnd)
            }
        }

        /** Takes in one server message; true when it is a completion. */
        private fun read(m: LiveSttWire.Msg, beforeEnd: Boolean): Boolean {
            when (m) {
                LiveSttWire.Msg.SetupComplete -> setUp(beforeEnd)
                // Before setup as after: a bad request may be the vocabulary's ([retryPlain]); a busy
                // service is an ordinary fault, never a refusal.
                is LiveSttWire.Msg.Error -> fail(m.token)
                is LiveSttWire.Msg.Closed -> fail(closedToken(m.code))
                LiveSttWire.Msg.Blocked -> fail(BLOCKED)
                is LiveSttWire.Msg.Content -> {
                    m.usage?.let { usages.add(it) }
                    m.interim?.let {
                        interim = it
                        interimSeen = true
                    }
                    m.final?.let { finals.add(it) }
                    if (m.final != null) tail = ""
                    m.interim?.let { tail = it }
                    // Up to the end signal (the drain at the end included): after it, only the final counts.
                    if (endSentAt == null && (m.interim != null || m.final != null)) {
                        StreamGuess.of(finals, tail).takeIf { it.isNotEmpty() }?.let(onGuess)
                    }
                    return m.complete
                }
            }
            return false
        }

        /**
         * The phone's end of turn. The gates first (too short, all quiet, a stream already dead), then
         * the engine's completion rule: the inbox is read BEFORE `activityEnd` goes out, and after it a
         * completion counts only once a final arrived after the end.
         */
        @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod") // one exit per way the utterance ends
        private suspend fun finish(): SttResult {
            val pcm = held.toByteArray()
            val audioMs = pcm.size / BYTES_PER_MS.toLong()
            val voiced = SttGuard.voicedMs(pcm)
            if (pcm.size < GeminiStt.MIN_AUDIO_BYTES) {
                // Nothing was said: no `activityEnd`, no wait, and nothing for the batch path.
                reason = TOO_SHORT
                closeSocket()
                report(failed = false)
                finalAt = now()
                return SttResult.Text("", null, audioMs, 0, voiced)
            }
            if (streamKey == null) return fallBack(STREAM_OFF, pcm)
            // All quiet: no sure wait for nothing; the batch path's own rule decides.
            if (voiced == 0L) return fallBack(QUIET, pcm)
            // Another utterance turned streaming off since this one opened: no wait on a known fault.
            if (dead == null && breaker.off(now()) != null) return fallBack(STREAM_OFF, pcm)
            val deadline = endAt() + finalWaitMs()
            if (!setupDone) awaitSetup(deadline)
            drain()
            dead?.let { return failed(it, pcm) }
            val finalsBeforeEnd = finals.size
            if (socket?.sendText(LiveSttWire.activityEnd().toString()) != true) refused("finish_network")
            dead?.let { return failed(it, pcm) }
            endSentAt = now()
            var completedUnanswered = false
            while (true) {
                val m = receiveWithin(deadline - now())
                if (m == null) {
                    val token = when {
                        interim.isNotBlank() && finals.isEmpty() -> "no_final_after_interim"
                        completedUnanswered -> "no_final_after_end"
                        else -> "final_timeout"
                    }
                    return fallBack(token, pcm)
                }
                val complete = read(m, beforeEnd = false)
                dead?.let { return failed(it, pcm) }
                if (complete) {
                    if (finals.size > finalsBeforeEnd) break
                    // No words were ever heard: noise. The batch path now, not at the deadline.
                    if (!interimSeen) return fallBack(NO_WORDS_HEARD, pcm)
                    completedUnanswered = true
                }
            }
            // The batch path's own clean-up ("<none>", outer quotes). Segments joined as the engine joins
            // them (`live_stt.py`: no separator, so a word split across two stays whole), runs of
            // whitespace then made one space.
            val text = CloudSpeechWire.cleanTranscript(finals.joinToString("").replace(SPACES, " "))
            if (text.isEmpty()) return fallBack(EMPTY_FINAL, pcm)
            // The stream takes no "never guess" instruction: words its voice cannot carry are heard again.
            if (SttGuard.wantsSecondOpinion(text, voiced)) return fallBack(SECOND_OPINION, pcm)
            val at = now()
            finalAt = at
            closeSocket()
            val counts = folded()
            usage(
                CallUsage.of(
                    CallUsage.STT,
                    LiveSttWire.MODEL,
                    counts,
                    sentBytes / BYTES_PER_MS,
                    chars = heardChars(),
                    defaultIn = AUDIO,
                ),
            )
            reported = true
            // Metered only on a final: metering marks the key healthy, which a refusal must not.
            meter(LiveSttWire.MODEL, counts)
            // Kept, but slower than the whole clip would usually have been: a fault for the breaker.
            if (at - endAt() > promptFinalMs) reason = SLOW_FINAL
            return SttResult.Text(text, null, audioMs, at - endAt(), voiced)
        }

        /** The phone ended the turn before `setupComplete`: wait for it, within the final deadline. */
        private suspend fun awaitSetup(deadline: Long) {
            while (!setupDone && dead == null) {
                val m = receiveWithin(minOf(deadline, (openAt ?: 0L) + setupTimeoutMs) - now())
                if (m == null) fail(SETUP_TIMEOUT) else read(m, beforeEnd = false)
            }
        }

        /** Everything already in the inbox, read before the end signal goes out (a completion here ends nothing). */
        private fun drain() {
            while (dead == null) {
                val m = inbox.tryReceive().getOrNull() ?: return
                read(m, beforeEnd = false)
            }
        }

        private suspend fun failed(token: String, pcm: ByteArray): SttResult {
            if (token != BLOCKED) return fallBack(token, pcm)
            // The service refused to transcribe: the batch path's own refusal, never a retry.
            reason = BLOCKED
            closeSocket()
            report(failed = false)
            finalAt = now()
            return SttResult.Failed(BLOCKED)
        }

        /** The stream is closed and declared failed; only now does the batch path run, on the held audio. */
        private suspend fun fallBack(token: String, pcm: ByteArray): SttResult {
            reason = token
            fellBack = true
            closeSocket()
            report(failed = token !in ANSWERED)
            // The breaker hears of the fault before the batch call, so an overlapping utterance does not pay it.
            settle()
            val started = now()
            val r = batch.transcribe(pcm)
            batchMs = now() - started
            finalAt = now()
            return r
        }

        /**
         * The socket refused a send: it closed. A close or error already in the inbox names the fault
         * (an auth refusal must trip the breaker, not count as a network blip); else [token].
         */
        private fun refused(token: String) {
            val before = socketNo
            drain()
            if (socketNo == before) fail(token)
        }

        private fun fail(token: String) {
            if (dead == null && retryPlain(token)) return
            if (dead == null) dead = token
            // A refusal turns streaming off where the stream dies, whatever the utterance does next.
            if (token in FATAL) settle()
            closeSocket()
        }

        /**
         * A socket that closed, as a token ([LiveSttWire.closeToken]), before `setupComplete` as after:
         * only auth and a bad request refuse ([FATAL]); a busy service, a server's own close or no
         * answer at all ([SOCKET_CLOSED]) only counts.
         */
        private fun closedToken(code: Int): String = LiveSttWire.closeToken(code) ?: SOCKET_CLOSED

        /**
         * Closes the socket. One whose setup never completed is cancelled instead: an upgrade that never
         * answered has no close handshake to wait for, and its call would hang on with no read timeout.
         */
        private fun closeSocket() {
            val s = socket ?: return
            socket = null
            runCatching { if (setupDone) s.close(NORMAL_CLOSE, "") else s.cancel() }
        }

        /** This utterance's outcome, once, for the process's breaker; nothing when no socket opened. */
        private fun settle() {
            if (settled || streamKey == null) return
            settled = true
            // A turn too short or all quiet never waited on the stream: its dead socket says nothing either.
            val token = if (reason == TOO_SHORT || reason == QUIET) reason else dead ?: reason
            val off = breaker.settle(token, now()) ?: return
            log("stt_stream_off reason=${off.reason} off_s=${off.forMs / MS_PER_S}")
        }

        /** The folded usage as `usageMetadata` keys ([CascadeSession.meter] reads these two), or null. */
        private fun folded(): JSONObject? {
            val (prompt, out, mode) = LiveSttWire.usageTotal(usages)
            if (mode == "none") return null
            return JSONObject().put("promptTokenCount", prompt).put("candidatesTokenCount", out)
        }

        /** The final text's length: with no usage from the service, `voice_cost.py` prices output from it. */
        private fun heardChars(): Int = finals.sumOf { it.length }

        /** The stream's own counts once, when audio went out and no final made it the turn's transcript. */
        private fun report(failed: Boolean) {
            if (reported || sentBytes == 0L) return
            reported = true
            usage(
                CallUsage.of(
                    CallUsage.STT,
                    LiveSttWire.MODEL,
                    folded(),
                    sentBytes / BYTES_PER_MS,
                    chars = heardChars(),
                    discarded = true,
                    defaultIn = AUDIO,
                ).copy(failed = failed),
            )
        }

        /** Which setup the service took: with the vocabulary, without it, or none. */
        private fun setupKind(): String = when {
            !setupDone -> "na"
            plain -> "plain"
            else -> "vocabulary"
        }

        private fun writeLine() {
            if (written) return
            written = true
            val ref = endAt().takeIf { it > 0L } ?: now()
            fun at(t: Long?) = t?.let { (it - ref).toString() } ?: "na"
            val heldBytes = held.size()
            val span = firstSentAt?.let { f -> lastSentAt?.let { (it - f).toString() } } ?: "na"
            val pct = if (heldBytes > 0) (sentBeforeEnd * PERCENT / heldBytes).toString() else "na"
            log(
                "stt_stream id=$id open_ms=${at(openAt)} setup_ms=${at(setupAt)} first_sent_ms=${at(firstSentAt)} " +
                    "last_sent_ms=${at(lastSentAt)} end_sent_ms=${at(endSentAt)} final_ms=${at(finalAt)} " +
                    "span_ms=$span audio_ms=${heldBytes / BYTES_PER_MS} sent_before_end_pct=$pct " +
                    "finals=${finals.size} interim=${if (interimSeen) 1 else 0} " +
                    "usage=${LiveSttWire.usageTotal(usages).third} fallback=${if (fellBack) 1 else 0} " +
                    "reason=${reason ?: "-"} batch_ms=${batchMs ?: "na"} setup=${setupKind()} noise=${breaker.noise()}",
            )
        }
    }

    companion object {
        /** The transcriber's prompt is his audio: a usage with no breakdown counts it as such. */
        private const val AUDIO = "AUDIO"
        private const val BYTES_PER_MS = 32
        private const val PERCENT = 100
        private const val NORMAL_CLOSE = 1000
        private const val MS_PER_S = 1000
        private val SPACES = Regex("\\s+")

        const val BLOCKED = "blocked"
        const val SOCKET_CLOSED = LiveSttWire.SOCKET_CLOSED
        const val SETUP_TIMEOUT = "setup_timeout"
        const val QUIET = "quiet"
        const val TOO_SHORT = "too_short"
        const val STREAM_OFF = "stream_off"
        const val NO_WORDS_HEARD = "no_words_heard"
        const val EMPTY_FINAL = "empty_final"
        const val SECOND_OPINION = "second_opinion"
        const val SLOW_FINAL = "slow_final"
        const val CANCELLED = "cancelled"
        const val TIMEOUT = "timeout"
        private const val EXCEPTION = "exception"

        /** The end-of-turn marker on the audio channel, compared by identity. */
        private val END = ByteArray(0)

        /** The refusal a setup with `customVocabulary` on it may have earned: tried again once without it. */
        private val PLAIN_RETRY = setOf("server_error_bad_request")

        /** Fallbacks after the service did answer (or the phone chose not to wait): not a failed call. */
        private val ANSWERED = setOf(QUIET, NO_WORDS_HEARD, EMPTY_FINAL, SECOND_OPINION)
    }
}

/**
 * The streaming transcriber's running guess of his words ([StreamingGeminiStt.Utterance.guess]) and
 * when it last changed, by the wall clock. **Never a transcript:** a speculative answer may start on
 * it and is kept only when the final says the same words; the early end of a turn may lean on it.
 */
internal data class StreamGuess(val text: String, val atMs: Long) {
    companion object {
        private val SPACES = Regex("\\s+")

        /**
         * The finals heard before the end (appended segments), then the interim (the words not yet
         * final). The service's guide does not say whether an interim repeats the finals before it, so
         * an interim that already starts with them stands alone, and either way no word is counted twice.
         */
        fun of(finals: List<String>, interim: String): String {
            val done = finals.joinToString("")
            val joined = when {
                done.isBlank() -> interim
                SpeculationRules.sameWordsPrefix(done, interim) -> interim
                else -> done + interim
            }
            return SPACES.replace(joined, " ").trim()
        }
    }
}
