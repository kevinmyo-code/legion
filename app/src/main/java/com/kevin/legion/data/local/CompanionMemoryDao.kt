package com.kevin.legion.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

@Dao
interface CompanionMemoryDao {
    @Insert
    suspend fun insert(memory: CompanionMemory): Long

    /** Whole-row update - [com.kevin.legion.backend.MemoryWriteThrough]'s local soft-delete (which blanks the text). */
    @Update
    suspend fun update(memory: CompanionMemory)

    /** Every row, active AND soft-deleted (memory-supabase ticket) - the local match scan a server
     * tombstone must be able to reach; see [MemoryDao.getAll]'s own doc comment for why this is
     * never filtered to active-only. */
    @Query("SELECT * FROM companion_memories")
    suspend fun getAll(): List<CompanionMemory>

    /** Newest-first, for a car - ticket 03's scan window before ranking. `deleted = 0` added
     * memory-supabase ticket - a tombstoned row must not be recalled into a prompt. */
    @Query("SELECT * FROM companion_memories WHERE deleted = 0 AND vehicleId = :vehicleId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecent(vehicleId: String, limit: Int): List<CompanionMemory>

    /**
     * The recall scan window: **everything the companion knows about the DRIVER, whichever car is
     * connected**, plus the car facts belonging to the car that IS connected.
     *
     * Replaces [getRecent] on the recall path, 2026-08-20. `companion_memories` is keyed by
     * `vehicleId` because it was written for a car launcher, so recall only ever read the active
     * car's slice - and on Kevin's own device that stranded **46 memories about him** the moment
     * the Jeep was the active car. Not car facts: his music taste, his work address, what he
     * thought of an album. Which car happened to be connected decided what his companion
     * remembered about him.
     *
     * `car_anchored` stays scoped, because a service record genuinely belongs to one car and
     * surfacing the Outlander's oil change while he is in the Jeep would be a different bug.
     * `driver` and `relationship` are about the person, and the person does not change car to car.
     *
     * No schema change: the partition was only ever in this WHERE clause. `deleted = 0` added
     * memory-supabase ticket.
     *
     * **THE ENGINE IS THE AUTHORITY ON THIS RULE AS OF 2026-09-07** (django-engine ticket 14).
     * `GET /api/memory/companion_memories/?vehicle=<id>` applies exactly the predicate below,
     * server-side, for any client that asks - `server/api/memory.py`'s `CompanionMemoryViewSet.list`,
     * and that module's doc comment records why the vehicle is a parameter rather than server-held
     * state (`vehicle/ActiveVehicle.kt`: the active car "is per-device state and MUST NOT sync",
     * because the phone and the head unit may legitimately be in different cars). Until then this
     * WHERE clause was the ONLY copy of the rule in existence, so Django served every row
     * unfiltered and a second Android app would have recalled the Outlander's service history from
     * the driver's seat of the Jeep.
     *
     * **The clause stays here, and that is not a duplicated business rule.** ADR 0044 rule 4: the
     * phone depends on the server to write and NEVER to read - Room is a full replica and this
     * query is a read of it, so deleting the predicate would not move the rule to Django, it would
     * remove it from the one client that currently runs it. The server's copy is what a SECOND
     * client gets. Both must say the same thing; if they ever disagree, the server is right and
     * this line is the bug.
     */
    @Query(
        "SELECT * FROM companion_memories " +
            "WHERE deleted = 0 AND (category != 'car_anchored' OR vehicleId = :vehicleId) " +
            "ORDER BY createdAt DESC LIMIT :limit"
    )
    suspend fun getRecallScan(vehicleId: String, limit: Int): List<CompanionMemory>

    /** All memories of one [CompanionMemory.Source] for a car - reflection's input pool (ticket 05).
     * `deleted = 0` added memory-supabase ticket. */
    @Query("SELECT * FROM companion_memories WHERE deleted = 0 AND vehicleId = :vehicleId AND source = :source ORDER BY createdAt DESC")
    suspend fun bySource(vehicleId: String, source: String): List<CompanionMemory>

    /**
     * Every row of [category] whose text starts with [prefix], oldest first - the goal-plans
     * ticket 03 read behind "having said once that he has no gym, he should not have to say it
     * again." A plan revision needs exactly the SUBSET of `driver`-category rows that are stated
     * fitness constraints, not every driver fact this category also holds (music taste, a work
     * address, a nickname) - [prefix] is that subset marker
     * ([com.kevin.legion.advisor.GoalPlanAgent.CONSTRAINT_PREFIX], the only value in practice),
     * applied by the writer rather than a second category, because a stated constraint is still
     * exactly the kind of durable, cross-vehicle fact about the person [Category.DRIVER] already
     * means - see [CompanionMemoryRecallScopeTest] for why that category is never scoped to
     * whichever car happens to be connected. No new table, no new category: only a text
     * convention on top of a column this DAO already has. `deleted = 0` added memory-supabase
     * ticket.
     *
     * Oldest first (unlike [getRecallScan]/[getRecent]'s newest-first) because a caller folding
     * these into a prompt wants them in the order they were actually said, not reverse-
     * chronological - a plan reads more sensibly built up in the sequence a person stated things.
     */
    @Query("SELECT * FROM companion_memories WHERE deleted = 0 AND category = :category AND text LIKE :prefix || '%' ORDER BY createdAt ASC")
    suspend fun byCategoryPrefixed(category: String, prefix: String): List<CompanionMemory>

    /**
     * Every consolidated/reflected memory, newest first, across ALL cars - the read behind the
     * driver-facing memory screen (2026-08-18). Deliberately not scoped to the active car the way
     * [getRecent] is: the screen exists so the driver can find and delete a wrong memory, and a
     * memory attached to a car he is not sitting in is exactly the one he would otherwise never
     * see. `deleted = 0` added memory-supabase ticket.
     */
    @Query("SELECT * FROM companion_memories WHERE deleted = 0 ORDER BY createdAt DESC LIMIT :limit")
    suspend fun allRecent(limit: Int): List<CompanionMemory>

    /** Hard-deletes a forgotten row's blank tombstone once the engine has the delete. `deleted = 1`
     * guards against ever removing a live row by a stale id. */
    @Query("DELETE FROM companion_memories WHERE id = :id AND deleted = 1")
    suspend fun purgeTombstone(id: Long)

    /** Hard delete - the unconfigured-install fast path and the "cancel a still-pending create"
     * path in [com.kevin.legion.backend.MemoryWriteThrough]. Nothing rewrites a genuinely-gone row:
     * the consolidation pass reads [EpisodicTurn]s, which are cleared once consolidated, so a
     * deleted row does not come back locally - but see [com.kevin.legion.backend.MemoryWriteThrough.deleteCompanionMemory]
     * for the configured-install path that soft-deletes instead, so the tombstone can reach the
     * server (a hard delete here alone would leave the server row to be pulled straight back). */
    @Query("DELETE FROM companion_memories WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** Refreshes recency on recall (mirrors the old MemoryEntry.touch()) - ticket 03's decay input. */
    @Query("UPDATE companion_memories SET lastAccessedAt = :ts WHERE id = :id")
    suspend fun touch(id: Long, ts: Long)

    /** Clears every consolidated/reflected memory for a car (part of the "New companion" reset).
     * Local-only, same posture as [MemoryDao.deleteAll] - see that method's own doc comment.
     * **Traced, not fixed, by the memory-supabase ticket**: on a configured install this has the
     * same resurrection exposure [MemoryWriteThrough.deleteAllCompanionMemories]'s own doc comment
     * describes for the all-cars reset, and nothing currently routes it through a tombstoning
     * path - left as found because wiring every reset variant was outside that ticket's scope, not
     * because the gap is considered acceptable. */
    @Query("DELETE FROM companion_memories WHERE vehicleId = :vehicleId")
    suspend fun deleteForVehicle(vehicleId: String)

    /** Clears every consolidated/reflected memory, every car - the "Forget memories" reset.
     * Local-only; see [com.kevin.legion.backend.MemoryWriteThrough.deleteAllCompanionMemories] for
     * the configured-install path that tombstones and pushes each row before this ever runs. */
    @Query("DELETE FROM companion_memories")
    suspend fun deleteAll()

    /** Latest memory's creation time for a car - continuity (ticket 06), paired with EpisodicTurnDao.latestTimestamp. */
    @Query("SELECT MAX(createdAt) FROM companion_memories WHERE vehicleId = :vehicleId")
    suspend fun latestCreatedAt(vehicleId: String): Long?
}
