package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveLatency
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * Opens the connection to Gemini's host before the cloud voice needs it (voice-out, 2026-12-03), so
 * the reply's first text-to-speech request does not pay DNS, TCP and TLS. One keyless HEAD to the API
 * root on the client every Gemini call shares ([OkHttpGemini.CLIENT]): no model is asked, so it costs
 * no tokens, and the pool keeps the connection for the request that follows.
 *
 * Fired at a cloud conversation's open and at the start of each of his turns. A spoken turn's own
 * speech-to-text already warms the host, so the gain is on turns that ask Gemini nothing before the
 * voice (the engine hears the turn, a typed turn, the opening line). Never throws, never waits; a
 * failure is one log token and nothing else.
 */
internal class GeminiPrewarm(
    private val client: OkHttpClient = OkHttpGemini.CLIENT,
    private val url: String = HOST,
    private val log: (String) -> Unit = { LiveLatency.log(LiveLatency.TAG, it) },
    private val now: () -> Long = System::currentTimeMillis,
    /** A warm inside this long of the last one sends nothing: the connection is still in the pool. */
    private val minGapMs: Long = MIN_GAP_MS,
) {
    private val lastAtMs = AtomicLong(0L)

    /** Sends the HEAD unless one went out within [minGapMs]; true when it did. */
    fun warm(reason: String): Boolean {
        val at = now()
        val last = lastAtMs.get()
        val due = (last == 0L || at - last >= minGapMs) && lastAtMs.compareAndSet(last, at)
        if (due) send(at, reason)
        return due
    }

    private fun send(at: Long, reason: String) {
        runCatching {
            client.newCall(Request.Builder().url(url).head().build()).enqueue(
                object : Callback {
                    override fun onResponse(call: Call, response: Response) {
                        response.close()
                        log("gemini_prewarm ms=${now() - at} proto=${response.protocol} reason=$reason")
                    }

                    override fun onFailure(call: Call, e: IOException) {
                        log("gemini_prewarm failed=${e.javaClass.simpleName} reason=$reason")
                    }
                },
            )
        }.onFailure { log("gemini_prewarm failed=${it.javaClass.simpleName} reason=$reason") }
    }

    companion object {
        /** The API root: the host every Gemini model call goes to, text-to-speech included. */
        const val HOST = "https://generativelanguage.googleapis.com/"

        /** Under OkHttp's 5 min idle keep-alive, so a held connection is not re-warmed for nothing. */
        const val MIN_GAP_MS = 60_000L

        /** One for the process: the connection pool it warms is shared too. */
        val SHARED by lazy { GeminiPrewarm() }
    }
}
