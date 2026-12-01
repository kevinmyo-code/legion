package com.kevin.legion

import android.app.Application
import com.kevin.legion.ai.CompanionProfile
import com.kevin.legion.ai.CompanionProfileStore
import com.kevin.legion.ai.GeminiKeyProvider
import com.kevin.legion.ai.GeminiUsageMeter
import com.kevin.legion.ai.KeyHealth
import com.kevin.legion.data.MidnightImport
import com.kevin.legion.engine.mirror.MirrorFolderPreferences
import com.kevin.legion.engine.mirror.MirrorLifecycleBinder
import com.kevin.legion.ledger.LedgerNominatedAccountPreferences
import com.kevin.legion.location.LocationController
import com.kevin.legion.navigation.GeoPoint
import com.kevin.legion.navigation.MapboxNavController
import com.kevin.legion.navigation.MapboxNavSdk
import com.kevin.legion.navigation.MapboxTokenProvider
import com.kevin.legion.navigation.MapboxTokenStore
import com.kevin.legion.navigation.NavMapFeed
import com.kevin.legion.navigation.audit.NavAudit
import com.kevin.legion.navigation.resolve.CalendarSource
import com.kevin.legion.navigation.resolve.ContactSource
import com.kevin.legion.navigation.resolve.DestinationResolver
import com.kevin.legion.navigation.resolve.MapboxPlaceSearch
import com.kevin.legion.navigation.resolve.PhoneContacts
import com.kevin.legion.navigation.resolve.PhoneEvents
import com.kevin.legion.navigation.resolve.PhonePlacesReader
import com.kevin.legion.navigation.resolve.PhoneSuggestions
import com.kevin.legion.navigation.resolve.SavedPlaceSource
import com.kevin.legion.navigation.resolve.SuggestionSource
import com.kevin.legion.navigation.voice.NavCueSpeaker
import com.kevin.legion.navigation.voice.NavVoiceTools
import com.kevin.legion.service.ProactivePreferences
import com.kevin.legion.service.turn.VoiceOutput
import com.mapbox.common.MapboxOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application subclass registered in the manifest via android:name=".MidnightApplication".
 *
 * Firebase (Crashlytics) is NOT wired up yet - no `google-services.json`, no
 * Firebase dependency (see README.md). [MidnightEvents] logs via `Log.d` until a
 * fresh Firebase project exists for this app. GenerationMeter (billing-tier image
 * quota tracking) was retired with the rest of billing/ in the 2026-07-31 pivot.
 */
class MidnightApplication : Application() {
    /**
     * The one Mapbox token owner (mapbox-nav ticket 09). Process-wide because the SDK's token is.
     * Lazy so a unit test that never builds an Application is not forced through it.
     */
    val mapboxTokens: MapboxTokenProvider by lazy {
        MapboxTokenProvider(
            store = object : MapboxTokenStore {
                override fun load() = CompanionProfile.mapboxToken(this@MidnightApplication)
                override fun save(token: String) = CompanionProfile.saveMapboxToken(this@MidnightApplication, token)
                override fun clear() = CompanionProfile.clearMapboxToken(this@MidnightApplication)
            },
            bakedToken = BuildConfig.MAPBOX_ACCESS_TOKEN,
            applyToSdk = { token ->
                // The setter is native. Under Robolectric (unit tests of a build WITH a baked dev
                // token) the library is absent and Application.onCreate would throw for every test;
                // on a phone the link never fails, so a failure here is only ever that case.
                try {
                    MapboxOptions.accessToken = token
                } catch (e: UnsatisfiedLinkError) {
                    android.util.Log.w("MidnightApplication", "Mapbox native library unavailable: ${e.message}")
                }
            },
        )
    }

    /**
     * Dumb phone mode's object graph (ADR 0062), shared by the Activity, the Quick Settings tile and
     * the notification listener. Plain classes with constructor injection, built by hand here because
     * Hilt is not in the build yet (architecture ticket 02); this property is the injection point
     * until it is.
     */
    val dumb: com.kevin.legion.dumb.DumbModeGraph by lazy { com.kevin.legion.dumb.DumbModeGraph(this) }

    /**
     * The daily brief (ai-upgrade ticket 02): one controller shared by the Brief modal (HOME and dumb
     * Home A) and the `get_sitrep` voice tool, so both paths say the same thing (ADR 0035). Built by
     * hand like [dumb] until Hilt lands; this property is the injection point.
     */
    val brief: com.kevin.legion.brief.BriefController by lazy { com.kevin.legion.brief.BriefController.forApp(this) }

    /**
     * LEGION's browser (ADR 0071): the one owner of the WebView, for the `browser` voice tool and the
     * browser screen alike (ADR 0035). Its feed check is the app bounce's own: the bounce is running and
     * [com.kevin.legion.dumb.BlockPolicy] says the site's app is blocked. Built by hand like [dumb].
     */
    val browser: com.kevin.legion.browser.BrowserController by lazy {
        com.kevin.legion.browser.BrowserController(
            launchScreen = { startActivity(com.kevin.legion.ui.browser.BrowserActivity.intent(this)) },
            gate = { url ->
                com.kevin.legion.browser.FeedSiteGate.check(
                    url = url,
                    bounceActive = dumb.bounceActive(),
                    matrixOn = dumb.controller.state.value.on,
                    isBlocked = dumb.blockPolicy::isBlocked,
                )
            },
        )
    }

    /** The `browser` voice tool over [browser]; holds the last page's numbers and the ask-first token. */
    val browserTool: com.kevin.legion.browser.BrowserTool by lazy { com.kevin.legion.browser.BrowserTool(browser) }

