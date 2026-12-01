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
import com.kevin.legion.backend.SupabaseAuth
import com.kevin.legion.backend.SupabaseClientProvider
import com.kevin.legion.backend.SupabaseFleetBackend
import com.kevin.legion.backend.SupabaseLedgerBackend
import com.kevin.legion.backend.SupabaseLedgerConfigBackend
import com.kevin.legion.backend.SupabaseMemoryBackend
import com.kevin.legion.backend.SupabasePantryBackend
import com.kevin.legion.backend.VoiceNotesBackend

/**
 * The one place the per-aspect transport switch ([EngineTransport]) turns into an actual backend
 * object. Everything that used to write `SupabaseEventsBackend(SupabaseClientProvider.get(app)!!)`
 * inline now asks here instead, so "which transport is this aspect on" is answered once rather
 * than at five call sites that could drift apart.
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
 * never read a stored transport row. This used to be two functions, a synchronous one and a
 * suspending [SupabaseAuth.resolveSignedInUserId] wait on the Supabase branch (the cold-start fix
 * traced on the A25 2026-09-02); with that branch gone there is no session to restore, the engine
 * token is read straight out of [EngineConfig], and one synchronous function is all that is left.
 *
 * **No `object` singleton** - a plain class taking [Context] and its two collaborators as
 * constructor parameters, per CLAUDE.md section 8's controller rule and this ticket's brief.
 */
