package com.kevin.legion.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.kevin.legion.ai.GeminiKeyProvider
import com.kevin.legion.ledger.LedgerController
import com.kevin.legion.media.SpotifyController
import com.kevin.legion.media.SpotifyWebApi
import com.kevin.legion.service.GeneratedViewController
import com.kevin.legion.service.ReminderAlarmReceiver
import com.kevin.legion.sync.SyncCapability
import com.kevin.legion.sync.SyncEngine
import com.kevin.legion.ui.assistant.AssistantStrip
import com.kevin.legion.ui.bought.BoughtScreen
import com.kevin.legion.ui.checklists.ChecklistsScreen
import com.kevin.legion.ui.common.StatusLine
import com.kevin.legion.ui.common.exposeTestTags
import com.kevin.legion.ui.companions.MemoryScreen
import com.kevin.legion.ui.companions.PlaybookScreen
import com.kevin.legion.ui.media.MediaScreen
import com.kevin.legion.ui.sync.GoogleAccessScreen
import com.kevin.legion.ui.voicenotes.VoiceNotesScreen
import com.kevin.legion.ui.widgets.WidgetPagerRoot
import com.kevin.legion.ui.theme.LegionMotion
import com.kevin.legion.ui.theme.LegionTheme
import com.kevin.legion.ui.theme.LocalLegionSemantics
import com.kevin.legion.ui.theme.soft.SoftTheme
import com.kevin.legion.util.clockTime
import com.kevin.legion.vehicle.ObdBluetoothManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Single-activity shell (ticket 07 resolution). Everything the app shows -
 * fleet, ledger, pantry, settings, and the sub-routes absorbed from the three
 * orphan activities - lives inside one [NavHost] here. There is no second
 * `<activity>` left in the manifest for any of that content; see the
 * deletions of `SavedPlacesActivity`, `LedgerImportActivity` and
 * `PantryImportActivity` (their composable content moved into [ui] screen
 * files, only the hosting changed) and `BootReceiver` (deleted outright -
 * ignition is a user toggle now, see [com.kevin.legion.service.AssistantIgnition]).
 *
 * **`LegionTheme`, not `MaterialTheme`** (resolution "specified, not asked").
 * The Instrument theme (ticket 02) was built and previously unused by the
 * only screen that existed.
 *
 * **No key wall** (resolution §3). The shell renders with all four tabs live
 * on a completely fresh install; a Gemini key is requested only at the
 * point of use (the assistant toggle, or a future LLM-fallback spend gate),
 * never as a gate on opening the app.
 */
class MainActivity : ComponentActivity() {
    // Held as Compose state, not read once in onCreate: MainActivity is
    // launchMode="singleTask" (kept for the Spotify OAuth redirect - see the
    // manifest comment), so a voice tool's second startActivity call while
    // this Activity is already on top delivers onNewIntent, not a fresh
    // onCreate. deepLinkNonce (not deepLinkRoute) is what LegionShell's
    // LaunchedEffect keys on, so a repeat "open my saved places" while the
    // app is already foregrounded re-navigates instead of being skipped as
    // an unchanged key - deepLinkRoute alone could arrive at the same value
    // twice in a row.
    private var deepLinkRoute by mutableStateOf<String?>(null)
    private var deepLinkNonce by mutableStateOf(0)

    // The notification-tap deep link (ticket 12: "tapping the notification opens the item").
    // ReminderAlarmReceiver.postNotification sets both EXTRA_ROUTE and EXTRA_OPEN_ITEM_ID on the
    // same Intent - deepLinkRoute above drives the navigation, openItemId drives what the
    // destination does once it's there. **REPOINTED one-today ticket 10 slice C, 2026-09-05:
    // EXTRA_ROUTE used to be LegionRoute.NOTES (the bottom nav landed on the now-deleted
    // `ui/NotesScreen.kt`) - it is LegionRoute.HOME now, and openItemId/openItemNonce feed
    // CalendarScreen's own highlightItemId/highlightItemNonce params instead of NotesScreen's
    // openItemId/openItemNonce.** Nonce-keyed for the same reason deepLinkNonce is: a REPEAT tap on
    // the same item's notification while the app is already foregrounded delivers onNewIntent with
    // an unchanged extra value, and a plain state read would be skipped as a no-op change.
    private var openItemId by mutableStateOf<Long?>(null)
    private var openItemNonce by mutableStateOf(0)

    // The Spotify OAuth redirect (2026-08-12). Unlike the two deep links above this arrives as
    // the intent's DATA on an ACTION_VIEW, not as an extra - the manifest's
    // com.kevin.legion://spotify-callback intent-filter routes Spotify's browser redirect here,
    // and singleTask means it lands in onNewIntent while the app is already up. Nothing read
    // intent.data at all before this, so the redirect was delivered and silently dropped.
    //
    // Nulled by [LegionShell] once consumed, because the PKCE code verifier behind the exchange
    // is single-use: a re-fired LaunchedEffect on a URI already exchanged would take a verifier
    // that is no longer there and report a spurious failure over a grant that actually worked.
    private var spotifyRedirect by mutableStateOf<Uri?>(null)
    private var spotifyRedirectNonce by mutableStateOf(0)

    // LEGION as the phone's home app (ADR 0050, 2026-09-27). A Home press arrives here as a MAIN +
    // CATEGORY_HOME intent (singleTask routes it to onNewIntent), and it must land on HOME from
    // anywhere in the app - the same as every launcher. Nonce-keyed for the reason deepLinkNonce
    // is: pressing Home twice delivers an identical intent.
    private var homePressNonce by mutableStateOf(0)

    // A LAUNCHER-category start: the icon, or the Navigation SDK's own foreground notification (the
    // SDK builds its content intent from `getLaunchIntentForPackage`, which is MAIN + LAUNCHER). With
    // a trip running that start belongs on the nav screen, not wherever the Home press last left the
    // app (mapbox-nav ticket 10, device-run defect 8). Nonce-keyed like the two above. A Home press
    // is CATEGORY_HOME, not LAUNCHER, so pressing Home still goes home even mid-trip.
    private var tripResumeNonce by mutableStateOf(0)

