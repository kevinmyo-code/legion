package com.kevin.legion.service.cascade

import com.kevin.legion.service.GeminiLiveSession
import com.kevin.legion.service.LiveToolbox
import com.kevin.legion.service.ReadThroughWriteGuard
import com.kevin.legion.service.tools.ToolReads
import org.json.JSONArray
import org.json.JSONObject

/**
 * What this phone tells the engine it can run for it (`POST /api/agents/limb`, relay contract
 * section 1), built from ONE source: [RELAYED] names the tools and the two facts only a person can
 * decide (what kind of text a result is, and who confirms); every other flag is derived from the
 * lists the phone's own guards already use, so the manifest and the guards cannot drift:
 * - `writes` / `actuates`: not a read by [ToolReads]; a moment's action the after-read guard
 *   allows ([ReadThroughWriteGuard.ALLOWED_AFTER_READ]) is `actuates`, anything else lasts: `writes`;
 * - `read_through`: an outside class, or a tool the phone already treats as outside text
 *   ([LiveToolbox.EPISODIC_EXCLUDED_TOOLS]);
 * - `description` / `parameters`: the tool's own declaration ([LiveToolbox.sourceDeclarations]).
 *
 * Names are RESOLVED tool names, never the cascade's folded action tools: the flags above, the
 * read-through guard and `TestTurnPolicy` all key on resolved names, and a folded tool mixes reads,
 * writes and mail in one name, which one set of flags cannot describe truthfully.
 *
 * Deny by default, as on the engine (`relay.relayable`): a tool not in [RELAYED] is never offered.
 * The household's data (to-dos, calendar, money, body, records, memory) is not relayed: the engine
 * has its own twins over Postgres. Mail and messages never are (ticket 05).
 */
internal object EngineLimbManifest {
    const val DEVICE = "device"
    const val VEHICLE = "vehicle"
    const val PLACE = "place"
    const val WEB = "web"
    const val CALENDAR = "calendar"

    /** The engine's `relay.PLAIN_CLASSES` and `relay.OUTSIDE_CLASSES`. */
    val PLAIN_CLASSES = setOf(DEVICE, VEHICLE, PLACE, "household")
    val OUTSIDE_CLASSES = setOf(
        WEB, CALENDAR, "notifications", "contacts", "clipboard", "screen_text", "camera", "files",
    )

    /** `confirm: limb`: the phone runs its own gate, or the action is one he plainly asked for now. */
    const val LIMB = "limb"

    /** `confirm: engine`: the engine asks him first (a read never needs it). */
    const val ENGINE = "engine"

    data class Relay(
        val toolClass: String,
        val confirm: String,
        val needs: List<String> = emptyList(),
        val deadlineMs: Long = EngineEventParse.DEFAULT_DEADLINE_MS,
    )

    private val SCREEN = listOf("screen", "unlock")

    /**
     * The relayed tools, by resolved name. Classes:
     * - `device`: the phone's own state (timers, music, volume, its screens);
     * - `vehicle`: the car through the OBD adapter;
     * - `place`: the phone's own trip state;
     * - `calendar`: his agenda on screen carries invites other people wrote (outside text);
     * - `web`: map search results (a destination or the place he is at is named by a map service,
     *   text other people wrote): every call taints the turn.
     * - the phone-only voice capabilities relayed for the engine brain (Sprint 3b T7, ruled
     *   2026-12-02), all `device` (his own phone's state; a ringing call, his own contacts and his
     *   own recordings are not outside text, and a `contacts` class would taint the turn and refuse
     *   the second step of `place_call` in its own carry turn). `look` is NOT here: it streams
     *   frames into a Live session and the engine has no frame path.
     * `confirm: limb` on every write or action the phone gates or he asked for in the same breath:
     * timers, music, volume, navigation, the screens, and clear codes (its own read-back and his
     * voiced yes, `ClearCodesVoiceGate`). The new write rows say which of the two each is in
     * `EngineLimbManifestTest.limbConfirmed`. `place_call` and `activate_garage` are `confirm: ENGINE`
     * (Kevin, 2026-12-02): the engine holds the call (`guards.hold_for_yes`) until he has heard
     * who or what and said yes in a LATER turn, so the gate is code and not the model's `confirmed`
     * flag; the engine sets `confirmed=true` itself on the released call (`relay.HELD_TWO_STEP`).
     */
    val RELAYED: Map<String, Relay> = linkedMapOf(
        "clock" to Relay(DEVICE, LIMB),
        "control_music" to Relay(DEVICE, LIMB),
        "play_music" to Relay(DEVICE, LIMB),
        "control_volume" to Relay(DEVICE, LIMB),
        "get_music_queue" to Relay(DEVICE, ENGINE),
        "browse_my_music" to Relay(DEVICE, ENGINE),
        "show_app" to Relay(DEVICE, LIMB, SCREEN),
        "show_agenda_modal" to Relay(CALENDAR, LIMB, SCREEN),
        "show_saved_places" to Relay(DEVICE, LIMB, SCREEN),
        "navigate" to Relay(WEB, LIMB, listOf("screen")),
        "change_trip" to Relay(WEB, LIMB, listOf("screen")),
        "end_trip" to Relay(PLACE, LIMB),
        "trip_status" to Relay(PLACE, ENGINE),
        "get_current_location" to Relay(WEB, ENGINE),
        "get_codes" to Relay(VEHICLE, ENGINE),
        "read_vehicle_sensor" to Relay(VEHICLE, ENGINE),
        "get_vehicle_data" to Relay(VEHICLE, ENGINE),
        "clear_codes" to Relay(VEHICLE, LIMB),
        // Sprint 3b T7 prerequisite (Kevin, 2026-12-02): the car tools that need the LIVE OBD link
        // are relayed; the ones that read only stored history are the engine's own twins
        // (`server/agents/legion/car_twins.py`: get_code_history, get_trend, get_mpg,
        // check_cold_start), so they are NOT here. A diagnosis or triage reads the link, then runs a
        // sub-agent on the phone, so it gets a longer deadline than a plain read.
        "get_health" to Relay(VEHICLE, ENGINE),
        "check_readiness" to Relay(VEHICLE, ENGINE),
        "diagnose_codes" to Relay(VEHICLE, ENGINE, deadlineMs = SUB_AGENT_DEADLINE_MS),
        "triage_symptom" to Relay(VEHICLE, ENGINE, deadlineMs = SUB_AGENT_DEADLINE_MS),
        // A call that is ringing now: no `needs` (a ringing phone may be locked, and an ENGINE hold
        // would wait for a yes in a later turn, after the ringing ended). Both are in the phone's
        // `ReadThroughWriteGuard.ALLOWED_AFTER_READ`, so both are `actuates`.
        "answer_call" to Relay(DEVICE, LIMB),
        "decline_call" to Relay(DEVICE, LIMB),
        "place_call" to Relay(DEVICE, ENGINE),
        "activate_garage" to Relay(DEVICE, ENGINE),
        "set_reminder" to Relay(DEVICE, LIMB),
        "start_voice_note" to Relay(DEVICE, LIMB),
        "stop_voice_note" to Relay(DEVICE, LIMB),
        "read_voice_note" to Relay(DEVICE, ENGINE),
        "list_voice_notes" to Relay(DEVICE, ENGINE),
        // `status` only reads, but the flags are derived from the name with no arguments, so the tool
        // counts as acting; `open` and `continue` bring the reader up on the screen.
        "books" to Relay(DEVICE, LIMB),
    )