    /**
     * The car link to the head unit (pairing, location feed, Forget). Built by hand like [dumb] until
     * Hilt lands; this property is the injection point.
     */
    val carLink: com.kevin.legion.carlink.CarLinkGraph by lazy { com.kevin.legion.carlink.CarLinkGraph(this) }

    /** The mode's state machine, kept as its own name because the tile and the screens read only this. */
    val dumbMode: com.kevin.legion.dumb.DumbModeController get() = dumb.controller

    /** The nav map's Auto / Day / Night choice (mapbox-plus ticket 01). */
    val mapStyle: com.kevin.legion.navigation.MapStyleSetting by lazy {
        com.kevin.legion.navigation.MapStyleSetting(this)
    }

    /** The raw route/progress objects the nav screen's map draws; written by [navController]'s SDK seam. */
    val navMapFeed: NavMapFeed by lazy { NavMapFeed() }

    /**
     * The NAV_AUDIT log (2026-11-06): searches, route requests, trips, reroutes and cue counts, through
     * the conversation log's own switches to logcat and the household engine. A finished trip asks for an
     * upload, since a trip started by hand opens no Live session to trigger one.
     */
    val navAudit: NavAudit by lazy {
        NavAudit(
            sink = { com.kevin.legion.service.LiveLatency.audit(NavAudit.TAG, it) },
            onTripEnd = { com.kevin.legion.service.conversationlog.ConversationLog.uploadSoon() },
        )
    }

    /**
     * The one navigation controller (mapbox-nav ticket 10, ticket 07: a trip outlives its screen).
     * App-owned, like [mapboxTokens], because a guided trip ends only on arrival, End or process
     * death. There is no Hilt in the tree yet; this is the single-instance stopgap CLAUDE.md sec 8
     * allows, and ticket 11's voice tools read it from here too.
     */
    val navController: MapboxNavController by lazy {
        MapboxNavController(
            tokens = mapboxTokens,
            sdkFactory = { MapboxNavSdk(this, navMapFeed) },
            fix = { LocationController.state.value?.let { GeoPoint(it.latitude, it.longitude) } },
            audit = navAudit,
            onArrived = { destination, fix -> recentPlaces.arrived(destination, fix) },
        )
    }

    /** Places searched for and arrived at, by the arrival fix (nav-quality ticket 13). Phone only. */
    val recentPlaces: com.kevin.legion.navigation.resolve.RecentPlaces by lazy {
        com.kevin.legion.navigation.resolve.RecentPlaces(com.kevin.legion.navigation.resolve.PrefsRecentPlacesIo(this))
    }

    /** Destination lookup in ticket 03's order: saved places, recent places (nav-quality ticket 13),
     * calendar, calendar suggestions (2026-10-09), contacts, then Mapbox search. */
    val navResolver: DestinationResolver by lazy {
        DestinationResolver(
            sources = listOf(
                SavedPlaceSource(PhonePlacesReader(this)),
                com.kevin.legion.navigation.resolve.RecentSource(recentPlaces),
                CalendarSource(PhoneEvents(this)),
                SuggestionSource(PhoneSuggestions(this)),
                ContactSource(PhoneContacts(this)),
            ),
            placeSearch = MapboxPlaceSearch(),
            audit = navAudit,
        )
    }

    /**
     * Speaks the SDK's turn cues (mapbox-nav tickets 05 and 11). App-owned for the same reason the
     * controller is: cues must keep coming with the screen off and the nav screen gone.
     */
    val navCueSpeaker: NavCueSpeaker by lazy { NavCueSpeaker(this, navController, navAudit) }

    /** The four voice tools' logic (ticket 04), over the same controller and resolver the nav screen uses. */
    val navVoiceTools: NavVoiceTools by lazy {
        NavVoiceTools(
            controller = navController,
            resolver = navResolver,
            fix = { LocationController.state.value?.let { GeoPoint(it.latitude, it.longitude) } },
            screen = com.kevin.legion.service.NavScreenOpener(this),
            audit = navAudit,
        )
    }

