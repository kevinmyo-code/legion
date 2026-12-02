package com.kevin.legion.backend

/**
 * A `public.vehicles` row as Postgres reports it
 * (`supabase/migrations/20260825000500_aspect_places_fleet.sql`) - the shape
 * [SupabaseFleetBackend] hands back after every write, and the shape [FleetReconcile] would copy
 * into a Room replica once one exists (see that object's own class doc for why vehicle/
 * service-history replica writes are NOT part of this wave).
 *
 * [odometerBaseline]/[odometerBaselineAtMs] are paired-or-neither at the database level
 * (`vehicles_odometer_baseline_paired`), mirrored here as two independently-nullable fields rather
 * than one combined type only because every other Remote* shape in this package does the same
 * (see [RemoteEvent]'s many nullable pairs) - the pairing invariant is the SERVER's to enforce, not
 * this DTO's.
 *
 * [updatedAtMs] is the server's own `updated_at` - the "as of" clock for the cache-first read path
 * (ticket 01 ruling 9), same role as [RemotePlace.updatedAtMs]. [originGuid] is the phase 4
 * migration-provenance column (`supabase/migrations/20260826000100_origin_guid.sql`) - null for a
 * vehicle created directly against the server, set only on a row [FleetBackend.uploadMigratedVehicle]
 * wrote. [FleetReconcile]'s diff reads it the same way [EventsReconcile]/[PantryReconcile] do.
 *
 * [archived] joined this shape at ticket 27 (`.scratch/backend-erp/issues/27-the-sidecar-has-no-cross-device-channel.md`,
 * "RULED 2026-08-29") - `supabase/migrations/20260829000200_vehicles_archived.sql`. It is USER
 * state, not device state (a car Kevin retired is retired everywhere), which is why it lives here
 * rather than in [com.kevin.legion.data.local.VehicleSidecar].
 *
 * [lastObdMac] joined at the live-sync fleet-pull ticket (2026-09-03), reversing part of ticket 26
 * ruling 14's "obdMac is never uploaded, it is a MAC address and a car can change dongles" - the
 * reversal is narrow and recorded in `memory/library/decisions.md`'s 2026-09-03 entry: identity
 * still never keys on this column (that half of ruling 14 stands), it is sent BEST-EFFORT on every
 * vehicle upsert purely as a REBUILD HINT, so a wiped phone that pulls this vehicle back down can
 * reconstruct the legacy [com.kevin.legion.data.local.Vehicle] row and its
 * [com.kevin.legion.data.local.VehicleSidecar] entry without waiting for the dongle to physically
 * reconnect. Nullable and possibly stale (the car may since have a different dongle, or none at
 * all) - see [FleetSync]'s own reconstruction logic for what happens when it is absent or already
 * claimed by another vehicle's sidecar.
 */
data class RemoteVehicle(
    val serverId: String,
    val name: String,
    val make: String,
    val model: String,
    val year: Int,
    val trim: String?,
    val engine: String?,
    val confirmed: Boolean,
    val odometerBaseline: Int?,
    val odometerBaselineAtMs: Long?,
    val updatedAtMs: Long,
    val deleted: Boolean,
    val originGuid: String?,
    val archived: Boolean,
    // Defaulted to null (unlike every other field on this DTO) so the pre-existing fakes in
    // FleetReconcileTest/MaintenanceScheduleReconcileTest/ObdSampleReconcileTest/
    // FleetEngineStoreVehicleCutoverTest/FleetEngineStoreServiceHistoryCutoverTest - none of which
    // exercise the hint - keep compiling unchanged. FleetSyncTest's own fake sets it explicitly
    // wherever the hint matters to what it is asserting.
    val lastObdMac: String? = null,
    // memory-and-vault ticket 13: the engine's `vehicles.plate`. Defaulted for the same reason as
    // [lastObdMac]; only the Django transport carries it (Supabase never had the column).
    val plate: String? = null,
)

/**
 * One already-seeded engine `Vehicle` record, ready for the one-time migration upload
 * ([FleetBackend.uploadMigratedVehicle]). [originGuid] is the record's own `records.guid`
 * (`EngineRecord.guid`) - the same idempotency key every other Phase 4 aspect uses.
 *
 * **CORRECTED 2026-08-29, ticket 26 (`.scratch/backend-erp/issues/26-the-fleet-cutover-for-real.md`):
 * this doc comment used to say no live upsert-by-serverId would ever exist. [FleetBackend.upsertVehicle]/
 * [VehicleUpload] is exactly that, now that fleet is a real cutover rather than a one-way
 * projection - see [VehicleUpload]'s own doc comment. [uploadMigratedVehicle] stays exactly as it
 * was: the one-time migration replay still needs an insert-if-absent-by-`origin_guid` primitive,
 * and the two coexist the same way [EventsBackend.uploadMigratedEvent]/[EventsBackend.upsert]
 * already do for Notes+Dates.
 */
data class MigratedVehicle(
    val originGuid: String,
    val name: String,
    val make: String,
    val model: String,
    val year: Int,
    val trim: String?,
    val engine: String?,
    val confirmed: Boolean,
    val odometerBaseline: Int?,
    val odometerBaselineAtMs: Long?,
)

/**
 * One vehicle's identity fields, ready for [FleetBackend.upsertVehicle] - the LIVE write primitive
 * ticket 26 (`.scratch/backend-erp/issues/26-the-fleet-cutover-for-real.md`) adds alongside
 * [MigratedVehicle]'s one-time-replay insert. **[serverId] is the whole of the identity decision**
 * (that ticket's "RULED 2026-08-29"): `null` means "no server row exists yet for this car" and
 * [SupabaseFleetBackend.upsertVehicle] does a genuine INSERT, returning the uuid Postgres assigns;
 * non-null means "update the row at this uuid", an ordinary `UPDATE ... WHERE id = :serverId`
 * touching only the columns this type carries (never `origin_guid`, which a live edit has no
 * business rewriting - see [RemoteVehicle.originGuid]'s own doc comment for what that column
 * means and why a live write leaves it alone).
 *
 * No `originGuid` field here at all, unlike [MigratedVehicle] - a live-created vehicle has no
 * migration provenance to record, and an existing row's `origin_guid` (if any) is preserved by the
 * UPDATE simply never mentioning that column, exactly as every other partial-PATCH DTO in this
 * package already does (see [VehicleWriteDto]'s own doc comment in [SupabaseFleetBackend]).
 *
 * [odometerBaseline]/[odometerBaselineAtMs] are paired-or-neither, same convention as
 * [RemoteVehicle] and the same server-side constraint (`vehicles_odometer_baseline_paired`) - the
 * caller (`vehicle/FleetEngineStore.kt`) is responsible for null-ing both together when the
 * driver has never actually stated an odometer reading, never sending a fabricated `0`.
 *
 * [archived] joined ticket 27 - see [RemoteVehicle.archived]'s own doc comment. Always sent
 * explicitly (never omitted): this is a full PATCH of every column this type carries, same
 * "every column always touched" posture the rest of this type already has.
 *
 * [lastObdMac] joined the live-sync fleet-pull ticket (2026-09-03) - see [RemoteVehicle.lastObdMac]'s
 * own doc comment. [com.kevin.legion.vehicle.FleetEngineStore.syncVehicleToServer] always sends the
 * car's current [com.kevin.legion.data.local.Vehicle.obdMac] here on every sync, so the hint stays
 * fresh; it is never read back into any decision this upload's own caller makes, only stored for a
 * future pull to use.
 */
