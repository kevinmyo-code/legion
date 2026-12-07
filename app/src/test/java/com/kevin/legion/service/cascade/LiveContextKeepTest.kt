package com.kevin.legion.service.cascade

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live context kept ahead of a conversation ([LiveContextKeep]): used only while fresh, with the
 * dongle as it was and him where it was built, and never once a conversation closed after its build.
 */
class LiveContextKeepTest {
    private val built =
        LiveContextKeep.Kept("context", builtAtMs = AT, obd = false, lat = HOUSTON_LAT, lon = HOUSTON_LON)

    @After
    fun drop() = LiveContextKeep.invalidate()

    @Test
    fun `fresh, same dongle, same place - used`() {
        assertTrue(LiveContextKeep.usable(built, AT + 60_000, obd = false, lat = HOUSTON_LAT, lon = HOUSTON_LON))
    }

    @Test
    fun `too old - built again by the conversation`() {
        val stale = AT + LiveContextKeep.FRESH_MS
        assertFalse(LiveContextKeep.usable(built, stale, obd = false, lat = HOUSTON_LAT, lon = HOUSTON_LON))
        assertTrue(LiveContextKeep.usable(built, stale - 1, obd = false, lat = HOUSTON_LAT, lon = HOUSTON_LON))
    }

    @Test
    fun `a clock that stepped back is not a fresh copy`() {
        assertFalse(LiveContextKeep.usable(built, AT - 1, obd = false, lat = HOUSTON_LAT, lon = HOUSTON_LON))
    }

    @Test
    fun `the dongle connected since - the car context would be missing, so not used`() {
        assertFalse(LiveContextKeep.usable(built, AT + 1_000, obd = true, lat = HOUSTON_LAT, lon = HOUSTON_LON))
    }

    @Test
    fun `moved past a kilometre - the place in it is wrong`() {
        // About 0.01 degrees of latitude is 1.1 km; 0.005 is 0.56 km.
        assertFalse(LiveContextKeep.usable(built, AT + 1_000, obd = false, lat = HOUSTON_LAT + 0.01, lon = HOUSTON_LON))
        assertTrue(LiveContextKeep.usable(built, AT + 1_000, obd = false, lat = HOUSTON_LAT + 0.005, lon = HOUSTON_LON))
    }

    @Test
    fun `a fix that came or went since - the place line differs`() {
        assertFalse(LiveContextKeep.usable(built, AT + 1_000, obd = false, lat = null, lon = null))
        val noFix = built.copy(lat = null, lon = null)
        assertFalse(LiveContextKeep.usable(noFix, AT + 1_000, obd = false, lat = HOUSTON_LAT, lon = HOUSTON_LON))
        assertTrue(LiveContextKeep.usable(noFix, AT + 1_000, obd = false, lat = null, lon = null))
    }

    @Test
    fun `nothing kept - not used`() {
        assertFalse(LiveContextKeep.usable(null, AT, obd = false, lat = null, lon = null))
    }

    @Test
    fun `a build begun before a close is never kept`() {
        val now = System.currentTimeMillis()
        val k = LiveContextKeep.Kept("before the close", now, obd = false, lat = null, lon = null)
        LiveContextKeep.invalidate()
        LiveContextKeep.offer(k, gen = -1)
        assertNull(LiveContextKeep.fresh(now))
    }

    @Test
    fun `metres - a degree of latitude is about 111 km`() {
        assertEquals(111_195.0, LiveContextKeep.metres(29.0, -95.0, 30.0, -95.0), 50.0)
    }

    private companion object {
        const val AT = 1_765_000_000_000L
        const val HOUSTON_LAT = 29.76
        const val HOUSTON_LON = -95.37
    }
}
