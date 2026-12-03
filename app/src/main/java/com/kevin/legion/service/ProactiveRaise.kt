package com.kevin.legion.service

/**
 * One thing the assistant wants to say unprompted, with everything the gate needs to judge it -
 * ticket 10 call 2 (`.scratch/proactive-mode/issues/10-what-a-raise-may-say.md`).
 *
 * ### Why a raise stopped being a `String`
 *
 * On 2026-08-21 the startup opener told Kevin he had **lunch with Sam**. There is no Sam. The
 * opener's prompt asked the model to work in anything "notable coming up" and handed it time,
 * place, weather and car - and no schedule at all. An instruction to mention what is coming up,
 * paired with nothing to mention, is a request for content with no source, and the model supplied
 * one.
 *
 * The rule that came out of it (settled decision 7):
 *
 * > An unsolicited prompt may ask the model to mention a subject only if the same prompt states the
 * > facts of that subject; where it has no facts, it must forbid the subject in words rather than
 * > stay silent about it.
 *
 * **A `String` cannot be checked against that rule** - `ProactiveBus` saw an opaque blob and had no
 * way to tell a raise carrying its facts from one fishing for them. The cheaper options were both
 * rejected: a convention with a comment is exactly what ticket 01 found had already failed once
 * (three copies of one gate, two of which quietly diverged), and a test over the prompt text
 * catches phrasing but never an actual absence of facts.
 *
 * **Honest limit, so the type is not mistaken for a guarantee:** the gate can check that [facts] is
 * non-empty. It cannot check that the facts are true, relevant, or complete. This turns a silent
 * failure into a refusable one; it does not make the prompt correct.
 *
 * ### It pays for three things at once
 *
 * That is what made the churn of all eleven call sites worth it, rather than the contract alone:
 *
 *  - **the contract** - [facts] is what the gate refuses on;
 *  - **the raise history** - [ruleId], [category] and [reason] are the
 *    [com.kevin.legion.data.local.ProactiveRaiseRow] this becomes, which backs the suppression
 *    window and "why did you say that?" (it backed a daily cap too, removed by ADR 0082);
 *  - **delivery** - ticket 06 call 5's "spoke, so do not ALSO notify" needs a real answer about
 *    whether the line got out, not an assumption.
 */
