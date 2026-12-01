package com.kevin.midnightai.ai

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.sqrt

/**
 * Issue #272 on the head unit: Moose recalls a memory by its meaning as well as its words, the
 * same way Alfred does on the engine (`server/member_memory/embeddings.py` and `scoring.py`, which
 * carry the full notes). Same model, same size, same prefixes, same floor and full bounds, so a
 * query that finds a memory for one finds it for the other.
 *
 * - `gemini-embedding-2` at [DIMENSIONS], on the Gemini key this unit already uses
 *   ([GeminiKeyProvider]). The model takes no task type; the prefixes [queryText] and
 *   [documentText] are what the embeddings page asks for instead.
 * - The relevance term [AriaBrain] weights is `max(lexical share, semantic(cosine))`, and the gate
 *   passes a row on either. [semantic] is 0 at or under [SEMANTIC_FLOOR] and 1 at or over
 *   [SEMANTIC_FULL]. Both bounds are measured (2026-12-01, 37 related and 40 unrelated made-up
 *   pairs): related scored 0.662 to 0.830, unrelated 0.549 to 0.714. The sets overlap, so the floor
 *   sits at 0.72, above every unrelated pair, because a missed meaning match falls back to words
 *   while a false one is spoken as a memory (two related pairs fall under it by design). No pair
 *   reached the old 0.85, so full is 0.82.
 * - A [com.kevin.midnightai.data.local.CompanionMemory] row keeps its vector in `embeddingVector`
 *   (comma-joined floats) with `embeddingModel` = [MODEL_TAG]; a vector under any other tag is
 *   never compared. Recall never waits on a row's embedding: rows it meets without one are
 *   embedded in the background after it answers (one batch call, [BATCH_SIZE] rows at most), so
 *   the next recall can match them by meaning. The older explicit-"remember" table has no vector
 *   column, so its vectors live in memory for the process ([AriaBrain]'s cache) and are
 *   re-embedded the same way after a restart. The query's own embedding waits at most
 *   [MemoryEmbedder.QUERY_TIMEOUT_MS] in all.
 * - Words stay the fallback: no key, no answer within the budget, or a row with no vector, and the
 *   score is the lexical one exactly as before.
 *
 * Only the memory's own text, or the query, is sent, with the prefix. Nothing is logged but the
 * failure's kind.
 */
object HybridRecall {
    const val MODEL = "gemini-embedding-2"
    const val DIMENSIONS = 768
    const val MODEL_TAG = "$MODEL:$DIMENSIONS"
    const val SEMANTIC_FLOOR = 0.72
    const val SEMANTIC_FULL = 0.82
    private const val API_URL = "https://generativelanguage.googleapis.com/v1beta/models/$MODEL"
    const val EMBED_URL = "$API_URL:embedContent"
    const val BATCH_URL = "$API_URL:batchEmbedContents"
    const val BATCH_SIZE = 100

    fun queryText(query: String) = "task: search result | query: $query"
    fun documentText(text: String) = "title: none | text: $text"

    /** A cosine as a relevance share: 0 at or under the floor, 1 at or over full. */
    fun semantic(cosine: Double?): Double {
        if (cosine == null || !cosine.isFinite() || cosine <= SEMANTIC_FLOOR) return 0.0
        return ((cosine - SEMANTIC_FLOOR) / (SEMANTIC_FULL - SEMANTIC_FLOOR)).coerceAtMost(1.0)
    }

    /** The relevance term: the larger of the lexical share and the meaning share. */
    fun relevance(lexical: Double, cosine: Double?): Double = maxOf(lexical, semantic(cosine))

    /** Both are unit vectors, so the dot product is the cosine. 0.0 when the sizes differ. */
    fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size) return 0.0
        var dot = 0.0
        for (i in a.indices) dot += a[i].toDouble() * b[i]
        return dot
    }

    fun unit(values: List<Double>): FloatArray? {
        val norm = sqrt(values.sumOf { it * it })
        if (norm == 0.0 || norm.isNaN() || norm.isInfinite()) return null
        return FloatArray(values.size) { (values[it] / norm).toFloat() }
    }

    fun encode(vector: FloatArray): String =
        vector.joinToString(",") { String.format(Locale.ROOT, "%.6g", it) }

    /** The stored vector, only when it was made under the current [MODEL_TAG]. */
    fun decode(raw: String?, model: String?): FloatArray? {
        if (model != MODEL_TAG || raw.isNullOrBlank()) return null
        val parts = raw.split(',')
        if (parts.size != DIMENSIONS) return null
        val out = FloatArray(parts.size)
        for (i in parts.indices) out[i] = parts[i].trim().toFloatOrNull() ?: return null
        return out
    }

    private fun content(text: String) = JSONObject()
        .put("parts", JSONArray().put(JSONObject().put("text", text)))

    fun queryBody(query: String): JSONObject = JSONObject()
        .put("model", "models/$MODEL")
        .put("content", content(queryText(query)))
        .put("output_dimensionality", DIMENSIONS)

    fun batchBody(texts: List<String>): JSONObject = JSONObject().put(
        "requests",
        JSONArray().apply {
            for (t in texts) put(
                JSONObject()
                    .put("model", "models/$MODEL")
                    .put("content", content(documentText(t)))
                    .put("output_dimensionality", DIMENSIONS),
            )
        },
    )

    private fun values(item: JSONObject?): FloatArray? {
        val arr = item?.optJSONArray("values") ?: return null
        if (arr.length() != DIMENSIONS) return null
        val list = ArrayList<Double>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.opt(i) as? Number ?: return null
            list.add(v.toDouble())
        }
        return unit(list)
    }

    /** embedContent's answer: `{"embedding": {...}}`, or the `embeddings: [...]` shape. */
    fun parseQuery(json: String): FloatArray? = runCatching {
        val root = JSONObject(json)
        val item = root.optJSONObject("embedding") ?: root.optJSONArray("embeddings")?.optJSONObject(0)
        values(item)
    }.getOrNull()

    /** batchEmbedContents' answer: one vector per text (null for an unusable one), or null. */
    fun parseBatch(json: String, count: Int): List<FloatArray?>? = runCatching {
        val items = JSONObject(json).optJSONArray("embeddings") ?: return null
        if (items.length() != count) return null
        List(count) { values(items.optJSONObject(it)) }
    }.getOrNull()
}

