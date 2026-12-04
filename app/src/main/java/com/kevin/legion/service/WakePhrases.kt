package com.kevin.legion.service

/**
 * The two fixed phrases that open and close a conversation (Kevin, 2026-09-10).
 *
 * **"Hey <companion name>" wakes. "That will be all" sleeps.** Kevin tried a fixed pop-culture
 * wake word ("Excelsior", 2026-09-10) and dropped it 2026-10-03: *"just keep hey alfred."* On the
 * A25 "excelsior" never fired, under Vosk alone (11:40-12:33) or the two-stage spotter (12:34:01,
 * VAD on, no KWS hit), while "hey alfred" fired first try (12:34:13: KWS hit, confirm accept,
 * Gemini opened). The dismissal "that will be all" is unchanged and suits the register band
 * (CLAUDE.md sec 1).
 *
 * **The two halves are NOT symmetrical, and cannot be.** This is the fact that shapes the whole
 * file, so it is stated before the code rather than discovered later:
 *
 * - **Wake is deterministic, in Vosk.** [WakeWordEngine] holds the microphone while the app is
 *   idle, so a grammar phrase is exactly the right mechanism and the match never involves a model.
 * - **Sleep CANNOT be a Vosk phrase.** [MicArbiter] grants the microphone to one claimant at a
 *   time, and `LIVE_TURN` outranks `WAKE_WORD` - the moment a conversation starts, the wake engine
 *   is preempted and releases its capture. During the only window in which "that will be all"
 *   means anything, **Vosk is not listening at all.** A sleep phrase in [grammar] would be dead
 *   code that reads like a feature, which is precisely the failure `WakeWordEngine`'s own history
 *   keeps recording ("hey moose", and the empty-grammar refusal).
 *
 * So sleep runs on the transcript instead, and it runs twice on purpose:
 *
 * 1. **The model's own [LiveToolbox] `end_conversation` tool** is the primary path and the one
 *    that sounds right - it lets the companion answer "Very good, sir" before the socket closes,
 *    which is the entire charm of saying "that will be all" to a butler. Its description names the
 *    phrase explicitly.
 * 2. **[isSleepPhrase] is the deterministic backstop**, matched against the same accumulated
 *    `inputAudioTranscription` text [com.kevin.legion.ai.CrisisDetector] already runs on. It
 *    exists because path 1 is the model choosing to obey, and a dismissal that works only when the
 *    model feels like it is not a dismissal.
 *
 * **The backstop ARMS, it does not fire.** It sets the same `dismissAfterTurn` flag the tool sets,
 * consumed at the next `TurnComplete`. Stopping the socket the instant the phrase is recognised
 * would cut the sign-off off mid-word - the reasoning is already written out at
 * `LiveSessionController.dismissAfterTurn` and applies here unchanged. Both paths setting one
 * idempotent boolean is also why they cannot fight: if the model calls the tool AND the transcript
 * matches, that is one dismissal, not two.
 */
object WakePhrases {

    /**
     * The sleep phrase, in the normalised form [normalise] produces, so
     * [isSleepPhrase] compares like with like.
     */
    const val SLEEP = "that will be all"

    /**
     * "That'll be all" after [normalise] has stripped the apostrophe. Kept as a second literal
     * rather than as a regex: this is the one contraction a transcript realistically produces for
     * [SLEEP], and two constants read better than a pattern nobody can eyeball.
     */
    private const val SLEEP_CONTRACTED = "that ll be all"

    /**
     * The Vosk grammar: exactly one phrase, "hey <companion name>", lowercase because Vosk
     * grammars and its results both are. The two-word form is the weak-name guardrail from
     * custom-wake-word ticket 07 (2026-07-19 field data: a bare short name false-triggers on
     * ordinary conversation, radio and podcasts).
     *
     * **A blank [companionName] yields an EMPTY list, deliberately** (wake-word ticket 09):
     * there is no phrase that does not depend on a name, so [WakeWordEngine.start] and
     * [WakeKeywords.build] refuse rather than listen forever for a phrase nobody can say.
     */
    fun grammar(companionName: String): List<String> {
        val name = companionName.trim().lowercase()
        return if (name.isBlank()) emptyList() else listOf("hey $name")
    }

