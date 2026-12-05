package com.kevin.legion.service.cascade

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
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
 * closed and declared failed does the batch request start. Never both at once.
 *
 * Interim text is never a transcript: it lives in the utterance's actor only, to notice a session that
 * disagrees with itself. The key goes in the `x-goog-api-key` header; no log line carries the key, the
 * URL or an upstream message, only the tokens of [LiveSttWire.category].
 *
 * One `stt_stream` line per utterance ([line]); `tools/stt_stream_check.py` reads it.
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
    private val now: () -> Long = System::currentTimeMillis,
    private val setupTimeoutMs: Long = LiveSttWire.SETUP_TIMEOUT_MS,
    private val finalTimeoutMs: Long = LiveSttWire.FINAL_TIMEOUT_MS,
    private val capBytes: Int = TurnUtterance.KEEP_CAP_BYTES,
) : SpeechToText {
    override val endsTurns = false
    private val ids = AtomicInteger(-1)

    /** Why streaming is off for the rest of this conversation, or null while it is on ([breakerAfter]). */
    @Volatile private var off: String? = null
    private val socketFailsInARow = AtomicInteger(0)

    override fun begin(onServiceEnd: () -> Unit): SttUtterance {
        val k = runCatching(key).getOrDefault("")
        return Utterance(ids.addAndGet(2), k.takeIf { off == null && it.isNotBlank() })
    }

    inner class Utterance internal constructor(
        override val id: Int,
        private val streamKey: String?,
    ) : SttUtterance {
        /** This utterance goes over a socket: false once the breaker is open, or with no key. */
        val streaming: Boolean = streamKey != null
        private val audioCh = Channel<ByteArray>(Channel.UNLIMITED)
        private val inbox = Channel<LiveSttWire.Msg>(Channel.UNLIMITED)
        private val result = CompletableDeferred<SttResult>()
        private val ended = AtomicBoolean(false)
        @Volatile private var endAt = 0L

        private val job: Job = scope.launch {
            val actor = Actor(id, streamKey, audioCh, inbox) { endAt }
            try {
                val r = try {
                    actor.run()
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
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
            ended.set(true)
            result.complete(SttResult.Failed("cancelled"))
            job.cancel()
        }

        override suspend fun result(timeoutMs: Long): SttResult {
            withTimeoutOrNull(timeoutMs) { result.await() }?.let { return it }
            result.complete(SttResult.Failed("timeout"))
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
        private val inbox: Channel<LiveSttWire.Msg>,
        private val endAt: () -> Long,
    ) {
        private val held = ByteArrayOutputStream()
        private var socket: WireSocket? = null
        private var setupDone = false

        /** The stream failed (a token); the audio is still held, for the batch path at the end. */
        private var dead: String? = null
        private var sentBytes = 0L
        private var sentBeforeEnd = 0L
        private val finals = mutableListOf<String>()
        private var interim = ""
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
        private var written = false

        suspend fun run(): SttResult {
            streamKey?.let { open(it) }
            collectUntilEnd()
            return finish().also { writeLine() }
        }

        /** The job ended before [run] did (a cancel, a timeout, the backend closed): close and account. */
        fun abandon() {
            closeSocket()
            if (written) return
            reason = reason ?: "cancelled"
            report(failed = false)
            writeLine()
        }

        private fun open(k: String) {
            openAt = now()
            val s = try {
                connector.connect(LiveSttWire.URL, listOf(KEY_HEADER to k), Listener(inbox))
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                dead = if (e is IOException) "open_network" else "open_error"
                return
            }
            socket = s
            if (!s.sendText(LiveSttWire.setup().toString())) fail("open_network")
        }

        /** Holds and sends audio as it comes, and reads the socket, until the phone's end of turn. */
        private suspend fun collectUntilEnd() {
            while (true) {
                val live = socket != null && dead == null
                val waitingSetup = live && !setupDone
                val left = if (waitingSetup) (openAt ?: 0L) + setupTimeoutMs - now() else Long.MAX_VALUE
                if (left <= 0) {
                    fail("setup_timeout")
                    continue
                }
                val atEnd = if (waitingSetup) withTimeoutOrNull(left) { next(live) } else next(live)
                when (atEnd) {
                    true -> return
                    null -> fail("setup_timeout")
                    false -> Unit
                }
            }
        }

        /** One chunk or one server message, whichever comes first; true at the end-of-turn marker. */
        private suspend fun next(live: Boolean): Boolean = select {
            audioCh.onReceive { chunk -> if (chunk === END) true else take(chunk).let { false } }
            if (live) inbox.onReceive { m -> read(m, beforeEnd = true).let { false } }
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
                    fail(if (beforeEnd) "feed_network" else "finish_network")
                    return
                }
                at += n
                sentBytes += n
                if (beforeEnd) sentBeforeEnd += n
                val t = now()
                if (firstSentAt == null) firstSentAt = t
                lastSentAt = t
            }
        }

        /** Takes in one server message; true when it is a completion. */
        private fun read(m: LiveSttWire.Msg, beforeEnd: Boolean): Boolean {
            when (m) {
                LiveSttWire.Msg.SetupComplete -> if (!setupDone) {
                    setupDone = true
                    setupAt = now()
                    // Manual activity mode: the speech opens before any audio; then what was held.
                    if (socket?.sendText(LiveSttWire.activityStart().toString()) != true) {
                        fail(if (beforeEnd) "feed_network" else "finish_network")
                    } else {
                        send(held.toByteArray(), beforeEnd)
                    }
                }
                is LiveSttWire.Msg.Error -> fail(m.token)
                LiveSttWire.Msg.Blocked -> fail(BLOCKED)
                is LiveSttWire.Msg.Content -> {
                    m.usage?.let { usages.add(it) }
                    m.interim?.let {
                        interim = it
                        interimSeen = true
                    }
                    m.final?.let { finals.add(it) }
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
                reason = "too_short"
                closeSocket()
                report(failed = false)
                finalAt = now()
                return SttResult.Text("", null, audioMs, 0, voiced)
            }
            if (streamKey == null) return fallBack("stream_off", pcm)
            // All quiet: no sure 2.5 s wait for nothing; the batch path's own rule decides.
            if (voiced == 0L) return fallBack("quiet", pcm)
            val deadline = endAt() + finalTimeoutMs
            if (!setupDone) awaitSetup(deadline)
            drain()
            dead?.let { return failed(it, pcm) }
            val finalsBeforeEnd = finals.size
            if (socket?.sendText(LiveSttWire.activityEnd().toString()) != true) fail("finish_network")
            dead?.let { return failed(it, pcm) }
            endSentAt = now()
            var completedUnanswered = false
            while (true) {
                val left = deadline - now()
                val m = if (left > 0) withTimeoutOrNull(left) { inbox.receive() } else null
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
                    if (!interimSeen) return fallBack("no_words_heard", pcm)
                    completedUnanswered = true
                }
            }
            val text = finals.joinToString("").trim()
            if (text.isEmpty()) return fallBack("no_final_after_interim", pcm)
            val at = now()
            finalAt = at
            closeSocket()
            val counts = folded()
            usage(CallUsage.of(CallUsage.STT, LiveSttWire.MODEL, counts, sentBytes / BYTES_PER_MS, defaultIn = AUDIO))
            reported = true
            // Metered only on a final: metering marks the key healthy, which a refusal must not.
            meter(LiveSttWire.MODEL, counts)
            socketFailsInARow.set(0)
            return SttResult.Text(text, null, audioMs, at - endAt(), voiced)
        }

        /** The phone ended the turn before `setupComplete`: wait for it, within the final deadline. */
        private suspend fun awaitSetup(deadline: Long) {
            while (!setupDone && dead == null) {
                val left = minOf(deadline, (openAt ?: 0L) + setupTimeoutMs) - now()
                val m = if (left > 0) withTimeoutOrNull(left) { inbox.receive() } else null
                if (m == null) fail("setup_timeout") else read(m, beforeEnd = false)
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
            report(failed = token !in CHOSEN)
            if (streamKey != null) breakerAfter(token)
            val started = now()
            val r = batch.transcribe(pcm)
            batchMs = now() - started
            finalAt = now()
            return r
        }

        private fun fail(token: String) {
            if (dead == null) dead = token
            closeSocket()
        }

        private fun closeSocket() {
            val s = socket ?: return
            socket = null
            runCatching { s.close(NORMAL_CLOSE, "") }
        }

        /** The folded usage as `usageMetadata` keys ([CascadeSession.meter] reads these two), or null. */
        private fun folded(): JSONObject? {
            val (prompt, out, mode) = LiveSttWire.usageTotal(usages)
            if (mode == "none") return null
            return JSONObject().put("promptTokenCount", prompt).put("candidatesTokenCount", out)
        }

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
                    discarded = true,
                    defaultIn = AUDIO,
                ).copy(failed = failed),
            )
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
                    "reason=${reason ?: "-"} batch_ms=${batchMs ?: "na"}",
            )
        }
    }

    /**
     * After a fallback: a refusal that would come again (auth, quota, a bad request) turns streaming off
     * for the conversation at once; three socket failures in a row do too. Logged once.
     */
    private fun breakerAfter(token: String) {
        val socketFault = SOCKET_FAULTS.any { token.startsWith(it) }
        when {
            token in FATAL -> trip(token)
            socketFault -> if (socketFailsInARow.incrementAndGet() >= FAILS_IN_A_ROW) trip(token)
            else -> socketFailsInARow.set(0)
        }
    }

    private fun trip(token: String) {
        if (off != null) return
        off = token
        log("stt_stream_off reason=$token")
    }

    /** The socket's callbacks only post: every message, and a close as an error token. */
    private class Listener(private val inbox: SendChannel<LiveSttWire.Msg>) : WireListener {
        override fun onText(text: String) {
            LiveSttWire.parse(text)?.let { inbox.trySend(it) }
        }

        // The Live API may send its JSON in binary frames.
        override fun onBinary(bytes: ByteArray) = onText(String(bytes, Charsets.UTF_8))

        override fun onClosed(code: Int, reason: String) {
            inbox.trySend(LiveSttWire.Msg.Error(closedToken(code)))
        }
    }

    companion object {
        private const val KEY_HEADER = "x-goog-api-key"

        /** The transcriber's prompt is his audio: a usage with no breakdown counts it as such. */
        private const val AUDIO = "AUDIO"
        private const val BYTES_PER_MS = 32
        private const val PERCENT = 100
        private const val NORMAL_CLOSE = 1000
        private const val FAILS_IN_A_ROW = 3
        private const val HTTP_MIN = 400
        private const val HTTP_MAX = 599
        const val BLOCKED = "blocked"
        const val SOCKET_CLOSED = "socket_closed"

        /** The end-of-turn marker on the audio channel, compared by identity. */
        private val END = ByteArray(0)

        /** Refusals that would only come again: streaming is off for the conversation after one. */
        private val FATAL = setOf("server_error_auth", "server_error_quota", "server_error_bad_request")
        private val SOCKET_FAULTS = listOf("open_", "setup_", "feed_", "finish_", SOCKET_CLOSED)

        /** Fallbacks the phone chose (the audio was not worth a stream answer), not a stream failure. */
        private val CHOSEN = setOf("quiet", "no_words_heard")

        /** A socket that closed: an HTTP refusal of the upgrade as its category, anything else [SOCKET_CLOSED]. */
        fun closedToken(code: Int): String =
            if (code in HTTP_MIN..HTTP_MAX) "server_error_${LiveSttWire.category(code.toString())}" else SOCKET_CLOSED
    }
}
