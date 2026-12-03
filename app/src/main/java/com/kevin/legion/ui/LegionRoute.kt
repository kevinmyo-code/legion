package com.kevin.legion.ui

/**
 * Every route in the single-activity shell.
 *
 * **RENAMED 2026-09-10: the [HOME] tab is what `CALENDAR` was.** Kevin: *"just everything on home
 * page (rename it from calendar)"*. The route string went `"calendar"` to `"home"` with it, so the
 * old one is carried in [LEGACY_DEEP_LINK_ROUTES] - a notification outlives the build that posted
 * it, and `navigate` throws on a route the graph does not have.
 * `.scratch/one-home/issues/03-calendar-becomes-home.md`. The screen itself did not change: it is
 * still `ui/CalendarScreen.kt`, still a month grid with a day view, and the file keeps its name
 * because it still renders a calendar - what stopped being true is that the TAB was called one.
 * **METERS was untouched by the RENAME and deleted hours later the same day** (ticket 03b, once
 * ticket 01 ruled and ticket 02 had rehomed everything living inside it). This paragraph said
 * "[METERS] is untouched here... this entry renamed one tab and did not remove the other", which was
 * true when written and false by the end of the day - see METERS' own tombstone below.
 *
 * **CORRECTED 2026-09-01, later the same day: down to TWO top-level tabs.** The "three top-level
 * tabs" paragraph immediately below is kept for its history, but [SETTINGS] came off `TOP_LEVEL`
 * again within hours of landing on it - Kevin, on seeing it running: *"setup is being duplicated.
 * keep the top right corner one and drop the one beside meters."* `TOP_LEVEL`'s own tombstone
 * has the full account.
 *
 * **Three top-level tabs as of the 2026-09-01 calendar-home cutover (Kevin, verbatim): "month grid
 * primary. tapping a day on the month opens up view B. C as another tab. retire the bottom headers
 * like cred fleet etc. those we tap through from view C the meters."** This SUPERSEDES the five-tab
 * shape below (itself a supersession of the original four - see that entry's own history, kept for
 * the same reason this one is): [HOME] is now the start destination (a month grid, with the
 * selected-day agenda as internal Compose state - "view B" - rather than a nav argument, same
 * convention this file's own doc comment already establishes below), [METERS] is the new "C" tab -
 * a dashboard of at-a-glance meters that tap THROUGH to [BODY]/[MONEY]/[FLEET]/[NOTES]/etc, which
 * is what "those we tap through from view C" means - and [SETTINGS] is unchanged. [MONEY],
 * [BODY], [FLEET], [NOTES] and every sub-route under them are **NOT deleted** - they stay registered
 * [NavHost] destinations, reachable as drill-downs from [METERS] and by every existing deep link
 * ([EXTRA_ROUTE], [ReminderAlarmReceiver], `onOpenAlarm`); they simply stop being tabs a driver
 * lands on directly. `TODAY` itself, and the `ui/TodayScreen.kt` it named, were deleted 2026-09-01
 * (one-today ticket 07) once every survivor it carried had a rehomed caller - [CalendarScreen]'s day
 * view (the plan checklist), [MetersScreen] (weather/area/newsletters/media), a Settings row
 * (the DASHBOARD button), and [HOME] itself (`onOpenAlarm`'s target).
 *
 * **Five top-level tabs, 2026-08-07 to 2026-09-01 (superseded above, kept for its own history)**
 * (was four - ticket 07's original resolution §5 shape is superseded below, not amended in
 * place, so the history stays readable): Today is now the START DESTINATION, Money absorbed the
 * old `ledger/` route wholesale plus pantry's import flow (a grocery receipt is a purchase), and
 * pantry's own read screen moved under Money as a reachable sub-route rather than a tab of its
 * own. Body is entirely new - workouts/meals/bodyweight had a backend and no UI before this.
 *
 * **Cutover 5 (`docs/architecture/cutover5-2026-08-24.md`) briefly made `dashboard/` the start
 * destination and HOME hard key's target; REVERTED 2026-08-25** (see that doc's postscript) -
 * Kevin field-tested the pager overnight and ruled "revert everything to classic". `today/` was the
 * start destination again, exactly as before cutover 5, until the 2026-09-01 calendar-home cutover
 * above made [HOME] the start destination instead, and one-today ticket 07 deleted `today/`
 * outright once its survivors were all rehomed (see above). `dashboard/` (the widget pager) STAYS IN
 * THE CODEBASE, reachable as an opt-in surface via a "Dashboard" row in [SETTINGS] (moved off
 * `today/`'s own now-deleted "DASHBOARD" button by that same ticket) - it is not deleted, only
 * demoted, so the pager/widgets/engine screens stay a hands path (ADR 0035) and the seven on-device
 * grid-feel rounds are not orphaned.
 *
 * ```
 * calendar/    <- start destination (2026-09-01); month grid + day view, no sub-routes
 * meters/      <- the third tab; taps through to money/body/fleet/notes/pantry
 * dashboard/   <- the widget pager; opt-in, reached from a Settings row
 * money/       + money/import        <- was ledger/import
 *              + money/pantry        <- was the `pantry` tab (PantryScreen), now a sub-route
 * body/
 * fleet/       + fleet/places        <- was SavedPlacesActivity
 *              + fleet/cars          <- the car roster / active-car picker
 *              + fleet/telemetry     <- recorded obd_samples history
 * settings/    + settings/key
 *              + settings/companions <- the companion's own name and voice (one persona, 2026-10-27)
 *              + settings/drive-sync <- Connect Google Drive (2026-08-03)
 *              + settings/spotify    <- Connect Spotify (2026-08-12)
 *              + settings/playbooks  <- edit advisor doctrine per topic (2026-08-18)
 *              + settings/memory     <- view/delete what the assistant remembers (2026-08-18)
 * ```
 *
 * Plain string constants rather than a sealed class with typed args: nothing
 * here takes a navigation argument, so a type-safe route hierarchy would be
 * ceremony with no payoff. Revisit if a sub-route ever needs one (e.g. "open
 * this specific saved place").
 */
