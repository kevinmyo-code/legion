---
title: C3 Data
level: c3
tags: [architecture]
verified: 2026-10-14
---

# C3: Data layer and controllers

## Where the data actually lives

**Postgres, behind Django, is the system of record** ([[0044-django-is-the-engine]]). Room is a
replica the phone reads from and a staging area it writes through. Every row belongs to exactly one
household ([[0045-households-are-tenants]]).

That inverts what this page used to say. The old text described Room plus `engine/RecordStore.kt` as
the storage endpoint, with no server anywhere in it.

## Room

Declared in `data/local/CarDatabase.kt`. `exportSchema = true`, schema JSON committed under
`app/schemas/`, migration chain in `data/local/Migrations.kt`. No destructive fallback: the downgrade
path was removed 2026-08-12.

> **The version number is deliberately not written on this page.** CLAUDE.md §5: never quote a schema
> version from a document, including that one. This page said v25 at v34, v37 at v41, and v37 again
> while the code was far past it. The code is the only truth:
>
> ```
> sed -n '/version = /p' app/src/main/java/com/kevin/legion/data/local/CarDatabase.kt
> ```
>
> `CarDatabase.SCHEMA_VERSION` is a second hand-maintained copy that `DriveSyncScreen` reads to
> decide whether a backup may be restored. `CarDatabaseSchemaVersionTest` fails the build on drift
> between the two.

Likewise the entity count. The authoritative list is the `entities = [...]` array in the
`@Database` annotation; to recount rather than trust a number here:

```
awk '/@Database\(/,/version = /' app/src/main/java/com/kevin/legion/data/local/CarDatabase.kt \
  | grep -o "[A-Za-z]*::class"
```

Grouped by what they are for:

| Group | Entities |
|---|---|
| **Engine sync plumbing** | `OutboxEntry` (the `sync_outbox` queue), `VehicleReplica`, `ServiceHistoryReplica`, `VehicleSidecar`, `BackgroundPassState` |
| **Events** (dates) | `Event`, `EventSkip` |
| **Checklists** (notes) | `Checklist`, `ChecklistItem`, `ChecklistTick`, `ItemList`, `LegacyListItem` *(frozen `list_items`; read only by the Wave 1 migrator)*, `ListItemSkip` |
| **Fleet** | `Vehicle`, `VehicleSpec`, `VehicleCapability`, `ServiceRecord`, `MaintenanceItem`, `BuildEntry`, `OdbSample`, `CodeEvent`, `CodeClearEvent`, `OilAnalysis`, `ChassisQuirk`, `ForesightNote`, `MonthlyRecap`, `DailyDriveLog`, `YearlyWrapped`, `Drive`, `DriveReassignment` |
| **Ledger** | `LedgerTransaction`, `Category`, `CategoryRule`, `BudgetTarget`, `IngestedFile`, `MerchantAlias` |
| **Pantry, grocery, meals** | `PantryReceipt`, `PantryLineItem`, `GroceryItem` *(read only by `GroceryChecklistMigration`)*, `GroceryStaple` *(no reader left)*, `MealTarget`, `MealLog` |
| **Body** | `WorkoutPlan`, `WorkoutPlanItem`, `WorkoutSetLog`, `BodyweightLog`, `SleepTarget`, `SleepLog` |
| **Places** | `TaggedPlace`, `PlaceReminder` *(tombstone)* |
| **Voice notes** | `VoiceNote` |
| **Books** | `BookRow`, `BookBookmark` *(local-only, never synced; ADR 0061)* |
| **Memory, companion and AI** | `MemoryEntry`, `CompanionMemory`, `EpisodicTurn`, `CompanionProfileEntity`, `MemoryAudit`, `ConversationAudit` (retired 2026-12-01, #538: nothing writes it, every row is deleted on each start) |
| **Proactive and sitrep** | `ProactiveRaiseRow`, `ProactiveSetting`, `SitrepSchedule`, `SitrepModuleSetting`, `WellbeingDigestSchedule`, `MutedReminder`, `FeedSubscription` |
| **Advisor and goals** | `Goal`, `AdvisorAdvice` |
| **Metering and media** | `GeminiUsage`, `LiveConnectDay`, `MusicPlayHistoryEntry` |
| **Aspect engine** | `Aspect`, `RecordType`, `FieldDef`, `EngineRecord`, `WidgetInstance` |
| **Tombstones** | `CarTask`, `PlaceReminder` |

Migration discipline: [[0017-room-migrations-additive]].

### The copy taken before a migration

`data/local/PreMigrationBackup.kt` wraps Room's open helper (`openHelperFactory` in
`CarDatabase.getDatabase`). At Room's first open, before any migration runs, it reads the file's
stored `user_version`. On an upgrade (stored between 1 and `CarDatabase.SCHEMA_VERSION`, or
unreadable) it copies `legion_database` and its `-wal`/`-shm`/`-journal` files to
`noBackupFilesDir/pre-migration-backups/<epochMs>_v<from>_to_v<to>/`. A downgrade or an equal
version takes no copy, and a `(from, to)` pair already kept is never copied again. The newest three
pairs are kept. A failed copy never stops the app; the Drive sync screen says "failed: <reason>" in
words. The copy never leaves the phone: `noBackupFilesDir` is outside Android device backup.

