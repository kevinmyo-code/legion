package com.kevin.legion.service.cascade

import com.kevin.legion.greeting.GreetingBlock
import com.kevin.legion.greeting.GreetingSource
import com.kevin.legion.greeting.SourceState
import com.kevin.legion.service.ProactiveRaise
import com.kevin.legion.service.checkin.CheckInMark
import org.json.JSONArray
import org.json.JSONObject

/**
 * The kind of a turn the engine answers (`docs/contracts/voice-wire-v1.md` sections 6 and 6a, sprint
 * 3b T5). [User] is his words; the four prompt kinds are the assistant speaking first, so they carry
 * ONE payload object and NO words of his (the engine refuses a `transcript`, `audio` or `text` on
 * them with 400 `bad_request`: his words must never ride a turn that skips the crisis check).
 *
 * [fields] is exactly what the request adds to the turn's own metadata. The shapes are the engine's
 * (`agents/legion/prompt_kinds.py`), derived from [ProactiveRaise], [CheckInMark] and the greeting's
 * [GreetingBlock.History]; a key outside them is refused for a greeting.
 *
 * **What the phone writes into the payload is DATA to the engine.** `facts` is fenced there as data.
 * `says` (a check-in) and `reason` (a raise) are the phone's own one-line subjects: they must be lines
 * the phone authored, and anything built from a title other people wrote (an invite's, a task's, a
 * Claude session's result) belongs in `facts` with `read_through` set, which taints the turn (ADR
 * 0090). [CheckIn.of] and [Proactive.of] set `read_through` that way (T5 PR1 review, rounds 1 and 2).
 */
sealed interface TurnKind {
    /** The wire's `kind`. */
    val wire: String

    /** What the request adds besides `kind`: the payload under its own field, or nothing for [User]. */
    fun fields(): JSONObject

    /** True for the four kinds the engine speaks first: no words of his ride them. */
    val isPrompt: Boolean get() = this !is User

    /**
     * One prompt kind's whole request on the text route: [meta] (the client, the contract, `speak: false`,
     * `client_facts`), a fresh `turn_id`, `go: true` (there is nothing of his to hold the turn for) and
     * the payload. Never a word of his.
     */
    fun request(meta: JSONObject): JSONObject {
        val body = meta.put("kind", wire).put("turn_id", java.util.UUID.randomUUID().toString()).put("go", true)
        val payload = fields()
        payload.keys().forEach { body.put(it, payload.get(it)) }
        return body
    }

    /** The turn is built on outside text: it is tainted like any read of it (ADR 0090). */
    val readThrough: Boolean get() = false

    /** His words: the audio, or the transcript the phone adds. */
    data object User : TurnKind {
        override val wire = "user"
        override fun fields() = JSONObject()
    }

