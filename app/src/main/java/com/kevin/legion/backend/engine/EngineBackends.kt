package com.kevin.legion.backend.engine

import android.content.Context
import com.kevin.legion.backend.BodyBackend
import com.kevin.legion.backend.ChecklistsBackend
import com.kevin.legion.backend.EventsBackend
import com.kevin.legion.backend.FleetBackend
import com.kevin.legion.backend.LedgerBackend
import com.kevin.legion.backend.LedgerConfigBackend
import com.kevin.legion.backend.MemoryBackend
import com.kevin.legion.backend.PantryBackend
import com.kevin.legion.backend.PlacesBackend
import com.kevin.legion.backend.VoiceNotesBackend

/**
 * The one place an aspect turns into an actual backend object. Everything that used to write
 * `SupabaseEventsBackend(SupabaseClientProvider.get(app)!!)` inline (the Supabase client is gone
 * from the build, #516) now asks here instead. The engine is the only backend there is, so every
 * accessor answers the engine's backend, or null when this device has no engine address and token;
 * there is no per-aspect transport to choose.
 *
 * **[EventsSync.pull][com.kevin.legion.backend.EventsSync.pull] itself is deliberately NOT changed
 * to consult this.** That function takes its [EventsBackend] as a parameter and its merge rules
 * and tests are frozen by this ticket's brief; the resolution therefore happens at every place a
 * backend is CONSTRUCTED (`EventsSync.maybeAutoPull`, `EventsOutboxDrain.maybeDrain`,
 * `EventsAppointmentWriter`, `EnginePoll`), which is the same switch expressed where it can be
 * made without touching a tested function's signature.
 *
 * **`events` and `checklists` have no transport to choose (#508).** Their Supabase client is
 * deleted, so [eventsBackendNow] and [checklistsBackend] answer the engine's backend or null and
 * never consulted a transport switch (deleted, #516). This used to be two functions, a synchronous one and a
 * suspending `SupabaseAuth.resolveSignedInUserId` wait on the Supabase branch (the cold-start fix
 * traced on the A25 2026-09-02); with that branch gone there is no session to restore, the engine
 * token is read straight out of [EngineConfig], and one synchronous function is all that is left.
 *
 * **No `object` singleton** - a plain class taking [Context] and its two collaborators as
 * constructor parameters, per CLAUDE.md section 8's controller rule and this ticket's brief.
 */
