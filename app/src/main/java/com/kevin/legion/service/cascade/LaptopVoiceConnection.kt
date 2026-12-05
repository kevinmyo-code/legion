package com.kevin.legion.service.cascade

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One WebSocket, as the protocol needs it. [OkHttpWire] in production, an in-memory fake in tests. */
interface WireSocket {
    fun sendText(text: String): Boolean
    fun sendBinary(bytes: ByteArray): Boolean
    fun close(code: Int, reason: String)

    /** Drops the connection at once, with no close handshake: for an upgrade that never answered. */
    fun cancel() = close(LaptopVoiceConnection.NORMAL_CLOSE, "")
}

interface WireListener {
    fun onText(text: String)
    fun onBinary(bytes: ByteArray)

    /** The socket is gone, cleanly ([code] 1000/1001) or not. Called at most once. */
    fun onClosed(code: Int, reason: String)
}

fun interface WireConnector {
    fun connect(url: String, headers: List<Pair<String, String>>, listener: WireListener): WireSocket
}

/**
 * The phone side of the laptop voice service's wire contract, protocol 1: one WebSocket per
 * conversation, JSON control frames, binary audio frames with an 8-byte header.
 *
 * Implements both [SpeechToText] and [TextToSpeech]. STT ids are odd and TTS ids even, so an
 * `error` frame naming an id is never ambiguous (the contract keeps the two id spaces separate
 * and lets the phone choose them).
 *
 * Every wait here is bounded and never throws: a dropped socket completes every pending utterance
 * and clip with a `dropped` failure at once, so the session above can hand the conversation to
 * Live instead of waiting out a timeout. [onDrop] fires once, with the reason.
 */