    // True only while LEGION is the DEFAULT home app. Back on HOME is swallowed only then - a
    // launcher that Back "exits" just redraws itself, while a normal app should still exit.
    // Re-read in onResume, since Kevin can switch the Home app in Settings at any time.
    private var isDefaultHome by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readDeepLinkExtras(intent, freshStart = savedInstanceState == null)
        // Fill the app drawer's cache in the background, so even the first APPS tap is instant.
        com.kevin.legion.ui.apps.AppDrawerCache.warm(this)
        setContent {
            // Matrix mode recolours LEGION's own screens (matrix batch item 2); read at the root so
            // LegionTheme and every nested SoftTheme see it.
            val matrixState by (application as com.kevin.legion.MidnightApplication).dumbMode.state
                .collectAsStateWithLifecycle()
            val matrixOn = matrixState.on
            androidx.compose.runtime.CompositionLocalProvider(
                com.kevin.legion.ui.theme.LocalMatrixMode provides matrixOn,
            ) {
            // Typeset edition (ADR 0081): day or night paper, bedtime, the one-tap switch; also the
            // system bar colour, which follows the page.
            com.kevin.legion.ui.theme.soft.ProvideTypesetEdition {
            LegionTheme {
                androidx.compose.runtime.CompositionLocalProvider(
                    com.kevin.legion.ui.navigation.LocalTripResumeNonce provides tripResumeNonce,
                ) {
                    // Merchant aliases (2026-10-07): provided once so every ledger row renders the
                    // household's own merchant names without threading a list through each screen.
                    com.kevin.legion.ui.ledger.ProvideMerchantAliases {
                        LegionShell(
                            deepLinkRoute = deepLinkRoute, deepLinkNonce = deepLinkNonce,
                            openItemId = openItemId, openItemNonce = openItemNonce,
                            spotifyRedirect = spotifyRedirect, spotifyRedirectNonce = spotifyRedirectNonce,
                            onSpotifyRedirectConsumed = { spotifyRedirect = null },
                            homePressNonce = homePressNonce,
                            isDefaultHome = isDefaultHome,
                        )
                    }
                }
            }
            }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readDeepLinkExtras(intent)
    }

    // [freshStart] is false for a rotation / process-restore recreate: the original launcher intent is still
    // attached to the activity then, and must not pull a running trip's screen up a second time.
    private fun readDeepLinkExtras(intent: Intent?, freshStart: Boolean = true) {
        if (intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) homePressNonce++
        if (intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            freshStart
        ) {
            tripResumeNonce++
        }
        deepLinkRoute = intent?.getStringExtra(EXTRA_ROUTE)
        deepLinkNonce++
        val itemId = intent?.getLongExtra(ReminderAlarmReceiver.EXTRA_OPEN_ITEM_ID, -1L) ?: -1L
        openItemId = if (itemId >= 0) itemId else null
        openItemNonce++

        // Only a URI that is actually ours is carried forward. SpotifyWebApi.handleRedirect
        // re-checks the same prefix and is safe to call with anything, but filtering here keeps
        // an ordinary launcher intent from bumping the nonce and waking the exchange effect at all.
        val data = intent?.data
        if (data != null && data.toString().startsWith(SpotifyController.REDIRECT_URI)) {
            spotifyRedirect = data
            spotifyRedirectNonce++
        }
    }

    /**
     * Foreground-triggered auto-sync, decoupled from the voice assistant
     * (ticket 10, `.scratch/ledger-drive-ingestion/issues/10-does-ledger-data-sync.md`,
     * plus ticket 07 §1's ruling that ledger/pantry/fleet all work regardless of
     * the assistant toggle). [AriaForegroundService]'s own engine-on gated
     * `SyncEngine.maybeAutoSync` call is left in place - it is not wrong, just
     * insufficient: that service only ever starts from the Settings assistant
     * toggle, which defaults OFF, so a driver who never enables the assistant
     * would otherwise never sync ledger or pantry data across devices at all.
     * This is the same shape as L12 (a feature silently gated behind an
     * unrelated toggle).
     *
     * Deliberately NOT `LedgerIngestService` either (deleted since; this records why) - that runs the folder
     * scan, a different lifecycle entirely, and coupling sync to it would tie
     * cross-device sync to whether the ledger scanner happens to be running.
     *
     * [SyncEngine.maybeAutoSync] is itself the safety net here, not this call
     * site: it no-ops silently when [com.kevin.legion.sync.SyncCapability]
     * says sync isn't available (no Play Services, or the driver never
     * connected Drive), when its own 5-minute throttle hasn't elapsed, and
     * [com.kevin.legion.sync.DriveAuth] fails soft (null token) with no
     * network or no consent yet - `syncNow` never throws past its own
     * try/catch. The launch is fire-and-forget on a short-lived
     * `Dispatchers.Default` scope, so this callback returns immediately and
     * never blocks the UI thread, including on a cold start where Drive has
     * never been touched.
     */
    override fun onResume() {
        super.onResume()
        isDefaultHome = packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName == packageName
        // Promote AriaForegroundService's foreground-service type set back up to include
        // `microphone` now that the app is visibly foreground (2026-08-17). If the service was
        // started by BootReceiver it came up WITHOUT the microphone type - see
        // AriaForegroundService.isInForegroundEligibleState's doc - and this is the documented
        // "call startForeground() again to add a type" pattern from the Android docs, reached via
        // AssistantIgnition.resumeIfEnabled rather than a new IPC mechanism: it's a plain
        // ContextCompat.startForegroundService call with no extras, which lands in
        // onStartCommand and re-runs startForegroundCompat() unconditionally on every call
        // (see that method's own doc, "cheap and idempotent"). No-op when the flag is off, same
        // as every other call site of this function - never a consent bypass.
        // Guarded: onResume fires on essentially every foreground return, so an exception from
        // the startForegroundService IPC here would take the Activity down on something as
        // ordinary as unlocking the screen. A failed type promotion must degrade to "no mic
        // this time", never to a crash on resume.
        runCatching {
            com.kevin.legion.service.AssistantIgnition.resumeIfEnabled(applicationContext)
        }.onFailure { com.kevin.legion.MidnightEvents.appStartWorkFailed("resume_promote_mic", it) }
        // Re-run LocationController.init on every foreground return, not just at service
        // creation (2026-08-17 fix). init() early-returns without latching `initialized` when
        // permission isn't granted yet, and its doc has always promised "safe to call
        // repeatedly - retries until location permission is granted" - but AriaForegroundService
        // .onCreate was the ONLY place in the app that ever called it, so a driver who granted
        // location from Android's Settings screen and came straight back here got nothing until
        // the service happened to restart. onResume is exactly the moment that grant becomes
        // observable (returning from Settings always resumes this Activity), and init() is a
        // no-op once already initialized, so this costs nothing on every other resume. Same
        // guarded-runCatching shape as the mic promotion above: a permission plumbing failure
        // here must degrade to "still no location", never crash a screen unlock.
        runCatching {
            com.kevin.legion.location.LocationController.init(applicationContext)
        }.onFailure { com.kevin.legion.MidnightEvents.appStartWorkFailed("resume_init_location", it) }
        SyncEngine.maybeAutoSync(applicationContext)
        // Events-outbox ticket (push half of events sync): drain any queued local `events` writes
        // BEFORE the pull below runs - see EventsOutboxDrain's own class doc for exactly why that
        // ordering is load-bearing (short version: a local mutation must at least be ATTEMPTED
        // against the server before that server's own state is read back, or the pull's
        // server-wins tiebreak has nothing local yet to reconcile against). Launched on
        // lifecycleScope, not fire-and-forget like the pull immediately below, precisely so the
        // pull is not even SCHEDULED until this suspend call returns - two independent
        // fire-and-forget launches give no such guarantee, since either coroutine could be
        // scheduled first.
        lifecycleScope.launch {
            com.kevin.legion.backend.EventsOutboxDrain.maybeDrain(applicationContext)
            // First live-sync slice (backend-erp, "the missing half of events sync"): a real,
            // automatic PULL of public.events, MERGE semantics only - never entangled with the
            // SyncEngine call just above, which is a wholly separate Drive-JSON mechanism that has
            // never once executed on a real device. Guarded internally (no-ops when Supabase isn't
            // configured or nobody is signed in) and fire-and-forget on its own scope - see
            // EventsSync.maybeAutoPull's own doc comment.
            com.kevin.legion.backend.EventsSync.maybeAutoPull(applicationContext)
            // The repair pass for every task ticked on this phone while tickAppointment had no
            // push side at all (found on the A25 2026-09-06). Placed after the pull for reading
            // order only - unlike every backfill in this file, its correctness does NOT depend on
            // that ordering, and could not: maybeAutoPull above is fire-and-forget on its own
            // scope and five-minute throttled, so this line cannot promise to follow it. See
            // EventsDoneDivergenceSweep's own class doc for why the strict local-newer test makes
            // the ordering unnecessary. One-shot: latched in SharedPreferences after the first
            // clean pass, so this is a no-op prefs read on every foreground after that.
            com.kevin.legion.backend.EventsDoneDivergenceSweep.maybeAutoRun(applicationContext)
        }
        // Body-supabase ticket, same drain-then-pull ordering as the events pair above and for
        // the identical reason (BodyOutboxDrain's own class doc) - a separate lifecycleScope block
        // rather than sharing the events one above, since the two aspects' drains/pulls have no
        // ordering dependency on EACH OTHER, only internally within their own pair.
        lifecycleScope.launch {
            com.kevin.legion.backend.BodyOutboxDrain.maybeDrain(applicationContext)
            // The missing half of body sync (live-sync ticket 05's first slice): a one-time
            // (then perpetually cheap no-op) upload of rows that existed BEFORE write-through was
            // added, since write-through only ever pushes NEW writes going forward - measured on
            // the real phone as all eight server tables at zero rows while the phone held 42. Runs
            // BEFORE BodySync.maybeAutoPull for the same reason the drain above does: an unsent
            // local row must reach the server before the pull weighs last-write-wins against a
            // server copy that does not know about it yet. See BodyBackfill's own class doc.
            com.kevin.legion.backend.BodyBackfill.maybeAutoRun(applicationContext)
            com.kevin.legion.backend.BodySync.maybeAutoPull(applicationContext)
        }
        // Memory-supabase ticket, same drain-then-backfill-then-pull ordering as the body block
        // above and for the identical reason - a separate lifecycleScope block since memory's own
        // drain/backfill/pull have no ordering dependency on body's or events'.
        lifecycleScope.launch {
            com.kevin.legion.backend.MemoryOutboxDrain.maybeDrain(applicationContext)
            // memory_audit has no write-through path at all - this backfill sweep is its ONLY
            // route to the server, not just a catch-up for pre-existing rows. See
            // MemoryBackfill's own class doc.
            com.kevin.legion.backend.MemoryBackfill.maybeAutoRun(applicationContext)
            // memory-and-vault ticket 10: the legacy tables are no longer PULLED back into Room
            // (MemorySync retired). The drain and backfill above stay so every row the phone
            // already holds reaches the engine's replica, which `manage.py import_legacy_memories`
            // reads. Memory v2's own cache refreshes here instead (the engine's whole list, at most every 5 min).
            com.kevin.legion.memory.MemoryController.forContext(applicationContext).refreshIfStale()
        }
        // Ledger-config-supabase ticket ("give LEGION's ledger CONFIG a Supabase home, end to
        // end"): categories/category_rules/budget_targets only, never ledger_transactions (its own
        // scope boundary - see LedgerConfigBackend's own class doc). Same drain-then-backfill-then-
        // pull ordering as the body/memory blocks above, for the identical reason.
        lifecycleScope.launch {
            com.kevin.legion.backend.LedgerConfigOutboxDrain.maybeDrain(applicationContext)
            com.kevin.legion.backend.LedgerConfigBackfill.maybeAutoRun(applicationContext)
            com.kevin.legion.backend.LedgerConfigSync.maybeAutoPull(applicationContext)
            // Ledger TRANSACTIONS (backend-etl ticket 14). Had a Django branch and no caller at all,
            // so the rows the engine ingests never reached Room and the Money tile read $0. On the
            // engine it mirrors the whole list (inserts, category fills, rule-7 deletions); on
            // Supabase it is the old insert-if-absent pull. Fire-and-forget with its own five-minute
            // throttle. Placed after the config pull only as a courtesy - that pull is itself
            // fire-and-forget, so the rules it brings may land after this pass's categoriser runs,
            // and the next pass picks them up.
            com.kevin.legion.backend.LedgerTransactionsSync.maybeAutoPull(applicationContext)
        }
        // live-sync's last aspect slice, now `goals` alone (the lists redesign slice 1a retired
        // grocery_staples/item_lists/list_items). Same drain-then-backfill-then-pull ordering as
        // the blocks above, for the identical reason.
        // Engine-brain ticket 03: the engine homes for goals, advice, voice-logged pending
        // transactions and raises. The one-time backfill of what this phone holds (counts logged as
        // `homes_backfill`), then a throttled reconcile and the pull of what the engine wrote.
        lifecycleScope.launch { com.kevin.legion.backend.HomesSync.maybeAutoRun(applicationContext) }
        // Engine-brain ticket 04: refresh this phone's copy of the member's "answer on the engine"
        // setting, so the next conversation opens on the engine's latest word with no network call.
        lifecycleScope.launch {
            com.kevin.legion.service.cascade.EngineBrainController.refresh(applicationContext)
        }
        lifecycleScope.launch {
            com.kevin.legion.backend.LastAspectsOutboxDrain.maybeDrain(applicationContext)
            com.kevin.legion.backend.LastAspectsBackfill.maybeAutoRun(applicationContext)
            com.kevin.legion.backend.LastAspectsSync.maybeAutoPull(applicationContext)
        }
        // Checklists, over the Django engine (django-engine ticket 09) - the first sync path those
        // three tables have ever had. Same drain-then-backfill-then-pull ordering as every block
        // above, for the identical reason, and its own lifecycleScope block since it has no
        // ordering dependency on any of them. **Silent no-op on every install that has not
        // explicitly flipped the `checklists` transport row to the engine and signed in**, which is
        // every install by default - see EngineBackends.checklistsBackend's own doc comment.
        lifecycleScope.launch {
            com.kevin.legion.backend.ChecklistsOutboxDrain.maybeDrain(applicationContext)
            com.kevin.legion.backend.ChecklistsBackfill.maybeAutoRun(applicationContext)
            com.kevin.legion.backend.ChecklistsSync.maybeAutoPull(applicationContext)
        }
        // The two Supabase tables that had a schema and RLS but never a single row uploaded
        // (measured against the real phone and the real project, one-today ticket): ledger's
        // UNRECONCILED-only reconcile and fleet's maintenance-schedule upload, neither of which
        // had ANY caller before this. Both are self-contained fire-and-forget calls with their own
        // throttle and their own "not configured / not signed in" guard - see each object's own
        // maybeAutoRun doc comment - so, unlike the events pair above, there is no ordering
        // dependency between them or with the events launch, and each gets its own top-level call
        // rather than sharing that lifecycleScope block.
        com.kevin.legion.backend.LedgerReconcile.maybeAutoRun(applicationContext)
        com.kevin.legion.backend.MaintenanceScheduleReconcile.maybeAutoRun(applicationContext)
        // The three reconciles that were STILL manual-only after every other aspect got wired
        // above (live-sync ticket 05's own "the other six aspects" gap, closed here): places,
        // pantry and fleet each had exactly one caller before this, a BackendMigrationScreen row
        // nobody had wired up to run automatically - and for all three this reconcile is the ONLY
        // backfill mechanism there is, the sole route a pre-write-through row (or, for fleet,
        // EVERY row - fleet has no configured write path at all) ever reaches the server by. Same
        // self-contained fire-and-forget shape as the two calls immediately above: each has its
        // own throttle and its own "not configured / not signed in" guard, see each object's own
        // maybeAutoRun doc comment. The BackendMigrationScreen these three were last reachable
        // from is retired in the same change that added these three calls.
        com.kevin.legion.backend.PlacesReconcile.maybeAutoRun(applicationContext)
        com.kevin.legion.backend.PantryReconcile.maybeAutoRun(applicationContext)
        // The two server-to-phone paths that did not exist until 2026-09-07, both found missing on
        // the A25: a place inserted server-side never arrived across SYNC NOW, a re-entry and a cold
        // start, and voice notes had no pull of any kind (DjangoVoiceNotesBackend.fetchChangedSince
        // had no caller at all). PlacesReconcile immediately above is NOT the missing half - it
        // stands down entirely on the Django transport, by design, and is an upload in any case.
        //
        // **This used to read "placed here rather than inside a lifecycleScope block because
        // neither has an outbox to drain first"** - true then, and still true about the OUTBOX:
        // PlaceController is pure write-through with no queue, and VoiceNoteController pushes on
        // the same call that writes. What changed on 2026-09-07 is that each aspect gained a
        // BACKFILL, and a backfill has the same ordering claim on the pull that a drain does.
        // Each call still carries its own throttle and its own "not on Django / no token" guard,
        // and all four no-op silently on an install that has not flipped its transport row, which
        // is every install by default.
        //
        // **The backfill runs BEFORE the pull for each**, which is why this became a
        // lifecycleScope block rather than staying two bare calls: both backfills are `suspend`
        // (the pulls are fire-and-forget) and the ordering is load-bearing for the same reason
        // every other block above sequences drain-then-pull. An unsent local row must reach the
        // engine before a pull weighs an engine copy that does not know about it yet - and for
        // these two aspects the backfill is the ONLY route a pre-flip row ever crosses by, since
        // PlaceController has no outbox and VoiceNoteController.syncToBackend only ever fires on a
        // fresh transcription or a rename. Both no-op silently off Django.
        lifecycleScope.launch { syncPlacesAndRecordings() }
        // FleetReconcile uploads nothing any more (2026-11-09): on Django it stands down as it has
        // since 09-08, and its Supabase upload failed on every pass (`household_id` NOT NULL, ADR
        // 0045), so it now only logs a rate-limited breadcrumb when `fleet` still resolves to
        // Supabase. It no longer wipes `vehicles_replica`, so the 2026-09-03 A25 race with
        // FleetSync's insert (UNIQUE constraint failed: vehicles_replica.serverId) that made these
        // two share one coroutine cannot happen; FleetSync's pull is the bare call just below.
        com.kevin.legion.backend.FleetReconcile.maybeAutoRun(applicationContext)
        // Fleet's live pull (live-sync ticket "the missing half of fleet sync"): vehicles first
        // (reconstructing a wiped phone's legacy row + sidecar from the last_obd_mac hint where
        // possible), then the nine tables that gap blocked, then the windowed obd_samples pull. No
        // outbox to drain first - see FleetSync.maybeAutoPull's own doc comment for why fleet has
        // none. Runs after the two batch uploads above so a vehicle this run just uploaded is
        // already server-side by the time this pull reads it back - not load-bearing (the pull
        // would simply see it next run otherwise), just the natural order.
        com.kevin.legion.backend.FleetSync.maybeAutoPull(applicationContext)
        // The two remaining batch uploads that were reachable only from a BackendMigrationScreen
        // row nobody had wired up to run automatically: 5,263 obd_samples rows and 78
        // conversation_audit rows measured never-uploaded against the real phone and the real
        // project. Same self-contained fire-and-forget shape as the pair above - each has its own
        // throttle and its own "not configured / not signed in" guard, see each object's own
        // maybeAutoRun doc comment.
        com.kevin.legion.backend.ObdSampleReconcile.maybeAutoRun(applicationContext)
        com.kevin.legion.backend.ConversationAuditReconcile.maybeAutoRun(applicationContext)
        // ADR 0090 cleanup: counts only, once after the update; blanking is Kevin's button.
        com.kevin.legion.service.ReadThroughCleanup.maybeDryRunOnce(applicationContext)
        // live-sync ticket "give LEGION's pantry and ledger transactions a pull": both tables
        // measured at zero rows restored on a wiped phone despite the server holding 7 and 3
        // respectively. Neither has a live write path this pull needs to wait on - ledger has none
        // at all (CLAUDE.md §4 keeps it that way) and pantry's own commitReceipt is synchronous,
        // never queued - so, like the two batch uploads just above, each is a self-contained
        // fire-and-forget call with its own throttle and its own "not configured / not signed in"
        // guard, no ordering dependency on anything else in this method.
        com.kevin.legion.backend.LedgerTransactionsSync.maybeAutoPull(applicationContext)
        com.kevin.legion.backend.PantryReceiptsSync.maybeAutoPull(applicationContext)
        // Scheduled whole-database backup (Phase 0 item 1,
        // `.scratch/backend-erp/issues/05-migration-path.md`). DatabaseSnapshot.backupNow was
        // manual-only before this - its only callers were three buttons on DriveSyncScreen - so
        // a driver who never opened that screen never got a backup. Same app-lifecycle-only shape
        // as CalendarImportController (no WorkManager); ScheduledBackup.checkNow no-ops
        // immediately when sync isn't available and is throttled to once per 24h of its own
        // accord, so this costs nothing on every other resume. Guarded the same way as the two
        // hooks above: a backup-scheduling failure must degrade to "no backup this time", never
        // crash a screen unlock.
        runCatching {
            com.kevin.legion.sync.ScheduledBackup.checkNow(applicationContext)
        }.onFailure { com.kevin.legion.MidnightEvents.appStartWorkFailed("resume_scheduled_backup", it) }
        // Silent App Remote re-attach (2026-08-12). App Remote drops on its own whenever the
        // Spotify app is killed or backgrounded long enough, and nothing reconnected it - so
        // after the first drop the link stayed dead for the rest of the process and `play_music`
        // paid a wasted round trip through ensureConnected on every request.
        //
        // connectSilently, never connect: onResume fires on essentially every foreground return
        // (back from a call, screen unlock, any full-screen app exit), and popping Spotify's auth
        // sheet on one of those is exactly the failure mode SpotifyController's own doc warns
        // about. No-ops immediately when no client ID is saved, so a driver who never set Spotify
        // up pays nothing here. SpotifyController's doc comment has always DESCRIBED this call
        // site (its @Synchronized rationale names the race between it and the voice tool
        // dispatch); it just never existed until now.
        SpotifyController.connectSilently(applicationContext)
    }

    /**
     * The `places` and `voice_notes` foreground pass, backfill before pull for each - see the
     * call site in [onResume] for why the ordering is load-bearing and why these two aspects have
     * no drain to run first.
     *
     * A named function rather than four lines inside a `lifecycleScope.launch` block, because
     * adding them inline pushed [onResume] past detekt's 60-line `LongMethod` ceiling. Reading
     * order is unchanged, and the block it replaced kept its comment at the call site.
     */
    private suspend fun syncPlacesAndRecordings() {
        com.kevin.legion.backend.PlacesBackfill.maybeAutoRun(applicationContext)
        com.kevin.legion.backend.PlacesSync.maybeAutoPull(applicationContext)
        com.kevin.legion.backend.VoiceNotesBackfill.maybeAutoRun(applicationContext)
        com.kevin.legion.backend.VoiceNotesSync.maybeAutoPull(applicationContext)
    }

    companion object {
        /**
         * Intent extra a caller with no Compose nav graph of its own can set to
         * land the shell directly on a sub-route, e.g. [LegionRoute.FLEET_PLACES].
         * The only caller today is [com.kevin.legion.service.LiveSessionController]'s
         * `show_saved_places` / `import_receipt` voice tools (`import_statement` was a third such
         * tool, deleted along with phone-side statement ingestion - backend-erp ticket 25) - they
         * used to `startActivity` orphan Activities a prior ticket deleted; now they start this
         * Activity with a route instead.
         */
        const val EXTRA_ROUTE = "route"
    }
}

@Composable
// The shell wires every route. Dumb mode (ADR 0062) added branches; the annotation changes the baseline signature.
@Suppress("CyclomaticComplexMethod", "LongMethod") // one shell function by design, see the comment above
private fun LegionShell(
    deepLinkRoute: String? = null,
    deepLinkNonce: Int = 0,
    openItemId: Long? = null,
    openItemNonce: Int = 0,
    spotifyRedirect: Uri? = null,
    spotifyRedirectNonce: Int = 0,
    onSpotifyRedirectConsumed: () -> Unit = {},
    homePressNonce: Int = 0,
    isDefaultHome: Boolean = false,
) {
    val navController = rememberNavController()
    // HOME's calendar hands these to the day view and the Lists screen (one-home ticket 11). Hoisted
    // here because both screens are separate destinations; HOME clears them when it shows again.
    var homeDayPick by remember { mutableStateOf<HomeDayPick?>(null) }
    var homeListPick by remember { mutableStateOf<Long?>(null) }
    // A launcher-category start (icon or the SDK's trip notification) with a trip running lands on the
    // nav screen; see TripResumeEffect.
    com.kevin.legion.ui.navigation.TripResumeEffect {
        navController.navigate(LegionRoute.NAVIGATE) { launchSingleTop = true }
    }

    // Home press: back to HOME from wherever you are, dropping whatever was stacked on top of it.
    // Skipped on the initial 0 so a cold start doesn't navigate for no reason.
    LaunchedEffect(homePressNonce) {
        if (homePressNonce > 0 && !navController.popBackStack(LegionRoute.HOME, inclusive = false)) {
            navController.navigate(LegionRoute.HOME) { launchSingleTop = true }
        }
    }
    val context = LocalContext.current

    // After an update lands, the notes of the new version open once (ticket 467). The screen
    // records the version as seen, so a restart does not open it again.
    LaunchedEffect(Unit) {
        val app = context.applicationContext as android.app.Application
        val updates = com.kevin.legion.update.AndroidUpdatePlatform(app)
        val installed = updates.installed()
        val seen = com.kevin.legion.update.WhatsNewSeen(context).code
        val engine = com.kevin.legion.backend.engine.EngineHttp(com.kevin.legion.backend.engine.EngineConfig(app))
        val signedIn = engine.isUsable()
        if (com.kevin.legion.update.WhatsNew.due(installed.versionCode, seen, signedIn)) {
            navController.navigate(LegionRoute.SETTINGS_WHATS_NEW) { launchSingleTop = true }
        }
    }

    // The header's QUIET toggle. Re-read on every resume, because the Quick Settings tile can flip
    // Quiet while LEGION is in the background, and a header that disagrees with the phone is a lie.
    var quietOn by remember { mutableStateOf(com.kevin.legion.quiet.QuietMode.isOn(context)) }
    // The header's Claude sessions button and its sheet (Kevin 2026-11-04); the badge is the last read's count.
    var claudeSheetOpen by remember { mutableStateOf(false) }
    val claudeSummary by com.kevin.legion.claude.ClaudeLiveWatch.get(context).summary.collectAsStateWithLifecycle()
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        quietOn = com.kevin.legion.quiet.QuietMode.isOn(context)
    }

