package com.kevin.legion.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The same cases as the engine's `server/tests/test_write_intent.py`, read from ONE shared file
 * (`write-intent-cases.json` in test resources) so the second copy of the rule cannot drift
 * unseen (#558 review). Misses are pinned, not fixed; the file marks each one.
 */
class WriteIntentTest {

    @Test
    fun `every shared case agrees with the rule`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("write-intent-cases.json")
            ?: error("write-intent-cases.json missing from test resources")
        val cases = JSONObject(stream.bufferedReader().readText()).getJSONArray("cases")
        assertTrue("the shared list is not empty", cases.length() > 0)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val words = if (case.isNull("words")) null else case.getString("words")
            assertEquals(words, case.getBoolean("asks"), WriteIntent.asksForChange(words))
        }
    }
}