object LegionRoute {
    /**
     * **RENAMED from `CALENDAR` ("calendar") on 2026-09-10** (Kevin: *"just everything on home page
     * (rename it from calendar)"*, `.scratch/one-home/issues/03-calendar-becomes-home.md`), and
     * **[CALENDAR] SPLIT BACK OFF THIS ROUTE 2026-09-27 (home-launcher ticket 03, ADR 0050/0051)**
     * once HOME got its own content again (ticket 01's own decision - a today card and a 2x4 tile
     * grid, `ui/home/HomeScreen.kt`). The paragraph below describing HOME as "a month grid with a
     * day view" is now stale in the way this file's own class doc warns about: that description
     * moved with the screen to [CALENDAR], and this route is a genuinely different composable now.
     * The old route string lives on in [LEGACY_DEEP_LINK_ROUTES] because notifications posted by an
     * older build outlive the build that posted them.
     *
     * The start destination as of the 2026-09-01 calendar-home cutover (Kevin, verbatim: "month
     * grid primary. tapping a day on the month opens up view B") - was
     * [com.kevin.legion.ui.CalendarScreen], now [com.kevin.legion.ui.home.HomeScreen]. No
     * sub-routes: HOME's own state (which tile is highlighted, its live flows) is internal Compose
     * state inside that screen, same convention every leaf route in this file already follows.
     * Replaced `TODAY` as `startDestination` and as the shell's HOME target; `TODAY` and the
     * screen it named were deleted outright 2026-09-01 (one-today ticket 07), once its survivors
     * were all rehomed - see this file's class doc.
     */
    const val HOME = "home"

    /**
     * **RETURNS as a live route (home-launcher ticket 03, ADR 0050/0051), splitting off [HOME]
     * again.** The 2026-09-10 rename above folded the month-grid-and-day-view screen INTO the
     * `home` route because HOME had no other content of its own at the time; ticket 01's decision
     * ("Home, is a launcher... a today card on top, then big tiles") gives HOME its own real
     * content, so the calendar screen (still [com.kevin.legion.ui.CalendarScreen], still unrenamed
     * for the same reason the 2026-09-10 doc gives - "it still renders a calendar") moves back to
     * its own route, reached from HOME's own Calendar tile and its today card, both landing here.
     * It is a drill-down now, `DeckScreenHeader`/`onBack` and all, same shape as every other
     * screen under [com.kevin.legion.ui.theme.LegionTheme] - never the start destination again.
     */
    const val CALENDAR = "calendar"

    // METERS ("meters") DELETED 2026-09-10, one-home ticket 03b. It was the "C" tab of the
    // 2026-09-01 calendar-home cutover (Kevin: "C as another tab... those we tap through from
    // view C the meters") and it lasted nine days. Kevin, 2026-09-10: *"thinking of retiring
    // meters page. just everything on home page"*.
    //
    // **Every capability on it was rehomed BEFORE the screen was deleted** (ticket 02, which
    // exists for exactly that reason): the ASK picker became [ASK], the newsletters card and
    // AreaCard moved to HOME, the breach and hero functions to `ui/MeterReadings.kt`, and the
    // meter rows to `ui/HomeMeterBands.kt`, rendered under HOME's day view. The drill-down
    // routes it tapped through to - [BODY], [MONEY], [FLEET], [MONEY_PANTRY], [CHECKLISTS] -
    // are untouched and still registered; they were never tabs, and deleting one would break
    // an EXTRA_ROUTE deep link.

