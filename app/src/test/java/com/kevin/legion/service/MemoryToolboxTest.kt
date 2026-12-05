package com.kevin.legion.service

import com.kevin.legion.memory.FakeMemberMemoryBackend
import com.kevin.legion.memory.FakeMemberMemoryBackend.Companion.NOW
import com.kevin.legion.memory.FakeMemberMemoryBackend.Companion.memory
import com.kevin.legion.memory.InMemoryMemoryCache
import com.kevin.legion.memory.MemoryController
import com.kevin.legion.memory.MemoryOutcome
import com.kevin.legion.memory.MemoryWording
import com.kevin.legion.memory.PendingReview
import com.kevin.legion.service.cascade.RouterReads
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.LocalDate

/**
 * memory-and-vault ticket 09: the `memory` tool's words for each action, success and failure.
 * Robolectric for `org.json`, which is stubbed in a plain JVM test.
 */
@RunWith(RobolectricTestRunner::class)
class MemoryToolboxTest {

    private val context = RuntimeEnvironment.getApplication()
    private val offline = MemoryOutcome.Unreachable("No engine address saved on this device yet - nothing was sent.")

    private fun install(backend: FakeMemberMemoryBackend, cache: InMemoryMemoryCache = InMemoryMemoryCache()) {
        MemoryToolbox.controllerFactory = { MemoryController(backend, cache, now = { NOW }) }
    }

    private fun call(args: String, touched: Boolean = false): JSONObject = runBlocking {
        MemoryToolbox.dispatch(context, "memory", JSONObject(args), touched)!!
    }

    @After
    fun reset() {
        MemoryToolbox.controllerFactory = MemoryController::forContext
    }

    @Test
    fun `another tool's name falls through`() = runBlocking {
        assertEquals(null, MemoryToolbox.dispatch(context, "books", JSONObject(), false))
    }

    @Test
    fun `recall carries ids, the engine as source and the use note`() {
        install(FakeMemberMemoryBackend(mutableListOf(memory("m1", "Wife is Mia, she likes orchids"))))
        val out = call("""{"action":"recall","query":"wife gift"}""")
        assertTrue(out.getBoolean("success"))
        assertEquals("engine", out.getString("source"))
        assertEquals("m1", out.getJSONArray("memories").getJSONObject(0).getString("id"))
        assertTrue(out.getJSONArray("memories").getJSONObject(0).getString("said").contains("orchids"))
        assertEquals(LiveToolbox.RECALL_USE_NOTE, out.getString("how_to_use"))
    }

    @Test
    fun `a recalled row a review names carries the flag, and a plain row is unchanged`() {
        val plain = memory("m1", "Sam's pharmacy is Maple Pharmacy")
        val flagged = plain.copy(pendingReview = PendingReview(7, "merge", "one row for the pharmacy"))
        assertEquals(MemoryToolbox.said(plain) + " (a review suggests: one row for the pharmacy; " +
            "confirm on the Memory screen)", MemoryToolbox.said(flagged))
        assertFalse(MemoryToolbox.said(plain).contains("review"))
        install(FakeMemberMemoryBackend(mutableListOf(flagged)))
        val out = call("""{"action":"recall","query":"pharmacy"}""")
        assertTrue(out.getJSONArray("memories").getJSONObject(0).getString("said").contains("a review suggests"))
        assertEquals(MemoryToolbox.REVIEW_FLAG_NOTE, out.getString("review_note"))
        install(FakeMemberMemoryBackend(mutableListOf(plain)))
        assertFalse(call("""{"action":"recall","query":"pharmacy"}""").has("review_note"))
    }

    @Test
    fun `each recalled row says how it was learned`() {
        install(
            FakeMemberMemoryBackend(
                mutableListOf(
                    memory("asked", "Mia likes orchids", source = "phone"),
                    memory("chat", "Mia likes orchids in white", source = "consolidation", fromConversation = "log-1"),
                    memory("hand", "Mia likes orchids from the market", source = "manual"),
                    memory("claude", "Mia likes orchids, per Claude", source = "claude"),
                    memory("web", "Mia likes orchids, said on the web", source = "web"),
                ),
            ),
        )
        val rows = call("""{"action":"recall","query":"orchids"}""").getJSONArray("memories")
        val said = (0 until rows.length())
            .map { rows.getJSONObject(it) }
            .associate { it.getString("id") to it.getString("said") }
        assertTrue(said.getValue("asked").contains(", you asked me to keep this) Mia likes orchids"))
        assertTrue(said.getValue("chat").contains(", noted from a chat) "))
        assertTrue(said.getValue("hand").contains(", you added this) "))
        assertTrue(said.getValue("claude").contains(", Claude saved this) "))
        assertTrue(said.getValue("web").contains(", you told me this) "))
    }