data class VehicleUpload(
    val serverId: String?,
    val name: String,
    val make: String,
    val model: String,
    val year: Int,
    val trim: String?,
    val engine: String?,
    val confirmed: Boolean,
    val odometerBaseline: Int?,
    val odometerBaselineAtMs: Long?,
    val archived: Boolean,
    val lastObdMac: String?,
    /**
     * #556: the engine `origin_guid` a car with NO [serverId] yet is created under
     * (`FleetRecordBridge.vehicleGuid(obdMac)`, the guid its local record already carries). The
     * engine's `PUT fleet/vehicles/<origin_guid>/` creates on an unknown guid and updates on a known
     * one, so a retry after an unacknowledged create is one row. Ignored when [serverId] is set: an
     * existing car is always addressed by the guid the engine handed back, never a derived one.
     * Null with a null [serverId] is still refused (nothing to name the row by).
     */
    val originGuid: String? = null,
)

/**
 * A `public.service_history` row as Postgres reports it. [vehicleServerId] is the SERVER's own
 * `vehicles.id` (a uuid), never the engine's `Vehicle` record id and never the phone's `obdMac` -
 * [FleetReconcile] is the one place that translates between the three, because only it holds the
 * map from an engine `Vehicle` record's id to the server row [FleetBackend.uploadMigratedVehicle]
 * produced for it.
 *
 * [kind] is `"OBSERVED"` or `"ASSERTED"` (`FleetAspectSeeder.KIND_OPTIONS`) - **never confused with
 * `provenance`**, which this DTO does not even carry: every row this wave uploads is a phone-side
 * fact migrated verbatim, so provenance is uniformly `USER` server-side and there is nothing for a
 * caller here to branch on. `kind` is the one distinction that matters to a reader.
 */
data class RemoteServiceHistory(
    val serverId: String,
    val vehicleServerId: String,
    val serviceName: String,
    val mileage: Int?,
    val serviceDateEpochMs: Long?,
    val costCents: Long?,
    val kind: String,
    val updatedAtMs: Long,
    val deleted: Boolean,
    val originGuid: String?,
)

/**
 * One already-seeded engine `ServiceHistory` record, ready for
 * [FleetBackend.uploadMigratedServiceHistory]. [vehicleServerId] must already be resolved to the
 * server's own vehicle uuid before this is constructed - see [FleetReconcile]'s own doc comment for
 * why a `ServiceHistory` row can never upload ahead of its vehicle.
 */
data class MigratedServiceHistory(
    val originGuid: String,
    val vehicleServerId: String,
    val serviceName: String,
    val mileage: Int?,
    val serviceDateEpochMs: Long?,
    val costCents: Long?,
    val kind: String,
)

/**
 * One `service_history` row's identity + content fields, ready for
 * [FleetBackend.upsertServiceHistory] - the LIVE write primitive ticket 26 step 2
 * (`.scratch/backend-erp/issues/26-the-fleet-cutover-for-real.md`) adds alongside
 * [MigratedServiceHistory]'s one-time-replay insert, mirroring [VehicleUpload]'s shape exactly.
 * **[serverId] is the whole of the identity decision** (that ticket's "RULED 2026-08-29" - the
 * server's `id` uuid is canonical, never `origin_guid`): `null` means "no server row exists yet for
 * this local record" and [SupabaseFleetBackend.upsertServiceHistory] does a genuine INSERT,
 * returning the uuid Postgres assigns; non-null means "update the row at this uuid", an ordinary
 * `UPDATE ... WHERE id = :serverId` touching only the columns this type carries (never
 * `origin_guid`, for the identical reason [VehicleUpload]'s own doc comment gives - a live edit has
 * no business rewriting migration provenance).
 *
 * No `originGuid` field here, unlike [MigratedServiceHistory] - a live-created or live-edited row
 * has no migration provenance to record, and an existing row's `origin_guid` (if any) is preserved
 * by the UPDATE simply never mentioning that column.
 */
data class ServiceHistoryUpload(
    val serverId: String?,
    val vehicleServerId: String,
    val serviceName: String,
    val mileage: Int?,
    val serviceDateEpochMs: Long?,
    val costCents: Long?,
    val kind: String,
    /** The engine's address for this row (engine-brain ticket 03): the local record's `syncId` on
     * a first push, or the replica's `originGuid` for a row the engine already holds. Null where
     * neither is known; the Django transport then refuses in words, as before. */
    val originGuid: String? = null,
)

/**
 * A `public.drives` row as Postgres reports it (`supabase/migrations/20260826000200_fleet_drives.sql`).
 * [syncId] is [com.kevin.legion.data.local.Drive.syncId] carried verbatim - drives are NOT engine
 * records (`FleetAspectSeeder` defines only Vehicle/ServiceHistory/MaintenanceSchedule), so there is
 * no `records.guid` to key on and none of this type's siblings' `originGuid` machinery applies here.
 *
 * [gallons] is nullable with no zero default, carrying [com.kevin.legion.data.local.Drive.gallons]'
 * own rule forward: unknown fuel and no fuel are different facts, and collapsing them makes MPG lie.
 */
data class RemoteDrive(
    val serverId: String,
    val syncId: String,
    val vehicleServerId: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val miles: Double,
    val gallons: Double?,
    val endReason: String,
    val updatedAtMs: Long,
    val deleted: Boolean,
)

/**
 * One [com.kevin.legion.data.local.Drive] row, ready for [FleetBackend.upsertDrive].
 * [vehicleServerId] is already resolved to the server's vehicle uuid - see [RemoteServiceHistory]'s
 * own doc comment for why that translation belongs to [FleetReconcile], not this DTO.
 *
 * **Unlike [MigratedVehicle]/[MigratedServiceHistory], this is a genuine upsert, not a
 * check-then-insert migration record** - `drives.sync_id` is `NOT NULL UNIQUE` server-side, exactly
 * the same natural-key shape as [PlacesBackend.upsert]'s `label`, so Postgres's own `ON CONFLICT`
 * does the idempotency work and there is nothing to check for first.
 */
data class DriveUpload(
    val syncId: String,
    val vehicleServerId: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val miles: Double,
    val gallons: Double?,
    val endReason: String,
)