    /**
     * The widget pager, `com.kevin.legion.ui.widgets.WidgetPagerRoot`, hosted as an ordinary
     * [composable] destination here rather than a second Activity. Cutover 5
     * (`docs/architecture/cutover5-2026-08-24.md`) briefly made this the [NavHost]'s
     * `startDestination` and the HOME hard key's target; **reverted 2026-08-25** after Kevin lived
     * with it overnight and ruled "revert everything to classic" - `today/` was the start destination
     * and HOME hard key's target again, until the 2026-09-01 calendar-home cutover made [HOME]
     * both instead. This route is NOT deleted: it stays reachable as an opt-in surface from a
     * "Dashboard" row in [SETTINGS] (moved off `today/`'s own now-deleted "DASHBOARD" button by
     * one-today ticket 07, 2026-09-01, when that screen was deleted), so the pager/widgets/generic
     * engine screens remain a hands path (ADR 0035) rather than orphaned code.
     */
    const val DASHBOARD = "dashboard"

    const val BODY = "body"

    // NOTES ("notes") DELETED one-today ticket 10 slice C, 2026-09-05 - it named the sixth
    // top-level destination (`.scratch/notes-lists-calendar/issues/07-where-it-lives.md`'s Answer,
    // 2026-08-07), `ui/NotesScreen.kt`, itself deleted with this slice ("everything is a checklist
    // now": a dateless open reminder migrated onto a "Todo" checklist,
    // `notes/ReminderChecklistMigration.kt`, and a dated/place-triggered/repeating reminder is
    // edited from [HOME]'s own day view instead - see `ui/CalendarScreen.kt`'s own file doc
    // comment). Every former caller ([com.kevin.legion.service.ReminderAlarmReceiver]'s
    // notification deep link, `ui/widgets/WidgetPagerScreen.kt`'s `legacyRouteForAspect`,
    // `ui/MetersScreen.kt`'s now-deleted "Persistent list" row) is repointed at [HOME].

    /**
     * Recurring checklists (`.scratch/one-today/issues/09-a-list-you-tick-every-day.md`) - see
     * [com.kevin.legion.ui.checklists.ChecklistsScreen]. Reached from `ui/MetersScreen.kt`'s own
     * LISTS pane (2026-09-04), same "the row it is named on actually opens it" fix that ticket
     * gave [MONEY_PANTRY]/`onOpenGroceriesList` on 2026-09-01 - at the time this was a THIRD,
     * genuinely different list from either of those two ("Persistent list" is [NotesController]'s
     * items, "Groceries trip" was the since-deleted `grocery/GroceryController.kt`'s), so it got its
     * own row and its own route rather than being folded into one of the existing two.
     *
     * **CORRECTED 2026-09-05 (one-today ticket 10 slice B): the "Groceries trip" row and
     * `onOpenGroceriesList` are gone** ("everything is a checklist now" - a shopping list retired
     * onto a checklist named "Groceries", reached through THIS route). No sub-routes: the
     * list-of-checklists -> single-checklist editor -> history drill-downs are internal Compose
     * state inside that one screen, same convention `ui/NotesScreen.kt`'s own (now-deleted,
     * one-today ticket 10 slice C) doc comment used to establish.
     */
    const val CHECKLISTS = "checklists"

    /**
     * The household bought log (purchase-log ticket 08): search-first "When did we last buy...?" and
     * the "Log it" form, [com.kevin.legion.ui.bought.BoughtScreen]. Reached from a "Bought log"
     * button in the Lists page's top bar (the least invasive existing place: it sits beside the
     * Groceries list the log is fed from, and adds no tab and nothing to Home). Online only, ticket 04.
     */
    const val BOUGHT = "bought"

    /**
     * Conditions around here or a saved place (round 5, 2026-11-10): rivers and flood stage, NWS
     * alerts, tropical storms, road closures and satellite fire detections, all from the engine's
     * `check_conditions`. Reached from Saved places' "Conditions" button and from a severe-alert
     * notification (EXTRA_ROUTE). Online only: offline it says nothing could be read.
     */
    const val CONDITIONS = "conditions"