@Suppress("LongParameterList") // the wire, its config and its fakes' seams (scope, ping, kept lines)
class LaptopVoiceConnection(
    private val connector: WireConnector,
    private val config: LaptopVoiceConfig,
    private val clientName: String,
    private val scope: CoroutineScope,
    private val voice: String? = null,
    private val pingEveryMs: Long = PING_EVERY_MS,
    private val onDrop: (String) -> Unit = {},
    /**
     * Scripted lines (the opening acknowledgements, the tool filler) whose audio is kept once spoken,
     * per laptop voice, in memory and on disk ([KeptLineAudio]): the next time, even after an app
     * restart, it plays at once with no request.
     */
    private val keepLines: Set<String> = ScriptedLines.KEEP,
    private val kept: MutableMap<String, ByteArray> = KEPT,
) : SpeechToText, TextToSpeech {

    sealed interface OpenResult {
        data object Ready : OpenResult
        data class Failed(val reason: String) : OpenResult
    }

    @Volatile private var socket: WireSocket? = null
    private val ready = CompletableDeferred<OpenResult>()
    private val dropped = AtomicBoolean(false)
    @Volatile private var dropReason: String? = null
    private val nextStt = AtomicInteger(-1)
    private val nextTts = AtomicInteger(0)
    private val utterances = ConcurrentHashMap<Int, Utterance>()
    private val clips = ConcurrentHashMap<Int, Clip>()
    private var pinger: Job? = null

    @Volatile override var sampleRate: Int = DEFAULT_TTS_RATE
        private set

    /**
     * From `ready.tts.text_streaming` or `ready.capabilities.text_streaming` (contract 4a). False
     * until `ready`, and false again if the
     * service refuses a stream (`bad_request` on `tts.stream.*`), so the caller falls back to
     * [speak] per sentence.
     */
    @Volatile override var streamsText: Boolean = false
        private set

    /**
     * The service decides end of turn itself (contract 4b): `ready.stt.end_of_turn` or
     * `ready.capabilities.end_of_turn`. Its end arrives as an unasked-for `stt.final` with
     * `reason: "end_of_turn"`; the phone may still force one with `stt.end` (its silence cap).
     */
    @Volatile override var endsTurns: Boolean = false
        private set

    val isDropped: Boolean get() = dropped.get()

    /** The service's voice model and voice, from `ready` (kept lines are per voice). */
    @Volatile private var voiceKey: String = ""

    /** The tones the service can voice for this conversation ([Mood.offered]), from `ready`; none until then. */
    @Volatile override var moods: Set<Mood> = emptySet()
        private set

    private fun keyOf(text: String) = "laptop|$voiceKey|$sampleRate|$text"

    /**
     * The service sends `stt.maybe_end` (contract 4b, 2026-11-15): `ready.capabilities.maybe_end`.
     * False on an older service, which never sends one.
     */
    @Volatile var sendsMaybeEnd: Boolean = false
        private set

    /**
     * Early signals for a speculative answer, on the socket's thread: `stt.maybe_end` ([id], the text
     * so far, whether the service has already decided the turn is over and is flushing) and
     * `stt.partial` ([id], the running transcript). Nothing is final until `stt.final`.
     */
    @Volatile var onMaybeEnd: ((id: Int, text: String, atEndOfTurn: Boolean) -> Unit)? = null
    @Volatile var onPartial: ((id: Int, text: String) -> Unit)? = null

    /** Connects, says hello and waits for `ready`. Never throws. */
    @Suppress("ReturnCount") // one worded failure per open step
    suspend fun open(timeoutMs: Long): OpenResult {
        val s = try {
            connector.connect(config.conversationUrl, config.requestHeaders(), listener)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            return OpenResult.Failed("connect_${e.javaClass.simpleName}")
        }
        socket = s
        val hello = JSONObject().put("type", "hello").put("protocol", PROTOCOL).put("client", clientName)
            .put("lang", "auto")
        voice?.let { hello.put("voice", it) }
        if (!s.sendText(hello.toString())) return fail("hello_not_sent")
        val result = withTimeoutOrNull(timeoutMs) { ready.await() } ?: return fail("ready_timeout")
        if (result is OpenResult.Failed) {
            close(result.reason)
            return result
        }
        if (!dropped.get()) {
            pinger = scope.launch {
                var t = 0
                while (isActive && !dropped.get()) {
                    delay(pingEveryMs)
                    send(JSONObject().put("type", "ping").put("t", ++t))
                }
            }
        }
        return result
    }

    private fun fail(reason: String): OpenResult {
        close(reason)
        return OpenResult.Failed(reason)
    }

    /** Says bye and closes. Idempotent. Pending waits complete as `closed`. */
    fun close(reason: String = "bye") {
        pinger?.cancel()
        val s = socket
        if (s != null && !dropped.get()) {
            runCatching { s.sendText(JSONObject().put("type", "bye").toString()) }
            runCatching { s.close(NORMAL_CLOSE, reason.take(MAX_CLOSE_REASON)) }
        }
        markDropped("closed")
    }

    // --- SpeechToText --------------------------------------------------------------------------

    /** The utterance the service is working on (contract: one live STT utterance at a time). */
    @Volatile private var liveStt: Utterance? = null

    override fun begin(onServiceEnd: () -> Unit): SttUtterance {
        val id = nextStt.addAndGet(2)
        val u = Utterance(id, onServiceEnd)
        utterances[id] = u
        if (dropped.get()) {
            u.result.complete(SttResult.Failed(dropReason ?: "dropped"))
            return u
        }
        val previous = liveStt
        liveStt = u
        if (previous != null && !previous.result.isCompleted) {
            // He spoke again while the last turn's final is still coming: a second stt.start
            // would be refused (bad_request), so this one waits, its audio held, and goes the
            // moment the last one is done. Nothing he says is dropped.
            u.deferred = true
            previous.result.invokeOnCompletion { u.startNow() }
        } else {
            u.startNow()
        }
        return u
    }

    private inner class Utterance(override val id: Int, val onServiceEnd: () -> Unit) : SttUtterance {
        val result = CompletableDeferred<SttResult>()

        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        override fun finalText(): String? =
            (result.takeIf { it.isCompleted }?.getCompleted() as? SttResult.Text)?.text
        val ended = AtomicBoolean(false)
        @Volatile var deferred = false
        private val held = ArrayList<ByteArray>()
        private var started = false

        /** Sends `stt.start`, then any audio and the end held while it waited. */
        fun startNow() = synchronized(this) {
            if (started || result.isCompleted) return@synchronized
            started = true
            deferred = false
            send(JSONObject().put("type", "stt.start").put("id", id))
            held.forEach { socket?.sendBinary(it) }
            held.clear()
            if (ended.get()) send(JSONObject().put("type", "stt.end").put("id", id))
        }

        override fun audio(pcm: ByteArray, offset: Int, length: Int) {
            val closed = ended.get() || result.isCompleted
            if (closed || length <= 0) return
            val even = length - (length % 2)
            if (even == 0) return
            val f = frame(KIND_MIC, id, pcm, offset, even)
            synchronized(this) {
                if (!started) held.add(f) else socket?.sendBinary(f)
            }
        }

        override fun end() {
            if (!ended.compareAndSet(false, true) || result.isCompleted) return
            synchronized(this) {
                if (started) send(JSONObject().put("type", "stt.end").put("id", id))
            }
        }

        override fun cancel() {
            ended.set(true)
            val wasStarted = synchronized(this) { started }
            if (!result.isCompleted && wasStarted) send(JSONObject().put("type", "stt.cancel").put("id", id))
            result.complete(SttResult.Failed("cancelled"))
            utterances.remove(id)
        }

        override suspend fun result(timeoutMs: Long): SttResult {
            val r = withTimeoutOrNull(timeoutMs) { result.await() }
            if (r == null) {
                // Give up on it on both sides, so the next utterance is not held behind it.
                send(JSONObject().put("type", "stt.cancel").put("id", id))
                result.complete(SttResult.Failed("timeout"))
            }
            utterances.remove(id)
            return r ?: SttResult.Failed("timeout")
        }
    }

    // --- TextToSpeech --------------------------------------------------------------------------

    /**
     * True only when [text]'s audio is already kept on the phone for this voice (2026-11-20): the
     * laptop's first audio takes 0.7 to 1.5 s, so a backchannel or wait line asked for live never
     * made its 300 ms window, was cancelled, and so was never kept, on every turn.
     */
    override fun inHand(text: String): Boolean = text in keepLines && kept[keyOf(text)] != null

    /**
     * Queues the [lines] not yet kept for this voice and fetches them one at a time, only while no
     * real speech is open ([scheduleWarm]); the number queued. A render lands in the kept lines and
     * its audio is never played.
     */
    override fun warm(lines: Collection<String>): Int {
        if (dropped.get()) return 0
        val added = synchronized(warmLock) {
            val todo = lines.filter {
                it in keepLines && kept[keyOf(it)] == null && it !in warmQueue && warming?.text != it
            }.distinct()
            warmQueue.addAll(todo)
            todo.size
        }
        // Not at once: a warm is asked for as his turn ends, when the reply is about to open. After
        // the gap, a reply already speaking keeps it out ([nextWarm]).
        if (added > 0) scheduleWarm(WARM_RESUME_MS)
        return added
    }

    /**
     * Holds warming while [held] (the greeting's wait: its line is held whole before it is spoken, and
     * a warm render then would sit ahead of it on the laptop). Released, warming resumes after
     * [WARM_RESUME_MS].
     */
    override fun holdWarm(held: Boolean) {
        warmHeld = held
        if (held) yieldWarm() else scheduleWarm(WARM_RESUME_MS)
    }

    private val warmQueue = ArrayDeque<String>() // guarded by warmLock
    private val warmLock = Any()
    @Volatile private var warming: Clip? = null
    @Volatile private var warmHeld = false

    private fun realOpen(): Boolean = clips.values.any { !it.warm }

    /** The next warm render after [delayMs], if the connection is idle then: no real clip, no hold. */
    private fun scheduleWarm(delayMs: Long) {
        scope.launch {
            if (delayMs > 0) delay(delayMs)
            val clip = synchronized(warmLock) { nextWarm() } ?: return@launch
            clip.outcome()
            synchronized(warmLock) { if (warming === clip) warming = null }
            scheduleWarm(0)
        }
    }

    /** Under [warmLock]: the next line's render started, or null when nothing may start now. */
    @Suppress("ReturnCount") // one exit per reason a warm does not start
    private fun nextWarm(): Clip? {
        val idle = warming == null && !warmHeld && !dropped.get()
        if (!idle || realOpen()) return null
        while (true) {
            val text = warmQueue.removeFirstOrNull() ?: return null
            if (kept[keyOf(text)] == null) return liveClip(text, warm = true).also { warming = it }
        }
    }

    /** Real speech starts: the warm in flight goes back to the front of the queue and is cancelled. */
    private fun yieldWarm() {
        val w = synchronized(warmLock) {
            warming?.also {
                warmQueue.addFirst(it.text)
                warming = null
            }
        }
        w?.cancel()
    }

    override fun speak(text: String): SpeechClip = speak(text, Mood.NEUTRAL)

    /**
     * [text] in [mood]'s voice when the service offers it, else the conversation's. Only the
     * conversation's own voice plays a kept line, since the kept audio is that voice's.
     */
    override fun speak(text: String, mood: Mood): SpeechClip {
        val toned = toned(mood)
        val cached = if (toned == null && text in keepLines) kept[keyOf(text)] else null
        if (cached != null && !dropped.get()) {
            // Played from memory: nothing goes to the laptop, and warming carries on.
            val clip = Clip(nextTts.addAndGet(2), streamed = false)
            clip.sent.append(text)
            clip.push(cached)
            clip.finish(TtsOutcome.Done(cached.size.toLong() / TTS_BYTES_PER_MS, 0))
            return clip
        }
        return liveClip(text, warm = false, voiceId = toned)
    }

    /** The clip key for [mood], or null for the conversation's own voice. */
    private fun toned(mood: Mood): String? = mood.voice?.takeIf { mood in moods }

    /**
     * [text] asked of the laptop, in [voiceId] (null: the conversation's voice). A [warm] clip only fills
     * the kept lines; its frames are never read.
     */
    private fun liveClip(text: String, warm: Boolean, voiceId: String? = null): Clip {
        val id = nextTts.addAndGet(2)
        val clip = Clip(id, streamed = false, warm = warm)
        clip.sent.append(text)
        if (voiceId == null && text in keepLines) clip.keepAs = keyOf(text)
        clips[id] = clip
        // Real speech registers first, then pushes the warm aside (see [openStream]).
        if (!warm) yieldWarm()
        when {
            dropped.get() -> clip.finish(TtsOutcome.Failed(dropReason ?: "dropped"))
            text.isBlank() -> clip.finish(TtsOutcome.Done(0, null))
            else -> {
                val msg = JSONObject().put("type", "tts.speak").put("id", id).put("text", text.take(MAX_TTS_CHARS))
                (voiceId ?: voice)?.let { msg.put("voice", it) }
                if (!send(msg)) clip.finish(TtsOutcome.Failed("not_sent"))
            }
        }
        return clip
    }

    override fun openStream(): StreamingSpeechClip = openStream(Mood.NEUTRAL)

    override fun openStream(mood: Mood): StreamingSpeechClip {
        val id = nextTts.addAndGet(2)
        val clip = Clip(id, streamed = true)
        // Registered BEFORE the warm is yielded: cancelling the warm wakes [scheduleWarm] on another
        // thread, which asks [realOpen]. Yielding first left a window where it saw no real clip and
        // started the next warm render ahead of the reply (flaky LaptopVoiceWarmTest, 2026-12).
        clips[id] = clip
        yieldWarm()
        if (dropped.get()) {
            clip.finish(TtsOutcome.Failed(dropReason ?: "dropped"))
        } else {
            val msg = JSONObject().put("type", "tts.stream.start").put("id", id)
            (toned(mood) ?: voice)?.let { msg.put("voice", it) }
            if (!send(msg)) clip.finish(TtsOutcome.Failed("not_sent"))
        }
        return clip
    }

    private inner class Clip(
        override val id: Int,
        val streamed: Boolean,
        val warm: Boolean = false,
    ) : StreamingSpeechClip {
        override val frames = Channel<ByteArray>(Channel.UNLIMITED)
        private val outcome = CompletableDeferred<TtsOutcome>()
        val cancelled = AtomicBoolean(false)
        private val finished = AtomicBoolean(false)
        val sent = StringBuffer()

        /** Set for a scripted line: its audio is kept under this key once it has played whole. */
        @Volatile var keepAs: String? = null
        private val whole = java.io.ByteArrayOutputStream()

        override val text: String get() = sent.toString()

        override fun append(text: String) {
            val open = streamed && !finished.get() && !outcome.isCompleted
            if (!open || text.isEmpty()) return
            sent.append(text)
            send(JSONObject().put("type", "tts.stream.text").put("id", id).put("text", text))
        }

        override fun finish() {
            if (!streamed || !finished.compareAndSet(false, true) || outcome.isCompleted) return
            if (sent.isBlank()) {
                // Nothing was said into it: close it without asking for silence.
                send(JSONObject().put("type", "tts.cancel").put("id", id))
                finish(TtsOutcome.Done(0, null))
            } else {
                send(JSONObject().put("type", "tts.stream.end").put("id", id))
            }
        }

        fun push(pcm: ByteArray) {
            if (cancelled.get() || outcome.isCompleted) return
            if (keepAs != null) synchronized(whole) { whole.write(pcm) }
            if (!warm) frames.trySend(pcm)
        }

        fun finish(o: TtsOutcome) {
            val key = keepAs
            if (key != null && o is TtsOutcome.Done && !outcome.isCompleted) {
                synchronized(whole) { if (whole.size() > 0) kept[key] = whole.toByteArray() }
            }
            if (outcome.complete(o)) frames.close()
            clips.remove(id)
            // The last real clip is over: warming resumes after a gap, so it stays out of the space
            // between two clips of one reply.
            if (!warm && !realOpen()) scheduleWarm(WARM_RESUME_MS)
        }

        override fun cancel() {
            if (outcome.isCompleted) return
            cancelled.set(true)
            send(JSONObject().put("type", "tts.cancel").put("id", id))
            finish(TtsOutcome.Cancelled)
        }

        override suspend fun outcome(): TtsOutcome = outcome.await()
    }

    // --- wire ----------------------------------------------------------------------------------

    @Suppress("ReturnCount")
    private fun send(msg: JSONObject): Boolean {
        val s = socket ?: return false
        if (dropped.get()) return false
        return runCatching { s.sendText(msg.toString()) }.getOrDefault(false)
    }

    private fun markDropped(reason: String) {
        if (!dropped.compareAndSet(false, true)) return
        dropReason = reason
        pinger?.cancel()
        ready.complete(OpenResult.Failed(reason))
        utterances.values.forEach { it.result.complete(SttResult.Failed(reason)) }
        utterances.clear()
        clips.values.toList().forEach { it.finish(TtsOutcome.Failed(reason)) }
        if (reason != "closed") onDrop(reason)
    }

    private val listener = object : WireListener {
        @Suppress("ReturnCount") // one early exit per message type that names an unknown id
        override fun onText(text: String) {
            val m = runCatching { JSONObject(text) }.getOrNull() ?: return
            val id = if (m.has("id") && !m.isNull("id")) m.optInt("id") else null
            when (m.optString("type")) {
                "ready" -> {
                    val proto = m.optInt("protocol", -1)
                    if (proto != PROTOCOL) {
                        ready.complete(OpenResult.Failed("protocol_$proto"))
                        return
                    }
                    val tts = m.optJSONObject("tts")
                    // What the kept lines are keyed by: the service's voice model and voice.
                    val voiceName = voice ?: tts?.optString("default_voice").orEmpty()
                    voiceKey = "${tts?.optString("model").orEmpty()}|$voiceName"
                    val listed = tts?.optJSONArray("voices")
                    val voices = if (listed == null) emptyList() else List(listed.length(), listed::optString)
                    moods = Mood.offered(voiceName, voices)
                    tts?.optInt("sample_rate", DEFAULT_TTS_RATE)?.takeIf { it > 0 }?.let { sampleRate = it }
                    val caps = m.optJSONObject("capabilities")
                    streamsText = tts?.optBoolean("text_streaming", false) == true ||
                        caps?.optBoolean("text_streaming", false) == true
                    endsTurns = m.optJSONObject("stt")?.optBoolean("end_of_turn", false) == true ||
                        caps?.optBoolean("end_of_turn", false) == true
                    sendsMaybeEnd = caps?.optBoolean("maybe_end", false) == true
                    ready.complete(OpenResult.Ready)
                }
                "stt.final" -> {
                    val u = id?.let { utterances[it] } ?: return
                    val r = if (m.optBoolean("cancelled", false)) {
                        SttResult.Failed("cancelled")
                    } else {
                        SttResult.Text(
                            text = m.optString("text").trim(),
                            lang = m.optString("lang").takeIf { it.isNotBlank() && it != "null" },
                            audioMs = m.optLong("audio_ms", -1L).takeIf { it >= 0 },
                            decodeMs = m.optLong("decode_ms", -1L).takeIf { it >= 0 },
                        )
                    }
                    // The service ended the turn itself (contract 4b): the id is closed, so the
                    // phone sends nothing more for it, and the session is told.
                    val byService = m.optString("reason") == REASON_END_OF_TURN && u.ended.compareAndSet(false, true)
                    u.result.complete(r)
                    if (byService) u.onServiceEnd()
                }
                "tts.done" -> {
                    val c = id?.let { clips[it] } ?: return
                    c.finish(
                        if (m.optBoolean("cancelled", false)) {
                            TtsOutcome.Cancelled
                        } else {
                            TtsOutcome.Done(
                                m.optLong("audio_ms", -1L).takeIf { it >= 0 },
                                m.optLong("first_audio_ms", -1L).takeIf { it >= 0 },
                            )
                        },
                    )
                }
                "error" -> onError(id, m.optString("code").ifBlank { "internal" })
                "stt.maybe_end", "stt.partial" -> onEarlySignal(m, id)
                else -> Unit // pong, stt.pause, and anything a later protocol adds
            }
        }

        override fun onBinary(bytes: ByteArray) {
            if (bytes.size < HEADER_BYTES || bytes[0] != KIND_TTS) return
            val id = readId(bytes)
            val clip = clips[id] ?: return // cancelled or finished: late frames are dropped
            clip.push(bytes.copyOfRange(HEADER_BYTES, bytes.size))
        }

        override fun onClosed(code: Int, reason: String) {
            markDropped(if (code == BUSY_CLOSE) "busy" else "dropped_$code")
        }
    }

    /** `stt.maybe_end` / `stt.partial` for an utterance still open: to the session's early hooks. */
    private fun onEarlySignal(m: JSONObject, id: Int?) {
        if (id == null || !utterances.containsKey(id)) return
        val text = m.optString("text").trim()
        if (m.optString("type") == "stt.partial") {
            onPartial?.invoke(id, text)
        } else {
            onMaybeEnd?.invoke(id, text, m.optBoolean("end_of_turn", false))
        }
    }

    private fun onError(id: Int?, code: String) {
        if (id == null) {
            if (code == "protocol") {
                ready.complete(OpenResult.Failed("protocol"))
                markDropped("protocol")
            }
            return
        }
        // Over 30 s of audio: the service decodes the first 30 s and still sends the final.
        if (code == "too_long") return
        if (id % 2 != 0) {
            utterances[id]?.result?.complete(SttResult.Failed(code))
        } else {
            val clip = clips[id]
            // A service whose voice cannot take streamed text refuses tts.stream.* (contract 4a):
            // stop offering it for the rest of this connection.
            if (clip != null && clip.streamed && code == "bad_request") streamsText = false
            clip?.finish(TtsOutcome.Failed(code))
        }
    }

    companion object {
        const val PROTOCOL = 1

        /** 24 kHz PCM16 mono. */
        private const val TTS_BYTES_PER_MS = 48

        /** The scripted lines' audio: in memory, and on disk across app starts ([KeptLineAudio]). */
        private val KEPT: MutableMap<String, ByteArray> get() = KeptLineAudio.SHARED
        const val DEFAULT_TTS_RATE = 24_000
        const val HEADER_BYTES = 8
        const val KIND_MIC: Byte = 0x01
        const val KIND_TTS: Byte = 0x02
        const val MAX_TTS_CHARS = 1_000

        /** `stt.final.reason` when the service, not the phone, ended the turn. */
        const val REASON_END_OF_TURN = "end_of_turn"
        const val NORMAL_CLOSE = 1000
        const val BUSY_CLOSE = 1013

        /** After the last real clip, how long warming waits before its next render. */
        const val WARM_RESUME_MS = 1_500L

        /** Under the service's 120 s idle close, with room for a slow network. */
        const val PING_EVERY_MS = 30_000L
        private const val MAX_CLOSE_REASON = 60
        private const val BYTE_MASK = 0xff

        /** `[kind, 0, 0, 0, id LE uint32, pcm...]`. */
        @Suppress("MagicNumber") // the contract's byte layout, spelled out
        fun frame(kind: Byte, id: Int, pcm: ByteArray, offset: Int = 0, length: Int = pcm.size): ByteArray {
            val out = ByteArray(HEADER_BYTES + length)
            out[0] = kind
            out[4] = (id and BYTE_MASK).toByte()
            out[5] = ((id shr 8) and BYTE_MASK).toByte()
            out[6] = ((id shr 16) and BYTE_MASK).toByte()
            out[7] = ((id shr 24) and BYTE_MASK).toByte()
            System.arraycopy(pcm, offset, out, HEADER_BYTES, length)
            return out
        }

        @Suppress("MagicNumber") // the contract's byte layout, spelled out
        fun readId(bytes: ByteArray): Int =
            (bytes[4].toInt() and BYTE_MASK) or
                ((bytes[5].toInt() and BYTE_MASK) shl 8) or
                ((bytes[6].toInt() and BYTE_MASK) shl 16) or
                ((bytes[7].toInt() and BYTE_MASK) shl 24)
    }
}