/**
 * A `public.code_events` row as Postgres reports it (`supabase/migrations/20260826000600_fleet_diagnostics_specs_build.sql`).
 * [syncId] is [com.kevin.legion.data.local.CodeEvent.syncId] carried verbatim - like [RemoteDrive],
 * this table has no engine-record counterpart, so it follows the drives pattern, not the vehicles
 * one. [codesJson]/[freezeFrameJson] stay raw JSON TEXT at this interface boundary (never
 * `JsonElement`) - the same choice [RemoteEvent.structuredMeta]'s own doc comment explains for
 * `EventFields`: only [SupabaseFleetBackend] needs to know these are `jsonb` server-side.
 * [freezeFrameJson] is `null`, never `""`, when the adapter returned no freeze frame - the phone's
 * `""`-means-absent convention is translated to a real absence by [FleetReconcile] before this type
 * is ever constructed, so a test against a fake backend can assert the translation happened without
 * needing a live Postgres connection to prove it.
 */
data class RemoteCodeEvent(
    val serverId: String,
    val syncId: String,
    val vehicleServerId: String,
    val occurredAtMs: Long,
    val mileage: Int?,
    val codesJson: String,
    val freezeFrameJson: String?,
    val provenance: String,
    val updatedAtMs: Long,
    val deleted: Boolean,
)

/** One [com.kevin.legion.data.local.CodeEvent] row, ready for [FleetBackend.upsertCodeEvent] - same
 * "genuine upsert by natural key, nothing to check for first" shape as [DriveUpload].
 *
 * [provenance] is asserted here, by [FleetReconcile], not left to the server column's own default -
 * CLAUDE.md section 4 rule 4 ("tag the provenance of every row") is a claim the PHONE makes, because
 * the phone is the thing that actually knows a dongle produced this row. A constant value is still
 * an explicit one; the alternative (omitting the column) would be the database guessing on the
 * client's behalf, correct today only by coincidence. Always `"DETERMINISTIC"` for this table - see
 * [RemoteCodeEvent]'s own doc comment. */
data class CodeEventUpload(
    val syncId: String,
    val vehicleServerId: String,
    val occurredAtMs: Long,
    val mileage: Int?,
    val codesJson: String,
    val freezeFrameJson: String?,
    val provenance: String,
)

/**
 * A `public.code_clear_events` row as Postgres reports it. [codesAfterJson] carries
 * [com.kevin.legion.data.local.CodeClearEvent.codesAfterJson]'s three-way distinction translated to
 * real absence: `null` means the re-read never completed (UNVERIFIED - the phone's `""`), a JSON
 * array text of `"[]"` means the re-read ran clean (CLEARED), and a non-empty JSON array text names
 * RETURNED's survivors. Collapsing `null` and `"[]"` here would erase exactly the distinction
 * `CodeClearEvent.kt`'s own doc comment calls load-bearing, so it is not collapsed.
 */
data class RemoteCodeClearEvent(
    val serverId: String,
    val syncId: String,
    val vehicleServerId: String,
    val occurredAtMs: Long,
    val mileage: Int?,
    val codesBeforeJson: String,
    val freezeFrameJson: String?,
    val codesAfterJson: String?,
    val outcome: String,
    val ackRaw: String,
    val provenance: String,
    val updatedAtMs: Long,
    val deleted: Boolean,
)

/** One [com.kevin.legion.data.local.CodeClearEvent] row, ready for
 * [FleetBackend.upsertCodeClearEvent] - same upsert-by-syncId shape as [CodeEventUpload].
 * [provenance] is asserted by [FleetReconcile] the same way - see [CodeEventUpload]'s own doc
 * comment for why a constant still has to be sent explicitly. Always `"DETERMINISTIC"`. */
data class CodeClearEventUpload(
    val syncId: String,
    val vehicleServerId: String,
    val occurredAtMs: Long,
    val mileage: Int?,
    val codesBeforeJson: String,
    val freezeFrameJson: String?,
    val codesAfterJson: String?,
    val outcome: String,
    val ackRaw: String,
    val provenance: String,
)

/**
 * A `public.oil_analyses` row as Postgres reports it. [provenance] is always `"USER"` here -
 * `OilAnalysis.kt`'s own doc comment says these are voice-entered or typed by the driver
 * transcribing a lab report, the one place this wave's provenance choice diverges from its three
 * DETERMINISTIC siblings (`code_events`/`code_clear_events`/`chassis_quirks`), per the migration
 * file's own header. Every ppm/percent field is nullable with no zero default: `null` means the lab
 * did not report that element, never that it measured zero of it.
 */
data class RemoteOilAnalysis(
    val serverId: String,
    val syncId: String,
    val vehicleServerId: String,
    val analyzedAtMs: Long,
    val mileage: Int?,
    val oilBrand: String,
    val oilGrade: String,
    val drainIntervalMiles: Int?,
    val iron: Int?,
    val copper: Int?,
    val lead: Int?,
    val tin: Int?,
    val aluminum: Int?,
    val chromium: Int?,
    val nickel: Int?,
    val sodium: Int?,
    val potassium: Int?,
    val silicon: Int?,
    val boron: Int?,
    val magnesium: Int?,
    val fuelPercent: Double?,
    val waterPercent: Double?,
    val tbn: Double?,
    val viscosityCst: Double?,
    val labNotes: String,
    val provenance: String,
    val updatedAtMs: Long,
    val deleted: Boolean,
)

/** One [com.kevin.legion.data.local.OilAnalysis] row, ready for [FleetBackend.upsertOilAnalysis] -
 * same upsert-by-syncId shape as [CodeEventUpload]. [provenance] is asserted by [FleetReconcile] -
 * always `"USER"` here, the one place this wave's provenance choice diverges from its
 * DETERMINISTIC siblings (see [RemoteOilAnalysis]'s own doc comment): a person transcribed a lab
 * report, code did not derive these numbers. */
data class OilAnalysisUpload(
    val syncId: String,
    val vehicleServerId: String,
    val analyzedAtMs: Long,
    val mileage: Int?,
    val oilBrand: String,
    val oilGrade: String,
    val drainIntervalMiles: Int?,
    val iron: Int?,
    val copper: Int?,
    val lead: Int?,
    val tin: Int?,
    val aluminum: Int?,
    val chromium: Int?,
    val nickel: Int?,
    val sodium: Int?,
    val potassium: Int?,
    val silicon: Int?,
    val boron: Int?,
    val magnesium: Int?,
    val fuelPercent: Double?,
    val waterPercent: Double?,
    val tbn: Double?,
    val viscosityCst: Double?,
    val labNotes: String,
    val provenance: String,
)