    /**
     * The Claude session screen (claude-session ticket 05, ADR 0067): machines, sending a task,
     * results, questions, found files and the interactive sessions. The hands path for the
     * `claude_session` voice tool (ADR 0035), reached from a row in HOME's More sheet.
     */
    const val CLAUDE_SESSION = "claude-session"

    /**
     * The control room (1122): Claude sessions, one approvals queue, the factory board with the
     * whole backlog, and the board's questions. Opened from Controls and the home line; tasks and
     * workflows stay on [CLAUDE_SESSION].
     */
    const val CONTROL_ROOM = "control-room"

    /**
     * The Lab (LAB-517 T2): per board project what is moving and what waits on Kevin, GitHub's
     * counts, and where work runs. Behind the header's terminal button ("Claude sessions") and a Lab
     * card's "Open Lab"; the hands path for `claude_session` `where` (ADR 0035). Read only: each
     * row opens a [CONTROL_ROOM] tab or [CLAUDE_SESSION].
     */
    const val LAB = "lab"

    /**
     * The `show_generated_view` hands path (ADR 0035), given its own route (one-home ticket 01/02,
     * 2026-09-10, `.scratch/one-home/issues/02-rehome-the-orphans.md`) - see
     * [com.kevin.legion.ui.ask.AskScreen]. Previously a `DeckPane` welded inside `ui/MetersScreen.kt`
     * (2026-09-01); pulled out into its own destination when that screen folded into [HOME] rather
     * than being left a pane on an already-long HOME scroll (ticket 01's own resolution: "not a pane
     * on HOME... its own route keeps HOME short, keeps the capability discoverable, and gives it a
     * destination a deep link and a test can both name"). Reached from a row on [HOME]. No
     * sub-routes: the five closed-enum pickers and the run/refusal state are internal Compose state
     * inside the one screen, same convention every other leaf route in this file already follows.
     */
    const val ASK = "ask"

    /**
     * The app drawer (ADR 0050, 2026-09-27): every launchable app on the phone, work profile
     * included, with search. Exists because LEGION may now be the phone's home app, and a home app
     * that cannot open other apps strands the user. Reached from the APPS link in the shell header,
     * so it is one tap from every screen.
     */
    const val APPS = "apps"

    /**
     * "A news feed page" (Kevin, 2026-09-10, one-home ticket 07) - see
     * [com.kevin.legion.ui.news.NewsScreen]. Given its own route on the same reasoning [ASK] got
     * (ticket 06 resolution point 4: "the feed is a row on HOME opening its own route... NOT a
     * tab" - one-home ticket 01 already ruled out a second tab). Reached from a row on [HOME];
     * hosts BOTH sources ticket 06 admitted - [com.kevin.legion.ui.world.NewsDigestCard] (Gmail,
     * reused unmodified, no longer rendered inline on HOME) and RSS (new). No sub-routes: the
     * subscription list and each feed's check state are internal Compose state inside the one
     * screen, same convention every other leaf route in this file follows.
     */
    const val NEWS = "news"

    // VOICE_NOTES: not added here. A concurrent session (same day, ticket 04) registered
    // SETTINGS_VOICE_NOTES -> ui/voicenotes/VoiceNotesScreen.kt below instead - see that
    // constant's own doc comment. A second top-level route to the same screen was drafted here
    // briefly and reverted rather than shipping two live paths to one screen with no ruling on
    // which is canonical.

    const val FLEET = "fleet"
    const val FLEET_PLACES = "fleet/places"
    /** The car roster and the explicit active-car picker (2026-08-04) - see [CarsScreen]. */
    const val FLEET_CARS = "fleet/cars"
    /** Recorded `obd_samples` history for the active car (2026-08-04) - see [TelemetryScreen]. */
    const val FLEET_TELEMETRY = "fleet/telemetry"

    /**
     * **Since 2026-11-05 (household-finance ticket 14) this is the Money view**: one screen that
     * swipes between months ([LedgerScreen] hosting `ui/money/MoneyView.kt`). The text below is
     * the 2026-10-02 history.
     *
     * Was `ledger` - renamed for the tab. **Since 2026-10-02 this is the Money page**
     * ([com.kevin.legion.ui.money.MoneyMonthScreen]): this calendar month's spend per account and
     * on what, nothing else above the fold. The screen that used to live here, [LedgerScreen],
     * moved WHOLE to [MONEY_DETAILS], so everything it reaches (statements, budgets, accounts,
     * groceries) stays a hands path (ADR 0035).
     */
    const val MONEY = "money"