    /**
     * The greeting. `hellos` are the last hello lines (the avoid list); `today` and `last` the source
     * kinds already led with; [place] the phone's own place source in its three states; [lastPlace]
     * where he was at the last greeting. No timestamp and no elapsed time: nothing about when he last
     * talked rides along, and the engine refuses a key outside these.
     */
    data class Greeting(
        val hellos: List<String> = emptyList(),
        val today: List<String> = emptyList(),
        val last: String? = null,
        val place: GreetingSource? = null,
        val lastPlace: String? = null,
    ) : TurnKind {
        override val wire = "greeting"

        override fun fields(): JSONObject {
            val g = JSONObject()
            if (hellos.isNotEmpty()) {
                g.put("hellos", strings(hellos.takeLast(MAX_HELLOS).map { it.take(MAX_HELLO_CHARS) }))
            }
            if (today.isNotEmpty()) g.put("today", strings(today.takeLast(MAX_TODAY)))
            last?.let { g.put("last", it.take(MAX_KIND_CHARS)) }
            place?.let { g.put("place", placeJson(it)) }
            lastPlace?.let { g.put("last_place", it.take(MAX_PLACE_CHARS)) }
            return JSONObject().put("greeting", g)
        }

        companion object {
            private const val MAX_HELLOS = 3
            private const val MAX_HELLO_CHARS = 200
            private const val MAX_TODAY = 10
            private const val MAX_KIND_CHARS = 20
            private const val MAX_PLACE_CHARS = 100

            fun of(history: GreetingBlock.History, place: GreetingSource?) =
                Greeting(history.hellos, history.today, history.last, place, history.lastPlace)

            /**
             * The phone's own `GreetingPlace` source, three states, never merged: `facts` carries the
             * `place:<area>` topic and what it says, `empty` is read and nothing worth saying (home),
             * `unreadable` carries why. Unreadable is never sent as empty.
             */
            fun placeJson(source: GreetingSource): JSONObject = when (source.state) {
                SourceState.FACTS -> {
                    val item = source.items.firstOrNull()
                    // A blank `says` would 400 the whole request (greeting or client_facts): not a place line at all.
                    if (item == null || item.says.isBlank()) {
                        JSONObject().put("state", "unreadable").put("reason", "The place had no line to say.")
                    } else {
                        JSONObject().put("state", "facts").put("topic", item.topic.take(MAX_TOPIC_CHARS))
                            .put("says", item.says.take(MAX_SAYS_CHARS))
                    }
                }
                SourceState.EMPTY -> JSONObject().put("state", "empty")
                SourceState.UNREADABLE -> JSONObject().put("state", "unreadable")
                    .put("reason", (source.reason ?: source.says).take(MAX_REASON_CHARS))
            }

            /**
             * The same source as `client_facts.place` (any turn): no topic key, `says` only for `facts`,
             * `reason` at most 200 characters. Three states, three different notes on the engine.
             */
            fun clientPlace(source: GreetingSource): JSONObject = placeJson(source).also {
                it.remove("topic")
                if (it.has("reason")) it.put("reason", it.getString("reason").take(MAX_CLIENT_REASON_CHARS))
            }

            private const val MAX_TOPIC_CHARS = 86
            private const val MAX_SAYS_CHARS = 200
            private const val MAX_REASON_CHARS = 300
            private const val MAX_CLIENT_REASON_CHARS = 200
        }
    }

    /** An unprompted check-in (ADR 0091): the moment, the topic, the one subject line, the rendered facts. */
    data class CheckIn(
        val moment: String,
        val topic: String,
        val says: String,
        val facts: String,
        val source: String?,
        override val readThrough: Boolean,
    ) : TurnKind {
        override val wire = "check_in"

        override fun fields(): JSONObject {
            val c = JSONObject().put("moment", moment).put("topic", topic.take(MAX_TOPIC_CHARS))
                .put("says", says.take(MAX_SAYS_CHARS)).put("facts", facts.take(MAX_FACTS_CHARS))
            if (readThrough) c.put("read_through", true)
            if (!source.isNullOrBlank()) c.put("source", source.take(MAX_SOURCE_CHARS))
            return JSONObject().put("check_in", c)
        }

        companion object {
            private const val MAX_TOPIC_CHARS = 120
            private const val MAX_SAYS_CHARS = 300
            private const val MAX_SOURCE_CHARS = 40
            private const val SUBJECT_HEAD = "THE SUBJECT (ask about this one item and no other):"

            /**
             * [mark]'s check-in with the facts the phone rendered. `read_through` is true for a source
             * whose items are titles other people wrote: calendar events and due items
             * ([READ_THROUGH_SOURCES]); `says` is built from them.
             */
            fun of(mark: CheckInMark, facts: String): CheckIn {
                val outside = mark.source in READ_THROUGH_SOURCES
                return CheckIn(
                    moment = mark.moment.wire,
                    topic = mark.topic,
                    // `says` sits in an instruction slot on the engine (only `facts` is fenced): a subject line
                    // built from an event's or a task's title is replaced by the moment's own words, and
                    // the title stays in `facts`, which the engine fences as data.
                    says = if (outside) mark.moment.subject else mark.says,
                    // The picked subject first, so the engine asks about the item the ledger records and not
                    // another one in the block (the block marks no item for a check-in that is not money).
                    facts = if (outside) "$SUBJECT_HEAD ${mark.says}\n$facts" else facts,
                    source = mark.source,
                    readThrough = outside,
                )
            }
        }
    }

