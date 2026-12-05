package com.kevin.legion.service.cascade

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * The streaming transcriber's wire ([StreamingGeminiStt]), pure: `gemini-3.5-transcribe-live` over the
 * Live API socket in manual activity mode, ported from the engine's `server/agents/voice/live_stt.py`
 * (same model, same messages, same timeouts, same error categories). The protocol is the official
 * live-transcribe guide's (aistudio.google.com/docs/live-api/live-transcribe, read 2026-12-04):
 * - `setup` names the model, asks for input transcription and turns the service's own activity
 *   detection off, so the phone's end of turn ends the speech, never a pause the service heard;
 * - `realtimeInput.activityStart` right after `setupComplete`, before any audio;
 * - `realtimeInput.audio`, 16 kHz PCM16 mono, base64, about 100 ms a message;
 * - `realtimeInput.activityEnd` on the phone's end of turn;
 * - the server answers `serverContent.interimInputTranscription` (may change, never a transcript),
 *   `serverContent.inputTranscription` (final segments, appended) and `turnComplete`.
 *
 * The key rides as `?key=` on the URL ([url]): the guide's raw-socket example does that, and it names
 * no header for the socket. `inputAudioTranscription.languageCodes` and `customVocabulary` are fields
 * of the API reference's `AudioTranscriptionConfig` (read 2026-12-04); no live call from this code
 * has yet shown the service accepts them, so a refused setup goes again once without
 * `customVocabulary`, and only a refused plain one turns streaming off ([SttStreamBreaker]).
 */
internal object LiveSttWire {
    const val MODEL = "gemini-3.5-transcribe-live"
    const val URL = "wss://generativelanguage.googleapis.com/ws/" +
        "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    /** From the socket's open to `setupComplete`. */
    const val SETUP_TIMEOUT_MS = 5_000L

    /** From `activityEnd` to the final transcript; then the batch path takes the held audio. */
    const val FINAL_TIMEOUT_MS = 2_500L

    /**
     * A final later than this is slower than the whole-clip path usually is, and after a stream
     * fault it is the whole wait ([SttStreamBreaker.shortWait]). Reasoned, not yet
     * measured on the phone: the engine's streamed turns finalised 570 to 680 ms after the end, its
     * paced spike in 307 ms or less, and the whole-clip path takes 600 to 900 ms; this is about 1.75
     * times the slowest of those streamed figures. A shorter wait only sends a slow final's audio to
     * the batch path sooner, so it never loses words.
     */
    const val PROMPT_FINAL_MS = 1_200L

    /** 100 ms of 16 kHz PCM16: one audio message. */
    const val SEND_BYTES = 3_200

    /**
     * His car and tool words ([SttGuard.DOMAIN_WORDS]) as `customVocabulary`, the shape note dropped.
     * Never names: on the batch path they came back as "speech" on noise.
     */
    val VOCABULARY: List<String> = SttGuard.DOMAIN_WORDS.split(",")
        .map { it.replace(Regex("""\s*\([^)]*\)"""), "").trim() }
        .filter { it.isNotEmpty() }

    /** The English pin, as the Live API takes it. Streaming runs only when English is his one language. */
    val LANGUAGE_CODES: List<String> = listOf("en-US")

    /** The socket's address with the household's key on it. The URL is never logged ([OkHttpWire]). */
    fun url(key: String): String = "$URL?key=${URLEncoder.encode(key, "UTF-8")}"

    fun setup(vocabulary: List<String> = VOCABULARY, languageCodes: List<String> = LANGUAGE_CODES): JSONObject {
        val transcription = JSONObject()
        if (languageCodes.isNotEmpty()) transcription.put("languageCodes", JSONArray(languageCodes))
        if (vocabulary.isNotEmpty()) transcription.put("customVocabulary", JSONArray(vocabulary))
        return JSONObject().put(
            "setup",
            JSONObject()
                .put("model", "models/$MODEL")
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT")))
                .put(
                    "realtimeInputConfig",
                    JSONObject().put("automaticActivityDetection", JSONObject().put("disabled", true)),
                )
                .put("inputAudioTranscription", transcription),
        )
    }

    fun activityStart(): JSONObject = realtime("activityStart", JSONObject())

    fun activityEnd(): JSONObject = realtime("activityEnd", JSONObject())

    fun audio(pcm: ByteArray, offset: Int, length: Int): JSONObject = realtime(
        "audio",
        JSONObject()
            .put("mimeType", "audio/pcm;rate=16000")
            .put("data", CloudSpeechWire.base64(pcm.copyOfRange(offset, offset + length))),
    )

    private fun realtime(name: String, value: JSONObject) =
        JSONObject().put("realtimeInput", JSONObject().put(name, value))

    /** One server message, as the transcriber needs it. */
    sealed interface Msg {
        data object SetupComplete : Msg