    /** Was the old Money details screen. Since household-finance ticket 14 it lands on the same
     * Money view as [MONEY], so an old link still reaches real content. */
    const val MONEY_DETAILS = "money/details"
    // MONEY_IMPORT ("money/import") deleted - backend-erp ticket 25 ("statement ingestion leaves
    // the phone entirely"). Bank statements are ingested by the web app now.
    /** Was the standalone `pantry` tab - a grocery receipt is a purchase, so it now lives under Money (2026-08-07 brief). Still [PantryScreen] unchanged, only the route and its tab moved. */
    const val MONEY_PANTRY = "money/pantry"

    /**
     * The ticket-20 driving-mode glance screen (`.scratch/cyberdeck-ui/issues/11-driving-mode.md`'s
     * resolution). Deliberately NOT under [FLEET] as a `fleet/driving` sub-route: ticket 20's build
     * brief calls this "a destination outside the shell chrome" (no StatusLine, no hard-key row -
     * see [com.kevin.legion.ui.MainActivity]'s [LegionShell] branching on this route), and nesting
     * it under `fleet/` would have lit the FLEET hard key via `topLevelOf`'s prefix match (both the
     * is chrome this screen is explicitly built to not have. A top-level route with no hard key of
     * its own (same shape as [SETTINGS]) is the correct fit, not a fifth thing FLEET owns.
     */
    const val DRIVING = "driving"

    const val SETTINGS = "settings"

    /**
     * The five subscreens `settings/` split into (command-center ticket 02, 2026-08-22,
     * `.scratch/command-center/issues/02-settings-submenus.md`) - [SETTINGS] itself is now five
     * navigation rows and nothing else. See `ui/settings/AssistantSettingsScreen.kt` and its four
     * siblings for what landed on each.
     */
    const val SETTINGS_ASSISTANT = "settings/assistant"
    const val SETTINGS_PROACTIVE_SPEECH = "settings/proactive-speech"
    const val SETTINGS_CONNECTIONS = "settings/connections"
    const val SETTINGS_DATA_PRIVACY = "settings/data-privacy"
    const val SETTINGS_PERMISSIONS_DIAGNOSTICS = "settings/permissions-diagnostics"

    const val SETTINGS_KEY = "settings/key"
    /** The companion's own settings, name and voice (one persona, ADR 0063) - see [CompanionsScreen]. */
    const val SETTINGS_COMPANIONS = "settings/companions"
    /**
     * The GOOGLE row's destination (ticket 12,
     * `.scratch/google-account-integration/issues/12-google-grant-plumbing.md`) - one screen
     * showing the live status of all three Google grants (Drive/Calendar/Gmail), per ticket 06's
     * Answer §2. Distinct from [SETTINGS_DRIVE_SYNC], which still owns the actual Drive
     * connect/disconnect/consent round trip; this route's Drive line opens that one.
     */
    const val SETTINGS_GOOGLE = "settings/google"

    /** Connect Google Drive - the entry point that makes [com.kevin.legion.sync.SyncEngine] reachable (2026-08-03). */
    const val SETTINGS_DRIVE_SYNC = "settings/drive-sync"

    // SETTINGS_BACKEND_MIGRATION ("settings/backend-migration") deleted 2026-09-03 (live-sync
    // ticket 05's own follow-up, Kevin: "yes auto wire it. no more backend migrations page.").
    // It was backend-erp Phase 4's hands path for PlacesReconcile/PantryReconcile/FleetReconcile
    // (and, until 2026-09-02, EventsReconcile) - the last three of the seven reconciles that were
    // still manual-only now all run automatically off MainActivity.onResume, the same way
    // LedgerReconcile/MaintenanceScheduleReconcile/ObdSampleReconcile/ConversationAuditReconcile
    // already did, so nothing on the retired screen was reachable anywhere else. See
    // `.scratch/live-sync/map.md` and `memory/library/decisions.md`'s 2026-09-03 entry.

    // SETTINGS_LEDGER_REINGEST_DRY_RUN ("settings/ledger-reingest-dry-run") deleted - backend-erp
    // ticket 25. That dry run checked whether historical LOCAL statement files could recover their
    // reconciliation anchors; with ingestion moved to the web app there is nothing local left to
    // dry-run against.

    /**
     * The driver's own editor for [com.kevin.legion.advisor.PrimingTopic]'s four bodies of
     * doctrine (2026-08-18) - see [com.kevin.legion.ui.companions.PlaybookScreen]. The list-to-
     * editor drill-down inside it is internal Compose state, same posture `ui/NotesScreen.kt`'s
     * own (now-deleted, one-today ticket 10 slice C) LISTS | CALENDAR toggle used to state, so
     * this is one route, not five.
     */
    const val SETTINGS_PLAYBOOKS = "settings/playbooks"

