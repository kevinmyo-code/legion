@file:Suppress("MaxLineLength") // phrasings read best on one line

package com.kevin.legion.service.cascade

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Kevin, 2026-12-07: normal turns answer from the model's own knowledge; web search only when that is
 * not enough. Invented phrasings only. Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class SearchGateTest {

    private fun on(heard: String, carried: Boolean = false, companion: String? = null) =
        SearchGate.decide(heard, ownWords = true, carried = carried, year = 2026, companion = companion).on

    /** What the model cannot know: a lookup he asked for, something that changes, a real place. */
    private val needsSearch = listOf(
        "look it up", "can you look up the cast of that show", "search for flights to denver", "google the recipe",
        "what's the latest news", "any headlines today", "what's the weather tomorrow", "is it going to rain",
        "what's the forecast for the weekend", "will it snow tonight", "what's the score of the game",
        "who won last night", "who's winning", "what's the price of bitcoin", "how are stocks doing",
        "find a coffee shop near me", "is there a gas station nearby", "what's the closest pharmacy",
        "is the hardware store open now", "what's the current exchange rate", "who is the ceo right now",
    )

    /** His own life (tools) and general knowledge (the model's own): no search. */
    private val noSearch = listOf(
        "when is my programming class", "what's on my calendar tomorrow", "am I free thursday afternoon",
        "what did I spend on groceries", "how much is in checking", "remind me to call the vet",
        "who is mia", "what's the gate code", "when is the next oil change", "start a workout",
        "what's the capital of france", "why is the sky blue", "how far is the moon", "tell me a joke",
        "what's a good name for a cat", "how do I boil an egg", "who wrote moby dick",
        "who won the world cup in 2018", "what was the price of bitcoin in 2015",
    )

    @Test
    fun `what the model cannot know turns search on`() {
        val missed = needsSearch.filterNot { on(it) }
        assertTrue("these must search: $missed", missed.isEmpty())
    }

    @Test
    fun `his own life and general knowledge never search`() {
        val searched = noSearch.filter { on(it) }
        assertTrue("these must not search: $searched", searched.isEmpty())
    }

    @Test
    fun `a past year is the model's own, unless he asks for a lookup`() {
        assertFalse(on("who won the super bowl in 2019"))
        assertTrue(on("look up who won the super bowl in 2019"))
        assertTrue("last year may be past the model's knowledge", on("who won the super bowl in 2025"))
    }

    @Test
    fun `a follow-up keeps search for one turn`() {
        val first = SearchGate.decide("what's the weather today", ownWords = true, carried = false, year = 2026, companion = null)
        assertTrue(first.on)
        assertTrue(SearchGate.carries(first))
        val next = SearchGate.decide("and tomorrow", ownWords = true, carried = SearchGate.carries(first), year = 2026, companion = null)
        assertEquals(SearchGate.Verdict(true, "carry"), next)
        assertFalse("a carried turn never carries again", SearchGate.carries(next))
        assertFalse(on("and tomorrow"))
    }

    @Test
    fun `an opener or a carried turn never searches`() {
        val v = SearchGate.decide("what's the weather", ownWords = false, carried = true, year = 2026, companion = null)
        assertEquals(SearchGate.Verdict(false, "not_his_words"), v)
    }

    @Test
    fun `his call to the companion is not read as words`() {
        assertFalse(on("hey alfred, when is my class", companion = "Alfred"))
        assertTrue(on("hey alfred, what's the weather", companion = "Alfred"))
    }

    @Test
    fun `a search turn is sent inline, every other turn keeps the cached prefix`() {
        val decls = JSONArray().put(JSONObject().put("name", "day"))
        val base = CascadePrefix("model-x", "Invented instruction.", decls, search = false)
        val off = SearchGate.prefixFor(base, SearchGate.Verdict(false, "none"))
        assertEquals("the same key, so the one cache serves it", base.key, off.key)
        assertTrue(off.cacheable)
        assertFalse(off.tools().toString().contains("googleSearch"))
        assertEquals(null, off.toolConfig())
        val searched = SearchGate.prefixFor(base, SearchGate.Verdict(true, "changes"))
        assertTrue(searched.tools().toString().contains("googleSearch"))
        assertFalse("never a cache of its own", searched.cacheable)
        assertEquals(base.functionDeclarations.toString(), searched.functionDeclarations.toString())
    }

    @Test
    fun `the session builds its prefix without search and asks the gate each turn`() {
        val session = source("service/cascade/CascadeSession.kt")
        val prep = source("service/cascade/CascadePrep.kt")
        assertTrue(prep.contains("CascadePrefix(CascadeSession.MODEL, split.cacheable, declarations, search = false)"))
        assertTrue(session.contains("search = false, // [SearchGate]"))
        assertTrue(session.contains("SearchGate.prefixFor(ToolGate.prefixFor(full, verdict), search)"))
        assertTrue("a draft carries nothing", session.contains("if (log) {\n            searchCarry = SearchGate.carries(search)"))
    }

    private fun source(path: String): String {
        var dir: java.io.File? = java.io.File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            listOf("app/src/main/java/com/kevin/legion", "src/main/java/com/kevin/legion").forEach {
                val f = java.io.File(java.io.File(dir, it), path)
                if (f.isFile) return f.readText()
            }
            dir = dir.parentFile
        }
        error("source not found: $path")
    }
}