data class ProactiveRaise(
    /**
     * Stable id of the rule that fired, e.g. `coolant_overheat`, `reminder_due`. **The suppression
     * key**: a brush-off silences this id for a window, not the whole category, so declining a rest
     * nudge never mutes an overheat warning. Snake case, stable forever once a row exists under it.
     */
    val ruleId: String,
    /** Which switch governs it. */
    val category: ProactiveCategory,
    /**
     * The falsifiable fact that fired the rule, in plain words - "coolant 118C, over the 110C
     * threshold", "reminder 'call the shop' came due at 14:00".
     *
     * Stored on the raise row and read back verbatim when Kevin asks why. Ticket 08 call 4:
     * **name the rule and the fact, never a justification.** A justification is unfalsifiable; a
     * fact is checkable. Same split the reconciliation gate makes (CLAUDE.md §4).
     */
    val reason: String,
    /**
     * What the model is allowed to talk about, already looked up - never a subject it must go and
     * find. This is the load-bearing field: **empty means the prompt states no facts**, and the gate
     * refuses it (see [ProactiveBus.speakIfAllowed]).
     *
     * A raise with genuinely nothing to say should not be constructed at all. A raise whose SOURCE
     * came back empty says so here in words - "the calendar was read and is clear for 12 hours" -
     * because *"nothing is scheduled"* is a fact and silence is not.
     */
    val facts: String,
    /**
     * The full prompt handed to the live model. Must contain [facts] and must forbid, in words, any
     * subject it has no facts for - `calendar/OpenerCalendarBriefing.kt` is the worked example of
     * all three shapes (no permission / read and empty / read with content).
     */
    val prompt: String,
    /**
     * True when the CALLER posts its own notification for this event and the bus must not post the
     * generic one (ticket 06 call 5).
     *
     * Exactly one caller sets it: `ReminderAlarmReceiver`, whose fired reminders already have a
     * notification on `reminders_channel` at `IMPORTANCE_HIGH` - louder than the proactive channel,
     * and deliberately so, because a reminder is something the user explicitly asked to be
     * interrupted for while a nudge is not. Letting the bus post as well would produce two
     * notifications for one reminder, which is the echo this ticket exists to end.
     *
     * **It opts out of the bus's notification, never out of the one-delivery rule.** The caller
     * still posts only when the raise was not spoken - see `ReminderAlarmReceiver.fire`.
     */
    val callerPostsItsOwnNotification: Boolean = false,
    /**
     * True when this raise ASKS SOMETHING the user can answer out loud, so the microphone opens
     * with the line instead of the assistant speaking into a closed socket (2026-08-21, Kevin:
     * *"mic open for the whole ring"*).
     *
     * **This is a deliberate exception to a rule, not a default.** Every other proactive line is
     * speak-only - `LiveSessionController.startProactive` passes `vad = false` and the mic never
     * opens, which is why an announcement cannot be replied to. That default is right: a nudge
     * that silently opened the microphone every time it fired would be a listening device with a
     * reason attached.
     *
     * Exactly one raise sets it today, and it is the only one that has earned it: `incoming_call`
     * asks a question with an action behind it ("answer it" / "decline it"), and the window in
     * which the answer is useful is the few seconds the phone is ringing. Without this the feature
     * shipped on 2026-08-21 could not be used hands-free at all - the announcement spoke and the
     * socket closed 10 seconds later having never listened.
     *
     * **A raise that sets this MUST have something that closes the window.** Ring-listening is
     * ended by [ProactiveBus.stopListening] when the phone stops ringing; a raise that opened the
     * mic with no matching close would leave it open until the idle backstop, which is the exact
     * shape this flag's doc is warning about.
     */
    val listensForReply: Boolean = false,
    /**
     * True when this raise's spoken text contains READ-THROUGH content - material that was read,
     * used, and must not be stored (2026-08-21).
     *
     * **The scheduled sitrep is why this exists.** Its NEWS module summarises Gmail bodies, and the
     * summary is mail content one derivation removed. The voice path is covered by
     * `LiveToolbox.EPISODIC_EXCLUDED_TOOLS`, which keys on the TOOL that ran - but a scheduled raise
     * calls no tool, so that gate cannot see it. Without this flag, replying to a spoken sitrep
     * would write the news summary into `episodic_turns` and from there into `CompanionMemory`,
     * storing exactly what ticket 08 call 4 refused.
     *
     * A raise that is never replied to was already safe: `captureEpisodicTurn` returns early on a
     * blank driver turn. **That is a narrow accident, not a guarantee** - the leak was real the
     * moment Kevin answered - which is why this is a declared property of the raise rather than a
     * reliance on him staying quiet.
     */
    val carriesReadThroughContent: Boolean = false,
    /**
     * With [listensForReply]: how long the reply window stays open after the line, at least, before
     * the follow-up window may close it (claude-session ticket 05, Kevin 2026-11-01: a spoken Claude
     * result that asks "want it on your phone?" listens about 20 s for the yes). The follow-up
     * window itself is what closes it, so it cannot stay open; the user speaking ends the hold.
     * 0 means the ordinary follow-up window, which is what `incoming_call` keeps.
     */
    val listenHoldMs: Long = 0L,
    /**
     * What tapping the bus's notification opens, when the raise was posted rather than spoken.
     * Null keeps the old behaviour (a tap only dismisses it). Claude session results with a ready
     * page set it (claude-session ticket 09): the tap opens the page, the same as saying yes.
     */
    val contentIntent: android.app.PendingIntent? = null,
    /**
     * True for the ONE raise that may speak inside quiet hours even though its category may not
     * (ADR 0082, Kevin 2026-11-10). A per-rule exemption, never a category one: only the wake-up
     * brief sets it ([com.kevin.legion.spokenbrief.WakeBrief]), because dismissing an alarm he set
     * proves he is awake. Still inside the master, the category switch and every other check.
     * `ProactiveGateRulesTest` pins which rule ids may set it.
     */
    val exemptFromQuietHours: Boolean = false,
    /**
     * What the notification says when this raise is posted rather than spoken. Null posts [reason],
     * as before. Set when the reason alone would be useless in the shade (the home brief: "arrived
     * home" says nothing; its facts are what he would have heard).
     */
    val notificationText: String? = null,
    /** How hard this raise may push. See [ProactiveUrgency]. */
    val urgency: ProactiveUrgency = ProactiveUrgency.Ordinary,
    /**
     * Set on a listening check-in ([com.kevin.legion.service.checkin.CheckIns]): the session opens
     * the reply window only if the spoken line is a question, and says a scripted closer on
     * silence. **A check-in is spoken or nothing:** when it cannot be spoken the bus drops it
     * ([ProactiveBus.RaiseOutcome.NotNow]) rather than post a question to the shade.
     */
    val checkIn: com.kevin.legion.service.checkin.CheckInMark? = null,
    /**
     * Set on the ONE raise that is a named opening rather than a rule firing (sprint 3b T5): the
     * engine is asked for an `opener` of this name with these [facts], not for a `proactive` raise.
     * Today only the startup opener ([com.kevin.legion.service.cascade.TurnKind.Opener.CAR_START]).
     * Still a raise to every gate and to the history; this only picks the wire kind.
     */
    val opener: String? = null,
    /**
     * True when [reason] holds text other people (or a model over web pages) wrote: an event's title,
     * a Claude session's result, a watch's page. The engine puts a raise's `reason` in an instruction
     * slot (only `facts` is fenced as data), so such a raise sends a phone-authored reason on the
     * wire and the words ride in [facts] alone (T5 PR1 review, round 2). It does NOT taint the turn
     * (that is [carriesReadThroughContent]); it only keeps third-party text out of the slot.
     */
    val reasonHoldsOutsideText: Boolean = false,
) {
    init {
        require(ruleId.isNotBlank()) { "a raise must name the rule that fired it" }
        require(reason.isNotBlank()) { "a raise must carry its reason - it is what 'why did you say that?' reads" }
    }

    /** True when this raise states facts for the model to work from. What the gate refuses on. */
    val statesItsFacts: Boolean get() = facts.isNotBlank()
}

