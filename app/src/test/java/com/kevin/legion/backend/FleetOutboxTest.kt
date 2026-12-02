package com.kevin.legion.backend

import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.OutboxTarget
import com.kevin.legion.data.local.Vehicle
import com.kevin.legion.engine.fleet.FleetRecordBridge
import com.kevin.legion.testutil.RoomTestReset
import com.kevin.legion.vehicle.FleetEngineStore
import com.kevin.legion.vehicle.FleetEngineStoreVehicleCutoverTest.FakeVehicleBackend
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** #556: a car added or edited with no engine reaches it later, once, and the phone says so. */
@RunWith(RobolectricTestRunner::class)
class FleetOutboxTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db get() = CarDatabase.getDatabase(context)
    private val mac = "AA:BB:CC"

    @Before
    fun clearState() {
        RoomTestReset.resetCarDatabaseSingleton()
    }

    @After
    fun clearOverride() {
        RoomTestReset.drainArchDiskIoPool()
        FleetEngineStore.backendOverride = null
    }

    private fun car(name: String = "Test Car") = Vehicle(
        obdMac = mac, name = name, make = "Jeep", model = "Cherokee", year = 1998,
        personaPrompt = "x", voiceName = "Kore", personaTraits = "{}", confirmed = true,
        archived = false, onboarded = false, tripMilesSinceBaseline = 0.0, lastOdometerPromptAt = 0L,
    )

    private suspend fun pending() = db.outboxDao().pendingForTable(OutboxTarget.FLEET_VEHICLES, Int.MAX_VALUE)

    @Test
    fun `a car created with no engine is queued and said so in words`() = runBlocking {
        FleetEngineStore.createVehicle(context, car())

        assertEquals(1, FleetOutbox.waitingCount(context))
        val line = FleetOutbox.waitingLine(FleetOutbox.waitingCount(context), FleetOutbox.stuckCount(context))
        assertNotNull(line)
        assertTrue(line, line!!.contains("1 car changed on this phone is waiting to sync to the engine"))
    }

    @Test
    fun `nothing queued says nothing`() {
        assertNull(FleetOutbox.waitingLine(0, 0))
    }

    @Test
    fun `the queued car is sent on reconnect under its own origin guid, once`() = runBlocking {
        FleetEngineStore.createVehicle(context, car())
        val backend = FakeVehicleBackend()
        FleetEngineStore.backendOverride = backend

        val first = FleetOutboxDrain.drain(context)
        val second = FleetOutboxDrain.drain(context)

        assertEquals(1, first.succeeded)
        assertEquals(0, second.succeeded)
        assertEquals(1, backend.vehicles.size)
        assertEquals(FleetRecordBridge.vehicleGuid(mac), backend.vehicles.values.single().originGuid)
        assertNotNull("the drain records the engine id like a live sync", db.vehicleSidecarDao().getByMac(mac))
        assertEquals(0, FleetOutbox.waitingCount(context))
    }

    @Test
    fun `two edits while the engine is down are one queued marker and the drain sends the latest`() = runBlocking {
        FleetEngineStore.createVehicle(context, car())
        FleetEngineStore.setEngine(context, mac, "4.0L I6", System.currentTimeMillis())
        FleetEngineStore.setIdentity(context, mac, 1999, "Jeep", "Cherokee", "Sport", "Renamed", System.currentTimeMillis())
        assertEquals(1, pending().size)
        val backend = FakeVehicleBackend()
        FleetEngineStore.backendOverride = backend

        FleetOutboxDrain.drain(context)

        assertEquals("Renamed", backend.vehicles.values.single().name)
        assertEquals(1, backend.upsertCalls)
    }

    @Test
    fun `an engine that stays unreachable never poisons the car`() = runBlocking {
        FleetEngineStore.createVehicle(context, car())
        val backend = FakeVehicleBackend().also { it.unreachable = true }
        FleetEngineStore.backendOverride = backend

        repeat(EventsOutboxDrain.MAX_ATTEMPTS + 3) { FleetOutboxDrain.drain(context) }
        assertEquals(1, FleetOutbox.waitingCount(context))
        assertEquals(0, FleetOutbox.stuckCount(context))

        backend.unreachable = false
        val report = FleetOutboxDrain.drain(context)

        assertEquals(1, report.succeeded)
        assertEquals(1, backend.vehicles.size)
    }

    @Test
    fun `a drained car is one local car, so the pull that follows has nothing to mint`() = runBlocking {
        FleetEngineStore.createVehicle(context, car())
        FleetEngineStore.backendOverride = FakeVehicleBackend()
        FleetOutboxDrain.drain(context)

        assertEquals(1, db.vehicleSidecarDao().getAll().size)
        assertEquals(1, db.vehicleDao().getAllIncludingArchived().size)
    }

    @Test
    fun `a retry after a lost reply is one engine row, not two`() = runBlocking {
        val backend = FakeVehicleBackend()
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())
        assertEquals(1, backend.vehicles.size)
        // The reply was lost: the engine holds the row but this phone never recorded it.
        db.vehicleSidecarDao().getByMac(mac)?.let { db.openHelper.writableDatabase.execSQL("DELETE FROM vehicle_sidecar") }
        FleetOutbox.enqueueVehicle(db, mac, "reply lost")

        FleetOutboxDrain.drain(context)

        assertEquals("the guid makes the retry one engine row", 1, backend.vehicles.size)
    }
}