/**
 * A `public.chassis_quirks` row as Postgres reports it. **No `vehicleServerId`, unlike this wave's
 * other three tables** - `chassis_quirks` is household-shared reference data parsed from a bundled
 * JSON asset, not a per-vehicle observation (the migration's own comment: "hence no vehicle_id").
 * [mileageLow]/[mileageHigh]/[costLowCents]/[costHighCents] are `null` for "no bound"/"unknown" -
 * the phone's `-1` sentinel (`ChassisQuirk.mileageLow`/`costLow` etc.) is translated to a real
 * absence by [FleetReconcile] before this type is ever constructed, same posture as
 * [RemoteCodeEvent.freezeFrameJson]. Cost is cents (`Long`), converted from the phone's USD `Int` at
 * the same boundary - CLAUDE.md section 3.
 */
data class RemoteChassisQuirk(
    val quirkId: String,
    val chassis: String,
    val engine: String,
    val title: String,
    val symptom: String,
    val verificationSteps: String,
    val mileageLow: Int?,
    val mileageHigh: Int?,
    val severity: String,
    val costLowCents: Long?,
    val costHighCents: Long?,
    val fixNotes: String,
    val sourceUrl: String,
    val provenance: String,
    val updatedAtMs: Long,
)

/** One [com.kevin.legion.data.local.ChassisQuirk] row, ready for [FleetBackend.upsertChassisQuirk].
 * **A genuine REPLACE-on-conflict upsert, always writing every column** - matching
 * `ChassisQuirk.kt`'s own local `OnConflictStrategy.REPLACE` semantics and the migration's own
 * comment ("REPLACE semantics reference content re-seeded on APK updates"), because unlike
 * [DriveUpload] this table's content CAN legitimately change between calls (a corrected mileage
 * window shipped in a later APK, say) and a plain insert-if-absent would never pick that up.
 * [provenance] is asserted by [FleetReconcile], same posture as [CodeEventUpload]'s own doc
 * comment - always `"DETERMINISTIC"` (parsed from a bundled JSON asset by code). */
data class ChassisQuirkUpload(
    val quirkId: String,
    val chassis: String,
    val engine: String,
    val title: String,
    val symptom: String,
    val verificationSteps: String,
    val mileageLow: Int?,
    val mileageHigh: Int?,
    val severity: String,
    val costLowCents: Long?,
    val costHighCents: Long?,
    val fixNotes: String,
    val sourceUrl: String,
    val provenance: String,
)

/**
 * A `public.vehicle_specs` row as Postgres reports it (this wave's migration). **[vehicleServerId]
 * IS the primary key, not a separate row id** - `vehicle_id uuid primary key references
 * public.vehicles (id)`, one row per vehicle, matching [com.kevin.legion.data.local.VehicleSpec]'s
 * own `@PrimaryKey val vehicleId` and its DAO's REPLACE-on-conflict local semantics. No
 * `deleted_at` column (the table's own comment: it is a per-vehicle encyclopedia entry, refreshed in
 * place, not a soft-deletable fact log) - so unlike every `syncId`-keyed sibling in this file there is
 * no `deleted` field here either.
 *
 * [decodedAtMs] is `null` for "never decoded" - [com.kevin.legion.data.local.VehicleSpec.decodedAt]'s
 * `0L` sentinel is translated to a real absence by [FleetReconcile] before this type is ever
 * constructed, same posture as [RemoteChassisQuirk.mileageLow]'s `-1`.
 */
data class RemoteVehicleSpec(
    val vehicleServerId: String,
    val vin: String,
    val engineCylinders: Int?,
    val displacementL: Double?,
    val engineHp: Int?,
    val engineConfig: String,
    val fuelType: String,
    val transmissionStyle: String,
    val transmissionSpeeds: String,
    val driveType: String,
    val bodyClass: String,
    val doors: Int?,
    val series: String,
    val vehicleType: String,
    val manufacturer: String,
    val plantCity: String,
    val plantCountry: String,
    val paintColor: String,
    val paintCode: String,
    val buildNotes: String,
    val decodedAtMs: Long?,
    val provenance: String,
    val updatedAtMs: Long,
)

/** One [com.kevin.legion.data.local.VehicleSpec] row, ready for [FleetBackend.upsertVehicleSpec] -
 * a genuine REPLACE-on-conflict by [vehicleServerId], always writing every column, matching
 * [ChassisQuirkUpload]'s "content can legitimately change between calls" posture (a re-decode
 * refreshing the vPIC fields is exactly that kind of legitimate change). [provenance] is asserted
 * by [FleetReconcile], same "the phone asserts it explicitly" posture as [CodeEventUpload] - always
 * `"DETERMINISTIC"` per the migration file's header: mostly a machine VIN decode, the three manual
 * paint/notes columns notwithstanding. */
data class VehicleSpecUpload(
    val vehicleServerId: String,
    val vin: String,
    val engineCylinders: Int?,
    val displacementL: Double?,
    val engineHp: Int?,
    val engineConfig: String,
    val fuelType: String,
    val transmissionStyle: String,
    val transmissionSpeeds: String,
    val driveType: String,
    val bodyClass: String,
    val doors: Int?,
    val series: String,
    val vehicleType: String,
    val manufacturer: String,
    val plantCity: String,
    val plantCountry: String,
    val paintColor: String,
    val paintCode: String,
    val buildNotes: String,
    val decodedAtMs: Long?,
    val provenance: String,
)

/**
 * A `public.build_entries` row as Postgres reports it (this wave's migration). [costCents] is
 * `Long` cents (CLAUDE.md section 3) - [com.kevin.legion.data.local.BuildEntry.cost] is a `Double`
 * of DOLLARS on the phone (that class's own doc comment records why it was left that way rather
 * than migrated alongside `ServiceRecord.costCents`), so the dollars-to-cents conversion happens at
 * this upload boundary, in [FleetReconcile] for the same testability reason as every other
 * conversion in this wave. `null` means the driver logged what was done with no dollar figure,
 * never `0`, which would assert it was free.
 */
data class RemoteBuildEntry(
    val serverId: String,
    val syncId: String,
    val vehicleServerId: String,
    val entryType: String,
    val title: String,
    val vendor: String,
    val partNumber: String,
    val costCents: Long?,
    val loggedAtMs: Long,
    val mileage: Int?,
    val notes: String,
    val provenance: String,
    val updatedAtMs: Long,
    val deleted: Boolean,
)

/** One [com.kevin.legion.data.local.BuildEntry] row, ready for [FleetBackend.upsertBuildEntry] -
 * same "genuine upsert by natural key, nothing to check for first" shape as [DriveUpload]: the phone
 * never edits a build entry once logged (`BuildEntryDao`'s own doc comment on why `delete` is
 * dormant), so every call here is either a fresh insert or a harmless re-post of identical data.
 * [provenance] is asserted by [FleetReconcile] - always `"USER"`, a driver-authored logbook line, per
 * the migration file's own header. */
data class BuildEntryUpload(
    val syncId: String,
    val vehicleServerId: String,
    val entryType: String,
    val title: String,
    val vendor: String,
    val partNumber: String,
    val costCents: Long?,
    val loggedAtMs: Long,
    val mileage: Int?,
    val notes: String,
    val provenance: String,
)