/**
 * The two calls. [transport] is the test seam: `(url, body, timeoutMs) -> response text or null`.
 * In production it is one POST with the key in a header, never in the URL.
 */
class MemoryEmbedder(
    private val transport: (suspend (url: String, body: JSONObject, timeoutMs: Int) -> String?)? = null,
    private val hasKey: () -> Boolean = { GeminiKeyProvider.hasKey() },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /**
     * After a call fails or overruns, nothing is sent for [COOLDOWN_MS], the engine's
     * `COOLDOWN_SECONDS`: a bad network costs one recall its wait, not every recall, and a failing
     * background fill is not retried on every recall (blind review, 2026-11-29).
     */
    @Volatile private var cooldownUntilMs = Long.MIN_VALUE

    fun coolingDown(): Boolean = nowMs() < cooldownUntilMs

    private fun trip() {
        cooldownUntilMs = nowMs() + COOLDOWN_MS
    }

    suspend fun embedQuery(query: String): FloatArray? {
        val q = query.trim().replace(Regex("\\s+"), " ")
        if (q.isEmpty() || !hasKey() || coolingDown()) return null
        val answer = post(HybridRecall.EMBED_URL, HybridRecall.queryBody(q), QUERY_TIMEOUT_MS)
        val vector = answer?.let { HybridRecall.parseQuery(it) }
        if (vector == null) trip()
        return vector
    }

    suspend fun embedDocuments(texts: List<String>): List<FloatArray?>? {
        if (texts.isEmpty() || !hasKey() || coolingDown()) return null
        val out = ArrayList<FloatArray?>(texts.size)
        for (chunk in texts.chunked(HybridRecall.BATCH_SIZE)) {
            val answer = post(HybridRecall.BATCH_URL, HybridRecall.batchBody(chunk), BATCH_TIMEOUT_MS)
            val vectors = answer?.let { HybridRecall.parseBatch(it, chunk.size) }
                // Paid for and useless (say, the wrong size): treated as a failure, so a model
                // answering this way costs one batch, not every row on every pass.
                ?.takeIf { batch -> batch.any { it != null } }
            if (vectors == null) {
                trip()
                if (out.isEmpty()) return null
                repeat(texts.size - out.size) { out.add(null) }
                return out
            }
            out.addAll(vectors)
        }
        return out
    }

    /**
     * The wait is a hard total, [timeoutMs], DNS included. A blocking socket call cannot be
     * cancelled (`LiveSessionController`'s B3 note), so the real POST runs in [ioScope] and only
     * the await is timed: on a timeout the caller goes on lexically and the abandoned call ends
     * by its own socket timeouts.
     */
    private suspend fun post(url: String, body: JSONObject, timeoutMs: Int): String? {
        transport?.let { seam -> return withTimeoutOrNull(timeoutMs.toLong()) { seam(url, body, timeoutMs) } }
        val call = ioScope.async { postOnce(url, body, timeoutMs) }
        return withTimeoutOrNull(timeoutMs.toLong()) { call.await() }
    }

    private fun postOnce(url: String, body: JSONObject, timeoutMs: Int): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", GeminiKeyProvider.key())
                doOutput = true
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
            }
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code != 200) {
                Log.w(TAG, "memory embed: HTTP $code")
                null
            } else {
                connection.inputStream.bufferedReader().use { it.readText() }
            }
        } catch (e: Exception) {
            Log.w(TAG, "memory embed: no answer (${e.javaClass.simpleName})")
            null
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        private const val TAG = "MemoryEmbedder"
        /** A recall is on a voice turn: the query gets this long in all, then recall goes lexical. */
        const val QUERY_TIMEOUT_MS = 2_000
        /** Embedding rows, off the voice turn (in the background after a recall). */
        const val BATCH_TIMEOUT_MS = 15_000
        const val COOLDOWN_MS = 300_000L
        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
