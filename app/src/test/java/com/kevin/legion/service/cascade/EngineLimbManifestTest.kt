package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveToolbox
import com.kevin.legion.service.ReadThroughWriteGuard
import com.kevin.legion.service.tools.ToolReads
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The limb manifest the phone uploads (relay contract section 1), pinned tool by tool, and checked
 * against the one source it is built from. The engine trusts the class this app declares, so a wrong
 * class here is a hole the engine does not catch: a new relayed tool fails [pinned] until its class
 * and confirm are decided here. Robolectric for `org.json` and the declarations.
 */
@RunWith(RobolectricTestRunner::class)
class EngineLimbManifestTest {
    private val manifest = EngineLimbManifest.manifest("2026-11-21-test")
    private val tools = manifest.getJSONArray("tools").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private val byName = tools.associateBy { it.getString("name") }

    /** Every relayed tool: its class and who confirms. Changing a row is a decision, not a refactor. */
    private val pinned = mapOf(
        "clock" to ("device" to "limb"),
        "control_music" to ("device" to "limb"),
        "play_music" to ("device" to "limb"),
        "control_volume" to ("device" to "limb"),
        "get_music_queue" to ("device" to "engine"),
        "browse_my_music" to ("device" to "engine"),
        "show_app" to ("device" to "limb"),
        "show_agenda_modal" to ("calendar" to "limb"),
        "show_saved_places" to ("device" to "limb"),
        "navigate" to ("web" to "limb"),
        "change_trip" to ("web" to "limb"),
        "end_trip" to ("place" to "limb"),
        "trip_status" to ("place" to "engine"),
        "get_current_location" to ("web" to "engine"),
        "get_codes" to ("vehicle" to "engine"),
        "read_vehicle_sensor" to ("vehicle" to "engine"),
        "get_vehicle_data" to ("vehicle" to "engine"),
        "clear_codes" to ("vehicle" to "limb"),
        "get_health" to ("vehicle" to "engine"),
        "check_readiness" to ("vehicle" to "engine"),
        "diagnose_codes" to ("vehicle" to "engine"),
        "triage_symptom" to ("vehicle" to "engine"),
    )

    @Test
    fun `every relayed tool has its pinned class and confirm, and nothing else is offered`() {
        // Beside these: the phone-only voice capabilities (T7), pinned in the shared census file.
        assertEquals(pinned.keys + CENSUS.keys, byName.keys)
        for ((name, want) in pinned) {
            val t = byName.getValue(name)
            assertEquals(name, want.first, t.getString("tool_class"))
            assertEquals(name, want.second, t.getString("confirm"))
        }
    }

    @Test
    fun `every relayed tool has the phone's own declaration`() {
        val source = EngineLimbManifest.sourceDeclarations()
        for ((name, t) in byName) {
            val decl = source.getValue(name)
            assertEquals(name, decl.optString("description").take(4000), t.getString("description"))
            assertEquals(name, decl.getJSONObject("parameters").toString(), t.getJSONObject("parameters").toString())
        }
    }

    @Test
    fun `the flags equal the phone's own read list and after-read guard`() {
        for ((name, t) in byName) {
            val read = ToolReads.isRead(name, JSONObject())
            val moment = name in ReadThroughWriteGuard.ALLOWED_AFTER_READ
            assertEquals("$name writes", !read && !moment, t.getBoolean("writes"))
            assertEquals("$name actuates", !read && moment, t.getBoolean("actuates"))
            val outside = t.getString("tool_class") in OUTSIDE || name in LiveToolbox.EPISODIC_EXCLUDED_TOOLS
            assertEquals("$name read_through", outside, t.getBoolean("read_through"))
        }
    }