    /**
     * Whether [transcript] ends with the sleep phrase.
     *
     * **Ends with, not contains.** "That will be all I need from the pantry" contains the phrase
     * and is plainly not a dismissal. Anchoring at the end is what separates saying the phrase
     * from using those words in a sentence, and it is safe to anchor here because the caller
     * evaluates the COMPLETE turn transcript once at `turnComplete`, never the partial buffer
     * mid-utterance - a per-delta check would match the moment the buffer happened to end on
     * "...that will be all" and then never un-match, since arming is sticky by design.
     *
     * A trailing "please", "thanks" or "for now" IS set aside (2026-11-23, goodbye hardening: "that'll be all"
     * and "bye bye" sometimes did not close the conversation). It used to be left to the model, on
     * the reasoning that a missed backstop costs one more turn while a false one hangs up on someone
     * mid-sentence. The field answered that: the model is the unreliable half, and the courtesy is
     * only ever set aside at the ENDS of the turn, so the anchoring above is untouched and a request
     * wrapped in courtesy ("that's all the milk we need") still matches nothing. KEPT on review the
     * same day (Kevin, ruling Q10), and it now applies after a question too, because one rule
     * ([closesAlone]) decides both branches.
     *
     * [afterQuestion]: the last line he heard asked him something, so a soft dismissal ("never mind",
     * "we're done") may be his answer and goes to the model; the turn must be made of [HARD_CLOSERS]
     * to end the conversation in code (2026-11-18 review: "That's it." said as a yes ended the
     * conversation without acting). Narrowed twice on 2026-11-23, on Kevin's rulings Q8 and Q9: see
     * [HARD_STOPS] and [Farewells.ANSWER_WORDS].
     *
     * [draftPending]: his last turn asked him something his next word can answer, which the caller
     * knows and a question mark does not show. It is the SAME rule as [afterQuestion], on the same
     * closer set, by Kevin's ruling of 2026-11-23: a pending write is the commonest kind of "right
     * after a question", and Q8 and Q9 say those phrases close there too and the draft is dropped.
     * It stays a parameter of its own because it must never fall to the lenient branch, where
     * "yes, that's all" and "yes, bye" close and his yes is lost (review of 546cce67, F1).
     * [Farewells.ANSWER_WORDS] is what protects the yes in both states, and a filler lead-in is
     * courtesy in both: it vetoes nothing, it comes off at the ends like every other courtesy word.
     */
    fun isSleepPhrase(
        transcript: String,
        companionName: String = "",
        afterQuestion: Boolean = false,
        draftPending: Boolean = false,
    ): Boolean {
        val t = normalise(transcript)
        val name = normalise(companionName)
        return when {
            t.isEmpty() -> false
            // While an answer is awaited, a turn with an answer word in it is his answer (F1).
            afterQuestion || draftPending ->
                !Farewells.answersQuestion(transcript) && closesAlone(t, name, HARD_CLOSERS)
            else -> t.endsWith(SLEEP) || t.endsWith(SLEEP_CONTRACTED) || closesAlone(t, name, CLOSERS)
        }
    }

    /**
     * The stop and goodbye phrases (2026-11-18: goodbye ends the conversation, as in the dashboard
     * voice app), in [normalise]d form. Unlike [SLEEP] these must be the WHOLE turn: "stop the music"
     * and "that's all I need from the pantry" are requests.
     */
    val STOP_PHRASES: Set<String> = setOf(
        "stop", "stop stop", "never mind", "nevermind", "that s all", "that s it", "that s all thanks",
        "that s it thanks", "that will be all", "that ll be all", "go away", "stand down", "bye", "bye bye",
        "goodbye", "good bye", "thanks bye", "thank you bye", "thanks goodbye", "ok bye", "okay bye",
        "we re done", "i m done",
    )

    /** A word for stop or goodbye: never an answer to anything, whatever is pending. */
    val PLAIN_STOPS: Set<String> =
        setOf("stop", "goodbye", "good bye", "bye", "bye bye", "go away", "stand down")

    /**
     * The four dismissals of Kevin's ruling Q8: hard whenever an answer is awaited, a pending write
     * included (Kevin, 2026-11-23, asked in those words). What protects a yes that AUTHORISES work
     * is [Farewells.ANSWER_WORDS], not a softer closer set: "yes, that's all" goes to the model in
     * every state (review of 546cce67, F1).
     */
    val DISMISSALS: Set<String> = setOf("that will be all", "that ll be all", "that s all", "that s it")

    /**
     * The stops that are never an answer to a question: these end the conversation even after one.
     *
     * The four dismissals joined it on 2026-11-23 (Kevin, ruling Q8: *"that'll be all" / "that will be
     * all" / "that's all" / "that's it" close even after a question; they are never an answer*). That
     * REVERSES the 2026-11-18 review's F1 for those four ("That's it." said as a yes ended the
     * conversation without acting): the cost he accepted is that "anything else on the list?" answered
     * with a bare "that's all" closes rather than being spoken to. Nothing is owed when it does, since
     * the phrase says there is no further item; what F1 protects is an answer that AUTHORISES work, and
     * [Farewells.ANSWER_WORDS] still sends every one of those to the model ("yes, that's all" does not
     * close). "never mind", "we're done" and "I'm done" were not ruled on and stay soft.
     */
    val HARD_STOPS: Set<String> = PLAIN_STOPS + DISMISSALS

