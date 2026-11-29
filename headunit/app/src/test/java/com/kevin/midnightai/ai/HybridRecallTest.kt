package com.kevin.midnightai.ai

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #272 on the head unit: Moose finds a memory by its meaning as well as its words, with the
 * engine's model, prefixes and bounds (`server/tests/test_memory_embeddings.py` is the twin).
 */
class HybridRecallTest {

    private val concepts = listOf(
        listOf("gym", "work out", "workout", "exercise", "lift"),
        listOf("sister", "sibling"),
        listOf("jeep", "car", "drive"),
        listOf("coffee", "latte", "espresso"),
    )

    private fun vector(text: String): JSONArray {
        val lowered = text.lowercase()
        val values = DoubleArray(HybridRecall.DIMENSIONS)
        concepts.forEachIndexed { axis, words -> if (words.any { it in lowered }) values[axis] = 1.0 }
        values[HybridRecall.DIMENSIONS - 1] = 0.1
        return JSONArray().apply { values.forEach { put(it) } }
    }

    private val sent = mutableListOf<Pair<String, List<String>>>()

    /** Answers embedContent and batchEmbedContents the way Google does. */
    private val fake: suspend (String, JSONObject, Int) -> String? = { url, body, _ ->
        if (url == HybridRecall.BATCH_URL) {
            val requests = body.getJSONArray("requests")
            val texts = (0 until requests.length()).map {
                requests.getJSONObject(it).getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
            }
            sent.add(url to texts)
            JSONObject().put(
                "embeddings",
                JSONArray().apply { texts.forEach { put(JSONObject().put("values", vector(it))) } },
            ).toString()
        } else {
            val text = body.getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
            sent.add(url to listOf(text))
            JSONObject().put("embedding", JSONObject().put("values", vector(text))).toString()
        }
    }

    private fun lexical(query: String, text: String): Double {
        val terms = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
        if (terms.isEmpty()) return 1.0
        return terms.count { text.lowercase().contains(it) }.toDouble() / terms.size
    }

    @Test
    fun `a paraphrase passes the gate on meaning when the words miss`() = runTest {
        val embedder = MemoryEmbedder(transport = fake, hasKey = { true })
        val gym = "Kevin's gym is on Main Street"
        val sister = "Kevin's sister lives in Austin"
        val query = "usually work out"
        val q = embedder.embedQuery(query)!!
        val (gymV, sisterV) = embedder.embedDocuments(listOf(gym, sister))!!
        assertEquals(0.0, lexical(query, gym), 0.0)
        assertTrue(HybridRecall.relevance(lexical(query, gym), HybridRecall.cosine(q, gymV!!)) > 0.9)
        assertEquals(0.0, HybridRecall.relevance(lexical(query, sister), HybridRecall.cosine(q, sisterV!!)), 0.0)
    }

    @Test
    fun `with no key nothing is sent and recall stays lexical`() = runTest {
        val embedder = MemoryEmbedder(transport = fake, hasKey = { false })
        assertNull(embedder.embedQuery("where do I work out"))
        assertNull(embedder.embedDocuments(listOf("Kevin's gym is on Main Street")))
        assertTrue(sent.isEmpty())
        assertEquals(1.0, HybridRecall.relevance(1.0, null), 0.0)
    }

