package com.kevin.legion.service.cascade

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * #521: an engine turn's `working` event reaches the holding line with the engine's own class for the
 * tool ([ToolFillers.Call.kind]), so its line is said at its start only when the engine calls it slow.
 * A relayed call starts as the phone's own; an engine before contract v2 sent `working` for slow tools
 * only, so a blank class is slow. Robolectric for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class EngineTurnSinkWorkingTest {
    private val engine = mutableListOf<String>()
    private val phone = mutableListOf<String>()
    private val sink = EngineTurnSink(
        object : GeminiTextLoop.Listener {
            override fun onEngineToolStarting(name: String, kind: String) {
                engine += "$name:$kind"
            }

            override fun onToolsStarting(calls: List<Pair<String, JSONObject>>) {
                phone += calls.map { it.first }
            }
        },
        { 0L },
        {},
    )

    @Test
    fun `each engine-run tool starts with its class`() {
        sink.event(EngineEvent.Working("list_events", "local"))
        sink.event(EngineEvent.Working("web_search", "slow"))
        sink.event(EngineEvent.Working("add_event", "write"))
        assertEquals(listOf("list_events:local", "web_search:slow", "add_event:write"), engine)
        assertEquals(emptyList<String>(), phone)
    }

    @Test
    fun `a relayed call is not an engine tool, and a blank class is slow`() {
        sink.event(EngineEvent.Working("phone", ToolFillers.KIND_RELAY))
        sink.event(EngineEvent.Working("web_search"))
        assertEquals(listOf("web_search:slow"), engine)
    }
}
