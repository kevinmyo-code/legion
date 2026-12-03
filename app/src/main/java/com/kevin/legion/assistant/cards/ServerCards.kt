package com.kevin.legion.assistant.cards

import com.kevin.legion.board.LabJson
import org.json.JSONArray
import org.json.JSONObject

/**
 * The engine's own cards (`server/engine_mcp/cards.py`), read from an `ask_engine` result's
 * `_meta.card`. The engine built them from its rows, never from model text, so the phone draws them
 * as they are. The engine writes the shared format in snake_case (`card`, `all_day`,
 * `mileage_as_of`, `next_service`, `total_ms`, `list_name`) and the camelCase spelling is read too.
 * Additive fields: timeline items' `date` and the car's `parts`. A car card with no `parts` (an
 * engine from before them) read all three parts. Anything unreadable is no card.
 */
object ServerCards {

    /** The wire `key` rule (`cards.py` KEY_RE): lower-case words, digits and `: _ / -`, 1 to 60. */
    private val KEY = Regex("^[a-z0-9:_/-]{1,60}$")

    /** A bad key drops the key, never the card (the engine's `safe()` does the same). */
    fun parse(card: JSONObject): ConversationCard? = parseKind(card)?.let { parsed ->
        card.str("key")?.takeIf { KEY.matches(it) }?.let { withKey(parsed, it) } ?: parsed
    }

    private fun withKey(card: ConversationCard, key: String): ConversationCard = when (card) {
        is ConversationCard.Bars -> card.copy(key = key)
        is ConversationCard.Timeline -> card.copy(key = key)
        is ConversationCard.Car -> card.copy(key = key)
        is ConversationCard.Steps -> card.copy(key = key)
        is ConversationCard.Checklist -> card.copy(key = key)
        is ConversationCard.Readings -> card.copy(key = key)
        is ConversationCard.StatusList -> card.copy(key = key)
        is ConversationCard.Trend -> card.copy(key = key)
        is ConversationCard.Lab -> card.copy(key = key)
    }

    private fun parseKind(card: JSONObject): ConversationCard? = runCatching {
        when (card.optString("card").ifBlank { card.optString("kind") }) {
            "bars" -> bars(card)
            "timeline" -> timeline(card)
            "car" -> car(card)
            "steps" -> steps(card)
            "checklist" -> checklist(card)
            "readings" -> GeneralCards.readings(card)
            "status_list" -> GeneralCards.statusList(card)
            "trend" -> GeneralCards.trend(card)
            "lab" -> ConversationCard.Lab(card.getString("title"), LabJson.parse(card), note = card.str("note"))
            else -> null
        }
    }.getOrNull()

    private fun JSONObject.str(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k -> if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotBlank() } else null }

    private fun JSONObject.long(vararg keys: String): Long? =
        keys.firstNotNullOfOrNull { k -> if (has(k) && !isNull(k)) optLong(k) else null }

    private fun JSONObject.list(key: String): List<JSONObject> =
        (optJSONArray(key) ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }

    private fun bars(c: JSONObject) = ConversationCard.Bars(
        title = c.getString("title"),
        unit = c.optString("unit"),
        points = c.list("points").map { p ->
            val flag = CardFlag.entries.firstOrNull { it.wire == p.str("flag") }
            BarPoint(p.getString("label"), p.getLong("value"), flag)
        },
        more = c.optInt("more"),
        scope = c.str("scope"),
        period = c.str("period"),
        note = c.str("note"),
    )

    private fun timeline(c: JSONObject) = ConversationCard.Timeline(
        title = c.getString("title"),
        date = c.getString("date"),
        zone = c.getString("zone"),
        items = c.list("items").map { i ->
            TimelineItem(
                start = i.str("start"),
                end = i.str("end"),
                allDay = i.optBoolean("all_day", i.optBoolean("allDay")),
                title = i.optString("title"),
                kind = TimelineKind.entries.firstOrNull { it.wire == i.optString("kind") } ?: TimelineKind.EVENT,
                date = i.str("date"),
            )
        },
        more = c.optInt("more"),
        scope = c.str("scope"),
        period = c.str("period"),
        note = c.str("note"),
    )

    private fun car(c: JSONObject): ConversationCard.Car {
        val parts = c.optJSONObject("parts")?.let { p ->
            p.keys().asSequence().mapNotNull { k -> CarPart.of(k)?.let { it to p.optString(k) } }.toMap()
        } ?: CarPart.entries.associateWith { "" }
        // With no parts the engine's `note` covers the whole card; with parts it is their join.
        val extra = c.str("note").takeIf { c.optJSONObject("parts") == null }
        return ConversationCard.Car(
            title = c.getString("title"),
            name = c.str("name") ?: c.getString("title"),
            mileage = c.long("mileage")?.toInt(),
            mileageAsOf = c.str("mileage_as_of", "mileageAsOf"),
            nextService = (c.optJSONObject("next_service") ?: c.optJSONObject("nextService"))?.let { n ->
                NextServiceDue(
                    label = n.getString("label"),
                    dueMiles = n.long("due_miles", "dueMiles")?.toInt(),
                    dueDate = n.str("due_date", "dueDate"),
                    estimate = n.optBoolean("estimate", true),
                )
            },
            recalls = c.list("recalls").map { Recall(it.optString("summary")) },
            codes = c.list("codes").map { TroubleCode(it.optString("code"), it.str("meaning")) },
            parts = parts,
            scope = c.str("scope"),
            period = c.str("period"),
            extraNote = extra,
        )
    }

    private fun steps(c: JSONObject) = ConversationCard.Steps(
        title = c.getString("title"),
        name = c.str("name") ?: c.getString("title"),
        items = c.list("items").map { s ->
            StepItem(
                label = s.getString("label"),
                status = StepStatus.entries.firstOrNull { it.wire == s.optString("status") } ?: StepStatus.FAILED,
                ms = s.long("ms"),
            )
        },
        totalMs = c.long("total_ms", "totalMs"),
        scope = c.str("scope"),
        period = c.str("period"),
        note = c.str("note"),
    )

    private fun checklist(c: JSONObject) = ConversationCard.Checklist(
        title = c.getString("title"),
        listName = c.str("list_name", "listName") ?: c.getString("title"),
        items = c.list("items").map { ChecklistLine(it.optString("text"), it.optBoolean("done")) },
        more = c.optInt("more"),
        scope = c.str("scope"),
        period = c.str("period"),
        note = c.str("note"),
    )
}
