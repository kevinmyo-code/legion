package com.kevin.legion.service.cascade

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whole words for a voice that takes streamed text (contract 4a): everything up to the last
 * whitespace goes now, the half-written word waits, so `$1,284.17` is never normalised in pieces.
 */
class WordChunker {
    private val buf = StringBuilder()

    fun feed(delta: String): String? {
        buf.append(delta)
        val cut = buf.indexOfLast { it.isWhitespace() }
        if (cut < 0) return null
        val out = buf.substring(0, cut + 1)
        buf.delete(0, cut + 1)
        return out
    }

    fun flush(): String? {
        val rest = buf.toString()
        buf.setLength(0)
        return rest.ifEmpty { null }
    }
}

/**
 * Where playback is inside one clip whose text is several sentences ([BreathGroups]). The voice gives
 * one stream for the group with no marks between its sentences, so each sentence's start is placed by
 * its characters at [bytesPerChar] (measured on the reply's finished clips), then pushed [LATE] later.
 * A sentence has started once the audio heard passes its start; the first starts with the clip's first
 * audio. The caption, the audit and history all move by it. The push makes the estimate's error land
 * late: a heard sentence may count a moment after it starts, an unheard one is not counted early.
 *
 * Not thread-safe; one per clip.
 */
internal class SentencePlayhead(private val sentences: List<String>, bytesPerChar: Double) {
    /** Each sentence's first byte in the clip's PCM, estimated; the joining space counts as a char. */
    private val starts: List<Long> = run {
        var chars = 0
        sentences.map { s -> (chars * bytesPerChar * LATE).toLong().also { chars += TtsTags.strip(s).length + 1 } }
    }
    private var started = 0

    /** [heardBytes] of the clip have been heard: the sentences that started with them, in order. */
    fun advance(heardBytes: Long): List<String> {
        val from = started
        while (started < sentences.size && (started == 0 || heardBytes > starts[started])) started++
        return sentences.subList(from, started).toList()
    }

    /** The clip played to its end: every sentence not yet counted. */
    fun finish(): List<String> = advance(Long.MAX_VALUE)

    companion object {
        /**
         * Every estimated start is placed this much later than the measured pace says (review 12-04):
         * the pace includes pauses, the player's head is the mixer's and not the ear's, and a Bluetooth
         * speaker lags behind both.
         */
        const val LATE = 1.15
    }
}

/**
 * One reply's speech, from streamed model text to the speaker: text in ([text], [finishText]),
 * clips out to the [TextToSpeech] engine, audio played in order through [play]. Two ways in:
 * - the voice streams text ([TextToSpeech.streamsText], Kyutai): one clip, fed whole words;
 * - it does not (Kokoro): one clip per sentence from [SentenceSplitter];
 * - it does not, and it groups ([TextToSpeech.groupsSentences], Gemini TTS): the first piece alone,
 *   then the sentences after it a few to a clip ([BreathGroups]).
 *
 * Ends with a [Outcome]: played to the end, interrupted, or failed (a laptop that stopped
 * speaking mid-reply; the session then hands over to Live). [spoken] is what was actually heard
 * (sentences whose audio started, [SentencePlayhead]), which is what history keeps after an
 * interruption.
 */