    /**
     * Every tool that acts and is NOT held for his yes on the engine, with the reason it may skip
     * the hold. Changing a row is a decision: a new acting tool must name its reason here, and the
     * assertion below is not relaxed for a new name.
     */
    private val limbConfirmed = mapOf(
        // The phone runs its own gate.
        "clear_codes" to "its own read-back and his heard yes (ClearCodesVoiceGate)",
        "place_call" to "its own two-step: confirmed=false reads the name or digits back, confirmed=true dials; " +
            "the flag is the model's, not a heard yes (the phone's own loop trusts it the same way)",
        "activate_garage" to "its own two-step, the same model-flag shape as place_call",
        // A moment's action he asked for in the same breath, no state that lasts.
        "clock" to "moment", "control_music" to "moment", "play_music" to "moment",
        "control_volume" to "moment", "show_app" to "moment", "show_agenda_modal" to "moment",
        "show_saved_places" to "moment", "navigate" to "moment", "change_trip" to "moment",
        "end_trip" to "moment",
        "answer_call" to "moment: a ringing call, and a later-turn hold would outlast the ringing",
        "decline_call" to "moment: the same",
        "books" to "moment: opens the reader",
        // A small durable write he asked for in the same breath, undone by hand on the same screens.
        "set_reminder" to "asked in the same breath; the Calendar day view shows and edits it by hand",
        "start_voice_note" to "asked in the same breath (ADR 0041: a recording he deliberately starts)",
        "stop_voice_note" to "asked in the same breath; it only ends and saves a recording",
    )

    @Test
    fun `a write or action the phone does not gate itself waits for his yes on the engine`() {
        for ((name, t) in byName) {
            val acts = t.getBoolean("writes") || t.getBoolean("actuates")
            if (acts) assertTrue("$name acts: confirm limb only with a reason on record", name in limbConfirmed)
            val limb = t.getString("confirm") == "limb"
            if (limb) assertTrue("$name is limb-confirmed with no reason on record", name in limbConfirmed)
        }
        val orphans = limbConfirmed.keys - byName.keys
        assertEquals("a reason on record for a tool nobody relays", emptySet<String>(), orphans)
    }

    @Test
    fun `the phone-only voice tools are exactly the census the engine's test reads, flag for flag`() {
        // The flags are derived from the phone's own lists (the flags test); this pins the result by
        // name, in the file the engine's test reads too, so a list edit that would turn a call into
        // a write, or a read into an action, is seen on both sides.
        for ((name, want) in CENSUS) {
            val t = byName.getValue(name)
            for (key in listOf("tool_class", "confirm")) {
                assertEquals("$name $key", want.getString(key), t.getString(key))
            }
            for (key in listOf("writes", "actuates", "read_through")) {
                assertEquals("$name $key", want.getBoolean(key), t.getBoolean(key))
            }
            assertEquals("$name needs", want.getJSONArray("needs").toString(), t.getJSONArray("needs").toString())
        }
        // None reads outside text, so none taints the turn (a contact name is his own data; a
        // `contacts` class on place_call would refuse the second step of its own confirm).
        for ((name, want) in CENSUS) assertFalse("$name read_through", want.getBoolean("read_through"))
    }

    @Test
    fun `what the census says is not relayed is not offered`() {
        val gone = SHARED_CENSUS.getJSONObject("not_relayed")
        assertEquals(setOf("look", "watch"), gone.keys().asSequence().toSet())
        for (name in gone.keys()) assertFalse("$name is relayed", name in byName)
    }

    @Test
    fun `look is not relayed, and no relayed tool needs a Live session`() {
        assertFalse("look streams frames into a Live session; the engine has no frame path", "look" in byName)
        for (name in byName.keys) assertFalse(name, name in LiveToolbox.VOICE_SESSION_TOOLS)
    }

    @Test
    fun `no mail, message or unknown class is offered, and no outside-sounding name hides behind a plain class`() {
        for ((name, t) in byName) {
            assertFalse("$name is mail-class", name in ENGINE_MAIL_CLASS || MAIL_NAME.containsMatchIn(name))
            assertFalse("$name reads mail on the phone", name in MAIL_ON_PHONE)
            val cls = t.getString("tool_class")
            assertTrue("$name has an unknown class $cls", cls in PLAIN || cls in OUTSIDE)
            if (OUTSIDE_NAME.containsMatchIn(name)) assertTrue("$name sounds outside", cls in OUTSIDE)
            if (name in OUTSIDE_ACTIONS) assertTrue("$name is outside by the engine's word", cls in OUTSIDE)
        }
    }

