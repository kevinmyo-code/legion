package com.kevin.legion.backend

import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.VehicleSidecar
import com.kevin.legion.engine.fleet.FleetRecordBridge

/**
 * #556 review: the pull's second way to recognise a server car as one this phone already holds.
 *
 * The sidecar ([VehicleSidecar.serverId]) is the first way, but it is written only AFTER a push
 * succeeds. Two cases leave a server row with no sidecar for a car that is already here: the PUT
 * committed and its reply was lost (the same run's pull then sees the row), and a second phone on
 * the same household that holds the same dongle (both derive one `origin_guid` from the dongle
 * id, so the engine keeps one row). Without this the pull mints a second local car for each.
 */
internal object FleetPullAdopt {
    /**
     * The sidecar tying [r] to a local car whose own guid is [RemoteVehicle.originGuid], written now;
     * null when no local car matches, or the match already points at a different server car (that
     * mapping is never rewritten from here).
     */
    suspend fun byOriginGuid(db: CarDatabase, r: RemoteVehicle): VehicleSidecar? {
        val guid = r.originGuid ?: return null
        val car = db.vehicleDao().getAllIncludingArchived()
            .firstOrNull { FleetRecordBridge.vehicleGuid(it.obdMac) == guid }
            ?: return null
        if (db.vehicleSidecarDao().getByMac(car.obdMac) != null) return null
        val sidecar = VehicleSidecar(
            serverId = r.serverId,
            obdMac = car.obdMac,
            onboarded = car.onboarded,
            lastOdometerPromptAt = car.lastOdometerPromptAt,
            tripMilesSinceBaseline = car.tripMilesSinceBaseline,
        )
        db.vehicleSidecarDao().upsert(sidecar)
        return sidecar
    }
}
