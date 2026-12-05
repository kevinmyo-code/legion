package com.kevin.legion.service.cascade

import kotlinx.coroutines.channels.SendChannel

/** One server message and the socket it came on: [StreamingGeminiStt] drops a replaced socket's. */
internal class LiveSttHeard(val socket: Int, val msg: LiveSttWire.Msg)

/** A Live socket's callbacks ([StreamingGeminiStt]) only post: every message, and a close with its code. */
internal class LiveSttListener(private val inbox: SendChannel<LiveSttHeard>, private val socket: Int) : WireListener {
    override fun onText(text: String) {
        LiveSttWire.parse(text)?.let { inbox.trySend(LiveSttHeard(socket, it)) }
    }

    // The Live API may send its JSON in binary frames.
    override fun onBinary(bytes: ByteArray) = onText(String(bytes, Charsets.UTF_8))

    override fun onClosed(code: Int, reason: String) {
        inbox.trySend(LiveSttHeard(socket, LiveSttWire.Msg.Closed(code)))
    }
}