/**
 * A `public.drive_reassignments` row as Postgres reports it (this wave's migration). A correction
 * RULE over `drives`, not a mutation of the drives themselves - see
 * [com.kevin.legion.data.local.DriveReassignment]'s own class doc for why a rule, not a re-key, is
 * the only safe shape given `drives`' UNION sync semantics. [vehicleServerId] names the car the
 * window is CURRENTLY (mis)attributed to, [newVehicleServerId] the car it should be attributed to
 * instead - ticket 10 calls a lost or mis-parented row here the serious case, not a cosmetic one,
 * because it is the record of a drive having been attributed to the wrong car.
 */
/**
 * One [com.kevin.legion.data.local.OdbSample] row, ready for [FleetBackend.uploadObdSampleBatch] -
 * built and uploaded by [ObdSampleReconcile], not by this file's own [FleetReconcile] wave. See
 * that reconcile's own class doc for why the last of fleet's tables gets a sibling object instead
 * of a twelfth wave here: volume (26,059 rows and ~600/day as of 2026-08-29,
 * `.scratch/backend-erp/issues/14-a-vehicle-row-is-co-owned.md`'s "obd_samples question") needs a
 * resumable batched upload, not the whole-table diff every other wave in this file does.
 *
 * [vehicleServerId] is already resolved to the server's vehicle uuid, same convention as
 * [DriveUpload]/[CodeEventUpload] - the obdMac -> guid -> server-uuid translation is
 * [ObdSampleReconcile]'s job, not this DTO's or [SupabaseFleetBackend]'s.
 */
data class ObdSampleUpload(
    val vehicleServerId: String,
    val pid: String,
    val value: Double,
    val unit: String,
    val recordedAtMs: Long,
    val lat: Double?,
    val lng: Double?,
)

/**
 * One `public.obd_samples` row as Postgres reports it, for [FleetBackend.fetchObdSamplesSince]'s
 * WINDOWED pull (live-sync ticket, Kevin's OBD-volume ruling 2026-09-03: "recent window only",
 * widened from roughly 30 days to 365 on 2026-10-17, see [ObdSamplePull.BACKFILL_WINDOW_DAYS]).
 * No `serverId`/`syncId` at all - the table's own natural key is
 * `(vehicle_id, pid, recorded_at)` (its own `on conflict do nothing`, per [ObdSampleUpload]'s own
 * doc comment), which [FleetSync]'s pull-side dedup matches against directly rather than needing a
 * separate identity column. No `deleted`/`deleted_at` either - `obd_samples` has no tombstone
 * column at all (telemetry is append-only and never corrected), so a pull here is pure insert-if-
 * absent, never a merge.
 */
data class RemoteObdSample(
    val vehicleServerId: String,
    val pid: String,
    val value: Double,
    val unit: String,
    val recordedAtMs: Long,
    val lat: Double?,
    val lng: Double?,
)

/**
 * ONE page of [RemoteObdSample] rows, for [FleetBackend.fetchObdSamplesPage]. [nextSinceMs] is the
 * `recorded_at` of the page's last row when more may follow (the engine's `next`), or null on the
 * last page. It is INCLUSIVE - the next request re-serves the boundary instant - so a caller
 * dedupes on the natural key, which [ObdSamplePull] does.
 */
data class RemoteObdSamplePage(val samples: List<RemoteObdSample>, val nextSinceMs: Long?)

/**
 * ONE page of the ARRIVAL-ordered feed (`created_at`, i.e. when the engine stored the sample, not
 * when it was read from the car), for [FleetBackend.fetchObdSamplesArrivalPage].
 *
 * The cursor is kept as the engine's own strings, never converted to milliseconds: `created_at`
 * has microsecond precision and a batch gives every row the same value, so a truncated cursor
 * would no longer match the tie it is meant to step past.
 *
 * @param hasMore the engine said a full page came back, so ask again from the cursor.
 * @param cursorReceivedAfter the `received_after` to send next: the engine's `next` on a full
 *   page, otherwise the last row's `created_at`. Null only for an empty page (keep the old cursor).
 * @param cursorAfterId the `after_id` that goes with it; null on a final page, where the next
 *   request is inclusive and the repeated rows are deduped.
 */
data class RemoteObdArrivalPage(
    val samples: List<RemoteObdSample>,
    val hasMore: Boolean,
    val cursorReceivedAfter: String?,
    val cursorAfterId: String?,
)

data class RemoteDriveReassignment(
    val serverId: String,
    val syncId: String,
    val vehicleServerId: String,
    val newVehicleServerId: String,
    val fromAtMs: Long,
    val toAtMs: Long,
    val provenance: String,
    val updatedAtMs: Long,
    val deleted: Boolean,
)

/** One [com.kevin.legion.data.local.DriveReassignment] row, ready for
 * [FleetBackend.upsertDriveReassignment] - same upsert-by-syncId shape as [BuildEntryUpload].
 * [provenance] is asserted by [FleetReconcile] - always `"USER"`, a correction a person made in the
 * car manager UI, per the migration file's own header. */
data class DriveReassignmentUpload(
    val syncId: String,
    val vehicleServerId: String,
    val newVehicleServerId: String,
    val fromAtMs: Long,
    val toAtMs: Long,
    val provenance: String,
)

/**
 * A `public.maintenance_schedules` row as Postgres reports it
 * (`supabase/migrations/20260825000500_aspect_places_fleet.sql`,
 * `20260901000200_maintenance_schedules_never_done_default.sql`). **No `last_done_mileage`/
 * `last_done_date` here, by design, matching the engine's own decision** - the table's own DDL
 * comment says so directly: "is this due" is derived by reading the latest matching
 * `service_history` row against these intervals, never stored a second time (see
 * [com.kevin.legion.engine.fleet.FleetRecordBridge.projectAnchorLegacy]'s own doc for the identical
 * rule on the phone side). [neverDone] defaults `false` on both sides as of the migration above.
 * [intervalSource] is free TEXT, matching [com.kevin.legion.data.local.MaintenanceItem.intervalSource]'s
 * own "widening an enum stored as TEXT is not a migration" posture.
 */
data class RemoteMaintenanceSchedule(
    val serverId: String,
    val vehicleServerId: String,
    val serviceName: String,
    val intervalMiles: Int?,
    val intervalMonths: Int?,
    val intervalSource: String,
    val neverDone: Boolean,
    val provenance: String,
    val updatedAtMs: Long,
    val deleted: Boolean,
)