    @Test
    fun `a distilled row is never labelled as asked, whatever its source`() {
        val row = memory("x", "likes orchids", source = "phone", fromConversation = "log-1")
        assertEquals("noted from a chat", MemoryWording.provenance(row))
    }

    @Test
    fun `recall offline says it is the phone's copy`() {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("m1", "Gym is on Westheimer")))
        val cache = InMemoryMemoryCache()
        install(backend, cache)
        runBlocking { MemoryController(backend, cache, now = { NOW }).refresh() }
        backend.failWith = offline
        val out = call("""{"action":"recall","query":"gym"}""")
        assertTrue(out.getBoolean("success"))
        assertEquals("phone_cache", out.getString("source"))
        assertTrue(out.getString("note").contains("phone's copy"))
    }

    @Test
    fun `an empty recall says so and asks, never guesses`() {
        install(FakeMemberMemoryBackend(mutableListOf(memory("m1", "Gym is on Westheimer"))))
        val out = call("""{"action":"recall","query":"orchids"}""")
        assertEquals(0, out.getInt("count"))
        assertEquals(MemoryToolbox.RECALL_EMPTY_NOTE, out.getString("message"))
    }

    @Test
    fun `a recall the router runs is a find only when it recalled something`() {
        install(FakeMemberMemoryBackend(mutableListOf(memory("m1", "Wife is Mia, she likes orchids"))))
        val read = RouterReads.pick("what do you remember about orchids", LocalDate.of(2026, 12, 3))!!
        assertTrue(RouterReads.found(read, call("""{"action":"recall","query":"orchids"}""")))
        install(FakeMemberMemoryBackend(mutableListOf(memory("m1", "Gym is on Westheimer"))))
        assertFalse(RouterReads.found(read, call("""{"action":"recall","query":"orchids"}""")))
    }

    @Test
    fun `remember after a read-through tool is refused before anything is sent`() {
        val backend = FakeMemberMemoryBackend()
        install(backend)
        val out = call("""{"action":"remember","text":"the flight is at 6"}""", touched = true)
        assertFalse(out.getBoolean("success"))
        assertEquals(LiveToolbox.REMEMBER_MAIL_REFUSAL, out.getString("message"))
        assertTrue(backend.calls.isEmpty())
    }

    @Test
    fun `the model is offered no save, and a remember call saves nothing and says why`() {
        // Issue #454: "remember that X" is kept by the turn pipeline from his own words.
        val decl = MemoryToolbox.declarations().getJSONObject(0).getJSONObject("parameters").getJSONObject("properties")
        val actions = decl.getJSONObject("action").getJSONArray("enum")
        // Issue #489 added the two past-chat reads; still no save.
        assertEquals(
            listOf("recall", "forget", "list", "chats", "chat"),
            (0 until actions.length()).map { actions.getString(it) },
        )
        assertFalse(decl.has("text"))
        assertFalse(decl.has("shared"))

        val backend = FakeMemberMemoryBackend()
        install(backend)
        val out = call("""{"action":"remember","text":"XJ takes 5W-30"}""")
        assertFalse(out.getBoolean("success"))
        assertEquals(MemoryToolbox.SAVE_IS_AUTOMATIC, out.getString("message"))
        assertTrue(backend.calls.isEmpty())
    }

    @Test
    fun `forget says deleted for good only when the engine deleted it`() {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("m1", "x")))
        install(backend)
        val done = call("""{"action":"forget","id":"m1"}""")
        assertTrue(done.getBoolean("success"))
        assertEquals(MemoryWording.DELETED, done.getString("message"))

        val missing = call("""{"action":"forget","id":"m1"}""")
        assertFalse(missing.getBoolean("success"))
        assertTrue(missing.getString("message").contains("nothing was deleted"))

        val blank = call("""{"action":"forget"}""")
        assertFalse(blank.getBoolean("success"))
        assertTrue(blank.getString("message").startsWith("Nothing was deleted"))
    }

    @Test
    fun `list caps what it reads out and points at the screen`() {
        val many = (1..25).map { memory("m$it", "memory $it", createdAtMs = NOW - it * 1000L) }.toMutableList()
        install(FakeMemberMemoryBackend(many))
        val out = call("""{"action":"list"}""")
        assertEquals(25, out.getInt("count"))
        assertEquals(20, out.getJSONArray("memories").length())
        assertTrue(out.getString("message").contains("Memory screen"))
    }

    @Test
    fun `an unknown action does nothing and says so`() {
        install(FakeMemberMemoryBackend())
        val out = call("""{"action":"dance"}""")
        assertFalse(out.getBoolean("success"))
        assertTrue(out.getString("message").contains("Nothing was done"))
    }
}
