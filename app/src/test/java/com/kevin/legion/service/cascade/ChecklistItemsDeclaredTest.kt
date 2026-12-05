package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveToolbox
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-04 review: several lines go in with one call only if the phone's model is told it may send them.
 * Read off the declarations the voice loop actually sends ([CascadeRules.declarations]), not the tool's
 * own file. Robolectric for org.json.
 */
@RunWith(RobolectricTestRunner::class)
class ChecklistItemsDeclaredTest {
    private val sent = CascadeRules.declarations(LiveToolbox.declarations())

    private fun declared(name: String): JSONObject =
        (0 until sent.length()).map { sent.getJSONObject(it) }.first { it.getString("name") == name }

    @Test
    fun `the checklist tool the model is sent takes several lines as items`() {
        val props = declared("manage_checklist").getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props.toString(), props.has("items"))
        val items = props.getJSONObject("items")
        assertEquals("array", items.getString("type"))
        assertEquals("string", items.getJSONObject("items").getString("type"))
        assertTrue(items.optString("description").isNotBlank())
    }
}
