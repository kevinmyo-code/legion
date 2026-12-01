package com.kevin.legion.backend

/**
 * A `public.places` row as Postgres reports it (`supabase/migrations/20260825000500_aspect_places_fleet.sql`) -
 * the shape `SupabasePlacesBackend` (deleted in #509) hands back after every write, and the shape
 * `PlacesReconcile` (deleted in #509) copies into the Room replica ([com.kevin.legion.data.local.PlaceDao]).
 *
 * `updatedAtMs` is the server's own `updated_at`, converted to epoch millis - this is the "as of"
 * clock for the cache-first read path (ticket 01 ruling 9), not a device-local timestamp.
 */
data class RemotePlace(
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val updatedAtMs: Long,
    val deleted: Boolean,
    /** The human address (`places.address`, 2026-10-09). Null when none is on file - and always
     * null from `SupabasePlacesBackend` (deleted in #509), whose `public.places` has no such column. */
    val address: String? = null,
)

/** What one [PlacesBackend.rename] did: the place under its new label, and how many live
 * place-triggered reminders the engine moved with it - or null when this transport does not move
 * them at all, which tells the caller to move them itself. */
data class RemoteRename(val place: RemotePlace, val remindersMoved: Int?)

/**
 * The seam Phase 4 exists to prove (`.scratch/backend-erp/issues/05-migration-path.md`, Phase 3
 * of the arc's status notes: "Phase 4 is where that bill comes due"). Places is the FIRST aspect
 * to get an injectable backend interface at all - Phase 3's load effects had no such seam and
 * were traced rather than tested for exactly that reason. [PlacesBackend] is deliberately narrow
 * (three functions, no `SupabaseClient` in its signature) so a test's fake implementation is a
 * few lines of in-memory `MutableMap`, never a real network-backed client.
 *
 * Every function returns [Result] rather than throwing, and rather than returning a nullable -
 * CLAUDE.md §7's outcome-verb rule needs a caller to be able to tell "the write failed" from "the
 * write succeeded and returned nothing", and a null return conflates those. [com.kevin.legion.location.PlaceController]
 * is the one production caller and never touches Room ahead of a [Result.success] from here
 * (ticket 01 ruling 9: "Room is written on server ACK, never ahead of it").
 */
interface PlacesBackend {
    /** Every active (not soft-deleted) place row, server-side. Used to refresh the Room replica -
     * never called from [com.kevin.legion.location.PlaceController.currentLabel] or any other
     * composition/hot-path read, which read the replica instead. */
    suspend fun fetchActive(): Result<List<RemotePlace>>

    /**
     * Upserts by [label] (the server's natural key - `places.label_unique`). Reactivates a
     * previously soft-deleted row under the same label, matching [com.kevin.legion.data.local.TaggedPlace]'s
     * old `@PrimaryKey`/`OnConflictStrategy.REPLACE` semantics (see `SupabasePlacesBackend` (deleted in #509)'s own
     * doc comment for why that needs an explicit `deleted_at: null` in the upload, not an implicit
     * one).
     */
    suspend fun upsert(label: String, latitude: Double, longitude: Double, address: String?): Result<RemotePlace>

    /**
     * A new label for the place called [from], keeping its coordinates and address (voice audit
     * 2026-10-09: a rename done as forget + tag silently replaced "home"). `Result.failure` when
     * nothing was renamed - no such place, [to] already taken, or the request did not complete -
     * carrying the engine's own sentence where it gave one.
     */
    suspend fun rename(from: String, to: String): Result<RemoteRename>

    /**
     * Soft-deletes the active row for [label]. `Result.success(false)` means "no active row
     * matched" - a normal, expected outcome (the label was never saved, or was already deleted) -
     * and must never be reported as a delete having happened. `Result.failure` means the request
     * itself did not complete (offline, rejected, etc).
     */
    suspend fun softDelete(label: String): Result<Boolean>
}

/** Thrown (wrapped in [Result.failure]) by `SupabasePlacesBackend` (deleted in #509) for every failure branch.
 * Owned by this package, never a raw supabase-kt/Ktor exception, so a fake implementation and a
 * test never need to construct one of those - same posture as [AuthRejectedException]/
 * [AuthNetworkException] in `SupabaseAuth.kt`. */
class PlacesBackendException(message: String) : Exception(message)

/**
 * The incremental, tombstone-carrying places pull - **a separate interface from [PlacesBackend],
 * and deliberately so.**
 *
 * [PlacesBackend.fetchActive] is a full read of the live set, which is everything
 * `PlacesReconcile` (deleted in #509) ever needed: it uploads, reads the server's active rows back and refreshes the
 * replica from them. A merge PULL needs the opposite shape - only what changed since a watermark,
 * **tombstones included** - because a soft-deleted row is precisely what a merge's tombstone branch
 * exists to receive, and an active-only feed can only ever say "this row is here", never "this row
 * is gone".
 *
 * **Why not simply add the function to [PlacesBackend].** That would oblige
 * `SupabasePlacesBackend` (deleted in #509) to grow an implementation with no caller: `places` on Supabase is served
 * by `PlacesReconcile` (deleted in #509) and has been since Phase 4, and this ticket changes nothing about that path
 * (its brief: on Supabase every one of these behaves exactly as it does today). A narrow second
 * interface says the same thing structurally instead of in a comment - [PlacesSync.maybeAutoPull]
 * asks for one with `as?` and gets null on Supabase, so the pull cannot run on a transport that
 * has no route to answer it. Same reasoning
 * [com.kevin.legion.backend.engine.DjangoVoiceNotesBackend.fetchChangedSince]'s own doc comment
 * gives for keeping that function off [VoiceNotesBackend].
 */
interface PlacesIncrementalPull {
    /**
     * Every `public.places` row whose `updated_at` is at or after [sinceMs], **tombstones
     * included**. A [sinceMs] of 0 means "everything", never "nothing" - see
     * [PlacesPullCursor]'s own doc comment for why that default is the safe direction.
     */
    suspend fun fetchChangedSince(sinceMs: Long): Result<List<RemotePlace>>
}