    // Today's category drill-down link (Kevin, 2026-08-07: "let me press it and drill down
    // transactions there"). Lives HERE, above the NavHost, not inside either destination's own
    // composable - the same reason [deepLinkRoute]/[openItemId] do: the Today->Money hop crosses a
    // NavHost boundary that disposes each destination's own `remember`ed state, so the instruction
    // has to be held somewhere that survives the navigation itself. See [LedgerScreen]'s
    // `openCategory` parameter doc comment for why this needs a nonce AND a consumed-reset (the
    // reminder deep link (openItemId/openItemNonce, into CalendarScreen) gets away with nonce-only
    // because a null payload there already means "nothing to do"; here `null` is the uncategorised
    // bucket, a real request).
    var pendingMoneyCategory by remember { mutableStateOf<String?>(null) }
    var pendingMoneyCategoryNonce by remember { mutableStateOf(0) }

    // notesStartMode/notesStartModeNonce REMOVED (one-today ticket 10 slice C, 2026-09-05) - fixed
    // on-device 2026-09-01 (Kevin: "meters > lists are hard to use... tapping persistant list also
    // brings me to the old calendar and goals view" / "groceries trip tapping it brings me to not a
    // grocery list"), this pair used to carry [MetersScreen]'s "Persistent list" row's start mode
    // above the NavHost boundary the same way [pendingMoneyCategory] does. Both `LogMode` (the enum
    // it held) and the row it fed are gone with `ui/NotesScreen.kt`.