    /** Main-thread scope for [navCueSpeaker]: the arbiter, the engine callbacks and the SDK all live there. */
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * Process-lifetime scope for start-up work that touches disk or Room and so
     * must not block `onCreate`. Owned by the Application because that is what
     * the work's lifetime actually is; nothing cancels it because nothing should.
     */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Direct boot (ADR 0079). Alfred's clock's ring path is direct-boot aware, so after a reboot
        // this process can start BEFORE the first unlock, when credential-encrypted storage (every
        // SharedPreferences and Room file below) throws on read. Only the clock runs then, from
        // device-protected storage; everything else starts the moment the user unlocks.
        if (!com.kevin.legion.clock.AndroidBedtimeEffects.isUnlocked(this)) {
            startWhenUnlocked()
            return
        }
        startUnlocked()
    }

    private fun startWhenUnlocked() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                runCatching { unregisterReceiver(this) }
                startUnlocked()
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this, receiver, android.content.IntentFilter(android.content.Intent.ACTION_USER_UNLOCKED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** Everything the app starts once credential-encrypted storage is readable. */
    private fun startUnlocked() {
        // Process-wide caches that are seeded from disk exactly once.
        //
        // These used to be seeded in AriaForegroundService.onCreate, which was
        // fine while that service started on its own. Ticket 07 made the
        // assistant an explicit user toggle that is OFF by default, so on a
        // normal launch that service never runs - and every one of these
        // silently stayed empty while its backing value sat on disk. Verified
        // on the A17K 2026-08-02: the ledger spend gate reported "no Gemini
        // key" for a key that was saved and present, and the connected
        // statements folder was forgotten on every process start.
        //
        // Application.onCreate is the correct home precisely because it does
        // not depend on any feature being switched on. Each init is a cheap
        // SharedPreferences read. AriaForegroundService still calls the first
        // two, which is harmless - they are idempotent - and is left alone so
        // the assistant path does not depend on this ordering.
        GeminiKeyProvider.init(this)
        // The retired SPEAKER / CALL choice (2026-11-24, the Call button): the earpiece is a per-call
        // intent now, so a phone that saved CALL must not send plain orb taps to the earpiece. Dropping
        // the file is idempotent and costs one check per start.
        VoiceOutput.forgetSavedChoice(this)
        // The phone's own logs on the engine (2026-11-09, Kevin: "Send everything from the phone to
        // the engine so we can audit without adb"). First after the key it redacts, so its crash
        // handler and its logcat reader are live before anything else here can fail. Gated off
        // under Robolectric: every test runs this onCreate, and it would spawn logcat.
        if (!isRunningUnderRobolectric()) {
            runCatching { com.kevin.legion.service.phonelog.PhoneLog.init(this) }
                .onFailure { MidnightEvents.appStartWorkFailed("phone_log", it) }
        }
        // Mapbox's public token (mapbox-nav spike, ticket 08). Set only when non-blank: the
        // SDK reads this at first use, and a blank value would shadow a token supplied by any
        // other path with an empty string. Initialised here, not lazily in a screen, because
        // Midnight AI's lesson was that SDK init belongs in Application.onCreate. The baked
        // token is the dev convenience; ticket 09's [MapboxTokenProvider] now owns the order
        // (pasted token, then baked, then none) and a paste or clear re-applies it live.
        mapboxTokens.applyAtStartup()
        // Turn cues need the speaker wired before the first trip starts. Gated off under Robolectric
        // for the reason the Room blocks below are: it would construct the nav controller in every test.
        if (!isRunningUnderRobolectric()) navCueSpeaker.attach(mainScope)
        // Answer cards that follow their data while they are up (2026-11-22). Gated off under
        // Robolectric like the Room blocks below: it would open the database in every test.
        if (!isRunningUnderRobolectric()) {
            appScope.launch { com.kevin.legion.service.LiveCardReads.follow(this@MidnightApplication) }
        }
        // Token metering (2026-09-06). Seeded here for the same L12 reason as the caches
        // around it: SubAgent's REST calls run from ledger, pantry and the vehicle agents
        // whether or not the assistant service is switched on, and a meter that only woke
        // up with AriaForegroundService would miss most of the spend it exists to count.
        // Before this line runs every record call is a silent no-op, never a crash.
        GeminiUsageMeter.init(this)
        // The key's last-known health, seeded from disk (2026-09-06). It used to be
        // process-lifetime only AND had no readers at all; both are fixed, and this is the
        // line that makes the Setup sentence survive a process death - which matters most
        // for exactly the case it was added for, a key with no quota left, where the
        // failure repeats across restarts rather than being a one-off.
        KeyHealth.init(this)
        ProactivePreferences.init(this)
        // The System ("wrench") volume stays muted (Kevin, 2026-10-11). Process start is "app
        // start" for the assistant service and the tile as much as for the launcher, and none of
        // them can raise it back, so this is one cheap read on a phone where it is already 0.
        // Gated off under Robolectric: every test runs this onCreate and would write the shadow.
        if (!isRunningUnderRobolectric()) com.kevin.legion.quiet.QuietMode.muteSystemSounds(this)
        // Dumb mode's effects (Do Not Disturb, the digest) follow the mode's state from process start, so
        // a tile flip with no Activity alive still applies them, and a restart re-asserts them (ADR 0062).
        // Gated off under Robolectric for the reason the lines around it are: every test runs this.
        if (!isRunningUnderRobolectric()) dumb.start()
        // backend-erp ticket 25: LedgerFolderPreferences.init/LedgerAccountMappingPreferences.init
        // used to seed here too - both classes are gone along with the rest of phone-side
        // statement ingestion (Kevin: "kill ledger ingestion from phone").
        // HOME's CRED tile balance line (2026-08-18) - same L12 reasoning as the three caches
        // above: must be live before the first Today-tab composition, not just after AriaForegroundService starts.
        LedgerNominatedAccountPreferences.init(this)
        // The mirror/sync folder connection (aspect-engine ticket 20) - same L12 reasoning as the
        // caches above: MirrorLifecycleBinder's foreground/background triggers below read this
        // StateFlow on every app-start/stop, so it must be live before the first one can fire, not
        // seeded lazily by whoever happens to open MirrorSyncActivity first.
        MirrorFolderPreferences.init(this)
        // The car link (head unit pairing and location feed): registers its keys with the log redactor
        // and, if paired, starts listening for the unit's HELLOs. Gated off under Robolectric, whose
        // Android Keystore does not exist.
        if (!isRunningUnderRobolectric()) runCatching { carLink.controller.start() }
        // The conversation log's spool and engine upload (conversation-records ticket 03): live before
        // the first Live session, and anything an earlier run left is sent once the network is up.
        // Gated off under Robolectric like the lines above: every test runs this onCreate.
        if (!isRunningUnderRobolectric()) {
            runCatching {
                com.kevin.legion.service.conversationlog.ConversationLog.init(this)
                com.kevin.legion.service.conversationlog.ConversationLog.uploadAtStart()
                // Issue #450: each finished turn also goes to the engine as it ends.
                com.kevin.legion.service.conversationlog.TurnLog.init(this)
            }.onFailure { MidnightEvents.appStartWorkFailed("conversation_log", it) }
        }

        // Named companion profiles (multi-companion, 2026-08-02): seed one
        // profile from a pre-existing single identity if this install predates
        // the feature, then materialise whichever profile is active on THIS
        // device into CompanionProfile's flat keys so every reader of it
        // (AriaBrain, LiveSessionController, GeminiLiveSession, ...) sees the
        // right identity from the very first Live session, not just after the
        // next sync pass or profile switch. Same L12 reasoning as the three
        // caches above: this must run unconditionally on process start, not
        // from a service that might not be running. Both steps touch Room, so
        // they run on a process-scoped IO coroutine rather than blocking
        // onCreate; a session that starts before this completes still reads
        // CompanionProfile's PREVIOUS on-disk values (unchanged from last run),
        // never a blank or half-written state.
        // appScope, not a scope built inline here: constructing a CoroutineScope
        // inside a function body is the anti-pattern the repo's vendored
        // kotlin-coroutines-structured-concurrency skill names, and we removed
        // exactly that from SyncEngine's foreground trigger two commits ago.
        // Application IS the process-lifetime owner, so the scope belongs to it.
        //
        // GATED OFF UNDER ROBOLECTRIC (see isRunningUnderRobolectric's doc comment) - all three
        // blocks below touch Room, appScope has no lifecycle hook a JUnit @Before/@After can
        // cancel, and MidnightApplication is this app's declared manifest Application, so every
        // Robolectric test in this module runs onCreate() and would otherwise race real writes
        // (Kevin's own imported fleet, via MidnightImport) into whatever CarDatabase instance a
        // concurrently-running test happens to be asserting against. Found 2026-08-07: adding the
        // third block (AlarmScheduler.rescheduleAll) shifted IO-dispatcher timing enough to flip a
        // previously-losing race into a winning one, leaking extra vehicle rows into
        // VehicleResolverTest/LiveToolboxVehicleScopingTest - see MEMORY.md/lessons.md for the
        // full incident. Gating the whole block, not just the new call, because all three are
        // equally exposed to the identical race and a narrower gate would leave the landmine live
        // for the next addition here.
        if (!isRunningUnderRobolectric()) {
            // Every block below is wrapped (audit fix, 2026-08-07). appScope is a
            // SupervisorJob with NO CoroutineExceptionHandler, so an uncaught throw
            // from a root coroutine here reaches the thread's default handler and
            // kills the process - at cold start, before any UI, on every launch,
            // for as long as the underlying condition persists. With no Crashlytics
            // (MidnightEvents is Log.d only) the driver sees "app won't open" and
            // nothing anywhere records why.
            //
            // SyncEngine already reached this conclusion independently and wraps
            // CompanionProfileStore.materializeActive in runCatching for exactly
            // this reason, so the risk was known - it just had not been applied
            // here. MidnightImport was already hardened internally; the other two
            // were not. The Robolectric gate above means no test can catch a
            // regression in any of this, which makes belt-and-braces the right
            // posture rather than an over-reaction.
            // alfred-ota ticket 02: the Alfred pack (cached or bundled at once), then one fetch from
            // the engine. A changed pack drops the cached prompt; a failed fetch is silent.
            runCatching {
                com.kevin.legion.ai.AlfredPack.install(this)
                // A change re-runs invalidateBase once; its own refresh then finds nothing new.
                com.kevin.legion.ai.AlfredPack.refreshAsync {
                    com.kevin.legion.ai.AriaBrain.get(this).invalidateBase()
                }
            }.onFailure { MidnightEvents.appStartWorkFailed("alfred_pack", it) }
            // alfred-ota ticket 05: check for a published update (downloads on Wi-Fi, verifies,
            // asks), the daily check, and installing a yes held until the conversation ends.
            runCatching { com.kevin.legion.update.UpdateGraph.start(this) }
                .onFailure { MidnightEvents.appStartWorkFailed("update_start", it) }
            // #538: the conversation audit trail is retired; its rows go on every start (a restored
            // backup brings them back). See ConversationAuditPurge.
            appScope.launch {
                runCatching { com.kevin.legion.data.local.ConversationAuditPurge.run(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("conversation_audit_purge", it) }
            }
            appScope.launch {
                runCatching {
                    CompanionProfileStore.ensureSeeded(this@MidnightApplication)
                    CompanionProfileStore.materializeActive(this@MidnightApplication)
                }.onFailure { MidnightEvents.appStartWorkFailed("companion_seed", it) }
            }

            // One-time Midnight AI fleet-history import (see MidnightImport's class
            // doc). Process-start work, same L12 reasoning as the caches above: it
            // must run unconditionally, not from a service that might not be
            // running. It is its own launch{}, not folded into the one above,
            // because it is unrelated work with its own independent failure mode -
            // a companion-profile hiccup must not skip the fleet import or vice
            // versa. No-ops in one SharedPreferences read on every launch after
            // the bundle either was never present (every clone but Kevin's own
            // machine) or has already imported once.
            appScope.launch {
                // Already hardened internally ("never throws" per its own class doc),
                // wrapped anyway so the guarantee is enforced here rather than trusted.
                runCatching { MidnightImport.run(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("midnight_import", it) }

            }

            // One of the notes/lists/calendar domain's three callers of the one idempotent
            // rescheduleAll() (`.scratch/notes-lists-calendar/issues/03-android-alarm-mechanism.md`) -
            // the other two are BootReceiver and ExactAlarmPermissionReceiver. Must run unconditionally
            // on every process start, same L12 reasoning as the caches above: a reminder scheduled last
            // session needs its alarm confirmed live (or, for a one-off whose time already passed while
            // the process was dead, reported MISSED - ticket 12) before the driver ever opens a screen
            // or taps the assistant.
            appScope.launch {
                runCatching { com.kevin.legion.notes.AlarmScheduler.rescheduleAll(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("reschedule_alarms", it) }
                // fat-loss ticket 13: the Monday weekly weight line, armed on every start so a fresh
                // install has it without a reboot. Idempotent (one PendingIntent, replaced).
                runCatching { com.kevin.legion.bodycoach.WeeklyLineScheduler.arm(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("arm_weekly_line", it) }
            }

            // The built-in Dates aspect (aspect-engine ticket 19, repointed off the engine by
            // backend-erp ticket 17, "RULED 2026-08-28"): seed the Dates aspect/record-type rows
            // in the engine if this is the first run this schema has ever seen (idempotent - see
            // DatesAspectSeeder.ensureSeeded's own doc comment) - CORRECTED 2026-08-28: as of
            // ticket 17's repoint, DatesAgenda reads the local `events` table directly; this call
            // now exists only to keep "Dates" registered as a generic engine aspect for
            // EngineToolbox's list_aspects/the xlsx mirror, matching the identical reason
            // NotesAspectSeeder is still seeded every launch (EngineDataMigrationWave1) even though
            // Notes itself retired off the engine first. **One-today ticket 01, "cut Google
            // entirely" (2026-09-01): the Google Calendar import that used to run here
            // (`calendar/CalendarImportController.importNow`) is deleted along with the whole
            // `calendar/CalendarProvider.kt` live-read path - the 261 rows it already wrote to
            // `events` are kept (`googleEventId` stays as provenance), there is simply nothing left
            // to re-import.** Then arm the Dates aspect's own single next alarm against whatever is
            // due soonest. Two separate try/catch boundaries, same L12 reasoning as every block in
            // this section: a seed failure must never cost the alarm re-arm, or vice versa.
            appScope.launch {
                runCatching { com.kevin.legion.engine.dates.DatesAspectSeeder.ensureSeeded(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("seed_dates_aspect", it) }
                runCatching { com.kevin.legion.service.DatesAlarmScheduler.armNext(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("arm_dates_reminder", it) }
                // The hourly login-expiry check (replaces any armed one, so a relaunch never stacks).
                runCatching { com.kevin.legion.freshness.LoginExpiryScheduler.arm(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("arm_login_expiry", it) }
            }

            // Wave 1 of the aspect-engine migration (`.scratch/aspect-engine/issues/21-migration-waves.md`):
            // seeds the built-in Notes and Places aspects, then copies existing ListItem/TaggedPlace
            // rows onto the engine (see EngineDataMigrationWave1's own doc comment for the two-layer
            // idempotency this rests on - a SharedPreferences completion flag per domain plus a
            // per-row guid check, so a crash partway through never duplicates a row on retry).
            // ADDITIVE ONLY: never touches the legacy tables, which stay the live read/write path for
            // every existing screen and voice tool until this aspect's own cutover wave (ticket 14
            // point 2). Two independent runCatching calls, same L12 "independent failure mode"
            // reasoning as the Dates block above - a Notes copy failure must never cost Places, or
            // vice versa.
            appScope.launch {
                runCatching { com.kevin.legion.engine.migration.EngineDataMigrationWave1.copyNotesIfNeeded(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("migrate_notes_wave1", it) }
                runCatching { com.kevin.legion.engine.migration.EngineDataMigrationWave1.copyPlacesIfNeeded(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("migrate_places_wave1", it) }

                // Cutover 1 (`docs/architecture/cutover1-2026-08-24.md`, ticket 22 point 3): the
                // Notes/Places aspect is now the live read/write path (NotesController/PlaceController
                // above are engine-backed), so this one-time catch-up re-runs the wave 1 copier to pick
                // up any legacy row written between wave 1 landing and this install, then rekeys every
                // ListItemSkip row onto its item's new engine id. Guarded by its OWN completion marker
                // (see EngineDataMigrationWave1.catchUpOnce's own doc comment) so it only ever forces a
                // rescan once. Deliberately sequenced in the SAME coroutine, after the two calls just
                // above, rather than a second appScope.launch - catchUpOnce clears and re-derives from
                // the exact KEY_NOTES_COMPLETED/KEY_PLACES_COMPLETED flags those two calls set, and
                // racing that reset against the calls themselves would be exactly the kind of
                // "improvise past a real ordering dependency" this codebase's own lessons warn about.
                runCatching { com.kevin.legion.engine.migration.EngineDataMigrationWave1.catchUpOnce(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("cutover1_notes_places_catchup", it) }
            }

            // Wave 2 of the aspect-engine migration (`.scratch/aspect-engine/issues/21-migration-waves.md`):
            // seeds the built-in Pantry aspect, then copies existing PantryReceipt/PantryLineItem
            // rows onto the engine (see EngineDataMigrationWave2's own doc comment - same two-layer
            // idempotency as Wave 1 above, plus a fold-in of any line-item-level Failure into the
            // completion check so a partially-copied receipt can never be marked done).
            // ADDITIVE ONLY: never touches pantry_receipts/pantry_line_items, which stay the live
            // read/write path for `pantry/PantryController` and every existing pantry voice tool
            // until this aspect's own cutover wave (ticket 14 point 2). Senior review, 2026-08-23
            // (MUST-FIX 1): this block was missing entirely on first landing - the migration
            // compiled and its own tests passed, but with zero call sites outside its own file it
            // structurally could never run on a real device. Same appScope.launch + runCatching
            // isolation as every block in this section.
            appScope.launch {
                runCatching { com.kevin.legion.engine.migration.EngineDataMigrationWave2.copyPantryIfNeeded(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("migrate_pantry_wave2", it) }

                // Cutover 2 (`docs/architecture/cutover2-2026-08-24.md`, ticket 22 point 3): the
                // Pantry aspect is now the live read/write path (PantryController above is
                // engine-backed), so this one-time catch-up re-runs the wave 2 copier to pick up any
                // legacy row written between wave 2 landing and this install. Guarded by its OWN
                // completion marker (see EngineDataMigrationWave2.catchUpOnce's own doc comment) so
                // it only ever forces a rescan once. Sequenced in the SAME coroutine, after the call
                // just above, for the same reason cutover 1's catch-up is sequenced after its own
                // wave's calls - catchUpOnce clears and re-derives from the exact
                // KEY_PANTRY_COMPLETED flag that call sets.
                runCatching { com.kevin.legion.engine.migration.EngineDataMigrationWave2.catchUpOnce(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("cutover2_pantry_catchup", it) }
            }

            // Wave 3 of the aspect-engine migration (`.scratch/aspect-engine/issues/21-migration-waves.md`):
            // seeds the built-in Ledger aspect, then copies existing LedgerTransaction rows onto the
            // engine (see EngineDataMigrationWave3's own doc comment - same two-layer idempotency as
            // Waves 1/2).
            //
            // Cutover 3 (`docs/architecture/cutover3-2026-08-24.md`): the Ledger aspect is now the
            // live read/write path (LedgerController/IngestPipeline above are engine-backed), so this
            // one-time catch-up re-runs the wave 3 copier AND the rule-7 reconciliation pass once, to
            // pick up any legacy row - or any legacy supersession - that happened between wave 3
            // landing and this install. Guarded by its OWN completion marker (see
            // EngineDataMigrationWave3.catchUpOnce's own doc comment), sequenced in the SAME coroutine
            // after the ordinary copy call for the same reason cutover 2's catch-up is sequenced after
            // its own wave's call.
            appScope.launch {
                runCatching { com.kevin.legion.engine.migration.EngineDataMigrationWave3.copyLedgerIfNeeded(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("migrate_ledger_wave3", it) }

                runCatching { com.kevin.legion.engine.migration.EngineDataMigrationWave3.catchUpOnce(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("cutover3_ledger_catchup", it) }
            }

            // Wave 4 of the aspect-engine migration (`.scratch/aspect-engine/issues/21-migration-waves.md`):
            // seeds the built-in Fleet aspect (Vehicle/ServiceHistory/MaintenanceSchedule), then
            // copies the fleet CORE CHAIN - vehicles, service records, maintenance items, odometer -
            // onto the engine (see EngineDataMigrationWave4's own doc comment). ADDITIVE-ONLY for the
            // copy half: never touches vehicles/service_records/maintenance_items, which stay the
            // live read/write path for `vehicle/VehicleController` and every existing fleet voice
            // tool until this aspect's own cutover wave (ticket 14 point 2). Full carve:
            // `docs/architecture/wave4-carve-2026-08-23.md`. Wired in from this wave's first landing
            // (Wave 2's senior review MUST-FIX 1: a migration with zero call sites cannot run on a
            // real device), same appScope.launch + runCatching isolation as every block in this
            // section.
            appScope.launch {
                runCatching { com.kevin.legion.engine.migration.EngineDataMigrationWave4.copyFleetIfNeeded(this@MidnightApplication) }
                    .onFailure { MidnightEvents.appStartWorkFailed("migrate_fleet_wave4", it) }
            }

            // One-today ticket 10 slice B: the grocery trip surface retires, so any OPEN trip
            // sitting in `grocery_items` is carried onto a non-recurring "Groceries" checklist once
            // (see GroceryChecklistMigration's own class doc for why this is data movement, not a
            // Room migration, and why it deliberately does not fold into grocery_staples). Guarded
            // by its own SharedPreferences completion flag, same L12 "runs unconditionally, skips
            // itself once done" shape as every other one-shot block in this section.
            appScope.launch {
                runCatching {
                    com.kevin.legion.grocery.GroceryChecklistMigration.migrateIfNeeded(this@MidnightApplication)
                }.onFailure { MidnightEvents.appStartWorkFailed("migrate_grocery_trip_to_checklist", it) }
            }

            // One-today ticket 10 slice C: the persistent-list surface retires, so any DATELESS
            // open reminder (no time, no place trigger, no repeat, not a GoalChecklistSync "Plan: "
            // line) is carried onto a non-recurring "Todo" checklist once (see
            // ReminderChecklistMigration's own class doc for why this is data movement, not a Room
            // migration). A dated/place-triggered/repeating reminder is untouched - it stays on the
            // calendar. Same guard shape as the grocery migration just above.
            appScope.launch {
                runCatching {
                    com.kevin.legion.notes.ReminderChecklistMigration.migrateIfNeeded(this@MidnightApplication)
                }.onFailure { MidnightEvents.appStartWorkFailed("migrate_persistent_list_to_checklist", it) }
            }

            // Ticket 04's label rule (`.scratch/fleet-maintenance/issues/04-one-car-label-rule.md`):
            // the retired "this car" sentinel is a magic value masquerading as user data, and the
            // two rows carrying it are both archived and invisible today - which is exactly why
            // they would otherwise survive forever to trap the next label surface that forgets to
            // filter it. Idempotent (a no-op UPDATE once no row matches), so this runs
            // unconditionally on every process start rather than tracking a run-once flag, same L12
            // reasoning as the caches above.
            appScope.launch {
                runCatching {
                    com.kevin.legion.vehicle.VehicleController.clearThisCarSentinel(this@MidnightApplication)
                }.onFailure { MidnightEvents.appStartWorkFailed("clear_this_car_sentinel", it) }
            }

            // **CORRECTED, one-home ticket 05.** This used to say "a materializer that runs on app
            // open, and for the current day at acceptance" and called
            // `GoalChecklistSync.materializeToday` here - that whole mechanism retired with ticket
            // 04's ruling ("the advisor writes a recurring checklists row", not a daily-regenerated
            // list_items row). Nothing takes its place at app-open: a checklist's items are static
            // once `AdvisorProposalExecutor`'s `create_checklist` op (or `AdvisorChecklistMigration`,
            // just below) writes them, and `ChecklistController.itemsWithTickState` already
            // computes each day's tick state fresh from `ChecklistTick`, live, with no
            // materialization step required - the "reset every day" behaviour Kevin asked for comes
            // from the per-`(item, day)` tick row, not from a job that rebuilds the item list.
            //
            // One-home ticket 04 decision 3: any `"Plan: "`-prefixed row left over from the retired
            // mechanism is carried onto the new checklist once (undone rows only - a ticked one is
            // left alone, see AdvisorChecklistMigration's own class doc). Same guard shape as the
            // grocery/reminder checklist migrations above: a SharedPreferences flag, safe to call
            // unconditionally on every process start.
            // workouts, 2026-11-06: that migration retired with the list it fed. The "BIO Plan" tickbox
            // list is archived once (Kevin: "the old workout tickboxes left over from before and its
            // confusing"); the Body screen's workout replaces it. Archived, not deleted: its history stays.
            appScope.launch {
                runCatching {
                    com.kevin.legion.advisor.BioChecklistRetirement.retireIfNeeded(this@MidnightApplication)
                }.onFailure { MidnightEvents.appStartWorkFailed("retire_bio_checklist", it) }
            }

            // The mirror/sync lifecycle triggers (aspect-engine ticket 20, senior review MUST-FIX
            // 2) - registers RecordStore.afterWrite -> debounced export, and ProcessLifecycleOwner
            // foreground/background -> import/export. Same gated-block reasoning as every other
            // entry here: it constructs a MirrorSync, which opens CarDatabase, so it must not run
            // under Robolectric for the identical race reasons documented above. bind() itself is
            // synchronous and idempotent (just registers listeners), so it does not need its own
            // appScope.launch/runCatching wrapper the way one-shot Room WORK above does - nothing
            // here does I/O until an actual write or lifecycle event fires later.
            runCatching { MirrorLifecycleBinder.bind(this@MidnightApplication, appScope) }
                .onFailure { MidnightEvents.appStartWorkFailed("bind_mirror_lifecycle", it) }

            // Events Realtime (events sync final slice) - same ProcessLifecycleOwner-driven
            // foreground/background shape as MirrorLifecycleBinder just above, and the same
            // "synchronous and idempotent, no appScope.launch needed here" reasoning: bind() only
            // registers a lifecycle observer, no Room/network I/O happens until onStart actually
            // fires later. See EventsRealtime's own class doc for the full lifecycle contract.
            runCatching { com.kevin.legion.backend.EventsRealtime.bind(this@MidnightApplication) }
                .onFailure { MidnightEvents.appStartWorkFailed("bind_events_realtime", it) }

            // Body Realtime (body-supabase ticket) - same shape and reasoning as EventsRealtime
            // just above; see BodyRealtime's own class doc for the full lifecycle contract.
            runCatching { com.kevin.legion.backend.BodyRealtime.bind(this@MidnightApplication) }
                .onFailure { MidnightEvents.appStartWorkFailed("bind_body_realtime", it) }

            // Memory Realtime is no longer bound (memory-and-vault ticket 10, ADR 0075): it only
            // ever triggered MemorySync.pull of the legacy tables, which memory v2 retired.

            // Ledger config Realtime (ledger-config-supabase ticket) - same shape and reasoning as
            // MemoryRealtime just above; see LedgerConfigRealtime's own class doc for the full
            // lifecycle contract.
            runCatching { com.kevin.legion.backend.LedgerConfigRealtime.bind(this@MidnightApplication) }
                .onFailure { MidnightEvents.appStartWorkFailed("bind_ledger_config_realtime", it) }

            // Last-aspects Realtime (live-sync's last aspect slice) - same shape and reasoning as
            // LedgerConfigRealtime just above; see LastAspectsRealtime's own class doc for the
            // full lifecycle contract.
            runCatching { com.kevin.legion.backend.LastAspectsRealtime.bind(this@MidnightApplication) }
                .onFailure { MidnightEvents.appStartWorkFailed("bind_last_aspects_realtime", it) }

            // Fleet Realtime (live-sync ticket "the missing half of fleet sync") - same shape and
            // reasoning as LedgerConfigRealtime above; see FleetRealtime's own class doc for the
            // full lifecycle contract and why obd_samples/chassis_quirks are deliberately excluded.
            runCatching { com.kevin.legion.backend.FleetRealtime.bind(this@MidnightApplication) }
                .onFailure { MidnightEvents.appStartWorkFailed("bind_fleet_realtime", it) }

            // Ledger transactions + pantry receipts Realtime (live-sync ticket "give LEGION's
            // pantry and ledger transactions a pull") - same shape and reasoning as
            // LedgerConfigRealtime/FleetRealtime above; see each object's own class doc for the
            // full lifecycle contract and the append-only, insert-if-absent posture that makes
            // both of these narrower than every sibling Realtime bound above.
            runCatching { com.kevin.legion.backend.LedgerTransactionsRealtime.bind(this@MidnightApplication) }
                .onFailure { MidnightEvents.appStartWorkFailed("bind_ledger_transactions_realtime", it) }
            runCatching { com.kevin.legion.backend.PantryReceiptsRealtime.bind(this@MidnightApplication) }
                .onFailure { MidnightEvents.appStartWorkFailed("bind_pantry_receipts_realtime", it) }

            // The Django engine's 60 s foreground poll (django-engine ticket 09) - the same
            // ProcessLifecycleOwner-driven shape as every Realtime binder above, and deliberately
            // bound alongside them rather than instead of them: it REPLACES Realtime for an aspect
            // on the Django transport and does nothing at all for one on Supabase, so exactly one
            // live-change mechanism is running per aspect. bind() only registers the observer; the
            // loop starts on the next onStart and only if something is actually on Django. See
            // EnginePoll's own class doc.
            runCatching {
                com.kevin.legion.backend.engine.EnginePoll.forApp(this@MidnightApplication).bind(appScope)
            }.onFailure { MidnightEvents.appStartWorkFailed("bind_engine_poll", it) }

            // Tetris invites while the app is in front (retro-games ticket 06): the same shared
            // poller AriaForegroundService runs while the assistant is on. See GameInvitePolling's
            // class doc for what is and is not covered.
            runCatching {
                com.kevin.legion.games.race.GameInvitePolling.bindForeground(this@MidnightApplication, appScope)
            }.onFailure { MidnightEvents.appStartWorkFailed("bind_game_invite_poll", it) }

            // Claude session results (claude-session ticket 05): the same two loops as the invites,
            // and it asks the engine nothing while no task this phone sent is still out.
            runCatching {
                com.kevin.legion.claude.ClaudeResultPolling.bindForeground(this@MidnightApplication, appScope)
            }.onFailure { MidnightEvents.appStartWorkFailed("bind_claude_result_poll", it) }

            // Severe weather alerts (round 5, conditions): the same two loops as Claude results; it
            // asks the engine nothing while the Safety switch is off.
            runCatching {
                com.kevin.legion.conditions.SevereAlertPolling.bindForeground(this@MidnightApplication, appScope)
            }.onFailure { MidnightEvents.appStartWorkFailed("bind_severe_alert_poll", it) }

            // Reconcile the assistant's on/off flag to reality (measured defect, 2026-08-17):
            // AssistantIgnition's persisted flag can read true - and every UI surface built on it
            // agree - while AriaForegroundService is not actually running, because the ONLY
            // callers of AssistantIgnition.start() were the Settings toggle's own handler and
            // nothing else ever restarted the service after a reboot or any other process death.
            // resumeIfEnabled() is NOT a consent action (it never calls setEnabled - see its own
            // doc) - it is a no-op the instant the flag is false, so a driver who never opted in
            // gets nothing started here. Safe to call from a foreground app launch specifically
            // because the app is starting because the user opened it, so none of the
            // background-foreground-service-start restrictions (see BootReceiver's narrower call
            // of the same function) apply - the full permission-gated type set in
            // AriaForegroundService.startForegroundCompat, microphone included, is fine here.
            //
            // Not gated on isRunningUnderRobolectric alone by coincidence - it sits inside the same
            // gated block as the three calls above for the identical L12 race reasoning (a
            // Robolectric test starting a real foreground service intent would be its own hazard,
            // never mind the DB race those three already document).
            runCatching { com.kevin.legion.service.AssistantIgnition.resumeIfEnabled(this@MidnightApplication) }
                .onFailure { MidnightEvents.appStartWorkFailed("resume_assistant_ignition", it) }

            // Alfred's clock (ADR 0079): app start is one of its re-arm triggers, and it finishes a
            // bedtime restore that waited for this unlock. Idempotent; prefs only.
            appScope.launch {
                runCatching { com.kevin.legion.clock.ClockGraph.controller(this@MidnightApplication).rearmAll() }
                    .onFailure { MidnightEvents.appStartWorkFailed("clock_rearm", it) }
            }
        }

        MidnightEvents.setBuildContext(
            buildType = if (BuildConfig.DEBUG) "debug" else "release",
            deviceModel = android.os.Build.MODEL ?: "unknown",
            isEmulator = isProbablyEmulator(),
        )
        MidnightEvents.setCompanionName(CompanionProfile.name(this).ifBlank { "unset" })
        MidnightEvents.setHasGeminiKey(CompanionProfile.hasGeminiKey(this))
        MidnightEvents.setGlEsVersion(rawGlEsVersionHex())
    }

    /** Raw `reqGlEsVersion` as hex (e.g. "0x30000" for ES 3.0). */
    private fun rawGlEsVersionHex(): String {
        val am = getSystemService(android.app.ActivityManager::class.java)
        val version = am?.deviceConfigurationInfo?.reqGlEsVersion ?: return "unknown"
        return "0x%08x".format(version)
    }

    /**
     * Cheap emulator heuristic. Standard fingerprint/model markers; false
     * negatives are fine (an unrecognized emulator just shows up as a device).
     */
    private fun isProbablyEmulator(): Boolean {
        val fp = android.os.Build.FINGERPRINT ?: ""
        val model = android.os.Build.MODEL ?: ""
        val product = android.os.Build.PRODUCT ?: ""
        return fp.startsWith("generic") || fp.contains("emulator") ||
            model.contains("Emulator") || model.contains("Android SDK built for") ||
            product.contains("sdk_gphone") || product == "google_sdk"
    }

    /**
     * True only inside a Robolectric JVM unit test, never on a real device or emulator.
     * Robolectric's shadow layer sets `Build.FINGERPRINT` to the literal string `"robolectric"` -
     * **confirmed by running a throwaway `RobolectricTestRunner` test and printing it**, not
     * assumed, since main source cannot depend on the `org.robolectric` classes themselves
     * (Robolectric is `testImplementation`-only - see `app/build.gradle.kts`) to check some other
     * way. See [onCreate]'s doc comment at the call site for why this gate exists at all.
     */
    private fun isRunningUnderRobolectric(): Boolean = android.os.Build.FINGERPRINT == "robolectric"
}
