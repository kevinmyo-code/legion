package com.kevin.legion.backend

import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.OutboxTarget
import com.kevin.legion.data.local.Vehicle
import com.kevin.legion.backend.engine.EngineFailure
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
    private val HOUR_MS = 60 * 60 * 1000L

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

        assertEquals(1, pending().size)
        val line = FleetOutbox.statusLine(context)
        assertNotNull(line)
        assertTrue(line, line!!.contains("1 car changed on this phone is waiting to sync to the engine"))
    }

    @Test
    fun `nothing queued says nothing`() {
        assertNull(FleetOutbox.describe(emptyList()) { it })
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
        assertEquals(0, pending().size)
    }

    @Test
    fun `two edits while the engine is down are one queued marker and the drain sends the latest`() = runBlocking {
        FleetEngineStore.createVehicle(context, car())
        FleetEngineStore.setEngine(context, mac, "4.0L I6", System.currentTimeMillis())
        val now = System.currentTimeMillis()
        FleetEngineStore.setIdentity(context, mac, 1999, "Jeep", "Cherokee", "Sport", "Renamed", now)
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
        assertEquals("waiting never counts toward giving up", 0, pending().single().attempts)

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
        db.openHelper.writableDatabase.execSQL("DELETE FROM vehicle_sidecar")
        FleetOutbox.recordFailure(db, mac, FleetNoEngineException())

        FleetOutboxDrain.drain(context)

        assertEquals("the guid makes the retry one engine row", 1, backend.vehicles.size)
    }

    // ---- #556 review: pull matching, refusals, poisoned markers, bounded retry, pending wins ----

    private fun serverRow(serverId: String, name: String, guid: String?, updatedAtMs: Long = 5_000L) = RemoteVehicle(
        serverId = serverId, name = name, make = "Jeep", model = "Cherokee", year = 1998, trim = null,
        engine = null, confirmed = true, odometerBaseline = null, odometerBaselineAtMs = null,
        updatedAtMs = updatedAtMs, deleted = false, originGuid = guid, archived = false,
    )

    private suspend fun lines() = FleetOutbox.statusLine(context)

    /** One drain per simulated hour, enough for every back-off, until the cap is reached. */
    private suspend fun drainUntilStuck() {
        val t0 = System.currentTimeMillis()
        repeat(EventsOutboxDrain.MAX_ATTEMPTS) { i -> FleetOutboxDrain.drain(context, now = t0 + (i + 1) * HOUR_MS) }
    }

    @Test
    fun `a lost reply then a pull in the same run is still one local car`() = runBlocking {
        val backend = FakeVehicleBackend().also { it.replyLost = true }
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())
        assertEquals("the engine committed the row", 1, backend.vehicles.size)
        assertNull("but the phone never heard back", db.vehicleSidecarDao().getByMac(mac))

        FleetSync.pull(context, backend)

        assertEquals(1, db.vehicleDao().getAllIncludingArchived().size)
        assertEquals(backend.vehicles.keys.single(), db.vehicleSidecarDao().getByMac(mac)?.serverId)
        backend.replyLost = false
        assertEquals(1, FleetOutboxDrain.drain(context).succeeded)
        assertEquals(1, backend.vehicles.size)
        assertEquals(1, db.vehicleDao().getAllIncludingArchived().size)
    }

    @Test
    fun `a second phone with the same dongle adopts the engine car instead of minting one`() = runBlocking {
        val backend = FakeVehicleBackend()
        backend.vehicles["srv-a"] = serverRow("srv-a", "Phone A name", FleetRecordBridge.vehicleGuid(mac))
        FleetEngineStore.createVehicle(context, car("Phone B name"))
        db.outboxDao().getAll().forEach { db.outboxDao().delete(it.id) }

        FleetSync.pull(context, backend)

        assertEquals(1, db.vehicleDao().getAllIncludingArchived().size)
        assertEquals("srv-a", db.vehicleSidecarDao().getByMac(mac)?.serverId)
        assertEquals("with nothing queued the engine row wins", "Phone A name", db.vehicleDao().getByMac(mac)?.name)
    }

    @Test
    fun `a pull never overwrites a car with a queued local edit`() = runBlocking {
        val backend = FakeVehicleBackend()
        backend.vehicles["srv-a"] = serverRow("srv-a", "Engine name", FleetRecordBridge.vehicleGuid(mac))
        FleetEngineStore.createVehicle(context, car("Local edit"))
        assertEquals(1, pending().size)

        FleetSync.pull(context, backend)
        assertEquals("Local edit", db.vehicleDao().getByMac(mac)?.name)
        assertEquals(1, db.vehicleDao().getAllIncludingArchived().size)

        FleetEngineStore.backendOverride = backend
        assertEquals(1, FleetOutboxDrain.drain(context).succeeded)
        assertEquals("Local edit", backend.vehicles.getValue("srv-a").name)
        assertEquals(1, backend.vehicles.size)
    }

    @Test
    fun `a live refusal is recorded and said in words with the reason`() = runBlocking {
        val backend = FakeVehicleBackend().also { it.failWith = EngineFailure.Refused(400, "year is not valid") }
        FleetEngineStore.backendOverride = backend

        FleetEngineStore.createVehicle(context, car())

        val line = lines()!!
        assertTrue(line, line.contains("refused"))
        assertTrue(line, line.contains("year is not valid"))
        val calls = backend.upsertCalls
        assertEquals("the drain does not re-send a refused change", 0, FleetOutboxDrain.drain(context).succeeded)
        assertEquals(calls, backend.upsertCalls)
    }

    @Test
    fun `a new edit replaces a refused entry and is retried`() = runBlocking {
        val backend = FakeVehicleBackend().also { it.failWith = EngineFailure.Refused(400, "no") }
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())
        backend.failWith = EngineFailure.Unreachable("engine.test", "no route")

        FleetEngineStore.setEngine(context, mac, "4.0L I6", System.currentTimeMillis())

        assertEquals("the stuck marker was replaced, not kept", 0, pending().single().attempts)
        backend.failWith = null
        assertEquals("and the edit is sent by the next drain", 1, FleetOutboxDrain.drain(context).succeeded)
        assertEquals("4.0L I6", backend.vehicles.values.single().engine)
        assertNull(lines())
    }

    @Test
    fun `a refused entry for a deleted car is cleared`() = runBlocking {
        val backend = FakeVehicleBackend().also { it.failWith = EngineFailure.Refused(400, "no") }
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())
        db.openHelper.writableDatabase.execSQL("DELETE FROM vehicles WHERE obdMac = '$mac'")

        assertNull(lines())
        assertEquals(0, pending().size)
    }

    @Test
    fun `a permanent server error stops saying waiting and says it could not sync`() = runBlocking {
        val backend = FakeVehicleBackend().also { it.failWith = EngineFailure.Refused(503, "upstream down") }
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())
        assertTrue(lines()!!.contains("waiting"))

        drainUntilStuck()

        val line = lines()!!
        assertTrue(line, line.contains("Couldn't sync"))
        assertTrue(line, line.contains("upstream down"))
        assertTrue(line, !line.contains("waiting"))
        val calls = backend.upsertCalls
        FleetOutboxDrain.drain(context)
        assertEquals("a gave-up entry is not hammered", calls, backend.upsertCalls)
    }

    @Test
    fun `quick edits during a server error are changes, not retries, so nothing gives up`() = runBlocking {
        val backend = FakeVehicleBackend().also { it.failWith = EngineFailure.Refused(503, "blip") }
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())

        repeat(EventsOutboxDrain.MAX_ATTEMPTS + 2) { i ->
            FleetEngineStore.setEngine(context, mac, "engine $i", System.currentTimeMillis())
        }

        val line = lines()!!
        assertTrue(line, line.contains("waiting"))
        assertEquals(0, pending().single().attempts)
    }

    @Test
    fun `a tombstone with a matching guid is not adopted`() = runBlocking {
        val backend = FakeVehicleBackend()
        backend.vehicles["srv-a"] =
            serverRow("srv-a", "Gone", FleetRecordBridge.vehicleGuid(mac)).copy(deleted = true)
        FleetEngineStore.createVehicle(context, car("Local"))

        FleetSync.pull(context, backend)

        assertNull(db.vehicleSidecarDao().getByMac(mac))
        assertEquals("Local", db.vehicleDao().getByMac(mac)?.name)
    }

    @Test
    fun `a retrying car is spaced out however often the drain is called`() = runBlocking {
        val backend = FakeVehicleBackend().also { it.failWith = EngineFailure.Refused(503, "blip") }
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())
        val t0 = System.currentTimeMillis() + HOUR_MS

        FleetOutboxDrain.drain(context, now = t0)
        val afterFirst = backend.upsertCalls
        repeat(3) { FleetOutboxDrain.drain(context, now = t0 + it + 1) }

        assertEquals("calls inside the back-off make no try", afterFirst, backend.upsertCalls)
        assertEquals(1, pending().single().attempts)
        FleetOutboxDrain.drain(context, now = t0 + FleetOutbox.BACKOFF_MS)
        assertEquals(2, pending().single().attempts)
    }

    @Test
    fun `a non-engine error that never clears gives up instead of waiting forever`() = runBlocking {
        val backend = FakeVehicleBackend().also { it.failThrowable = FleetBackendException("bad reply shape") }
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())
        assertTrue(lines()!!.contains("waiting"))

        drainUntilStuck()

        val line = lines()!!
        assertTrue(line, line.contains("Couldn't sync"))
        assertTrue(line, line.contains("bad reply shape"))
    }

    @Test
    fun `a malformed reply is retried with back-off and then said as could not sync, never refused`() = runBlocking {
        val backend = FakeVehicleBackend().also { it.failWith = EngineFailure.Malformed("Couldn't save: bad shape") }
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())
        assertTrue(lines()!!.contains("waiting"))

        drainUntilStuck()

        val line = lines()!!
        assertTrue(line, line.contains("Couldn't sync"))
        assertTrue(line, line.contains("bad shape"))
        assertTrue(line, !line.contains("refused"))
    }

    @Test
    fun `a car refused on the drain is said refused, and an edit replaces it`() = runBlocking {
        FleetEngineStore.createVehicle(context, car())
        val backend = FakeVehicleBackend().also { it.failWith = EngineFailure.Refused(422, "name too long") }
        FleetEngineStore.backendOverride = backend

        assertEquals(1, FleetOutboxDrain.drain(context).stuck)

        val line = lines()!!
        assertTrue(line, line.contains("refused"))
        assertTrue(line, line.contains("name too long"))
        backend.failWith = null
        FleetEngineStore.setEngine(context, mac, "4.0L I6", System.currentTimeMillis())
        assertNull("the edit went through and cleared the refused marker", lines())
        assertEquals("4.0L I6", backend.vehicles.values.single().engine)
    }

    @Test
    fun `an edit that failed on a synced car is not overwritten by a newer engine row`() = runBlocking {
        val backend = FakeVehicleBackend()
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())
        val serverId = backend.vehicles.keys.single()
        backend.failWith = EngineFailure.Refused(503, "blip")
        FleetEngineStore.setEngine(context, mac, "local engine", System.currentTimeMillis())
        backend.vehicles[serverId] =
            backend.vehicles.getValue(serverId).copy(name = "Other phone", updatedAtMs = 99_000L)
        val t0 = System.currentTimeMillis() + HOUR_MS
        FleetOutboxDrain.drain(context, now = t0)

        FleetSync.pull(context, backend)

        assertEquals("Test Car", db.vehicleDao().getByMac(mac)?.name)
        assertEquals("local engine", db.vehicleDao().getByMac(mac)?.engine)
        backend.failWith = null
        assertEquals(1, FleetOutboxDrain.drain(context, now = t0 + HOUR_MS).succeeded)
        assertEquals("local engine", backend.vehicles.getValue(serverId).engine)
    }

    @Test
    fun `a dead token says to sign in and is never counted`() = runBlocking {
        val backend = FakeVehicleBackend().also {
            it.failWith = EngineFailure.Unauthorized("The engine no longer accepts this token. Sign in again.")
        }
        FleetEngineStore.backendOverride = backend
        FleetEngineStore.createVehicle(context, car())

        repeat(EventsOutboxDrain.MAX_ATTEMPTS + 2) { FleetOutboxDrain.drain(context) }

        assertTrue(lines()!!.contains("Sign in again"))
        assertEquals(0, pending().single().attempts)
        backend.failWith = null
        assertEquals(1, FleetOutboxDrain.drain(context).succeeded)
    }
}