    /**
     * Words said over a reply to stop it without ending anything, in [normalise]d form (Kevin's ruling,
     * 2026-12-04: such a word always stops the reply, however quiet). Only a WHOLE utterance counts
     * ([isInterrupt]); a sentence with "no" in it is already words, and cuts by the guard's own rules.
     * Never a closer: "no" is an answer word ([Farewells.ANSWER_WORDS]), so these must never join
     * [STOP_PHRASES]. No backchannel or filler ("okay", "mm-hm", "uh"): the gate lets those play on by
     * design, and every single word here is a word noise can be heard as.
     */
    val INTERRUPTS: Set<String> = setOf(
        "no", "nope", "nah", "wait", "pause", "hold on", "hang on", "hold up", "one sec", "one second",
        "excuse me",
    )

    /**
     * [transcript] is, as a whole, one of the [INTERRUPTS] or the companion's [companionName] alone. A
     * name of fewer than [MIN_NAME_LETTERS] letters never counts: "Al" or "J" is a sound noise makes.
     */
    fun isInterrupt(transcript: String, companionName: String): Boolean {
        val t = normalise(transcript)
        if (t.isEmpty()) return false
        val name = normalise(companionName)
        return t in INTERRUPTS || (t == name && name.count { it.isLetter() } >= MIN_NAME_LETTERS)
    }

    /** The fewest letters a companion name needs to stop a reply alone ([isInterrupt]). */
    const val MIN_NAME_LETTERS = 3

    /**
     * The [INTERRUPTS] that answer a question: a quiet one is his answer, not noise, while one is
     * awaited ([com.kevin.legion.service.cascade.SttGuard.verdict]). Each only ever declines.
     */
    val DECLINES: Set<String> = setOf("no", "nope", "nah")

    /** [transcript] is, as a whole, one of the [DECLINES]. */
    fun isDecline(transcript: String): Boolean = normalise(transcript) in DECLINES

    /**
     * The whole turn is [closers], courtesy aside: one or more of them back to back
     * ([Farewells.madeOf]), so "that's it, bye bye", "that'll be all, goodbye" and "okay that's all,
     * thanks, bye" close as "bye bye" and "that's all" each already did. Two ways of saying one thing
     * in one turn is still one dismissal.
     *
     * Courtesy comes off first ([Farewells.withoutCourtesy]: the companion's [name] at either end,
     * lead-ins and thanks before, thanks and tails after): "Goodbye, Alfred", "Alfred, stop", "ok bye",
     * "okay, that'll be all, thanks Alfred", "that's all for now". A trailing courtesy used to miss
     * (2026-11-23, goodbye hardening; the reversal is written out at [isSleepPhrase]). What makes it
     * safe is unchanged: courtesy is only ever set aside at the ENDS, and what is left must decompose
     * entirely into closers, so "that's all the milk we need" and "text mom bye bye" match nothing.
     *
     * **The one rule, run over two sets.** That is the whole difference an awaited answer makes
     * (2026-11-23): with none, every closer counts ([CLOSERS]); with one, only the hard ones
     * ([HARD_CLOSERS]).
     */
    private fun closesAlone(t: String, name: String, closers: List<List<String>>): Boolean {
        val w = Farewells.withoutCourtesy(t.split(' ').filter { it.isNotEmpty() }, name)
        return w.isNotEmpty() && Farewells.madeOf(w, closers)
    }

    /** Every phrase that can stand alone as a close, as word lists for [Farewells.madeOf]. */
    private val CLOSERS: List<List<String>> = Farewells.phraseWords(Farewells.FAREWELLS + STOP_PHRASES)

    /**
     * The closers a turn with an answer awaited may be made of: the [HARD_STOPS] and the farewells,
     * minus the farewells that can answer a question on their own ([Farewells.AMBIGUOUS_ALONE]).
     * Keeping those three out as DATA is what still sends "night" and "okay, later" down the answer
     * path now that a filler lead-in no longer vetoes (Q9); "good night" and "night night" are
     * phrases in their own right and close either way.
     */
    private val HARD_CLOSERS: List<List<String>> =
        Farewells.phraseWords(HARD_STOPS + (Farewells.FAREWELLS - Farewells.AMBIGUOUS_ALONE))

    /**
     * Lowercase, every non-letter/digit run collapsed to a single space, trimmed: [Farewells.normalise],
     * the one copy. Punctuation is flattened rather than deleted so "that will be all." and
     * "that'll be all" both reduce to something [isSleepPhrase]'s two literals can match, and so a
     * transcript's stray commas cannot break an otherwise exact phrase.
     */
    private fun normalise(text: String): String = Farewells.normalise(text)
}
