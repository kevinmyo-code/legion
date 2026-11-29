package com.kevin.legion.backend.engine

import com.kevin.legion.backend.ConversationAuditUpload
import com.kevin.legion.backend.engine.EngineTestSupport.json
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * [DjangoConversationAuditBackend] against `server/api/conversation_audit.py`'s shapes (#162).
 * The server side of the same write is exercised against the re-keyed schema in
 * `server/tests/test_conversation_audit_api.py`.
 */
@RunWith(RobolectricTestRunner::class)
class DjangoConversationAuditBackendTest {

    private val context = RuntimeEnvironment.getApplication()

    private fun backend(engine: EngineTestSupport.RecordingEngine) =
        DjangoConversationAuditBackend(EngineHttp(EngineTestSupport.signedInConfig(context), engine.client()))

    private fun upload(n: Long, content: String = "turn $n") = ConversationAuditUpload(
        deviceId = "a25",
        localId = n,
        clientUuid = "uuid-$n",
        turnSeq = n,
        kind = "tool_result",
        toolName = "read_calendar",
        args = "{}",
        content = content,
        redacted = false,
        vehicleId = "",
        recordedAtMs = 1_788_868_800_000L,
    )

    private fun result(received: Int, inserted: Int, already: Int = 0, dupes: Int = 0) =
        """{"received":$received,"inserted":$inserted,"already_present":$already,""" +
            """"duplicates_in_batch":$dupes,"held":${inserted + already}}"""

    private fun sentRows(engine: EngineTestSupport.RecordingEngine, index: Int = 0) =
        Json.parseToJsonElement((engine.requests[index].body as TextContent).text).jsonArray

    @Test
    fun `a batch posts every field to the batch route and returns what the engine holds`() = runBlocking {
        val engine = EngineTestSupport.RecordingEngine { json(result(2, 2), HttpStatusCode.Created) }

        val held = backend(engine).uploadConversationAuditBatch(listOf(upload(1), upload(2))).getOrThrow()

        assertEquals(2, held)
        val request = engine.requests.single()
        assertEquals(HttpMethod.Post, request.method)
        assertEquals("/api/memory/conversation_audit/batch/", request.url.encodedPath)
        val row = sentRows(engine)[0].jsonObject
        assertEquals("uuid-1", row["client_uuid"]!!.jsonPrimitive.content)
        assertEquals("a25", row["device_id"]!!.jsonPrimitive.content)
        assertEquals("tool_result", row["kind"]!!.jsonPrimitive.content)
        assertEquals("2026-09-08T12:00:00Z", row["recorded_at"]!!.jsonPrimitive.content)
        assertFalse("the household is the engine's to decide", row.containsKey("household_id"))
    }

    @Test
    fun `rows the engine already holds count as held, so a replay moves the watermark`() = runBlocking {
        val engine = EngineTestSupport.RecordingEngine { json(result(3, 0, already = 3)) }

        assertEquals(3, backend(engine).uploadConversationAuditBatch((1L..3L).map { upload(it) }).getOrThrow())
    }

    @Test
    fun `a uuid repeated in one body counts once held and once as its repeat`() = runBlocking {
        val engine = EngineTestSupport.RecordingEngine { json(result(2, 1, dupes = 1), HttpStatusCode.Created) }

        assertEquals(2, backend(engine).uploadConversationAuditBatch(listOf(upload(1), upload(1))).getOrThrow())
    }

    @Test
    fun `a large batch is split into ordered requests and the counts are summed`() = runBlocking {
        val engine = EngineTestSupport.RecordingEngine { request ->
            val n = Json.parseToJsonElement((request.body as TextContent).text).jsonArray.size
            json(result(n, n), HttpStatusCode.Created)
        }

        val held = backend(engine).uploadConversationAuditBatch((1L..450L).map { upload(it) }).getOrThrow()

        assertEquals(450, held)
        assertEquals(listOf(200, 200, 50), engine.requests.indices.map { sentRows(engine, it).size })
        assertEquals("uuid-201", sentRows(engine, 1)[0].jsonObject["client_uuid"]!!.jsonPrimitive.content)
    }

    @Test
    fun `long rows are split by size so no request nears Django's body limit`() = runBlocking {
        val engine = EngineTestSupport.RecordingEngine { request ->
            val n = Json.parseToJsonElement((request.body as TextContent).text).jsonArray.size
            json(result(n, n), HttpStatusCode.Created)
        }
        val long = "x".repeat(400_000)

        val held = backend(engine).uploadConversationAuditBatch((1L..5L).map { upload(it, long) }).getOrThrow()

        assertEquals(5, held)
        assertTrue(engine.requests.size >= 3)
        engine.requests.forEach { assertTrue((it.body as TextContent).text.length < 2_000_000) }
    }

    @Test
    fun `a refused request fails the whole call so the watermark does not move`() = runBlocking {
        var calls = 0
        val engine = EngineTestSupport.RecordingEngine { request ->
            calls++
            val n = Json.parseToJsonElement((request.body as TextContent).text).jsonArray.size
            if (calls == 2) {
                json("""{"detail":"Nothing was written."}""", HttpStatusCode.BadRequest)
            } else {
                json(result(n, n), HttpStatusCode.Created)
            }
        }

        val outcome = backend(engine).uploadConversationAuditBatch((1L..300L).map { upload(it) })

        assertTrue(outcome.isFailure)
    }

    @Test
    fun `an empty batch sends nothing`() = runBlocking {
        val engine = EngineTestSupport.RecordingEngine { json(result(0, 0)) }

        assertEquals(0, backend(engine).uploadConversationAuditBatch(emptyList()).getOrThrow())
        assertTrue(engine.requests.isEmpty())
    }

    @Test
    fun `the count reads the count route`() = runBlocking {
        val engine = EngineTestSupport.RecordingEngine { json("""{"count":277}""") }

        assertEquals(277L, backend(engine).countConversationAudit().getOrThrow())
        assertEquals("/api/memory/conversation_audit/count/", engine.requests.single().url.encodedPath)
    }

    @Test
    fun `an offline engine fails in words`() = runBlocking {
        val http = EngineHttp(EngineTestSupport.signedInConfig(context), EngineTestSupport.unreachableClient())

        val outcome = DjangoConversationAuditBackend(http).uploadConversationAuditBatch(listOf(upload(1)))

        assertTrue(outcome.isFailure)
        assertTrue(outcome.exceptionOrNull()!!.message!!.contains("conversation audit"))
    }
}