    /**
     * "What it remembers" (2026-08-18) - see [com.kevin.legion.ui.companions.MemoryScreen]. Reads
     * and deletes from both [com.kevin.legion.data.local.MemoryEntry] (explicit "remember X") and
     * [com.kevin.legion.data.local.CompanionMemory] (consolidated/reflected). No sub-routes: the
     * only interaction below the list is a delete, not a drill-down.
     */
    const val SETTINGS_MEMORY = "settings/memory"

    /** Canvas grades (daily-loops ticket 03), [com.kevin.legion.ui.grades.GradesScreen]: a leaf
     * reached from HOME's More sheet. Course and assignment drilldown is internal screen state. */
    const val GRADES = "grades"

    /** Standing watches (ADR 0083), [com.kevin.legion.ui.watches.WatchesScreen]: a leaf, reached
     * from Proactive speech. The `watch` voice tool's hands path. */
    const val SETTINGS_WATCHES = "settings/watches"

    /**
     * The hands path for the four voice-note tools (`start_voice_note`, `stop_voice_note`,
     * `read_voice_note`, `list_voice_notes`) - see [com.kevin.legion.ui.voicenotes.VoiceNotesScreen],
     * which shipped with that feature but was left unrouted, making those tools voice-only in
     * practice. ADR 0035 does not allow that, so it is registered here (2026-09-01). Same shape as
     * [SETTINGS_MEMORY]: a leaf, no sub-routes.
     *
     * **Reached from `ui/MetersScreen.kt`'s own RECORDINGS pane since 2026-09-04, not from
     * Settings.** Kevin: "hiding in settings. it needs a place on the home screen." The route
     * NAME still starts with `settings/` (renaming it would touch every reference for no behaviour
     * change, and the constant is not user-facing) but nothing under Settings navigates here
     * anymore - `ui/settings/DataPrivacyScreen.kt`'s own doc comment records the move on that side.
     * Recording itself is now also possible without leaving the pane (a RECORD/STOP control lives
     * on METERS directly); this route stays for the list, detail, rename and delete affordances a
     * home-screen pane has no room for.
     */
    const val SETTINGS_VOICE_NOTES = "settings/voice-notes"

    /**
     * The dial screen (command-center ticket 05, ADR 0035's hands path for `place_call`) - see
     * [com.kevin.legion.ui.phone.PhoneDialScreen]. Same shape as [SETTINGS_MEMORY]: no sub-routes,
     * every state below the top level (resolving, confirm read-back, called, failed, refused) is
     * internal Compose state inside the one screen, not a nav-graph destination.
     */
    const val SETTINGS_PHONE = "settings/phone"

    /**
     * The Android Auto probe harness's on-screen readout (`.scratch/android-auto/map.md`
     * wave 1) - see [com.kevin.legion.ui.CarProbeScreen] and
     * [com.kevin.legion.car.CarProbeLog]. A debug surface, not a driver-facing
     * feature, so it lives under Settings rather than getting a hard key or a
     * tab of its own.
     */
    const val SETTINGS_CAR_PROBE = "settings/car-probe"

    /**
     * The navigation screen (`.scratch/mapbox-nav/` ticket 10, ADR 0054): destination, route preview,
     * guidance. Replaces the spike's `settings/nav-spike`, which is gone. Reached from the Fleet
     * screen's Navigate row and a saved place's Navigate action. [NAVIGATE_PLACE_ARG] is optional:
     * a saved-place label that goes through the destination resolver as if it had been typed.
     * A trip started here keeps running when the screen is left (ticket 07).
     */
    const val NAVIGATE = "navigate"

    const val NAVIGATE_PLACE_ARG = "place"

    /** The route pattern the graph registers: the optional place rides as a query argument. */
    const val NAVIGATE_PATTERN = "navigate?$NAVIGATE_PLACE_ARG={$NAVIGATE_PLACE_ARG}"

    fun navigateTo(placeLabel: String): String = "navigate?$NAVIGATE_PLACE_ARG=${android.net.Uri.encode(placeLabel)}"

    /**
     * Built-in Tetris (retro-games ticket 06, ADR 0060). [TETRIS] is solo and always works.
     * [TETRIS_INVITE_PATTERN] invites a household member by user id and waits for their answer;
     * [TETRIS_MATCH_PATTERN] opens an existing match, which is where an invite notification lands.
     * All three are one screen driven by one ViewModel; the route only says how it starts.
     */
    const val TETRIS = "games/tetris"
    const val TETRIS_USER_ARG = "userId"
    const val TETRIS_MATCH_ARG = "matchId"
    const val TETRIS_INVITE_PATTERN = "games/tetris/invite/{$TETRIS_USER_ARG}"
    const val TETRIS_MATCH_PATTERN = "games/match/{$TETRIS_MATCH_ARG}"

