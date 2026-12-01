package com.kevin.legion.service.cascade

import com.kevin.legion.backend.engine.EngineConfig
import com.kevin.legion.backend.engine.EngineHttp
import com.kevin.legion.backend.engine.EngineTestSupport
import com.kevin.legion.testutil.MainSource
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The wake's warm call (issue 10): sent with the token, throttled, never a failure the caller sees. */
@RunWith(RobolectricTestRunner::class)
class EngineWarmCallTest {
    private val context = RuntimeEnvironment.getApplication()
    private var now = 1_000_000L
    private val call = EngineWarmCall({ now }, CoroutineScope(Dispatchers.Unconfined))

    private fun engine() = EngineTestSupport.RecordingEngine { respond("", HttpStatusCode.NoContent) }

    private fun http(e: EngineTestSupport.RecordingEngine) =
        EngineHttp(EngineTestSupport.signedInConfig(context), e.client())

    @Test fun `a wake sends an authorised HEAD to the warm route`() = runBlocking {
        val e = engine()
        call.fire(http(e), "greeting")!!.join()
        val r = e.requests.single()
        assertEquals(HttpMethod.Head, r.method)
        assertEquals("${EngineTestSupport.BASE_URL}/api/agents/warm", r.url.toString())
        assertEquals("Token test-device-token", r.headers[HttpHeaders.Authorization])
    }

    @Test fun `a second wake inside the gap sends nothing, one after it sends again`() = runBlocking {
        val e = engine()
        call.fire(http(e), "a")!!.join()
        now += EngineWarmCall.MIN_GAP_MS - 1
        assertNull(call.fire(http(e), "b"))
        assertEquals(1, e.requests.size)
        now += 1
        call.fire(http(e), "c")!!.join()
        assertEquals(2, e.requests.size)
    }

    @Test fun `an unreachable engine changes nothing for the caller`() = runBlocking {
        val failing = EngineHttp(EngineTestSupport.signedInConfig(context), EngineTestSupport.unreachableClient())
        val job = call.fire(failing, "a")
        assertNotNull(job)
        job!!.join()
        assertTrue(job.isCompleted && !job.isCancelled)
    }

    @Test fun `a refusing engine is silent too`() = runBlocking {
        val e = EngineTestSupport.RecordingEngine { respond("", HttpStatusCode.NotFound) }
        val job = call.fire(http(e), "a")!!
        job.join()
        assertTrue(job.isCompleted && !job.isCancelled)
    }

    @Test fun `a failure that is not an IOException is swallowed too`() = runBlocking {
        val broken = EngineHttp(
            EngineTestSupport.signedInConfig(context),
            HttpClient(MockEngine { throw IllegalStateException("boom") }),
        )
        val job = call.fire(broken, "a")!!
        job.join()
        assertTrue(job.isCompleted && !job.isCancelled)
    }

    @Test fun `a phone with no engine token sends nothing`() {
        val bare = EngineConfig(context, { it }, { it })
        val e = engine()
        assertNull(call.fire(EngineHttp(bare, e.client()), "a"))
        assertTrue(e.requests.isEmpty())
    }

    @Test fun `the session opens the call from its one open path, before the mic`() {
        val s = MainSource.read(MainSource.CASCADE_SESSION)
        val warm = s.indexOf("EngineWarmCall.atOpen(")
        assertTrue(warm > 0)
        assertEquals(1, Regex("EngineWarmCall\\.atOpen\\(").findAll(s).count())
        assertTrue(warm < s.indexOf("micHold.take"))
    }
}