    @Test
    fun `a failed call gives no vector`() = runTest {
        val embedder = MemoryEmbedder(transport = { _, _, _ -> null }, hasKey = { true })
        assertNull(embedder.embedQuery("where do I work out"))
        assertNull(embedder.embedDocuments(listOf("Kevin's gym is on Main Street")))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a slow answer is abandoned at the query budget and recall goes lexical`() = runTest {
        val slow: suspend (String, JSONObject, Int) -> String? = { url, body, timeout ->
            delay(60_000)
            fake(url, body, timeout)
        }
        val embedder = MemoryEmbedder(transport = slow, hasKey = { true })
        val started = currentTime
        assertNull(embedder.embedQuery("where do I work out"))
        assertTrue(currentTime - started <= MemoryEmbedder.QUERY_TIMEOUT_MS)
    }

    @Test
    fun `after a failure nothing is sent until the cooldown is over`() = runTest {
        var clock = 1_000L
        var failing = true
        var calls = 0
        val flaky: suspend (String, JSONObject, Int) -> String? = { url, body, timeout ->
            calls++
            if (failing) null else fake(url, body, timeout)
        }
        val embedder = MemoryEmbedder(transport = flaky, hasKey = { true }, nowMs = { clock })
        assertNull(embedder.embedQuery("where do I work out"))
        assertEquals(1, calls)
        failing = false
        // Cooling down: neither a recall nor a background fill sends anything.
        assertTrue(embedder.coolingDown())
        assertNull(embedder.embedQuery("where do I work out"))
        assertNull(embedder.embedDocuments(listOf("Kevin's gym is on Main Street")))
        assertEquals(1, calls)
        clock += MemoryEmbedder.COOLDOWN_MS
        assertNotNull(embedder.embedQuery("where do I work out"))
        assertEquals(2, calls)
    }

    @Test
    fun `a failed background batch also starts the cooldown`() = runTest {
        var calls = 0
        val down: suspend (String, JSONObject, Int) -> String? = { _, _, _ -> calls++; null }
        val embedder = MemoryEmbedder(transport = down, hasKey = { true }, nowMs = { 5L })
        assertNull(embedder.embedDocuments(listOf("Kevin's gym is on Main Street")))
        assertNull(embedder.embedDocuments(listOf("Kevin's gym is on Main Street")))
        assertEquals(1, calls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a slow answer also starts the cooldown`() = runTest {
        val slow: suspend (String, JSONObject, Int) -> String? = { url, body, timeout ->
            delay(60_000)
            fake(url, body, timeout)
        }
        val embedder = MemoryEmbedder(transport = slow, hasKey = { true }, nowMs = { 5L })
        assertNull(embedder.embedQuery("where do I work out"))
        assertTrue(embedder.coolingDown())
    }

    @Test
    fun `a batch of vectors of the wrong size is a failure and starts the cooldown`() = runTest {
        var calls = 0
        val short: suspend (String, JSONObject, Int) -> String? = { _, body, _ ->
            calls++
            val n = body.getJSONArray("requests").length()
            JSONObject().put(
                "embeddings",
                JSONArray().apply { repeat(n) { put(JSONObject().put("values", JSONArray(listOf(0.1, 0.2)))) } },
            ).toString()
        }
        val embedder = MemoryEmbedder(transport = short, hasKey = { true }, nowMs = { 5L })
        val texts = List(HybridRecall.BATCH_SIZE + 5) { "memory number $it" }
        assertNull(embedder.embedDocuments(texts))
        assertEquals(1, calls)
        assertTrue(embedder.coolingDown())
    }

    @Test
    fun `a query vector of the wrong size starts the cooldown`() = runTest {
        val short: suspend (String, JSONObject, Int) -> String? = { _, _, _ ->
            JSONObject().put("embedding", JSONObject().put("values", JSONArray(listOf(0.1, 0.2)))).toString()
        }
        val embedder = MemoryEmbedder(transport = short, hasKey = { true }, nowMs = { 5L })
        assertNull(embedder.embedQuery("where do I work out"))
        assertTrue(embedder.coolingDown())
    }

    @Test
    fun `a cosine that is not a number counts as no meaning`() {
        assertEquals(0.0, HybridRecall.semantic(Double.NaN), 0.0)
        assertEquals(0.0, HybridRecall.semantic(Double.POSITIVE_INFINITY), 0.0)
    }

    @Test
    fun `the prefixes and size match the engine`() = runTest {
        val embedder = MemoryEmbedder(transport = fake, hasKey = { true })
        embedder.embedQuery("where do I work out")
        embedder.embedDocuments(listOf("Kevin's gym is on Main Street"))
        assertEquals(HybridRecall.EMBED_URL to listOf("task: search result | query: where do I work out"), sent[0])
        assertEquals(HybridRecall.BATCH_URL to listOf("title: none | text: Kevin's gym is on Main Street"), sent[1])
        assertEquals("gemini-embedding-2:768", HybridRecall.MODEL_TAG)
        assertEquals(768, HybridRecall.queryBody("x").getInt("output_dimensionality"))
    }

    @Test
    fun `semantic maps the cosine between floor and full`() {
        assertEquals(0.0, HybridRecall.semantic(null), 0.0)
        assertEquals(0.0, HybridRecall.semantic(HybridRecall.SEMANTIC_FLOOR), 0.0)
        assertEquals(1.0, HybridRecall.semantic(HybridRecall.SEMANTIC_FULL), 1e-9)
        assertEquals(1.0, HybridRecall.semantic(1.0), 0.0)
        val middle = (HybridRecall.SEMANTIC_FLOOR + HybridRecall.SEMANTIC_FULL) / 2
        assertEquals(0.5, HybridRecall.semantic(middle), 1e-9)
    }

    @Test
    fun `a stored vector round-trips and another model's is never read`() {
        val v = HybridRecall.unit(List(HybridRecall.DIMENSIONS) { if (it < 2) 1.0 else 0.0 })!!
        val raw = HybridRecall.encode(v)
        val back = HybridRecall.decode(raw, HybridRecall.MODEL_TAG)
        assertNotNull(back)
        assertEquals(1.0, HybridRecall.cosine(v, back!!), 1e-5)
        assertNull(HybridRecall.decode(raw, "gemini-embedding-001:768"))
        assertNull(HybridRecall.decode("1,2,3", HybridRecall.MODEL_TAG))
        assertNull(HybridRecall.decode(null, HybridRecall.MODEL_TAG))
    }

    @Test
    fun `an answer of the wrong shape gives no vector`() {
        assertNull(HybridRecall.parseQuery("{}"))
        assertNull(HybridRecall.parseQuery("not json"))
        assertNull(HybridRecall.parseQuery(JSONObject().put("embedding", JSONObject().put("values", JSONArray().put(1.0))).toString()))
        assertNull(HybridRecall.parseBatch(JSONObject().put("embeddings", JSONArray()).toString(), 1))
        assertNull(HybridRecall.unit(listOf(0.0, 0.0)))
    }
}