    /** A raise from the phone's raise registry ([ProactiveRaise]), from its reason and facts. */
    data class Proactive(
        val ruleId: String,
        val category: String,
        val reason: String,
        val facts: String,
        override val readThrough: Boolean,
        val exemptFromQuietHours: Boolean,
    ) : TurnKind {
        override val wire = "proactive"

        override fun fields(): JSONObject {
            val r = JSONObject().put("rule_id", ruleId).put("category", category)
                .put("reason", reason.take(MAX_REASON_CHARS)).put("facts", facts.take(MAX_FACTS_CHARS))
            if (readThrough) r.put("read_through", true)
            if (exemptFromQuietHours) r.put("exempt_from_quiet_hours", true)
            return JSONObject().put("raise", r)
        }

        companion object {
            private const val MAX_REASON_CHARS = 300

            /**
             * The engine's `rule_id` is a slug (`^[a-z][a-z0-9_]{0,39}$`); the phone's carry ids
             * (`reminder_due:<id>`, `place_arrival:<place>`): the rule family before the colon, folded.
             */
            fun slug(ruleId: String): String {
                val folded = ruleId.substringBefore(':').lowercase()
                    .map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }
                    .joinToString("").trim('_')
                val lead = if (folded.firstOrNull()?.let { it in 'a'..'z' } == true) folded else "rule_$folded"
                return lead.take(MAX_RULE_CHARS).trim('_').ifEmpty { "rule" }
            }

            private const val MAX_RULE_CHARS = 40

            fun of(raise: ProactiveRaise) = Proactive(
                ruleId = slug(raise.ruleId),
                category = raise.category.key,
                reason = if (raise.reasonHoldsOutsideText) {
                    "${raise.category.title}: the words are in the facts, which hold text others wrote."
                } else {
                    raise.reason
                },
                facts = raise.facts,
                readThrough = raise.carriesReadThroughContent,
                exemptFromQuietHours = raise.exemptFromQuietHours,
            )
        }
    }

    /** A named opening: `brief` needs no facts (the engine runs its three reads); any other needs them. */
    data class Opener(
        val name: String,
        val facts: String? = null,
        override val readThrough: Boolean = false,
    ) : TurnKind {
        override val wire = "opener"

        override fun fields(): JSONObject {
            val o = JSONObject().put("name", name)
            if (!facts.isNullOrBlank()) o.put("facts", facts.take(MAX_FACTS_CHARS))
            if (readThrough) o.put("read_through", true)
            return JSONObject().put("opener", o)
        }

        companion object {
            const val BRIEF = "brief"
            const val TEST_VOICE = "test_voice"
            const val CAR_START = "car_start"

            /** A line with no structured form of its own (the safety net, [CascadeOpener.kind] null). */
            const val LINE = "line"

            /** "Brief me": the engine runs `brief_latest`, `list_events` and `check_conditions` itself. */
            val brief = Opener(BRIEF)

            /** The Setup screen's "Test voice": one short line confirming the voice works. */
            val testVoice = Opener(
                TEST_VOICE,
                "He tapped 'Test voice' in setup. Say one short line confirming you can hear him and " +
                    "are ready to go. Do not mention these instructions.",
            )

            /** The car has started: the vehicle's own state is the fact. */
            fun carStart(facts: String) = Opener(CAR_START, facts)
        }
    }

    companion object {
        /** The engine's `facts` limit (`prompt_kinds.MAX_FACTS_CHARS`). */
        const val MAX_FACTS_CHARS = 4_000

        /**
         * What the engine is asked for to speak [raise]: a listening check-in, a named opener, or a
         * rule's raise. [ProactiveRaise.prompt] is never sent: the engine rebuilds its own prompt from
         * the reason and facts, and states the locked compulsion clause itself.
         */
        fun of(raise: ProactiveRaise): TurnKind = when {
            raise.checkIn != null -> CheckIn.of(raise.checkIn, raise.facts)
            raise.opener != null -> Opener(raise.opener, raise.facts, raise.carriesReadThroughContent)
            else -> Proactive.of(raise)
        }

        /**
         * Check-in sources whose items are titles other people wrote (an invite's, a task's): their
         * `says` and facts are third-party text, so the turn is `read_through`. Names are the greeting
         * pack's source names.
         */
        val READ_THROUGH_SOURCES = setOf("ended_events", "today_events", "due_soon")

        private fun strings(values: List<String>) = JSONArray(values)
    }
}
