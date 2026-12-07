package com.kevin.legion.service.cascade

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cartesia Sonic's request shape, pure and in one place (Kevin, 2026-12-07: "i wanna try cartesia's
 * free plan"). From Cartesia's API reference for `POST /tts/bytes` (docs.cartesia.ai, read
 * 2026-12-07): bearer key, `Cartesia-Version` 2026-08-14, `model_id`, `transcript`, `voice` by id, and
 * raw `pcm_s16le` at 24 kHz, the cloud voice's own rate ([CloudSpeechWire.OUTPUT_RATE]), so a clip
 * Gemini speaks instead plays through the same player unchanged. Not yet confirmed by a live call
 * from this code: this is the one file to change.
 */
internal object CartesiaWire {
    const val URL = "https://api.cartesia.ai/tts/bytes"

    /** Any answer from the host opens the connection ahead of the first clip ([CartesiaTransport.prewarm]). */
    const val ROOT = "https://api.cartesia.ai/"
    const val VERSION = "2026-08-14"

    /** Sonic's newest model on 2026-12-07; the per-reply line ([TtsFirstAudio]) names it. */
    const val MODEL = "sonic-3.6"

    /** "Archie" in Cartesia's voice library, a warm British man: Kevin's pick (2026-12-07). */
    const val VOICE = "ef191366-f52f-447a-a398-ed8c0f2943a1"
    const val RATE = CloudSpeechWire.OUTPUT_RATE

    fun body(text: String, voice: String): JSONObject = JSONObject()
        .put("model_id", MODEL)
        .put("transcript", text)
        .put("voice", JSONObject().put("id", voice))
        .put(
            "output_format",
            JSONObject().put("container", "raw").put("encoding", "pcm_s16le").put("sample_rate", RATE),
        )
        .put("language", "en")

    /**
     * True when Cartesia speaks [text]: every letter is plain English (A to Z). A clip in another
     * script, or with an accented letter (a Spanish line), is spoken by Gemini, which speaks his other
     * languages; the conversation stays on Cartesia for the next clip.
     */
    fun speaks(text: String): Boolean = text.none { it.isLetter() && it.code > ASCII_MAX }

    private const val ASCII_MAX = 0x7F

    /** A key that can go in a header: printable, no spaces. Cartesia's start `sk_car_`, not checked. */
    fun validKey(key: String): Boolean = KEY.matches(key.trim())

    /** A voice id from Cartesia's library: a UUID. Nothing else is sent. */
    fun validVoice(voice: String): Boolean = UUID.matches(voice.trim())

    private val KEY = Regex("[A-Za-z0-9_.-]{8,200}")
    private val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    /** A failure as a log token, as [CloudSpeechWire.token] for Gemini. */
    fun token(o: StreamOutcome): String = when (o) {
        is StreamOutcome.HttpError -> "http_${o.code}"
        is StreamOutcome.Network -> "network_${o.reason}"
        StreamOutcome.Ok -> "no_audio"
    }

    /** Settings' words for a failed key test ([VoiceEngineSettings.testCartesia]). */
    @Suppress("MagicNumber") // HTTP codes
    fun failedWords(token: String): String = when (token) {
        "bad_key" -> "That does not look like a Cartesia key."
        "bad_voice" -> "That does not look like a Cartesia voice id."
        "http_401", "http_403" -> "Cartesia refused the key. Check it was copied whole."
        "http_402", "http_429" ->
            "Cartesia said no to the request (${token.removePrefix("http_")}): out of credits, or too many at once."
        "http_400", "http_404", "http_422" ->
            "Cartesia refused the request (${token.removePrefix("http_")}), most likely the voice id."
        "network_first_audio_timeout" -> "Cartesia sent no audio in time."
        "no_audio" -> "Cartesia answered with no audio."
        else -> if (token.startsWith("network_")) "Could not reach Cartesia." else "Cartesia failed ($token)."
    }
}

/** One Cartesia request. A fake in a test. */
internal interface CartesiaTransport {
    /** Streams the audio of [body] to [onAudio] as it arrives. Never throws but for a cancel. */
    suspend fun stream(key: String, body: JSONObject, onAudio: (ByteArray) -> Unit): StreamOutcome

    /** Opens the connection ahead of the first clip, as [GeminiPrewarm] does for Gemini. Never throws. */
    suspend fun prewarm() = Unit
}

