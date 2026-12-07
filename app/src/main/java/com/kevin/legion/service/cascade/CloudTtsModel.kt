package com.kevin.legion.service.cascade

/**
 * Which model speaks the cloud voice (Settings > Voice engine; 2026-12-04, to measure the
 * lighter one against today's on the phone). [STANDARD] is the default, so nothing changes until he
 * picks [LIGHTER]. Read once per conversation ([VoiceEngineSettings.cloudModel]).
 *
 * What the docs say about the lighter one (aistudio.google.com/docs/models/gemini-3.8-flash-lite-tts
 * and docs/speech-generation, read 2026-12-04): the same request shape as Standard, prebuilt and
 * Extended Voice Library voices, the same angle-bracket tags and `speech_metadata.style`, 101
 * languages against 130, and neither Burmese nor Thai. So the tags and the style are kept, and a clip
 * written in a script it lacks ([lacks]) moves the conversation to Standard ([GeminiTts]).
 */
enum class CloudTtsModel(val id: String, val wire: String, private val missing: Set<Character.UnicodeScript>) {
    STANDARD("standard", CloudSpeechWire.TTS_MODEL, emptySet()),
    LIGHTER(
        "lighter",
        "gemini-3.8-flash-lite-tts",
        setOf(Character.UnicodeScript.MYANMAR, Character.UnicodeScript.THAI),
    ),

    /**
     * Cartesia Sonic (2026-12-07, Kevin: "i wanna try cartesia's free plan"), on his own Cartesia key
     * ([VoiceEngineSettings.cartesiaKey]), with Gemini on Standard as its fallback ([CartesiaTts]). Not a
     * Gemini model: [gemini] is what a Gemini request uses in its place. Which clips it speaks is
     * [CartesiaWire.speaks], not [lacks].
     */
    CARTESIA("cartesia", CartesiaWire.MODEL, emptySet()),
    ;

    /** The Gemini model a Gemini request uses for this choice: Standard for Cartesia, itself otherwise. */
    val gemini: CloudTtsModel get() = if (this == CARTESIA) STANDARD else this

    /** True when [text] has a letter in a script this model does not speak. */
    fun lacks(text: String): Boolean =
        missing.isNotEmpty() && text.any { it.isLetter() && Character.UnicodeScript.of(it.code) in missing }

    companion object {
        /** A stored or typed id; anything unknown is [STANDARD]. */
        fun parse(raw: String?): CloudTtsModel =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() } ?: STANDARD
    }
}
