package com.kevin.legion.service

import com.kevin.legion.checklists.ChecklistController
import com.kevin.legion.testutil.RoomTestReset
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * `manage_checklist add` with several lines in one call (12-04): every line goes in, in his order, at
 * the next positions on the list, and the result names what went in and what did not. Made-up lists
 * and items.
 */
@RunWith(RobolectricTestRunner::class)
class ChecklistSeveralLinesTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() = runBlocking {
        RoomTestReset.resetCarDatabaseSingleton()
        dispatch(JSONObject().put("action", "create").put("list", "Errands"))
        Unit
    }

    @After
    fun tearDown() = RoomTestReset.drainArchDiskIoPool()

    private fun dispatch(args: JSONObject) = runBlocking { LiveToolbox.dispatch(context, "manage_checklist", args)!! }

    private fun add(vararg items: String) =
        dispatch(JSONObject().put("action", "add").put("list", "Errands").put("items", JSONArray(items.toList())))

    private fun lines() = runBlocking {
        val list = ChecklistController.allChecklists(context).first { it.name == "Errands" }
        ChecklistController.itemsFor(context, list.id).sortedBy { it.sortOrder }.map { it.text }
    }

    @Test
    fun `three lines in one call all go in, in order, after what was there`() {
        dispatch(JSONObject().put("action", "add").put("list", "Errands").put("text", "stamps"))
        val r = add("tent pegs", "lamp oil", "rope")
        assertTrue(r.toString(), r.getBoolean("success"))
        assertEquals(listOf("stamps", "tent pegs", "lamp oil", "rope"), lines())
        assertEquals("tent pegs, lamp oil and rope", r.getString("item"))
        assertEquals("Errands", r.getString("list"))
        assertEquals(3, r.getInt("added_count"))
        assertFalse(r.has("not_added"))
    }

    @Test
    fun `a line that names nothing does not go in, and the result says which`() {
        val r = add("tent pegs", "it", "rope")
        assertTrue(r.getBoolean("success"))
        assertEquals(listOf("tent pegs", "rope"), lines())
        assertEquals("tent pegs and rope", r.getString("item"))
        val missed = r.getJSONArray("not_added")
        assertEquals(1, missed.length())
        assertEquals("it", missed.getJSONObject(0).getString("item"))
        assertTrue(r.getString("message"), r.getString("message").contains("Not added: \"it\" names nothing"))
    }

    @Test
    fun `when no line goes in, nothing is claimed`() {
        val r = add("it", "that")
        assertFalse(r.getBoolean("success"))
        assertTrue(r.optBoolean("needs_answer"))
        assertTrue(r.getString("message"), r.getString("message").startsWith("Nothing was added to \"Errands\""))
        assertEquals(emptyList<String>(), lines())
    }

    @Test
    fun `repeats and blanks are dropped, and text rides along with items`() {
        val r = dispatch(
            JSONObject().put("action", "add").put("list", "Errands")
                .put("items", JSONArray(listOf("rope", " ", "Rope"))).put("text", "lamp oil"),
        )
        assertTrue(r.getBoolean("success"))
        assertEquals(listOf("rope", "lamp oil"), lines())
    }

    @Test
    fun `an entry that is not text is refused as that line and never stored`() {
        // 12-04 review, N8: a number or an object in `items` was stored as its JSON text.
        val items = JSONArray().put("rope").put(42).put(JSONObject().put("name", "lamp oil"))
        val r = dispatch(JSONObject().put("action", "add").put("list", "Errands").put("items", items))
        assertTrue(r.toString(), r.getBoolean("success"))
        assertEquals(listOf("rope"), lines())
        assertEquals("rope", r.getString("item"))
        val missed = r.getJSONArray("not_added")
        assertEquals(2, missed.length())
        for (i in 0 until missed.length()) {
            assertEquals("is not text", missed.getJSONObject(i).getString("why"))
            assertTrue(missed.getJSONObject(i).getBoolean("unclear"))
        }
        // Not understood: the model's question about it is kept for him.
        assertTrue(r.optBoolean("needs_answer"))
    }

    @Test
    fun `only entries that are not text - nothing goes in and nothing is claimed`() {
        val r = dispatch(
            JSONObject().put("action", "add").put("list", "Errands").put("items", JSONArray().put(7).put(JSONObject())),
        )
        assertFalse(r.getBoolean("success"))
        assertTrue(r.getString("message"), r.getString("message").startsWith("Nothing was added to \"Errands\""))
        assertEquals(emptyList<String>(), lines())
    }

    @Test
    fun `an add with no lines names items in its refusal`() {
        // 12-04 review, N7: the refusal named only `text`, though `items` is how several lines go in.
        val r = dispatch(JSONObject().put("action", "add").put("list", "Errands").put("items", JSONArray()))
        assertFalse(r.getBoolean("success"))
        assertTrue(r.getString("message"), r.getString("message").contains("\"items\""))
        assertEquals(emptyList<String>(), lines())
    }

    @Test
    fun `a long list is counted in the line, never cut`() {
        val r = add("tent pegs", "lamp oil", "rope", "spare batteries", "sleeping bag liner", "insect spray")
        assertEquals("6 items", r.getString("item"))
        assertEquals(6, lines().size)
    }
}