/** [CartesiaTransport] over OkHttp, on the cloud voice's own client and its connection pool. */
internal class OkHttpCartesia(
    private val client: OkHttpClient = OkHttpGemini.CLIENT,
    private val url: String = CartesiaWire.URL,
    private val root: String = CartesiaWire.ROOT,
) : CartesiaTransport {

    override suspend fun stream(key: String, body: JSONObject, onAudio: (ByteArray) -> Unit): StreamOutcome =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${key.trim()}")
                .header("Cartesia-Version", CartesiaWire.VERSION)
                .post(body.toString().toRequestBody(JSON))
                .build()
            val call = client.newCall(request)
            // As OkHttpGemini: a cancel of this scope cancels the call at once, not when execute() returns.
            val watcher = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        // The body is Cartesia's error JSON; it is never logged, only its code.
                        return@withContext StreamOutcome.HttpError(response.code, response.body?.string().orEmpty())
                    }
                    val source = response.body?.source() ?: return@withContext StreamOutcome.Network("empty_body")
                    val buf = ByteArray(CHUNK)
                    while (true) {
                        val n = source.read(buf)
                        if (n < 0) break
                        if (n > 0) onAudio(buf.copyOf(n))
                    }
                    StreamOutcome.Ok
                }
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                if (!coroutineContext.job.isActive) throw kotlinx.coroutines.CancellationException("cancelled")
                StreamOutcome.Network(e.javaClass.simpleName)
            } finally {
                watcher.cancel()
            }
        }

    override suspend fun prewarm() {
        withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(Request.Builder().url(root).head().build()).execute().close()
            }
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()

        /** 4 KB, about 85 ms of 24 kHz audio: each read hands on what has come. */
        const val CHUNK = 4_096
    }
}

/**
 * Cartesia Sonic as the cloud voice (Settings > Voice engine > Cloud voice model > Cartesia, off by
 * default; 2026-12-07, to compare its first sound with Gemini's on the phone). Gemini still hears him
 * and still answers; only the speaking changes.
 *
 * Gemini on Standard ([gemini], his Gemini voice) is the fallback, so a conversation never goes quiet
 * for Cartesia's sake:
 * - no key, or one that cannot go in a header: Gemini from the start ([gaveWay] `no_key`);
 * - a clip with no audio from Cartesia (an HTTP error, no network, nothing within [firstAudioDeadlineMs]):
 *   that same clip is spoken by Gemini, and Gemini speaks the rest of the conversation;
 * - a clip that is not plain English ([CartesiaWire.speaks]): that clip alone is Gemini's.
 *
 * Each give-way logs `tts_model_fallback` (the timing screen's "fell back" flag, [TurnMark]) and the
 * per-reply line says `fallback=model_cartesia_<why>`, so `tools/tts_first_audio_check.py` leaves those
 * replies out of the comparison. No retry on Cartesia: Gemini is the retry.
 *
 * The scripted lines ([keepLines]) are rendered by Cartesia once and kept, in memory and on disk
 * ([KeptLineAudio]), under Cartesia's own key, so an acknowledgement is never in one voice and the
 * answer in another. Every request's characters are counted ([CallUsage], `chars=`): Cartesia bills
 * one credit a character.
 */