    @Test
    fun `the manifest is the engine's shape and well under its size caps`() {
        assertEquals(1, manifest.getInt("contract_version"))
        assertEquals("phone", manifest.getString("kind"))
        // Which brain answers is the member's setting on the engine (ticket 04), never the upload's.
        assertFalse(manifest.has("brain_asked"))
        val bytes = manifest.toString().toByteArray(Charsets.UTF_8).size
        assertTrue("manifest $bytes bytes", bytes < MANIFEST_CEILING)
        for (t in tools) {
            assertTrue(t.getString("name").matches(Regex("^[a-z][a-z0-9_]{0,63}$")))
            assertTrue(t.getString("description").length <= 4000)
            assertTrue(t.getLong("deadline_ms") in 500L..120_000L)
            val needs = t.getJSONArray("needs")
            for (i in 0 until needs.length()) assertTrue(needs.getString(i) in setOf("screen", "unlock", "parked"))
        }
    }

    @Test
    fun `building the manifest leaves the phone loop's own tool list as it was`() {
        val before = LiveToolbox.declarations().toString()
        EngineLimbManifest.manifest("x")
        assertEquals(before, LiveToolbox.declarations().toString())
    }

    @Test
    fun `every relayed tool's schema is one the argument check can read, so fail-closed refuses nothing real`() {
        val known = setOf("string", "integer", "number", "boolean", "object", "array")
        fun walk(name: String, prop: JSONObject) {
            val type = prop.optString("type").lowercase()
            assertTrue("$name has type '$type'", type in known)
            prop.optJSONObject("properties")?.let { p -> p.keys().forEach { walk("$name.$it", p.getJSONObject(it)) } }
            if (type == "array") walk("$name[]", checkNotNull(prop.optJSONObject("items")) { "$name has no items" })
        }
        for ((name, t) in byName) {
            val params = t.getJSONObject("parameters")
            params.optJSONObject("properties")?.let { p -> p.keys().forEach { walk("$name.$it", p.getJSONObject(it)) } }
        }
    }

    @Test
    fun `the phone's class sets are the engine's, from the one shared file`() {
        assertEquals(PLAIN, EngineLimbManifest.PLAIN_CLASSES)
        assertEquals(OUTSIDE, EngineLimbManifest.OUTSIDE_CLASSES)
        assertEquals("one round of relayed calls", 4, SHARED.getInt("max_calls_per_round"))
    }

    private companion object {
        /**
         * The engine's own rule file (`server/contracts/limb/v1/tool_classes.json`, read by
         * `agents/legion/relay.py` at import): one list both suites read, never a hand-kept copy.
         */
        val SHARED: JSONObject = readContract("tool_classes.json")

        private fun readContract(file: String): JSONObject {
            val path = "server/contracts/limb/v1/$file"
            var dir: java.io.File? = java.io.File("").absoluteFile
            var found: java.io.File? = null
            while (dir != null && found == null) {
                found = java.io.File(dir, path).takeIf { it.isFile }
                dir = dir.parentFile
            }
            return JSONObject(checkNotNull(found) { "$path not found" }.readText())
        }

        /** The phone-only voice tools (T7), `contracts/limb/v1/phone_only_tools.json`: one file, both suites. */
        val SHARED_CENSUS: JSONObject = readContract("phone_only_tools.json")

        val CENSUS: Map<String, JSONObject> = SHARED_CENSUS.getJSONArray("tools").let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.associateBy { it.getString("name") }
        }

        fun list(key: String): Set<String> =
            SHARED.getJSONArray(key).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }

        /** A name matches a word when the word is a whole underscore-separated part of it (the file's rule). */
        fun words(key: String) = Regex(
            "(^|_)(" + list(key).joinToString("|") { Regex.escape(it) } + ")(_|$)",
            RegexOption.IGNORE_CASE,
        )

        val PLAIN = list("plain_classes")
        val OUTSIDE = list("outside_classes")
        val ENGINE_MAIL_CLASS = list("mail_class_names")
        val MAIL_NAME = words("mail_name_words")
        val OUTSIDE_NAME = words("outside_name_words")
        val OUTSIDE_ACTIONS = list("outside_actions")

        /** The phone's own mail-reading tools (`ToolReads`): never relayed. */
        val MAIL_ON_PHONE = setOf(
            "ask_mail", "search_mail", "read_mail", "get_sitrep", "track_package", "flight_status",
        )

        /** Far under the engine's 256 KiB `MAX_MANIFEST_BYTES`: a relayed subset is small. */
        const val MANIFEST_CEILING = 64 * 1024
    }
}