    fun tetrisInvite(userId: String): String = "games/tetris/invite/${android.net.Uri.encode(userId)}"

    fun tetrisMatch(matchId: String): String = "games/match/${android.net.Uri.encode(matchId)}"

    /**
     * Connect Spotify - the entry point that makes the whole `media/` Spotify tier reachable
     * (2026-08-12). Same shape as [SETTINGS_DRIVE_SYNC]: before it,
     * [com.kevin.legion.ai.CompanionProfile.saveSpotifyClientId],
     * [com.kevin.legion.media.SpotifyController.connect] and
     * [com.kevin.legion.media.SpotifyWebApi.beginAuthorization] had zero callers.
     * Also the destination [MainActivity] navigates to when the Spotify OAuth redirect lands.
     */
    const val SETTINGS_SPOTIFY = "settings/spotify"

    /**
     * The media control panel (command-center ticket 04,
     * `.scratch/command-center/issues/04-media-panel.md`) - the hands path for the five music
     * voice tools (ADR 0035): now-playing, transport, volume, queue, search-and-play, and library
     * browse. Nested under Spotify's own settings route rather than promoted to a tab of its own.
     * `ui/media/MediaMiniBar.kt` used to be Home's at-a-glance transport export (command-center
     * ticket 01) - **deleted, home-launcher ticket 03**, once HOME's own now-playing row
     * (`ui/home/HomeScreen.kt`'s `NowPlayingRow`, reading the identical
     * [com.kevin.legion.media.NowPlayingController]) was its only caller left. The full panel is
     * still a drill-down from wherever a driver already goes to manage Spotify - see
     * [SETTINGS_SPOTIFY]'s own screen for the entry-point row.
     */
    const val SETTINGS_SPOTIFY_MEDIA = "settings/spotify/media"

    /**
     * "What can I do" (command-center ticket 09,
     * `.scratch/command-center/issues/09-discovery-and-wiki.md`) - see
     * [com.kevin.legion.ui.help.VoiceGuideScreen]. Same shape as [SETTINGS_MEMORY]/[SETTINGS_PHONE]:
     * no sub-routes, the search filter and group expansion are internal Compose state, not
     * nav-graph destinations. Row lives on [SETTINGS_ASSISTANT] - see that screen's own comment for
     * why there rather than [SETTINGS_DATA_PRIVACY].
     */
    const val SETTINGS_HELP = "settings/help"

    /**
     * Wake-word tuning (wake-word ticket 20): enrollment takes and the sample-recording switches -
     * see [com.kevin.legion.ui.settings.WakeTuningScreen]. Row lives on [SETTINGS_ASSISTANT] beside
     * the wake pipeline switch.
     */
    const val SETTINGS_WAKE_TUNING = "settings/wake-tuning"

    /** Dumb phone mode's setup: the switch, every one-time grant in words, the kept apps (ADR 0062). */
    const val SETTINGS_DUMB_MODE = "settings/dumb-mode"

    /**
     * Updates (alfred-ota ticket 06, ADR 0072): the installed and newest versions, Check now and
     * Install, mobile data, the install grant, and which Alfred pack is in use - see
     * [com.kevin.legion.ui.settings.UpdatesScreen]. The hands path of the `app_update` voice tool
     * (ADR 0035); the update notification opens it.
     */
    const val SETTINGS_UPDATES = "settings/updates"

    /** What's new: every release's notes, installed one marked (ticket 467). Opens once after an update. */
    const val SETTINGS_WHATS_NEW = "settings/whats-new"

    /**
     * Car link: pair with the car's head unit, send it the phone's location, forget it - see
     * [com.kevin.legion.ui.settings.CarLinkScreen]. The car link's hands path (ADR 0035).
     */
    const val SETTINGS_CAR_LINK = "settings/car-link"