**In-app restore (ticket 480).** The Drive sync screen lists each kept copy under the "Before-update
copy" line with a RESTORE button, so the everyday `fast` build can use it. `sync/PreMigrationRestore.kt`
stages the copy into the cache directory with its `-wal` folded in, refuses it in words if it cannot be
read, fails SQLite's quick check, or holds a `user_version` newer than `SCHEMA_VERSION`, then installs it
through `DatabaseSnapshot.installDatabaseFile`: a safety copy of the current database first (it shows
under "Recover locally"; if Room cannot open the live file, a raw copy of the main file), Room closed
under the database lock before any file is replaced, then a blocking restart prompt. The confirm says
what is lost: everything saved since the copy. The restored copy is migrated again at the next open, so
it helps once a build with the migration fixed is installed. The kept copy itself is never consumed.
Unit-tested under Robolectric; not yet run on a device.

**The manual `run-as` route below is the fallback for a `debug` build. These steps are UNTESTED on a device.**

1. Find the commit that introduced schema `<from>` (the number in the copy's folder name):
   `git log -S "const val SCHEMA_VERSION = <from>" --oneline -- app/src/main/java/com/kevin/legion/data/local/CarDatabase.kt`.
   A build of that commit, or a build with the migration fixed, can open the copy.
2. `run-as` needs a debuggable build installed, and the daily `fast` build is not debuggable.
   `debug` has versionCode 1 and `fast` uses `yyDDDHHmm`, so installing `debug` over `fast` is a
   DOWNGRADE: plain `adb install -r` refuses it (`INSTALL_FAILED_VERSION_DOWNGRADE`). Android allows
   `-d` only when the installed app or the OS build is debuggable, so on a user-build phone with
   `fast` installed it is expected to be refused too (reasoned, not tried). Uninstalling deletes the
   database. So these steps work only when a `debug` build is ALREADY the installed one. With `fast`
   installed there is no shell restore today; one needs a `debug` build that takes the `fast`
   versionCode, a build-script change not made here.
3. With a `debug` build installed (same debug key), pass each remote command to `adb shell` as ONE
   quoted argument. adb joins its arguments with spaces and does not re-quote them, so the inner
   single quotes must reach the phone intact:

```
adb shell am force-stop com.kevin.legion
adb shell "run-as com.kevin.legion ls no_backup/pre-migration-backups"
adb shell "run-as com.kevin.legion sh -c 'cd databases && rm -f legion_database-wal legion_database-shm legion_database-journal && cp ../no_backup/pre-migration-backups/<dir>/legion_database* .'"
adb shell "run-as com.kevin.legion ls -l databases"
```

`run-as` starts in the app's data folder, where `databases` and `no_backup` sit side by side. The
last line shows the restored files. Starting a build whose migration is still broken runs that
migration again, so fix it first.

## Two storage shapes, both live

This is the single most confusing thing about the data layer and it is a migration in progress, not
a muddle.

**Shape one, the generic aspect engine.** `aspects`/`record_types`/`field_defs` define what a record
TYPE looks like and `records` holds every record of every type as a JSON payload plus a typed
identity. `engine/RecordStore.kt` is the only writer of **that table**: reference integrity,
per-field delete policy, a 30-day trash and computed-field materialization live there and nowhere
else.

**Shape two, per-aspect typed tables.** `Checklist`/`ChecklistItem`/`ChecklistTick`, `Event`, and the
fleet replicas are ordinary typed Room tables with their own DAOs, written by their own controllers.
`checklists/ChecklistController.kt` writes `ChecklistDao` and never touches `RecordStore`.

[[0039-per-aspect-typed-tables]] supersedes [[0037-the-aspect-engine-is-the-spine]] and makes shape
two the direction: once several clients write one Postgres, enforcement has to live where the
database can see it, and a jsonb payload caps foreign keys and CHECK constraints at whatever the
calling code remembers to do.

**So the old sentence "`RecordStore` is the only writer of records" is wrong twice over.** It is the
only writer of the engine's `records` table, which is now one shape of two; and the phone is not the
authority for any of it, because the server is. Say which table you mean.

Both shapes still have code and rows. Do not delete either on the strength of this page.

## Controllers

Almost all are Kotlin `object` singletons. No DI container; most screens read them directly, and the
few with a hand-built ViewModel read them through it ([[c2-containers]]). Three are classes:
`LiveSessionController`, instantiated once by `AriaForegroundService`; `MapboxNavController`, the live
navigation trip; and `PurchasesController`, the bought log over the engine.
`engine/RecordStore.kt` is a second `class`, instantiated and threaded with a `CarDatabase` rather
than reaching for one, which is why it is not in this roster: it is storage, not a domain controller.

**Fleet** - `VehicleController` (the roster, labels, identity and VIN writes; the largest),
`VehicleSpecController`, `BuildSheetController`, `DailyDriveLogController`, `MonthlyRecapController`,
`YearlyWrappedController`, `FleetSpendController` (the fleet-to-ledger seam), `DtcClearController`,
`GarageController`, `WeatherController`, `LocationController`, `PlaceController`,
`ArrivalController`, `ReminderController`.

**Ledger** - `LedgerController`.

**Pantry and food** - `PantryController`, `MealController`, `PurchasesController`.
(`GroceryController` was deleted in the lists redesign slice 1a, 2026-11-24: it had no caller.)

**Body and goals** - `WorkoutController`, `SleepController`, `GoalController`.

**Checklists and notes** - `ChecklistController`, `TickHistoryController`, `NotesController`,
`OutstandingController`, `VoiceNoteController`.

**Media** - `MusicController`, `SpotifyController`, `NowPlayingController`, `VolumeController`.

**Navigation** - `MapboxNavController`.

**News** - `FeedSubscriptionController`.

**Books** - `BooksController` (the Books sheet and the `books` voice tool both call it; ADR 0061).

**Platform** - `LiveSessionController`, `TelephonyController`, `GlanceCardController`,
`VoiceModalController`, `GeneratedViewController`.

To recount rather than trust the roster above:

```
grep -rnE "^(internal )?(object|class) [A-Za-z]*Controller" app/src/main/java/
```

## Sync

**The live path is the engine.** `backend/engine/` holds the per-aspect Django backends and
`backend/engine/EnginePoll.kt` the poll that stands in for a realtime socket. Writes go through the
per-aspect outboxes in `backend/` and the durable `sync_outbox` table
(`data/local/SyncOutbox.kt`); reads come from Room. [[c2-containers]] has the write path step by
step.

**`sync/` is a different, older thing and it is not that path.** `sync/SyncEngine.kt` is the
Drive-`appDataFolder` cross-device engine written for the head-unit era; its own KDoc still talks
about "the head unit and phone" converging. `sync/DatabaseSnapshot.kt` is whole-database backup and
restore into the same folder. Two merge modes are documented in it, `Mode.UNION` on `syncId` and
`Mode.LWW` on a natural key, and [[0011-ledger-sync-union-and-lww]] records why the old
"sync must become append-only" blocker turned out to be false.

**Standing caveat, unchanged: `sync/` has never executed in LEGION.** Every claim about its behaviour
is traced from source; none is tested. It is not the sync path, and `appDataFolder` is not the store
- see the glossary entry, which used to say it was.

## Related

[[c1-context]] for the engine and the boundaries. [[c2-containers]] for the outbox write path and the
per-aspect transport switch. [[c3-ingestion]] for what still writes ledger and pantry rows.