    /** A relayed tool that asks a phone sub-agent (a second model call) after reading the link. */
    private const val SUB_AGENT_DEADLINE_MS = 60_000L

    /** One tool of the manifest, as the engine's `LimbToolSerializer` takes it. */
    data class Tool(
        val name: String,
        val relay: Relay,
        val writes: Boolean,
        val actuates: Boolean,
        val readThrough: Boolean,
    )

    /** [name]'s flags, derived (class doc). */
    fun tool(name: String, relay: Relay): Tool {
        val read = ToolReads.isRead(name, JSONObject())
        val moment = name in ReadThroughWriteGuard.ALLOWED_AFTER_READ
        return Tool(
            name = name,
            relay = relay,
            writes = !read && !moment,
            actuates = !read && moment,
            readThrough = relay.toolClass in OUTSIDE_CLASSES || GeminiLiveSession.isEpisodicExcludedTool(name),
        )
    }

    fun tools(): List<Tool> = RELAYED.map { (name, relay) -> tool(name, relay) }

    /**
     * What this phone offers for one conversation: the upload body, and the tools and their
     * parameter schemas as sent, which are all the phone will ever run for the engine
     * ([EngineCallGate]). A relayed name with no declaration of its own is left out.
     */
    class Offer(val json: JSONObject, val tools: Map<String, Tool>, val params: Map<String, JSONObject>)

    fun offer(appVersion: String, declarations: Map<String, JSONObject> = sourceDeclarations()): Offer {
        val sent = tools().filter { declarations.containsKey(it.name) }
        val params = sent.associate { t ->
            t.name to (declarations.getValue(t.name).optJSONObject("parameters") ?: JSONObject())
        }
        val list = JSONArray()
        for (t in sent) {
            list.put(
                JSONObject()
                    .put("name", t.name)
                    .put("description", describe(declarations.getValue(t.name)))
                    .put("parameters", params.getValue(t.name))
                    .put("writes", t.writes)
                    .put("read_through", t.readThrough)
                    .put("actuates", t.actuates)
                    .put("needs", JSONArray(t.relay.needs))
                    .put("confirm", t.relay.confirm)
                    .put("deadline_ms", t.relay.deadlineMs)
                    .put("tool_class", t.relay.toolClass),
            )
        }
        val json = JSONObject()
            .put("contract_version", EngineBrainRules.CONTRACT_VERSION)
            .put("kind", "phone")
            .put("app_version", appVersion.take(MAX_APP_VERSION_CHARS))
            // No `brain_asked`: which brain answers is the member's setting on the engine
            // (`/api/agents/brain`, ticket 04), never something a device asserts on upload.
            .put("tools", list)
            .put("streams", JSONArray())
        return Offer(json, sent.associateBy { it.name }, params)
    }

    private fun describe(declaration: JSONObject): String =
        declaration.optString("description").take(MAX_DESCRIPTION_CHARS)

    /** The upload body alone ([offer]). */
    fun manifest(appVersion: String, declarations: Map<String, JSONObject> = sourceDeclarations()): JSONObject =
        offer(appVersion, declarations).json

    fun sourceDeclarations(): Map<String, JSONObject> {
        val all = LiveToolbox.sourceDeclarations()
        return (0 until all.length()).mapNotNull { all.optJSONObject(it) }.associateBy { it.optString("name") }
    }

    /** The engine's `limbs.MAX_DESCRIPTION_CHARS` and `app_version` length. */
    const val MAX_DESCRIPTION_CHARS = 4000
    const val MAX_APP_VERSION_CHARS = 64
}