    // TOP_LEVEL, topLevelOf and label DELETED 2026-09-10, one-home ticket 03b, on ticket 01's
    // resolution: **there are no top-level tabs any more.** HOME is what the app opens to and the
    // only surface you land on; everything else is a drill-down reached by tapping the row that
    // summarises it, which is how METERS already reached them.
    //
    // The list held six routes on 2026-08-07, three at the 2026-09-01 calendar-home cutover, two
    // hours later that same day when SETTINGS came off it (Kevin: *"setup is being duplicated. keep
    // the top right corner one and drop the one beside meters"*), and zero now. **Each step removed
    // a second way to reach one place, and this is that same complaint one level up** - Kevin,
    // 2026-09-10: *"just everything on home page"*.
    //
    // All three went together because `LegionTabRow` was the only production caller of any of them,
    // grep-confirmed before deletion. A tab row that selects between one destination is not a
    // control; it is a permanently-lit heading costing 56dp on every screen.
    //
    // **What they knew that is worth not losing.** `topLevelOf` matched a sub-route by its `tab/`
    // prefix rather than by equality, because equality lit no tab at all inside `settings/key` and
    // the whole bar went dark - observed on the A17K, 2026-08-02. `label` returned "Setup" rather
    // than "Settings" because the longer word wrapped to "Setting / s" at 720px. Both facts live
    // nowhere else now; if a tab row is ever reintroduced, they are the two traps it walks into.
    //
    // [SETTINGS] is unaffected and was never the reason: it has been reached from
    // [com.kevin.legion.ui.common.StatusLine]'s SETUP stamp since 2026-09-01, and still is.

    /**
     * Route strings that older builds baked into notifications, mapped to where they should land
     * today. Read by [resolveDeepLink].
     *
     * **This is not tidiness, it is a crash.** A deep link is navigated with
     * `navController.navigate(route)` on a raw string, and Navigation throws
     * `IllegalArgumentException` for a destination that is not in the graph. A reminder
     * notification sits in the shade until it is tapped, which can be days - and across a sideload
     * it can easily be tapped by a build that no longer has the route the notification names.
     *
     * **CORRECTED home-launcher ticket 03: `"calendar"` is REMOVED from this map.** It was here
     * because of the 2026-09-10 rename that folded [CALENDAR] into [HOME]; now that [CALENDAR] is a
     * live route again (this file's own class doc), a `"calendar"` deep link needs no resolving at
     * all - it already names a real destination. **`"notes"` is repointed at [CALENDAR] instead of
     * [HOME]** for the same reason: `NOTES` was deleted 2026-09-05 (one-today ticket 10 slice C),
     * and what it named - a reminder's edit affordance - lives on [CALENDAR] now, not on HOME's own
     * tile grid. `"today"` and `"meters"` still land on [HOME], which is where their own content
     * (the agenda hero, the meter rows) actually went.
     *
     * A route NOT in this map is passed through untouched rather than defaulted to [HOME]: an
     * unknown route is a bug, and quietly landing on the home screen would hide it. This map is for
     * routes that are known to have existed and known where they went.
     */
    val LEGACY_DEEP_LINK_ROUTES = mapOf(
        "notes" to CALENDAR,
        "today" to HOME,
        // **`"meters"` joined them 2026-09-10 (ticket 03b), and for a reason the other three did not
        // have.** No notification ever named METERS - it was a tab, not an alarm target. But a tab
        // is something the user can be SITTING on when the process is killed, and Navigation
        // restores its back stack from saved state on the way back up. A saved stack naming a
        // destination the graph no longer has is the same `IllegalArgumentException` by a different
        // road, and it needs no stale notification to arrive - just a backgrounded app and a
        // sideload.
        "meters" to HOME,
        // The receipt-photo import screen, retired with the capture path (ADR 0089). Saved back
        // stacks and old intents may still name it; it lands on the Groceries list it opened from.
        "money/pantry/import" to MONEY_PANTRY,
    )

    /**
     * The route a deep link should actually navigate to, given the string it carried.
     *
     * Null in, null out - an ordinary launcher-icon start carries no route extra at all, and that
     * is not an error.
     */
    fun resolveDeepLink(route: String?): String? =
        route?.let { LEGACY_DEEP_LINK_ROUTES[it] ?: it }

    /**
     * **The reminder deep link must still open the reminder, whatever route the intent names**
     * (home-launcher ticket 03). `ReminderAlarmReceiver` posts `EXTRA_ROUTE = CALENDAR` today, but
     * an older build's notification can still be sitting in the shade naming `HOME` (before this
     * ticket) or `"home"`'s own legacy `"calendar"` (before the 2026-09-10 rename) - `openItemId`
     * is the one signal that says "this intent is a reminder tap", independent of which route
     * string it happens to carry, so a present [openItemId] always wins over [resolveDeepLink]'s
     * own answer. Pure over its two inputs (`MainActivity`'s own doc comment on why this is
     * testable without an Activity).
     */
    fun deepLinkTargetFor(route: String?, openItemId: Long?): String? =
        if (openItemId != null) CALENDAR else resolveDeepLink(route)
}
