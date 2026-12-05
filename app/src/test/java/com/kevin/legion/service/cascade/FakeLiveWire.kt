package com.kevin.legion.service.cascade

import org.json.JSONObject
import java.util.Collections

/**
 * The Live API socket, in memory: records every message the phone sends with the (virtual) time it
 * left, and answers through [onSend]. [server] and [drop] push to the phone as the real socket would.
 */
internal class FakeLiveWire(
    private val clock: () -> Long,
    private val onSend: FakeLiveWire.(JSONObject) -> Unit = {},
) : WireConnector {
    @Volatile var url: String? = null
    @Volatile var headers: List<Pair<String, String>> = emptyList()
    @Volatile var connects = 0
    @Volatile var closed = false

    /** The last socket was cancelled (no close handshake), not closed. */
    @Volatile var cancelled = false
    val sent: MutableList<Pair<Long, JSONObject>> = Collections.synchronizedList(mutableListOf())
    private var listener: WireListener? = null

    override fun connect(url: String, headers: List<Pair<String, String>>, listener: WireListener): WireSocket {
        connects++
        this.url = url
        this.headers = headers
        this.listener = listener
        closed = false
        cancelled = false
        return object : WireSocket {
            override fun sendText(text: String): Boolean {
                if (closed) return false
                val j = JSONObject(text)
                sent.add(clock() to j)
                onSend(j)
                return true
            }

            override fun sendBinary(bytes: ByteArray): Boolean = false

            override fun close(code: Int, reason: String) {
                closed = true
            }

            override fun cancel() {
                closed = true
                cancelled = true
            }
        }
    }

    fun server(json: String) = listener!!.onText(json)

    fun drop(code: Int = ABNORMAL) {
        closed = true
        listener!!.onClosed(code, "invented")
    }

    /** What each sent message was: `setup`, `activityStart`, `audio` or `activityEnd`. */
    fun kinds(): List<String> = synchronized(sent) { sent.map { kindOf(it.second) } }

    fun audioTimes(): List<Long> = synchronized(sent) { sent.filter { kindOf(it.second) == "audio" }.map { it.first } }

    fun audioCount(): Int = audioTimes().size

    companion object {
        const val ABNORMAL = 1006
        const val SETUP_COMPLETE = """{"setupComplete":{}}"""

        fun kindOf(j: JSONObject): String =
            if (j.has("setup")) "setup" else j.getJSONObject("realtimeInput").keys().next()

        fun isSetup(j: JSONObject) = kindOf(j) == "setup"
        fun isAudio(j: JSONObject) = kindOf(j) == "audio"
        fun isEnd(j: JSONObject) = kindOf(j) == "activityEnd"

        fun final(text: String) = """{"serverContent":{"inputTranscription":{"text":"$text"},"turnComplete":true}}"""
        /** A final segment with no completion: more may follow. */
        fun segment(text: String) = """{"serverContent":{"inputTranscription":{"text":"$text"}}}"""
        fun interim(text: String) = """{"serverContent":{"interimInputTranscription":{"text":"$text"}}}"""
        const val COMPLETE = """{"serverContent":{"turnComplete":true}}"""
    }
}