/**
 * One [com.kevin.legion.data.local.MaintenanceItem] row, ready for
 * [FleetBackend.upsertMaintenanceSchedule] - [MaintenanceScheduleReconcile]'s upload, mirroring
 * [ChassisQuirkUpload]/[VehicleSpecUpload]'s REPLACE-on-conflict shape rather than
 * [ServiceHistoryUpload]'s check-then-insert one: a schedule's interval or `neverDone` flag CAN
 * legitimately change between runs (a driver-confirmed interval edit, a `set_never_done` call), so
 * re-uploading is expected to overwrite the server row wholesale, not to be treated as a duplicate.
 * **[serviceName] is [MaintenanceScheduleReconcile]'s to set, not necessarily the local row's own
 * casing** - see that object's own class doc for why it prefers an already-on-file server casing
 * when one matches under [com.kevin.legion.engine.fleet.FleetRecordBridge.serviceNameMatchKey], so
 * this upload never creates a same-service near-duplicate that differs only by case or whitespace.
 * No `originGuid` - `maintenance_items` has no portable guid of its own (composite local primary
 * key `(vehicleId, serviceName)`), matching [ChassisQuirkUpload]'s "natural key IS the identity"
 * posture. [provenance] is asserted explicitly by [MaintenanceScheduleReconcile] - always `"USER"`,
 * per [RemoteMaintenanceSchedule]'s own column default and this table's DDL comment: every row on
 * file is either a driver-typed interval or LEGION's own SEEDED/LOOKUP guess the driver is free to
 * correct, never a machine-verified fact the way `code_events` is.
 */
data class MaintenanceScheduleUpload(
    val vehicleServerId: String,
    val serviceName: String,
    val intervalMiles: Int?,
    val intervalMonths: Int?,
    val intervalSource: String,
    val neverDone: Boolean,
    val provenance: String,
)

/**
 * The Phase 4 fleet seam for `vehicles`, `service_history`, `drives` (wave 1), `code_events`,
 * `code_clear_events`, `oil_analyses`, `chassis_quirks` (wave 3), and `vehicle_specs`,
 * `build_entries`, `drive_reassignments` (this wave, the last three tables) -
 * `.scratch/backend-erp/issues/10-fleet-cutover.md`. Mirrors [PlacesBackend]/[EventsBackend]'s shape
 * exactly: narrow, no [io.github.jan.supabase.SupabaseClient] in any signature, every function
 * returns [Result] rather than throwing or returning a nullable. Every fleet table now has a server
 * home.
 *
 * **The identity split that makes this interface interesting.** `vehicles` and `service_history`
 * are engine records (`FleetAspectSeeder` defines Vehicle, ServiceHistory, MaintenanceSchedule), so
 * they upload keyed on `origin_guid` from `records.guid`, exactly like [EventsBackend.uploadMigratedEvent]/
 * the removed pantry `uploadMigratedReceipt`. `drives`, `code_events`, `code_clear_events`,
 * `oil_analyses`, `build_entries` and `drive_reassignments` are NOT engine records - each already
 * carried its own portable `syncId` before any of this existed (confirmed against
 * `sync/SyncEngine.kt`'s registry and each `@Entity`), so all six upsert by that natural key instead,
 * exactly like [PlacesBackend.upsert]'s `label`. `chassis_quirks` is a THIRD shape: household-shared
 * reference data keyed on its own natural `quirkId`, with no `vehicleServerId` at all. `vehicle_specs`
 * is a FOURTH shape again - keyed on its own natural `vehicleId` (`SyncEngine.kt`'s `naturalPk = true`
 * entry), one row per vehicle, `vehicle_id` doubling as both primary key and the foreign key to
 * `vehicles.id` - so unlike `chassis_quirks` it DOES carry a `vehicleServerId`, but unlike the six
 * `syncId`-keyed tables that id IS the whole identity, not a parallel key alongside a separate row id.
 * Four identity shapes in one aspect, because the aspect genuinely has four, not because this
 * interface picked one arbitrarily.
 */
interface FleetBackend {
    /** Every active (not soft-deleted) vehicle, server-side. Used to refresh a Room replica once
     * one exists, and (this wave) to resolve an engine `Vehicle` record's server-side uuid for
     * uploading its `ServiceHistory`/`Drive` children. Never called from a hot-path read. */
    suspend fun fetchActiveVehicles(): Result<List<RemoteVehicle>>

    /** The one-time migration upload for an engine `Vehicle` record not yet mirrored server-side.
     * `Result.success(false)` means a row with this [MigratedVehicle.originGuid] was already present
     * (a re-run, per ticket 05 phase 4 step 1: "a re-run is free"). `Result.failure` means the
     * request itself did not complete. */
    suspend fun uploadMigratedVehicle(vehicle: MigratedVehicle): Result<Boolean>

    /** The live cutover write (ticket 26): insert when [VehicleUpload.serverId] is null, update
     * the named row otherwise. See [VehicleUpload]'s own doc comment for the full identity
     * contract - this is deliberately NOT keyed on `origin_guid`, which stays a migration-only
     * concept. Returns the row Postgres now holds, so a first insert can record the uuid it was
     * just assigned. */
    suspend fun upsertVehicle(vehicle: VehicleUpload): Result<RemoteVehicle>

    /** Every active (not soft-deleted) service-history row, server-side. Used to refresh a Room
     * replica once one exists. Never called from a hot-path read. */
    suspend fun fetchActiveServiceHistory(): Result<List<RemoteServiceHistory>>

    /** The one-time migration upload for an engine `ServiceHistory` record. Same idempotency
     * contract as [uploadMigratedVehicle]. [MigratedServiceHistory.vehicleServerId] must already
     * name a vehicle this backend has accepted - a foreign key violation here is not translated
     * into a friendlier failure, because it means [FleetReconcile] tried to upload a service-history
     * row ahead of its vehicle, which is a caller bug, not an expected outcome. */
    suspend fun uploadMigratedServiceHistory(history: MigratedServiceHistory): Result<Boolean>

    /** The live cutover write (ticket 26 step 2): insert when [ServiceHistoryUpload.serverId] is
     * null, update the named row otherwise. See [ServiceHistoryUpload]'s own doc comment for the
     * full identity contract - same shape as [upsertVehicle], deliberately NOT keyed on
     * `origin_guid`. Returns the row Postgres now holds, so a first insert can record the uuid it
     * was just assigned. */
    suspend fun upsertServiceHistory(history: ServiceHistoryUpload): Result<RemoteServiceHistory>

    /** Every active (not soft-deleted) drive, server-side. Used to refresh the Room replica (the
     * `drives` table itself - see [FleetReconcile]'s own class doc for why no separate replica
     * table is needed here). Never called from a hot-path read. */
    suspend fun fetchActiveDrives(): Result<List<RemoteDrive>>

    /** Upserts by [DriveUpload.syncId] (`drives.sync_id`'s own unique constraint) - reposts of an
     * already-uploaded drive are free, matching [PlacesBackend.upsert]'s reactivation shape. A
     * drive, once finalised, never changes (`Drive`'s own class doc: "no update, no delete"), so
     * every call here is either a genuinely new drive or a harmless no-op re-upload, never an edit. */
    suspend fun upsertDrive(drive: DriveUpload): Result<RemoteDrive>