    // Keyed on the nonce, not the route string, so a repeat deep link to the
    // same sub-route (onNewIntent while already on top) still re-navigates -
    // see MainActivity.deepLinkNonce's doc comment. Does nothing for the
    // ordinary launcher-icon path, where deepLinkRoute is null.
    LaunchedEffect(deepLinkNonce) {
        // Resolved, not navigated raw. A notification posted by an older build carries whatever
        // route string THAT build had, and it is tapped by whichever build is installed when the
        // user gets to it - `navigate` throws IllegalArgumentException on a destination that is not
        // in the graph, so an un-resolved stale route is a crash on a notification tap.
        // [LegionRoute.LEGACY_DEEP_LINK_ROUTES] has the ones that are known dangling.
        //
        // **home-launcher ticket 03: [LegionRoute.deepLinkTargetFor], not [LegionRoute.resolveDeepLink]
        // alone.** A present [openItemId] always wins - it is the one signal that says "this intent
        // is a reminder tap", independent of which route string the intent happens to carry (an
        // older build's notification can still name HOME, or even the pre-2026-09-10 "calendar").
        // [deepLinkNonce] and [openItemNonce] tick together (both bump in [readDeepLinkExtras] on
        // every intent), so keying this single effect on [deepLinkNonce] alone still re-navigates
        // on a repeat reminder tap.
        // The nav screen is single-top: a voice-started trip brings LEGION forward onto it (mapbox-nav
        // ticket 11), and it may already be the screen showing, which must not stack a second copy.
        LegionRoute.deepLinkTargetFor(deepLinkRoute, openItemId)?.let { target ->
            navController.navigate(target) { launchSingleTop = target == LegionRoute.NAVIGATE }
        }
    }

    // The Spotify OAuth token exchange (2026-08-12). Runs HERE, above the NavHost, not inside
    // SpotifyScreen: the approval happens in a browser, so the app is backgrounded for the whole
    // round trip and can be killed during it. On return there is no guarantee `settings/spotify`
    // is still in the back stack - on a cold restart it certainly is not - and an exchange owned
    // by a composable that no longer exists is an exchange that never happens, leaving the
    // verifier stranded and CONNECT looking broken for no visible reason.
    //
    // SpotifyWebApi.handleRedirect is suspend and does real network I/O; LaunchedEffect's scope
    // is the composition's, so a user who navigates away mid-exchange cancels it rather than
    // leaking it. The outcome is handed to SpotifyScreen through spotifyAuthOk/Nonce below,
    // which is the same nonce-carried-payload shape the notes deep link already uses.
    var spotifyAuthOk by remember { mutableStateOf<Boolean?>(null) }
    var spotifyAuthNonce by remember { mutableStateOf(0) }
    LaunchedEffect(spotifyRedirectNonce) {
        val uri = spotifyRedirect ?: return@LaunchedEffect
        val ok = SpotifyWebApi.handleRedirect(context, uri)
        onSpotifyRedirectConsumed()
        spotifyAuthOk = ok
        spotifyAuthNonce++
        // Navigate AFTER the exchange, so the screen composes with the answer already in hand
        // rather than rendering a stale "Not approved" for one frame and then correcting itself.
        navController.navigate(LegionRoute.SETTINGS_SPOTIFY) { launchSingleTop = true }
    }

    // Global StatusLine state (cyberdeck-ui ticket 13). Polled rather than
    // pushed - none of [shellStatusLine]'s three reads is exposed as a
    // Flow/StateFlow today, and all three are cheap, synchronous, on-device
    // reads (see that function's own doc for exactly what each one is and is
    // not claiming), so a short poll is honest and costs nothing worth
    // avoiding. STATUS_POLL_MS is well under the OBD/Drive/key state going
    // stale in a way anyone would notice on a status line, not a live meter.
    //
    // Mission-control ticket 04 build: [ShellStatus.alarmCount] rides the SAME poll rather than a
    // second timer (ticket 04 build section 4) - one more cheap, synchronous-from-this-coroutine's
    // point of view suspend read (a `COUNT(*)` over `ingested_files`) alongside the three that were
    // already here.
    val shellStatus by produceState(initialValue = ShellStatus(shellStatusLine(context), 0)) {
        while (true) {
            value = ShellStatus(shellStatusLine(context), LedgerController.quarantinedCount(context))
            delay(STATUS_POLL_MS)
        }
    }
    // Once a minute, not once a second (this ticket's build brief) - a status
    // line clock answers "what minute is it", not a stopwatch, and ticket
    // 04's "ambient motion is exactly ONE element" rule (StatusLine's own
    // cursor, which is draw-phase-only) is exactly the discipline a
    // per-second recomposition of the whole shell's top row would violate.
    val clock by produceState(initialValue = clockTime(System.currentTimeMillis())) {
        while (true) {
            value = clockTime(System.currentTimeMillis())
            delay(CLOCK_POLL_MS)
        }
    }

    // Ticket 20: DRIVING is "a destination outside the shell chrome" (build
    // brief item 2) - no StatusLine, no tab row, no AssistantStrip. Read
    // here, once, above the Scaffold, rather than inside DrivingModeScreen
    // itself: the chrome this route hides belongs to LegionShell, not to any
    // one destination, and DrivingModeScreen has no way to reach into
    // Scaffold's own bottomBar/content slots from inside the NavHost. Mirrors
    // [LegionTabRow]'s own `currentBackStackEntryAsState` read below (was
    // [LegionHardKeyRow]'s, deleted 2026-09-01 calendar-home cutover),
    // which still runs (for its own highlight logic) on every OTHER route.
    val shellBackStackEntry by navController.currentBackStackEntryAsState()
    val isDrivingMode = shellBackStackEntry?.destination?.route == LegionRoute.DRIVING
    // Dumb phone mode (ADR 0062): on its HOME the list is the whole screen, so the status line and the
    // talk bar (an app drawer, a quiet toggle, settings) are not drawn. Other routes keep their chrome.
    val dumbApp = context.applicationContext as com.kevin.legion.MidnightApplication
    val dumbState by dumbApp.dumbMode.state.collectAsStateWithLifecycle()
    val digestState by dumbApp.dumb.digest.state.collectAsStateWithLifecycle()
    // The held-notification digest takes HOME over the moment the mode ends, until it is dealt with.
    val digestShowing = !dumbState.on && digestState.pending && digestState.entries.isNotEmpty()
    val isDumbHome = (dumbState.on || digestShowing) && shellBackStackEntry?.destination?.route == LegionRoute.HOME
    // Typeset (ADR 0081): the front page draws its own orb, so the shell's talk strip is not drawn on
    // it. The status line IS drawn, the same bar as on All apps (Kevin, 2026-11-10: "the same
    // horizontal bar as when i press all apps").
    val isTypesetHome = !isDumbHome && shellBackStackEntry?.destination?.route == LegionRoute.HOME

    // Fixed on-device 2026-09-01: a generated view built for a question asked on METERS was
    // surviving navigation to CALENDAR, painting over the month grid and eating the tap meant to
    // dismiss it (see `GeneratedViewHost.kt`'s own doc for the full defect). [GeneratedViewHost]
    // has no way to know the CALLER navigated away - it only reads [GeneratedViewController]'s
    // payload - so the clear lives here, keyed on the route itself, the same "above the NavHost"
    // placement [shellBackStackEntry] already uses for its own cross-destination reads. Keyed on
    // the route STRING, not on `shellBackStackEntry` itself, so a `launchSingleTop` re-entry into
    // the same route (which produces a new backstack entry object) does not spuriously dismiss a
    // view someone just opened.
    LaunchedEffect(shellBackStackEntry?.destination?.route) {
        GeneratedViewController.dismiss()
        // Answer cards cover every route but HOME. Going somewhere else (Apps, the gear, an alarm,
        // the trip bar) puts them away, or that screen would open under them: a dead tap. Coming
        // back to HOME keeps them, as the Home key must (ADR 0081).
        if (shellBackStackEntry?.destination?.route != LegionRoute.HOME) {
            com.kevin.legion.assistant.cards.ConversationCards.dismiss()
        }
    }

    // fleetSweepActive REMOVED (home-launcher ticket 02, ADR 0051). Mission-control ticket 07's
    // uplink sweep ("the cursor yields") reported up through this boolean so [StatusLine]'s shell
    // cursor could go solid while FLEET's own ambient sweep was running - see FleetScreen.kt's own
    // `onSweepActiveChanged` doc for the full mechanism. The soft-Material [StatusLine] this ticket
    // ships has no blinking cursor left to yield (see that composable's own doc), so nothing reads
    // this boolean any more; [FleetScreen]'s `onSweepActiveChanged` parameter still exists and still
    // defaults to a no-op, unaffected by this - see the `FleetScreen(...)` call site below.