        /** Words and a completion; a message with only usage is all nulls and [usage]. */
        data class Content(
            val interim: String?,
            val final: String?,
            val complete: Boolean,
            val usage: JSONObject?,
        ) : Msg

        /** `server_error_<category>`: never the upstream's own message. */
        data class Error(val token: String) : Msg

        /** A block reason: the service refused to transcribe. */
        data object Blocked : Msg

        /** The socket closed: a WebSocket close code, an HTTP status on a refused upgrade, or -1. */
        data class Closed(val code: Int) : Msg
    }

    /** Null for anything that is not JSON or not one of [Msg]. */
    @Suppress("ReturnCount") // one exit per kind of message
    fun parse(text: String): Msg? {
        val m = runCatching { JSONObject(text) }.getOrNull() ?: return null
        m.optJSONObject("error")?.let { e ->
            return Msg.Error("server_error_${category(e.opt("code")?.toString().orEmpty())}")
        }
        val content = m.optJSONObject("serverContent")
        // Where the Live API puts a block is not in its guide, so both places are read.
        for (feedback in listOf(m.optJSONObject("promptFeedback"), content?.optJSONObject("promptFeedback"))) {
            if (feedback?.optString("blockReason").orEmpty().isNotEmpty()) return Msg.Blocked
        }
        if (m.has("setupComplete")) return Msg.SetupComplete
        val usage = m.optJSONObject("usageMetadata")
        if (content == null && usage == null) return null
        fun words(field: String) = content?.optJSONObject(field)?.optString("text")?.takeIf { it.isNotEmpty() }
        return Msg.Content(
            interim = words("interimInputTranscription"),
            final = words("inputTranscription"),
            complete = content != null &&
                (content.optBoolean("turnComplete") || content.optBoolean("generationComplete")),
            usage = usage,
        )
    }

    const val SOCKET_CLOSED = "socket_closed"

    /**
     * A closed socket's code as a token, or null when the server never answered (OkHttp's -1 for no
     * network or a reset, 1006 for a close with no frame). An HTTP status on a refused upgrade is its
     * category. The Live API documents no close codes: 1007 (a bad message) as a bad request and 1008
     * (a policy refusal) as auth is reasoned from RFC 6455, and errs towards turning streaming off.
     */
    fun closeToken(code: Int): String? = when (code) {
        NO_ANSWER, ABNORMAL_CLOSE -> null
        in HTTP_MIN..HTTP_MAX -> "server_error_${category(code.toString())}"
        INVALID_PAYLOAD_CLOSE -> "server_error_bad_request"
        POLICY_CLOSE -> "server_error_auth"
        else -> SOCKET_CLOSED
    }

    private const val NO_ANSWER = -1
    private const val ABNORMAL_CLOSE = 1006
    private const val INVALID_PAYLOAD_CLOSE = 1007
    private const val POLICY_CLOSE = 1008
    private const val HTTP_MIN = 400
    private const val HTTP_MAX = 599

    /** An upstream error code as one of five categories, so a log line never carries the code itself. */
    fun category(code: String): String {
        val c = code.trim().uppercase()
        return CATEGORIES.entries.firstOrNull { c in it.value }?.key ?: "other"
    }

    private val CATEGORIES: Map<String, Set<String>> = mapOf(
        "quota" to setOf("429", "RESOURCE_EXHAUSTED"),
        "auth" to setOf("401", "403", "PERMISSION_DENIED", "UNAUTHENTICATED"),
        "bad_request" to setOf("400", "404", "INVALID_ARGUMENT", "FAILED_PRECONDITION", "NOT_FOUND"),
        "unavailable" to setOf("500", "502", "503", "504", "UNAVAILABLE", "INTERNAL", "DEADLINE_EXCEEDED"),
    )

    /**
     * (prompt, output, mode) from every `usageMetadata` one session sent. The guide is silent on how
     * the Live API reports usage: counts that never fall are running totals (`last`), counts that fall
     * somewhere are per message (`sum`), and `none` when no usage came.
     */
    @Suppress("ReturnCount") // one exit per fold mode
    fun usageTotal(usages: List<JSONObject>): Triple<Int, Int, String> {
        val counts = usages.map { u ->
            val out = u.optInt("candidatesTokenCount").takeIf { it != 0 } ?: u.optInt("responseTokenCount")
            u.optInt("promptTokenCount") to out
        }
        if (counts.isEmpty()) return Triple(0, 0, "none")
        val running = counts.zipWithNext().all { (a, b) -> a.first <= b.first && a.second <= b.second }
        if (running) return Triple(counts.last().first, counts.last().second, "last")
        return Triple(counts.sumOf { it.first }, counts.sumOf { it.second }, "sum")
    }
}