    /** Every active (not soft-deleted) code event, server-side. Used to refresh the Room replica
     * (the `code_events` table itself - same "no separate replica table needed" reasoning as
     * [fetchActiveDrives]). Never called from a hot-path read. */
    suspend fun fetchActiveCodeEvents(): Result<List<RemoteCodeEvent>>

    /** Upserts by [CodeEventUpload.syncId] (`code_events.sync_id`'s own unique constraint) - same
     * "no update, no delete, so a repost is always free" posture as [upsertDrive]. */
    suspend fun upsertCodeEvent(event: CodeEventUpload): Result<RemoteCodeEvent>

    /** Every active (not soft-deleted) code-clear event, server-side. Same replica role as
     * [fetchActiveCodeEvents]. */
    suspend fun fetchActiveCodeClearEvents(): Result<List<RemoteCodeClearEvent>>

    /** Upserts by [CodeClearEventUpload.syncId] - same shape as [upsertCodeEvent]. */
    suspend fun upsertCodeClearEvent(event: CodeClearEventUpload): Result<RemoteCodeClearEvent>

    /** Every active (not soft-deleted) oil analysis, server-side. Same replica role as
     * [fetchActiveCodeEvents]. */
    suspend fun fetchActiveOilAnalyses(): Result<List<RemoteOilAnalysis>>

    /** Upserts by [OilAnalysisUpload.syncId] - same shape as [upsertCodeEvent]. */
    suspend fun upsertOilAnalysis(analysis: OilAnalysisUpload): Result<RemoteOilAnalysis>

    /** Every chassis quirk, server-side (`chassis_quirks` has no `deleted_at` column at all - see
     * [RemoteChassisQuirk]'s own doc comment). Used to refresh the Room replica (the
     * `chassis_quirks` table itself, which already plays this dual role locally via
     * `ChassisQuirkDao.upsertAll`'s `OnConflictStrategy.REPLACE`). */
    suspend fun fetchChassisQuirks(): Result<List<RemoteChassisQuirk>>

    /** Upserts by [ChassisQuirkUpload.quirkId] - a genuine REPLACE-on-conflict, always overwriting
     * every column, per [ChassisQuirkUpload]'s own doc comment on why this table cannot use
     * insert-if-absent the way [upsertCodeEvent] and its siblings do. */
    suspend fun upsertChassisQuirk(quirk: ChassisQuirkUpload): Result<RemoteChassisQuirk>

    /** Every vehicle_spec row, server-side (no `deleted_at` filter - see [RemoteVehicleSpec]'s own
     * doc comment for why this table has no such column). Used to refresh the Room replica (the
     * `vehicle_specs` table itself, which already plays this dual role locally via
     * `VehicleSpecDao.upsertStamped`'s `OnConflictStrategy.REPLACE`). */
    suspend fun fetchVehicleSpecs(): Result<List<RemoteVehicleSpec>>

    /** Upserts by [VehicleSpecUpload.vehicleServerId] (`vehicle_specs.vehicle_id`'s own PK/FK) - a
     * genuine REPLACE-on-conflict, always overwriting every column, same posture as
     * [upsertChassisQuirk]. */
    suspend fun upsertVehicleSpec(spec: VehicleSpecUpload): Result<RemoteVehicleSpec>

    /** Every active (not soft-deleted) build-sheet entry, server-side. Used to refresh the Room
     * replica (the `build_entries` table itself - same "no separate replica table needed" reasoning
     * as [fetchActiveDrives]). Never called from a hot-path read. */
    suspend fun fetchActiveBuildEntries(): Result<List<RemoteBuildEntry>>

    /** Upserts by [BuildEntryUpload.syncId] (`build_entries.sync_id`'s own unique constraint) - same
     * "no update, no delete, so a repost is always free" posture as [upsertDrive]. */
    suspend fun upsertBuildEntry(entry: BuildEntryUpload): Result<RemoteBuildEntry>

    /** Every active (not soft-deleted) drive-reassignment correction, server-side. Same replica role
     * as [fetchActiveBuildEntries]. */
    suspend fun fetchActiveDriveReassignments(): Result<List<RemoteDriveReassignment>>

    /** Upserts by [DriveReassignmentUpload.syncId] - same shape as [upsertBuildEntry]. A client
     * retry of an already-applied correction is a legitimate no-op re-post, per the migration file's
     * own comment on why this table carries no CHECK against naming the same vehicle twice. */
    suspend fun upsertDriveReassignment(reassignment: DriveReassignmentUpload): Result<RemoteDriveReassignment>

    /** Every active (not soft-deleted) maintenance schedule, server-side. Used by
     * [MaintenanceScheduleReconcile] both to refresh its "server already has this casing of the
     * service name" map (see [MaintenanceScheduleUpload]'s own doc) and to diff against the local
     * table. Never called from a hot-path read. */
    suspend fun fetchActiveMaintenanceSchedules(): Result<List<RemoteMaintenanceSchedule>>

    /** Upserts by `(vehicle_id, service_name)` (`maintenance_schedules_unique_per_vehicle`'s own
     * unique constraint) - a genuine REPLACE-on-conflict, always overwriting every column, same
     * posture as [upsertChassisQuirk]/[upsertVehicleSpec]. */
    suspend fun upsertMaintenanceSchedule(schedule: MaintenanceScheduleUpload): Result<RemoteMaintenanceSchedule>

    /**
     * Bulk-upserts a batch onto `(vehicle_id, pid, recorded_at)` (the table's own natural key,
     * `on conflict do nothing` server-side per the migration's own comment) - a re-post of an
     * already-present sample is silently ignored, never an error. Returns `Result.success(Unit)`
     * rather than a per-row "was this new" signal: unlike [uploadMigratedVehicle]'s
     * check-then-insert shape, there is nothing here to check first, and decoding 500 rows back
     * just to count how many were genuinely new would spend the exact request-size budget
     * [ObdSampleReconcile]'s batching exists to protect. [ObdSampleReconcile.Report.uploaded]
     * counts by batch size attempted instead, the same "a repost still counts" convention
     * [DriveReport.uploaded]'s own doc comment states for `drives`.
     */
    suspend fun uploadObdSampleBatch(batch: List<ObdSampleUpload>): Result<Unit>

    /**
     * A HEAD-only exact count of `obd_samples`, no rows downloaded - deliberately NOT
     * [fetchActiveVehicles]'s shape. [ObdSampleReconcile]'s own class doc explains at length why a
     * full-row `fetchActiveX` here would "defeat the entire batching effort for a report line"; a
     * `Prefer: count=exact` HEAD request pays for none of that, only a number in the response's
     * `Content-Range` header, so [ObdSampleReconcile.maybeAutoRun] can still say something honest
     * about the server's state after a run without re-opening that tradeoff.
     */
    suspend fun countObdSamples(): Result<Long>