// One public function per aspect (plus [engineUsable]) is what this class IS, so its function count
// is the aspect count and grew past detekt's ceiling of 11 the moment ledger, pantry and fleet
// landed. The alternative shapes are both worse: a single `backendFor(aspect): Any?` would hand
// every caller an untyped object to cast, and splitting this into three resolver classes would
// make each hold its own EngineConfig to answer "is there an engine" separately. Stated here
// rather than added to config/detekt/baseline.xml, which this ticket's brief forbids.
@Suppress("TooManyFunctions") // One accessor per aspect; the count IS the aspect count.
class EngineBackends(
    context: Context,
    private val config: EngineConfig = EngineConfig(context.applicationContext),
) {
    /**
     * The events backend, or null when this device has no usable engine (no address or token).
     *
     * **The engine is the only path (#508).** The Supabase events backend is deleted, so the
     * `events` transport switch is deleted with it (#516): there is no second path to resolve to.
     * With no engine this answers null and `events` syncs nothing (and says so in words, see
     * [EngineSyncNow]). No auth wait: the engine token is read straight out of [EngineConfig], so
     * there is no session to restore asynchronously.
     */
    fun eventsBackendNow(): EventsBackend? = engineHttp().takeIf { it.isUsable() }?.let { DjangoEventsBackend(it) }

    /**
     * The checklists backend, or null when this device has no usable engine.
     *
     * **The engine is the only path (#508), as it always was for the data**: those three tables
     * are Django-owned end to end (`server/checklists/models.py`), so there never was a Supabase
     * checklists backend. What changed is that the `checklists` transport switch is deleted too (#516).
     */
    fun checklistsBackend(): ChecklistsBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoChecklistsBackend(it) }

    /**
     * True when this device has an engine address plus a stored token, which is the one thing any
     * aspect needs to sync (#516: the Supabase client is gone from the build, so no aspect has a
     * second transport to ask about). Cheap, synchronous and side-effect-free, so a caller may use it
     * to decide whether to reserve a throttle slot before launching any coroutine at all (which is
     * exactly what `EventsSync.maybeAutoPull` needs: see its own doc comment on why that
     * reservation must not move inside the launch).
     */
    fun engineUsable(): Boolean = engineHttp().isUsable()

    /**
     * The places backend, or null when this device has no usable engine (no address or token).
     *
     * **The engine is the only path (#509).** The Supabase backend is deleted, so the `places`
     * transport switch is deleted with it (#516): there is no second path to resolve to. With no
     * engine this answers null and `places` syncs nothing.
     *
     * **No auth wait on either branch, and that is on purpose.**
     * [com.kevin.legion.location.PlaceController] is pure write-through with no outbox - a failed
     * write is spoken as a failure and nothing is queued - and it has never waited for a Supabase
     * session before resolving its backend. Adding a wait here would change when `tag_place`
     * answers, on a path that sits behind a voice tool and a geofence.
     */
    fun placesBackend(): PlacesBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoPlacesBackend(it) }

    /** The voice-notes backend: the engine's, or null when this device has no usable engine
     * (address plus token). **There is no other path (#510):** the Supabase backend is gone, so
     * there is no `voice_notes` transport switch (deleted in #516).
     * No-auth-wait shape as [placesBackend] - `VoiceNoteController`
     * resolves its backend inside a stop-recording path that must not block. */
    fun voiceNotesBackend(): VoiceNotesBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoVoiceNotesBackend(it) }

    /**
     * The body backend: the engine's, or null when this device has no usable engine (address plus
     * token). **There is no other path (#511):** the Supabase backend is gone, so there is
     * no `body` transport switch (it was deleted in #516).
     *
     * **No Supabase session wait.** `BodyWriteThrough` has never waited for anything, and the
     * engine has no session to restore, so nothing here or at the call sites awaits one now.
     */
    fun bodyBackend(): BodyBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoBodyBackend(it) }

    /**
     * The backend for the older memory tables: the engine's, or null when this device has no usable
     * engine (address plus token). **There is no other path (#512):** the Supabase backend is gone,
     * so there is no `memory` transport switch (it was deleted in #516).
     * Memory v2 (`MemoryController`) has its own engine client and never came here.
     */
    fun memoryBackend(): MemoryBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoMemoryBackend(it) }

    /**
     * The GATED ledger backend (`statements`, `ledger_transactions`): the engine's, or null when
     * this device has no usable engine (address plus token). **There is no other path (#513):** the
     * Supabase backend is gone, so there is no `ledger` transport switch (deleted in #516).
     * Same "Now" semantics as [bodyBackend].
     *
     * **Two backends share the `ledger` aspect, deliberately.** This one and [ledgerConfigBackend]
     * cover the two halves the SERVER splits the aspect into - read-only gated tables versus
     * full-CRUD config - and both are answered by the same engine address, so they cannot disagree.
     */
    fun ledgerBackend(): LedgerBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoLedgerBackend(it) }

    /** The ledger CONFIG backend (`categories`, `category_rules`, `budget_targets`) - the writable
     * half of the same `ledger` aspect, and the engine's alone like [ledgerBackend]. */
    fun ledgerConfigBackend(): LedgerConfigBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoLedgerConfigBackend(it) }

    /** The pantry backend: the engine's, or null when this device has no usable engine (address
     * plus token). **There is no other path (#514):** the Supabase backend is gone, so there is
     * no `pantry` transport switch (it was deleted in #516). */
    fun pantryBackend(): PantryBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoPantryBackend(it) }

    /** The fleet backend: the engine's, or null when this device has no usable engine (address plus
     * token). **There is no other path (#515):** the Supabase backend is gone, so there is
     * no `fleet` transport switch (it was deleted in #516).
     * **[DjangoFleetBackend] refuses an INSERT of a live-created car in words** - see its own class
     * doc, "THE ONE GAP" - so a non-null backend does not mean every fleet write is available. */
    fun fleetBackend(): FleetBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoFleetBackend(it) }

    /** Built per call rather than held - [EngineHttp] is a thin wrapper around a lazily-created
     * Ktor client and holds no per-request state, and building one is cheaper than reasoning about
     * whether a cached one still matches an address the driver just changed in Setup. */
    private fun engineHttp() = EngineHttp(config)

    companion object {
        const val ASPECT_EVENTS = "events"
        const val ASPECT_CHECKLISTS = "checklists"

        const val ASPECT_PLACES = "places"
        const val ASPECT_VOICE_NOTES = "voice_notes"
        const val ASPECT_BODY = "body"
        const val ASPECT_MEMORY = "memory"

        const val ASPECT_LEDGER = "ledger"
        const val ASPECT_PANTRY = "pantry"
        const val ASPECT_FLEET = "fleet"
    }
}