// The TextToSpeech surface, each delegated when Gemini has taken over; the voice's own pieces come in.
@Suppress("TooManyFunctions", "LongParameterList")
internal class CartesiaTts(
    private val transport: CartesiaTransport,
    private val key: String,
    private val voice: String,
    /** Gemini on Standard: speaks when Cartesia cannot. */
    private val gemini: TextToSpeech,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val usage: (CallUsage) -> Unit = {},
    private val keepLines: Set<String> = emptySet(),
    private val kept: MutableMap<String, ByteArray> = KeptLineAudio.SHARED,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxParallel: Int = GeminiTts.MAX_PARALLEL,
    private val firstAudioDeadlineMs: Long = FIRST_AUDIO_MS,
    /** Set when Cartesia cannot be used at all (`no_key`): Gemini speaks from the first word. */
    startGaveWay: String? = null,
    /** Open the connection now; false in a test. */
    prewarm: Boolean = true,
) : TextToSpeech {
    override val sampleRate = CartesiaWire.RATE
    override val streamsText = false

    /** Cartesia reads an angle-bracket tag aloud: every tag is stripped before it is asked. */
    override val performsTags = false

    /** Each request starts its intonation afresh, as Gemini's: the sentences after the first go together. */
    override val groupsSentences = true

    private val gate = Semaphore(maxParallel)

    /** Warm-up renders go one at a time, never ahead of a reply's clip (as [GeminiTts]'s). */
    private val warmGate = Semaphore(1)
    private val warming = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val ids = AtomicInteger(1)

    /** Why Gemini speaks the rest of the conversation, or null while Cartesia does. */
    @Volatile private var gaveWay: String? = startGaveWay?.also { giveWayLog(it) }

    init {
        if (prewarm && startGaveWay == null) scope.launch { transport.prewarm() }
    }

    override val speakingModel: String get() = if (gaveWay == null) CartesiaWire.MODEL else gemini.speakingModel

    override val fallback: String
        get() {
            val why = gaveWay ?: return "none"
            val inner = gemini.fallback.takeIf { it != "none" }?.let { "+$it" }.orEmpty()
            return "model_cartesia_$why$inner"
        }

    private fun giveWay(reason: String, mark: String = "") {
        if (gaveWay != null) return
        gaveWay = reason
        giveWayLog(reason, mark)
    }

    private fun giveWayLog(reason: String, mark: String = "") =
        log("tts_model_fallback from=${CartesiaWire.MODEL} to=${gemini.speakingModel} reason=cartesia_$reason$mark")

    /** Cartesia speaks this clip: it has not given way, and the clip is plain English. */
    private fun mine(text: String): Boolean = gaveWay == null && CartesiaWire.speaks(text)

    override fun speak(text: String): SpeechClip = speakTake(text, 0)

    override fun speakTake(text: String, take: Int): SpeechClip {
        if (!mine(text)) return gemini.speakTake(text, take)
        val clip = Clip(ids.addAndGet(2), text, take)
        val cached = keptAudio(text, take)
        when {
            text.isBlank() -> clip.finish(TtsOutcome.Done(0, null))
            cached != null -> {
                clip.fromMemory = true
                clip.push(cached)
                clip.finish(TtsOutcome.Done(cached.size.toLong() / BYTES_PER_MS, 0))
            }
            else -> clip.start()
        }
        return clip
    }

    override fun inHand(text: String): Boolean = inHandTake(text, 0)

    override fun inHandTake(text: String, take: Int): Boolean =
        if (mine(text)) keptAudio(text, take) != null else gemini.inHandTake(text, take)

    override fun warm(lines: Collection<String>): Int = warmTakes(lines, 0)

    override fun warmTakes(lines: Collection<String>, take: Int): Int {
        if (gaveWay != null) return gemini.warmTakes(lines, take)
        var asked = 0
        for (text in lines.distinct()) {
            val due = text.isNotBlank() && text in keepLines && CartesiaWire.speaks(text) &&
                keptAudio(text, take) == null
            val k = keyOf(text, take)
            if (!due || !warming.add(k)) continue
            Clip(ids.addAndGet(2), text, take, warmKey = k).start()
            asked++
        }
        if (asked > 0) log("tts_warm lines=$asked model=${CartesiaWire.MODEL}")
        return asked
    }

    override fun holdWarm(held: Boolean) = gemini.holdWarm(held)

    /** Never called ([streamsText] is false): Gemini's refusal, as before. */
    override fun openStream(): StreamingSpeechClip = gemini.openStream()

    private fun keyOf(text: String, take: Int): String =
        "cartesia|${CartesiaWire.MODEL}|$voice|$sampleRate|$text" + if (take > 0) "#take$take" else ""

    private fun keptAudio(text: String, take: Int): ByteArray? =
        if (text in keepLines) kept[keyOf(text, take)] else null

    private inner class Clip(
        override val id: Int,
        override val text: String,
        private val take: Int,
        /** A warm-up render's [warming] key; null for a clip someone hears. */
        private val warmKey: String? = null,
    ) : StreamingSpeechClip {
        override val frames = Channel<ByteArray>(Channel.UNLIMITED)
        override var fromMemory = false
        private val warmUp: Boolean get() = warmKey != null
        private val warmMark: String get() = if (warmUp) " warm=1" else ""
        private val outcome = CompletableDeferred<TtsOutcome>()
        private var job: Job? = null

        /** Gemini's clip, when it took this one over; cancelled with it. */
        @Volatile private var inner: SpeechClip? = null
        private var odd: Byte? = null
        @Volatile private var bytes = 0L
        private var firstAudioMs: Long? = null
        private val whole = ByteArrayOutputStream()

        fun start() {
            job = scope.launch {
                (if (warmUp) warmGate else gate).withPermit {
                    if (outcome.isCompleted) return@withPermit
                    if (warmUp && (gaveWay != null || keptAudio(text, take) != null)) return@withPermit
                    if (gaveWay != null) return@withPermit relay()
                    settle(request(now()))
                }
            }.also { j ->
                j.invokeOnCompletion {
                    warmKey?.let { warming.remove(it) }
                    finish(TtsOutcome.Cancelled)
                }
            }
        }

        /** Cartesia's answer: done, or Gemini takes over (this clip too, when none of it played). */
        private suspend fun settle(o: StreamOutcome) {
            when {
                o == StreamOutcome.Ok && bytes > 0 -> {
                    if (text in keepLines) kept[keyOf(text, take)] = synchronized(whole) { whole.toByteArray() }
                    finish(TtsOutcome.Done(bytes / BYTES_PER_MS, firstAudioMs))
                }
                bytes > 0 -> {
                    // Part of the sentence already played: Gemini cannot pick it up mid-word.
                    giveWay(CartesiaWire.token(o), warmMark)
                    finish(TtsOutcome.Failed(CartesiaWire.token(o)))
                }
                else -> {
                    giveWay(CartesiaWire.token(o), warmMark)
                    if (warmUp) finish(TtsOutcome.Failed(CartesiaWire.token(o))) else relay()
                }
            }
        }

        /** Gemini speaks this clip; its audio and its end come through this one. */
        private suspend fun relay() {
            val g = gemini.speakTake(text, take)
            inner = g
            if (outcome.isCompleted) {
                g.cancel()
                return
            }
            fromMemory = g.fromMemory
            for (f in g.frames) push(f)
            finish(g.outcome())
        }

        /** One request, abandoned if no audio arrives within [firstAudioDeadlineMs] of its start. */
        private suspend fun request(asked: Long): StreamOutcome = coroutineScope {
            val stalled = AtomicBoolean(false)
            val call = async { requestOnce(asked) }
            val watch = launch {
                delay(firstAudioDeadlineMs)
                if (bytes == 0L) {
                    stalled.set(true)
                    call.cancel()
                }
            }
            try {
                call.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!stalled.get()) throw e
                log("tts_first_audio_timeout ms=$firstAudioDeadlineMs model=${CartesiaWire.MODEL}$warmMark")
                StreamOutcome.Network(FIRST_AUDIO_TIMEOUT)
            } finally {
                watch.cancel()
            }
        }

        private suspend fun requestOnce(asked: Long): StreamOutcome {
            fun counts(discarded: Boolean, failed: Boolean = false) = CallUsage(
                kind = CallUsage.TTS,
                model = CartesiaWire.MODEL,
                present = false,
                audioMs = bytes / BYTES_PER_MS,
                chars = text.length,
                discarded = discarded,
                failed = failed,
            )
            val o = try {
                transport.stream(key, CartesiaWire.body(text, voice)) { pcm ->
                    if (firstAudioMs == null) firstAudioMs = now() - asked
                    push(pcm)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                this@CartesiaTts.usage(counts(discarded = true))
                throw e
            }
            val ok = o == StreamOutcome.Ok && bytes > 0
            this@CartesiaTts.usage(counts(discarded = !ok, failed = o != StreamOutcome.Ok))
            if (ok) {
                log(
                    "tts_cartesia first_ms=${firstAudioMs ?: -1} audio_ms=${bytes / BYTES_PER_MS} " +
                        "chars=${text.length} model=${CartesiaWire.MODEL}$warmMark",
                )
            }
            return o
        }

        /** Whole 16-bit samples only: an odd byte waits for the next chunk. */
        fun push(chunk: ByteArray) {
            if (outcome.isCompleted) return
            var b = chunk
            odd?.let { carried ->
                b = byteArrayOf(carried) + b
                odd = null
            }
            if (b.size % 2 != 0) {
                odd = b[b.size - 1]
                b = b.copyOf(b.size - 1)
            }
            if (b.isEmpty()) return
            bytes += b.size
            if (text in keepLines) synchronized(whole) { whole.write(b) }
            frames.trySend(b)
        }

        fun finish(o: TtsOutcome) {
            if (outcome.complete(o)) frames.close()
        }

        override fun append(text: String) = Unit

        override fun finish() = Unit

        override fun cancel() {
            if (outcome.isCompleted) return
            finish(TtsOutcome.Cancelled)
            inner?.cancel()
            job?.cancel()
        }

        override suspend fun outcome(): TtsOutcome = outcome.await()
    }

    companion object {
        /** 24 kHz PCM16 mono. */
        private const val BYTES_PER_MS = 48

        /**
         * No audio from Cartesia by now: Gemini speaks the clip. Cartesia's own figure is about 0.2 s to
         * first audio; Gemini's two tries after it ([GeminiTts.FIRST_AUDIO_MS] each) still end inside the
         * reply's backstop ([CascadeTimings.CLOUD_TTS_FIRST_AUDIO_TIMEOUT_MS]).
         */
        const val FIRST_AUDIO_MS = 1_500L
        private const val FIRST_AUDIO_TIMEOUT = "first_audio_timeout"
    }
}

/** The voice the timing screen names for a turn: `cartesia` while Cartesia speaks, else the backend's own. */
internal fun timingVoice(b: SpeechBackend): String =
    if (b.tts.speakingModel == CartesiaWire.MODEL) "cartesia" else b.kind.token
