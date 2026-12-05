package com.kevin.legion.service.cascade

import com.kevin.legion.service.ReadThroughLedger
import com.kevin.legion.service.TextToolExecutor

/**
 * One conversation's door to [PhoneCommands] (ADR 0088 on the cascade): the switch as it was at the
 * open, whether he opened the conversation himself, and whether anything was said to him before his
 * first turn. [CascadeSession] tells it what was spoken and hands it each turn; it never touches audio.
 *
 * A command is his first words of a conversation in which nothing was said to him yet: a tap's chime
 * says no words, so a tapped conversation qualifies; a greeting, a scripted hello, or a line asked of
 * the model ([CascadeSession.say]) closes the door for the whole conversation, because his words may
 * answer it ("Skip it." after a question is not a skip).
 */
internal class PhoneCommandConversation(
    /** The "Simple commands on the phone" switch, read once at the open. */
    val on: Boolean,
    /** Opened by a tap or the wake word: no opener, no call, no re-woken turns. */
    private val hisOwn: Boolean,
    private val ledger: ReadThroughLedger = ReadThroughLedger.shared,
    private val log: (String) -> Unit = {},
) {
    /** Words of Alfred's started playing, or a line was queued for him, before his first turn. */
    @Volatile private var spokenTo = false

    /** A clip of Alfred's started playing while [hisTurns] of his turns had begun. */
    fun clipStarted(hisTurns: Int) {
        if (hisTurns == 0) spokenTo = true
    }

    /** A line was queued to be asked of the model in this conversation ([CascadeSession.say]). */
    fun lineQueued() {
        spokenTo = true
    }

    /** His turn, counted as it began ([hisTurns]), is the first, and nothing was said to him before it. */
    fun first(hisTurns: Int): Boolean = hisOwn && hisTurns == 1 && !spokenTo

    /** His words, before his turn is counted, are a command the phone would take: no draft asks the model. */
    fun ahead(heard: String, hisTurns: Int, companionName: String, ringing: Boolean): Boolean =
        on && hisOwn && hisTurns == 0 && !spokenTo && PhoneCommands.command(heard, companionName, ringing) != null

    /**
     * His turn done on the phone, or null for the model: decided ([PhoneCommands.decide]), logged by
     * token while the switch is on, and a hit's tool run through [tools], the turn's own executor,
     * told to the turn's record through [marks]. Null too when a guard refused the call and nothing
     * ran: the model answers, once.
     */
    suspend fun take(
        heard: String,
        turn: PhoneCommands.Turn,
        companionName: String,
        tools: TextToolExecutor,
        marks: PhoneCommands.Marks,
    ): PhoneCommands.Ran? {
        val decision = PhoneCommands.decide(heard, turn, companionName, ledger)
        if (on) log(PhoneCommands.line(decision))
        val hit = decision as? PhoneCommands.Decision.Hit ?: return null
        return PhoneCommands.run(hit, tools, marks).also { if (it == null) log("phone_command miss=refused_unrun") }
    }

    /** The turn's answer: [ran]'s, with no model round, or the [model]'s when the phone did nothing. */
    suspend fun reply(
        ran: PhoneCommands.Ran?,
        listener: GeminiTextLoop.Listener,
        model: suspend () -> GeminiTextLoop.Result,
    ): GeminiTextLoop.Result = ran?.let { PhoneCommands.answer(it, listener) } ?: model()
}