    // =============================================================================================
    // Live pull (`FleetSync`, live-sync map ticket "fleet pull", 2026-09-03) - every `fetchChangedX
    // Since` below is the tombstone-INCLUDING sibling of this file's `fetchActiveX` methods above,
    // the same widening [LedgerConfigBackend.fetchChangedCategoriesSince] made over its own
    // `fetchActiveX`-shaped predecessor. A `fetchActiveX` filters `deleted_at IS NULL` at the query
    // level, which is exactly what made a tombstone unreachable for `EventsReconcile` before that was
    // fixed - see this map's own class doc on the map's "what was actually wrong" section. These
    // methods exist ALONGSIDE `fetchActiveX`, never replacing it: `FleetReconcile`/
    // `MaintenanceScheduleReconcile`/`ObdSampleReconcile`'s own upload-then-refill logic keeps using
    // `fetchActiveX` unchanged, per this ticket's own "do not touch the two batch reconciles' upload
    // logic" instruction.
    // =============================================================================================

    /** Every vehicle changed at or after [sinceMs], tombstones included - `deleted_at` is NOT
     * filtered, unlike [fetchActiveVehicles]. **Defaults to an empty result** - every fake
     * `FleetBackend` predating this ticket (`FleetReconcileTest`/`ObdSampleReconcileTest`/etc.)
     * exercises only the upload-side methods above and has no reason to implement a pull it never
     * calls; [SupabaseFleetBackend] and `FleetSyncTest`'s own fake both override every method in
     * this section for real. */
    suspend fun fetchChangedVehiclesSince(sinceMs: Long): Result<List<RemoteVehicle>> = Result.success(emptyList())

    /** Every service-history row changed at or after [sinceMs], tombstones included. Same default
     * as [fetchChangedVehiclesSince]. */
    suspend fun fetchChangedServiceHistorySince(sinceMs: Long): Result<List<RemoteServiceHistory>> = Result.success(emptyList())

    /** Every drive changed at or after [sinceMs], tombstones included. Same default as
     * [fetchChangedVehiclesSince]. */
    suspend fun fetchChangedDrivesSince(sinceMs: Long): Result<List<RemoteDrive>> = Result.success(emptyList())

    /** Every code event changed at or after [sinceMs], tombstones included. Same default as
     * [fetchChangedVehiclesSince]. */
    suspend fun fetchChangedCodeEventsSince(sinceMs: Long): Result<List<RemoteCodeEvent>> = Result.success(emptyList())

    /** Every code-clear event changed at or after [sinceMs], tombstones included. Same default as
     * [fetchChangedVehiclesSince]. */
    suspend fun fetchChangedCodeClearEventsSince(sinceMs: Long): Result<List<RemoteCodeClearEvent>> = Result.success(emptyList())

    /** Every oil analysis changed at or after [sinceMs], tombstones included. Same default as
     * [fetchChangedVehiclesSince]. */
    suspend fun fetchChangedOilAnalysesSince(sinceMs: Long): Result<List<RemoteOilAnalysis>> = Result.success(emptyList())

    /** Every vehicle_spec row changed at or after [sinceMs]. No tombstone parameter to widen - this
     * table has no `deleted_at` column at all (see [RemoteVehicleSpec]'s own doc comment), so this is
     * simply the incremental-by-`updated_at` sibling of [fetchVehicleSpecs]'s unconditional full
     * fetch, not a tombstone widening. Same default as [fetchChangedVehiclesSince]. */
    suspend fun fetchChangedVehicleSpecsSince(sinceMs: Long): Result<List<RemoteVehicleSpec>> = Result.success(emptyList())

    /** Every build-sheet entry changed at or after [sinceMs], tombstones included. Same default as
     * [fetchChangedVehiclesSince]. */
    suspend fun fetchChangedBuildEntriesSince(sinceMs: Long): Result<List<RemoteBuildEntry>> = Result.success(emptyList())

    /** Every drive-reassignment correction changed at or after [sinceMs], tombstones included. Same
     * default as [fetchChangedVehiclesSince]. */
    suspend fun fetchChangedDriveReassignmentsSince(sinceMs: Long): Result<List<RemoteDriveReassignment>> = Result.success(emptyList())

    /** Every maintenance schedule changed at or after [sinceMs], tombstones included. Same default
     * as [fetchChangedVehiclesSince]. */
    suspend fun fetchChangedMaintenanceSchedulesSince(sinceMs: Long): Result<List<RemoteMaintenanceSchedule>> = Result.success(emptyList())

    /**
     * One vehicle's `obd_samples` rows recorded at or after [sinceMs] - the WINDOWED pull Kevin's
     * OBD-volume ruling (2026-09-03) asks for, deliberately never a whole-table fetch the way
     * [countObdSamples]'s own doc comment says would "defeat the entire batching effort" applied in
     * reverse (a full download instead of a full upload). Scoped to one vehicle at a time, not the
     * whole table, so [FleetSync]'s pull can run the download per configured vehicle and never has to
     * materialise every car's rows in memory at once. Same default as [fetchChangedVehiclesSince].
     */
    suspend fun fetchObdSamplesSince(vehicleServerId: String, sinceMs: Long): Result<List<RemoteObdSample>> = Result.success(emptyList())

    /**
     * One PAGE of [fetchObdSamplesSince]'s feed, so [ObdSamplePull] can store a page and move its
     * cursor before asking for the next, instead of holding a year of rows in memory and losing the
     * lot to one failure on page 40. The default wraps [fetchObdSamplesSince] as a single final
     * page, which is exactly right for a backend that has no paging of its own.
     */
    suspend fun fetchObdSamplesPage(vehicleServerId: String, sinceMs: Long): Result<RemoteObdSamplePage> =
        fetchObdSamplesSince(vehicleServerId, sinceMs).map { RemoteObdSamplePage(it, null) }

    /**
     * True when the backend can walk samples in ARRIVAL order ([fetchObdSamplesArrivalPage]). Only
     * the Django engine can; [ObdSamplePull] falls back to the `recorded_at` feed for any other
     * backend, which cannot see a sample uploaded late with an old `recorded_at`.
     */
    val supportsArrivalFeed: Boolean get() = false

    /**
     * One page of one vehicle's samples that the engine STORED at or after [receivedAfter]
     * (an ISO-8601 string, the engine's own cursor), ordered by `(created_at, id)`. [afterId], when
     * given, makes the position strict: only rows after that id at that exact `created_at`. This is
     * what lets a head unit's late upload be found whatever its `recorded_at`.
     */
    suspend fun fetchObdSamplesArrivalPage(
        vehicleServerId: String,
        receivedAfter: String,
        afterId: String?,
    ): Result<RemoteObdArrivalPage> =
        Result.failure(FleetBackendException("This backend cannot list OBD samples by arrival."))
}

/** Thrown (wrapped in [Result.failure]) by the fleet backends for every failure branch (the
 * Supabase one was deleted in #515) - owned by this package, never a raw Ktor exception, same
 * posture as [PlacesBackendException]/[EventsBackendException]. */
class FleetBackendException(message: String) : Exception(message)