// One public function per aspect (plus [isConfiguredFor]/[isFallingBackToSupabase] and
// [engineUsable]) is what this class IS, so its function count is the aspect count and grew
// past detekt's ceiling of 11 the moment ledger, pantry and fleet landed. The alternative shapes
// are both worse: a single `backendFor(aspect): Any?` would hand every caller an untyped object to
// cast, and splitting this into three resolver classes would reintroduce exactly the "one
// EngineTransport per object, answering different transports for the same aspect" hazard this
// class's own constructor comment exists to prevent. Stated here rather than added to
// config/detekt/baseline.xml, which this ticket's brief forbids.
@Suppress("TooManyFunctions") // One accessor per aspect; the count IS the aspect count.
class EngineBackends(
    context: Context,
    private val config: EngineConfig = EngineConfig(context.applicationContext),
    /** Defaulted FROM [config], not from [context], and the order of these two parameters is what
     * makes that possible. [EngineTransport]'s shipped default for `events`/`checklists` is
     * conditional on the engine being usable, so a transport reading one [EngineConfig] while the
     * backends here read another could answer "Django" for an aspect this object then has no token
     * to build a Django backend for. One config, one answer. */
    private val transport: EngineTransport = EngineTransport(context, config),
) {
    private val app: Context = context.applicationContext

    /**
     * True when the aspect's CURRENT transport has something to talk to - a Supabase client for
     * [Transport.SUPABASE], an address plus a stored token for [Transport.DJANGO]. Cheap,
     * synchronous and side-effect-free, so a caller may use it to decide whether to reserve a
     * throttle slot before launching any coroutine at all (which is exactly what
     * `EventsSync.maybeAutoPull` needs: see its own doc comment on why that reservation must not
     * move inside the launch).
     */
    fun isConfiguredFor(aspect: String): Boolean = when {
        // Engine-only aspects have no transport row to consult (#508): usable engine or nothing.
        aspect == ASPECT_EVENTS || aspect == ASPECT_CHECKLISTS -> engineHttp().isUsable()
        else -> when (transport.transportFor(aspect)) {
            Transport.SUPABASE -> SupabaseClientProvider.get(app) != null
            Transport.DJANGO -> engineHttp().isUsable()
        }
    }

    /**
     * The events backend, or null when this device has no usable engine (no address or token).
     *
     * **The engine is the only path (#508).** The Supabase events backend is deleted, so the
     * `events` transport row is not read at all: an old stored SUPABASE value (a debug pin, or a
     * restored backup of one) is tolerated by being ignored, never by resolving to a second path.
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
     * checklists backend. What changed is that the `checklists` transport row is no longer read
     * either: an old stored SUPABASE value is ignored, where it used to switch this to null.
     */
    fun checklistsBackend(): ChecklistsBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoChecklistsBackend(it) }

    /** True when this device has an engine address and a stored token: the one precondition for
     * `events` and `checklists` to sync at all. Cheap and side-effect-free, like [isConfiguredFor]. */
    fun engineUsable(): Boolean = engineHttp().isUsable()

    /**
     * True when [aspect] is on Supabase only because this device has no usable engine, and would
     * otherwise be on Django by its shipped default. Pure pass-through to
     * [EngineTransport.isFallingBackToSupabase] - it lives here too so [EngineSyncNow], which
     * already holds an [EngineBackends] and no [EngineTransport], can put it into words without
     * growing a second collaborator that could read a different [EngineConfig].
     */
    fun isFallingBackToSupabase(aspect: String): Boolean = transport.isFallingBackToSupabase(aspect)

    /**
     * The places backend, or null when this device has no usable engine (no address or token).
     *
     * **The engine is the only path (#509).** The Supabase backend is deleted, so the `places`
     * transport row is not read at all: an old stored SUPABASE value (a debug pin, or a restored
     * backup of one) is tolerated by being ignored, never by resolving to a second path. With no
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
     * the `voice_notes` transport row is not consulted at all and a stored SUPABASE value from an
     * old build is simply ignored. No-auth-wait shape as [placesBackend] - `VoiceNoteController`
     * resolves its backend inside a stop-recording path that must not block. */
    fun voiceNotesBackend(): VoiceNotesBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoVoiceNotesBackend(it) }

    /**
     * The body backend: the engine's, or null when this device has no usable engine (address plus
     * token). **There is no other path (#511):** the Supabase backend is gone, so the `body`
     * transport row is not consulted and a stored SUPABASE value from an old build is ignored.
     *
     * **No Supabase session wait.** `BodyWriteThrough` has never waited for anything, and the
     * engine has no session to restore, so nothing here or at the call sites awaits one now.
     */
    fun bodyBackend(): BodyBackend? =
        engineHttp().takeIf { it.isUsable() }?.let { DjangoBodyBackend(it) }

    /** The memory backend for whatever transport `memory` is set to, or null. Same "Now" semantics
     * as [bodyBackend], for the same reason. */
    fun memoryBackend(): MemoryBackend? = when (transport.transportFor(ASPECT_MEMORY)) {
        Transport.SUPABASE -> SupabaseClientProvider.get(app)?.let { SupabaseMemoryBackend(it) }
        Transport.DJANGO -> engineHttp().takeIf { it.isUsable() }?.let { DjangoMemoryBackend(it) }
    }

    /**
     * The GATED ledger backend (`statements`, `ledger_transactions`) for whatever transport
     * `ledger` is set to, or null. Same "Now" semantics as [bodyBackend].
     *
     * **Two backends share the `ledger` aspect key, deliberately.** This one and
     * [ledgerConfigBackend] cover the two halves the SERVER splits the aspect into - read-only
     * gated tables versus full-CRUD config - and they must never disagree about which transport
     * ledger is on, which is exactly what asking the same [EngineTransport] once per call
     * guarantees.
     */
    fun ledgerBackend(): LedgerBackend? = when (transport.transportFor(ASPECT_LEDGER)) {
        Transport.SUPABASE -> SupabaseClientProvider.get(app)?.let { SupabaseLedgerBackend(it) }
        Transport.DJANGO -> engineHttp().takeIf { it.isUsable() }?.let { DjangoLedgerBackend(it) }
    }

    /** The ledger CONFIG backend (`categories`, `category_rules`, `budget_targets`) - the writable
     * half of the same `ledger` aspect. See [ledgerBackend] for why one aspect key answers two
     * backends. */
    fun ledgerConfigBackend(): LedgerConfigBackend? = when (transport.transportFor(ASPECT_LEDGER)) {
        Transport.SUPABASE -> SupabaseClientProvider.get(app)?.let { SupabaseLedgerConfigBackend(it) }
        Transport.DJANGO -> engineHttp().takeIf { it.isUsable() }?.let { DjangoLedgerConfigBackend(it) }
    }

    /** The pantry backend for whatever transport `pantry` is set to, or null. Same "Now" semantics
     * as [bodyBackend]. */
    fun pantryBackend(): PantryBackend? = when (transport.transportFor(ASPECT_PANTRY)) {
        Transport.SUPABASE -> SupabaseClientProvider.get(app)?.let { SupabasePantryBackend(it) }
        Transport.DJANGO -> engineHttp().takeIf { it.isUsable() }?.let { DjangoPantryBackend(it) }
    }

    /** The fleet backend for whatever transport `fleet` is set to, or null. Same "Now" semantics as
     * [bodyBackend]. **[DjangoFleetBackend] refuses two of the interface's 37 functions in words** -
     * see its own class doc, "THE ONE GAP" - so this returning a non-null Django backend does not
     * mean every fleet write is available on that transport. */
    fun fleetBackend(): FleetBackend? = when (transport.transportFor(ASPECT_FLEET)) {
        Transport.SUPABASE -> SupabaseClientProvider.get(app)?.let { SupabaseFleetBackend(it) }
        Transport.DJANGO -> engineHttp().takeIf { it.isUsable() }?.let { DjangoFleetBackend(it) }
    }

    /** Built per call rather than held - [EngineHttp] is a thin wrapper around a lazily-created
     * Ktor client and holds no per-request state, and building one is cheaper than reasoning about
     * whether a cached one still matches an address the driver just changed in Setup. */
    private fun engineHttp() = EngineHttp(config)

    companion object {
        const val ASPECT_EVENTS = "events"
        const val ASPECT_CHECKLISTS = "checklists"

        // The Phase 5 aspects. Every one of these strings already appears in
        // [EngineTransport.KNOWN_ASPECTS] (the debug toggle screen has listed them since the
        // slice landed); naming them here is what lets a call site ask about one without a
        // literal, and it does NOT change any default - all four resolve to
        // [Transport.SUPABASE] until they are in [EngineTransport.DJANGO_BY_DEFAULT], which is a
        // cutover that belongs with that aspect's own run on the phone.
        const val ASPECT_PLACES = "places"
        const val ASPECT_VOICE_NOTES = "voice_notes"
        const val ASPECT_BODY = "body"
        const val ASPECT_MEMORY = "memory"

        // The last three aspects to get a Django client. Same note as the four above: naming one
        // here changes no default - all three resolve to [Transport.SUPABASE] until they are in
        // [EngineTransport.DJANGO_BY_DEFAULT], and this ticket adds none of them to it.
        const val ASPECT_LEDGER = "ledger"
        const val ASPECT_PANTRY = "pantry"
        const val ASPECT_FLEET = "fleet"
    }
}
