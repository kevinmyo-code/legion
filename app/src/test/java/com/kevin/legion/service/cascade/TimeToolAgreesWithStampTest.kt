package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveToolbox
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-04 review, finding 5: a spoken turn carries its own time ([CascadePrompt.STAMP_CLAUSE]), and every
 * tool the voice loop declares must agree: none tells the model to call the time tool before it knows
 * today, and the time tool itself says the stamp answers. Read off the declarations the model is sent.
 * Robolectric for org.json.
 */
@RunWith(RobolectricTestRunner::class)
class TimeToolAgreesWithStampTest {
    private val sent: JSONArray = CascadeRules.declarations(LiveToolbox.declarations())

    /** Every description the model reads: each tool's, each parameter's, each nested one. */
    private fun descriptions(o: Any?): List<String> = when (o) {
        is JSONObject -> o.keys().asSequence().flatMap { k ->
            val v = o.get(k)
            if (k == "description" && v is String) sequenceOf(v) else descriptions(v).asSequence()
        }.toList()
        is JSONArray -> (0 until o.length()).flatMap { descriptions(o.get(it)) }
        else -> emptyList()
    }

    @Test
    fun `no declared tool sends the model to the time tool first`() {
        val told = descriptions(sent)
        assertTrue(told.size > 20)
        val first = Regex("""(?i)call\s+(day\s+)?get_current_time\s+first""")
        for (d in told) assertFalse(d, first.containsMatchIn(d))
    }

    @Test
    fun `the time tool says the turn's stamp is the time now`() {
        val time = descriptions(sent).filter { it.contains("date and time", ignoreCase = true) }
        assertTrue("the time tool is declared", time.isNotEmpty())
        assertTrue(time.toString(), time.any { it.contains("[Said at") })
        // The words the tool names are the stamp's own.
        assertTrue(CascadePrompt.stamp(java.time.ZonedDateTime.now()).startsWith("[Said at "))
    }
}