    // Outer Box, not the Scaffold directly, so [GlanceCardOverlay] can be drawn
    // LAST - on top of the Scaffold's bottom bar and whatever destination is
    // showing - rather than occupying a slot inside the layout flow. Boot is
    // a full-screen takeover (ticket 04 answer #1), not a panel.
    // exposeTestTags: test tags reach uiautomator as resource-ids (phone-verify ticket 04).
    Box(Modifier.fillMaxSize().exposeTestTags()) {
        // DeckBezel REMOVED (home-launcher ticket 02, ADR 0051). It was the one global
        // mission-control frame, wired here by mission-control ticket 14 ("the whole Scaffold -
        // content AND the pinned status line / Alfred strip / hard-key row inside it - sits
        // inside ONE DeckBezel, drawn once at shell level"). Ticket 01's resolution retires it
        // along with the rest of the mission-control chrome ("the mission-control bezel goes, so
        // home is not framed in the old look") - see `ui/common/DeckPanels.kt`'s own comment at
        // the deleted composable's old location for the rest of the history. `Scaffold` now sits
        // directly in this outer [Box]; [isDrivingMode] still gates nothing here (it never gated
        // the bezel either - only the StatusLine/bottomBar carve-outs below do, ticket 20's own,
        // earlier ruling).
        //
        // Insets: this app is NOT edge-to-edge (`themes.xml` sets opaque
        // `android:statusBarColor`/`android:navigationBarColor`, and there is
        // no `enableEdgeToEdge`/`WindowCompat` call anywhere in the tree -
        // grep-confirmed) and `targetSdk` is 34, below the API 35 level where
        // Android starts enforcing edge-to-edge regardless. So the system
        // status bar (with the notch) and the 3-button nav bar are drawn by
        // Android OUTSIDE this Compose tree entirely, in their own opaque
        // bars - nothing here needs its own `windowInsetsPadding` to stay clear of them.
        Scaffold(
            // Explicit fillMaxSize (2026-08-14 fix, coordinator-reported defect against the OLD
            // DeckBezel-wrapped shell - kept because the same reasoning still applies to the outer
            // [Box] above, DeckBezel or not): without this, Scaffold - given only BOUNDED/loose
            // constraints by a Box, since Box does not force a child to fill unless the child asks
            // to - sizes itself by its own content (bottomBar height + NavHost's wrapped height)
            // rather than by the space actually available, so the bottomBar (AssistantStrip) would
            // render at its own natural height instead of where Scaffold's own layout expects it.
            // Confirmed on-device against the DeckBezel-wrapped shell in 2026-08-14: the hard-key
            // row's own opaque background painted directly over the bezel's bottom line, reading as
            // the frame passing behind the keys.
            modifier = Modifier.fillMaxSize(),
            // Push-to-talk lives ALONE in the bottom bar as of the 2026-09-01 calendar-home cutover
            // - [LegionHardKeyRow] (five tab keys underneath it) is DELETED, not just moved: Kevin's
            // ruling put the new three-way tab switch at the TOP of the shell, directly under
            // [StatusLine] (see that switch's own call site below), specifically so the bottom stays
            // AssistantStrip's alone. [AssistantStrip] itself no longer occupies zero space when the
            // assistant is off - see its own doc comment for the quiet "assistant off" row that
            // replaces the old early return, so a bottom bar that could previously vanish entirely
            // never does; a primary surface (push-to-talk) disappearing was never a want, it was
            // just what an unconfigured toggle used to do by default.
            //
            // Renders nothing at all on DRIVING (ticket 20) - same "occupies zero space" shape this
            // slot already had.
            bottomBar = {
                // Matrix mode's own talk bar under Matrix HOME, its text screens and All apps (all
                // on the HOME route), so push-to-talk follows across Matrix screens the way the strip
                // follows across the rest (Kevin, 2026-10-27). The digest screen keeps no bar.
                if (!isDrivingMode && isDumbHome && dumbState.on) {
                    com.kevin.legion.ui.dumb.MatrixTalkBar(onOpenSettings = {
                        navController.navigate(LegionRoute.SETTINGS) { launchSingleTop = true }
                    })
                } else if (!isDrivingMode && !isDumbHome && !isTypesetHome) {
                    // SoftTheme wraps only this call (home-launcher ticket 02, ADR 0051) - the
                    // talk bar is shell chrome, converted along with StatusLine below; the NavHost
                    // content beside it stays on [LegionTheme] until its own ticket.
                    SoftTheme {
                        AssistantStrip(onOpenSettings = {
                            navController.navigate(LegionRoute.SETTINGS) { launchSingleTop = true }
                        })
                    }
                }
            },
        ) { innerPadding ->
            // The StatusLine is mounted HERE, once, above the NavHost - not
            // inside any one destination's own composable - so every screen
            // in the NavHost below shows it (ticket 13's build brief) without
            // any of the nine data-surface screen files changing. The Column
            // absorbs Scaffold's own innerPadding (system bars, the bottom
            // bar's measured height) exactly as the bare NavHost used to;
            // NavHost itself now just weights to fill what's left under the
            // status line instead of taking the whole padded area.
            //
            // Skipped on DRIVING (ticket 20 build brief item 2: "full-bleed
            // ground color, NO status line") - innerPadding still applies
            // (with an empty bottomBar it collapses to just the system bars),
            // so DrivingModeScreen still respects the status/nav bar insets,
            // it just never draws the SYNC/OBD/KEY/clock row above itself.
            Column(Modifier.padding(innerPadding).fillMaxSize()) {
                // The SETUP stamp is the app's only way into settings/ - see StatusLine's own
                // doc for the closed loop it breaks. Absent on DRIVING along with the rest of
                // the status line, which is correct: nothing about driving mode should invite
                // you into a settings tree.
                if (shellShowsStatusLine(isDrivingMode = isDrivingMode, isDumbHome = isDumbHome)) {
                    // SoftTheme wraps only this call (home-launcher ticket 02, ADR 0051).
                    SoftTheme {
                        StatusLine(
                            synced = shellStatus.parts.synced,
                            obdConnected = shellStatus.parts.obdConnected,
                            clock = clock,
                            onOpenSettings = {
                                navController.navigate(LegionRoute.SETTINGS) { launchSingleTop = true }
                            },
                            // Home-launcher ticket 07: the gear is a dropdown, "Phone settings" beside
                            // "LEGION settings". A failed start is said in words, never a dead tap.
                            onOpenPhoneSettings = {
                                com.kevin.legion.ui.common.startPhoneSettings(context)?.let {
                                    android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show()
                                }
                            },
                            // ADR 0050: the app drawer is reachable from the header on every screen.
                            onOpenApps = {
                                navController.navigate(LegionRoute.APPS) { launchSingleTop = true }
                            },
                            quietOn = quietOn,
                            onToggleQuiet = {
                                val result = com.kevin.legion.quiet.QuietMode.toggle(context)
                                if (result is com.kevin.legion.quiet.QuietMode.Result.Refused) {
                                    // Said in words, never a dead tap. Missing access: take him there.
                                    android.widget.Toast.makeText(context, result.message, android.widget.Toast.LENGTH_LONG).show()
                                    if (result.message == com.kevin.legion.quiet.QuietMode.NEEDS_ACCESS) {
                                        context.startActivity(
                                            android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }
                                quietOn = com.kevin.legion.quiet.QuietMode.isOn(context)
                            },
                            // The key clause is never hidden by an alarm - see [StatusLine]'s doc.
                            keyLabel = shellStatus.parts.keyLabel,
                            alarmCount = shellStatus.alarmCount,
                            // Lands a tapped alarm on the day its reminder belongs to - CALENDAR,
                            // not HOME, since home-launcher ticket 03 gave HOME its own tile grid
                            // and moved the day view (and its alarm-tag rendering) onto its own
                            // route again.
                            onOpenAlarm = { navController.navigate(LegionRoute.CALENDAR) { launchSingleTop = true } },
                            onOpenClaude = { claudeSheetOpen = true },
                            claudeRunning = claudeSummary?.running ?: 0,
                        )
                    }
                    // [LegionTabRow] DELETED 2026-09-10 (one-home ticket 03b, on ticket 01's
                    // resolution). It switched between two tabs; METERS is gone, and a row
                    // containing one always-selected label is not a navigation control - it is a
                    // heading that costs 56dp on every screen and does nothing when tapped. HOME is
                    // the app now, and the drill-downs are reached by tapping the row that
                    // summarises them, exactly as they were reached from METERS.
                }
                // A trip keeps running when its screen is left (Home press, Back); this is the way
                // back. Absent on the nav screen itself and when nothing is guiding.
                com.kevin.legion.ui.navigation.TripReturnBar(
                    onNavScreen = shellBackStackEntry?.destination?.route == LegionRoute.NAVIGATE_PATTERN,
                    onOpen = { navController.navigate(LegionRoute.NAVIGATE) { launchSingleTop = true } },
                )
                // mapbox-nav ticket 10: the two ways other screens open the nav screen.
                val navEntryPoints = remember(navController) {
                    com.kevin.legion.ui.navigation.NavEntryPoints(
                        open = { navController.navigate(LegionRoute.NAVIGATE) },
                        openFor = { label -> navController.navigate(LegionRoute.navigateTo(label)) },
                    )
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                NavHost(
                    navController = navController,
                    // HOME is the start destination - **CORRECTED home-launcher ticket 03**: this
                    // used to say CALENDAR (the 2026-09-01 calendar-home cutover folded that screen
                    // into the `home` route). Ticket 03 split [LegionRoute.CALENDAR] back off HOME
                    // once HOME got its own tile-grid content (ADR 0050/0051) - [LegionRoute.HOME]
                    // is still the constant this NavHost opens to, but the composable behind it is
                    // `ui/home/HomeScreen.kt` now, not `ui/CalendarScreen.kt`. Was TODAY from the
                    // 2026-08-07 brief (itself a supersession of FLEET under ticket 07's original
                    // four-tab shape); cutover 5 (`docs/architecture/cutover5-2026-08-24.md`)
                    // briefly made the widget pager (DASHBOARD) the start destination instead,
                    // REVERTED 2026-08-25 - see that doc's postscript. See LegionRoute's doc
                    // comment for the full route map/history.
                    startDestination = LegionRoute.HOME,
                    modifier = Modifier.fillMaxSize(),
                    // Command-center ticket 14: one fade-through, defined once here, no per-route
                    // override anywhere below. `LegionMotion.ROUTE_FADE_MS`/`STANDARD_EASING` are
                    // the same tokens every other motion consumer in the app reads, so a route
                    // switch and (say) a Deck pane's entrance share one timing feel rather than
                    // drifting apart. All four slots (enter/exit for a forward navigation,
                    // popEnter/popExit for the back button) get the identical fade - a
                    // "fade-through", not a directional slide, since LEGION's routes are siblings
                    // under one bottom nav, not a drilldown stack that wants a sense of depth.
                    enterTransition = { fadeIn(tween(LegionMotion.ROUTE_FADE_MS, easing = LegionMotion.STANDARD_EASING)) },
                    exitTransition = { fadeOut(tween(LegionMotion.ROUTE_FADE_MS, easing = LegionMotion.STANDARD_EASING)) },
                    popEnterTransition = { fadeIn(tween(LegionMotion.ROUTE_FADE_MS, easing = LegionMotion.STANDARD_EASING)) },
                    popExitTransition = { fadeOut(tween(LegionMotion.ROUTE_FADE_MS, easing = LegionMotion.STANDARD_EASING)) },
                ) {
            // The widget pager, hosted as an ordinary NavHost destination (cutover 5) - see
            // WidgetPagerRoot's own doc comment for what onOpenRoute carries out to (a per-aspect
            // legacy screen from each aspect page's OPEN FULL SCREEN button). Demoted from HOME to
            // an opt-in surface 2026-08-25 - reached only from TODAY's own "DASHBOARD" button now,
            // never a hard key or the start destination. WidgetPagerActivity, the debug-only
            // Activity this composable used to live behind exclusively, stays deleted - see the
            // manifest's own comment at the point its <activity> entry used to be.
            composable(LegionRoute.DASHBOARD) {
                WidgetPagerRoot(onOpenRoute = { route -> navController.navigate(route) { launchSingleTop = true } })
            }
            // HOME (home-launcher ticket 03, ADR 0050/0051): the today card + 2x4 tile grid, under
            // `SoftTheme` - the one screen this ticket converts besides the shell chrome ticket 02
            // already did. `ui/CalendarScreen.kt` no longer renders here; see [LegionRoute.CALENDAR]
            // just below for where it moved.
            composable(LegionRoute.HOME) {
                // Whatever HOME's calendar last asked the day view or Lists to open is spent once HOME
                // is showing again; a stale pick must not beat a later notification deep link.
                LaunchedEffect(Unit) {
                    homeDayPick = null
                    homeListPick = null
                }
                // As the home app, Back on HOME does nothing: there is nowhere behind the home
                // screen to go. As an ordinary app it still exits (ADR 0050).
                androidx.activity.compose.BackHandler(enabled = isDefaultHome) {}
                // mapbox-nav: HOME's Maps button opens LEGION's own nav screen (ADR 0054), reached
                // through the same local as Fleet's Navigate row.
                androidx.compose.runtime.CompositionLocalProvider(
                    com.kevin.legion.ui.navigation.LocalNavEntryPoints provides navEntryPoints,
                ) {
                  if (dumbState.on) {
                    // Dumb phone mode swaps HOME's content for the short list (ADR 0062).
                    com.kevin.legion.ui.dumb.DumbHome(
                        onOpenMaps = { navController.navigate(LegionRoute.NAVIGATE) { launchSingleTop = true } },
                        onOpenSettings = {
                            navController.navigate(LegionRoute.SETTINGS_DUMB_MODE) { launchSingleTop = true }
                        },
                    )
                  } else if (digestShowing) {
                    com.kevin.legion.ui.dumb.DumbDigest()
                  } else {
                    com.kevin.legion.ui.home.HomeScreen(
                        clock = clock,
                        onOpenApps = { navController.navigate(LegionRoute.APPS) { launchSingleTop = true } },
                        onOpenSettings = { navController.navigate(LegionRoute.SETTINGS) { launchSingleTop = true } },
                        onOpenClock = {
                            context.startActivity(com.kevin.legion.ui.clock.ClockActivity.intent(context))
                        },
                        // Round 5 + Typeset: the front page's Field line opens the one Field screen
                        // (compass, GPS, grid, sun and moon), the way Clock opens its own window.
                        onOpenField = {
                            context.startActivity(com.kevin.legion.ui.field.FieldActivity.intent(context))
                        },
                        onOpenCalendar = { navController.navigate(LegionRoute.CALENDAR) { launchSingleTop = true } },
                        onOpenLists = { navController.navigate(LegionRoute.CHECKLISTS) { launchSingleTop = true } },
                        onOpenMoney = { navController.navigate(LegionRoute.MONEY) { launchSingleTop = true } },
                        onOpenBody = { navController.navigate(LegionRoute.BODY) { launchSingleTop = true } },
                        // A card's Open link to a screen the front page has no button for.
                        onOpenRoute = { route -> navController.navigate(route) { launchSingleTop = true } },
                        onOpenFleet = { navController.navigate(LegionRoute.FLEET) { launchSingleTop = true } },
                        onOpenRecordings = {
                            navController.navigate(LegionRoute.SETTINGS_VOICE_NOTES) { launchSingleTop = true }
                        },
                        onOpenNews = { navController.navigate(LegionRoute.NEWS) { launchSingleTop = true } },
                        // "Reports" is the ASK screen (ticket 01's resolution: "Reports is the ASK
                        // screen, the closed-enum builder over ledger and pantry").
                        onOpenReports = { navController.navigate(LegionRoute.ASK) { launchSingleTop = true } },
                        onOpenMedia = {
                            navController.navigate(LegionRoute.SETTINGS_SPOTIFY_MEDIA) { launchSingleTop = true }
                        },
                        // One-home ticket 11: the calendar's rows and its Lists sheet. A tapped
                        // reminder opens that day's view with its edit dialog (the same highlight
                        // path a notification tap uses); everything else opens the day.
                        onOpenDay = { day, reminderId ->
                            homeDayPick = nextHomeDayPick(homeDayPick, day, reminderId)
                            navController.navigate(LegionRoute.CALENDAR) { launchSingleTop = true }
                        },
                        onOpenList = { checklistId ->
                            homeListPick = checklistId
                            navController.navigate(LegionRoute.CHECKLISTS) { launchSingleTop = true }
                        },
                        // Control room (1122): Controls' "Claude sessions" and the home line open it.
                        onOpenClaudeSession = {
                            navController.navigate(LegionRoute.CONTROL_ROOM) { launchSingleTop = true }
                        },
                        onOpenGrades = { navController.navigate(LegionRoute.GRADES) { launchSingleTop = true } },
                        // Household-finance ticket 13: a Money panel bar opens that category's
                        // transactions, through the same pending-category hand-off Money reads.
                        onOpenMoneyCategory = { category ->
                            pendingMoneyCategory = category
                            pendingMoneyCategoryNonce++
                            navController.navigate(LegionRoute.MONEY) { launchSingleTop = true }
                        },
                        onPlayTetris = { userId ->
                            navController.navigate(
                                if (userId == null) LegionRoute.TETRIS else LegionRoute.tetrisInvite(userId),
                            ) { launchSingleTop = true }
                        },
                    )
                  }
                }
            }
            // CALENDAR (home-launcher ticket 03): the month grid + day view, split back off HOME
            // now that HOME has its own content again - see [LegionRoute.CALENDAR]'s own doc
            // comment. A drill-down like every other screen under [LegionTheme], `DeckScreenHeader`
            // and all - not the start destination any more.
            composable(LegionRoute.CALENDAR) {
                CalendarScreen(
                    highlightItemId = calendarHighlightId(homeDayPick, openItemId),
                    highlightItemNonce = calendarHighlightNonce(homeDayPick, openItemNonce),
                    onBack = { navController.popBackStack() },
                    initialDayStart = homeDayPick?.dayStart,
                )
            }
            // The Ask hands path's own route (one-home ticket 02, ADR 0035) - see
            // `ui/ask/AskScreen.kt`. Reached from the "Ask" row `ui/HomeMeterBands.kt` renders on
            // HOME, never from Settings and never as a pane welded onto HOME's own scroll (ticket
            // 01's resolution).
            composable(LegionRoute.APPS) {
                com.kevin.legion.ui.apps.AppsScreen()
            }
            composable(LegionRoute.ASK) {
                com.kevin.legion.ui.ask.AskScreen(onBack = { navController.popBackStack() })
            }
            // The news feed's own route (one-home ticket 07, ticket 06 resolution point 4) - see
            // `ui/news/NewsScreen.kt`. Reached from the "News" row `ui/HomeMeterBands.kt` renders
            // on HOME, which no longer renders `NewsDigestCard` inline (it moved inside this
            // screen, unmodified).
            composable(LegionRoute.NEWS) {
                com.kevin.legion.ui.news.NewsScreen(onBack = { navController.popBackStack() })
            }
            // [LegionRoute.METERS] and `ui/MetersScreen.kt` DELETED 2026-09-10 (one-home ticket
            // 03b). Its capabilities were not dropped - ticket 02 rehomed every one of them first,
            // which is why those were two tickets: the ASK picker to [LegionRoute.ASK], the
            // newsletters card and AreaCard to HOME, the breach/hero functions to
            // `ui/MeterReadings.kt`, and the meter rows themselves to `ui/HomeMeterBands.kt` under
            // the day view. Nothing here is a route any more, so nothing needs a registration.
            // `ui/TodayScreen.kt`, its composable(LegionRoute.TODAY) registration, and the TODAY
            // route constant were all deleted 2026-09-01 (one-today ticket 07) - every survivor on
            // that screen had a live caller and a real reason to exist, so each was rehomed rather
            // than dropped: the agenda hero and INTAKE/BIO/LOG/CRED/FLEET half-tiles had already
            // moved to CalendarScreen/MetersScreen in the calendar-home cutover; this ticket rehomed
            // the remaining six (GoalChecklistPanel -> CalendarScreen's day view,
            // weather/AreaCard/newsletters/MediaMiniBar -> MetersScreen, the DASHBOARD button ->
            // a Settings row, onOpenAlarm's target -> CALENDAR, just below). See [LegionRoute]'s own
            // class doc for the full route lineage.

            composable(LegionRoute.BODY) {
                BodyScreen(onBack = { navController.popBackStack() })
            }

            // composable(LegionRoute.NOTES) { NotesScreen(...) } DELETED one-today ticket 10
            // slice C, 2026-09-05 - both the route and the screen are gone; see
            // `ui/CalendarScreen.kt`'s own file doc comment for where the notification-tap deep
            // link and the reminder editor it opened both landed instead.

            composable(LegionRoute.FLEET) {
                // Ticket 18: FLEET absorbed TELEMETRY as an in-screen drilldown off the
                // UPLINK panel (ticket 09 answer §1) - FleetScreen no longer takes an
                // onOpenTelemetry callback at all, see FLEET_TELEMETRY's own comment below
                // for where the old nav entry point now lands.
                // mapbox-nav ticket 10: the Navigate row and a saved place's Navigate action reach the
                // nav screen through this local (see NavEntryPoints for why not a parameter).
                androidx.compose.runtime.CompositionLocalProvider(
                    com.kevin.legion.ui.navigation.LocalNavEntryPoints provides navEntryPoints,
                ) {
                    FleetScreen(
                        onOpenPlaces = { navController.navigate(LegionRoute.FLEET_PLACES) },
                        onOpenCars = { navController.navigate(LegionRoute.FLEET_CARS) },
                        onBack = { navController.popBackStack() },
                        // Ticket 20: the UPLINK panel's DRIVE MODE row, inert since ticket 18,
                        // gets its click wired here - ticket 11 answer §1's OFFER, never auto.
                        onOpenDrivingMode = { navController.navigate(LegionRoute.DRIVING) { launchSingleTop = true } },
                        // onSweepActiveChanged no longer wired here (home-launcher ticket 02) - it used
                        // to feed `fleetSweepActive` above, which only ever fed [StatusLine]'s retired
                        // `cursorSolid`. FleetScreen's own parameter still defaults to a no-op, so this
                        // is unaffected on FleetScreen's side - see that parameter's own doc comment,
                        // still accurate about what it reports, just unread now.
                    )
                }
            }
            // Ticket 20: full-bleed, no shell chrome (see isDrivingMode above) - a plain
            // popBackStack covers both exit paths DrivingModeScreen itself drives (the
            // EXIT key, and the automatic exit when ObdBluetoothManager.isConnected drops).
            composable(LegionRoute.DRIVING) {
                DrivingModeScreen(onExit = { navController.popBackStack() })
            }
            composable(LegionRoute.FLEET_PLACES) {
                androidx.compose.runtime.CompositionLocalProvider(
                    com.kevin.legion.ui.navigation.LocalNavEntryPoints provides navEntryPoints,
                ) {
                    SavedPlacesScreen(
                        onBack = { navController.popBackStack() },
                        onOpenConditions = {
                            navController.navigate(LegionRoute.CONDITIONS) { launchSingleTop = true }
                        },
                    )
                }
            }
            // Round 5 (conditions): rivers, alerts, storms, roads and fire from the engine's
            // check_conditions; reached from Saved places and from a severe-alert notification.
            composable(LegionRoute.CONDITIONS) {
                com.kevin.legion.ui.conditions.ConditionsScreen(onBack = { navController.popBackStack() })
            }
            composable(LegionRoute.FLEET_CARS) {
                CarsScreen(onBack = { navController.popBackStack() })
            }
            // Ticket 18: FLEET's UPLINK panel now opens this exact composable as an
            // in-screen drilldown (no nav hop) - see ui/FleetScreen.kt's file doc. This route
            // stays wired to the SAME [TelemetryScreen] rather than being deleted, so an old
            // EXTRA_ROUTE deep link (grep-confirmed 2026-08-08: none exist today, but the
            // route itself is public API on MainActivity per its own doc comment) still lands
            // on real content instead of a 404. onBack pops the nav stack here (this is a
            // route, not the in-screen drilldown's `onBack = { drilldown = null }`).
            composable(LegionRoute.FLEET_TELEMETRY) {
                TelemetryScreen(onBack = { navController.popBackStack() })
            }

            // Household-finance ticket 14: ONE Money view, swiping between months. More > Money,
            // Money details and the statements screen are all this view now, so both routes land
            // on it and nothing dead-ends. Its drilldowns (a category, categorize, quarantine,
            // budget details) are LedgerScreen's own, unchanged.
            // One loop, so the two routes cannot drift apart.
            for (moneyRoute in listOf(LegionRoute.MONEY, LegionRoute.MONEY_DETAILS)) composable(moneyRoute) {
                LedgerScreen(
                    // A grocery receipt is a purchase (2026-08-07 brief) - the
                    // pantry read screen moved under Money as a reachable
                    // sub-route rather than staying its own tab.
                    onOpenGroceries = { navController.navigate(LegionRoute.MONEY_PANTRY) },
                    onBack = { navController.popBackStack() },
                    openCategory = pendingMoneyCategory,
                    openCategoryNonce = pendingMoneyCategoryNonce,
                    onCategoryDrilldownConsumed = { pendingMoneyCategoryNonce = 0 },
                )
            }
            // MONEY_IMPORT/LedgerImportScreen deleted - backend-erp ticket 25 ("statement
            // ingestion leaves the phone entirely"). Bank statements are ingested by the web app
            // now; the phone only ever shows `ledger_transactions`, never writes to it from a file.

            composable(LegionRoute.MONEY_PANTRY) {
                PantryScreen(
                    onOpenImport = { navController.navigate(LegionRoute.MONEY_PANTRY_IMPORT) },
                    onBack = { navController.popBackStack() },
                )
            }
            composable(LegionRoute.MONEY_PANTRY_IMPORT) {
                PantryImportScreen(onBack = { navController.popBackStack() })
            }

            composable(LegionRoute.SETTINGS) {
                SettingsScreen(
                    onOpenAssistant = { navController.navigate(LegionRoute.SETTINGS_ASSISTANT) },
                    onOpenProactiveSpeech = { navController.navigate(LegionRoute.SETTINGS_PROACTIVE_SPEECH) },
                    onOpenConnections = { navController.navigate(LegionRoute.SETTINGS_CONNECTIONS) },
                    onOpenDataPrivacy = { navController.navigate(LegionRoute.SETTINGS_DATA_PRIVACY) },
                    onOpenPermissionsDiagnostics = { navController.navigate(LegionRoute.SETTINGS_PERMISSIONS_DIAGNOSTICS) },
                    onOpenVoiceGuide = { navController.navigate(LegionRoute.SETTINGS_HELP) },
                    onOpenDumbMode = { navController.navigate(LegionRoute.SETTINGS_DUMB_MODE) },
                    onOpenUpdates = { navController.navigate(LegionRoute.SETTINGS_UPDATES) },
                    onOpenWhatsNew = { navController.navigate(LegionRoute.SETTINGS_WHATS_NEW) },
                    onOpenCarLink = { navController.navigate(LegionRoute.SETTINGS_CAR_LINK) },
                    // The widget pager's own hands path (rehomed from the deleted
                    // `ui/TodayScreen.kt`'s "DASHBOARD" button, one-today ticket 07).
                    onOpenDashboard = { navController.navigate(LegionRoute.DASHBOARD) { launchSingleTop = true } },
                )
            }
            // The five subscreens (command-center ticket 02) - each takes only the granular
            // callbacks its own moved rows need, wired straight to the same destinations the old
            // monolith's rows opened.
            composable(LegionRoute.SETTINGS_ASSISTANT) {
                com.kevin.legion.ui.settings.AssistantSettingsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenCompanions = { navController.navigate(LegionRoute.SETTINGS_COMPANIONS) },
                    onOpenPlaybooks = { navController.navigate(LegionRoute.SETTINGS_PLAYBOOKS) },
                    onOpenVoiceGuide = { navController.navigate(LegionRoute.SETTINGS_HELP) },
                    onOpenWakeTuning = { navController.navigate(LegionRoute.SETTINGS_WAKE_TUNING) },
                )
            }
            composable(LegionRoute.SETTINGS_UPDATES) {
                com.kevin.legion.ui.settings.UpdatesScreen(onBack = { navController.popBackStack() })
            }
            composable(LegionRoute.SETTINGS_WHATS_NEW) {
                com.kevin.legion.ui.settings.WhatsNewScreen(onBack = { navController.popBackStack() })
            }
            composable(LegionRoute.SETTINGS_CAR_LINK) {
                com.kevin.legion.ui.settings.CarLinkScreen(onBack = { navController.popBackStack() })
            }
            composable(LegionRoute.SETTINGS_WAKE_TUNING) {
                com.kevin.legion.ui.settings.WakeTuningScreen(onBack = { navController.popBackStack() })
            }
            // "What can I do" (command-center ticket 09, ADR 0035's in-app hands-path guide) - see
            // LegionRoute.SETTINGS_HELP's own doc comment. No sub-routes, same shape as
            // SETTINGS_MEMORY/SETTINGS_PHONE just below.
            composable(LegionRoute.SETTINGS_HELP) {
                com.kevin.legion.ui.help.VoiceGuideScreen(onBack = { navController.popBackStack() })
            }
            composable(LegionRoute.SETTINGS_DUMB_MODE) {
                com.kevin.legion.ui.dumb.DumbModeSettingsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenHome = { navController.popBackStack(LegionRoute.HOME, inclusive = false) },
                )
            }
            composable(LegionRoute.SETTINGS_PROACTIVE_SPEECH) {
                com.kevin.legion.ui.settings.ProactiveSpeechScreen(
                    onBack = { navController.popBackStack() },
                    onOpenWatches = { navController.navigate(LegionRoute.SETTINGS_WATCHES) },
                )
            }
            // SETTINGS_BACKEND_MIGRATION/BackendMigrationScreen deleted 2026-09-03 (live-sync).
            // Every reconcile it hosted now runs automatically on foreground, so the screen's
            // only remaining job was letting someone trigger by hand what the app already does
            // by itself - and a page titled "Backend migration" after the migration is finished
            // is exactly the stale label this codebase keeps getting bitten by.
            // SETTINGS_LEDGER_REINGEST_DRY_RUN/ReingestDryRunScreen deleted - backend-erp ticket 25.
            // That dry run existed to check whether historical LOCAL statement files could recover
            // their reconciliation anchors; with ingestion moved to the web app there is no phone-
            // side statement history left to dry-run against.
            composable(LegionRoute.SETTINGS_CONNECTIONS) {
                com.kevin.legion.ui.settings.ConnectionsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenKeyScreen = { navController.navigate(LegionRoute.SETTINGS_KEY) },
                    onOpenGoogleAccess = { navController.navigate(LegionRoute.SETTINGS_GOOGLE) },
                    onOpenSpotify = { navController.navigate(LegionRoute.SETTINGS_SPOTIFY) },
                )
            }
            composable(LegionRoute.SETTINGS_DATA_PRIVACY) {
                com.kevin.legion.ui.settings.DataPrivacyScreen(
                    onBack = { navController.popBackStack() },
                    onOpenMemory = { navController.navigate(LegionRoute.SETTINGS_MEMORY) },
                    // onOpenVoiceNotes dropped 2026-09-04 - Recordings moved off this screen onto
                    // `ui/MetersScreen.kt`'s own RECORDINGS pane, see that pane's own call site
                    // below for the still-registered LegionRoute.SETTINGS_VOICE_NOTES navigation.
                )
            }
            composable(LegionRoute.SETTINGS_PERMISSIONS_DIAGNOSTICS) {
                com.kevin.legion.ui.settings.PermissionsDiagnosticsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenCarProbe = { navController.navigate(LegionRoute.SETTINGS_CAR_PROBE) },
                    onOpenDialer = { navController.navigate(LegionRoute.SETTINGS_PHONE) },
                )
            }
            composable(LegionRoute.SETTINGS_KEY) {
                KeyScreen(onBack = { navController.popBackStack() })
            }
            // The dial screen (command-center ticket 05, ADR 0035's hands path for `place_call`) -
            // see LegionRoute.SETTINGS_PHONE's own doc comment. Fully-qualified rather than a new
            // top-level import, same posture PermissionsDiagnosticsScreen just above already uses,
            // to keep this shared file's import block untouched while three other agents edit it.
            composable(LegionRoute.SETTINGS_PHONE) {
                com.kevin.legion.ui.phone.PhoneDialScreen(onBack = { navController.popBackStack() })
            }
            composable(LegionRoute.SETTINGS_COMPANIONS) {
                CompanionsScreen(onBack = { navController.popBackStack() })
            }
            // The GOOGLE row's destination (ticket 12) - one place to read the status of all
            // three Google grants. Drive's own action still opens SETTINGS_DRIVE_SYNC, which
            // keeps owning the actual connect/disconnect/backup flow.
            composable(LegionRoute.SETTINGS_GOOGLE) {
                GoogleAccessScreen(
                    onBack = { navController.popBackStack() },
                    onOpenDriveSync = { navController.navigate(LegionRoute.SETTINGS_DRIVE_SYNC) },
                )
            }
            composable(LegionRoute.SETTINGS_DRIVE_SYNC) {
                DriveSyncScreen(onBack = { navController.popBackStack() })
            }
            // Android Auto probe harness readout (`.scratch/android-auto/map.md` wave 1) -
            // see CarProbeScreen's own doc for why this exists at all.
            composable(LegionRoute.SETTINGS_CAR_PROBE) {
                CarProbeScreen(onBack = { navController.popBackStack() })
            }
            // mapbox-nav ticket 10 (ADR 0054): the navigation screen, replacing the spike. Fully qualified
            // for the same reason as the dial screen above. The optional `place` argument is a saved
            // place's Navigate action; it is resolved like typed text. Leaving this screen does NOT end
            // a trip (ticket 07), so a plain popBackStack is correct here.
            composable(
                LegionRoute.NAVIGATE_PATTERN,
                arguments = listOf(
                    androidx.navigation.navArgument(LegionRoute.NAVIGATE_PLACE_ARG) {
                        type = androidx.navigation.NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
            ) { entry ->
                com.kevin.legion.ui.navigation.NavScreen(
                    initialPlace = entry.arguments?.getString(LegionRoute.NAVIGATE_PLACE_ARG),
                    onBack = { navController.popBackStack() },
                    onOpenSetup = { navController.navigate(LegionRoute.SETTINGS_KEY) },
                )
            }
            // Built-in Tetris (retro-games ticket 06, ADR 0060): one screen, three ways in. Solo; an
            // invite to a household member; an existing match, which is where the invite
            // notification lands. Fully qualified like the nav screen above.
            composable(LegionRoute.TETRIS) {
                com.kevin.legion.ui.games.TetrisRoute(
                    mode = com.kevin.legion.ui.games.TetrisMode.Solo,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(
                LegionRoute.TETRIS_INVITE_PATTERN,
                arguments = listOf(
                    androidx.navigation.navArgument(LegionRoute.TETRIS_USER_ARG) {
                        type = androidx.navigation.NavType.StringType
                    },
                ),
            ) { entry ->
                com.kevin.legion.ui.games.TetrisRoute(
                    mode = com.kevin.legion.ui.games.TetrisMode.Invite(
                        entry.arguments?.getString(LegionRoute.TETRIS_USER_ARG).orEmpty(),
                    ),
                    onBack = { navController.popBackStack() },
                )
            }
            composable(
                LegionRoute.TETRIS_MATCH_PATTERN,
                arguments = listOf(
                    androidx.navigation.navArgument(LegionRoute.TETRIS_MATCH_ARG) {
                        type = androidx.navigation.NavType.StringType
                    },
                ),
            ) { entry ->
                com.kevin.legion.ui.games.TetrisRoute(
                    mode = com.kevin.legion.ui.games.TetrisMode.Match(
                        entry.arguments?.getString(LegionRoute.TETRIS_MATCH_ARG).orEmpty(),
                    ),
                    onBack = { navController.popBackStack() },
                )
            }
            // Playbook/memory build (2026-08-18): both are single-screen, no sub-routes of their
            // own - the list-to-editor drill-down inside PlaybookScreen is internal Compose state,
            // see LegionRoute.SETTINGS_PLAYBOOKS's own doc comment.
            composable(LegionRoute.SETTINGS_PLAYBOOKS) {
                PlaybookScreen(onBack = { navController.popBackStack() })
            }
            composable(LegionRoute.SETTINGS_MEMORY) {
                MemoryScreen(onBack = { navController.popBackStack() })
            }
            // Canvas grades (daily-loops ticket 03): the hands path for ask_engine's canvas_grades
            // and what_i_need tools.
            composable(LegionRoute.GRADES) {
                com.kevin.legion.ui.grades.GradesScreen(onBack = { navController.popBackStack() })
            }
            // Standing watches (ADR 0083): the `watch` voice tool's hands path.
            composable(LegionRoute.SETTINGS_WATCHES) {
                com.kevin.legion.ui.watches.WatchesScreen(onBack = { navController.popBackStack() })
            }
            // ui/voicenotes/VoiceNotesScreen.kt shipped with the voice-notes work but was never
            // given a route, so the four voice-note tools were voice-only in practice - the exact
            // shape ADR 0035 forbids ("a capability reachable only by voice is not finished").
            // Registered here 2026-09-01, same posture as SETTINGS_MEMORY above: a leaf screen with
            // no sub-routes, reached from Settings rather than owning a tab.
            composable(LegionRoute.SETTINGS_VOICE_NOTES) {
                VoiceNotesScreen(onBack = { navController.popBackStack() })
            }
            // One-today ticket 09 - the recurring-checklists management screen, reached from
            // MetersScreen's LISTS pane (not Settings) - see LegionRoute.CHECKLISTS's own doc.
            composable(LegionRoute.CHECKLISTS) {
                ChecklistsScreen(
                    initialChecklistId = homeListPick,
                    onBack = { navController.popBackStack() },
                    onOpenBought = { navController.navigate(LegionRoute.BOUGHT) { launchSingleTop = true } },
                )
            }
            // purchase-log ticket 08: the bought log, reached from the Lists page's top bar.
            composable(LegionRoute.BOUGHT) {
                BoughtScreen(onBack = { navController.popBackStack() })
            }
            // claude-session ticket 05: the Claude session screen, reached from HOME's More sheet.
            composable(LegionRoute.CLAUDE_SESSION) {
                com.kevin.legion.ui.claudesession.ClaudeSessionScreen(onBack = { navController.popBackStack() })
            }
            composable(LegionRoute.CONTROL_ROOM) {
                com.kevin.legion.ui.controlroom.ControlRoomScreen(
                    onBack = { navController.popBackStack() },
                    onOpenTasks = { navController.navigate(LegionRoute.CLAUDE_SESSION) { launchSingleTop = true } },
                )
            }
            // authOk/authNonce carry the browser round trip's outcome down from the exchange
            // effect above - see its own comment for why the exchange cannot live in this screen.
            composable(LegionRoute.SETTINGS_SPOTIFY) {
                SpotifyScreen(
                    onBack = { navController.popBackStack() },
                    authOk = spotifyAuthOk,
                    authNonce = spotifyAuthNonce,
                    onOpenMedia = { navController.navigate(LegionRoute.SETTINGS_SPOTIFY_MEDIA) },
                )
            }
            // The media control panel (command-center ticket 04) - now-playing, transport,
            // volume, queue, search-and-play, library browse. See LegionRoute.SETTINGS_SPOTIFY_MEDIA's
            // own doc for why it lives here rather than as a tab.
            composable(LegionRoute.SETTINGS_SPOTIFY_MEDIA) {
                MediaScreen(onBack = { navController.popBackStack() })
            }
                }
                // Alfred's answer cards take the screen between the StatusLine and the talk strip
                // on every route but HOME, which draws its own (Kevin, 2026-11-10: "like how midcon
                // dash does it"). Not while driving, and not on Matrix HOME, which has no cards.
                if (!isDrivingMode && !isDumbHome && !isTypesetHome) {
                    com.kevin.legion.ui.assistant.CardStageOverlay(onOpen = { where ->
                        val route = com.kevin.legion.ui.assistant.cardRoute(where)
                        navController.navigate(route) { launchSingleTop = true }
                    })
                }
                }
            }
        }
        // The brace that used to close DeckBezel's content lambda here is gone with it (home-
        // launcher ticket 02) - Scaffold's own closing brace, just above, is now the last one at
        // this nesting level.

        // Drawn LAST inside the outer Box (see its own comment above) so it
        // paints over the Scaffold - bottom bar, status line, and whatever
        // destination is currently showing - rather than taking a slot in
        // the layout flow.
        // Above the Scaffold so it paints over the bottom bar and the status
        // line rather than taking a slot in the layout flow. It used to be
        // ordered against BootOverlay; boot was dropped 2026-08-14 and this is
        // now the only overlay.
        GlanceCardOverlay()

        // Voice-called modals (ADR 0040, ticket "voice-called-modals") - a SIBLING to
        // GlanceCardOverlay, mounted beside it rather than folded into it. See
        // VoiceModalController's own doc for why one auto-dismiss policy cannot serve both an
        // ambient glance card and an interactive modal.
        VoiceModalHost(
            onOpenDay = { day, reminderId ->
                homeDayPick = nextHomeDayPick(homeDayPick, day, reminderId)
                navController.navigate(LegionRoute.CALENDAR) { launchSingleTop = true }
            },
        )

        // Generated views (`.scratch/one-today/issues/06-a-generated-view-for-niche-questions.md`)
        // - a third SIBLING beside the two above, for the same reason: its own dismiss policy
        // (explicit only, no timer - see GeneratedViewController's own doc comment).
        GeneratedViewHost()

        // The Claude task dialog and the header's Claude sheet (Kevin 2026-11-04), over any route.
        // The dialog waits out driving mode and appears after it (see ClaudeTaskModalHost).
        val openClaudeScreen = { navController.navigate(LegionRoute.CLAUDE_SESSION) { launchSingleTop = true } }
        if (claudeSheetOpen) {
            com.kevin.legion.ui.claudesession.ClaudeSessionsSheetHost(
                onDismiss = { claudeSheetOpen = false },
                onOpenAll = openClaudeScreen,
            )
        }
        com.kevin.legion.ui.claudesession.ClaudeTaskModalHost(onOpenAll = openClaudeScreen, suppressed = isDrivingMode)

        // A call to Alfred (2026-11-24) takes the whole screen for its duration, as a dialer does:
        // over every route, under the ring bar, and drawn only while a call is up ([CallLine]).
        SoftTheme { com.kevin.legion.ui.call.InCallOverlay() }

        // While anything rings (an alarm, a timer, an emergency alert), Stop is on top of every screen.
        val ringBarAt = Modifier.align(Alignment.TopCenter)
        SoftTheme { com.kevin.legion.ui.clock.RingStopBar(ringBarAt) }
    }
}

/**
 * Global StatusLine's left segment (cyberdeck-ui ticket 13): `SYNC`, `OBD`,
 * `KEY`, each a worded state, never colour-only (CLAUDE.md §4/§7).
 *
 * All three reads are cheap, synchronous, and on-device - no network call is
 * made here, matching the ticket's "read-only, no network ping" instruction:
 *  - **SYNC** reads [SyncCapability.syncAvailable] - Play Services present
 *    AND the driver has connected their own Drive. This is a CONNECTED/NOT
 *    CONNECTED signal, not a last-sync-succeeded signal - [SyncEngine] has no
 *    persisted "last sync outcome" today (`lastAutoSyncAt` is an in-memory,
 *    private, process-lifetime volatile, not a state anything durable can
 *    read), and inventing a stronger claim than "sync is connected" here
 *    would violate the same worded-truth discipline this line exists to
 *    surface. See this ticket's report for the follow-up this leaves open.
 *  - **OBD** reads [ObdBluetoothManager.isConnected] directly - a plain
 *    Boolean, not a Flow, so this function is re-invoked by the poll in
 *    [LegionShell] rather than observed.
 *  - **KEY** reads [GeminiKeyProvider.hasKey] - the same process-cached
 *    check the assistant and every LLM call path already uses; no key
 *    material is read or logged, only presence.
 */
private fun shellStatusLine(context: Context): ShellStatusLineParts {
    val sync = SyncCapability.syncAvailable(context)
    val obd = ObdBluetoothManager.isConnected
    val key = GeminiKeyProvider.hasKey()
    return formatShellStatusLine(sync, obd, key)
}

/**
 * What [StatusLine] needs (RESTRUCTURED home-launcher ticket 02, ADR 0051, from mission-control
 * ticket 04 build's `left`/`keySegment` string pair). The old shape carried two pre-FORMATTED
 * strings ("SYNC ON   OBD LINK", "KEY ARMED") because the mission-control row rendered fixed
 * monospace stamps; the soft row renders each state as its own worded [androidx.compose.material3.Text],
 * so this now carries the resolved BOOLEANS/labels instead and lets [StatusLine] decide the words -
 * see that composable's own doc for exactly what it says for each.
 *
 * [keyLabel] null means the key is armed - nothing to disclose, the same "healthy states are quiet"
 * posture [SoftColors]-styled surfaces use elsewhere. Non-null means there is something to say, and
 * [StatusLine] renders it unconditionally, alarm or not - preserving ticket 04 answer §6's "the key
 * segment survives an alarm" without needing the OLD replace-on-alarm mechanism to do it.
 */
data class ShellStatusLineParts(val synced: Boolean, val obdConnected: Boolean, val keyLabel: String?)

/**
 * The pure half of [shellStatusLine] - three already-resolved booleans in, [ShellStatusLineParts]
 * out, no [Context] read, so this is the piece that is actually unit-testable without an Android
 * runtime (see `ShellStatusLineTest.kt`). [shellStatusLine] itself stays impure on purpose: it is
 * the one place that reads [SyncCapability]/[ObdBluetoothManager]/[GeminiKeyProvider], and this
 * function's whole job is to not need to know how those three booleans were produced.
 */
internal fun formatShellStatusLine(syncOn: Boolean, obdConnected: Boolean, keyArmed: Boolean): ShellStatusLineParts =
    ShellStatusLineParts(
        synced = syncOn,
        obdConnected = obdConnected,
        keyLabel = if (keyArmed) null else "Key not set",
    )

/**
 * [LegionShell]'s combined status-line/alarm poll state (mission-control ticket 04 build, section
 * 4: "fold the quarantine count into the existing STATUS_POLL_MS poll... do not add a second
 * timer"). [alarmCount] is
 * [com.kevin.legion.ledger.LedgerController.quarantinedCount] - see that function's own doc, and
 * [com.kevin.legion.data.local.IngestedFileDao.countQuarantined]'s, for why this is the ALARM
 * tier's only source and why an active DTC is deliberately not a second one.
 */
private data class ShellStatus(val parts: ShellStatusLineParts, val alarmCount: Int)

/** [LegionShell]'s StatusLine left-segment poll interval - see [shellStatusLine]'s doc for why this is a poll, not a push. */
private const val STATUS_POLL_MS = 4_000L

/** [LegionShell]'s clock poll interval - once a minute, per this ticket's build brief, not once a second. */
private const val CLOCK_POLL_MS = 60_000L

// [HARD_KEYS]/[LegionHardKeyRow] DELETED 2026-09-01 (calendar-home cutover, Kevin verbatim:
// "retire the bottom headers like cred fleet etc"). [LegionTabRow] replaced it over a
// two-route [LegionRoute.TOP_LEVEL], moved to the TOP of the shell - and was itself DELETED
// 2026-09-10 (one-home ticket 03b) when METERS retired and TOP_LEVEL emptied.
//
// **Both deletions are the same shape and it is worth saying once.** A row that selects
// between N places stops being a control when N reaches one; keeping it would have left a
// permanently-lit label taking 56dp of every screen. `LegionRoute.TOP_LEVEL`, `topLevelOf`
// and `label` went with it - this row was their only production caller, grep-confirmed
// before deletion, the same way the six dead `label` branches were confirmed on 2026-09-01.

/** Which day HOME's calendar asked the day view to open, and the reminder to edit there, if any.
 * [nonce] ticks on every request so a repeat tap on the same row re-opens its dialog. */
private data class HomeDayPick(val dayStart: Long, val reminderId: Long?, val nonce: Int)

private fun nextHomeDayPick(previous: HomeDayPick?, day: java.time.LocalDate, reminderId: Long?) = HomeDayPick(
    dayStart = day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
    reminderId = reminderId,
    nonce = (previous?.nonce ?: 0) + 1,
)

/** HOME's pick wins over a notification deep link only while it is set; HOME clears it on return. */
private fun calendarHighlightId(pick: HomeDayPick?, openItemId: Long?): Long? = pick?.reminderId ?: openItemId

private fun calendarHighlightNonce(pick: HomeDayPick?, openItemNonce: Int): Int = pick?.nonce ?: openItemNonce

/**
 * Whether the shell draws its StatusLine above the route. Every route but DRIVING (ticket 20) and the
 * dumb-phone HOME (ADR 0062). The Typeset HOME gets it too, the same bar as on All apps (Kevin,
 * 2026-11-10); it once skipped it for a masthead and a quick line he did not recognise.
 */
internal fun shellShowsStatusLine(isDrivingMode: Boolean, isDumbHome: Boolean): Boolean =
    !isDrivingMode && !isDumbHome