@Suppress("TooManyFunctions") // text in, filler, scripted line, interrupt, drain: one reply's speech
internal class ReplySpeaker(
    private val tts: TextToSpeech,
    private val scope: CoroutineScope,
    private val play: suspend (pcm: ByteArray) -> Boolean,
    private val firstFrameTimeoutMs: Long,
    /** First audio of the reply ([filler] false), and of a scripted filler before it ([filler] true). */
    private val onFirstAudio: (clipText: String, filler: Boolean) -> Unit,
    private val onClipStarted: (clipText: String) -> Unit,
    private val normalise: (String) -> String = { SpokenText.forSpeech(it) },
    /** The reply's own leading filler sentence was dropped ([LeadingFiller]); logged as a count. */
    private val onFillerDropped: () -> Unit = {},
    /**
     * A scripted filler's audio was all handed to the player and nothing of the answer has played
     * yet. Half-duplex reopens the mic from here until the answer starts (2026-11-17).
     */
    private val onFillerPlayed: () -> Unit = {},
    /** A scripted filler's first audio (its words, for the audit's own filler line; never captions or history). */
    private val onFillerStarted: (clipText: String) -> Unit = {},
    /** An answer clip (not a scripted filler) was asked of the voice: its audio is on the way ([DeadAir]). */
    private val onAnswerAsked: () -> Unit = {},
    /**
     * False when the text comes a sentence at a time from a source whose end trails its last sentence
     * (the engine's `done`): a held group would wait on it, so each sentence goes alone.
     */
    groupSentences: Boolean = true,
    /**
     * Audio handed to [play] and not yet out of the speaker, in ms (the player's buffer): what a grouped
     * clip has been heard to is what was written less this ([SentencePlayhead]).
     */
    private val aheadMs: () -> Long = { 0L },
) {
    sealed interface Outcome {
        data object Played : Outcome
        data object Interrupted : Outcome
        data class Failed(val reason: String) : Outcome
    }

    private val queue = Channel<SpeechClip>(Channel.UNLIMITED)
    private val splitter = SentenceSplitter()
    private val groups: BreathGroups? = if (tts.groupsSentences && groupSentences) BreathGroups() else null
    private val chunker = WordChunker()

    /** Drops a leading "Checking." the model wrote itself, before anything is spoken or logged. */
    private val lead = LeadingFiller()

    /** This reply's tag allowance ([TtsTags]); a voice that does not perform them gets none. */
    private val tagBudget = TtsTags.Budget(if (tts.performsTags) TtsTags.MAX_PER_REPLY else 0)

    /** Holds a tag split across streamed deltas, for the voice that streams text (it never gets tags). */
    private val tagHold = TagHold()
    private var stream: StreamingSpeechClip? = null
    private var streamChars = 0

    /** This reply's tone ([mood]): the model's clips only, never a filler, a scripted line or a code line. */
    @Volatile private var tone = Mood.NEUTRAL

    /** The phone's own words came ([plainFromHere]): the rest of the reply is neutral, and no mood is taken. */
    @Volatile private var plain = false
    private var streaming = tts.streamsText
    @Volatile private var current: SpeechClip? = null
    @Volatile private var interrupted = false

    /**
     * The model's words whose audio started, in order ([spoken]); never a filler. Read when [spoken]
     * is: a clip of one piece is its text as it is then, since a streamed clip's text grows while it
     * plays ([StreamingSpeechClip.append]); a group's sentence is fixed.
     */
    private val heard = mutableListOf<() -> String>()

    /** A grouped clip's sentences, in order; a clip not here is one sentence. */
    private val sentencesOf = java.util.concurrent.ConcurrentHashMap<SpeechClip, List<String>>()

    /** This reply's finished answer audio and its characters: the bytes per char a group is placed by. */
    private var doneBytes = 0L
    private var doneChars = 0L
    private var anyAudio = false
    private var anyFillerAudio = false

    /** Scripted fillers ([filler]): heard, never part of what the reply said. */
    private val fillers: MutableSet<SpeechClip> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<SpeechClip, Boolean>())

    /** Fillers queued, with what to run if one is never heard ([filler]'s onUnheard; a clip drains once). */
    private val unheard = java.util.concurrent.ConcurrentHashMap<SpeechClip, () -> Unit>()

    /** Whether each queued filler is still true to say ([filler]'s due), asked as it comes off the queue. */
    private val stillDue = java.util.concurrent.ConcurrentHashMap<SpeechClip, () -> Boolean>()
    @Volatile var anyText = false
        private set

    /**
     * The reply's text is all here ([finishText], a whole [say]): its turn has nothing left to run, only
     * audio to play. A barge-in may then pause it rather than cut it ([BargeHold]).
     */
    @Volatile var textDone = false
        private set

    /** When this reply's first answer clip was asked of the voice (its `tts_first_ms` counts from here). */
    @Volatile var firstAskedAtMs: Long? = null
        private set

    /** The characters of that first clip (a streamed one's first piece). */
    @Volatile var firstAskedChars: Int = 0
        private set

    /** The answer's first audio came from a clip played from memory ([SpeechClip.fromMemory]). */
    @Volatile var firstAudioFromMemory = false
        private set

    /** A scripted filler was queued before the answer's first audio: the drain reaches that audio late. */
    @Volatile var fillerAhead = false
        private set

    private fun asked(chars: Int) {
        if (firstAskedAtMs == null) {
            firstAskedChars = chars
            firstAskedAtMs = System.currentTimeMillis()
        }
        onAnswerAsked()
    }

    /** Code lines ([line]) waiting to be played to the end, with what to run when one is. */
    private val lines = java.util.concurrent.ConcurrentHashMap<SpeechClip, () -> Unit>()

    @Volatile private var result: Outcome? = null

    // Last: the drain reads every field above.
    private val player: Job = scope.launch { result = drain() }

    /**
     * The tone of the words from here ([GeminiTextLoop.Listener.onMood]), only when the voice has it;
     * true when taken. A crisis turn never gets here: the session stops before the model runs.
     * - The model's mood ([MoodHold]) is taken only before its first words: one tone for the reply.
     * - Neutral is taken at any time, and is final ([plainFromHere]): the phone's own words follow (a
     *   figure it says itself, [com.kevin.legion.ai.VerbatimSpeech]), or model words the tone may not
     *   carry ([MoodHold]: bad news after a dry or upbeat start, or a figure after a dry one).
     */
    fun mood(mood: Mood): Boolean {
        val taken = mood in tts.moods && !interrupted && (mood == Mood.NEUTRAL || (!anyText && !plain))
        if (mood == Mood.NEUTRAL) plainFromHere() else if (taken) tone = mood
        return taken
    }

    /**
     * Model text as it streams. A leading filler sentence ([LeadingFiller]) is held, then dropped,
     * so it is never spoken, never an `assistant text` line and never in [spoken]. Held text is not
     * yet [anyText]: the scripted filler may still play for it.
     */
    fun text(delta: String) {
        if (interrupted || delta.isEmpty()) return
        val wasDropped = lead.dropped
        val pass = lead.feed(delta)
        if (lead.dropped && !wasDropped) onFillerDropped()
        speakText(pass)
    }

    private fun speakText(text: String) {
        if (text.isEmpty()) return
        anyText = true
        if (streaming) {
            val bare = tagHold.feed(text)
            if (bare.isEmpty()) return
            chunker.feed(bare)?.let { appendStreamed(speakable(it)) }
        } else {
            splitter.feed(text).forEach { sentence(it) }
        }
    }

    /**
     * The model's text stops here for a round of tools: its last sentence (even with no space after it)
     * and what [BreathGroups] holds go now, so nothing is held silent behind the tools, and the first
     * sentence after them goes alone. Idempotent: the session calls it twice a round.
     */
    fun roundEnded() {
        if (interrupted || streaming || queue.isClosedForSend) return
        splitter.endRound()?.let { sentence(it) }
        groups?.endRound()?.let { send(it, tone) }
    }

    /** The model is done writing. A reply that is only a filler line is spoken as it is. */
    fun finishText() {
        if (interrupted) return
        speakText(lead.flush())
        if (streaming) {
            tagHold.flush().takeIf { it.isNotEmpty() }?.let { chunker.feed(it) }
            chunker.flush()?.let { appendStreamed(speakable(it)) }
            stream?.finish()
        } else {
            splitter.flush()?.let { sentence(it) }
            flushGroup()
        }
        textDone = true
        queue.close()
    }

    /** One clip in [mood]'s voice; neutral asks exactly as before moods existed. */
    private fun ask(text: String, mood: Mood): SpeechClip =
        if (mood == Mood.NEUTRAL) tts.speak(text) else tts.speak(text, mood)

    /**
     * The phone's own words follow the model's (a failure line, a figure it says itself): the model's
     * words so far go out in the reply's tone, and everything after in the voice's own, the model's later
     * words included. A failure or a figure is never said in a mood, and the tone never comes back: one
     * mood per reply, never a wobble mid-answer (design, slice 2).
     */
    fun plainFromHere() {
        plain = true
        if (interrupted || tone == Mood.NEUTRAL || queue.isClosedForSend) return
        closeModelText()
        tone = Mood.NEUTRAL
    }

    /**
     * A short scripted line ("One moment.") played before the reply, while a slow tool runs. Never
     * part of [spoken] (it claims nothing and is not the answer). Only before any reply text, and
     * dropped unheard if reply text arrives before its first audio does. [onUnheard] runs if it is
     * queued and then dropped, or its clip ends with no audio (its filler slot is free again). [due]
     * is asked as it comes off the queue: false (the work it names has ended) drops it unheard too.
     */
    fun filler(line: String, onUnheard: () -> Unit = {}, due: () -> Boolean = { true }): Boolean {
        if (interrupted || anyText) return false
        val clip = tts.speak(normalise(line))
        fillers.add(clip)
        unheard[clip] = onUnheard
        stillDue[clip] = due
        queue.trySend(clip)
        // Ahead of the answer: the drain waits on its first frame, played or dropped, before the answer's.
        if (!anyAudio) fillerAhead = true
        return true
    }

    /**
     * Speaks [line] as its own clip (a scripted line, a failure in words), then ends. A short line
     * is one whole clip even on a voice that streams text (2026-11-15): the whole text is known, a
     * whole clip starts sooner on Kyutai (~0.75 s against ~1.0 s streamed, 11-10), and a kept
     * scripted line plays from memory ([LaptopVoiceConnection]'s keepLines).
     */
    fun say(line: String, tagsAllowed: Boolean = false) {
        if (!interrupted && line.isNotBlank() && line.length <= SAY_WHOLE_CHARS) {
            anyText = true
            forVoice(line, plain = !tagsAllowed)?.let { send(listOf(it)) }
            textDone = true
            queue.close()
            return
        }
        text(if (tagsAllowed) line else TtsTags.strip(line))
        finishText()
    }

    /**
     * A line the phone says itself in the middle of a reply (2026-11-19: a completed write's
     * confirmation, [ScriptedLines.doneLine]): after everything the model has written so far, before
     * anything it writes next, as its own whole clip. [onPlayed] runs only when that clip played to
     * its end; cut off, failed, or too late (the reply was already finished) it never runs, so the
     * caller still owes the line. Not the model's text: [anyText] is unchanged, so a failure line may
     * still follow it. On a voice that streams text, the stream so far is finished here and the model
     * goes on in a new one (one reply becomes up to three clips).
     */
    fun line(text: String, onPlayed: () -> Unit) {
        if (interrupted || text.isBlank() || queue.isClosedForSend) return
        closeModelText()
        val clip = tts.speak(normalise(TtsTags.strip(text)))
        asked(clip.text.length)
        lines[clip] = onPlayed
        if (queue.trySend(clip).isFailure) {
            lines.remove(clip)
            clip.cancel()
        }
    }

    /** The model's words so far go out now; its next words start a new clip. */
    private fun closeModelText() {
        val wasDropped = lead.dropped
        val held = lead.settle()
        if (lead.dropped && !wasDropped) onFillerDropped()
        speakText(held)
        if (streaming) {
            tagHold.flush().takeIf { it.isNotEmpty() }?.let { chunker.feed(it) }
            chunker.flush()?.let { appendStreamed(speakable(it)) }
            stream?.finish()
            stream = null
        } else {
            splitter.flush()?.let { sentence(it) }
            flushGroup()
        }
    }

    /** Stops now: no more audio from this reply. */
    fun interrupt() {
        interrupted = true
        queue.close()
        current?.cancel()
        while (true) {
            val c = queue.tryReceive().getOrNull() ?: break
            c.cancel()
        }
        stream?.cancel()
    }

    suspend fun await(): Outcome {
        player.join()
        return result ?: Outcome.Interrupted
    }

    /** What was heard: the model's sentences whose audio started ([SentencePlayhead]). */
    fun spoken(): String = TtsTags.strip(synchronized(heard) { heard.joinToString(" ") { it().trim() } }.trim())

    /**
     * Into the current streamed clip; a clip that would pass [STREAM_CHAR_CAP] is finished and the
     * text goes on in a new one (the service closes an id past 1,000 chars, contract changelog).
     */
    private fun appendStreamed(chunk: String) {
        if (chunk.isEmpty()) return
        val current = stream
        if (current != null && streamChars + chunk.length > STREAM_CHAR_CAP) {
            current.finish()
            stream = null
        }
        val s = stream ?: (if (tone == Mood.NEUTRAL) tts.openStream() else tts.openStream(tone)).also {
            stream = it
            streamChars = 0
            asked(chunk.length)
            queue.trySend(it)
        }
        s.append(chunk)
        streamChars += chunk.length
    }

    private fun speakable(chunk: String): String {
        // Keep the edges: a streamed chunk's spaces are part of the text.
        val lead = chunk.takeWhile { it.isWhitespace() }
        val trail = chunk.takeLastWhile { it.isWhitespace() }
        val core = normalise(chunk.trim())
        return if (core.isEmpty()) chunk else lead + core + trail
    }

    /** One sentence of the model's: to the voice now, or into the group the voice gets later. */
    private fun sentence(s: String) {
        val line = forVoice(s, plain = false) ?: return
        if (groups == null) send(listOf(line), tone) else groups.add(line)?.let { send(it, tone) }
    }

    /** What [BreathGroups] holds: the model's sentences, so in the reply's tone. */
    private fun flushGroup() {
        groups?.flush()?.let { send(it, tone) }
    }

    /**
     * A sentence as the voice gets it, or null if nothing is left to say. Tags ([TtsTags]) only for a
     * voice that performs them, within this reply's allowance, never on a [plain] line (a scripted
     * error or failure) or a figure or bad news: judged per sentence, before any grouping.
     */
    private fun forVoice(sentence: String, plain: Boolean): String? {
        val tagged = if (tts.performsTags) TtsTags.forSpeech(sentence, tagBudget, plain) else TtsTags.strip(sentence)
        val line = normalise(tagged)
        return line.takeUnless { TtsTags.strip(it).isBlank() }
    }

    /** One clip of [pieces], spoken together in [mood]; a group's sentences are kept for its playhead. */
    private fun send(pieces: List<String>, mood: Mood = Mood.NEUTRAL) {
        val text = pieces.joinToString(" ")
        asked(text.length)
        val clip = ask(text, mood)
        if (pieces.size > 1) sentencesOf[clip] = pieces
        queue.trySend(clip)
    }

    /** The model's [sentences] started: heard, captioned and audited one by one. */
    private fun heardNow(sentences: List<String>) {
        for (s in sentences) {
            synchronized(heard) { heard.add { s } }
            // Captions, the audit and history see the words only, never a tag.
            onClipStarted(TtsTags.strip(s))
        }
    }

    /** A clip of one piece started: heard as its whole text, read when [spoken] is. */
    private fun heardWhole(clip: SpeechClip) {
        synchronized(heard) { heard.add { clip.text } }
        onClipStarted(TtsTags.strip(clip.text))
    }

    /** Bytes of this voice's audio per char: from the reply's finished clips, else [CHARS_PER_S]. */
    private fun bytesPerChar(): Double =
        if (doneChars > 0) doneBytes.toDouble() / doneChars else tts.sampleRate * 2.0 / CHARS_PER_S

    /** [written] bytes of the clip went to the player: how many are out of the speaker by now. */
    private fun heardOf(written: Long): Long = written - aheadMs() * tts.sampleRate * 2 / MS_PER_S

    /**
     * Plays [clip] from its [first] frame to its last, moving [head] (a grouped clip's only) as its
     * audio is heard. The bytes written, or null when it was cut off.
     */
    @Suppress("ReturnCount") // cut off at its first frame or a later one, or played to the end
    private suspend fun playOut(clip: SpeechClip, first: ByteArray, head: SentencePlayhead?): Long? {
        var written = 0L
        if (!play(first)) return null
        written += first.size
        if (!interrupted) head?.let { heardNow(it.advance(heardOf(written))) }
        for (pcm in clip.frames) {
            if (interrupted || !play(pcm)) return null
            written += pcm.size
            if (!interrupted) head?.let { heardNow(it.advance(heardOf(written))) }
        }
        return written
    }

    /**
     * [clip] played to its end: a group's sentences not yet counted are heard, an answer clip's audio
     * measures the voice's pace for the next group, and a code line's caller learns it was said.
     */
    /** A clip's first audio is in hand: what it starts showing, and the reply's first audio of its kind. */
    private fun started(clip: SpeechClip, isFiller: Boolean, head: SentencePlayhead?) {
        when {
            isFiller -> onFillerStarted(TtsTags.strip(clip.text))
            head != null -> heardNow(head.advance(0))
            else -> heardWhole(clip)
        }
        if (isFiller && !anyFillerAudio && !anyAudio) {
            anyFillerAudio = true
            onFirstAudio(clip.text, true)
        } else if (!isFiller && !anyAudio) {
            anyAudio = true
            firstAudioFromMemory = clip.fromMemory
            onFirstAudio(clip.text, false)
        }
    }

    private fun played(clip: SpeechClip, isFiller: Boolean, head: SentencePlayhead?, written: Long) {
        head?.let { heardNow(it.finish()) }
        if (!isFiller) {
            doneBytes += written
            doneChars += TtsTags.strip(clip.text).length
        }
        lines.remove(clip)?.invoke()
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LoopWithTooManyJumpStatements") // one exit per clip outcome
    private suspend fun drain(): Outcome {
        for (clip in queue) {
            if (interrupted) {
                clip.cancel()
                unheard.remove(clip)?.invoke()
                continue
            }
            current = clip
            val first = withTimeoutOrNull(firstFrameTimeoutMs) { clip.frames.receiveCatching() }
            if (first == null) {
                clip.cancel()
                // Never heard: its owner is told (12-04 review, finding 4: a task line's flags stayed set
                // and no wait line played for the rest of the turn). A filler is not the answer: the
                // reply goes on without it.
                unheard.remove(clip)?.invoke()
                if (clip in fillers && !interrupted) continue
                return if (interrupted) Outcome.Interrupted else Outcome.Failed("first_audio_timeout")
            }
            val firstPcm = first.getOrNull()
            if (firstPcm == null) {
                unheard.remove(clip)?.invoke()
                // The clip ended with no audio: a failure, a cancel, or an empty clip.
                when (val o = clip.outcome()) {
                    is TtsOutcome.Failed -> {
                        if (interrupted) return Outcome.Interrupted
                        // A voice that refuses streamed text: replay this reply sentence by sentence.
                        if (clip === stream && !anyAudio && o.reason == "bad_request") {
                            streaming = false
                            stream = null
                            fallbackToSentences(clip.text)
                            continue
                        }
                        return Outcome.Failed("tts_${o.reason}")
                    }
                    TtsOutcome.Cancelled -> if (interrupted) return Outcome.Interrupted
                    is TtsOutcome.Done -> Unit
                }
                continue
            }
            val isFiller = clip in fillers
            // A working line whose work has ended by now would name work that is not running (review F3).
            val over = isFiller && stillDue.remove(clip)?.invoke() == false
            // The answer's text arrived before the filler's first audio: the filler would only hold
            // the answer up behind it, so it is dropped unheard (2026-11-16).
            if (isFiller && (anyText || over)) {
                clip.cancel()
                unheard.remove(clip)?.invoke()
                continue
            }
            val head = if (isFiller) null else sentencesOf.remove(clip)?.let { SentencePlayhead(it, bytesPerChar()) }
            started(clip, isFiller, head)
            val written = playOut(clip, firstPcm, head) ?: return Outcome.Interrupted
            if (isFiller && !anyAudio && !interrupted) onFillerPlayed()
            when (val o = clip.outcome()) {
                is TtsOutcome.Failed ->
                    return if (interrupted) Outcome.Interrupted else Outcome.Failed("tts_${o.reason}")
                TtsOutcome.Cancelled -> return Outcome.Interrupted
                is TtsOutcome.Done -> played(clip, isFiller, head, written)
            }
        }
        return if (interrupted) Outcome.Interrupted else Outcome.Played
    }

    /**
     * The streamed clip was refused before any audio: the text it was given, plus whatever is still
     * in the chunker, goes again as sentences. [queue] may already be closed (the model finished),
     * so the sentences are spoken from here directly.
     */
    @Suppress("ReturnCount")
    private suspend fun fallbackToSentences(sentSoFar: String) {
        val rest = chunker.flush().orEmpty()
        val sentences = SentenceSplitter().let { s -> s.feed(sentSoFar + rest) + listOfNotNull(s.flush()) }
        for (s in sentences) {
            if (interrupted) return
            val clip = tts.speak(normalise(s))
            current = clip
            val first = withTimeoutOrNull(firstFrameTimeoutMs) { clip.frames.receiveCatching() }
                ?.getOrNull() ?: continue
            synchronized(heard) { heard.add { clip.text } }
            if (!anyAudio) {
                anyAudio = true
                firstAudioFromMemory = clip.fromMemory
                onFirstAudio(clip.text, false)
            }
            if (!play(first)) return
            for (pcm in clip.frames) if (interrupted || !play(pcm)) return
        }
    }

    /** Streamed text with every tag removed, a tag split across deltas held until it closes. */
    private class TagHold {
        private val held = StringBuilder()

        fun feed(delta: String): String {
            held.append(delta)
            val s = held.toString()
            val open = s.lastIndexOf('<')
            // An unclosed "<" near the end may be a tag still arriving: hold from there.
            val cut = if (open >= 0 && s.indexOf('>', open) < 0 && s.length - open <= MAX_TAG) open else s.length
            held.setLength(0)
            held.append(s, cut, s.length)
            return TtsTags.strip(s.substring(0, cut))
        }

        fun flush(): String = TtsTags.strip(held.toString()).also { held.setLength(0) }

        private companion object {
            const val MAX_TAG = 24
        }
    }

    companion object {
        /** Under the service's 1,000 chars per streamed id, with room for a last word. */
        const val STREAM_CHAR_CAP = 900

        /** A [say] line up to this long is one whole clip; longer (a re-voiced reply) goes as usual. */
        const val SAY_WHOLE_CHARS = 300

        /**
         * A grouped clip's sentences are placed at this many chars a second until the reply has a
         * finished clip to measure (the reply's first piece always goes alone, so it rarely is used).
         * Slow on purpose: a slower guess places later sentences later, so it errs toward counting a
         * heard sentence late, not an unheard one early ([SentencePlayhead]).
         */
        const val CHARS_PER_S = 12.0
        private const val MS_PER_S = 1_000L
    }
}

