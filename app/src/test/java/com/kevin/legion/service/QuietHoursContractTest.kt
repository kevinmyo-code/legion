package com.kevin.legion.service

import com.kevin.legion.service.checkin.CheckInRules
import java.io.File
import java.time.LocalTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The phone stays the gate for the night and the engine is the second fence (sprint 3b T5). Both
 * read ONE list, `server/contracts/voice/v1/quiet_hours.json`, and this suite runs every one of its
 * cases through the phone's own decisions ([ProactiveBus.decideOnHistory], [CheckInRules.isQuiet]),
 * so the two cannot drift: change a window, an exempt category or a flag on one side and this fails
 * until the file and the constants agree. Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class QuietHoursContractTest {
    private val shared = read()

    @Test
    fun `the constants match the shared windows`() {
        val proactive = shared.getJSONObject("windows").getJSONObject("proactive")
        assertEquals(proactive.getInt("start_hour"), ProactiveBus.QUIET_START_HOUR)
        assertEquals(proactive.getInt("end_hour"), ProactiveBus.QUIET_END_HOUR)
        val exempt = (0 until proactive.getJSONArray("exempt_categories").length())
            .map { proactive.getJSONArray("exempt_categories").getString(it) }.toSet()
        assertEquals(exempt, ProactiveBus.QUIET_HOURS_EXEMPT.map { it.key }.toSet())
        assertEquals("exempt_from_quiet_hours", proactive.getString("exempt_flag"))
        val checkIn = shared.getJSONObject("windows").getJSONObject("check_in")
        assertEquals(checkIn.getInt("start_hour"), CheckInRules.QUIET_START_HOUR)
        assertEquals(checkIn.getInt("end_hour"), CheckInRules.QUIET_END_HOUR)
        assertEquals(0, checkIn.getJSONArray("exempt_categories").length())
    }

    @Test
    fun `every shared case gives the same answer on the phone`() {
        val cases = shared.getJSONArray("cases")
        assertTrue("the shared file has cases", cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val time = LocalTime.of(c.getInt("hour"), 30)
            val quiet = when (val kind = c.getString("kind")) {
                "proactive" -> {
                    val category = ProactiveCategory.entries.firstOrNull { it.key == c.getString("category") }
                        ?: error("no category ${c.getString("category")}")
                    val raise = ProactiveRaise(
                        "case_rule", category, "r", "f", "p", exemptFromQuietHours = c.getBoolean("exempt_flag"),
                    )
                    ProactiveBus.decideOnHistory(raise, 0L, null, time) == ProactiveBus.RaiseOutcome.QuietHours
                }
                "check_in" -> CheckInRules.isQuiet(time)
                // A greeting, an opener, `user` and `say` are never fenced: the phone has no window for them.
                else -> false.also { assertTrue(kind in unfenced()) }
            }
            assertEquals(c.getString("name"), c.getBoolean("quiet"), quiet)
        }
    }

    @Test
    fun `the unfenced kinds are the ones the phone has no window for`() {
        assertEquals(setOf("user", "say", "greeting", "opener"), unfenced())
    }

    private fun unfenced(): Set<String> = shared.getJSONArray("unfenced_kinds").let { a ->
        (0 until a.length()).map { a.getString(it) }.toSet()
    }

    private fun read(): JSONObject {
        val path = "server/contracts/voice/v1/quiet_hours.json"
        var dir: File? = File("").absoluteFile
        var found: File? = null
        while (dir != null && found == null) {
            found = File(dir, path).takeIf { it.isFile }
            dir = dir.parentFile
        }
        return JSONObject(checkNotNull(found) { "$path not found" }.readText())
    }
}
