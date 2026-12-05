package com.kevin.legion.service.cascade

/**
 * One reply's way to its first sound, for comparing the cloud voice's models on the phone
 * ([CloudTtsModel]; `tools/tts_first_audio_check.py` reads it). One `LIVE_LATENCY` line per reply of a
 * turn of his, numbers and tokens only, every mark in ms from his end of turn ([eotAtMs]):
 *
 * `tts_first_audio model=<id> fallback=<none|model_<why>|voice> text_ms=<n|none> sent_ms=<n|none>
 * byte_ms=<n> played_ms=<n|none> voice_ms=<n|none> chars=<n>`
 *
 * - text_ms: the model's first text through the reply's filters (as `first_sentence_at_ms`).
 * - sent_ms: the reply's first clip asked of the voice.
 * - byte_ms: that clip's first audio in hand.
 * - played_ms: the playback head moved into the answer's audio; none if it never did in the watch.
 * - voice_ms: byte_ms less sent_ms, the voice's own share; the number the two models are compared on.
 * - chars: the first clip's characters.
 */
internal data class TtsFirstAudio(
    private val eotAtMs: Long,
    private val model: String,
    private val fallback: String,
    private val textAtMs: Long?,
    private val sentAtMs: Long?,
    private val byteAtMs: Long,
    private val chars: Int,
) {
    fun line(playedAtMs: Long?): String =
        "tts_first_audio model=${token(model)} fallback=${token(fallback)} " +
            "text_ms=${since(textAtMs)} sent_ms=${since(sentAtMs)} byte_ms=${byteAtMs - eotAtMs} " +
            "played_ms=${since(playedAtMs)} voice_ms=${sentAtMs?.let { "${byteAtMs - it}" } ?: NONE} chars=$chars"

    private fun since(at: Long?): String = at?.let { "${it - eotAtMs}" } ?: NONE

    private companion object {
        const val NONE = "none"

        /** A model id or a reason as one log token: letters, digits and `._:+-` only. */
        fun token(s: String): String = s.filter { it.isLetterOrDigit() || it in "._:+-" }.ifEmpty { NONE }
    }
}