/**
 * How hard a raise may push through a silenced phone and the night (ADR 0082, Kevin 2026-11-10:
 * *"also quiet hours, if any emergency in the area is noted, alarm me"*).
 */
sealed interface ProactiveUrgency {
    /** Every raise but an emergency: spoken when it may be, posted when it may not. */
    data object Ordinary : ProactiveUrgency

    /**
     * An emergency in the area. **Legal only for [ProactiveCategory.SAFETY]**; the bus refuses it
     * for any other category ([ProactiveBus.RaiseOutcome.AlarmNotAllowed]). Inside quiet hours or
     * on a silenced phone it RINGS like an alarm (the clock's ring path, audio on the alarm
     * stream) with [ProactiveRaise.facts] on screen, and the line is spoken after Dismiss.
     * Otherwise it is spoken like any Safety raise. Still inside the master and the Safety switch.
     *
     * [alertId] is the feed's own id for the alert: **one alarm per alert series**, and a second
     * only when [severity] rises (a higher number is more severe; the feed picks the scale and keeps
     * it). [references] are the ids of the earlier alerts this one updates (NWS `references`): an
     * update joins their series ([EmergencyRingRules]) and does not ring again.
     *
     * [rings] false (the owner, 2026-11-21: ring only for dangerous events): the alert keeps the
     * alarm's one-per-series memory but is always POSTED as a visible notification, never rung and
     * never spoken.
     */
    data class Alarm(
        val alertId: String,
        val severity: Int,
        val references: List<String> = emptyList(),
        val rings: Boolean = true,
    ) : ProactiveUrgency {
        init {
            require(alertId.isNotBlank()) { "an alarm must carry the feed's alert id - it is the dedup key" }
        }
    }
}
