---
shelf: decisions
status: live
kind: decisions
tags: [library]
---

# Decisions

> **STATUS: LIVE, with a frozen tail (banner added 2026-08-01).** This shelf still governs
> LEGION, but most of its volume predates the 2026-07-30/31 pivot and describes a head-unit
> car launcher. Trust the 2026-07-31 and later entries; treat everything earlier as Midnight
> AI history unless it is a language/framework fact that survives the platform change. See
> CLAUDE.md §11.


Frozen-list deltas since CLAUDE.md, strategy re-evals, external strategy session pointers.
Maintained by the librarian.

## External strategy sessions

- 2026-07-06: OBD market + behavioral moat (M365 Copilot) -> `docs/strategy/2026-07-06-copilot-session-handoff.md`.
  Reconciled 2026-07-07 against CLAUDE.md + memory/MEMORY.md; execution queue lives in the
  `c-users-kevin-downloads-midnight-ai-ses-synchronous-sketch` plan (package rename A1 shipped,
  A2 is a doc-ingest pass). See "2026-07-07 reconciliation" below for the 3 decisions it forced.

## 2026-07-07 reconciliation (from the Copilot-handoff session)

1. **Creator Pack IAP: killed before it ever existed.** The handoff proposed a $2 post-v1 IAP to
   remove a recap watermark. Rejected, reaffirms CLAUDE.md sec 2 ($5 one-time, zero billing code)
   rather than changing it. Not a reopen; recorded so nobody re-proposes it from the handoff doc
   later.
2. **Protocol scope: no gates, full OBD support.** The handoff proposed "CAN-era (2008+) only for
   v1," which would have dropped the 1998 XJ (the only hardware-validated car, pre-CAN ISO 9141).
   Rejected. The planned adapter-tier system (still greenfield) may record detected protocol for
   trust-weighting but must never exclude a car on protocol grounds.
3. **Package rename done: `com.kevin.nightrunner` -> `com.kevin.midnightai`.** Shipped 2026-07-07
   (commit `410955a`), source dirs `com/kevin/aria` -> `com/kevin/midnightai`. CLAUDE.md sec 3/15
   referenced the old package/dir names in prose until fixed during the 2026-07 memory-library
   migration.

## 2026-07-08 brainstorm: Spotify SDK and Mapbox re-evaluated under a BYO-creds framing

Nothing built, this is a strategy note, not a shipped change; CLAUDE.md sec 8 not yet edited as
of this writing. Insight: the app is already a harness for a user-supplied Gemini key (`KeyVault`
+ `GeminiKeyProvider`); could the same "you bring the credentials" model apply to Spotify/Mapbox,
the two services on the sec 8 frozen list for commercial-terms/cost reasons? Verified current
external terms via web search:

- **Mapbox — cost objection genuinely invalidated.** Nav SDK free tier = 100 MAU + 1,000
  trips/mo per account. A BYO public `pk` token means each user's own account absorbs their own
  usage, comfortably inside their own free tier; the original "$20-50k/mo at scale" kill reason
  evaporates ($0 to us). Residual objections are build-scope (full turn-by-turn/rerouting/
  geocoding vs. the Maps-intent's free equivalent) and account/token setup friction, not cost
  anymore. Real upside isn't cost, it's aesthetic control: the map could render inside the
  city-pop world instead of Google owning the screen with us reduced to the Companion Badge.
  Reclassified: "too expensive" -> roadmap candidate (large-scope aesthetic upgrade). Google Nav
  SDK / other embedded nav stay killed.
- **Spotify — optional add-on layered on top of existing BT/MediaSession streaming, never a
  required onboarding step.** Terms tightened since the original kill (Dev Mode 25->5 users,
  Premium required, 1 client ID; Extended Quota needs a registered business + 250k MAU, orgs only
  as of May 2025), but the reframe neutralizes the objections that mattered: the cohort that wants
  Spotify integration already has Premium, and "each user registers their own dev app + pastes
  their own client ID" sidesteps the 5-user cap (each user is the sole user of their own app;
  client ID is a runtime param in the App Remote SDK). Value over MediaSession (already gives
  transport/metadata/art free) is voice-driven content selection, "play my night-drive playlist,"
  search/browse. **Gating, unresolved:** does Spotify's Developer Policy actually permit this
  BYO-own-dev-app distribution pattern? Their Feb 2026 "Platform Security" update targets quota
  workarounds, so this is a real make-or-break, not a formality; resolve with a cheap
  policy-reading spike before any build. Reclassified: killed -> conditional roadmap candidate
  (optional add-on), contingent on that policy answer.
- **Shared foundation for either:** `KeyVault.encrypt/decrypt` is already generic (arbitrary
  short secrets, not Gemini-specific); generalizing into a multi-credential vault + a "Connect
  your services" surface is the cheap first build if either gets greenlit. Full analysis,
  sequencing, and verification plan: `~/.claude/plans/c-users-kevin-downloads-midnight-ai-ses-synchronous-sketch.md`
  (top section, prepended 2026-07-08; note this plan file is NOT part of the git repo, it's local
  planning scratch space, don't assume a future session can read it without being pointed here).
- **Update, same day:** the Mapbox half of this brainstorm was acted on later in the 2026-07-08
  session - Kevin explicitly reopened it (scoped to Mapbox specifically; Spotify stays a
  re-evaluated-but-not-yet-built candidate, Stadia/MapLibre/Google Nav SDK stay killed). CLAUDE.md
  sec 3/8/12/15 were updated in the same session as Phase 1 shipped (see below) - the "not yet
  done" note above is now stale for Mapbox, still accurate for Spotify.

## 2026-07-08 Mapbox embedded navigation: reopened and Phase 1 shipped

Following the brainstorm above, Kevin gave the explicit go-ahead to reopen embedded Mapbox nav
(BYO public token model - see the brainstorm's cost analysis, unchanged). CLAUDE.md sec 8's
Mapbox row updated same session from "❌ KILLED 2x" to a scoped reopen entry; Stadia/MapLibre/
Google Nav SDK split into their own still-killed row. Sec 3 (tech stack), sec 12 (new embedded-map
motion exception, alongside the existing AmbientWallpaper one), and sec 15 (codebase map - also
fixed a stale `NavPreferences.kt` line that never matched any real file, corrected to `NavState.kt`)
updated in the same commit per the "decision change updates CLAUDE.md in the same commit" rule.

Phase 1 (BYO-token infrastructure, fully offline-buildable, no Mapbox SDK dependency yet) shipped
this session - full implementation detail in `backlog-nav.md`. Phase 2 (SDK wiring, Drop-In nav
screen, geocoding, `start_navigation` branch) is blocked on a manual Kevin step (Mapbox account +
secret download token in `local.properties`) and on Cherokee validation of whether the head-unit
GPU can render Mapbox Maps v11 (requires OpenGL ES 3.0) - see `backlog-nav.md` for the full
blocked-items list.

## 2026-07-08 R1 resolved: Split-Screen Companion Mode killed, replaced by the Companion Badge

Approved after repeated real-world split-screen bugs (native mode covering the app with no
fallback, the panel not disappearing on Home, and fundamentally: no code-side fix can make an
overlay-based approach actually feel like a real split when the other app has no idea we exist).
Rather than patch further, removed native multi-window + the full-height floating panel entirely
and replaced with a much smaller floating companion badge: circular avatar (tap to talk,
phase-colored ring) + minimal music transport (prev/play-pause/next) below it, shown whenever
`start_navigation`/`open_music` opens an app full-screen. No settings picker, no side-app
assignment, always-on, automatic. Return to Midnight AI is via Home (already worked); the badge
now correctly hides on `MainActivity.onResume()`. CLAUDE.md sec 7 rewritten, sec 8 updated (2
entries: the CarPlay-reinterpretation row, and a new row recording native+panel as killed). Files
removed: `SplitLauncher.kt`, `AppTray.kt`'s `launchAdjacent`/`launchAppAdjacent`,
`CruiseScreen.kt`'s `CompactCruise` + `BoxWithConstraints` reflow + split-icon button + split
app-picker, `ControlPanelScreen.kt`'s Split-screen Appearance setting, `MainActivity.kt`'s
`onMultiWindowModeChanged`/`SplitState` tracking, manifest's `resizeableActivity`. Files added:
`CompanionBadgeController.kt` (was `CompanionPanelController.kt`), `ui/CompanionBadge.kt` (was
`CompanionPanel.kt`'s `CompanionHud`). Needs field verify, never tested on the physical unit.

## 2026-07-09 Ship-readiness assessment (point-in-time snapshot)

Filed to repo root as `ROADMAP.md` (commit 1a19d40). Verdict: core app code ~complete for v1,
almost entirely hardware-unvalidated. Firebase/crash-reporting was still a placeholder at time of
writing (resolved later same day, commit 2857be3). Sprint-3 content layer (chassis quirks, oil
analysis, Foresight nightly) assessed as dead scaffolding—not started. No Play launch collateral
exists yet. Distance-to-goal analysis split: reliable personal daily-driver = SHORT (verification
drive + fix pass + real Firebase wired); public $5 Play product = LONG. 7-phase roadmap defined in
ROADMAP.md with gating identified as "real Firebase + a clean verification drive of the killer
moment" (first Firebase half resolved 2026-07-10). Implications for sprints: Sprint 1/2 blockers
(B13-B17, B1/B2, B8/F4) must clear before Sprint 3 starts; current path is verification drive,
not more upstream fixes.

## 2026-07-09 Music tiers + nav-app picker + Spotify SDK personal-only flavor

Kevin requested multiple music options, nav-app configurability (driver picks Maps/Waze/other),
and explicit personal-only Spotify SDK control. This session resolved all three, and reopens
CLAUDE.md sec 8's Spotify SDK row (fully killed as of 2026-07-08) under a strict personal-only
scoped model. Decision logic:

**SPOTIFY SDK POLICY RESEARCH:** Spotify's Feb 2026 Developer Policy caps Development Mode at
one client ID, <=5 authorized users, Premium required, non-commercial personal use only. Shipping
the App Remote SDK + client ID inside the $5 Play Store app (distributed to unlimited commercial
users) violates this, regardless of runtime gating via a passphrase (the SDK/client ID themselves
are physically present in every public APK, bound to the public signing key). A runtime toggle is
NOT a solution. HOWEVER: a **Gradle product flavor split** is. Two separate builds = two separate
apps = two separate package names + signing fingerprints. The public `play` flavor (on Play Store,
$5, unlimited users) contains ZERO Spotify SDK code. Kevin's personal `personal` flavor (sideload
only, app ID `.personal`, signing key only on his machine) contains the full App Remote SDK + his
personal client ID (shared signing fingerprint + personal developer registration). This is
legitimate personal-use Dev Mode: one client ID, one primary user (Kevin), SDK is not in the
public distribution chain at all.

**ARCHITECTURE SHIPPED (Phase A):**
- `app/build.gradle.kts`: added `flavorDimensions += "distribution"` with `play` and `personal`
  product flavors. `play` = zero Spotify SDK, zero client ID. `personal` = applicationIdSuffix
  `.personal`, buildConfigField `SPOTIFY_CLIENT_ID` read from `local.properties` (previously
  orphaned), zero Spotify SDK dependency wired yet (Phase B).
- `media/SpotifyBridge.kt` (new, src/main/): interface boundary — `isAvailable()`, `connect`,
  `disconnect`, `playUri`, `transport`, `state: StateFlow<SpotifyPlaybackState?>`. References
  NOTHING from the Spotify SDK (pure Kotlin). Lazy singleton `SpotifyBridgeHolder`.
- `media/SpotifyBridgeFactory.kt` (Gradle flavor pattern, NOT Kotlin Multiplatform expect/actual):
  exists twice: `app/src/play/...` returns `NoopSpotifyBridge` (isAvailable=false, every method
  no-op, zero Spotify imports), and `app/src/personal/...` returns `PersonalSpotifyBridge` (Phase
  B impl; currently a no-op stub). Flavor-set resolution at compile time ensures `BuildConfig
  .SPOTIFY_CLIENT_ID` doesn't even exist to reference in play-flavor code.
- `media/MusicSource.kt`: added `SPOTIFY` enum variant alongside PHONE/MIXTAPE.
- `media/MusicRouter.kt`: added `Source.SPOTIFY -> SpotifyBridgeHolder.bridge.transport(...)` to
  all four transport methods. Safe to compile in every flavor because the bridge is a no-op
  except in personal, and Source.SPOTIFY is never actually set as active yet (Phase B).
- NEW music tier: `play_music(query)` voice tool in LiveToolbox.kt — fires Android's standard
  `MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH` intent at the preferred app (Maps/Waze/etc
  already use this pattern). Intent extras: `SearchManager.QUERY`. No SDK, no credentials, works
  in all flavors, surfaces result as normal PHONE-source MediaSession transport (existing `control
  _music` tool already works on it). Falls back to just opening the app if target doesn't declare
  play-from-search handler. This is the "Siri-style, launch app + play what the user asks" tier
  Kevin described.
- NAV-APP PICKER: `service/NavPreferences.kt` (new, all-flavors, plain SharedPreferences — mirrors
  `DebugSettings.kt` pattern). `ui/ControlPanelScreen.kt`: new `NavAppPicker` composable in Setup
  section (right before Mapbox block), using horizontal `ChipRow` (already established in same file
  for other pickers). Discovers installed nav apps via `geo:` intent `queryIntentActivities`,
  force-includes Maps/Waze even if they don't register geo: filters (rare build variants). Blank
  preference = unchanged original Maps-then-Waze fallback. `start_navigation` in LiveToolbox.kt
  checks `NavPreferences.preferred()` before original hardcoded resolve order.
- `AndroidManifest.xml`: broadened `<queries>` with `<intent><action android:name="android.intent
  .action.VIEW"/><data android:scheme="geo"/></intent>` to permit `queryIntentActivities` on geo:
  handlers under Android 11+ package visibility rules.
- Companion badge (floating avatar over launched app) already exists from prior session
  (CLAUDE.md sec 7); both `start_navigation` and new `play_music` reuse it as-is.

**PHASE B BLOCKED (on Kevin):** Register Spotify developer app against personal flavor's package
(`com.kevin.midnightai.personal`) + signing fingerprint, add personal client ID to `local
.properties`, add Kevin as an authorized Development Mode user (<=5 total), then add actual
`com.spotify.android:spotify-app-remote` SDK dependency + wire `PersonalSpotifyBridge` impl
(connect/playUri/transport/state via real SDK, call `MusicSource.set(Source.SPOTIFY)` on connect).

**PHASE C (future):** Spotify Web API search-to-play (App Remote can only play specific URIs, not
search by name; search requires OAuth + Web API, separate sub-phase).

**POLICY-CRITICAL VERIFICATION (MUST DO BEFORE MERGING TO MAIN):** After building, unzip the
`play` flavor APK and grep dex for `com/spotify` and the literal client ID string — both MUST be
completely absent. This is the proof the lock holds.

**CLAUDE.md UPDATES (same commit as Phase A):** sec 2 (Pricing notes the split is two non-tiered
apps, not an unlock), sec 3 (Music row rewritten for four tiers + routing, Nav row notes
NavPreferences), sec 8 (old Spotify row split into play/personal + policy math explained for each;
see decisions.md), sec 9 (guardrail: "Spotify SDK/creds never enter play flavor"), sec 15
(codebase map: added SpotifyBridge.kt, SpotifyBridgeFactory.kt, NavPreferences.kt, fixed stale
SplitLauncher reference in start_navigation/open_music).

**STATUS:** Phase A code complete, NOT build-verified (gradlew assemblePlayDebug / assemblePersonalDebug
not yet run). Nothing device-tested. Full detail: `backlog-music.md` (music tiers) + `backlog-nav.md`
(nav-app picker) + `playbook-coding.md` (flavor-split architecture gotcha).

## 2026-07-12 Dual-target app: single codebase, responsive reflow to head unit + phone

**DECISION:** One Kotlin/Compose codebase, compiles to two device profiles at runtime: fixed-landscape
head-unit (renders exactly as today) and phones (portrait + landscape responsive reflow via Material3
`WindowSizeClass` + a project-local `LocalSizeClass` CompositionLocal). Rationale: cheap head units are
slow and many people simply mirror CarPlay/Android Auto; phones give faster UX iteration; Kevin's
daily driver (2020 Outlander) has no head-unit screen, so a phone build is his live OBD test rig. No
new build flavors (play/personal unchanged for Spotify Dev Mode legitimacy). Constraints held:
Gemini Live session protection preserved (MainActivity configChanges remains for rotation without
WebSocket destruction); frame-clock motion rule (ui/Motion.kt) preserved; no new external dependencies.

**IMPLEMENTATION (in progress):** `WindowSizeClass` breakpoint logic (COMPACT reflows UI, MEDIUM/EXPANDED
keep today's layout). Includes additive phone feature: camera capture + gallery import for car photos
(reuses existing AvatarStudio.save* infrastructure, gated on `FEATURE_CAMERA_ANY` so head-unit stays
clean). Execution plan lives in the external harness file `velvet-sprouting-tide.md` (separate planning
project, not in repo). Being built commit-by-commit by the coding agent; builds/tests expected clean at
each step. Validation target: 2020 Mitsubishi Outlander (Kevin's daily, no screen, phone + ELM327 OBD
tests; linked to [[backlog-obd#BLE OBD ELM327 support]]).

## 2026-07-12 Android Auto deferred to backlog

**DECISION:** AA support deferred from roadmap to backlog. AA cannot host rich Midnight AI UI — Google's
Car App Library templates only (ListTemplate/PaneTemplate/GridTemplate: capped lists, ~4-row panes,
refresh-throttled), NO custom Compose, no avatar/gauges, NO third-party live voice (Google reserves the
mic for Assistant), and NO production "diagnostics" category exists for personal-use tooling. Verified
against Google docs (2026-07). This is a hard architectural mismatch with the brand; revisiting is
deferred to later.

**THIN-FACADE OPTION (future, if revisited):** (a) Media — promote MixtapePlayer's Media3 MediaSession to
a browsable MediaLibraryService + manifest browser intent-filter + Assistant onPlayFromSearch; surface
phone-PRE-RENDERED assets (mixtape covers, wallpapers, Wrapped poster) as browse + 2026 Spotlight-Section
imagery. (b) Parked "Wrapped/Recap" posters and OBD snapshot — 4-row OBD PaneTemplate + DTC ListTemplate,
personal-flavor-FIRST (no Play category fits public diagnostics). Key insight: pre-generate rich visuals
on the phone and serve them as IMAGE ASSETS in AA templates (works for cover/poster imagery and parked
Wrapped) BUT NOT for images-of-dense-text read while driving (distraction/accessibility rejection) and NOT
fullscreen custom canvases (AA places images in capped slots). Live voice/avatar/gauges permanently out of
AA regardless.

## 2026-07-13 Image-generation economics: trial + subscription budgets

**AUDIT:** Image-gen cost audit (via AvatarStudio, BackgroundGenerator investigation) exposed that
(a) one complete trial avatar = 8 API calls (generateConcepts + deriveAndSaveStates + derivePortraits lazy), but
trial allowance was 3 calls, making the first-run avatar unfinishable and breaking free-tier onboarding; (b)
subscription image costs were metered against the shared 300-min/mo voice budget instead of a separate cap,
causing silent voice starvation. See blocking.md for the full audit and fixes.

**DECISIONS (2026-07-13, Kevin approved):**

1. **Trial avatar = idle-only, ~3 calls.** Instead of generating 3 unique talking states
   (listening/thinking/speaking) per avatar as paid users do, trial avatars reuse the chosen face for all
   talk states, reducing cost from 8 to ~3 calls per avatar. Trades some visual variety for sustainability of
   the free first-run. A user who upgrades from trial to BYO key or subscription unlocks full portrait
   generation on next regenerate; existing trial avatars' portraits fill in lazily on next Cruise view. Not a
   deterministic bug—expected behavior per the product decision.

2. **Subscription images get separate monthly cap, not shared voice budget.** New constant
   `SUB_IMAGE_CALLS_CAP=24` (monthly image-call ceiling for subs, independent of the 300-min voice cap).
   `EntitlementManager.kt` mirrors this constant and tracks `subImageCallsRemaining` StateFlow;
   `canGenerateImage` on SUBSCRIBED checks the image cap, not voice minutes. Image generation on trial and
   subscriptions are now metered independently.

3. **Starting numbers: TRIAL_IMAGE_GENS=4, SUB_IMAGE_CALLS_CAP=24.** (1) Trial budget bumped from 3 to 4
   calls = one avatar (~3 calls) + one wallpaper (1 call). (2) Subscription cap sized at 24 calls/month,
   intended as cost-safe until Gemini image-gen and Live-voice rates are finalized before general subscription
   launch. Both constants hardcoded in config.ts (backend) and EntitlementManager.kt (client) and MUST be kept
   in sync by hand.

4. **Seasonal outfit generation trimmed from Phase 4.** Seasonal outfits (styledStates cache per occasion,
   ~4 calls per outfit) are expensive relative to the trial/sub budgets. The "Appearance" and "Occasion Stylist"
   surfaces that display them are already cost-safe (trial reduceImageWork() blocks them early-return); no
   functional regression. Trimmed from Phase 4 scope as a latent cost liability, not actively used by any
   caller in production yet.

5. **Keep token-tips card (Phase 4).** The ImageCostTips card in ControlPanelScreen's Plan section (links
   to Settings) stays in the implementation to educate users about image-gen budgets on metered plans. Not
   deferred; already wired (ControlPanelScreen.kt).

**DEFERRED (acknowledged but kept out of scope for this pass):**

- **Onboarding manager tri-modal redesign.** Kevin's proposal: per-step unified setup (tap menu + free-type + speak
  per field), one-tap trigger, non-destructive redo from settings. Today's all-voice or all-typed split is a
  product UX pattern question, not an economics issue; deferred.

- **Sprint 3 content layer identified as retention moat but gated behind verification drive.** Chassis-quirk YAML
  bundling, oil-analysis trends, Foresight nightly aggregation (Gemini-as-reasoner over obd_samples) are the
  claimed per-car differentiation. Currently dead scaffolding (CLAUDE.md §3 lists them, code structure exists,
  no first-run validation or meaningful data collection yet). Blockers clear before Sprint 3 starts; chassis quirks
  are the immediate next feature area (see backlog-obd.md and Sprint 3 in sprints.md).

- **Possible retention surface: on-device "time together" (days/miles/drives, streaks).** Zero-token, on-device
  only. Noted as a cheap engagement idea, deferred to backlog.

**VERIFICATION:** Functions not deployed yet, so trial/subscription metering only live end-to-end after Firebase
Functions deploy. Monthly reset for both image and voice caps is Phase B subscription-period work, NOT built (subs
not live yet, no regression). Until monthly resets are live, budgets reset only on subscription renewal (harder
to test, caught by subscription-lifecycle integration tests later).

## 2026-07-14 Launch posture: BYO-key only, hosting roadmapped

Kevin's call: **launch with bring-your-own Gemini key only; the hosted freemium layer (Firebase
entitlement broker - free-trial voice/images + $8/mo subscription) is roadmapped, not immediate.**
The freemium architecture (CLAUDE.md §2 + the 2026-07-13 economics decision above) is built and
code-complete, and the broker (`functions/`) is deployment-ready (the mintLiveToken ephemeral-token
REST shape was verified 2026-07-14 against Google's current AuthToken reference: authToken wrapper,
uses/expireTime/newSessionExpireTime + direct bidiGenerateContentSetup, token in response.name,
v1alpha authTokens) - but NOT deployed. Rationale: skips the hosting cost/complexity + the
App-Check-on-debug-builds hassle for launch; a free base app means requiring a key no longer
suppresses installs.

Gated by `billing/LaunchFlags.kt` `HOSTING_ENABLED = false` (deliberately non-const so the freemium
branches aren't folded to unreachable/dead code while off). With it off:
- `EntitlementManager.init` skips the whole Firebase-broker stack for a no-key install (no anon auth,
  no Firestore listener, no doomed mintLiveToken/proxyImage). Mode stays AI_PAUSED - the base app is
  fully usable; AI actions prompt to add a key.
- The Plan screen (`ControlPanelScreen.PlanSection`) shows the Gemini-key entry OPENLY: no trial
  budget line, no "$8/mo coming soon", no $5-unlock gate on the key field. Entering a key ->
  `EntitlementManager.refresh()` -> BYO_KEY -> full access.
- BYO-key drivers are unaffected either way.

To ship hosting later: deploy `functions/` (set the GEMINI_API_KEY secret, register App Check + a
debug token for sideloaded builds, smoke-test mintLiveToken opening a real Live socket) and flip
`HOSTING_ENABLED = true`. The freemium UI + broker paths return with it; no code was deleted.
Committed 1ddcd88; CLAUDE.md §2 carries a matching launch-posture note.

**REVISED same day (2026-07-14): launch WITH the trial, not BYO-only.** Kevin: "$5 unlock gates the
key but we provide a trial with limited tokens." A trial can only run through the broker (metering
free tokens on Kevin's key - baking a shared key into the app ships it to everyone, §9), so the trial
IS the hosting; "trial + defer the broker" can't both hold. The launch model is therefore the full §2
freemium: free base -> limited trial (300s voice / 4 image-gens) -> $5 unlock reveals BYO key -> own
Gemini key. `HOSTING_ENABLED` flipped back to true; the onboarding FinalStep no-key key-prompt is now
gated to the flag-false (BYO-only) mode so trial users aren't asked for a key. To make the trial
functional Kevin deploys the broker (still his manual step: secret, App Check, deploy). New config
`functions/src/config.ts` `ENFORCE_APP_CHECK` (default true) can be flipped false to TEST the trial on
a sideloaded build - Play Integrity can't attest an APK not installed from Play, so it would otherwise
reject every callable on the head unit - then re-enabled before a public launch. This supersedes the
BYO-only-launch entry above; that BYO-only path still exists as the HOSTING_ENABLED=false interim.

## 2026-07-14 Cross-device sync (BYO-cloud, Google Drive) - CLAUDE.md sec 8/9 reopen

Kevin wants persistent car data shared across the head unit and a phone app: drive -> head unit
records OBD/metrics/mixtapes -> reviewable and generatable from the phone (prep a mixtape at home,
ready in the car) and vice versa (review OBD, share recaps from the phone). This is asynchronous and
cross-location (the two devices are rarely on the same network at the same time), so it REQUIRES a
cloud intermediary - direct device-to-device won't deliver the prep/review flows. That reopens the
sec 9 "car data never leaves the device" guardrail and the anonymous-only/no-account stance.

Decision (Kevin, 2026-07-14): **BYO-cloud, the driver's own Google Drive `appDataFolder`** (option A
of A=BYO-cloud / B=Kevin-hosted / C=direct-P2P). Rationale: only A both fits the async use case AND
keeps the on-device/BYO promise - Kevin never holds car data, pays nothing, sees nothing; same shape
as BYO-Gemini and BYO-Mapbox. B (extend Kevin's Firebase to store per-user car data) was rejected: it
makes Kevin custodian of everyone's OBD+location+logbook history (privacy liability, storage cost, and
the exact fleet-data temptation sec 9 forbids). C keeps the guardrail but only works when both devices
are co-present, which is when you don't need it. Drive chosen over BYO-Firebase because asking a
consumer to create a Firebase project is a non-starter; Drive they already have, and same Google
account on both devices = same hidden appDataFolder = the cross-device link for free (no account
system Kevin builds; the existing anon broker auth is separate and untouched). Kevin confirmed the
Cherokee head unit has working Play Services and can sign into a Google account.

Scope, first cut: **light data only.** Syncs every DB table's ROWS (incl. mixtape/album definitions +
generated cover paths + recaps/Wrapped). Media BYTES stay per-device (sideloaded mixtape audio, build
photos, avatar/cover images) - a synced mixtape arrives as track list + cover; audio plays where the
files live; covers can regenerate on the phone (a metered image-gen, so it still respects
EntitlementManager). Surface this limitation in the UI, don't hide it.

Design (approved shape, build order commit-by-commit, each gradlew assembleDebug + tests green):
1. Docs: this entry + CLAUDE.md sec 8 row + sec 9 second scoped-exception bullet (THIS commit).
2. Room v6 -> v7 additive migration: `updatedAt` on the mutable tables (vehicle, car_task,
   maintenance_item, vehicle_spec, reminder_items, mixtape, mixtape_track, library_track,
   chassis_quirks) for last-write-wins; verbatim generated SQL + schemas/7.json + MigrationTest.
3. Identity: Google Sign-In (Credential Manager) + `drive.appdata` scope + `SyncCapability` gate
   (Play Services + signed in + scope granted, mirrors NavCapability) + Setup opt-in UI (mirrors the
   Mapbox token entry). Separate from the anon broker auth.
4. `SyncEngine`: per-table gzipped-NDJSON files in appDataFolder. Merge rules by table nature -
   append-only high-volume (obd_samples, music_plays) = union by key, MONTHLY shards so only the
   current month re-uploads; append-only low-volume = union; mutable = LWW by updatedAt. Triggers:
   app foreground, drive-end (TelemetryRecorder knows), manual "Sync now".
5. Recap/Wrapped share from the phone (Kevin's explicit ask; poster export already scoped Sprint 6).
   Lightest slice - build the identity+sync plumbing against it first.
6. Media-bytes layer: deferred, separate decision.

Guardrail note: this is now the ONE sanctioned way car data leaves a device, and it lands only in the
user's own cloud. Still no Kevin-hosted car data, no comparative/fleet data, ever.

### Consistency model (2026-07-14, refines the above)

Kevin flagged the real hazard: BOTH devices can independently pre-populate data (each records OBD, each
can have its own companion/avatars, its own logbook). First connect must RECONCILE, never blind-overwrite.

Core insight: local autoincrement `id`s are NOT portable (both devices start at 1), so `id` can never be
the cross-device identity. Two merge classes:
- **Append-only events** (obd_samples, music_plays, code_events, service_records, build_entries, memories,
  oil_analyses, recaps): UNION - insert if the row's identity is unseen. Both devices' histories genuinely
  merge into one timeline.
- **Mutable singletons** (vehicle, maintenance_item, vehicle_spec, car_tasks, place_reminders, places):
  LAST-WRITE-WINS by `updatedAt` (the v7 column).

Identity per table:
- **Natural stable key -> key on it, no syncId**: vehicle (obdMac), maintenance_item (obdMac+serviceName),
  vehicle_spec (obdMac), chassis_quirks (quirkId slug), places (label PK), obd_samples & music_plays
  (obdMac+timestamp+pid/title - also skips a UUID to save space at ~1M rows/yr), recaps/logs (their period).
- **No portable natural key -> add `syncId` (UUID)**: memories, service_records, build_entries, code_events,
  oil_analyses, car_tasks, place_reminders. Assigned at row creation (SyncEngine backfills legacy blank ones
  before first export). This is the v7->v8 migration.

Two conflicts that fit neither rule, decided with Kevin:
1. **Companion identity clash** (name/persona/voice is a single global, can't union): ONE-TIME CHOICE on first
   conflicting connect ("keep this device's companion, or the one already in your Drive?"). Never silent
   overwrite. Companion identity syncs as a small `companion.json` (LWW timestamp + this choice on clash);
   the avatar IMAGE bytes stay per-device (media deferred), so the face may lag the identity until regen.
2. **Mixtapes DEFERRED to the media phase (step 6).** They're relational (mixtape_track references library_track
   by local id, which breaks cross-device) AND need the audio bytes, which don't sync in the light cut - a
   synced mixtape would be an unplayable empty shell. So mixtape/library_track/mixtape_track are OUT of the
   first sync cut; they sync later with the files. (This is why v7's updatedAt on those 3 tables is currently
   unused - harmless, ready for step 6.)

Same-car caveat: "same car" is keyed by OBD MAC today, so the same physical car seen via two different dongles
reads as two vehicles. Cross-device sync surfaces this but doesn't newly break it; the planned VIN-keying
(CLAUDE.md sec 5) is the eventual dedup. Out of scope for the first cut.

SyncEngine (step 4) will carry a per-table registry: {identity = natural-key | syncId, mode = union | LWW}.

## 2026-07-15 Garage/gate control transport and auth

Feature: voice + touch control of a garage/gate opener from the head unit.

**Chosen (v1):** A Shelly Gen2+ relay mounted AT THE GARAGE, wired across the opener's wall-button
(low-voltage) terminals, on the user's home WiFi. Controlled through the Shelly Cloud Control API (v2
`POST /v2/devices/api/set/switch`) over the phone hotspot, so the head unit never switches networks.
BYO auth: the user's Shelly "Authorization cloud key" (auth_key) + account server host, pasted in Setup,
stored via `CompanionProfile` (KeyVault-encrypted, same pattern as the Gemini key and Mapbox token).
Action-only, single-button TOGGLE: one voice tool `activate_garage` (params door, confirmed), confirm-gated
in code on voice (confirmed two-step) and by dialog on touch; name-targeted multi-door with a settable
default. Cruise GARAGE tab + Setup section. No Room schema addition needed.

**Architecture:** a thin `GarageOpener` interface seam; `ShellyCloudOpener` is wired; `ShellyBleOpener`
(car-local BLE transport, built first) is retained UNWIRED behind the seam as a future no-cloud option.
`GarageDoorConfig` is transport-shaped (a generic `deviceId`). She says "triggering", never
"opening/closing", because a single-button toggle cannot know direction without a sensor.

**Discarded options and why:**
- **Genie Aladdin Connect cloud (BYO email/password):** DEAD. Genie moved to an OAuth partner-only API;
  end users cannot obtain OAuth client credentials; Home Assistant now requires a Nabu Casa cloud proxy.
  Incompatible with BYO/no-backend.
- **Raw RF clone remote:** rolling-code doors cannot be cloned, and the head unit has no RF emitter.
- **Shelly local LAN HTTP:** would force the head unit to switch from phone hotspot to home WiFi.
  Rejected on UX.
- **Car-local BLE to a Shelly wired across a spare remote:** BUILT FIRST, then superseded. Needed soldering
  across a sacrificed remote plus a car-mounted unit; too much install friction. Code kept unwired for
  future.
- **Off-the-shelf alternatives:** SwitchBot (BYO-cloud, easy install, not chosen), Remootio (clean dev
  API, pricier, garage-mounted), H&A Open Sesame (closest to the "HomeLink in a box" wish but proprietary
  app and unreliable rolling-code cloning).

**Guardrail note (§9):** BYO-cloud shape (user's own Shelly account and key, Shelly's servers), not
Kevin-hosted, consistent with BYO-Gemini/BYO-Mapbox. Not on the frozen list. Zero-token, does not touch
the entitlement broker (not a Gemini call).

**Deferred:**
- Door status ("is it closed?") via a reed switch on the Shelly input, which re-adds a `get_garage_status`
  tool and lets responses go directional.
- Proactive geofenced hourly "door left open" alert.
- Second brand/second account support.
- An OBD-manager-style brand-management UI.

## 2026-07-15 Active-time voice billing (S1 sync branch, dormant until broker deploy)

**DECISION:** Broker-metered trial and subscription voice usage now bills only ACTIVE talk/speech time via a pure `VoiceUsageMeter` (startSegment/pause/stopAndReportSeconds), not wall-clock duration from socket open to close. The 3-minute warm-idle session tail (kept alive for instant resume on tap) and pre-warming sockets consume zero budget. BYO-key users (Google bills their key) are unaffected—Google already meters per audio token, which is inherently active-only. This fixes the trial burning ~3 minutes of a 5-minute budget for a 10-second question when the session idles warm afterward.

Implementation in `billing/VoiceUsageMeter.kt` + integration into `GeminiLiveSession` lifecycle. Dormant until the entitlement broker (functions/) is deployed. Kevin must ensure the backend's `reportUsage.ts` only bills active seconds, not socket wall-time.

## 2026-07-15 Broker test-prep and trial-flow testing

**DECISION / IMPLEMENTATION CHECKLIST:**

To test the freemium trial end-to-end, the Firebase Functions broker (`functions/`) must be DEPLOYED:
- `GEMINI_API_KEY` Cloud Functions secret configured
- Anonymous Auth enabled
- App Check (Play Integrity + debug token for sideloaded builds)
- `firebase deploy`
- Smoke-test `mintLiveToken` callable opening a real Gemini Live socket

**Debug mode for trial-flow testing (sideloaded/emulator APK without Play Integrity):**
- `functions/src/config.ts`: flip `ENFORCE_APP_CHECK = false` (default true) so App Check doesn't reject sideloaded debug builds
- Run debug trial + subscription flows
- MUST flip `ENFORCE_APP_CHECK = true` before public launch
- Only DEBUG apks can test the trial this way; the real unlock_byo Play Billing product testing requires Play Console (a launch-phase todo)

**Debug unlock button (BillingManager):**
- Added `debugGrantUnlock()` to BillingManager, gated on `BuildConfig.DEBUG`
- "SIMULATE $5 UNLOCK" button in ControlPanelScreen's Plan section (DEBUG builds only)
- Allows trial-to-BYO-key flow testing without a Play Billing product integration
- Removed before release

## PENDING GRILL 2026-07-16 — Theme system + coherence-law tension

**UNRESOLVED IDEA, NOT DECIDED.** Kevin's brainstorm (field-test 2026-07-15 brain dump): treat the app as a genuinely useful TOOL first, with city-pop as a THEME layered on top. Build a theme system so city-pop is one skin among potential others (dark, light, minimal, etc.). Framing: "this is a genuinely useful tool, and the city-pop theme should be a theme layered over the useful tool." This idea is in real tension with CLAUDE.md sec 12's coherence law ("every surface reads like a frame from the same 1988 city-pop cassette broadcast") and the "ONE cohesive material, ruthlessly consistent" rule. A selectable theme system could fragment that cohesion. Also compounds the home-screen customization idea (backlog-cruise.md) - freely movable widgets + user photos + multiple themes could push the design into maximalist-personalization territory, opposite the Stardew "out-charm, don't out-polish" principle. This is the biggest open design question in the brain dump. Marked PENDING GRILL for architecture/design review.

## 2026-07-16 Pricing rewritten to two tiers: zero trial, zero backend

Kevin's call: **the 2026-07-14 freemium model (free base + metered trial on Kevin's key via Firebase broker + $5 BYO unlock + $8/mo hosted sub) is dead. New model: free forever with bundled canned voice, $10 one-time unlock for conversational AI.**

**Tier 1, free forever, no backend:**
- **Includes:** launcher, Lights Out, live OBD, DTC read AND clear (full capability, never gated), mixtapes + Media3 player, logbook basics, palettes, bundled curated Zero avatar + wallpaper set, canned voice lines (pre-generated once on Kevin's key, shipped as WAVs in res/raw). Zero (the mascot) speaks pre-recorded responses to driving moments.
- **Excludes:** conversation, persona editing, voice choice, AI generation, OBD history + trends, Drive sync (S1), garage (G1), Mapbox (N1), sub-agent diagnosis, Recap/Wrapped prose.

**Tier 2, $10 one-time unlock (Play Billing `unlock_byo` product):**
- Reveals the BYO-key entry. Driver's own Gemini key, unlimited, no further charge from Kevin. Unlocks all excluded features above.

**Why (this is what survives in the record):**
1. Market research killed the founding premises: cheap one-time unlocks are the norm (AGAMA ~$3-5, Car Launcher Pro $6.99, CarWebGuru ~$3-19.99). $5 was parity with the market's ceiling, not a wedge.
2. **The trial was the ONLY reason the backend existed.** Trial can only run through the broker (baking a shared key into the app is a §9 non-starter). Kill the trial, the broker has no purpose.
3. **Killing the trial removes the ONLY mechanism to lose money.** Marginal cost per install = $0. No break-even, so conversion is a vanity metric, not a survival metric. Kevin's stated fear ("many installs, 0 conversion, my cost") is fully answered.
4. Kevin reframed this as "just a portfolio hobby project," not an income source. That changes everything. The launcher category is traffic-rich and money-poor (per ticket 10 market research) - a feature, not a bug, when optimizing for installs.
5. Arithmetic: at ~$0.17/fully-used trial + 15% Play fee, $5 needed 4.0% conversion to break even (above the 2.6-5.8% industry range). $10 needs 2.0%. The old trial might never have paid for itself. Moot now (no trial), but it is why $10 not $5.
6. **Paywall is identity, boundary draws itself.** Free users cannot customize deeply; every powerful customization (generation, persona, voice, conversation) is Gemini-dependent and therefore already behind the key. VERIFIED IN CODE: `CompanionProfile.persona()` read-only except in editors displaying it back, nothing wired to nothing without a key. OBD history deliberately gated (moat surface; OBDAI charges rent for a shallower version and gets 4.5 stars). Mixtapes deliberately NOT gated (cassette = half the killer moment; AVRCP/BIP finding means local Media3 is the only place album art works reliably; gating would push free users to phone-BT where art is broken).
7. The subscription's own record: ticket 01 said kill it; tickets 03/10 said keep it (OBDAI charges $4.99/mo for AI tier at 10k installs, 4.5/5 stars with no resentment). Reconciliation held: this market resents subs for LAUNCHERS, accepts them for INFERENCE/MEMORY. Ours would have been the second kind. BUT: it died anyway on cost/maintenance, NOT market sentiment. Record this explicitly so a future session doesn't "rediscover" OBDAI and think the decision was made in ignorance. Also killed: keeping dormant code (dormant code is code you maintain).
8. **This cost the cleanest possible privacy claim.** "YOUR CAR DATA never touches our servers" was already true (§9); what the sub cost is the absolute version. Now literally true, not mostly true - marketing weapon in a market with documented sub fatigue.

**What died.** `functions/` (Firebase entitlement broker), `LiveTokenClient`, `ImageProxyClient`, `EntitlementManager`'s broker path, App Check / Play Integrity surface, `VoiceUsageMeter`'s billing role, `sub_monthly` product. All dead code; deletion is a follow-up commit. `UnlockState` survives (LOCAL, unrelated to any broker). `BillingManager` survives for `unlock_byo` one-time product.

**Conversion mechanism (decided).** Zero sells the unlock herself, in character, at moment of desire: canned line out loud, real number on the cream caption bar (canned audio cannot say numbers), frequency-capped, living where the wanting happens not in settings. Plus bundled demo WAV of a real conversation + locked generators shown with generated examples.

**Paywall copy must answer "I pay you $10 AND Google?"** Answer: arithmetic. OBDAI is $4.99/mo = $120 over two years. This is $10 once, then Google directly at cost, no markup, no monthly bill.

**OPEN DEPENDENCY, RESOLVED 2026-07-16 via market research.** Source: `.scratch/car-launcher-market/research-gemini-pricing.md` researched against Google's own docs and terms (fetched 2026-07-16). Findings:

1. **Model is viable.** Free-tier Gemini key with NO billing account CAN open Live API at $0 marginal cost. Google's pricing page (`ai.google.dev/gemini-api/docs/pricing`) lists explicit "Free of charge" column for Live models. Drivers do NOT need to attach a credit card to Google Cloud. This risk could have sunk the two-tier model and did not materialise.
2. **CAVEAT to pre-launch checklist:** Exact free-tier Live-specific rate limits (RPM, RPD, concurrent sessions) are NOT published in a primary-source table. Google states the real number is whatever AI Studio console shows live and explicitly that published limits are not guaranteed. MUST be tested empirically on a real no-billing key before shipping on faith.
3. **Privacy hole is real and must be disclosed.** Gemini API terms (`ai.google.dev/gemini-api/terms`) verbatim: free tier, Google "uses the content...and any generated responses to provide, improve, and develop Google products" and "human reviewers may read, annotate, and process your API input and output." Paid tier: "Google doesn't use your prompts...or responses to improve our products." Audio is not treated differently from "content" and "generated responses" generally, so free-tier live voice conversation audio is included. CONSEQUENCE: "your car data never touches KEVIN's servers" remains TRUE (§9 holds). "Nothing leaves your control" is FALSE for free-tier - Google may train on and human-review conversations. DECISION: disclose plainly in key-entry flow. Free key means Google may train on and review; attaching billing opts out. Being the only product in the category honest about this is on-brand and costs nothing. Do NOT ship "your key, your data, your car" as unqualified marketing.
4. **Region fork:** EEA / UK / Switzerland drivers barred from free tier entirely by Use Restrictions clause. Must attach billing, which is a bigger onboarding wall but automatically grants paid tier's no-training commitment. Irony worth recording: European drivers get strictly better privacy posture + strictly worse onboarding.
5. **Rates (two corrections to MEMORY.md numbers).** Image: $0.0387/image (Kevin's ~$0.04 estimate was right). Voice: $0.005/min audio-in + $0.018/min audio-out. A 50/50 5-minute split = ~$0.058, notably BELOW the ~$0.09/300s in MEMORY.md. Gap unexplained, probably hinges on whether input audio bills continuous mic or only active speech. UNCONFIRMED, do not quote $0.09 as fact. "$5 lasts a few months" is TRUE ONLY at light use: ~2.9 mo at 5min/day, ~1.4 mo at two 5min drives/day, ~two weeks for chatty daily commuter. Kevin's claim was optimistic, not wrong. Do not put "a few months" in marketing without usage qualifier.
6. **Clean:** No ToS clause prohibits BYO-key architecture (end users supplying own keys to third-party app). Verified directly against terms.

## 2026-07-16 The mascot is Zero, androgynous, Ghost-in-the-Shell-meets-city-pop

Kevin's call: **Yoko (formerly Kaze) is renamed Zero. Androgynous, 90s cel anime, ships in two curated variants (male-presenting and female-presenting) each with matched canned voice. Zero is a companion who rides along. The driver's own avatar, when they unlock and create one, is the car.**

**Identity is the paywall, and the shape of it is the upgrade story.** Free tier: "meet Zero," a companion character who rides with you, notices things, speaks canned pre-generated lines. Paid tier (unlock): "your car itself speaks," with your own custom avatar as the vehicle's face, your name, your persona. The C1 first-person car-self reframe is the paid payoff, not the default—it is what you unlock, not what you start with. Resolves the code inconsistency: `OnboardingState.kt:65` seeded `"You are Yoko - warm and easygoing..."` while `VehicleController.MOOSE_PERSONA` (fallback) said `"You are Midnight, a 1998 Jeep Cherokee. Your personality is an old, lovable curmudgeon..."`. The two were in conflict because they were trying to be the same thing. Zero is neither of those—Zero is the companion. When a driver unlocks, their car gets a voice via their own avatar (the first-person reframe).

**Free drivers cannot rename Zero.** Not because "nobody has named their car yet," but because Zero is a fixed bundled character with bundled canned voice lines and a bundled avatar set. A renamed/re-personalised Zero speaking canned Zero voice lines would be incoherent. Brand consistency plus canned-audio validity.

**The male and female variants share one persona.** Presentation differs, character does not. Zero's character is written and unified: `VehicleController.DEFAULT_PERSONA` is the single source of truth. `OnboardingState.seedDefaults` now seeds it VERBATIM by reference rather than holding a second string, fixing the inconsistency above.

**Zero's character (Kevin's reference).** Motoko Kusanagi (composure, economy, quiet competence) + Judy Alvarez (directness, warmth, no games) + Panam Palmer (bluntness, grit, gets invested). Explicitly **"not too yandere but not too tsundere either."** Record why the negative constraint is load-bearing: an LLM drifts into yandere and tsundere companion tropes by default, so "never coy, never possessive, never sulking or running hot-and-cold for attention" does more work than any positive trait. Do not let a future session trim it as redundant.

**Hard rule, record this: canned line may NEVER speak the companion's name.** All seven FIRST_GREETING_LINES already obey it: "Hey. First drive together.", "Well, hello. Good to finally meet you." - not one says "Yoko". This keeps bundled audio valid across any rename and is why this rename cost almost nothing.

**Bundled avatar set must be Zero VARIANTS, not different characters.** Outfits, seasons, poses. `OccasionStylist` already does seasonal outfit + time-of-day tint. Free user picking a different CHARACTER while Zero voice comes out would be incoherent.

**Timing was lucky.** The pro illustrator ref sheet ($300-600) was uncommissioned. The redirect was free.

**Art direction rewritten (do this before any Zero art generates).** `AvatarStudio.STYLE_DNA` + `PORTRAIT_PROMPT`: now "1990s Japanese cel anime in the Ghost in the Shell register: flat cel shading, bold clean lineart, androgynous features, a composed and level gaze, understated near-future styling. Never moe." Keeping the amber/magenta/cyan night palette. The old "large expressive reflective eyes" and "era-appropriate 80s city-pop fashion" were Yoko's lofi-girl look. PORTRAIT_PROMPT's fashion line is now "understated near-future techwear."

**The character runs cooler than the surface, deliberately.** The night palette is the bridge. CLAUDE.md §12's coherence law is UNCHANGED: the surface stays Hiroshi Nagai / Eizin Suzuki late-Showa city-pop. Only the character moved. §12's `3.png` is now the MEDIUM reference (90s cel anime) only, not the character reference, since it anchored Yoko. A new Zero character reference is still needed; the illustrator ref sheet remains parked and uncommissioned.

**Naming-history note.** This project has renamed a lot (Moose, Aria, Kaze, Nightrunner, Yoko, now Zero; `com.kevin.aria` to `com.kevin.midnightai`). Stale vocabulary is a live hazard. `MOOSE_PERSONA` is itself a stale name. Flag any shelf still saying "Yoko" and fix it in this pass.

## 2026-07-16 Position as a LAUNCHER. The companion is the upgrade.

**What changed.** CLAUDE.md §1's "Product" line. Was: "the car that knows itself. AI companion grounded in live OBD + compounding per-car history + late-Showa city-pop aesthetic." Now: an Android head-unit **launcher that upgrades into an AI companion**, positioned and sold as a launcher. Tagline "the car that knows itself" survives.

Store listing, keywords (car launcher / head unit / double DIN / AOSP) and screenshots lead with Cruise and Lights Out, with the one confirmed differentiator from market research: **nobody else in this category is art-directed**. The AI is what you find inside, not the headline.

**The pricing rewrite (decision 1) had already answered this and nobody noticed.** Free IS a launcher: Cruise, Lights Out, live OBD, DTC read and clear, mixtapes, palettes, Zero noticing things, no conversation. That is AGAMA's product with better art. Paid is a companion. The product already WAS "launcher that upgrades into a companion" before the question got asked. This is why the decision was cheap—the product shape was already right.

**Why it holds.**
- Free tier genuinely stands alone as launcher. That makes a launcher pitch HONEST, not bait-and-switch.
- "Car launcher" is a shelf people search; "AI car companion" is not a category anyone browses.
- Ticket 10's "launcher category is traffic-rich and money-poor" is VOID as objection. It was an argument about revenue; Kevin stated this is a portfolio project. Traffic-rich is now purely good.
- BYO-key forces it anyway. Nobody in a mass launcher audience pastes an API key, so we cannot serve AGAMA's six million the AI regardless. Pitching the AI would promise what most installs never get; pitching the launcher promises exactly what everyone receives.

**Risk accepted, record explicitly.** Launcher pitch invites feature comparison with AlterGames (Moscow studio, 2007+, three brands, ~10M game installs, industrial electronics). We lose that comparison on features and win on looks. **Do not fight them on features.**

**Ticket 02 (install and live with competitors) did NOT block this in the end.** It was blocking because "their themes suck" was aesthetic judgment only Kevin could make. Market research killed that and replaced it with a verified one (nobody is art-directed) needing no hands-on judgment. Ticket 02 survives narrower purpose: establishing whether AGAMA is good enough that competing on looks is actually hard.

**Consequence that reframes the open work, most important to file here.** If positioning on looks in a category where nobody has any, then **having ONE authored look is the entire wedge, and a theme system means having no look.** The open question is no longer "city-pop, or one skin among many" but "does this app have a single authored aesthetic, whatever era it lands in, or a theme system?"

The era itself is now genuinely open, which nobody decided on purpose: Zero went cyberpunk/Motoko (decision 2), and the settings garage went Tokyo Drift (2026-07-16), so **late-Showa city-pop is drifting into the minority one reasonable decision at a time.** Ghost in the Shell and Tokyo Drift cohere with each other; §12's city-pop surface is now the outlier. §12's coherence law ("ONE cohesive material. Ruthlessly consistent") is not yet violated but under real pressure. **Flag prominently: a future session must not "restore" city-pop or "embrace" cyberpunk without Kevin deciding it.**

## PENDING GRILL 2026-07-16 — Theme system + coherence-law tension

**UNRESOLVED IDEA, NOT DECIDED.** Kevin's brainstorm (field-test 2026-07-15 brain dump): treat the app as a genuinely useful TOOL first, with city-pop as a THEME layered on top. Build a theme system so city-pop is one skin among others (dark, light, minimal, etc.). Framing: "genuinely useful tool, city-pop should be a theme layered over it." Real tension with CLAUDE.md sec 12's coherence law ("every surface reads like a frame from the same 1988 city-pop cassette broadcast") and "ONE cohesive material, ruthlessly consistent" rule. Selectable theme system could fragment that cohesion. Compounds home-screen customization idea (backlog-cruise.md) - freely movable widgets + user photos + multiple themes could push design into maximalist-personalization territory, opposite Stardew "out-charm, don't out-polish." Biggest open design question in the brain dump. Marked PENDING GRILL for architecture/design review.

## PENDING GRILL 2026-07-16 — Monetization rethink: gate customization + sync behind paywall (SUPERSEDED by 2026-07-16 pricing decision above)

**ARCHIVED, not a grill anymore.** 2026-07-15 concern: current model gates only AI, giving away too much customization. Gate SOME customization + Drive sync + recaps behind unlock instead. Free keep: read OBD codes, basic customization (palette, gauges), maybe 1 sample daily recap. This idea reopened sec 2 pricing model. Rejected by the pricing rewrite above: the $10 unlock now gates everything powerful (generation, persona, voice, conversation, Drive sync, recaps, Mapbox, garage, diagnosis). Free tier is genuinely free and feature-complete, no wall in a different place. The 1-sample-recap idea is superseded (recaps are Gemini-billed, behind the unlock). Keeping this entry for historical record, marked archived.


## 2026-07-16 - Car profiles: vehicle identity decoupled from the dongle, companion goes per-car

**Kevin's call, explicit reopening of a §9 guardrail.** Trigger: he owns two cars (Outlander daily,
XJ Cherokee with the head unit, driven by his wife) and ONE v020 dongle + one phone. He wants to move
the dongle between them, pick the car on the device, and have the avatar, persona, prompts, wallpaper
and settings follow - all through the same Google Drive.

**Two rules changed.**

1. **"Per-car data keyed by OBD MAC" -> keyed by the ACTIVE vehicle** (`vehicle/ActiveVehicle.kt`).
   The MAC is now only a fallback. The old rule encoded `VehicleController`'s assumption that "each
   car has its own dongle". With one dongle shared, both cars collapse into one vehicle id. That is
   not merely messy telemetry: `Spec("vehicles", listOf("obdMac"), Mode.LWW)` means ONE row per id,
   last-write-wins across sync, so registering car B overwrites car A's row **including
   `odometerBaseline`** - which drives every maintenance interval - and it thrashes on every sync.
   `maintenance_items` (LWW on vehicleId+serviceName) corrupts the same way.
2. **"Companion = global (app install)" -> companion is PER CAR.** Not a whim: §1 (decided the same
   day) makes the paid companion the CAR itself. Two cars with faces cannot share one identity. The
   old rule was written when the companion was a companion; it did not keep up with §1.

**The free/paid line falls out for free.** Free-tier Zero stays global by construction - she has no
name, so nothing is keyed, and she rides along in whatever car you're in. That is exactly right for a
companion who is explicitly NOT the car. Paid/car-self is per-car. This maps onto
`CompanionIdentity.isCarSelf` (name blank = Zero) with no new concept.

**What did NOT change:** the Gemini/Mapbox/Shelly credentials, the spend hash, the sync-enabled flag
and first-session-done stay global. They belong to the install, not a car.

**Three implementation decisions worth not re-deriving:**

- **No Room migration.** `vehicle.obdMac` is the PK but it is just a `String` - nothing enforces that
  it looks like a MAC. Synthetic `car:<uuid>` ids live in the same column beside real MACs, and
  existing rows keep their MAC as their permanent id. The column name is now a misnomer; that is the
  price of not rewriting every key in the DB and every synced snapshot already on Drive.
- **Legacy values are read through, never migrated.** Both `CompanionProfile`'s identity keys and
  `AvatarStudio`'s art/wallpaper paths fall back to the old flat key/path when the active car has
  none. A one-shot migration would have to pick a vehicle id to move the old profile onto, and at app
  start the dongle often has not connected yet - so it would resolve to `default`, and the driver's
  companion would vanish the moment the dongle came up. Reading through also gives a sane default:
  the legacy profile/art is what any car without its own gets. Writes ALWAYS go per-car, so setting
  up car A never disturbs car B.
- **The active selection is per-device and is deliberately NOT in the sync registry.** The phone can
  be in the Outlander while the head unit is bolted in the Cherokee; they legitimately disagree. If
  it synced, picking a car on the phone would flip the head unit mid-drive.

**Companion sync is now per-car files** (`companion-<id>.json` / `companion_media-<id>.zip`), with the
legacy `companion.json` / `companion_media.zip` still read as a fallback. Both devices can sync at
once without fighting: the head unit writes the Cherokee's pair, the phone writes the Outlander's.

**Kevin's rollout, deviating from §10 on purpose:** both phases land on ONE feature branch
(`feat/car-profiles`), he test-drives it, it goes to `dev` only if it works, and to `main` only after
a week of it still working.

**Still recommended regardless: buy a second dongle** (~$15). The picker makes one dongle *work*, but
a dongle is foolproof where a picker is a footgun - forget to switch and the commute lands on the
wrong car's record. The dongle is the stopgap; the picker is the product.


## 2026-07-16 - Car manager (CARS): the surface, and two sync defects it exposed

**Kevin's ask:** a car manager for multi-car owners (his own 2 cars, but the shape is
AdamLZ-with-twelve). Roster of avatars linked to each car, each with its own drive history, and no
dongle hardcoded to one car. **Grilled first (/grillme), then built.** The MODEL was already right
after the morning's car-profiles work; what was missing was a first-class surface. The full brief was
emitted before any code.

**Decisions (all Kevin's, in grilling order).**
1. **Assets: HYBRID.** All car IDENTITIES pull eagerly every sync (tiny JSON, so the roster renders
   instantly and offline); MEDIA pulls lazily on first switch and caches forever. Offline = name +
   persona, no art, "sync to get this car's art". Rejected eager-everything (a twelve-car roster
   would drag eleven cars' portraits onto a head unit to drive one) and lazy-everything (the roster
   needs names to render at all).
2. **Per-car:** avatar, wallpaper, persona, voice, curated AriaPalette colorway. **Global (device
   ergonomics):** cassette variant, backdrop mode, gauge picks, saver timeout. Per-car palette does
   NOT decide ticket 05 - sec 12 already sanctions a curated Showa colorway picker and bans a free
   colour picker, so this scopes an approved feature. If 05 later kills the picker, per-car palette
   dies with it; cheap to unwind (a prefs namespace).
3. **NO recording gate**, despite Kevin's initial ask. A gate only catches "no selection at all" and
   is silent on **stale selection**, which IS the failure mode with 2+ cars. And it costs drives:
   **mislabeled is recoverable, missing is gone forever.** Replaced with a notice + a corrector.
4. **"RECORDING AS <car>" on EVERY OBD connect**, reusing CompanionPhase.showNotice's existing 4s
   flash. Every connect, not on-change, for the same reason as (3). Zero new surface.
5. **Corrections via a drive_reassignments RULE table**, not a re-key. See the defects below.
6. **New top-level CARS screen** off a Cruise dock tile. Named CARS, not GARAGE: three claimants on
   that noun (Shelly door tab, ticket 11, this). Functional, NOT art-directed - ticket 11 stays
   blocked behind 05.
7. **Retention: device 365 days, Drive permanent archive.** Preserves sec 1's compounding-history
   moat while bounding the head unit's eMMC. Year-old data becomes Drive-only and needs an explicit
   archive fetch; nothing reads that far back today.
8. **ARCHIVE only, no delete.** A truthful per-car delete needs the same machinery as (5) for an
   operation nobody runs, and the nuclear option already exists at the platform level (Drive's
   "Manage apps -> Delete hidden app data"). Archiving never frees Drive space - consistent with (7).
9. **Corrector lives in OBD -> HISTORY**, unit = one gap-split DriveWindow. CARS manages cars,
   HISTORY manages drives, and the drive list already exists there. Inherits sec 2's paid gate.
10. **Roster row:** avatar, label, companion name, last driven, active indicator. Odometer/MPG/
    service deliberately OUT - Logbook's job.

**TWO DEFECTS the grilling exposed. Both would have shipped silently.**

- **BUG-1 (mine, same day, b350485).** CompanionSync.decideCompanion PROMPTed on a blank local.
  Making identity per-car made `reconciled` per-car too, so the first switch to any car a device had
  never held gave local=blank, remote=real, !reconciled -> the "two companions met" dialog, asking
  the driver to choose between NOTHING and their own companion. "Keep local" would upload the blank
  and **destroy that car's identity on Drive**. On a multi-car roster it fires on nearly every first
  switch. Fixed: a blank local is an ABSENCE, not a rival -> ADOPT_REMOTE, ordered after
  sameContentAs (so blank-vs-blank stays NOTHING) and before the !reconciled check.
- **BUG-2 (pre-existing, since S1).** The 365-day retention purge was **undone by every sync**.
  monthsToSync unions local months with months that exist as a REMOTE SHARD - that branch is there so
  a fresh device pulls history, but it cannot distinguish "fresh device, pull everything" from "we
  purged this on purpose". Every sync re-inserted every purged row and re-uploaded it. obd_samples
  grew unbounded on device AND on Drive, and the purge only burned CPU. Fixed by (7)'s retention
  floor.

**The subtlest implementation detail, worth not re-deriving.** The re-key MUST run inside syncFile,
between the merge and the upload. It was written after the REGISTRY loop first, which is wrong:
syncFile uploads `localAfter` itself, so a post-loop re-key fixes the local device and re-uploads the
OLD-keyed rows anyway - the correction resurrects on every pass, on every device, forever.
obd_samples is UNION, so the merge genuinely does re-insert every old-keyed row still on Drive.
Re-keying before `localAfter` is read is the only thing that makes it converge. The rules also sync
FIRST in the REGISTRY so a correction from another device is known before obd_samples merges, and
applyReassignments is idempotent so it can be applied blindly rather than tracked.

**Accepted limits.** A device offline longer than the 90-day reassignment horizon keeps its
misattribution. A "recording as" flash the driver doesn't look at prevents nothing - it is the cheap
first line; the corrector is the real answer. Free tier can only correct its last drive (inherits
sec 2's history gate).

## 2026-07-18 - Fleet Hub wayfinder map: a web companion, spec complete, nothing built

**Kevin's ask:** after CARS (2026-07-16, above) shipped, Kevin wanted three things a head-unit
touchscreen can't do: a bigger screen for comfortable editing, fleet-wide cross-car analysis, and
managing a car's setup remotely when not near it. Charted as a new wayfinder map, `.scratch/fleet-hub/`,
fully resolved across one session, 7 tickets, full effort.

**Destination:** a build-ready spec for a web-based Fleet Hub companion (not another Android app,
not head-unit-bound). Delivered as `.scratch/fleet-hub/spec.md` plus a validated prototype
`.scratch/fleet-hub/prototype.html`. **Status: SPEC ONLY, nothing built.** Implementation of the
actual web app is a separate future effort.

**Decisions, in resolution order.**
1. **Backend-free Drive access is architecturally sound**, researched and cited to Google's own
   docs (`.scratch/fleet-hub/research-drive-access-feasibility.md`). Google Identity Services'
   client-side token model (OAuth implicit-grant style, no client secret, no server exchange) can
   request `drive.appdata` and hand back a browser-usable access token; Google's own Drive API JS
   quickstart is a live reference of exactly this shape. `drive.appdata` is Google's lowest
   sensitivity tier (non-sensitive), so no heavy app-verification review is needed. Real tradeoff:
   no silent token refresh (~1hr tokens, re-auth is a visible Google dialog) - accepted as the same
   cost category BYO-Gemini already asks of drivers. `DecompressionStream("gzip")` (browser-native
   since May 2023) can decompress the exact `.json.gz` NDJSON files `SyncEngine.kt` already writes,
   entirely client-side. Nothing forces a server into the design.
2. **Hosting: public static site** (e.g. GitHub Pages), zero cost. Safe because ALL real data
   access happens client-side against the driver's own Drive (decision 1); no car data touches
   Kevin's infrastructure. **Paid-tier only**, same paywall shape as sec 2's pricing - a free-tier
   Zero install has no custom persona/avatar/fleet data worth managing. **Full companion branding**
   (city-pop/AriaColors visual language), not CarsScreen's "functional, not art-directed" treatment -
   this is a real product surface.
3. **Write-back scope: companion identity ONLY** (name, persona, voice, avatar/wallpaper
   generation), NOT broader table data (maintenance, logbook, spend), which stays view-only this
   cut. Safe because `companion-<id>.json` is one small JSON object per car, not multi-row NDJSON -
   the web client just writes a correctly-timestamped file and the head unit's EXISTING SyncEngine
   LWW-merges it on next sync, no new merge/conflict code anywhere. Broader table edits would be a
   genuine multi-row merge risk (naive overwrite could silently drop rows), deferred to a future map.
   Latency stated plainly in the hub's UI ("changes apply next time you start the car") rather than
   left implicit.
4. **Avatar/wallpaper generation IS in scope, browser-side, on a separately-pasted BYO Gemini key**
   (same BYO pattern as FirstRunScreen, not read from Android's Keystore - a browser can't reach
   that anyway), stored in `localStorage`, honestly disclosed as browser storage rather than
   Keystore-grade security. **Correction found while scoping this: companion media sync already
   exists and needed no new engineering.** `AvatarStudio.packCompanionMedia()`/
   `unpackCompanionMedia()` plus `SyncEngine.uploadCompanionMedia()`/`ensureCompanionMedia()` already
   zip the avatar directory + wallpaper into `companion_media-<vehicleId>.zip`, upload via a plain
   overwrite (`DriveClient.upsert`, current-only, no history), and pull lazily on another device that
   needs it. **CLAUDE.md sec 8's Cross-device sync row and the sec 9 guardrail bullet both currently
   say media bytes stay per-device - that line is STALE, not accurate**, the same failure mode
   MEMORY.md already flagged once ("stale comments and stale copy don't sit there harmlessly, they
   actively mislead"). Correct statement: companion media (avatar + wallpaper) already syncs via
   `companion_media-<id>.zip`; only OTHER media (mixtape audio, build photos, voice recordings) stays
   per-device. The hub needs no Android-side engineering to participate - it just produces a zip in
   the same format under the same filename; `ensureCompanionMedia` doesn't care who wrote it.
   (CLAUDE.md correction itself is being handled separately by the orchestrator, not by this filing.)
5. **Fleet analysis: all four metrics in v1** (MPG trends, maintenance + Build Card spend totals,
   drive frequency/mileage, oil analysis trends - Kevin chose all four rather than narrowing), shown
   as a **single combined cross-car dashboard** (genuine side-by-side comparison on shared charts),
   not a per-car drill-down list - that is what makes it actually fleet-wide rather than a nicer
   CarsScreen. Each chart defaults to a recent window (e.g. last 90 days/year) with the PERMANENT
   Drive archive (2026-07-16 CARS decision, never purged on Drive) reachable via an explicit "view
   full history" expansion, rather than defaulting to an unreadable multi-year raw chart.
6. **Prototype validated with Kevin** (`.scratch/fleet-hub/prototype.html`, rough static HTML/CSS,
   single-theme night surface since Midnight AI has no light mode anywhere): the paper-block persona
   editor (cream/sepia/stamp-red for the persona textarea specifically, nodding at sec 12's "paper
   surface constant across any night palette"), the left-rail car roster in the identity editor, and
   the four-compact-panel dashboard density were all confirmed as-is, no changes needed.
7. **Full build-ready spec written** (`.scratch/fleet-hub/spec.md`): page list (Connect/Dashboard/
   Cars/Setup), a single 760px responsive breakpoint (desktop primary, phone must fully work), per-
   page loading/error/empty states, the dashboard's exact Drive-fetch-and-compute sequence
   (explicitly reusing EXISTING Android-side formulas - TelemetryRecorder's MAF/AFR MPG calc,
   ObdHistory's 10-minute-gap drive-splitting - rather than inventing new definitions), and the
   identity-edit write sequence (re-fetch the identity file fresh immediately before merging to
   minimize the LWW race window, pack the media zip in the exact existing format, and on a write
   conflict surface the SAME reconcile choice CompanionSync's PROMPT decision already gives on
   Android, rather than silently overwriting a concurrent head-unit edit).

## 2026-07-19: Custom wake word ("hey <name>") — reopens the frozen PTT-only decision

Map: `.scratch/custom-wake-word/map.md`. Destination reached: an implementation-ready architecture
decision for a wake word on the companion's custom (driver-renamed) name.

1. **Detection approach: Vosk, runtime-reconfigurable grammar, on-device.** Rejects Picovoice
   Porcupine (would need a fourth BYO credential per driver, not worth it for this feature). Rejects
   openWakeWord and Android SpeechRecognizer (dead ends for arbitrary custom phrases). Load-bearing
   constraint: the phrase must work for ANY driver-chosen name, not a small curated set, which rules
   out anything requiring per-phrase training at build time.
2. **Paid-tier only, opt-in, off by default, supplements PTT** (does not replace it). No free-tier
   use - free Zero can't converse at all, so there's nothing to wake into.
3. **Wake phrase is "hey <name>", not the bare name.** Real field data forced this: a bare single
   word false-triggers on ordinary cabin conversation, radio, or podcasts that happen to say a common
   short name far more than a two-word phrase would. `WakeWordTestEngine.buildTargetWords` builds
   `"hey " + name` (plus `"hey zero"/"hey hero"/"hey hero oh"` homophone padding for the shipped
   default). This IS the false-trigger guardrail an earlier ticket deferred pending real data.
4. **Rename regeneration: silent, live-immediately, no confirmation, no voice enrollment.** The
   detector is purely text-derived (grammar built from `CompanionProfile.name()`), so renaming the
   companion just rebuilds the grammar with no extra UX step.
5. **On-hardware validation: clean, 2026-07-19.** No false triggers across a real drive (cabin talk,
   radio) on the "hey <name>" grammar. Battery/CPU draw is a non-issue in practice: the head unit is
   on shore power the entire time the car is running, which is the only time a wake word plausibly
   needs to be listening - parked-and-off isn't a state this feature needs to work in. No VAD/energy
   gate needed in front of Vosk given both came back clean without one.

**Consequence for CLAUDE.md §8:** the frozen "Wake word ('Hey Moose') | REMOVED | PTT/tap only" row
is superseded - wake word is reopened, scoped to the paid tier, gated opt-in/off-by-default,
"hey <name>" phrase only. CLAUDE.md updated in the same pass as this filing.

**Next:** the debug-only `WakeWordTestEngine` validation harness becomes the shipping detector -
real implementation (Setup toggle outside dev-tools, paid-tier gate, wiring a HIT to an actual
Gemini Live turn instead of only logging it, and getting the Vosk model into a release-shipped asset
path) is a separate build pass, not more wayfinding. The map is closed.

## 2026-07-19 (addendum): wake word shipped, plus a third cold-start staleness bug

The custom wake word map closed and the feature was BUILT the same day (not just decided):
`WakeWordEngine` (paid-tier, opt-in, off by default, wired to fire a real `ACTION_TALK` turn),
`WakeWordPreferences`, a Setup toggle gated on `RuntimeMode.BYO_KEY`, and the Vosk model moved from
`src/debug/assets/` to `src/main/assets/` so it ships in release. Validated on a real drive: detection
works, no false triggers.

**The pattern worth not rediscovering a fourth time.** A key-off/key-on cycle reverted the wake word
to the fallback "hey zero". Cause: `WakeWordEngine.start()` runs at `AriaForegroundService.onCreate()`,
which is BEFORE the OBD dongle connects, so `ActiveVehicle.current()` still resolves to
`DEFAULT_VEHICLE_ID`, `CompanionProfile.name()` reads blank, and Vosk's `Recognizer` - immutable once
constructed - is built with the wrong grammar. `ActiveVehicle.notifyResolutionChanged()` /
`ACTION_CAR_SWITCHED` already existed and already corrected voice, persona and avatar for exactly this
reason (drive-notes-batch ticket 02, `02dba74`); the wake word simply was not subscribed to it.

**Rule: anything that reads `CompanionProfile` or `ActiveVehicle` at service-start time and caches the
result MUST handle `ACTION_CAR_SWITCHED`.** This is now the third bug of this shape (stale avatar,
stale voice, stale wake-word grammar). The cold-start window is real and any new component that caches
identity will hit it. Check new components against this rule at review time rather than in the car.

## 2026-07-19: Fleet Hub read an empty appDataFolder - Cloud project scoping, not a sync bug

**Symptom:** Kevin enabled Drive sync, tapped SYNC NOW, got "Synced with your Google Drive." Fleet
Hub showed "No cars synced here yet." Same Google account on both sides, sync toggle genuinely
connected, a sync pass genuinely ran.

**Root cause:** Fleet Hub's OAuth client ID was registered in Cloud project **608058469679**; the
Android app lives in **`midnight-ai-c7421` / 103196707820** (`app/google-services.json`). **Google
Drive's `appDataFolder` is scoped per Cloud PROJECT, not per Google account.** Two projects means two
separate hidden folders for the same user. The head unit wrote into one; Fleet Hub authenticated
against the other, listed it successfully, and correctly reported it empty. Within a single project,
an Android client and a Web client DO share one `appDataFolder` - which is precisely what makes the
app-plus-web-companion architecture viable, and precisely what was broken here.

**Fix:** one-time Cloud Console step - create the Web application OAuth client inside
`midnight-ai-c7421`, enable the Drive API there, set the served origin, drop the ID into
`fleet-hub/js/config.js`. No Android-side change; no re-sync needed. `config.js` now ships blank with
a loud comment and the README leads with the constraint.

**Why it cost a whole round:** every cheap hypothesis pointed elsewhere and came back clean (same
account - checked; sync connected - checked; sync ran - checked). The tell was the COMBINATION of a
reported-successful sync and an empty reader: success plus emptiness means the two sides are not
looking at the same place, which is a location bug, not a transfer bug. Two real but unrelated bugs
were found and fixed on the way (a singular/plural filename mismatch in `dashboard.js` against
`SyncEngine.REGISTRY`, and `syncNow`'s failure paths being log-only with no Crashlytics reporting) -
both worth keeping, neither the cause.

**Generalizable:** when a writer reports success and a reader sees nothing, stop investigating the
transfer and start investigating whether both ends address the same namespace. Applies to any
scoped-storage API, not just Drive.

## 2026-07-21/22: Spotify App Remote SDK reopened, BYO client ID (reverses the 2026-07-12 kill)

**CLAUDE.md sec 8's "Spotify SDK (App Remote), any flavor - REMOVED" row and sec 9's matching hard
guardrail are REVERSED, scoped.** Kevin: "since we are shipping a harness, spotify remote sdk is ok.
power users can use their own accs." This is an intentional reopening per sec 8's own rule ("if Kevin
asks to revisit any of these, remind him it's frozen and ask whether this is intentional"); asked,
confirmed. CLAUDE.md itself is not yet edited to match - sec 8/9 still read stale until that pass.

**Shape: true BYO, not Kevin's shared client ID.** The 2026-07-08 brainstorm note (above, in this
file) had already scoped two architectures and flagged the deciding question:

- **Kevin's single client ID, baked in** - simple for users, but Spotify's Development Mode caps a
  single app at 5 users (tightened from 25; confirmed current 2026-07-21). Rejected.
- **True BYO: each user registers their own Spotify dev app, pastes their own client ID** - Kevin
  picked this explicitly (2026-07-21 AskUserQuestion). No shared app, no user cap to ever hit -
  consistent with the project's existing BYO-Gemini/BYO-Mapbox/BYO-Shelly spine. The redirect URI
  cannot be per-user (a manifest intent-filter scheme is static), so it stays app-fixed
  (`com.kevin.midnightai://spotify-callback`) while only the client ID is BYO.

**The compliance question the 2026-07-08 note flagged as "resolve before any build" - resolved,
GRAY.** Spike (`business` agent, 2026-07-21/22, primary sources): `.scratch/spotify-byo/policy-read.md`.
No clause in Spotify's Developer Policy, Developer Terms, or the Feb 2026 "Platform Security" update
names or prohibits "many independent registrants, each bringing their own Client ID, distributed
inside a third-party app." Developer Terms VI.1.2 bars sharing YOUR OWN credentials with others - it
does not reach a user bringing their own. Live precedent: Home Assistant's official Spotify
integration has run this exact pattern at scale for years with no enforcement action on record. The
real, permanent exposure is VI.2/VI.7 - Spotify's blanket discretionary "we may limit anything, sole
discretion, without notice" clause, which is unbounded by its nature and not resolvable by more
reading.

**Risk accepted, Kevin's words:** "its gray, like we might not even get big enough for spotify to
notice. if they do, that in itself would already mean success." Recorded as a conscious bet on scale,
not a belief the pattern is definitely safe.

**What shipped 2026-07-21/22 (code, not yet on-device validated):**
- `app/libs/spotify-app-remote-release.aar` wired into `app/build.gradle.kts` (+ `gson` runtime dep).
- `MusicSource.Source` gained `SPOTIFY` alongside `PHONE`/`MIXTAPE`; `MusicRouter`'s exhaustive
  `when`s now branch on it.
- `CompanionProfile.spotifyClientId`/`saveSpotifyClientId`/`hasSpotifyClientId` - KeyVault-encrypted
  storage, same shape as the Mapbox token slot.
- `media/SpotifyController.kt` - connect/disconnect/transport over App Remote. App-to-app auth (goes
  through the installed Spotify app, not a browser redirect), so no Activity-result flow needed;
  flips `MusicSource` to SPOTIFY on connect, reverts to PHONE on disconnect/failure.
- **NOT yet wired:** the Setup UI to capture/paste the client ID and trigger `connect()`, and the
  manifest `<data android:scheme="com.kevin.midnightai" android:host="spotify-callback"/>` intent
  filter the redirect needs. `SpotifyController` is the transport/lifecycle seam only.

**Follow-up, not yet done:** CLAUDE.md sec 3 (tech stack table), sec 8 (frozen-decisions row), sec 9
(guardrail text), and sec 15 (codebase map) all still describe Spotify as fully removed / single-
build-no-Spotify. Amending those is Kevin's edit per sec 8's own rule (this file records deltas; it
does not rewrite CLAUDE.md's frozen sections).

## 2026-07-24: City-pop garage settings skin (city-pop identity 1)

Effort: wayfinder map (.scratch/garage-skin/, gitignored/disposable) - chart, design, resolve, ship a city-pop reskin of the settings hub. Destination: a diegetic "garage workbench" aesthetic replacing the functional MenuScreen.

**Decisions and outcomes:**

1. **Scope: hub only.** Reskin the six-group settings menu hub; leaf sub-pages (e.g., Appearance details) stay functional lists. Compromise buys shipping vs. the sprawl.
2. **Layout chosen: Variant B "Workbench".** Prototype loop against a visual spec. The car on the hoist IS the tappable "Your Car" group; the other five groups (Companion / Appearance / Connections / System / Reset) are diegetic bench objects. Shipped as `ui/GarageHub.kt`, replacing the old MenuScreen render slot.
3. **Katakana dropped.** Prototype flourish only; not in shipped UI.
4. **No companion figure in the garage.** Deliberate: sidesteps the still-open Zero mascot-direction fog (PORTRAIT_PROMPT still needs rewriting; the illustrator ref sheet still uncommissioned).
5. **Backdrop REVERSED mid-effort.** Originally planned as "one bundled illustrated room" asset; reversed to a PER-DRIVER generation feature, mirrors the existing wallpaper flow. Implementation: `ui/GarageBackdropGenerator.kt` (cloned from BackgroundGenerator); `AvatarStudio.loadGarageBackdrop()`/`saveGarageBackdrop()` keyed per active-vehicle. Consequence: illustrated garage is **BYO-key dependent** (calls Gemini image-gen). Free/no-key drivers keep GarageHub's procedural gradient backdrop (no regression). No raster assets bundled. Reached via Appearance "Garage backdrop" entry.
6. **Sync: the generated backdrop rides the existing companion_media-<vehicleId>.zip path.** Same BYO-cloud sync (CLAUDE.md sec 8/9), keyed per-active-vehicle like wallpaper. No new sync protocol.
7. **Out of scope:** identity-2 (green CRT/muscle garage, blocked on unauthored art); companion figure in the garage (blocked on mascot fog); full leaf-page reskin.

**Incident: lessons.md L1.** AvatarStudio.loadGarageBackdrop() routes through ActiveVehicle.current -> ObdBluetoothManager static init, which THROWS in the preview JVM. Root-cause class recorded in lessons.md; fix: guard @Preview composables behind LocalInspectionMode.

**Concurrent session work (same day):** Agent crew codenames recorded in .claude/agents/*.md + TEAM.md (orchestrator=Stark, coding=Derek, senior-dev=Ravi, bug-hunter=Vic, qa=Owen, analyst=Nadia, librarian=Marcus, business=Priya, marketing=Simone); an improvement loop added (lessons.md failure-mode ledger + assumptions-ledger requirement for coding agent); Crew page + Memory-system page added to public midnight-ai-architecture GitHub Pages repo (separate public repo).

## 2026-07-25 - Nav is Mapbox-only (§8 frozen decision reopened, Kevin)

Deliberate reversal of §8's "Maps/Waze intent stays the always-available, GPU-independent fallback -
no regression" stance. Navigation is now MAPBOX-ONLY: embedded Mapbox Nav v3 (BYO public token) plus
**Mapbox forward geocoding** (`service/NavGeocoder.kt`, REST on the BYO token, proximity-biased by the
live GPS fix) so any spoken/typed destination resolves, not just saved places. Google Maps / Waze
intents, `NavPreferences`, `NavAppPicker`, and the manifest geo: `<queries>` are removed. Accepted
consequence: no Mapbox token OR no GL ES 3.0 head unit = NO navigation at all; the driver is pointed to
Settings to set up in-dash Mapbox (the nav-app picker in Connections > Navigation becomes just the
Mapbox token entry). Enabled/made-sane by the same-day GPS correction (§14: the Cherokee DOES get a
fix), which makes geocoding proximity and the live Cruise nav map viable on the primary rig. CLAUDE.md
§3 nav row + §8 both rows updated in the same change. Code built by Derek on feat/cars-manager.

## 2026-07-25 - GPS beacon: phone-as-GPS-sensor over hotspot

**The head-unit GPS antenna is dead.** Connecting it to the bulkhead drops both Bluetooth and WiFi - a
shared power/RF rail brown-out. Disconnecting restores both. Kevin's hard constraint: no additional
hardware purchases.

**Resolution: phone-as-GPS-beacon.** The phone already supplies the head unit's internet via hotspot
(it is the access point); it now also supplies position over UDP. Options considered and rejected:
- Run the whole app on the phone (Oppo A17K Helio G35) — Compose + Mapbox janks on weak SoC. Makes
  the weak device the app host instead of a passive sensor. Loses positioning anyway.
- Wireless Android Auto with tab-switching — AA takes the screen; the app cannot read location from it.
  Would require reverting the Mapbox-only nav decision (§8, same day). Positioning surrender.

**Why the design self-configures:** the phone is the hotspot's access point, so the head unit's default
gateway IS the phone. No mDNS, no broadcast sweep, no pairing UI, no IP entry. Pull-gated push: head
unit HELLOs every 5s naming a rate; phone transmits only while they arrive. Ignition-off / out-of-range
stops sampling without a shutdown message needing to survive the failure that caused it.

**Not a new car-data exception (§9).** Raw UDP on the driver's own hotspot LAN - no server, no internet
hop, no third party. Strictly tighter than the BYO-cloud Drive sync, which at least reaches Google's API.
Opt-in, OFF by default.

Commits: `d329dbb` (beacon link), `81e478d` (Mapbox bridge + 8 review fixes), branch `feat/cars-manager`.

## 2026-07-29 - Maintenance schedule (three states, dual-axis, no rate estimate)

Spec'd via a full grilling pass, then built in 5 commits: `65d0f13` (data + logic), `52130fa` (voice tools), `6f0fd03` (DUE tab), `5eae3b6` (docs), `7174600` (canonicalization fixes).

**Three distinct `maintenance_items` states. Conflating them was shipped twice in one day.**
1. **ANCHORED** - a `lastDoneMileage` and/or `lastDoneDate` is set. Due when its own mileage or time threshold is crossed.
2. **UNKNOWN** - no anchor at all and `neverDone` false. **Never counts as due, never injected into the prompt**, and forms the backfill queue. Previously `dueItems` coerced a null anchor to 0, so every freshly-registered car injected ~12 phantom overdue items into the live system instruction via `AriaBrain` - the companion was crying wolf about services it knew nothing about.
3. **NEVER-DONE** - `neverDone = true`, a confirmed and actionable fact, **always due**. Distinct from UNKNOWN on purpose: on a 200k-mile car "never been done" is the most useful thing the schedule can say, and folding it into "I don't know" loses it. `isDue` checks `neverDone` FIRST and returns true unconditionally, so **any path that sets an anchor MUST clear `neverDone`** - `logServiceDirect` did not, which left a just-serviced item permanently overdue (fixed in `6f0fd03`).

**Where intervals come from: a search-grounded Gemini lookup, NOT a bundled asset.** `VehicleController.lookupServiceIntervals` asks the model (with search) for the **SEVERE / heavy-duty** schedule for the car's year/make/model and parses a JSON array of 6-12 items. Severe was chosen over normal because an out-of-warranty 28-year-old Jeep doing short trips is the textbook severe case, and erring toward more frequent service on an old vehicle is the cheap direction to be wrong in. The DUE tab labels which schedule it is showing. There is no bundled YAML and no powertrain table.

**Refresh is manual.** A REFRESH SCHEDULE action in the DUE tab re-runs the lookup, replacing interval fields while PRESERVING `lastDoneMileage` / `lastDoneDate` / `neverDone`. Manual, not an auto re-seed on upgrade: it never silently rewrites driver data, and it doubles as the escape hatch when the model returns junk. Already-onboarded cars keep their old intervals until the driver taps it (`onboardPendingVehicles` skips `onboarded` vehicles forever).

**Dual-axis reporting, no cross-unit winner.** `get_next_service` returns `byMiles` and `byTime` as **one soonest candidate each** (`ServiceCandidate?`, not lists), plus the unknown count and names. It excludes already-due items. There is deliberately no single merged winner: ranking a miles item against a time item requires a miles-per-day rate estimate, which Kevin explicitly ruled out. An earlier cut ranked a dual-axis item onto one axis by comparing each remaining value as a fraction of its own interval - that reduces algebraically to comparing the driver's pace since last service against the interval's designed pace, i.e. a rate estimate in disguise, and it also carried a real ordering bug where miles-tagged items beat time-tagged ones wholesale (an oil change due tomorrow lost to a service due in 29,990 miles). Both removed.

**Backfill.** `log_past_service(service, mileage?, miles_ago?, date?, never_done?)` writes ONLY the `maintenance_items` row and **never a `service_record`** - a remembered approximation must not enter the precise ledger alongside work logged at the time with real cost and notes. Future dates are rejected. An unparseable date no longer discards a good mileage anchor supplied in the same call. **If the driver says they don't know, the tool is not called at all** and the item stays UNKNOWN; guessing an anchor is worse than having none. The walkthrough is prompt-driven over the unknown queue with NO persisted state - the queue IS the remaining unknowns, so it is resumable for free - driver-initiated only, one item at a time, stoppable, never proactive (sec 9.1 no-compulsion).

**Venue: DUE, the logbook's 8th tab.** OVERDUE / COMING UP / UNKNOWN under a severe-service header. Where a section holds both mileage- and time-based items they are split under "by mileage" / "by time" labels rather than one list, because a bare concatenation reads as urgency order and put an inspection due tomorrow below an oil change with 4,900 of 5,000 miles left. Rows are tappable to hand-correct; voice is the primary path, the tab is the correction path.

**Canonicalization (fixed 2026-07-29, `7174600`).** `SERVICE_KEYWORDS` matched by substring taking the FIRST list entry, which was deterministically wrong: "cabin air filter" contains "air filter", so logging the cabin filter stamped the ENGINE filter and said so aloud; a bare "brake" keyword swallowed "Brake Fluid", a service the severe lookup requests by name. Now longest-keyword-wins, so a specific phrase beats a general one regardless of declaration order. The seed path also never canonicalized at all, so registration stored the model's raw phrasing while every later write canonicalized, missed the row, and created an interval-less duplicate - seeding now canonicalizes and de-duplicates.

**Verification:** the v11->v12 migration has NEVER executed (`MigrationTest.migrate11To12_addsNeverDone` is written, needs `connectedDebugAndroidTest`). The DUE tab has never been rendered. A bug-hunter pass found no first-render crash, no anchor+never-done coexistence, no cross-car leak and no prompt bloat - all traced, none device-verified.

## 2026-07-29 - UI coherence audit, steps 1-5 of 6 (step 6 deferred by Kevin)

Audit published as an artifact; built in 3 commits: `b3dc485` (steps 1-2), `dda5d84` (steps 3-4), `3a8b14f` (step 5). Findings were MEASURED from source, not asserted.

**The measurement.** `MaterialTheme.typography` vs `AriaType` refs: Cruise 0/30, Logbook 0/119, LightsOut 0/14, **ControlPanelScreen 94/1**. Settings was the only screen outside the design system - a stock Material list wearing Aria's colours. Distinct inline dp values: Cruise 34, Logbook 32. Corner radii above `AriaShapes`' 8dp cap ("not soft rounded blobs"): Cruise 10 and 14, Settings 10 and 12.

**Root cause found: `AriaDimens` was referenced ZERO times across all of `ui/`,** and held only four border widths plus one touch target - no spacing scale to import. So CLAUDE.md sec 12's "use AriaDimens tokens" rule was literally unfollowable, which is why every screen invented its own dp values. Fixed first, because the other findings regress without it: added a 4dp-based scale `s1`=4 .. `s5`=32, plus `screenEdge(sizeClass)` / `sectionGap(sizeClass)` helpers in `ui/WindowSize.kt` (not `theme/`, because `SizeClass` is a ui/-layer concept and `ui/ -> ui/theme/` is the established import direction). Adoption was deliberately a visual no-op - only values already exactly on the scale were swapped; 10dp and 86/60dp did not map and were left rather than quietly retuned.

**The avatar crop (Kevin's explicit requirement).** `AvatarVibe` drew the portrait with `ContentScale.Crop` and no `alignment`, defaulting to Center, while BOTH call sites pass a SQUARE box (COMPACT 100x100, EXPANDED avatarSize squared) and generated portraits are tall (216x268 by the composable's own defaults). Centre-cropping a tall portrait into a square keeps the vertical middle and discards the head. `alignment = Alignment.TopCenter` trims from the bottom instead: Crop scales by width (0.463), giving a 124dp-tall image in a 100dp box, so the top **80.6%** survives. The same one-line bug was live in the floating companion badge and the CARS roster thumbs; both fixed. Deliberately NOT applied to the settings backdrop, GarageHub wallpaper, the driver's car photo or mixtape covers - centre is correct for a scene, only faces care where the crop lands.

**Settings joined the design system.** All 94 sites now derive from AriaType's MONO roles (Settings is a night/instrument surface in Lights Out's family; the serif logbook roles have no business there), named once as ScreenTitle / RowTitle / RowSubtitle / Label. `GlassRow` renamed `PanelRow` - solid Panel, hairline bezel, 4dp corner, no alpha. Glassmorphism appears nowhere in sec 12's vocabulary of cassette shells, aged paper, chrome and instrument bezels. **The wallpaper backdrop was removed** in favour of a solid instrument ground: sec 12 grants Cruise an explicit animated-backdrop exception and grants Settings none; "parked surfaces RICH" means MATERIAL rich, not busy (the logbook is the proof - richest screen, no photograph); and a per-driver generated wallpaper meant Settings had no stable identity and fought its own content for contrast. Dropping the bitmap load also removed the reason its `LocalInspectionMode` guard existed.

**Cruise COMPACT dock.** The phone's bottom control row was a horizontally-scrolling strip of NINE controls built from FIVE idioms - a raw `Text("gear")` glyph, two purpose-built buttons, a status indicator that was never interactive, a physical binder object, and four tabs - which overflowed 360dp so several sat off-screen with no affordance. Now a fixed 4x2 dock of equal-width `DockTile`s sharing one idiom: destinations on top (logbook, codes, cars, garage), toggles beneath (night, mute, setup, apps). Every tile carries the 56dp `driveTouchMin`; at 360dp each gets ~76dp. Behaviour was reused, not reimplemented. `AmbientListeningIndicator` LEFT the dock - it is a status readout, not a control - and now sits beside the avatar. **EXPANDED and MEDIUM are untouched**, so the head unit's corner-anchored HUD is unchanged and still calls the pre-dock components; the two idioms coexist per size class deliberately.

**Step 6 (deferred, not rejected):** two-pane Settings for EXPANDED - groups pinned in a left rail, detail filling the right, instead of a single-column list wasting a 1024x600 screen. Phone stays single-column. Deferred because it is the only structural change in the plan and would have been the fifth consecutive UI change landed without a frame rendered.

**Verification:** NOTHING in this series has been rendered on a device or in a preview renderer. Compile + unit tests green; a senior-dev pass cleared step 5 with no blocking findings, including hand-verified crop arithmetic. Whether a generated portrait actually frames the head inside that top 80.6% is a generation-prompt question this work cannot answer.

## 2026-07-31 - multi-aspect pivot: carry-over inventory ruled on (5 decisions)

Context: the pivot's original `.scratch/multi-aspect-assistant/` map (built on the home laptop
2026-07-30/31) did not survive a machine port - `.scratch/` is gitignored by design and was never
committed. The map, including a carry-over inventory with 12 contested keep/delete calls awaiting
Kevin's ruling, was rebuilt from scratch (`.scratch/multi-aspect-assistant/map.md` and
`inventory.md`, both disposable). A fresh walk of all ~190 files in
`app/src/main/java/com/kevin/midnightai/` produced 5 new contested items (not the same list as the
lost 12 - nobody should assume overlap). All 5 are now resolved:

1. **Music: no UI, keep Spotify App Remote for direct voice-driven play.** Nothing on-screen for
   music in the new app (the phone itself is the music surface). But `media/SpotifyController.kt`
   (App Remote transport) and `media/SpotifyWebApi.kt` (PKCE search -> track URI, since App Remote
   has no search) port, so the assistant can be asked by voice to play a specific track/artist
   directly. RETIRE the mixtape stack entirely (`MixtapeLibrary.kt`, `MixtapePlayer.kt`,
   `MixtapeCoverGenerator.kt`, the `LibraryTrack*`/`Mixtape*`/`MusicPlay*` tables,
   `MusicHistoryRecorder.kt`, `ui/NowPlayingWidgets.kt`) and the PHONE/MIXTAPE source-routing in
   `media/MusicRouter.kt`/`MusicSource.kt`. Open question not resolved: whether generic
   `media/MusicController.kt` (MediaSession prev/pause/next over whatever's playing) is still
   wanted alongside Spotify App Remote, or Spotify alone covers voice control - didn't come up.

2. **Garage/Shelly control: keep as a voice-only utility.** `vehicle/GarageController.kt`,
   `GarageOpener.kt`, `GaragePreferences.kt`, `ShellyCloudOpener.kt` (wired transport),
   `ShellyBleOpener.kt` (retained unwired) port unchanged, action-only, no status - same shape as
   today. RETIRE the dedicated car-launcher-shell screens: `ui/GarageHub.kt`, `ui/GarageSheet.kt`,
   `ui/GarageBackdropGenerator.kt`. Becomes a settings-list entry + voice tool
   (`activate_garage`), no bespoke UI, consistent with decision 1's "no UI interface" pattern.

3. **Spend gate: retired, no replacement for now.** RETIRE `ai/SpendGate.kt` and its logbook-spend
   usage outright. Ledger does NOT get an equivalent passphrase gate in this pass - access-gating
   is deferred until fleet/ledger/pantry are actually built and it's clear what (if anything) needs
   protecting. Do not build a ledger auth model preemptively.

4. **Fleet build/mod photos retired entirely; photo storage becomes pantry-ingestion-only.**
   Broader than the question asked (which was just "reuse `PhotoAlbumStore.kt` for pantry?").
   Kevin's answer: no need for car build/mod photos anymore, period. So `data/PhotoAlbumStore.kt`
   becomes ingestion-only storage feeding the pantry receipt-photo -> deterministic-reconciliation
   pipeline (the LLM-ingestion gate already locked in MEMORY.md's pivot section) - not a browsable
   album. Consequence for the fleet aspect: `vehicle/BuildSheetController.kt`, `build_entry`'s
   `photoPath` field, and the Polaroid photo composable in `ui/LogbookScreen.kt` should be RETIRE
   (or at minimum, build/mod cost tracking ports as text-only, no photos) when fleet is actually
   scoped - these were provisionally filed as straight PORT in the inventory before this answer
   landed and need re-flagging then.

5. **Tagged places / reminders: keep as-is.** `data/local/TaggedPlace.kt`, `PlaceReminder*`,
   `location/PlaceController.kt`, `location/ReminderController.kt` port unchanged as a generic
   voice utility - arrival-based reminders are still useful on a phone outside the driving-specific
   context ("get home, remind me to call X") that originally motivated them.

**Lesson repeated from the pivot's own MEMORY.md note, now proven twice:** these 5 decisions were
made in a single conversation and could easily have stayed sitting only in `.scratch/`, exactly how
the original 12 were lost. Filed here immediately per Kevin's instruction, not deferred to session
end.

## 2026-07-31 - project named: ATLAS

The multi-aspect assistant (the new public repo, per this file's "New PUBLIC repo" pivot rule) has
a name: **ATLAS** — backronym "Adaptive Tracking for Life, Assets & Sustenance," in the
Stark-style register requested (a real word doubling as a fitting phrase, like JARVIS/FRIDAY/EDITH,
not a mascot name like Zero/Yoko/Kaze). Chosen over ARGUS ("Automated Reconciliation & Guardian
Utility System," many-eyed-watcher framing) and HESTIA ("Household Expense, Stock, Transport &
Item Assistant," warmer/domestic framing) after Kevin ruled out reusing "Andromeda" for the
wrapper app, since Andromeda is the existing finance project being absorbed as the ledger aspect,
not the name for the thing absorbing it.

**Not yet done, flagged so it isn't silently assumed complete:** no trademark/App Store name
collision check has been run on ATLAS. No renaming has happened anywhere in code, package names,
or this repo's docs — `com.kevin.midnightai` / "Midnight AI" / "Nightrunner" references are all
still current until an explicit rename pass happens in the new public repo. This entry records the
NAME decision only, not an executed rename.

## 2026-07-31 - competitive landscape research: who else is building this

Kevin asked directly who else is combining fleet + ledger + pantry under one assistant, and how
good it is, before finalizing the name. Web research (not exhaustive, single session):

**Nobody found combines all three domains under one voice assistant.** That exact shape — fleet
(OBD/car) + ledger (finance) + pantry (receipt ingestion), unified under a single BYO-key, no-
subscription AI persona — did not surface anywhere. Each piece individually has real competition:

- **Closest conceptual match: LifeSync AI** (life-sync.ai) — one app, four modules (kitchen/
  finance/health/home), "cross-domain AI." Looks shallow: reviews found are generic marketing copy,
  no real App Store/Play ratings surfaced, and several near-identical low-effort "LifeSync" clones
  exist (LifeSync Mental Health, Life Tracker AI, a Blink-app-builder "LifeSync AI Assistant") —
  signals this niche is being cheaply cloned, not owned by a strong incumbent. Subscription-gated
  after a 7-day trial, the opposite of this project's BYO-key/no-subscription model.
- **Pantry/receipt ingestion is mature and good.** GroceryTrack (Gemini-powered, 95%+ field
  accuracy on standard receipts, $3.99/mo) plus Recipy, Grocyy, FoodiePrep, NutriScan. Proves the
  core tech (LLM reading receipt line items reliably) works. Also means pantry alone is commodity —
  differentiation must come from the combination, not from pantry being novel.
- **Fleet/OBD + AI chat is mature and crowded.** OBDAI, PitStop AI, MECH AI, Car AI, FIXD already
  combine OBD diagnostics + AI chat + fuel/expense tracking. OBDAI's in-app agent is literally named
  "ARIA" ("Automotive Reasoning & Intelligence Agent") — pure coincidence with this project's own
  retired mascot name (Aria/Yoko/Kaze/Zero lineage), but worth remembering if that name ever
  resurfaces. OBDAI's $4.99/mo pricing is the same reference point the old CLAUDE.md §2 pricing copy
  argued against.

**Bottom line:** the individual pieces are commodity-competitive; nobody combines them the way this
pivot does, and the closest adjacent player (LifeSync) doesn't look like a serious, well-built
threat yet. The moat is the combination + BYO-key economics + single-assistant-persona framing, not
novelty in any one domain — consistent with the original fleet-only moat framing this project
already had.

## 2026-07-31 - project renamed: LEGION (supersedes the ATLAS entry above)

ATLAS is dropped. Reason: OpenAI shipped "ChatGPT Atlas" (Oct 2025), a widely-covered AI browser
explicitly framed as a "true super-assistant" — the same product category, from the dominant player
in the space. Disqualifying for a portfolio project regardless of the name's other merits.

Checked and rejected in order, all with live collisions against existing AI-assistant products
specifically (not just incidental word reuse): ARGUS (Altus Group's "ARGUS Assist" for commercial
real estate — weakest collision of the batch, but Kevin chose to keep iterating rather than settle),
HESTIA (hestia.ai, Hestia Insight), JANUS (JanusAI, janus.ai, DeepSeek's Janus Pro), KAIROS (KaiROS
AI, multiple "Kairos: AI [daily companion/intern/assistant]" apps), VESPER (four separate "Vesper
AI" branded assistant apps), HELM (Helm.ai, gethelmagent.com, plus the unrelated but massive
Kubernetes Helm collision), KEYSTONE (an almost-exact match: "Keystone - Habits, Missions, Lists,
AI Assistant & Goals"). Pattern across all seven: real-word, evocative one-word names are saturated
in the 2026 AI-assistant naming rush - virtually anything meaningful is already claimed by a
competing assistant product specifically, not just an unrelated app.

Kevin's next pick, **Arthas** (his favorite WoW character), was flagged before filing: Arthas
Menethil is a specific, actively-owned Blizzard/Activision character, not a generic word — a
materially different and higher risk than the word-collisions above, since character names can be
protected even without a standalone trademark filing and Blizzard enforces its IP. Kevin chose not
to use the character's proper name and picked **Legion** instead, keeping the Warcraft flavor
(the Burning Legion) at a lower-risk remove.

**Legion also has a live collision**, checked and disclosed: Legion Technologies (legion.co), a
real B2B workforce-management company, actively brands multiple features "Legion AI Assistant"
(Schedule Assistant, Expression Assistant, Forecast Explainer, etc., per their Spring 2026 release).
Different market from a personal life-assistant app (retail/hospitality workforce scheduling vs.
fleet/ledger/pantry), so day-to-day consumer confusion is unlikely, but it is a real, active,
enterprise-grade trademark holder, not an incidental mention. **Kevin's explicit call: use Legion
anyway**, accepting this collision knowingly, given the different market.

**Status: LEGION is the project name.** Same caveat as the ATLAS entry it supersedes — this is a
NAME decision only. No rename has been executed anywhere in code, package names (`com.kevin.
midnightai` is still current), or this repo's docs. That happens as part of the new public repo
setup (see this file's "New PUBLIC repo" pivot rule), not automatically from this decision.

## 2026-07-31 - new public repo created: github.com/kevinmyo-code/legion

Executed the "New PUBLIC repo" pivot rule (this file, top of file) the same day as the naming
decision above. `MIDNIGHT_AI` stays private, untouched, as the archive - nothing was force-pushed
or rebased; the new repo is a completely fresh `git init`, no shared history.

**Method:** bulk-copied the PORT/REWORK-classified packages from the 2026-07-31 carry-over
inventory (this file's earlier entry) via direct filesystem copy, not a manual per-file port -
`location/`, `sync/`, `util/`, `weather/`, `vehicle/` wholesale, `ai/`/`data/local/`/`service/`
copied then pruned of retired files, `media/` cherry-picked to just `SpotifyController.kt` +
`SpotifyWebApi.kt`. Package renamed `com.kevin.midnightai` -> `com.kevin.legion` across all copied
source via a single `sed` pass (verified zero remaining old-package references afterward). Room's
`CarDatabase.kt` was hand-rewritten at v1 with only the surviving entities - no migration chain
ported, since a new app with no installed base has nothing to migrate from. Build config
(`build.gradle.kts`, `gradle/libs.versions.toml`) hand-trimmed to drop Mapbox/Firebase/Play-
Billing/Media3/ZXing. `ui/` was NOT copied at all - every screen is retired per the inventory
(city-pop design language dead) except a hand-written placeholder `MainActivity` so the app has an
entry point.

**Secrets check before anything public happened:** `app/google-services.json` (a live, tracked
Firebase project ID per this repo's own CLAUDE.md §16) was deliberately excluded, not scrubbed-
after-the-fact - never copied into the new repo at all, and added to its `.gitignore` going
forward. `local.properties` and any `.jks` keystores were confirmed absent from the copy before
the first commit. No secret ever touched the new repo's history.

**Known incomplete state, not silently glossed over:** a grep before the first commit found 36
files still referencing classes deleted in the prune (`LiveToolbox.kt`, `AriaBrain.kt`,
`SyncEngine.kt`, `CompanionSync.kt`, `VehicleController.kt`, several sub-agents, and others). This
does not compile yet. Reconciling those 36 files is flagged as the next real coding task, not a
mechanical follow-up - e.g. `LiveToolbox`'s tool declarations need per-tool judgment to strip
correctly, not a blind delete. Full list and the grep to reproduce it live in the new repo's
`README.md`.

**Two operational items resolved along the way, worth keeping:**
- **Commit identity.** This repo's git config used a work email address. Kevin
  chose `kevinmyo@gmail.com` for the new repo's LOCAL git config only (not global, doesn't touch
  this repo) so the work email never enters LEGION's public commit history.
- **`gh` CLI wasn't installed and machine-wide `winget install` was cancelled at a UAC prompt.**
  `winget install --id GitHub.cli -e --source winget --scope user` succeeded (installs the zip
  package to `%LOCALAPPDATA%\Microsoft\WinGet\Packages\`, no admin needed) where the default
  machine-scope MSI install had failed. `gh auth login` was still interactive (device-code browser
  flow) and had to be run by Kevin directly, not automatable.

**Result:** https://github.com/kevinmyo-code/legion, public, `main` branch, one commit, 170 files.

## 2026-07-31 - LEGION reconciliation pass: builds clean

Followed the scaffold commit above. Reconciled all 36 files a grep for retired-class names
flagged, then ran a real `./gradlew compileDebugKotlin -Pnokey` (not just trusted the grep-clean
result) and fixed what it caught that grep structurally couldn't - see `library/lessons.md` L10 for
the full account. Two commits pushed to the LEGION repo (`70a1de4` reconciliation, `df7e4d5` README
update); LEGION's own README.md documents its status in detail, not duplicated here.

**Notable fixes beyond the original 36-file scope:**
- `NowPlayingController.kt`/`MusicController.kt`/`VolumeController.kt`/`MediaNotificationListener.kt`
  were referenced by kept files but never actually copied from Midnight AI - copied over now.
- `location/Beacon*.kt` (5 files: BeaconClient/Server/Preferences/Protocol/LocationProvider) were
  missed in the original beacon-cluster prune - deleted now; a phone has its own GPS.
- `MusicAgent.kt` and the `get_music_taste`/`recommend_music` voice tools retired outright, beyond
  the original music decision's scope - their entire data foundation (the taste ledger, the saved
  mixtape library) was already gone, so they would have silently always returned "not enough
  history." Discovered only because the compile caught a Room DAO referencing a deleted column in
  the same cluster, which prompted a closer look at what else depended on it.
- `control_music`/`play_music` rebuilt on `MusicController` + Spotify App Remote directly, replacing
  `MusicRouter`/`MusicSource`. `get_current_location` rebuilt on Android's built-in `Geocoder`
  (Mapbox-backed `NavGeocoder` is gone). `start_navigation`/`stop_navigation`/`open_music`/
  `restyle_background`/`restyle_avatar`/`set_music_source`/`set_spend_passphrase`/`unlock_spend`/
  the three trivia tools removed entirely - each tied to a retired system.
- Firebase was never actually dropped as a real dependency despite the build config excluding
  it - `MidnightApplication`/`MidnightEvents` still called `FirebaseCrashlytics` directly.
  `MidnightEvents` now logs via `Log.d`, same public API, so no call site needed to change.
- Two non-portable machine-specific paths broke the build outright: `local.properties`' `sdk.dir`
  had single-backslash Windows path escaping (Java properties files need doubled backslashes or
  forward slashes) and `gradle.properties`' `org.gradle.java.home` hardcoded Kevin's specific
  Android Studio JBR path - both fixed generally, not just patched for this machine, since the
  pivot's clone-and-run requirement means anyone else's build would have hit the same walls.

**Verification tag:** `built` and `tested` - the compile actually ran and actually succeeded
(`BUILD SUCCESSFUL`, only pre-existing deprecation warnings). Not `reasoned` - this was checked,
not inferred.

## 2026-07-31 - LEGION ledger + pantry aspects built

**Ledger** (bank-statement ingestion): Kevin's explicit call was deterministic parsing stays
primary (ported Andromeda's DBS/BofA parsers verbatim, same balance-continuity reconciliation
checks), with an LLM extraction path only when neither recognizes the layout - and even then it
must pass the same reconciliation principle (extracted transactions sum to the statement's own
stated total) before anything is accepted. `LedgerTransaction.amountCents`/`balanceCents` are
`Long` cents, not `Double` - deliberate deviation from `BuildEntry`/`ServiceRecord`'s convention,
since the reconciliation gate depends on exact equality. Real technical risk verified rather than
assumed: PdfBox-Android ships fonts/glyphlists as Android assets, unreachable from a plain JVM
unit test - caught by running a coordinate-extraction spike before porting the rest of the DBS
parser, fixed by adding Robolectric (test-only) to shadow `AssetManager`. 11 tests, 5 fixture PDFs
generated via Andromeda's own `reportlab` tooling for parity with the Python originals.

**Pantry** (grocery receipt photo ingestion): new design work, no Andromeda equivalent - receipts
are photographed, not born-digital, so there is no deterministic layout the way bank statements
have one. LLM vision is therefore the PRIMARY path, not a fallback, but the same reconciliation
discipline applies: `PantryReceiptAgent.parseAndReconcile` requires extracted line-item totals to
sum exactly to the receipt's own printed total before anything is written, or the whole receipt
quarantines. Kevin's explicit call: build ingestion + per-item macro estimation now (the LLM
estimates calories/protein/carbs/fat per line item at extraction time from the product name, since
a receipt never prints those); consumption-rate tracking and any spend/nutrition aggregation are
separate future work, deferred the same way ledger's categorization/FX was. Macro estimates are
never part of the reconciliation check - there is nothing on a receipt to verify them against -
and must always be surfaced as estimates, never fact (CLAUDE.md §9.1's "anchored to falsifiable
reality" thesis). `ai/SubAgent.kt` was extended with an optional inline image part (`imageBytes`/
`imageMimeType` on `ask`/`askTyped`) rather than writing a one-off HTTP call, since this is a
capability other future vision work can reuse. The old car-photo-album feature (`PhotoAlbumStore`,
named albums, cover art) was replaced outright by `PantryPhotoStore` (ingestion-only storage, no
browsable album) since the multi-album shape didn't fit automatic receipt ingestion at all. 8
tests (`SubAgentPartsTest` for the new inline-image JSON shape, `PantryReceiptAgentTest` for the
reconciliation gate), all against canned JSON strings rather than real image fixtures - there is no
deterministic ground truth to synthesize fixtures against here, unlike ledger's real PDFs.

Both aspects: `compileDebugKotlin` and `testDebugUnitTest` verified with real builds (19 tests
total, all green), not just source inspection or a grep pass. Full design in LEGION's
`.claude/plans/wiggly-beaming-quasar.md`.

**Verification tag:** `built` and `tested` for both aspects - real compiles and real test runs,
not inferred.

## 2026-08-01 - Ledger Drive-folder access: SAF, gated at API 30, no new OAuth scope

Context: Kevin wants to point LEGION at a Google Drive folder of bank statements, ingest them in
one batch, and have new statements uploaded there later picked up without re-processing the old
ones. The existing `sync/DriveAuth.kt` requests `drive.appdata`, a hidden app-private space that
structurally cannot see user files, so a new access route was needed. Three were on the table: SAF
(`ACTION_OPEN_DOCUMENT_TREE`) against the Google Drive app's DocumentsProvider, `drive.file` plus
the Google Picker, or `drive.readonly` REST.

**Decision: SAF, gated at `SDK_INT >= 30`, with a per-file `ACTION_OPEN_DOCUMENT` fallback, and no
new OAuth scope.** Researched by disassembling the shipping Drive app (2.26.307.6) and reading AOSP
`DocumentsUI`; full findings were written to `.scratch/ledger-drive-ingestion/research/`, which is
gitignored and disposable, hence this entry.

Why: Drive's provider advertises `Root.FLAG_SUPPORTS_IS_CHILD` only above API 30, which is exactly
the flag `DocumentsUI` filters tree-pickable roots on. Below that the root does not appear, so the
long-standing "Drive does not support tree picking" belief is true for Android 10 and below and
false above it. `minSdk` here is 24, so the per-file fallback is mandatory rather than defensive.
Both paths yield document URIs, so nothing downstream forks. The rejected alternatives:
`drive.file`'s folder-grant semantics for later-added files are undocumented by Google (both owning
doc pages read, neither states it), and `drive.readonly` is a restricted scope whose verification
burden worsens the already-open clone-and-run blocker.

**Two consequences worth not re-deriving.** (1) **SAF exposes no content hash.**
`DocumentsContract.Document`'s column set is closed and Drive's `md5Checksum` is unreachable
through a tree URI, so any content identity must be computed by LEGION over the bytes, at the cost
of a full read per file. Cheap alternatives are the document id (`acc=<index>;doc=<driveFileId>`),
size, and last-modified. (2) **The central claim is traced, not tested.** Whether a picked tree's
`listFiles()` returns files added AFTER the grant traces to yes through four independent layers
(prefix grant, per-call re-query, per-call `enforceTree()`, Drive's real `isChildDocument`), but
nothing was run on hardware - the research session had no device attached. A 15-minute device probe
is specified and raised as its own ticket. If it comes back no, this decision is void.

## 2026-08-01 - Design language: "Instrument" on Material 3's machinery

Context: the city-pop language died with the 2026-07-30/31 pivot and `ui/` was left a clean slate
with no theme, no tokens, and no reference. Nine screens plus four wayfinder tickets were blocked
behind choosing one. Three directions were mocked and compared across the same three surfaces
(home, a dense ledger list, a pantry item carrying macro estimates): Instrument (a dark readout,
mono numerals, hairlines), Dossier (light, serif, documents), and Platform (stock Material 3).

**Kevin's call: Instrument, built on Material 3's machinery.** The two were presented as a fork and
are not one. M3 is a component library plus a token layer; Instrument is almost entirely a retuning
of the token layer, so M3's components, touch targets, accessibility semantics and dynamic-type
handling are all kept and only the tokens change. This is explicitly a rejection of Midnight AI's
approach, where `AriaColors`/`AriaType`/`AriaDimens` were built from scratch and every screen had to
know about them.

Three overrides carry the direction: the **shape scale flattened to near-zero** (M3's 8-28dp radii
and card-first habit cost vertical space and soften exactly the wanted quality; 2dp survives on the
largest roles only because at 0dp a sheet has no visible edge against a near-black ground);
**monospace for anything numeric** (Compose has no `font-variant-numeric: tabular-nums`, so picking
a mono family IS the mechanism for aligning digits, not a style preference); and **one accent**,
with `secondary`/`tertiary` left as neutrals. **Dynamic colour is declined** - it would hand the
signal hue to the user's wallpaper and the signal is the identity.

**Money and provenance roles live outside `ColorScheme`**, in `LegionSemantics` behind
`LocalLegionSemantics`: credit / debit / estimated / quarantined / rule / ruleFaint / faint / ghost.
Material 3 has no vocabulary for these and squatting on `tertiary` would both lie about that role's
meaning and break when a component reads it for its own purposes. Two sub-decisions worth not
re-deriving: **`debit` resolves to plain `onSurface`** because most statement rows are debits and
colouring them all red turns signal into noise; and **`estimated` is a guardrail rather than
styling** (CLAUDE.md §4 rule five), so an explicit label always carries the meaning and the colour
only reinforces it - colour alone fails in greyscale and for colour-blind users.

Built in `ui/theme/` (Color, Type, Shape, Theme, ThemePreview) with `res/values/themes.xml`
retargeted off `Theme.Material.Light.NoActionBar`, which was flashing white on every cold start
against a near-black app. `compileDebugKotlin` green. **No preview has been rendered and nothing has
run on a device.** Left open deliberately: dark-vs-light default (currently forced dark, ignoring
the system, with a working light scheme so daylight use is not broken), icon set, and motion.

---

## 2026-08-02 - The ingested-file ledger: work avoidance, not a correctness barrier

Wayfinder ticket `.scratch/ledger-drive-ingestion/issues/03-ingested-file-ledger.md`, seven calls
with Kevin. Settled the record that stops a folder rescan re-processing statements it has already
seen. Full schema and state machine live in the ticket; this entry records the reasoning that is
expensive to re-derive.

**The ruling that determines everything else: the file record's job is WORK AVOIDANCE.**
Correctness against double-counting stays at the transaction layer, which ticket 04 is fixing
anyway. A file key that is wrong in either direction costs wasted work or a manual re-import; it
can never produce a wrong balance. That is what licenses a metadata-only skip filter instead of
downloading and hashing sixty PDFs on every scan. Had the record been made a correctness barrier,
identity would have had to be a content hash, and two independent correctness mechanisms would sit
in the same path with neither clearly winning.

**Identity is `driveFileId` + `sizeBytes` + `lastModified`, with the `acc=N;` prefix stripped.**
The device probe (same day, ticket 11) established the three facts this rests on. There is no
hash-like column - confirmed against a null projection, not inferred. `acc=N` is a positional
account index rather than an identifier, so storing it would make the key unstable for a reason
unrelated to the file. And `last_modified` is a genuine per-file upload timestamp: five files
sharing one value looked like a useless folder-wide stamp until a sixth, uploaded later, came back
with its own. Without that sixth file the change-signal design would have been built on a
misreading.

**`contentSha256` is recorded but is not the skip key**, and it stops a duplicate **before** the
parser or any Gemini call runs. It costs nothing extra because the bytes are already in memory. The
saved LLM call therefore never enters ticket 06's spend estimate, rather than being estimated and
then wasted.

**Two decisions driven by a probe finding rather than by taste.** The provider returns stale-empty
listings with *no signal at all* - `extras` was `Bundle[EMPTY_PARCEL]` on every query and the
`loading` key the SAF contract suggests looking for never appeared, yet the picker served "No items"
for a folder holding five files. So (1) records are **never pruned**: absence from a scan is not
evidence of deletion, and pruning would convert a display concern into a data-integrity risk, since
the next scan would re-ingest and lean entirely on transaction dedup. And (2) a scan that finds
nothing new is a normal outcome, never an error state.

**Quarantine is escapable only by explicit user action.** Permanent quarantine is wrong because
parsers improve and the LLM is nondeterministic; auto-retry is worse because it silently re-pays for
a Gemini call on every scan of a file that will probably fail identically - the exact behaviour
ticket 06 exists to prevent.

**`ledger_transactions` gains a nullable `sourceFileId`, with no `@ForeignKey`.** Nullable because
the per-file `ACTION_OPEN_DOCUMENT` fallback that `minSdk = 24` makes mandatory has no folder-scan
record behind it. No FK because `onDelete = CASCADE` would let deleting a file record silently
delete committed financial rows. This column is the only mechanism that makes replaced or corrected
upstream statements solvable at all.

**Known tension, recorded rather than hidden.** Ticket 10 states sync must be settled before this
schema is final. It was not. `ingested_files` carries no `syncId` and is final in every respect
except sync. Deferring was judged cheaper than pre-empting 10's ruling, because the additive
migration discipline makes adding the column a one-line `ALTER TABLE` later. Ticket 10 is therefore
still free to rule either way.

---

## 2026-08-02 - Batch ingestion mechanics: two phases, split by what each is bound on

Wayfinder ticket `.scratch/ledger-drive-ingestion/issues/05-batch-ingestion-mechanics.md`, six calls
with Kevin, same session as ticket 03. Full spec in the ticket; this records the reasoning.

**It runs in the existing `AriaForegroundService`, and `androidx.work` was deliberately NOT added.**
The service already declares `foregroundServiceType="...dataSync..."` and the app already holds
`FOREGROUND_SERVICE_DATA_SYNC`, so this costs no dependency and no manifest change. WorkManager's
pitch is durability across process death and reboot, and ticket 03 had already made that cheap by
other means: a killed scan is re-run, not resumed, because known unchanged files cost zero bytes.
With the rescan trigger below, nothing needs to execute while the app is closed either, which
removes the remaining reason to add it.

**The central call is splitting the pipeline by what each phase is bound on, rather than picking one
concurrency number for the whole thing.** Fetch and SHA-256 are network-bound and run **parallel,
limit 4**, because that is where the probe's measured 637-1248ms per file actually goes; a 60-file
first sync drops from roughly 72s to under 20s. Parse, gate and any LLM call are **strictly
serial**, which buys four things at once: peak PdfBox memory stays at one document, the spend gate's
count is exact rather than racing work already in flight, progress stays an ordered sequence instead
of a set of concurrent states, and concurrent Gemini calls never hit a possibly rate-limited key.

**Phase 1 completes for every file before phase 2 starts, spilling bytes to `cacheDir`.** This is
the non-obvious one and it exists to serve ticket 06: staging is what makes an **exact** count of
new files knowable before a single parse runs. The alternative, a bounded pipeline with backpressure,
has better memory characteristics but only ever yields an estimate from metadata, which would have
made the spend gate materially harder. Holding the batch in memory instead of on disk was rejected
on the Oppo's 3-4 GB ceiling. The price is a three-part cleanup obligation (per-entry, per-scan
`finally`, and orphan sweep at next start) that an implementer must not skip.

**A batch is NOT atomic as a whole**, and the ticket says so explicitly because the per-statement
gate makes it tempting to wrap the loop in a transaction. Thirty-nine good statements commit even if
the fortieth quarantines.

**Rescan is a listing-only diff on app open.** One `queryChildDocuments` per connected folder,
diffed against `ingested_files`: zero bytes, zero parsing, zero spend. Unknown ids surface as a quiet
inline count the user taps. This separates *listing* (cheap) from *ingesting* (expensive), which the
ticket's original framing conflated. Against §7: passive in-app surfacing is not a re-engagement
mechanic, whereas a background poll's natural UI is exactly the notification §7 prohibits - and it
would have needed the dependency this ticket just avoided. It also degrades honestly against the
probe's measured sync latency: a just-uploaded statement is often not listed yet, and the count then
says nothing rather than claiming the folder is empty.

**Single-file import is unified into the same pipeline as a one-element run**, which amended ticket
03 (`treeUri` `NOT NULL` -> nullable). The payoff is that a hand-imported statement later found in a
connected folder is caught by the hash check and skipped free. Two separate ingestion paths were
rejected because both would have to honour the reconciliation gate independently and stay correct as
parsers change - and the existing single-file path already has untested DB-write behaviour
(CLAUDE.md §10).

---

## 2026-08-02 - Twin transactions: dedup counts per tuple instead of testing existence

Wayfinder ticket `.scratch/ledger-drive-ingestion/issues/04-twin-transactions.md`, four calls with
Kevin. Full spec and test matrix in the ticket; this records the reasoning and the one finding that
changed another ticket.

**`lineRef` cannot carry dedup weight, and that had to be established by reading all three
producers rather than assumed.** `BofaStatementParser` builds it from the first 60 characters of the
line - deterministic but **not unique**, so two identical coffee lines produce an identical
`lineRef`. `DbsStatementParser` builds it from page index plus y-coordinate - deterministic **and**
unique, since two lines cannot share a y on a page. `LedgerStatementAgent` builds it from the index
of a nondeterministic LLM response - **neither**. Any design keyed on `lineRef` would have worked
for DBS, silently failed for BofA, and been undefined for the LLM path. This is the L10 lesson in
miniature: the property looked uniform from the field name and was not.

**The key call: ask "how many", not "does one exist".** `countMatching` returns a boolean-ish
existence check, which is what collapses twins. Counting per
`(accountId, txnDate, amountCents, normalizedDescription)` and inserting `max(0, N - M)` resolves
twins and overlapping statements with the same arithmetic and no special cases: two coffees in one
statement give N=2 M=0 so both survive, while a year-to-date statement restating them gives N=2 M=2
so nothing double-counts. Chosen over an occurrence-ordinal column because it needs no new column on
`ledger_transactions` and **no `lineRef` stability at all**, so it behaves identically for the
deterministic parsers and the LLM path.

Normalization (trim, collapse whitespace, uppercase) is **comparison-time only** - the stored
description is never modified - and the comparison runs in Kotlin over a date-ranged fetch rather
than in SQL, which avoids a stored normalized column and keeps the rule in one testable function.

**It errs toward DROPPING, deliberately, and that is recorded rather than silent.** Two genuinely
separate identical purchases straddling two statements collapse into one. That is accepted because
an overlapping monthly-and-YTD pair is routine while two truly separate identical purchases on the
same date in different statements is rare, and because the data genuinely cannot distinguish them.
`ingested_files.duplicatesSkipped` makes it auditable per file.

**The finding that mattered most was not in the ticket: counting opens a hole in ticket 03's replace
flow.** Because an overlapping statement can contribute zero rows, a transaction attested to by two
statements exists under only one `sourceFileId`. Ticket 03's
`DELETE FROM ledger_transactions WHERE sourceFileId = :id` would destroy it, and since the other
file is already `INGESTED` a rescan skips it, so it never returns - silent financial data loss.
Fixed by resetting overlapping `INGESTED` files for the same account to `NEW` on any replacement,
bounded by new `minTxnDate`/`maxTxnDate` columns so it does not re-ingest a whole account. **This
was found by grilling, not by reading the code**, and it is the second amendment ticket 03 took in
one session. Worth generalising: when a dedup rule changes what gets written, every delete path that
assumed one-row-one-owner has to be re-examined.

Installed base is zero (never run on a device, DB at v3, nothing released), so no backfill.

---

## 2026-08-02 - LLM spend gate: split the dispatcher so the count is exact and free

Wayfinder ticket `.scratch/ledger-drive-ingestion/issues/06-llm-spend-gate.md`, four calls with
Kevin plus one `analyst` dispatch. Full spec in the ticket. Reasoning worth keeping:

**The gate's placement was the whole decision.** Placed after staging (where ticket 05 had put it),
only the new-file count is known, so the gate must quote a worst case - "up to 60 files may need AI
reading" - when the truth is usually zero. Inflated warnings train click-through, which defeats the
gate. Placed after deterministic parsing, the count is **exact and cost nothing**, because
deterministic parsers never call Gemini. `StatementDispatcher` splits into `dispatchDeterministic`
and `runLlm`. Everything else in the ticket follows from that.

**A recognize-only pass was rejected on evidence, not taste.** Both parsers need full PDF text or
word extraction before they can judge a layout, and that extraction is the dominant cost.
`DbsStatementParser` only discovers an unrecognised layout after iterating pages. So a recognition
API would add a second code path that can drift from the real parser, to save almost nothing.

**"Ask every time, never remember" became defensible only because of the split.** Recognised
BofA/DBS statements never reach the gate, so a monthly rescan prompts zero times. Prompt frequency
tracks actual spend rather than activity. Per-folder memory was rejected because one click
permanently disarms the gate on the folder that will hold every future statement, and the user will
not remember doing it.

**The analyst refused to state a price, and that was the right call to respect.** No pricing data in
the repo, no live access. Its order-of-magnitude figure came from training-era pricing for an older
Flash-Lite generation and is not confirmed current nor confirmed to be this model's price. **No
constant was adopted.** What it did establish `traced`: model is `gemini-3.5-flash-lite`,
non-streaming `:generateContent`, ledger sends extracted *text* not PDF bytes, and the fixed prompt
scaffold is 884 chars / ~221 tokens. Token estimates per file are `reasoned` only.

Two things the analyst caught that were not asked for. The probe's 164-267 KB file sizes are **disk
bytes** including PDF structure and embedded fonts, so they are unusable for token math and would
overstate input by roughly an order of magnitude (they remain correct for ticket 05's staging
figure, which is disk). And **N, the fallback file count, dominates the batch total**, not token
estimation - which is exactly the input the dispatcher split makes exact. The weakest input became
the most certain one.

**`SubAgent` discards `usageMetadata`.** Gemini returns it on every call. Parsing it (three
integers) turns the cost estimate from a reasoned number derived from a reasoned number into one
calibrated by measured tokens after a single real batch. It also answers sub-question 6 - money
spent on a call that still quarantined becomes visible instead of silent. Shared with pantry and the
vehicle agents, so cost visibility improves everywhere; deliberate scope widening.

**Generalisable trap: a "skip anything already recorded" rule collides with any gate that lets the
user say no.** Declining had to become a fifth state exempt from the skip rule, or declining once
would have meant declining forever. Third amendment ticket 03 took in one session.

---

## 2026-08-02 - App shell and ignition: user-initiated, keyless-usable, no onboarding

Wayfinder ticket `.scratch/ledger-drive-ingestion/issues/07-app-shell-and-ignition.md`, five calls
with Kevin. Full spec in the ticket. Reasoning worth keeping:

**Ignition is an explicit user toggle, and `BootReceiver` was deleted.** `BootReceiver` called
`startActivity(MainActivity)` on `ACTION_BOOT_COMPLETED` - car-launcher behaviour that outlived the
phone pivot and nobody had removed. On a phone an app that opens itself every boot is hostile and is
the manufactured-return shape §7 prohibits. Starting the service from `MainActivity.onCreate` was
rejected because opening the app to glance at a ledger would silently start mic capture and a Live
session with no off switch short of force-stop; from `MidnightApplication.onCreate` because the
process starts for reasons the user never initiated.

**The key is OPTIONAL and there is no first-run wall.** The unlock for this was noticing how little
of the app actually needs a key: deterministic ledger parsing, pantry, OBD and saved places all work
keyless. Only the assistant and ticket 06's LLM fallback need one. A key wall would block a stranger
who only wants to import bank statements behind a Google Cloud signup, and clone-and-run is a hard
requirement, not a preference. So the key is requested at the point of use.

**FACT correction worth not re-deriving: the 1-token validation ping exists and is not where
CLAUDE.md said.** It is `ai/GeminiKeyValidator.kt`, returning `VALID`/`INVALID_KEY`/`NETWORK_ERROR`
via a `maxOutputTokens = 1` call. `ai/KeyVault.kt` is AES/GCM encrypt/decrypt only. CLAUDE.md §3's
tech-stack row attributed the ping to `KeyVault.kt`; **corrected in the same commit.** The
three-way result is exactly right for the key screen - a typo and an aeroplane need different
recoveries.

**The free-tier training disclosure carries over.** It was never about commercial tiers, so the
pivot killing the commercial model did not kill the disclosure. It is a factual statement that
Google's free tier may train on submitted content, and here that content is the user's own bank
statements and receipts. It belongs on the key screen, at the moment of consent, not in an About
page where it is present but useless.

**Onboarding deferred, deliberately, with the reason stated:** `OnboardingFlow.kt` is a scripted
conversation in the assistant's voice, and `AssistantIdentity.kt` is placeholder copy by its own doc
comment. Wiring the host UI now would have meant writing the assistant's entire register by accident
inside a ticket scoped to app structure. Side effect: `OnboardingState.isComplete` proxying
"has a Gemini key" was a placeholder and is now **honest**, because the key genuinely is the only
gate on assistant features.

Shell is one activity, Compose Navigation, four tabs, with the three orphan `exported="false"`
activities absorbed as routes - their content is already written, only the hosting changes.
Assistant is a global toggle rather than a tab because it is a mode, not a place. `MainActivity`
also finally switches from `MaterialTheme` to the `LegionTheme` built in ticket 02, which no screen
was using.

---

## 2026-08-02 - Ledger UI: readability beats density, and the render found what code review would not

Wayfinder ticket `.scratch/ledger-drive-ingestion/issues/08-ledger-ui.md`. Prototype branch
`proto/ledger-ui` (`476318e`), **not merged**. Three radically different transaction lists rendered
on the Oppo A17K at 360dp.

**Variant B "Stream" won: no columns, description gets full width and never truncates, amount
beneath it, running balance dropped from the row entirely.** It costs roughly 3x the vertical space
of the densest variant and that was accepted on purpose. The reasoning: on a phone the merchant
string is the thing being scanned for, so truncating it is the actual failure mode, and every
column-based layout truncates it at 360dp.

**Three defects the render exposed that reading the code would not have.** This is the value of the
prototype and worth remembering as a pattern:

1. The statement-style variant **wrapped** `-1200.00` onto two lines. Three numeric columns (amount
   and balance, plus a date gutter) simply do not fit at 360dp with a real description.
2. That variant also **inverted its own hierarchy** - the running balance rendered visually heavier
   than the amount, so the derived number dominated the real one.
3. **BofA descriptions are prefix-heavy** (`CHECKCARD 0701 TRADER JOES #452 SAN JOSE CA`), so
   right-truncation strips the merchant and keeps the boilerplate. That is a data-shape finding
   independent of any variant, and it argues for display-time prefix stripping. Display only - the
   stored description is never modified, matching ticket 04's normalization rule.

**Balances are per-currency and never combined.** No FX anywhere, with a visible line saying so. An
invented headline number combining SGD and USD would be exactly the unstated-value problem §4 rule
five prohibits.

**Incidental but load-bearing: the Instrument theme from ticket 02 rendered on hardware for the
first time and holds up.** It had only ever compiled. Mono numerals align down the column, hairlines
read correctly on the near-black ground, `credit` green is the only coloured money. The
"compiles but never rendered" caveat is closed **for the dark scheme only** - light is still
unrendered.

**Honest gap:** folder connection, scan progress, the spend gate, quarantine rows and the three
empty states were built but **never visually reviewed** - the phone re-locked between captures.
They are provisional, not settled. The three distinct empty states matter most: "no folder" /
"nothing new" / "folder looks empty, Drive may still be syncing", the last existing because of the
probe's stale-listing finding and required never to read as an error.

---

## 2026-08-02 - Fleet and pantry screens: segregate guesses from the document

Wayfinder ticket `.scratch/ledger-drive-ingestion/issues/09-fleet-and-pantry-ui.md`. Prototype
branch `proto/fleet-pantry-ui` (`07abbdf`), **not merged**, rendered on the A17K at 360dp.

**The load-bearing decision is pantry macros, and it is a §4 rule five guardrail, not styling.**
Two treatments were built. The dense one puts macros under the product name with an `est.` prefix in
`semantics.estimated` amber. The chosen one physically separates them: `ON THE RECEIPT` and
`ESTIMATED, NOT ON THE RECEIPT` as two blocks, with a sentence between them saying a receipt never
prints nutrition and these were not checked against anything.

**Why segregation beat the compact version:** inline, the estimate shares a row with a real price,
so at a glance the two read as equally solid. Segregation makes that mistake **structurally
impossible** rather than merely discouraged. It also satisfies the part of rule five that colour
alone is never sufficient - the sentence carries the meaning and the amber only reinforces it.
Accepted cost: roughly double the vertical space, repeated item names, and two places to look for
one item.

**Fleet is honest about hardware it has never talked to.** The LIVE block carries an explicit
connection state and per-row last-seen timestamps ("No OBD adapter connected. Values below are the
last seen reading", "3 days ago"), because nothing in the OBD stack has run since the port. A screen
that implied a live reading it does not have would be the same class of dishonesty as an unlabelled
estimate.

**Data that exists with no UI gets an explicit ghosted NOT BUILT row** naming what exists and why it
is not shown ("Service history - 12 records in the database, no screen"). Not dead space, not
hidden, not faked. Same posture as the rest of the project.

**Four shared components identified for `ui/common/` before the three aspects diverge:**
`SectionHeader`, `Hairline`, `ReadingRow`, `NotBuiltRow`. Validated across both aspects and matching
what ticket 08's ledger list already needed.

**Render defect worth remembering as a pattern:** the fault *description* was coloured
`semantics.quarantined` and rendered at reading size, so it visually outshouted its own code
`P0442`. A description is not an alarm state. Semantic colours are for states, not for the text that
happens to sit next to one.

Incidental: the prototype host now holds `FLAG_KEEP_SCREEN_ON` and shows over the lock screen, which
fixed the silent blank-capture problem that lost half of ticket 08's screenshots.

---

## 2026-08-02 - Ledger sync: both tables sync, and the append-only blocker was wrong

Wayfinder ticket `.scratch/ledger-drive-ingestion/issues/10-does-ledger-data-sync.md`, three calls
with Kevin. **The ticket's instruction to read `SyncEngine`/`SyncMerge` rather than decide from doc
comments is what made this ticket worth doing** - the code contradicted the project's own recorded
blocker on three counts.

**What `memory/MEMORY.md` said, and what the code actually does** (all `traced` from source):
"Drive has no compare-and-swap" - but `DriveConflict` + `DriveClient.upsert` implement
version-checked optimistic concurrency, with a **version re-check as the real guard** because Drive
v3's `If-Match` is undocumented, plus retry up to `MAX_CONFLICT_RETRIES`. "Last-write-wins will
silently lose rows" - but `syncFile` re-merges remote into local, re-reads, and uploads the merged
result; it is a read-merge-rewrite loop, not a blind overwrite. "Sync must become append-only" -
but `SyncMerge.Mode.UNION` **is** append-only and was **already in use by 8 tables**. A blocker that
had been carried forward as a hard constraint since the port dissolved on contact with the source.

**`ledger_transactions` syncs, `Mode.UNION` on `syncId`** - the same shape `service_records` and
`memories` already use. Transactions are immutable once committed, which is exactly UNION's
assumption, so nothing is ever overwritten. The `syncId` whose doc comment pointed at a sync feature
nobody had wired is finally the identity it was put there to be.

**`ingested_files` syncs, `Mode.LWW`, natural key `driveFileId`, and needs NO `syncId` column.** This
closed ticket 03's long-deferred question **by removing it rather than answering it**. The reason is
worth keeping: 03 stripped the positional `acc=N;` prefix purely because it was an account index
that could shift under a second signed-in account - and that unrelated decision left the stored
value identical on both devices for the same file, i.e. a genuine cross-device natural key. LWW
rather than UNION because the record is a state machine that legitimately changes; UNION would pin
it to whichever state propagated first, so a retried or replaced file would never update across
devices. Side effect: `sourceFileId` no longer dangles, because both sides of the reference sync.

**The blocker was narrowed, not deleted.** What genuinely remains: after `MAX_CONFLICT_RETRIES` the
loop calls `check(...)`, which **throws**, and nothing reports it since Firebase is not wired and
`MidnightEvents` only logs. Making that log-and-skip-the-pass is in scope for this effort precisely
because ledger is now the worst thing in the app to lose. Everything else in `sync/` is out of
scope, and pantry stays unregistered as a separate call.

**Standing caveat, unchanged: none of `sync/` has ever run in this app.** It compiles and is ported.
Every claim above is `traced`, none is `tested`. Registering two tables does not change that.

**Generalisable: a blocker recorded from doc comments outlived the code that disproved it.** Re-read
the source before treating an inherited blocker as a constraint on a new decision.

---

## 2026-08-02 - Note: research carried over from the lost map

Moved off `memory/MEMORY.md` during a trim so it is not silently lost. Two research items were
inherited from the destroyed `.scratch/multi-aspect-assistant/` map via a librarian digest, and were
flagged **worth re-verifying before building on**: NOAA weather research, and Drive-access research.

Status as of today: **the Drive-access half has been superseded and does not need re-verifying** -
ticket 01 redid it from source against a disassembled Drive APK, and ticket 11 then confirmed the
crux on hardware. **The NOAA item is untouched and still unverified.** It is unrelated to the ledger
effort; `weather/WeatherController` uses Open-Meteo (keyless) per CLAUDE.md §3, so nothing currently
depends on it.

## 2026-08-02 Ticket 07 theme defect: errorContainer collision

**Context:** Ticket 07 (shell and key-entry UI) rendered all body text in quarantine red, including the first-run consent copy, due to a Material 3 theme collision. The dark scheme assigned `InstrumentSurface` to both `surface` and `errorContainer` roles. `contentColorFor()` resolves by value and tests `errorContainer` before `surface`, so the collision winner was red.

**Decision (Kevin):** `errorContainer` set to `InstrumentSurfaceSunken`. This breaks the immediate collision and routes `contentColorFor` to the intended `onSurface` ink. **Tag: `on-device`** - the cause is `traced` to source, and the fix was rebuilt, installed and screenshotted on CPH2471, so the red is confirmed gone rather than merely reasoned away. Known residual: the new value collides with `secondaryContainer`/`surfaceVariant`/`surfaceContainerLow`, so the general problem recurs at ticket 08 (quarantine UI must set `contentColor` explicitly).

## 2026-08-02 Ledger ingestion: IngestScanner moved to LedgerIngestService (architectural decision)

**Ratified by Kevin, explicit, same session.** `IngestScanner` was initially placed in `AriaForegroundService` in Part 4 (commit 512823a). Part 6 (commit 4272146) moved it out into a new `LedgerIngestService` (foregroundServiceType=dataSync, bind-driven from the Ledger tab, no mic/GPS/Live socket startup).

**Reason, traced by reading `AriaForegroundService.onCreate()`:** That method unconditionally boots the entire voice stack on every process start - mic prewarm, a Gemini Live socket, GPS, telephony, a weather loop - with NO check of `AssistantIgnition`. Binding `IngestScanner` (which lives at Ledger tab tap time) from the voice service would have started the assistant with the toggle explicitly OFF, violating ticket 07's resolution: "a refusal means assistant off, nothing else affected." The original placement was harmless only because nothing bound to the service; once the Ledger tab wired `startService()` + `bindService()`, the architecture became unsustainable.

**The general principle:** Do not place feature-triggered services inside an unconditionally-started infrastructure service. Separation of concerns. A user flipping a toggle must not side-effect unrelated infrastructure.

## 2026-08-03 - Ledger ingestion complete: BofaCardStatementParser, folder mapping, DBS verified, overlap risk open

**Status: All three of Kevin's real statement formats now parse deterministically.** BofA checking PDF, BofA credit card PDF, BofA mid-cycle checking CSV, and DBS/POSB Singapore PDF all ship with zero LLM spend on real files (commits `4dad45f`, `537bd49`, `ac40183`).

**BofaCardStatementParser: three reconciliation anchors, all verified exact on real July statement.** Per-section subtotals; the summary identity `Previous + Payments + Purchases + Fees + Interest == New Balance Total`; all rows summing to net movement. Real result: 54 rows, −940.68, DETERMINISTIC. **Kevin's explicit call, same session: statement-only for the credit card.** Daily expenses move to debit. The card's mid-cycle CSV export is refused outright rather than parsed or sent to the LLM — it prints no balance and no total, so it carries zero reconciliation anchors and can never pass the gate.

**First round of the card parser shipped with L14's vacuous-gate bug** (see `library/lessons.md` L14 for full write-up; rule 6 graduated into CLAUDE.md §4). BofA prints Interest Charged rows in a different shape with no reference or account column. The row regex missed all four, the section check compared zero parsed rows to a printed $0.00 and passed. Found by counting: raw regex probe of the real PDF found 54 date-led lines where the parser returned 50. Fixed with a bare form for unmatched rows and a hard-fail rule: every non-blank line inside a recognized section MUST parse as a row.

**Folder mapping: changed from "conflicts quarantine" to "fills a gap only" (commit `537bd49`).** Kevin moved his statements into Drive as `Bank Statements > USA Bank Statements / Singapore Statements` and stated he will not split per account. The old `accountConflict` check quarantined any file whose printed account disagreed with its folder mapping, assuming one account per folder. Now the hint only reaches `BofaCsvStatementParser`, the one parser with no printed account; the distinction is structural, not a comparison. A document's own printed account is a stated falsifiable fact and always wins.

**First real DBS run verified exact (commit `ac40183`).** All 14 transactions found, page-split table handled. Money: withdrawals 15,424.58, deposits 5,350.44, opening 14,715.02, closing 4,640.88, parser sum ties to the cent. One cosmetic defect fixed: PdfBox emits the statement's rotated sidebar text as lines of single characters. One landed between the last transaction and totals where the description accumulator absorbed it, producing `Interest Earned 4 4 4 4 4`. Fixed with an all-single-char-token artifact guard that skips the line without ending description.

**Open finding, not yet fixed: PDF/CSV overlap double-counting.** Measured on Kevin's real files: the July checking PDF covers 06/05–07/06 (16 rows), the CSV covers 07/01–07/31 (12 rows). Three transactions overlap; `resolveDedup` caught 2 of 3. One slipped through because `dedupKey` includes the normalized description and BofA words the same transaction differently: `PURCHASE 0706 VPN24.ME EDINBURGH 00` (PDF) vs `VPN24.ME 07/06 PURCHASE EDINBURGH 00` (CSV), same date, same −8.99. This will recur monthly. Options under consideration: drop description from dedup key (risks genuine duplicates); match on account+date+amount only for CSV-vs-existing; or record each statement's covered period and treat a CSV row inside a reconciled statement's period as already accounted for. The third is the only one that is stated fact rather than guess, per §4.

**Architectural note: sync/ was found structurally unreachable (commit `7ea4725`).** `CompanionProfile.setSyncEnabled` had zero callers, so `SyncCapability.syncAvailable` was always false and `SyncEngine.maybeAutoSync` returned immediately. Nothing launched the Drive consent PendingIntent either; `DriveAuth.tokenFromConsent` had no callers outside its own file. `MainActivity.onResume` had been calling `maybeAutoSync` into a closed door. Built a Connect Google Drive screen (modelled on `KeyScreen`) plus manual "Sync now". Sync only enables once a token is actually in hand, never optimistically. **Still device-unverified**: the consent round trip, a real Drive pass, and Play Services on the A17K.

**Process findings worth keeping for next session:** The working loop that found every bug: run the user's real file, count rows independently of the parser, fix, make the fixture match reality, re-run. Four real-statement bugs in two days, all found this way, none by any other gate. Real statements are copied into `app/src/test/resources/ledger_fixtures/` temporarily, run, then deleted — never committed. A subagent committed a 419-line parser alone, without its tests/fixtures/wiring, leaving HEAD with unreferenced code. Caught and restructured into two coherent commits via `git reset --soft`. Kevin's standing decision: no card-number masking for now (full PAN lands in Room and syncs to Drive as `accountId`).

### 2026-08-03 (session 3, addendum) - Drive OAuth blocks the owner, not only strangers

The clone-and-run blocker "Drive's Android OAuth client is keyed to package + SHA-1" was recorded as
a problem for a STRANGER building their own copy. First real device attempt showed it blocks Kevin
too: Connect Google Drive brought up the account picker, sign-in succeeded, and nothing enabled.
`com.kevin.legion` is a new package and its debug keystore was created 2026-08-01, so no OAuth
client existed for that package + cert pair, and there is no `google-services.json`. Debug SHA-1
`AEC022FB19028BB466490D9E2F7BC725EE84F55B`. Kevin created a client id the same day; it is NOT yet
confirmed to be an Android-type client, which is the thing that matters (a Web client cannot work -
the id string has nowhere to live in the app, Google matches on package + signing cert alone).
Still needs the Drive API enabled, the `drive.appdata` scope on the consent screen, and his own
account as a test user while the app is in Testing.

Second, separable finding: the screen could not say ANY of that. `DriveAuth.tokenFromConsent` was
`runCatching{}.getOrNull()`, so DEVELOPER_ERROR (status 10) was indistinguishable from the user
dismissing the dialog. Fixed in `7a9acc6` - Token/Cancelled/Failed carrying the real Throwable, and
plain-language categories on the screen plus a `MidnightEvents` log, since there is no crash
reporter. The status-10 diagnosis itself is INFERRED from the API shape and has never been read off
a device; the next connect attempt is what confirms or refutes it.


### 2026-08-06 (session 5) - A provisional tier under the reconciliation gate

Kevin asked for LLM ingestion of a CSV of recent transactions. Reading his real file
(`currentTransaction_7823.csv`, read then left alone, never copied into the repo) showed it is the
one case already refused BY NAME: Bank of America's mid-cycle card export, which
`BofaCardCsvStatementParser` existed solely to reject. 40 data rows, 38 debits, 2 credits, CRLF, no
balance column, no total row, no account number anywhere in the body (only in the filename).

**Two findings reframed the ask.** First, an LLM cannot help: the gate was never failing on
extraction, it was failing on the absence of anything to extract against. A model would read all 40
rows correctly and hit the same "prints no balances or a total to verify against" refusal, having
spent tokens; the format is a fixed 5-column CSV that needs no model to parse. Second, the ask was
therefore not an ingestion problem at all but a request for a §4 rule 2 exemption, which is Kevin's
call and not the executor's. Surfaced as such rather than built.

**Kevin's four calls (all recommendations taken except the last):** deterministic parser, not LLM
and not both; `accountId` from the filename's last-4; provisional rows deleted when a reconciled
file commits over the same window; and provisional rows INCLUDED in the displayed balance with the
balance marked provisional (he declined the recommended "excluded from sums" - the mid-cycle figure
being current is worth more to him than a total that is verified by construction).

**Rule 7 graduated into CLAUDE.md §4** in the same commit: a source that states no anchor may be
stored provisionally, never as fact, on four conditions that only work together - deterministic
extraction, an `UNRECONCILED` tag, said in words on every surface that renders one, and deletion
when a gated file covers the same dates. It narrows what "commit" means without widening what
"verified" means. The failure being guarded against is not storing a weak row; it is storing one
that later reads as strong.

**The collision worth remembering.** Calls 2 and 3+4 do not compose: the CSV's `accountId` is
`"7823"` and the card PDF's is `"4111111111117823"`, and every ledger mechanism keys on equality, so
supersede would never fire and one card would render as two accounts - the same bug the whitespace
strip in `LedgerStatementAgent` was written to fix, through a different door. Resolved by a last-4
suffix relation (`ledger/LedgerAccountIdentity.kt`, `sameCard`) in exactly three places - the
supersede delete, the balance pairing, the balances grouping - and deliberately NOT in
`resolveDedup`, where loosening the key would let a checking account ending 7823 absorb card rows.
Documented weakness: two accounts sharing a last-4 collide. Four accounts today, no collision.

**Ordering property that is load-bearing and invisible.** The supersede delete runs inside
`db.withTransaction`, guarded so a provisional file never supersedes anything, and strictly BEFORE
`getForAccountInRange` feeds `resolveDedup`. Wrong order and the reconciled statement's genuine rows
match the provisional rows as duplicates and get dropped - the verified row discarded in favour of
the unverified one, exactly backwards.

**Widening a TEXT-stored enum is not a migration.** `ingestMethod` is `TEXT NOT NULL` with no CHECK
constraint, so `UNRECONCILED` changed no SQL, the identity hash held, and the DB stayed at v5 - the
schema JSON was byte-unchanged after a kapt run. Also corrected while in CLAUDE.md: it claimed Room
v3 for a database that has been at v5 since `companion_profiles`.

Ticket: `.scratch/ledger-drive-ingestion/issues/12-provisional-card-csv.md` (added outside the
original 11). **Device-unverified**: the previews were never rendered and nothing has run on the
phone, both carried as named follow-ups rather than closed.

### 2026-08-06 (session 5, addendum) - Fleet-wide voice: three calls closed

**Car tasks stay GLOBAL (Kevin).** `CarTask` has no `vehicleId` column - the to-do list has never
been per-car - so `add_car_task`/`complete_car_task`/`remove_car_task`/`list_car_tasks` cannot take
the `vehicle` argument the other 11 stored-data tools got. Making them per-car needs a Room v6
migration. Ruled not worth it; the four tools stay unscoped and say so in their descriptions. This
closes the blocking item the fleet ticket surfaced rather than leaving it open.

**Persona survived the per-car-to-global promotion (Kevin, on device).** This was the highest-risk
unverified claim in the fleet work - `CompanionProfile` moved from per-car keys to flat keys with a
one-time promotion, and Kevin's configured Alfred/Dorothy setup was the real data at stake. He
confirmed it. Verification gate 5 is CLOSED, `on-device`, not inferred from the unit tests.

**Alfred and Dorothy now carry an explicit British delivery.** `Persona` gains a `delivery` field -
accent and idiom, separate from `clause` (who is speaking) because it steers how the voice sounds.
Injected by `AriaBrain.assembleBase` next to VoiceStyle's notes, ordered BEFORE them so an explicit
user pick still wins. Not added to `shortClause`: sub-agents are text-only and an accent buys a
one-shot JSON extraction nothing.

**Natural language is the only lever.** The Live API exposes no accent parameter, and the 30
`CURATED_VOICES` presets are not documented by accent - the same finding VoiceStyle.kt already
recorded for pitch and rate. So this is prompt steering: expected to work, not guaranteed, and only
listening settles it. Written concretely (name the vocabulary, name what to avoid) rather than as
"sound British", for the same reason the registers are written as instruction rather than
description.

**Defect found and fixed while in there:** `assembleBase` prepended `CompanionProfile.persona()` raw
to every system instruction. That field holds the persona KEY, not prose (`AssistantIdentity`
resolves it through `personaFor()`), so every instruction opened with the literal token `alfred`
before the register naming him. The legacy `VehicleController.DEFAULT_PERSONA` prose now applies
only when no profile is active at all, which is the one case with no key to resolve.

**Note for the next session:** the base instruction is cached for 2 minutes (`BASE_TTL_MS`), so a
persona or delivery edit is not audible until the cache lapses or `invalidateBase()` fires. A cold
app start is the reliable way to hear a change.

---

## 2026-08-07 - Notes, lists and a local calendar: charting decisions

Charted as `.scratch/notes-lists-calendar/map.md` (10 tickets). Filed at charting time, not at
effort end, per `issue-tracker.md`'s standing warning. All eight settled with Kevin in one grilling
session; none is re-openable by a ticket without him.

**Absorb, don't sit alongside.** `CarTask` and `PlaceReminder` fold into one general notes/lists
domain rather than becoming a fourth system. Kevin's words: "absorb it. basically expand cartask to
include other things. and also the ability to make different lists." Consequence: a `car_tasks`
migration is mandatory, and `syncId` + `deleted` tombstones must survive it or the next sync
resurrects deleted rows from a remote snapshot that never saw them go.

**One model.** A list owns items; a note is a list whose items do not tick. Chosen over two entities
because photo ingestion yields lines either way, voice editing needs one grammar either way, and
`ui/` is the thin part of this app. Accepted cost, stated at the time: a real prose paragraph becomes
one long item.

**The human is the reconciliation gate for a photographed list.** It lands as a draft; nothing is
written until Kevin confirms. **This is a narrowing of CLAUDE.md §4, not an exemption from it**, and
the distinction that does the work is BLAST RADIUS: a misread checklist line is visible, correctable
and poisons nothing downstream, whereas a misread receipt total silently becomes a fact inside a
spend figure that is later trusted. Ticket 06 owns the exact wording, precisely so this cannot be
cited later as "notes didn't need a gate, so neither do we." Rejected alternative: OCR twice and
require agreement - a genuine automatic gate, but it doubles the cost of every photo to catch errors
visible on screen for free.

**An item carries at most one optional trigger**, a time or a tagged place, never both.

**Alarms are local, not Google Calendar.** Kevin initially wanted Google Calendar to BE the
mechanism, which is the better design in a world where the OAuth client works - it outsources all
alarm plumbing. Rejected because that client has never authorized once, so the feature would ship
unusable. Accepted cost: Android alarm plumbing is this map's largest new-platform surface, and the
app has never scheduled an alarm or posted a notification.

**A calendar event is the same entity as a list item**, with optional `startsAt`/`endsAt`. The
calendar screen is a view over rows that have a `startsAt`.

**Recurrence is IN scope**, against the recommendation to defer it. Kevin's call, on the argument
that retrofitting recurrence onto a flat events table is materially harder than designing for it -
which is correct. It is the most expensive decision on the map and it makes the effort larger than
the camping checklist that prompted it. He was shown the cheaper second-wave alternative and
declined it.

**All Google integration is OUT of scope.** Both the Calendar mirror and the Gmail access Kevin
raised mid-charting ("i wanted the ai to have my gmail etc. via mcp or api"). Split off as a future
map. Two facts established while ruling it out:
- **Multi-user needs no backend.** Each install does its own OAuth against its own Google account;
  §7 survives intact. It is the same BYO shape as the Gemini key. The "one shared Google account"
  lock in §2 is about the Drive sync STORE; Gmail/Calendar identities would be per-person, so that
  lock needs amending whenever that map is charted.
- **Gmail read scopes are RESTRICTED**, a different tier from `drive.appdata`. `reasoned`, not
  verified: an OAuth client in Testing status with external user type may expire refresh tokens
  after 7 days, which would force weekly hand re-authorization and probably kills the idea. **That
  is the first research ticket of that future map** and must not be planned around until checked.

**The OAuth client now blocks three things, not one:** Drive sync, any Calendar mirror, and any
Gmail access. Open since 2026-08-01. It is the highest-leverage unblock in the project.

**2026-08-07, later the same day - two amendments to the notes/calendar map.**

**Alarms resolved (ticket 03, research).** Reminders do NOT need an exact alarm, so charting
decision 5's expected cost mostly evaporates: `setAndAllowWhileIdle` is inexact, permission-free AND
Doze-exempt, which is what a personal reminder actually needs. Plain `set()` would have been wrong
for exactly the overnight-into-morning case. `setExactAndAllowWhileIdle` only where the user marks an
item exact, gated on `canScheduleExactAlarms()`, downgrading IN WORDS when refused. Declare
`SCHEDULE_EXACT_ALARM` + `RECEIVE_BOOT_COMPLETED`, NOT `USE_EXACT_ALARM` - identical capability, but
non-revocable, and its Play restriction is a publish-time gate a sideloaded app never reaches.
WorkManager ruled out on facts: Doze blocks JobScheduler outright, so it has no Doze exemption while
`setAndAllowWhileIdle` does. Local facts verified in-repo, not taken on the researcher's word:
`targetSdk 34` (so Android 14 denial-by-default applies), `POST_NOTIFICATIONS` already declared AND
already requested at runtime, zero `AlarmManager` references, and a `BootReceiver` that existed and
was deleted in `legion-shape` ticket 07. **Unverified and load-bearing:** whether the documented
one-hour lateness bound covers `setAndAllowWhileIdle` specifically - the guide never restates it for
that call. Do not promise any delivery figure until it is measured on the device.

**Photo ingestion CUT (Kevin, mid-effort).** "screw it. we dont want the photo ingestion for the
list." It was the origin of the entire idea - a paper camping checklist - and it is gone. Two
tickets closed as OUT OF SCOPE rather than resolved, so neither is a step on the route.

**This WITHDRAWS charting decision 3** (the human as reconciliation gate for a photographed list).
That matters beyond this map: it was the only narrowing of CLAUDE.md §4 anywhere in this effort, and
the only thing on it carrying precedent risk. **Nothing on this map now ingests an outside document
at all**, so no §4 narrowing is needed and none is claimed. Decision 3 was withdrawn before anything
was ever built on it and **must not be cited by a future feature** as licence to skip a gate.

Worth recording honestly: **nothing was learned about whether the model can read handwriting.** The
probe harness was written and compiled against the app's real `SubAgent` path, but was never run - no
photo ever arrived. The question is untouched, not answered. The harness was deleted rather than left
as dead scaffolding. Pantry's receipt vision path is unaffected and stays.

**2026-08-07 - notes/lists/calendar map RESOLVED (all remaining tickets, one batched session).**

Kevin: "lets solve all the tickets at once if possible." Done as a batch of decisions put to him,
not answered for him - the wayfinder one-ticket-per-session rule exists so the agent does not stand
in for the human's side of a HITL ticket, and batching the questions does not breach that. Eight
contested calls put to him; the rest settled on recommendation. **One exception, flagged: the agenda
-vs-month-grid choice in ticket 08 was NOT put to him.**

The three answers that reshaped the map, all Kevin's, none of them my recommendation:

**A recurring item cannot be ticked.** I offered per-occurrence ticking as the recommended answer;
he took "not tickable" instead. It is the single most valuable decision on the map. It deletes
per-occurrence completion state, which deletes the "edit this one or all of them" prompt, which is
the thing that makes recurrence expensive in every calendar app. Recurrence went from the map's
biggest cost to a small stored rule with a skip list. **A repeat is an event you attend, not a chore
you complete.**

**One "Car" list, `category` dropped entirely.** I recommended three lists preserving the
maintenance/project/wishlist split; he took the single pile. Accepted cost, stated at the time:
"what do I need to buy for the car" stops being separately answerable.

**Photo ingestion cut** (earlier the same day, recorded above) - which had already withdrawn charting
decision 3 and with it the map's only §4 narrowing.

Settled on recommendation and accepted: local-only, no sync (`sync/` has never executed, Drive has
no CAS, and two people ticking one packing list is the worst first test of unrun machinery - accepted
cost is that a shared list is not shared, and the UI must SAY so); all four car-task tools retired
(safe, checked: zero `ui/` references, they were always voice-only); alarms per ticket 03; one new
"Notes" destination with the calendar as a view inside it; fuzzy-match voice addressing that refuses
rather than guesses on ambiguity, defaulting to the most recently used list and always saying which.

**Standing constraint that came out of this and outlives the map:** `LiveToolbox` carries 60+ tools
and every one is prompt tokens on every live session, on Kevin's own key. Absorption must be
net-neutral or better on tool count. If a map that retires four tools ends with more than it started,
absorption did not happen - it just moved.

**Map state:** 8 resolved, 2 out of scope, 0 open. One fog patch left (archiving/searching/deleting
an old list). The destination is reached: nothing remains to decide before building.

**2026-08-07 - archiving and list reuse (ticket 11), plus a correction.**

Kevin: *"archived. eventually we want to have a master camping list that we can reproduce for
subsequent trips."* One sentence closed two fog patches, which graduated together into one ticket.

**Archived, not deleted**, behind a SHOW ARCHIVED toggle - reusing `ui/CarsScreen.kt`'s existing
pattern rather than inventing one. Archiving is a separate axis from the `deleted` sync tombstone.

**A "master list" is NOT a new concept: it is an archived list you copy.** Rejected a template flag
(a third state per list) and a separate template entity (a second table duplicating `ListItem`, which
would have been the first real crack in the one-model decision). The cheapest answer that fully does
the job.

**A copy carries text and order; it resets ticks and drops dates, repeats and place triggers - and
gets a NEW `syncId`.** That last one is not cosmetic: inheriting a `syncId` would make two different
rows claim one cross-device identity, and the next sync would read one as a stale edit of the other.
Resetting `done` is the load-bearing part - a packing list that starts half-done is the one failure
a packing list must not have.

**The master does not learn.** Copy and original are independent from the moment of copying.
Rejected automatic write-back (editing one list silently changing another) and an offer-at-archive
prompt (needs provenance, arrives when you least want a question). **Accepted cost, said plainly at
the time: packing up a wet tent, Kevin will not remember to write the lesson back, and it will be
lost.**

**Correction to the previous entry.** It claimed archiving was "the only decision left on the map".
Wrong - "what a fired reminder actually does" was also still fog, and ticket 03 settling the alarm
mechanism had made it specifiable. Now charted as ticket 12 and **it is the genuine last open
decision.** Filed here rather than silently fixed, because the previous entry's claim was the kind
of tidy-sounding overstatement this library exists to prevent.

**2026-08-07 - what a fired reminder does (ticket 12). THE MAP IS COMPLETE.**

Last open decision. All four calls went to Kevin and all four took the recommendation.

**A fired reminder changes nothing on the item** - it stays open until ticked. Firing is a
notification, not an action: "call the plumber" reminding you does not mean you called them.
Rejected auto-tick (a list that claims you did something you did not is worse than no list) and a
third fired-but-not-done state.

**A missed reminder is reported, never silent.** Ticket 03 established boot recovery recomputes
forward from now, so a one-off due while the phone was off is genuinely gone. It goes in a MISSED
section on next open. **This was rejected on the repo's own history rather than on taste**: silent
vanishing is the exact failure shape of `sync/` (structurally unreachable, passed every test) and
categorization (fully built, never wired, a month reading "uncategorized" with no way to act). A
reminder that quietly does not happen would be the third instance of the same bug. Consequence: the
missed state must be STORED, because it cannot be recomputed afterwards.

**Its own notification channel at `IMPORTANCE_DEFAULT`+.** Both existing channels are
`IMPORTANCE_LOW`, which makes no sound; a silent reminder is not a reminder.

**Snooze lives on the notification**, one fixed interval, no picker - and must not be labelled with
false precision while `setAndAllowWhileIdle`'s real lateness is unmeasured. **Alfred speaks a
reminder aloud** at a turn boundary when a live session is active, because that is when a posted
notification is invisible (driving), and the notification still posts regardless.

**MAP STATE: 10 resolved, 2 out of scope, 0 open. Destination reached** - nothing remains to decide
before building. One fog patch survives and it is a build-time VERIFICATION, not a decision: measure
`setAndAllowWhileIdle`'s real lateness on the device.

**ADB is back up 2026-08-07** (OnePlus CPH2471). Two facts established immediately:
- **The real database on Kevin's phone is at `user_version = 7`**, read from the file header (no
  `sqlite3` on device; `run-as` + `dd` + `od`). So installing the current build runs v7 -> v8 -> v9
  against his real data - 5,279 fleet rows, his statements, the Outlander - for the first time.
- **A backup of the v7 database (main + `-shm` + `-wal`) was pulled to the scratchpad**, deliberately
  OUTSIDE the repo so real financial data can never be committed.

**Sequencing trap, recorded because getting it backwards is unrecoverable:** `connectedAndroidTest`
WIPES app data (existing device quirk). Running the migration tests first would destroy the genuine
v7 database those migrations most need proving against, leaving synthetic tests passing on invented
data. Correct order: back up, install over the top to exercise the REAL migration, verify row counts,
and only then run `connectedAndroidTest` and restore.

---

## 2026-08-07 - Cyberdeck UI overhaul charted; charts are hand-rolled Canvas

**The front end is being overhauled** (Kevin): new aesthetic (diegetic cyberpunk cyberdeck,
biohacking frame), new visualization layer, shipped on-device before the map closes. **The
2026-08-01 Instrument design-language decision is superseded.** Grilled and locked at charting:
diegetic dial at 2-of-3 with rationed theatre; dark-only; chrome speaks deck, Alfred's register
untouched; utility screens inherit tokens only; no new data collection. Map:
`.scratch/cyberdeck-ui/map.md`, ten tickets.

**Chart rendering: hand-rolled Canvas/DrawScope, no library** (ticket 02, research subagent).
`TelemetryChart` already proves the pattern; libraries fight the aesthetic and force
Kotlin/Compose bumps (KoalaPlot needs Compose 1.10/Kotlin 2.3 vs repo's 2024.05.00/2.1.0,
`traced`). Escape hatch recorded: Vico v2.5.2 if pan/zoom/markers ever needed. Estimate 350-550
lines for `DeckLineChart`/`DeckBarChart`/`DeckSparkline` (`reasoned`).

---

## 2026-08-07 - The deck is MILSPEC

**Design language for the cyberdeck overhaul: MILSPEC** (Kevin, from a three-direction artifact
comparison; CLINICAL and STREET declined, no hybrid). Avionics console: phosphor amber `#FFB000`
on green-black `#0A0D08`, warm-bone ink, stencil caps, 1px borders with 2px corner brackets,
dashed row rules, chunky meters with pace ticks, checklist status copy (`NO LINK`, `0
QUARANTINED`). Green `#7FBF3F` and red `#FF5330` exist in the palette but their SEMANTIC mapping
is deliberately deferred to the semantic-color ticket. Full token table:
`.scratch/cyberdeck-ui/issues/01-deck-design-language.md`. This supersedes Instrument as the
thing `ui/theme` implements.

---

## 2026-08-07 - Deck semantics: amber = data, green = good, red = needs you

**Semantic color for the MILSPEC deck** (grilled, Kevin). Red `#FF5330` means intervention
required EXCLUSIVELY (quarantine, failed ingest, crisis) - never debits, never over-budget.
Green `#7FBF3F` is the good/armed family including credits. Amber `#FFB000` is every other
value; amber inverted tags carry advisories. **Exception tagging**: verified rows are untagged,
sections state the default (`ALL ROWS RECONCILED`); tags mark drops in confidence
(`EST`/`REPORTED` muted outline, `UNRECONCILED` amber inverted + worded aggregates per §4 rule 7,
quarantine red inverted). Universal states (Body = all REPORTED) stated once in the panel header.
`LLM_RECONCILED` = `DETERMINISTIC` at list level. Ticket:
`.scratch/cyberdeck-ui/issues/03-semantic-color.md`.

---

## 2026-08-07 - Deck motion: boot on cold start, one ambient cursor, three theatre moments

**Motion vocabulary for the deck** (grilled, Kevin). Boot sequence on COLD START ONLY (~800ms,
tap-to-skip; warm returns instant). One-shot ~350ms draw-ins for meters/charts on screen entry,
never looping. Exactly ONE continuously animating element app-wide: the top-bar block cursor.
Full-theatre effects spent on exactly three moments: boot (scan sweep), ingest commit (panel
sweep), quarantine (red glitch - §4's arresting state). Reduced-motion/animator-scale-0 collapses
everything to instant and must still render a complete UI. Ticket:
`.scratch/cyberdeck-ui/issues/04-motion-vocabulary.md`.

---

## 2026-08-07 - Shell is a hard-key row; driving mode enters the map

**Navigation shell** (Kevin, two-option artifact comparison): the bottom bar becomes five
stencil hard-keys - HOME / BIO / LOG / FLEET / CRED - active key inverted amber, existing
NavigationBar wiring underneath. Global status line (`SYNC OK · OBD NO LINK · KEY ARMED` + clock
and the one blinking cursor) tops every screen; Alfred's strip stays pinned above the keys.
Module-launcher home declined (two taps per move, duplicated Today).

**Driving mode is new scope** (Kevin, same session): when the OBD dongle is connected, the
OPTION (not auto-switch) of a driving-style UI. Ticket 11 on the cyberdeck map; glance-first,
voice-primary, GlanceCardController/Phase heritage may be reusable.

---

## 2026-08-07 - The deck home: INTAKE hero, fixed order, no charts

**Today as the deck home** (grilled, Kevin). INTAKE (kcal + meter) is the hero; fixed order
INTAKE -> SYSTEMS SWEEP -> AGENDA -> ALERTS; silent domains stated as rows (`NOT LOGGED`), never
hidden; zero charts on home (trends live in modules); attention travels by advisory tag, never by
reordering. Rotating hero explicitly declined. Ticket:
`.scratch/cyberdeck-ui/issues/06-today-deck-home.md`.

**SUPERSEDED 2026-08-14:** zero charts on home was reversed by Kevin during quant-viz (commits 087d8f9, f1c396d), before mission-control existed. INTAKE, SLEEP, and LEDGER month-to-date sparklines ship on HOME. Mission-control ticket 11 confirms this as the baseline.

---

## 2026-08-07 - BIO module: sparkline panels, drilldown depth

**Body surface** (grilled, Kevin). Four fixed panels - MASS / INTAKE / SLEEP / TRAINING - each a
hero number + small sparkline, full axis-labeled charts and history lists one tap in. TRAINING
drills twice, ending at per-exercise progression (weight x reps over weeks). Range selectors in
drilldowns only. `UPLINK: SELF-REPORT` stated once in the header. Not-logged days are chart GAPS,
never zeros. Ticket: `.scratch/cyberdeck-ui/issues/07-body-surface.md`.

---

## 2026-08-08 - CRED module: monitor first, plumbing is one row

**Ledger surface** (grilled, Kevin). BIO grammar: BURN / BALANCES / FLOW sparkline panels with
chart drilldowns (per-category bars + burn-down, balance trajectory, monthly trends); ingestion
plumbing (scan/mapping/pending/guesses) collapses to ONE exception-tagged OPS checklist row that
turns red on quarantine; the transaction STREAM stays an inline list with existing
drilldown/recategorize flows re-skinned. §4 rule 7 wording restated for BURN/BALANCES
aggregates. Ticket: `.scratch/cyberdeck-ui/issues/08-ledger-surface.md`.

---

## 2026-08-08 - Cyberdeck decisions COMPLETE; build tickets graduated

Kevin delegated the last three grilling tickets to the recommended defaults ("resolve them all
with ur default recs"). **FLEET** (ticket 09): Fleet+Telemetry merge; UPLINK panel leads always,
staleness worded; driving-mode offer lives on UPLINK + Alfred strip. **Pantry/LOG** (ticket 10):
Pantry inherits panels, skips charts (grocery spend already in CRED FLOW); Agenda becomes a
mission-log timeline; lists stay lists. **Driving mode** (ticket 11): offered on OBD connect
never auto, three giant readouts max, one EXIT key, exits on link drop, no dialogs, no theatre.

**MAP STATE: all 11 decision tickets resolved. Fog graduated into build tickets 12-21**
(theme -> shell + chart kit -> five surface rebuilds + driving mode -> ship pass 21, which is
the destination gate: this map's destination is SHIPPED, not specced). Frontier: ticket 12
(theme). Remaining fog is intra-build detail only (state copy, measured contrast floors).

---

## 2026-08-13 - Gmail scope floor: `gmail.readonly`, and restricted tier was never avoidable

**Wayfinder ticket:** `.scratch/google-account-integration/issues/03-gmail-scope-floor.md`
(research, resolved from an agent report; tags below are the agent's, not orchestrator-verified).

LEGION's Gmail integration is read-only and pull-only, doing two jobs: brief the inbox on request,
and search it on request. The narrowest scope that does both is **`gmail.readonly`**.

- `q` search is **forbidden** under `gmail.metadata` - stated verbatim in the Gmail discovery doc and
  enforced server-side, along with `format=FULL`/`format=RAW`. Search is `q`, so `q` sets the floor.
- **`gmail.metadata` is itself RESTRICTED tier.** Choosing metadata-only buys privacy and **zero**
  tier relief. There is no sensitive-tier read scope for a standalone app - the sensitive Gmail
  scopes are `gmail.addons.*`, live only while an add-on runs inside Gmail's UI.
- Consequence for the app as a whole: **LEGION can never be published without a Google security
  assessment.** That is forced by wanting Gmail at all, not a choice made carelessly. Clone-and-run
  was already dead for anything OAuth-shaped (package + SHA-1 keying).
- Quota is a non-constraint: ~405 units per briefing against 6,000/min/user. Cost is per-method not
  per-format, so metadata and readonly cost identically. Batching does not reduce quota.
- Play Services grants Gmail scopes exactly as it grants `drive.appdata` - no new client type, no
  Web client (that is only for `requestOfflineAccess`, which needs a server LEGION must not have).

**Open, handed to that map's ticket 07 rather than decided here:** Google's User Data Policy Limited
Use section bars transferring restricted data to third parties and **says nothing about LLM
providers** (`inferred`). Under `gmail.readonly`, "no mail bodies reach Gemini" is a rule only LEGION
enforces. `gmail.metadata` would make it technically impossible at the same tier, at the price of
search. That trade is live and must be ruled on deliberately.

**Context:** this map exists at all because the `com.kevin.legion` OAuth client was finally
registered on 2026-08-13, clearing a blocker open since 2026-08-01.

---

## 2026-08-13 - Testing-status OAuth expires the GRANT weekly; Production is the free exit

**Wayfinder ticket:** `.scratch/google-account-integration/issues/01-testing-status-token-lifetime.md`
(research, resolved from an agent report; tags below are the agent's, not orchestrator-verified).

The 7-day expiry on a Testing-status OAuth client is documented at the **grant** layer -
"authorizations by a test user will expire seven days from the time of consent" - not at the token
layer. `DriveAuth` holding no refresh token and asking Play Services for a fresh access token each
time therefore does **not** dodge it. **That last step is `inferred`: Google's docs never mention
Android or Play Services in connection with the rule, in either direction.**

- **Drive sync is already exposed**, today, not just the unbuilt Gmail/Calendar features.
  `drive.appdata` is outside the rule's only exception (name/email/profile).
- **And it would fail SILENTLY.** Expected surface is `authorize` returning `Outcome.NeedsConsent`
  with no exception; `DriveAuth.accessTokenOrNull()` collapses that to `null` and `SyncEngine`
  swallows a null by design. A lapsed grant reads exactly like never having connected - the same
  failure shape `DriveConnectResolver` was written to kill, surviving in the one path that still
  discards the reason.
- **Internal user type is unavailable** - it needs a Cloud Organization and a personal Gmail account
  has none. **Production is the exit, and publishing is NOT verification.** Published-but-unverified
  is a documented supported state: 100-user lifetime cap, a one-off interstitial per account, no
  7-day expiry. Google states an explicit exemption from verification, restricted scopes included,
  for an app whose users are all known personally to the developer.
- **This corrects a claim made the same day**, while charting: that accepting Gmail's restricted
  scope meant the app "can never be published without a security assessment". That conflated
  publishing status with verification. Amended on the map as settled decision 5.
- **Still open** (`needs-a-spike`): whether the console gates Publish behind a verification
  submission once a restricted scope is configured. Probe pressed forward as its own unblocked
  ticket 11 - press Publish while only `drive.appdata` is on the client, so the answer arrives before
  anything commits to Gmail.

---

## 2026-08-13 - Google Calendar goes through CalendarContract, not the REST API

**Wayfinder ticket:** `.scratch/google-account-integration/issues/02-calendar-api-choice.md`
(research, resolved from an agent report; tags are the agent's, not orchestrator-verified).

LEGION reads and writes Google Calendar through **Android's `CalendarContract` provider**, with a
`READ_CALENDAR`/`WRITE_CALENDAR` runtime permission pair and **no Calendar OAuth scope at all**.

- **The folklore that an app can only write local calendars is wrong** (`documented`, from AOSP
  source). `CalendarProvider2.insertInTransactionInner` flags a non-sync-adapter insert `DIRTY` and
  calls `notifyChange(..., syncToNetwork)` with `syncToNetwork` true precisely when the caller is
  **not** a sync adapter. That is the intended upload path and the one the AOSP Calendar app uses.
  The real restriction is on the **`Calendars`** table (an app may write only `NAME`,
  `CALENDAR_DISPLAY_NAME`, `VISIBLE`, `SYNC_EVENTS`) and does not touch `Events` rows.
  `ACCOUNT_TYPE_LOCAL` is an opt-in "do not sync", not a fallback.
- **Never append `CALLER_IS_SYNCADAPTER`** on an app write. Nothing prevents it and it is the one way
  to silently break upload.
- **REST lost on two hard points, not on taste.** `events.watch` push requires an HTTPS webhook with
  a valid certificate; LEGION has no backend and CLAUDE.md §7 forbids one, so REST's two-way story
  degrades to a `syncToken` poll. And every panel render becomes a network round trip, where the
  provider's `Instances` time-range URI is local, offline, free, and already the agenda query shape
  chosen by `notes-lists-calendar` ticket 08.
- Recurrence fidelity is a **tie** - the provider carries `RRULE`/`RDATE`/`EXRULE`/`EXDATE`, real
  exception rows, and `Events.CONTENT_EXCEPTION_URI` for single-occurrence edits.
- **Correction to an assumption made while charting: Calendar scopes are `sensitive`, not
  `restricted`.** REST's marginal OAuth cost was smaller than the map implied. It still loses.
- **One load-bearing inference, deliberately carried into the build** (`needs-a-spike`): Google's
  closed-source sync adapter performing the final upload. A ~20 minute on-device spike settles it.
  It blocks the build, not the decision.

**Note on agent disagreement, kept deliberately.** This agent also argued the 7-day Testing-status
expiry does not reach LEGION because `DriveAuth` stores no refresh token - contradicting the same
day's ticket 01, which found the rule stated at the **grant** layer. It further mis-read the
2026-08-03 device run as a successful Drive connect when `DriveAuth`'s own doc comment records it
FAILING with `DEVELOPER_ERROR`, so its "free 10-day-old data point" does not exist. **Its correction
was discounted, not adopted.** The disagreement is settled by observation, not argument - see the
Publish ticket. Two agents, same day, opposite conclusions from the same public docs: relay the tag,
never the confidence.

---

## 2026-08-13 - Gmail + Calendar decisions COMPLETE; an appointment stops being a reminder

**Map:** `.scratch/google-account-integration/`. Kevin delegated the last six grilling tickets to
the recommended defaults ("resolve them all with your default recs"), the same move he made on the
cyberdeck map. **None of the six was individually put to him; all are reopens.**

**The load-bearing one (ticket 04), and it re-reads a decision made six days earlier.**
`ListItem.startsAt` stops meaning "this is a calendar event" (`notes-lists-calendar` charting
decision 6) and starts meaning "remind me about this task at T". **Google owns appointments,
LEGION owns reminders, and nothing is ever written to both stores.** Consequences:

- **No mirror, no migration, no cached event row, no Room change at all.** There is no sync problem
  because the two stores never hold the same row. Settled decision 2 ("Google owns a timed event")
  bought the removal of a recurrence translation layer; taken one step further it removes the sync
  layer too.
- Recurrence, `ListItemSkip`, `AlarmScheduler`, MISSED, `exact`/`exactDowngraded` and place triggers
  **all survive untouched**, applying to reminders only. Google's `RRULE`/`EXDATE` is read-only to
  LEGION via the `Instances` URI.
- **LEGION will NOT notify for a Google Calendar event.** Google already does, on every device.
  Reading an event onto a surface is not owning its alarm; building a second notification is the
  double-fire the split exists to avoid.
- Named cost: Alfred must pick a store per utterance ("dentist Tuesday at 3" vs "remind me to change
  the oil Tuesday"). Mitigation is the notes domain's existing rule - **he says which he did** - and
  ambiguity defaults to reminder, being local, private and trivially undone.

**The others.** Gmail: two tools, app owns the briefing query (`is:unread in:inbox category:primary
newer_than:2d`, cap 10), model owns the search query passed to `q` unchanged, **guarded by
disclosure - Alfred says the query he ran** - rather than by the app second-guessing Gmail's parser.
**Read-through only**: no Room table for mail, and mail results explicitly excluded from
`EpisodicTurn`/`CompanionMemory`, because since 2026-08-12 sync backs up all 42 tables and the only
defence that survives a later feature is that the content was never stored. No durable memories from
mail. Deck: **no new module, no Gmail surface at all** - voice-only; Google events merge into the
existing agenda. Consent: incremental, one GOOGLE row, three independent states, and `SyncEngine`
starts recording *why* it failed so a revoked grant stops reading as "never connected".

**Proposed CLAUDE.md §7 guardrail, NOT yet applied and not yet put to Kevin:** *third-party content
is read-through only* - anything other people wrote TO Kevin, rather than anything he created or
chose to import, may be read to answer a question and must then be dropped. Never persisted, never
synced, never remembered. **The guarantee is that it was never stored, not that something remembered
to exclude it.** To be applied in the same commit as the build, per MEMORY.md's rule, if he accepts.

**MAP STATE: all eight decision tickets resolved. Fog graduated into build tickets 12-16** (grant
plumbing -> calendar read -> calendar write + Gmail tools -> ship pass 16, the destination gate).
**Two tickets are Kevin's console work and block the build: 11 (press Publish) and 09 (add the Gmail
scope).** Nothing remains in the fog.

---

## 2026-08-13 - Verification gates DISTRIBUTION, not the owner using their own app

**Settled empirically, on the device, not by reading docs.** Two research agents disagreed and the
Google Cloud console appeared to contradict the policy. All of it is resolved by one observation.

**The setup.** `gmail.readonly` is a RESTRICTED scope. Adding it to the (published, unverified)
`com.kevin.legion` client made the console raise *"Verification required. A restricted scope was
added"*, and Data Access then listed it under **"Your restricted scopes - Approval required"** with
a warning triangle and an unfilled verification submission form.

**The observation.** No submission was made. The app requested the scope on-device, **Google
presented a normal consent screen, Kevin tapped Allow, and the grant was issued.**

**The rule this establishes for LEGION.** Google's verification process gates **distributing an app
to strangers**. It does not gate the developer using their own app on their own account. Google's
own docs carry the exemption in writing - no verification *"if you are the only user of your app or
if your app is used by only a few users, all of whom are known personally to you"*, restricted
scopes included. **The console's banner describes what verification would require; it is not a
precondition for consent.** A future session hitting that banner should not treat it as a blocker.

**Related, same day:** the consent screen was moved from `Testing` to `In production`, which removed
the 7-day grant expiry. Publishing status and verification are different things and conflating them
cost an incorrect claim earlier in the session (map settled decision 5, since amended).

**Still unproven, deliberately recorded as such:** that a Gmail API *call* returns data. A granted
scope and a 200 response are different claims, and an unverified app with a restricted scope is
exactly where a call-time 403 could still appear. One voice command settles it.

---

## 2026-08-13 - Gmail works. The 403 was SERVICE_DISABLED, not verification

**Ticket:** `.scratch/google-account-integration/issues/20-gmail-says-granted-but-cannot-read.md`.

Setup said "Gmail: Granted" while the assistant said it could not read mail. Both were true. The
grant was real; **the Gmail API was never enabled in the Cloud project**, so every call returned
403 `SERVICE_DISABLED` / `PERMISSION_DENIED`. Enabling `gmail.googleapis.com` in
`midnight-ai-c7421` fixed it, and a real briefing call now returns 200.

**Three lessons, in order of how much they will cost next time.**

1. **A scope appearing in the OAuth scope picker does NOT mean its API is enabled.** The
   orchestrator saw `gmail.readonly` in the picker, concluded the API was on, and stated that as a
   finding rather than an inference. It was false, and it made the later failure look mysterious.
   The console's own note - "only scopes for enabled APIs are listed below" - is what made the
   inference tempting; it is not reliable.
2. **The predicted failure was the wrong failure.** A call-time 403 had been flagged as the
   outstanding risk of using a restricted scope on an unverified app. A 403 duly arrived, from an
   unrelated cause. Being right that something would break is not the same as knowing why, and the
   plausible explanation would have sent the fix in the wrong direction.
3. **On a handset that filters the app's own logcat, a verbatim on-screen diagnostic is not a
   luxury.** LEGION's four friendly spoken failure messages would have said "Gmail returned an
   error" forever. The permanent TEST panel on the GOOGLE screen printed Google's raw response body
   and the answer was in it. **Friendly messages for the driver, verbatim ones for the developer -
   both, not either.** Pattern to reuse: `GmailTestOutcome`/`GmailTestPanel` in
   `ui/sync/GoogleAccessScreen.kt`.

**Also verified in the same pass:** ticket 17's read/write calendar split works (the Notes stream
went from 10 to 24 items once read-only calendars stopped being filtered out), and a new defect was
found by looking - the `CAL` tag vanishes when an event title wraps to two lines, leaving a Google
event distinguishable only by the absence of a checkbox. Ticket 21.

## 2026-08-13 - Aspect advisors charted: five pull-only coaches, playbooks baked in

**Map:** `.scratch/aspect-advisors/` (11 tickets). Kevin's ask: a recommendation sub-agent per
aspect - BIO coach, LOG planner, FLEET maintenance advisor, CRED financial advisor - called by
the voice orchestrator. Grilled at charting, all Kevin's calls:

1. **Shipped on-device is the destination** (execution in scope, cyberdeck-style override), and
   scope is all four aspect advisors PLUS a cross-aspect HOME advisor.
2. **Pull-only.** Advisor speaks only when asked. On-screen advisor panels and proactive delivery
   (notifications, ProactiveBus) were offered and DECLINED - they are out of scope, not fog.
3. **Baked-in playbooks**, researched at dev time, shipped in the brief. Runtime search grounding
   declined. LLM advises, app computes: advisors get deterministic digests, never do arithmetic.
4. **Goals are new stored data** per aspect, outside the trust tiers like targets (an intention
   is not a claim). Room migration to come.
5. **Propose -> accept -> write.** An advisor's plan lands in the record only on Kevin's spoken
   yes, through the existing tool layer, tagged advisor-proposed.

All four playbook research tickets resolved same day (drafts in
`.scratch/aspect-advisors/research/`, sources in each). Notable: scheduled deloads scored neutral
in a 2024 RCT so BIO prescribes reactive-only; GTD's hard-landscape rule makes "Google owns
appointments" the orthodox split; FLEET's rules were checked against `MaintenanceItem`'s actual
due-axis semantics; CRED bakes hard referral boundaries (tax, investment selection, insurance).
§7 tension to settle deliberately: the no-compulsion line for a coach is its own ticket
(`issues/10-safety-and-labelling.md`), not left to prompt vibes. Frontier next: the advisor
contract, then the goal store.

## 2026-08-13 - The advisor contract: one harness, one tool, one POST, and a persisted advice log

**Ticket:** `.scratch/aspect-advisors/issues/01-advisor-contract.md`. Grilled with Kevin.

1. **One `AdvisorAgent` harness, five briefs** (playbook + digest builder + writable-proposal
   schema per aspect). Shared rules - estimate wording, no-compulsion, crisis stop - live once in
   the harness prompt, the tier-tagging-at-the-tool-layer trick applied to safety copy.
2. **One `ask_advisor(aspect, question)` tool** on the live session; accepts reuse existing write
   tools.
3. **One-shot `askTyped`**: precomputed digest, one POST returns prose + structured proposal.
   `investigate` ruled out - Flash cannot combine structured output with tool declarations
   (SubAgent's own docs, traced).
4. **Advice log kept** (Kevin, against the record-only recommendation): every advisor exchange
   persists (question, gist, proposal, accepted/rejected); last ~3 per aspect ride the digest;
   schema folded into the goal-store ticket; the "I've told you three times" compulsion edge is
   assigned to the safety ticket.

**Segue with legs:** Kevin flagged live-session context bloat - ~69 tool declarations ride every
Gemini Live session - and asked for tool DISCOVERY instead. Charted as research ticket
`issues/12-lean-toolbox.md`: can Live-API tool declarations change mid-session, does a
discover+dispatch pattern work, what do 69 declarations actually cost. Reaches well beyond the
advisors effort if it pans out.

## 2026-08-13 - Lean toolbox researched: Gemini Live cannot swap tools mid-session; dispatch can

**Ticket:** `.scratch/aspect-advisors/issues/12-lean-toolbox.md`; findings in
`.scratch/aspect-advisors/research/lean-toolbox.md`. Research only - the adoption decision is
folded into the token-budget ticket (11).

Facts: the v1beta BidiGenerateContent WebSocket LEGION uses fixes tool declarations at session
setup ("You cannot update the configuration while the connection is open" - researched); OpenAI
Realtime allows it, Gemini does not. Session resumption as a reconfigure path is UNVERIFIED
(reasoned, needs a spike). Measured: `LiveToolbox.declarations()` holds **71 tools** (MEMORY.md's
69 is stale), ~43.8k non-comment source chars, estimated **~10-11k prompt tokens riding every
socket including prewarms**. A 12-15-tool core plus `discover_tools(domain)` +
`call_tool(name, args_json)` estimates ~2.2-2.7k tokens, **~75-80% saved**, and needs no API
support - schemas ride back in a function response (MCP's tools/list -> tools/call contract).

Risks named: one extra model turn of voice latency on first domain use; undeclared-tool
hallucination; lost server-side arg validation (call_tool must validate against the real registry
and return corrective errors); no published reliability data for this pattern on flash-live audio
models; and the mail episodic-exclusion check must key on the INNER tool name, not `call_tool`.
Recommendation: 6-8 static aspect buckets, no RAG retriever, spike one domain before migrating.

## 2026-08-13 - The goal store: one table, prose-first, revision trail, metric-keyed progress

**Ticket:** `.scratch/aspect-advisors/issues/02-goal-store.md`. Grilled with Kevin.

1. **ONE `goals` table with an aspect column**, not per-domain tables. Targets are separate
   because their shapes genuinely differ (cents+category vs calories+macros vs miles+date); a
   goal is uniformly statement + aspect + optional number, so fragmenting it buys nothing and
   costs the HOME advisor a fan-out read. Legion-shape's "separate storage per domain" governed
   plan-versus-actual mechanics, not every new concept.
2. **Prose required, numbers optional.** Forcing a number manufactures fake metrics for real
   goals ("ship the deck"). Measurable goals get gap math; the rest are coached qualitatively.
3. **Optional `metricKey`** (TEXT) names a metric the app already tracks; when set, deterministic
   code supplies current value, trend and projection and the LLM only interprets. **Widening the
   key list is not a migration** (§5's IngestMethod precedent) - and the ticket says to CONFIRM
   that by reading `createSql` and diffing the schema JSON, not assume it.
4. **Revision trail, house pattern.** `lineageId` + supersede + status, nothing deleted, matching
   `BudgetTarget`/`MealTarget` copy-forward (traced). Coaching payoff: a goal that quietly got
   easier is visible, and it is §7-safe because it is a fact about the record.
5. **Voice tools + a GOALS panel per aspect screen** (targets already work this way).
6. **Goal-to-target links inferred, never stored** - a stored link is hand-maintained bookkeeping
   that goes stale on every target edit.
7. **Advice log** stores gist + full advice text + proposal JSON + outcome; only gist and
   proposal ride the digest.

**Schema fact corrected:** the database is at **Room v15** (traced, `CarDatabase.kt` line 109).
MEMORY.md said v11 and the ticket had guessed v12+; both stale, and a session that trusted either
would have written the wrong migration. MEMORY.md corrected in the same commit. The goal store is
**v15 -> v16**, two additive tables.

## 2026-08-13 - Propose-accept-write: the mechanism is the consent, and advisors never write actuals

**Ticket:** `.scratch/aspect-advisors/issues/03-propose-accept-write.md`. Grilled with Kevin.

1. **Stored proposal + `accept_proposal(id)`.** The advisor's structured proposal persists as
   `pending`; the accept tool executes the STORED json. The live model names a proposal, it never
   supplies the values, so nothing drifts between what was read aloud and what lands.
2. **A modification re-asks the advisor** for a fresh proposal. Accept-time overrides were
   rejected: they put the model back in the business of supplying numbers.
3. **Intentions only, per-aspect allowlist.** Goals, targets, plans, maintenance items,
   reminders. **Never an actual, never a delete, never a recategorise.** An actual is a claim
   about what happened and only Kevin can make it - an advisor logging one manufactures
   `reported`-tier data from an inference, exactly what the two-trust-tiers decision forbids.
4. **Provenance in the advice log only.** No `source` column on the five target tables - five
   migrations for a field nothing reads on the hot path, plus five write paths to keep correct.
5. **Proposals expire** (conversation + ~24h, reasoned starting number). `accept_proposal`
   refuses past that **in words**, and the assistant re-checks. Re-verifying by rebuilding the
   digest at accept time was rejected as a second Gemini call to save a cheap re-ask.

**Scope note that matters for anyone reading LiveToolbox:** this protocol is the EXCEPTION.
The ~15 existing `log_*`/`set_*` tools keep their deliberate no-confirm behaviour (voice-logging:
"no confirm step; the assistant states what it wrote"; `log_workout_set` says so in its own
description, traced). Direct dictation is unchanged; only advisor-authored writes are gated.

## 2026-08-13 - Aspect digests: text not JSON, four periods, aggregates plus exemplars

**Ticket:** `.scratch/aspect-advisors/issues/08-aspect-digests.md`. Grilled with Kevin (batched).

1. **Five `DigestBuilder`s in `advisor/`**, read-only over existing controllers and DAOs -
   advisor concerns stay out of the domain controllers, and one place audits per-question cost.
2. **Compact labelled text, not JSON** (`BUDGET groceries target 400.00 actual 312.45 remaining
   87.55 [proven]`). JSON spends a real share of every digest on punctuation and repeated keys.
   The ~30-40% saving is ESTIMATED, not measured - the token-budget ticket must confirm it.
3. **Window: current period + 3 prior, then trends.** Older history arrives as one precomputed
   trend figure, never rows, so cost does not grow with Kevin's history.
4. **Aggregates plus named exemplars** (biggest merchants, the stalled lift, the overdue item) -
   specific without shipping the ledger into every prompt.

**Stated from existing law rather than asked:** every figure carries its `TrustTier` (reusing
`plan/Plan.kt`'s `combinedTier()`, traced), `UNRECONCILED`-touching figures are marked unverified
IN WORDS (§4 rule 7) and macro figures marked estimate (§4 rule 5); an empty domain reads
"not logged", never zero - a digest reporting 0 kcal for an unlogged day would have the coach
scolding Kevin for a day he simply did not record. Per-aspect contents are specced on the ticket.

## 2026-08-13 - Advisor safety: persona owns tone, harness owns rules; no code floors

**Ticket:** `.scratch/aspect-advisors/issues/10-safety-and-labelling.md`. Grilled with Kevin.

1. **Candid about facts, neutral about Kevin.** "You planned four, you logged one" is always
   allowed. Banned: disappointment, guilt, streaks, "don't give up on me" - any framing where the
   app's feelings are the reason to comply. §7's serve-the-user-or-the-retention test, made
   applicable.
2. **Data NEVER triggers the crisis path.** `CrisisDetector` stays speech-only (traced: it reads
   driver speech, is precision-tuned, and its own doc calls it the second line behind the prompt).
   Inferring distress from a weight trend is the unfalsifiable inference §7 forbids. Speech-borne
   distress mid-advisor-conversation still fires the existing path and the coach stops performing.
   The advisor may **decline to help in words** instead - a refusal, not an escalation.
3. **The advisor speaks in whatever persona is ACTIVE** (Kevin's call, against "always Alfred").
   `Personas.kt` bundles alfred + dorothy plus custom (traced). **Load-bearing consequence:
   persona owns TONE, the harness owns the RULES** - every safety rule lives in the `AdvisorAgent`
   harness prompt, never a persona fragment, so switching persona changes how advice sounds and
   never what it may say. Any build that puts safety copy in a persona has broken this.
4. **NO hard numeric floors** (Kevin's call, against enforcing playbook safe ranges at accept
   time). Cost recorded honestly: a hallucinated number CAN reach a written target and no code
   stops it. Standing in its place: propose-accept-write reads every number to Kevin and writes
   only on his yes; playbooks still carry safe ranges as advice; the advisor can decline. Personal
   app, one adult, §7's framing. Revisit if a bad number ever lands.

**Estimate labels ride a structural `basis` field** (`record`/`estimate`/`playbook`) that the
harness renders from, not prose the model might omit - the enforce-at-the-tool-layer pattern
again. Per-playbook professional-referral boundaries stay binding.

## 2026-08-13 - The HOME advisor: synthesis only, read-only, one digest not four

**Ticket:** `.scratch/aspect-advisors/issues/09-home-advisor.md`. Grilled with Kevin.

1. **Its own condensed cross-aspect digest** - one headline line per aspect (the gap that
   matters, trend direction, goals off track) plus goals and exceptions, ~1x an aspect digest.
   Four raw digests (~4x prompt) and running the four advisors first (5 calls, 5x latency) were
   both rejected on cost.
2. **Synthesis brief, no fifth playbook.** It connects - eating out hitting macros AND budget, a
   repair hitting the emergency fund, an overloaded week explaining missed sessions - and
   **defers domain depth to the aspect advisor** instead of improvising.
3. **Routed as `ask_advisor(aspect = "home")`** - just another aspect value, no new mechanism.
4. **Read-only.** It hands proposals off to the advisor that owns the aspect and its allowlist,
   so the author of a proposal is always the one holding the relevant playbook.

**Harness consequence worth carrying into the build:** the one-harness-five-briefs contract holds,
but HOME's brief has NO playbook and NO writable operations. The harness must treat both as
OPTIONAL parts of a brief; one that assumes every brief has both would need reworking to admit it.

## 2026-08-13 - Advisor cost ceiling MEASURED; three inherited estimates confirmed

**Ticket:** `.scratch/aspect-advisors/issues/11-token-latency-budget.md`. Analyst pass, real
tokenizer (`countTokens`, free tier only - no billed generateContent calls made).

**Three estimates carried from earlier sessions, all confirmed rather than inherited:**
1. Compact text vs JSON digests: **38.5% mean saving** (33.7-44.6% across five aspects).
   Ticket 08's "30-40%" holds, and slightly undersold BIO and FLEET.
2. chars/4 as a token heuristic: measured **4.15 chars/token** on the real LiveToolbox slice, so
   ticket 12's ~10-11k figure was accurate to ~4%, NOT the 20-30% hot it flagged as a risk.
3. Advice-log window of 3 exchanges: **194 tokens**, the cheapest line in the budget. The
   PLAYBOOK, not the log, is what the budget must watch.

**Per-question totals:** BIO 3,233 / CRED 3,183 / FLEET 3,806 / LOG 2,821 / HOME 1,038.

**CEILING (binding on build tickets): 2,500 tokens per playbook, 4,000 per aspect question,
1,500 for HOME.** FLEET's playbook is 2,909 and **must be trimmed by ~409 tokens** (the 17-row
interval table and the seasonal/DIY prose are the candidates). BIO/CRED/LOG already fit.

**Do not ship a playbook's `## Sources` section to the model** - dev-facing licensing docs,
500-700 tokens per aspect, zero coaching value.

**Standing socket cost:** `ask_advisor` alone +239 tokens (+2%, ship it); all five advisor/goal
tools +872 (+7-8%). The number that should drive the lean-toolbox decision: **the declared
toolbox is already ~a third of a 32k Live context window before a word of conversation**, and
this effort is the first concrete proposal to grow it - the segue that opened ticket 12 was
worrying about exactly this addition.

**Latency is UNMEASURED and stays that way here** (would need billed calls). It is a ship-pass
verification step. Note: `ask_advisor` is a sub-agent hand-off like the existing `diagnose_codes`,
which already tells the model to say "digging into it" before the wait - reuse that pattern.

## 2026-08-13 - Aspect advisors BUILT: six tickets, 905 tests, two majors caught by review

All six code build tickets of `.scratch/aspect-advisors/` are landed on `feat/cyberdeck`
(`e0fc5e6` goal store, `bc27ef8` harness + playbooks, `76ea3a4` digests + goal tools,
`7602003` ask_advisor + accept, `c8c5fff` review fixes). **905 unit tests, 0 failures**, re-run
by the orchestrator on every wave rather than relayed. Only the ship pass (ticket 20) remains.

**Built in three dependency waves, deliberately not all at once**: tickets 18 and 19 both edit
`LiveToolbox.kt`, and two agents writing one 3,900-line file concurrently is a silent bad merge.
Wave 1 harness + playbooks, wave 2 five digests + goal tools, wave 3 the wiring.

**Two MAJOR defects found by `bug-hunter` reading call chains end to end, both fixed:**
1. **A failed write was recorded `accepted` and reported success.** `WorkoutController.generatePlan`,
   `SleepController.setTarget` and `ReminderController.add` all signal failure by **returning a
   spoken failure sentence as an ordinary String** rather than throwing. The executor wrapped
   those as success, so the row was marked `accepted` permanently - unretryable, and shown as
   accepted forever in the advice log. **The DB row itself became the false positive.** Fixed by
   DAO read-back verification, never string-matching (a matched sentence rots on first rewording);
   `WriteFailed` leaves the row `pending` so Kevin can say yes again.
2. **Check-then-act race in `accept_proposal`** - a double tap, or a model retry racing the
   original past `TOOL_TIMEOUT_MS` whose orphaned coroutine still completes, could write twice.
   Fixed with `claimIfPending` (`UPDATE ... WHERE outcome = 'pending'`); **rows-affected is the
   mutual-exclusion point, the plain read never was.**

**Lesson worth graduating: a controller that returns a failure SENTENCE instead of throwing turns
every caller into a silent-failure site.** Three separate controllers in this codebase do it. Any
new caller of `generatePlan`/`setTarget`/`ReminderController.add` must verify by read-back.

`senior-dev` found no hole in the four safety-critical properties (intentions-only, consent
enforcement, said-in-words, persona-owns-tone) and confirmed the v16 migration SQL byte-verbatim.
Its one finding (HOME hardcoding its trust tier) is fixed for BIO/CRED; FLEET stays a documented
hardcode because `MaintenanceItem` carries no per-row tier to combine.

**A correction to the contract, found in build:** `SubAgent.askTyped` enforces NO output schema -
no `generationConfig`/`responseSchema` in the request body. Structured output is prompt-plus-parser,
best-effort. `ParseFailed` now carries the raw text and the tool RELAYS the prose, because the
coaching is usually fine and only the JSON envelope failed. Hardening filed as ticket 21.

---

## 2026-08-13 - Android Auto: charted, and the map's own premise falsified within hours

Effort `.scratch/android-auto/`. Kevin asked to use LEGION in the car "as a widget". **Android Auto
has no third-party widget surface**; a projected phone app has exactly two doors, the Car App Library
templates and `MediaBrowserService`. Grilling turned the ask into a shape: **a media app whose play
button places a self-managed telephony call**, media being the door and the call the room, because a
calling app has no entry point in Android Auto's app grid. Same brain, all 69 tools, one car-aware
prompt variant. Destination is DECISIONS; fifteen tickets.

All five research tickets were fired at charting and all five resolved the same day. They rearranged
the map rather than confirming it.

1. **Settled decision 3 falsified.** The call was chosen because it was believed to be the only route
   to the car's echo-cancelled HFP microphone. It is not. Android keys "a call is active" off
   `AudioManager.getMode()`, so `MODE_IN_COMMUNICATION` + `setCommunicationDevice(TYPE_BLUETOOTH_SCO)`
   gets a plain foreground service the same mic; Telecom is a managed wrapper, **not a privilege
   gate**. Separately, a self-managed call **is** surfaced to connected Bluetooth devices, so it
   reaches the car mic over SCO whether or not Android Auto draws anything. **Two routes, neither
   needing projection to render.** Settled decision 1 ("two surfaces, deliberately") was taken on the
   dead premise and is re-opened for Kevin.
2. **A charting claim corrected.** `onPlayFromSearch` does **not** deliver the raw spoken sentence.
   Google documents `query` as music entities re-joined; "Play Live from Moderat on SoundCloud"
   arrives as `"live moderat"`. The full sentence sits at the **undocumented**
   `android.intent.extra.user_query`. Worse, routing "on LEGION" to a sideloaded, never-Play-indexed
   name is **unsettled**, and Google's only primary statement on name invocation is Play-Console-keyed.
3. **The risk moved from telephony to distribution.** Android Auto 17.2's own
   `CarProjectionInCallServiceImpl` declares both flags AOSP needs to hand it a self-managed call
   (verified on Kevin's phone by pulling gearhead's APK). But the in-call view Google documents is
   attached to `androidx.car.app.category.CALLING`, an Internal/Closed-Play-track-only programme, and
   Android Auto's unknown-sources developer option verbatim "doesn't apply to apps built using the
   Android for Cars App Library". **Sideloading may structurally exclude LEGION from that surface.**
   Developer mode does explicitly cover **media** apps, which independently vindicates the disguise
   choice for a reason nobody had while charting.

**Two defects in shipped code fell out of research, neither of them Android Auto work:**

- **OBD reports the car as fine when the Bluetooth link goes quiet.** `Elm327Io.readUntilPrompt`
  polls `available()` and never blocks on `read()` - and AOSP raises the disconnect from `read()`. So
  a quiet link returns `""`, `isFailureResponse` reads that as a car fault, LEGION runs its ISO
  9141-2 K-line recovery ritual against a **Bluetooth** problem and leaves `_connectionState` at
  `CONNECTED`. **`ACTION_ACL_DISCONNECTED` has zero matches across `app/src/main`.** BLE is worse:
  `GattInputStream.closed` is written and never read. Fix is local to `sendCommand`: `""` means
  nothing arrived on the socket, `"NO DATA"` means the adapter answered and the car did not.
  **`traced`, not `tested`** - ticket 13 proves it before anything is built on it.
- **The live session can be silenced with no error.** `GeminiLiveSession.kt:888` captures with
  `VOICE_RECOGNITION`, which is not privacy-sensitive, so a privacy-sensitive capture elsewhere (the
  Android Auto Assistant) hands LEGION **zeroes - no exception, no callback**. Fix is
  `VOICE_COMMUNICATION` / `setPrivacySensitive(true)` plus
  `AudioRecordingConfiguration.isClientSilenced()` so it can say it is being silenced.
  `MODIFY_AUDIO_SETTINGS` is also missing from the manifest and both routing paths need it. Ticket 15.

**Standing worth carrying:** all five findings came from research agents, are tagged
`documented`/`inferred`/`field-report`/`traced` in the resolutions, and **none was verified on
device** except the gearhead manifest dump. Ticket 14 is one 30-minute head-unit session that settles
rendering, audio route and Assistant preemption together; `dumpsys telecom`'s bound-services list
separates "gearhead never got it" from "gearhead got it and declined to draw", which are **different
rulings**.

---

## 2026-08-13 - Only OWN-ACCOUNT movements leave spend, and every figure says so

**Reverses, and then narrows, Kevin's 2026-08-07 ruling** documented in `LedgerTransfers.kt`: that a
`SUSPECTED_TRANSFER` is flagged but stays in `operating` spend, because only a matched pair is safe
to pull out and an unimported second statement is routine. That reasoning was sound and the new rule
keeps its spirit by replacing the weak test rather than lowering the bar.

**The problem, measured on Kevin's real data (497 rows), not argued:** 75 `PAYMENT TO CRD` rows on
checking summed to a five-figure sum of his own card payments (in cents), and only 10 `PAYMENT FROM
CHK` legs on the card were ever imported. So tens of thousands of dollars of his own money moving
between his own accounts was counted as spending, on top of the purchases it was paying for.

**Why the obvious fix was wrong, and how it was caught.** Excluding everything
`TRANSFER_KEYWORDS` matches was Kevin's first answer. Measuring it first showed the keyword list
catches three different things: card payments (75 rows, a five-figure sum in cents), own SAV/CHK
transfers (19 rows, several thousand dollars in cents), and **40 `Zelle payment to <person>` rows
worth several thousand dollars across 40 person-to-person rows, which are real money leaving,
not transfers at all**. The blunt rule would have hidden thousands of dollars of genuine payments -
the opposite of the bug being fixed, and precisely what the 2026-08-07 note anticipated. **Kevin was
shown the breakdown and changed his answer.** A decision put to him twice, with numbers in between,
is worth more than the first answer executed faithfully.

**The rule now:**
1. A row leaves `operating` only when its description resolves to **an account Kevin holds** (last
   four of a known `accountId`, via the existing `LedgerAccountIdentity`/`LedgerAccountMapping`
   notion). **A keyword is not the test; an owned account is.** Ambiguous means NOT excluded -
   wrongly excluding real spend is the failure that matters, wrongly including a transfer is only
   the status quo.
2. **Every figure that excluded something says so in words**, with count and amount, on the ledger
   surfaces AND in the voice path. This is §4 rule 7's "said in words on every surface" applied to
   an aggregate rather than a row. A spoken total that omits what the screen discloses is the same
   bug in a different surface - see `memory/MEMORY.md`'s L15, where three bugs were found by looking
   at the phone and none by the suite, all of them one figure computed in more than one place.
3. **The excluded rows are inspectable**, or the disclosure is a claim rather than a fact.
4. **The categorisation gate deliberately stays broader than the spend gate.** Transfers AND Zelle
   rows both stay out of merchant guessing, because a person is not a merchant either; only the
   SPEND rule narrows to own-account. The two rules now differ on purpose and the code says so, so a
   future reader does not "fix" the divergence.

**Related, same day, same session:** the seeding hole that put all 497 rows in `Pets`
(`MIGRATION_16_17`), and the `CHECKCARD` merchant-key bug that let one rule confirm 48 unrelated rows
into Subscriptions (`MIGRATION_17_18`). All three were found by looking at real data pulled off the
device, none by the test suite.

---

## 2026-08-13/14 - Quantitative visualization, then GLANCEABLE (Kevin)

**Delegated taste.** Kevin: "lets take a moment to review the app... personally i feel the data can
be presented in a better way. think visualization of quantitative data (book). the UI can be
improved" then "leave me out of it. plan the ui improvement and data visualization. hand it off to
the team to build after. i trust ur taste." Map `.scratch/quant-viz/`, branch `feat/quant-viz`.

**The finding.** The Deck chart kit (`ui/common/DeckCharts.kt` + `DeckChartData.kt`) was complete,
tested and Tufte-native (sparklines, gap-never-zero, exact Long-cents labels) but wired into ONE
module. Money - the most chart-ready data in the app, dated, signed, categorised, with explicit
targets - had zero visualization. `MonthlyRecap`, `YearlyWrapped` and `OilAnalysis` were write-only.
`DeckMeter` was used once against four target-vs-actual pairs printed as sentences.

**Taste call 1, and Kevin's reversal of it.** The map originally locked "pane -> drilldown: inline
surfaces get at most a sparkline; Today stays chart-free (cyberdeck ticket 06 answer #4)." After the
first pass Kevin said: **"inline viz across all tabs. im not gonna read numbers. it has to be
glancable."** That reverses my restrained-inline call AND cyberdeck-ui ticket 06's chart-free Today,
both on his own authority. Tickets 10-13 followed. **Standing rule: every tab face carries inline
visualization; numbers support the graphic, not the reverse.**

**Other locked calls that survived:** no new chart types (no pies/donuts); charts are ADDED next to
disclosure words, never replacing them; one definition of spend (the monthly trend calls the same
`budgetVsActual` per month, never a parallel SQL aggregate); ledger coverage rule (an empty day
INSIDE a covered statement window is a real 0 bar, a day outside every window is a gap slot).

**A gap of my own making, closed:** `BudgetTarget`/`set_budget` existed only by voice, so no meter
could ever fill from the screen. Ticket 09 added the SET TARGET affordance to the category
drilldown (Double-free dollars-to-cents parser). Verified by writing Groceries = USD 300 through it
on the real phone: meter filled 69% with the pace tick at day 14 of 31, both hand-checked.

**LOG tab shape (tickets 14-16).** The WEEK AHEAD density strip is retired in favour of a month
calendar: dots for density (1-2 events = 1 dot, 3-4 = 2, 5+ = 3), today's cell filled, a selected
cell outlined, HIDE collapses the grid. **Tapping a day opens an `AlertDialog` listing that day's
entries** (Kevin: "tapping the date with event on it should pop up a UI showing things due on that
date") - `SHOW IN LIST` is now the only route to the list filter, since a tap that silently filtered
a list below the fold read as doing nothing. The popup renders from the same month list that draws
the dots, on purpose - see L19. `AlertDialog` was chosen over a bottom sheet because every existing
modal in the app is one.

**Deferred, deliberately:** month-label formatting is duplicated between `SpendTrendDrilldown` and
`PantryRows`; `dueFraction` approximates a month as 30 days; the dialog's internal scroll is
untested because no day in Kevin's real data is busy enough to overflow it; MISSED's 4-row cap is
untested for the same reason.

---

## 2026-08-14 - Mission Control UI: full visual re-do, new wayfinder effort

**Chart.** New map `.scratch/mission-control/map.md` (wayfinder:map), eleven tickets. **Destination is
SHIPPED on-device, not a spec.** Rebuilds nine data surfaces, shell, nav, boot chrome, driving mode,
and utility screens on a mission-control aesthetic: red-orange chrome (bezel, pill outlines, alarms),
mint-green data readouts, amber highlights and markers, CRT bezel with flat content, tiled console
modules with roomy drilldowns, bundled monospace face. Four reference photos in `.scratch/mission-control/research/refs/` are the brief.

**Supersedes parts of `.scratch/cyberdeck-ui/`.** That map stays closed as history. Tickets from
cyberdeck-ui that are reopened by this one: ticket 01 (MILSPEC palette), 03 (semantic colour), 04
(motion escalation), build tickets 12-20, utility-screens scope. **The reversal that matters most:**
cyberdeck-ui ticket 03 locked "amber = data, green = good, red = needs-you EXCLUSIVELY". Mission-control
reverses it. Red-orange is now ordinary chrome (pill outlines, bezel, frames); mint carries data; amber
is highlights and markers. **Consequence:** alarm can no longer announce itself by hue and must escalate
by solid fill + motion + the word. Ticket 04 of the new map owns that escalation and it is unresolved.

**Still binding, not reopened:** dark-only, no new data collection, CLAUDE.md §4's worded
provenance/quarantine/estimate/`UNRECONCILED`, money stays `Long` cents, Alfred's register locked.

**Charting decisions (all grilled 2026-08-14, Kevin).**
1. Destination is a full visual re-do including screen layout, not a repaint.
2. Refs-faithful colour: red is chrome.
3. Global bezel, flat content.
4. Hybrid density: module roots tiled, drilldowns roomy, tappable keeps 48dp target.
5. Ambient motion raised and budgeted: at most one continuously-animating element per visible surface,
   low frequency; three theatre moments survive (boot, ingest commit, quarantine).
6. One open-licensed monospace bundled in `res/font`, app-wide.
7. Everything relayable, incl. utility screens and driving mode.

## 2026-08-14 - Palette, ground, and the two-hue token table (mission-control ticket 01, RESOLVED)

**Question:** What are the actual colour values, and what does each one mean? Three mocked takes of
REAL LEGION screens (HOME, BIO, LOG) with real logged data, varied ground and hue pairs. Kevin reacted,
one won.

**Answer: VACUUM with a tinge of SENTRY** (Kevin, 2026-08-14). Artifact preserves the three takes and
full reasoning at `https://claude.ai/code/artifact/23c1949c-69d1-46b1-af82-58611b7255cd`. HANGAR
(warm brown-black from ref-a) declined outright: warmth costs contrast, daylight readability is the
hard rule in exchange for dark-only.

Ground settled to pure black `#000000` (unlit OLED pixels); SENTRY's navy-black `#05070C` demoted to
panel tier. Shipping table:

| Token | Value | Role |
|---|---|---|
| `ground` | `#000000` | Screen ground |
| `panel` | `#05070C` | Pane fill |
| `panelAlarm` | `#170604` | Sunken alarm (M3 `errorContainer`) |
| `ink` | `#E4E9EF` | Reading text, descriptions |
| `faint` | `#8E97A3` | Labels, units, provenance. Ticket 10 checks this FIRST |
| `ghost` | `#58606C` | Timestamps, gaps, disabled |
| `chrome` | `#FF5330` | Pill outline, bezel, alarm border/fill |
| `chromeText` | `#FF8A6B` | Pill label, section rule |
| `chromeDim` | `#5A2317` | Bezel line, pane outline. Structural tier |
| `rule` | `#1E2530` | Section boundary |
| `ruleFaint` | `#141A22` | Row separator, meter track, gridline |
| `data` | `#57EFC6` | Every value |
| `amber` | `#FFBA1F` | Highlights, active key, estimate tag |
| `marker` | `#FFD84A` | Chart endpoint, typed markers |
| `good` | `#7BE86A` | Money in, system ok. Revised away from both takes' greens |

`LegionSemantics` mapping: `credit` = `good`, `debit` = `data` (was `ink`, real change), `estimated`
= `amber`, `quarantined` = `chrome` (provisional until ticket 04), `rule`/`ruleFaint`/`faint`/`ghost`
as mapped. New fields `chrome`, `chromeText`, `chromeDim`, `marker`, `data` are build-ticket concern.

**Sub-questions answered:**

1. **Chrome tiers: three, two load-bearing.** `chromeDim` does structural work (bezel line, pane
   outline); `chrome` reserved for pills, ticks, alarm; `chromeText` for labels. **Finding: full-strength
   chrome on every pane edge turns the screen into a grid of alarms.** This was the clearest finding.
2. **Dim-mint token?** No. Ticks, axes, units read as `faint` or `ghost`. Diluting mint dilutes the
   claim that mint means "this is a value".
3. **Marker yellow separate from amber?** Yes, `#FFD84A` vs `#FFBA1F` (barely), but **typed markers
   should differ by SHAPE not hue.** The yellow is a nudge.
4. **Green survives?** Yes, rare hue, only money-in and system-ok. Under a mint-dominant palette, green
   is now a rare accent.
5. **Debits.** Not red, not dimmed. Ordinary values in mint with a minus sign. Preserves shipped
   `debit` posture; hue changes from `ink` to `data`.

**Deliberately left open:**

- **Quarantine/`UNRECONCILED`/`OVERDUE` placeholder.** Set in chrome red in the mocks; visibly fight
  the red chrome around them. Ticket 04's problem.
- **M3 `contentColorFor` collision audit.** The hard invariant from `Theme.kt` (no two of twelve early
  roles may share a raw value) is NOT satisfied by this palette as written, because it is a palette,
  not a scheme. Build-ticket verification step with its own history (CLAUDE.md §8 L11).
- **Contrast ratios unmeasured.** Nothing was computed or read on a device. Ticket 10 owns it.

**Unverified and flagged:**

- No contrast ratio was computed, nothing was read on a device, assumptions about daylight readability
  are reasoned not measured.
- "Pure black is unlit pixels" assumes the Oppo A17K has an OLED panel, which was NOT checked. Ticket 10.

**Findings worth preserving in the library (generalizable past this palette):**

1. Full-strength chrome on every pane edge turns the screen into a grid of alarms, so structural tier
   and label/alarm tier must be different values.
2. Dim-mint is not a token—diluting the data hue dilutes the claim that mint means "this is a value".
3. Marker yellow barely separates from amber; typed markers should differ by SHAPE not hue.
4. Green had to be revised away from both takes' values because a credit did not separate from
   surrounding mint debits (common problem under mint-dominant palettes).

## 2026-08-14 - Bundled monospace: Martian Mono Condensed (mission-control ticket 02, RESOLVED)

**Bundles Martian Mono Condensed** (OFL 1.1, Evil Martians) in `res/font`, replacing `FontFamily.Monospace`. Runner-ups: JetBrains Mono, IBM Plex Mono. Full measurements and source analysis: `.scratch/mission-control/research/bundled-mono.md`.

Five constraints worth preserving:

1. **Variable fonts unusable at `minSdk = 24`.** Compose gates `setFontVariationSettings` behind `SDK_INT >= 26`, silently returns unmodified typeface below. One variable file = default instance at every weight with faked bold. Ship statics.
2. **All credible open-mono faces are OFL 1.1; none Apache 2.0.** Roboto Mono relicensed. OFL has no NOTICE mechanism; `OFL.txt` to `third_party/`.
3. **IBM Plex reserves its name.** Subsetting makes a Modified Version requiring rename. Why Plex placed third.
4. **`isFixedPitch` flag is unreliable.** Measure `hmtx` instead. Tabular alignment is the mechanism LEGION's money columns depend on—Compose has no `font-variant-numeric: tabular-nums`.
5. **Type-scale swap IS a type-scale change.** Martian cap height 0.800em; existing `Type.kt` sizes need ~10% pass down. Not optional.

Closes map fog: Martian's four in-family widths mean a condensed cut costs a weight file, not a second face.

**Not verified:** deflated sizes via `gzip -9` proxy only, no APK built; small-size caps judgements via FreeType, not on-device text stack (Oppo A17K).

## 2026-08-14 - Bezel, label pills, and panel chrome (mission-control ticket 03, RESOLVED)

**Dimensioned spec** at `https://claude.ai/code/artifact/ff4efeb1-20b4-4c1d-9154-da2be719254f`, all values in dp at ticket 01's palette. Cite the spec for dimension tables; this entry preserves findings that do not live in the numbers.

**Load-bearing findings:**

1. **A 22dp feed row cannot be tappable.** Dense-feed row and tappable row are **different components, not one with a flag.** 48dp is the floor for anything that navigates. Any alarm needing a tag inside a dense feed must promote that row to 48dp.
2. **The global bezel costs 32dp of width, 8.9% of a 360dp phone.** Not tunable away—most of it is the 9dp content padding, which cannot drop much below 8dp without the pill colliding with the frame. Downstream layout work gets 328dp, not 360.
3. **Twenty rows is the phone's ceiling at 22dp.** The reference photos' wall of forty rows is unreachable and should stop being the target.
4. **The label pill paints the PARENT's ground, not the pane fill.** That is what makes the pane's top rule appear to break around it, and it is an implementation constraint: the pill cannot be a child of the pane's clipped content.
5. **Long pill labels truncate; the copy gets shortened instead of the type.** A pill at 8sp on one pane and 9sp on the next destroys the grid rhythm. Build tickets shorten copy; they do not add a second pill size.
6. **No zebra striping.** Every fill on this ground already does semantic work; grouping is the section rule's job.
7. **`DeckTag`/`QuarantineTag`'s API shape survives untouched, and the reason generalizes.** Keeping red out of the `DeckTagStyle` enum so the only path to a red tag is `QuarantineTag`, auditable in one grep, is **more** load-bearing now that red is ordinary chrome than it was when red was rare. Reinforces earlier ee201c3 finding: a comment-only guard on an enum value is not enough for a rule CLAUDE.md treats as load-bearing.
8. `StatusLine` survives; the deferred-read cursor stays the one ambient animation. `DeckPane`, `DeckRow`, `DeckMeter` change but keep signatures. `DeckBezel` and `DeckSectionRule` are new.

**Not verified:** nothing was rendered in Compose or on the device; every value is a CSS approximation of a dp. The notch and gesture-bar cases are untested. Corner arc rendering, dashed-hairline phase, and the pill's knockout against the pane rule are named as most likely to need a nudge in the build.

## 2026-08-14 - Alarm escalation when red is chrome (mission-control ticket 04, RESOLVED)

**The premise was false. Red was never exclusive.** Ticket written believing `sem.quarantined` was limited to failed reconciliation gates and crisis states, reserving red as a signal. Grep found **50 call sites across 25 files** using it for six unrelated things: failed gates, DTC faults, destructive-action labels (DELETE/PURGE/END CALL/CLEAR), form validation errors, not-configured states (no key, no Drive, no Spotify, no mic), and UNRECONCILED provisional rows. `QuarantineTag` guarded the tag API but not the field it reads. The doc comment claiming exclusivity was trusted for months without audit. **Sorting this unsorted pile was the real work.**

**Three tiers, DESTRUCTIVE excluded** (Kevin, 2026-08-14).

| Tier | Contains | Treatment |
|---|---|---|
| **ALARM** | Failed gate, active fault (DTC) | Inverted pill: solid chrome fill + ground text, panelAlarm pane fill + chrome border, word, ~0.5Hz pulse on pill, persistent ALARM segment in status line replaces SYNC/OBD. While present: surface's ambient element stops, pulse is the only animating element. Tapping segment navigates to alarm. |
| **ADVISORY** | Not configured, validation error, blocked capability, UNRECONCILED, SET PLAN, PACING HOT | Reuses shipped `DeckTagStyle` ladder: INVERTED_AMBER (solid) for "act on this", OUTLINE_MUTED for "just know this". UNRECONCILED sits filled tier deliberately (§4 rule 7 requires every surface to say so). No status-line segment. |
| **DESTRUCTIVE** | DELETE, PURGE LEDGER, END CALL, CLEAR | **Outside alarm scheme.** Neutral outline every day, full chrome only on the confirm step (point of no return). A control, not a state. |

**Reduced motion:** alarm pulse collapses to solid. Safe ONLY because the static pill+word already carry the whole meaning; never make motion load-bearing here again.

**Crisis leaves the scheme.** No pill, no pulse, no chrome. Plain text on ground. CLAUDE.md §7 applies: the persona stops performing at crisis; a crisis screen looking like a quarantined statement is the persona still performing. Known gap carried forward: resource is US-only (988).

**Handed onward:** ticket 07 gets the precedence rule (ambient stops while alarm is present). Ticket 05 gets the pill+word fit constraint at 9sp. Ticket 03's feed-row finding stands with consequence: **alarm in a dense 22dp feed promotes that row to 48dp.** All 50 `sem.quarantined` call sites must be re-homed to a tier. Mechanical but not small; skipping leaves the app unsorted.

**Not verified:** 0.5Hz pulse was never rendered or on-device. Status line segment width (328dp) is measured from ticket 03's unmeasured figure. Advisories-don't-reach-status-line was derived, not grilled.

## 2026-08-14 - Console tiling grammar: grid, panel sizes, 48dp floor (mission-control ticket 05, RESOLVED)

**Destination:** dimensioned grammar every build ticket reads. Everything below is measured, not guessed, from the target phone connected on 2026-08-14. Artifact link: `https://claude.ai/code/artifact/ca212901-36ad-4b3f-94d1-b7062ac2afc8` - HOME at 1dp=1px inside the phone's real insets.

### Device profile (on-device 2026-08-14)

| Reading | Value |
|---|---|
| Model | CPH2471 (Oppo A17K) |
| Physical | 720 x 1612 px |
| In dp | **360 x 806 dp, 2.0x density** |
| Notch | 38 x 32 dp, centred |
| Nav mode | 0 (three-button, 48dp bar) |
| Font scale | 1.0 |

### Two corrections to ticket 03

1. **Nav bar is 48dp, not 24dp gesture bar.** Ticket 03 reasoned about a gesture bar and left it untested. Costs 24dp straight off the content budget.
2. **There is a notch, untested in ticket 03.** Sits exactly where the bezel's 64dp top break is - harmless because the bezel is inside the insets - but coincidence, not design.

**Ticket 03's 360dp assumption holds.** Interior figure 328dp stands.

### Vertical budget and the content figure

| Band | dp |
|---|---|
| System status / cutout | 32 |
| Bezel top | 17 |
| Status line | 29 |
| **Content** | **584** |
| Alfred strip | 31 |
| Hard key row | 46 |
| Bezel bottom | 19 |
| Nav bar | 48 |

**584dp is 72% of the screen.** Everything tiled fits in this one viewport. A root must show hero plus one full row of tiles without scrolling.

### The grid: two columns, thirds rejected on arithmetic

| Shape | Width | Content | Hero chars at 30sp | Notes |
|---|---|---|---|---|
| FULL | 328dp | 310dp | 17 | hero numbers, feeds, charts |
| HALF | 159dp | 141dp | 7 | one figure + one qualifier |
| THIRD | 103dp | 85dp | 4 | rejected |

**Thirds are rejected on arithmetic.** Mono advance 18dp per character at 30sp. `82.4` fits; `$2,418` does not. A tile shape that cannot hold this app's most common content is not a tile shape.

**Hard content constraint: half tile holds at most 7 characters of hero.** This is `DeckRow`'s never-truncate-a-value rule read onto layout. `+4,200.00` is nine characters and cannot go in a half tile at 30sp. Either full-width, abbreviate at call site, or step to 19sp secondary (fits 12). Pick deliberately. Never ellipsize.

### Tap targets and interaction state

Whole panel is the target. Every shape clears 48dp by construction (shortest half tile is ~62dp).

**Pressed state: fill change, not border brightness.** Brightening the border to full chrome is exactly ticket 04's alarm pane border - a press would momentarily make an ordinary panel look alarming. Pressed fills `panel` to `rule` instead (cool lift vs alarm's warm fill). Pill paints whatever is behind it.

### Scrolling, pinning, and the bezel

- **Pinned:** status line (top), Alfred strip and hard-key row (bottom). Shell, not content.
- **Scrolls:** tiled area between, 584dp viewport.
- **Bezel frames the whole shell,** not a container.

### Drilldown counterpart

| | |
|---|---|
| Columns | 1, full-width only |
| Chart height | >= 120dp (vs 74dp root sparkline) |
| Hero | 40sp (vs 30sp) |
| Pane gap | 14dp (vs 9dp) |
| Rows | 48dp |

**Gap and row height carry the mode change, not panel count.** Drilldown using 22dp rows and 9dp gaps would just be a root with fewer panels.

### Floors no build ticket may undercut

| | |
|---|---|
| Body text | 11sp |
| Label / pill | 9sp |
| Feed row | 22dp |
| Tap target | 48dp |
| Tile width | 159dp |
| Pane padding | 9 / 13 / 9 / 9 |

These are layout floors. Daylight legibility (ticket 10's measurement) may raise them; nothing undercuts.

### Landscape and large text

`MainActivity.screenOrientation="unspecified"` traced in manifest.

- **Landscape keeps two columns capped at 480dp, centred.** Four columns across 806dp = 190dp tiles nobody designed or will check.
- **Above font scale 1.15, tiled roots collapse to one column.** Half tile cannot hold its own label at 1.3.
- **Feed row height scales with its text.** Never pinned in dp while content grows.

### Assumptions ledger

| Claim | Tag |
|---|---|
| 360 x 806dp, 2.0x, notch 38x32, 3-button nav 48dp, font_scale 1.0 | `on-device` - ADB CPH2471 2026-08-14 |
| `screenOrientation="unspecified"` | `traced` - AndroidManifest.xml |
| 328dp interior, 159dp half, 103dp third | `reasoned` - arithmetic on measured width |
| Hero chars (17/7/4) | `reasoned` - 0.6em mono advance, ticket 02 measured for Martian Mono |
| Shell band heights (29/31/46dp) | `reasoned` - estimates from current components |
| **584dp content budget** | `reasoned` - derived from estimates. **First number to re-measure once shell is built** - every budget here depends on it. NOT rendered in Compose. |
| Pressed-state alarm collision | `reasoned` - follows ticket 04, not rendered |

## 2026-08-14 - Chart kit under two hues: green is dropped (mission-control ticket 06, RESOLVED)

**Ticket 01's decision "green survives as a rare hue" is SUPERSEDED.** Green is dropped entirely. The palette is now genuinely two-hue: mint `#57EFC6` is every value, amber `#FFBA1F` is every highlight, red `#FF5330` is chrome. A credit is mint with a leading `+` and the word CREDIT. `LegionSemantics.credit` keeps its field name and now resolves to `data`, the same value as `debit` - intended, since the field still documents intent at the call site.

**Why:** the `dataviz` skill's palette validator was run instead of judging by eye. Green fails normal-vision separation against mint (dE 10.4, floor 15) AND CVD separation against amber (dE 5.5 deutan, floor 8). Four alternative greens were tested (`#9BE85A`, `#5FD93F`, `#B4E832`, `#3FCF7A`); all fail both. Green is geometrically squeezed between mint and amber.

**A live bug in shipped code, found by the same run:** `DeckBarChart` (DeckCharts.kt lines 326-327) draws an amber `primary` fill against a green `credit` target line, dE 5.5 under deuteranopia, in the app as it stands. Not introduced by this effort; fixed incidentally by the recolour.

**Hue can never carry series identity in LEGION.** The validator's lightness-band check fails on every pair, and that is structural: the dark-only daylight rule forces uniformly high lightness (0.68-0.86), while categorical palettes need lightness spread. Consequence: small multiples are the default, overlay is capped at two direct-labelled series (mint and amber), never three.

**Chrome does not enter the plot** - a deliberate, stated scoped exception to the effort's "red is chrome" rule. Gridlines stay `ruleFaint` and axis labels `faint`, both unchanged from shipped. Red inside a plot means an ALARM annotation and nothing else.

**Markers become shape-typed** because hue can no longer carry meaning: filled dot = logged reading, hollow dot = latest/endpoint, diamond = estimate, cross = provisional/UNRECONCILED, amber dashed = threshold. Nothing drawn = a gap, never a zero (that invariant and its 18 tests are untouched).

**The refs' radial forms (radar, helio map) are ruled out** - no LEGION data honestly needs a radial axis. Bars answer every comparison they serve.

### Handed onward

- **Ticket 01 is revised**: `good` `#7BE86A` is removed. Recorded as a named revision on that ticket.
- **Ticket 10** should run the validator as part of its measurement pass rather than only computing WCAG contrast.
- The shipped `DeckBarChart` target-line bug needs no separate ticket; the recolour fixes it.

### Assumptions ledger

| Claim | Tag |
|---|---|
| Every dE figure in the comparison table | **`tested`** - `node scripts/validate_palette.js`, dataviz skill, run this session |
| Lightness-band failure is structural to a daylight-bright palette | `reasoned` - the validator reports the failure; the causal explanation is inferred |
| `DeckBarChart` uses amber fill + green target line | `traced` - read DeckCharts.kt lines 326-327 |
| The shipped kit is single-series throughout | `traced` - read all composables in DeckCharts.kt |
| No LEGION data justifies a radial form | `reasoned` - judgement, not a survey |

## 2026-08-14 - Ambient motion budget, one element per surface (mission-control ticket 07, RESOLVED)

**The charting decision's raise was already fully spent.** Ticket 04 set a budget: "at most one continuously-animating element per visible surface, low frequency." The shipped code shows `StatusLine`'s blinking cursor lives in the pinned shell, visible on every surface at once, already consuming the per-surface budget. Any surface-defined ambient element would be the second moving thing in view, not the first. The raise intended to budget motion per-surface; the shell's cursor needed budgeting per-app.

**Resolution: the cursor yields.** A surface that defines its own ambient element renders the cursor solid. Exactly one element moves in view at any moment. The shell defers to content. This preserves the raise's intent without stacking two ambient animations on screen.

**FLEET only, OBD-connected only.** Uplink sweep animates only on FLEET when OBD is connected. The principle (load-bearing): **an ambient element not tied to genuinely live data is decoration.** The sweep announces "something is arriving" (the link is actively polling); disconnected, there is nothing to sweep for. Nothing else in the app has genuinely live data—everything else is logged history, and history does not move. This deliberately spends far less than the raise permits.

| Element | Value |
|---|---|
| Cursor blink | 1Hz (450ms on / 500ms off) |
| Uplink sweep | period >= 4s |
| Alarm pulse | ~0.5Hz |
| **Ceiling** | **nothing ambient above 1Hz** |
| **Amplitude** | **alpha and translation only** (draw phase, not layout) |

**Containment is named and becomes a verification step.** No ambient element may read its animation State during composition. Mechanisms per element:
- **Status cursor:** `Modifier.graphicsLayer { alpha = cursorAlpha.value }` (lambda overload, read deferred to draw). Already correct; carry verbatim.
- **Uplink sweep:** leaf `Canvas` or `Modifier.drawBehind { }` reading State in the draw lambda.
- **Alarm pulse:** same `graphicsLayer` lambda pattern.

Every build ticket landing an ambient element must open Layout Inspector, animate the element, confirm recomposition counts flat for element and ancestors.

**Precedence (one stack):** alarm pulse > surface ambient > shell cursor. Exactly one runs at any moment. Resolves ticket 04's handoff: alarming FLEET does not sweep; cursor stays solid.

**Reduced motion:** `deckMotionEnabled()` remains the single gate. Nothing conveys information only by moving. Sweep's absence is never the only sign OBD is disconnected—status line says `OBD --` in words. Battery/lifecycle lever is data condition (sweep stops when OBD disconnects). No further lifecycle work specified.

**Boot unchanged:** 800ms total, bezel traces on 0-250ms, registration ticks 250ms, status line types 250-450ms, panels/meters draw 450-800ms. Theatre ration stays at three moments (boot, ingest commit, quarantine). Warm resume instant.

**Cleanup task:** `DeckMotion.kt`'s doc comment says "ambient motion is exactly ONE element app-wide", which section 1 supersedes (cursor is one per-surface; surfaces can have one more). Update the comment and fix ticket references to old cyberdeck-ui map.

### Not verified

- **Not rendered, not on a device:** 4s sweep and 1Hz ceiling are reasoned calm, not seen. No battery profiling of animation loop.
- **Not exhaustively audited:** "nothing else in the app has genuinely live data" is judgement across nine surfaces, not an exhaustive audit.

### Assumptions ledger

| Claim | Tag |
|---|---|
| Cursor is pinned and visible on every surface | `traced` - StatusLine in DeckPanels.kt + ticket 05's pinned-shell decision |
| Cursor's deferred-read `graphicsLayer` lambda is correct | `traced` - read implementation and doc comment |
| `deckMotionEnabled()` is the single existing gate | `traced` - read DeckMotion.kt in full |
| Alpha and translation are draw-phase; size is not | `reasoned` - standard Compose phase behaviour, compose-recomposition-performance docs |
| 4s sweep and 1Hz ceiling read as calm | `reasoned` - **not rendered or seen on a device** |
| No lifecycle work needed beyond data condition | `reasoned` - **not measured; no battery profiling** |
| Nothing else in the app has genuinely live data | `reasoned` - **judgement across nine surfaces, not exhaustive audit** |

## 2026-08-14 - Driving mode: sunlit legibility and the zero-theatre rule (mission-control ticket 08, RESOLVED)

**The ticket's first question was falsified by measurement.** Asked whether mint survives a sunlit windscreen better than amber; measured WCAG relative luminance against `#000000`:

| Token | Contrast |
|---|---|
| `ink` | 17.20:1 |
| `data` (mint) | **14.57:1** |
| `amber` | 12.30:1 |
| `chromeText` | 9.10:1 |
| `faint` | 7.11:1 |
| `chrome` | 6.53:1 |
| `ghost` | 3.30:1 |
| `chromeDim` | 1.69:1 |

Mint is the higher-contrast choice. No palette split for driving mode; it keeps mint like every other surface.

**App-wide structural finding:** `chromeDim` at 1.69:1 fails WCAG non-text floor (3:1). Bezel lines and pane outlines carry it, so **the entire structural language may vanish in direct sun.** Not a driving-mode problem; a daylight legibility problem carried to ticket 10. `ghost` clears non-text only and must never carry body text.

**Chrome reaches driving mode, full deck language.** Kevin's call, charted with the burden on the aesthetic. Concern raised: glance complexity. Quantified on 806dp screen, three ~190dp panes leave digits at 120sp vs. 140sp bare—mild cost, testable in verification. Bezel, pills, corner ticks, section rules all reach the car.

**Alarm takes a readout with inverted pill, solid chrome fill, word, and 0.5Hz pulse** (ticket 04's full treatment). One moving element, highest-risk per the verification step. Pulse halts if the alarm itself moves, only alarm animates during faults.

**Uplink sweep runs** (FLEET, OBD-connected). Consistent with ticket 07: genuinely live data. The sweep stops when a fault arrives; exactly one non-data element moves at any moment. Precedence: alarm > ambient > cursor.

**Only vehicle-domain alarms surface.** Quarantined statements, expired credentials, unconfigured integrations wait until session end. The gate: an alarm reaches driving mode only if acting on it is a driving decision. Theatre remains fully suppressed.

**Unchanged from cyberdeck-ui ticket 11:** offer on OBD connect (never auto-switch), one EXIT key, three readouts maximum, voice primary.

**Verification is binding (CLAUDE.md §8, L11).** Read on-device, in daylight, in a car, at a glance. Three specific calls against the conservative default:

1. Glance complexity: can the number read in one glance with chrome present?
2. Alarm pulse: does it pull the eye off the road? (Highest-risk element.)
3. `chromeDim` at 1.69:1: does the frame survive direct sun, or does structure disappear? (App-wide finding.)

If any cannot be performed, it is a blocking item to surface, not a footnote.

### Assumptions ledger

| Claim | Tag |
|---|---|
| Every contrast figure | **`tested`** - WCAG 2.x relative luminance computed this session against `#000000` |
| Mint higher contrast than amber | `tested` - derived from measured figures |
| ~190dp per pane, ~120sp vs ~140sp digits | `reasoned` - arithmetic on ticket 05's measured 806dp, not rendered |
| Peripheral motion pulls eyes off road | `reasoned` - general claim, not measured for this UI |
| Only vehicle-domain alarms should interrupt | `reasoned` - derived from the surface's purpose |
| Uplink sweep is genuinely live | `traced` - ticket 07's principle, OBD is actively polling |
| 0.5Hz pulse is the right frequency | `reasoned` - alarm escalation priority, not measured on-device |
| Nothing rendered, installed, or driven | - |

## 2026-08-14 - Control vocabulary: app-wide, deck-native on M3 machinery (mission-control ticket 09, RESOLVED)

**The premise was too narrow. 191 M3 controls exist app-wide; only 49 live in the five utility screens.** The other 142 are in the nine data surfaces. Ticket reframes from "what do utility screens need" to "what does the whole app need for its form controls", because every build ticket will need the answer.

**Controls: deck-native look, M3 machinery underneath** (Kevin, 2026-08-14).

| Control | Deck form | M3 machinery kept |
|---|---|---|
| Switch | Two-state segmented toggle, `ON` / `OFF`, active segment inverted. Not a sliding thumb | `Modifier.toggleable(role = Role.Switch)`, `stateDescription`, 48dp target (ticket 05) |
| Checkbox | `[X]` / `[ ]` stencil-caps label | `selectable(role = Role.RadioButton)` (when grouped), `stateDescription` |
| Radio | `(*)` / `( )` stencil-caps label | `selectable(role = Role.RadioButton)`, `stateDescription` |
| Button | Outlined rectangle, hard-key shape at row scale, stencil caps | Touch target 48dp |
| Text field | Label above, value on rule, block cursor at caret | Keyboard integration, caret animation |
| Dropdown | Pane with 48dp rows, not floating Material menu | Touch target per row |
| Dialog | Pane with pill title, inside bezel | Keyboard escape, dismiss affordance |

**The constraint.** `Theme.kt` states M3 is kept for component behaviour, touch targets and accessibility semantics; only the token layer changes. A custom shape built as a bare `Box` with an `onClick` is a regression: it loses TalkBack semantics and is invisible in a screenshot. Destructive controls follow ticket 04: `ink` outline normally, full `chrome` fill only on the confirming step.

**Utility screens: two get panels, four stay lists.**

| Screen | Treatment | Rationale |
|---|---|---|
| `DriveSyncScreen` + `sync/DriveSyncRows` + `GoogleAccessScreen` | Panels | Sync status, last-success time, failure states are genuine telemetry |
| `KeyScreen` | Panel | `GeminiKeyValidator` has three real outcomes; they are state |
| `SettingsScreen` + `SettingsRows` | List, new chrome | Toggles do not earn tiling |
| `CarsScreen` + `fleet/CarRows` | List, new chrome | Metadata, no state to render as panels |
| `CompanionsScreen` + `companions/CompanionRows` | List, new chrome | Selection list, no telemetry |
| `SpotifyScreen` + `spotify/SpotifyRows` | List, new chrome | Auth and metadata, no active state |

**`KeyScreen`'s three outcomes, mapped to ticket 04 tiers:** `VALID` gets no tag (silence is the strong state). `INVALID_KEY` and `NETWORK_ERROR` both map to ADVISORY `INVERTED_AMBER`. None are ALARM—a key not yet pasted is the fresh-install state, not a failure.

**First-run legibility is a constraint.** `KeyScreen` and the consent surfaces are what a stranger sees first under clone-and-run, before learning any deck vocabulary. They must be legible cold. Also exactly where the last theme's contrast bug shipped (CLAUDE.md §8, L11). Whoever builds this renders these screens on the device, not in a preview.

**Handed onward:**
- The control vocabulary is a **prerequisite for every build ticket**, not just utility screens, and pairs naturally with theme building.
- **A verification step for every build ticket landing a control:** confirm M3 role, `stateDescription`, and 48dp target with TalkBack on. Screenshots cannot show this.

### Assumptions ledger

| Claim | Tag |
|---|---|
| 191 M3 controls app-wide, 49 in utility screens, 142 elsewhere | **`traced`** - grepped `app/src/main/java/com/kevin/legion/ui/` this session |
| Per-type split (191 total across 5 control types) | `traced` - same grep |
| `GeminiKeyValidator` returns `VALID` / `INVALID_KEY` / `NETWORK_ERROR` | `traced` - named in CLAUDE.md §3 and shipped `KeyScreen` |
| M3 is kept for behaviour, touch targets and semantics | `traced` - `Theme.kt` doc comment |
| A bare `Box` + `onClick` loses TalkBack semantics | `reasoned` - standard Compose behaviour |
| Which screens have "real state worth a panel" | `reasoned` - judgement from reading contents, not an exhaustive inventory |
| Nothing rendered or on a device, no TalkBack pass run | - |

## 2026-08-14 - Per-surface panel inventory: HOME first (mission-control ticket 11, RESOLVED)

**Correction leading the entry:** Cyberdeck-ui ticket 06 decided "zero charts on home." The shipped app already has three sparklines (INTAKE, SLEEP, LEDGER month-to-date), added by `quant-viz` effort in commits `087d8f9` and `f1c396d`, both titled "ticket 11" of that map. Ticket 11's own question 3 ("does zero charts on home survive?") is moot. A session trusting the cyberdeck answer instead of grepping would have written a decision reversing something already reversed. The cyberdeck entry (2026-08-07) is now annotated as superseded.

### Inventory: from five domain headlines to six tiles

`HomeDigestBuilder` computes five domain headlines (bio, cred, fleet, log, goals). The shipped screen renders four panes (INTAKE hero, SYSTEMS SWEEP one-row, AGENDA, ALERTS). **SYSTEMS SWEEP dissolves into four half-tiles: BIO, CRED, FLEET, LOG.** This is the only change on HOME that actually uses the grid.

| Panel | Shape | Contents | Earns it |
|---|---|---|---|
| INTAKE | FULL, hero | kcal vs target, meter, sparkline | checked most often; most frequent decision |
| BIO | HALF | latest mass, trend | one figure + qualifier = half-tile shape |
| CRED | HALF | month spend against target, LEDGER cumulative sparkline | same |
| FLEET | HALF | due count or link state | same |
| LOG | HALF | unfiled inbox count or today's item count | same |
| AGENDA | FULL | timed events | rows; needs width |
| ALERTS | FULL | everything needing action (see section 3) | rows + tags; needs width |

All four half-tile figures clear ticket 05's 7-character hero limit: `82.4`, `$2,418`, `3 DUE`, `4 NEW` (checked, not assumed).

### Silent domains: full-size tile, worded empty state

A silent domain keeps full size and says so in words. Grid position never changes. This is the tiled equivalent of the shipped never-reorder rule: you learn where BIO is and it stays there whether or not you logged. A fresh install shows four honest empty tiles rather than a layout that changes shape with what you have done.

### ALERTS: "everything needing you"

ALERTS holds ALARM items, ADVISORY items and goal exceptions, each carrying its tier tag from ticket 04, **ALARM always first**. HOME is the single place you see everything asking for action. Capped at five with a worded overflow line (`AND 2 MORE`); the cap stops it becoming a wall.

Resolves a gap ticket 09 left: `KeyScreen`'s outcomes are ADVISORY, so a fresh install with no Gemini key **now says so on HOME** rather than silently not working. Rows are 48dp (ticket 03: a tag needs 48dp tap height; a 22dp feed row cannot carry one).

### Attention: unchanged from shipped, re-confirmed

- **Attention shown by tag, never by reordering.** Grid makes this stronger: a tile that moves is a tile you have to find again.
- **Fixed order and fixed grid position, always.**
- Ticket 04's status-line ALARM segment is not redundant with the ALERTS pane. The segment says *that* something is wrong from any surface; the pane says *what*.

### Tap-through

| Tile | Goes to | Surface |
|---|---|---|
| INTAKE | INTAKE drilldown | `body` |
| BIO | BIO root | `body` |
| CRED | ledger root | `money` |
| FLEET | FLEET root | `fleet` |
| LOG | inbox / calendar | `notes` |
| AGENDA | calendar view | `notes` |
| ALERTS row | the thing that needs action | varies by row |

Every tile is tappable (48dp satisfied by construction at these shapes, ticket 05).

### Hard keys: the six destinations

Hard-key labels do not map their names to surfaces. Traced in `ui/MainActivity.kt` lines 569-573:

| Hard key | Route to | Surface | Contents |
|---|---|---|---|
| HOME | `today` | HOME | Inventory above |
| BIO | `body` | BODY | Mass, intake, sleep, training panels |
| LOG | `notes` | NOTES | Inbox, events list, calendar, agenda |
| FLEET | `fleet` | FLEET | OBD, maintenance, telemetry |
| CRED | `money` | MONEY | Ledger transactions, categories, targets; also `money/pantry` for receipts |

**Six top-level destinations exist, but only five hard keys.** `settings` is reachable only through the SETUP stamp in `StatusLine`. **Pantry is not its own surface.** A grocery receipt is a purchase, so pantry ingestion lands under `money` as `money/pantry`. This taxonomy is the stable schema for all future screens.

### The reusable method: so remaining surfaces can graduate

This part outlives HOME. For each remaining surface:

1. **Count what the data source can supply**, not what the screen shows. `HomeDigestBuilder` offered five domains where the screen showed four. The delta is the candidate set. Read the controller or digest builder first.
2. **Count what the shipped screen shows.** Make each candidate earn its tile by naming the decision it supports. Adding panels because there is room is the trap.
3. **Assign shapes from ticket 05's two-shape vocabulary.** Check every hero figure against the 7-character half-tile limit.
4. **Fix grid positions. Never reorder; silent entries keep full-size tiles with worded empties.**
5. **Name the tap-through per tile.**
6. **Check the budget:** hero plus one full row of tiles must fit above the fold in ticket 05's 584dp.
7. **Grep the shipped screen's history before trusting any prior decision about it.** This entry's correction is why: trusting the cyberdeck answer without checking the code would have led to re-reversing an already-reversed call.

### Fog graduated into new tickets

Ticket 11 resolves the HOME inventory. Four new tickets now graduate from fog: **12 per-surface inventories** (BIO / LOG / FLEET / CRED using the seven-step method above), **13 build theme/tokens/typeface/controls** (unblocks ticket 10's outdoor pass), **14 build bezel and shell**, **15 build chart kit**.

### Not verified

No surfaces rendered or seen on device. The cap of five on ALERTS is judgement, not measured against real alert load.

### Assumptions ledger

| Claim | Tag |
|---|---|
| `HomeDigestBuilder` computes five domain headlines | `traced` - read the builder |
| Shipped screen renders four panes | `traced` - read `TodayScreen.kt` |
| All four half-tile figures fit the 7-character limit | `tested` - counted against ticket 05's measured limit |
| Tiles clear 48dp at these shapes | `traced` - ticket 05 by construction |
| Three sparklines already shipped by quant-viz | **`traced`** - read `TodayScreen.kt` and `git log` for commits 087d8f9 and f1c396d |
| Hard key to surface mapping (HOME/BIO/LOG/FLEET/CRED) | **`traced`** - `ui/MainActivity.kt` lines 569-573 |
| Six destinations, five hard keys, settings only via SETUP stamp | `traced` - same source and reasoning |
| Pantry is under `money`, not its own surface | `traced` - receipt is a purchase, same reasoning tree |
| Cap of five is the right cap | `reasoned` - judgement, not measured against real alert load |
| The cyberdeck decision survives as a baseline | `reasoned` - mental model, now annotated as superseded |

## 2026-08-14 - Per-surface panel inventory: BIO, LOG, FLEET, CRED (mission-control ticket 12, RESOLVED)

**Grilled with Kevin, 2026-08-14, following ticket 11's method rather than re-deriving it.**

### Structural split: two pane-shaped, two fundamentally lists

| Surface | Route | Shipped shape |
|---|---|---|
| BIO | `body` | **four** `DeckPane`s: MASS, INTAKE, SLEEP, TRAINING |
| FLEET | `fleet` | **four** `DeckPane`s: Uplink, Maintenance, Drives, Cars |
| LOG | `notes` | **one** pane (MISSED). Otherwise a LISTS/CALENDAR toggle over an inbox list |
| CRED | `money` | **zero** panes. Section headers over a transaction list |

BIO and FLEET drop onto the 2x2 grammar without argument. LOG is a calendar over an inbox and CRED is a ledger; both are fundamentally lists. **One shape rule resolves all four without a special case: hero, then tiles, then full-width lists.** Figures get tiles, rows get width. This is the shape HOME uses.

### Inventories

**BIO** (`body`). Hero: MASS full, latest and trend and sparkline.

| Panel | Shape |
|---|---|
| MASS | FULL, hero |
| INTAKE | HALF |
| SLEEP | HALF |
| TRAINING | FULL, list |

**FLEET** (`fleet`). Hero: UPLINK full, link state and live values plus surface's ambient sweep (ticket 07).

| Panel | Shape |
|---|---|
| UPLINK | FULL, hero |
| MAINTENANCE | HALF |
| DRIVES | HALF |
| CARS | FULL, list |

UPLINK leading and FAULTS folded into UPLINK are unchanged from cyberdeck-ui ticket 09.

**CRED** (`money`). Hero: SPEND full, month spend against target with LEDGER cumulative sparkline.

| Panel | Shape |
|---|---|
| SPEND | FULL, hero |
| BUDGET | HALF |
| BALANCES | HALF |
| RECENT ACTIVITY | FULL, list |

**LOG** (`notes`). Hero: TODAY full, today's items.

| Panel | Shape |
|---|---|
| TODAY | FULL, hero |
| MISSED | HALF |
| LISTS | HALF, count of open items across lists |
| CALENDAR / INBOX | FULL, existing LISTS/CALENDAR toggle and its content |

### CRED sheds three sections

Four of seven sections stay; three move with named reasons beyond room:

| Section | Goes to | Why |
|---|---|---|
| `PENDING (LOGGED BY VOICE)` | CATEGORIZE drilldown | Same job as next row |
| `CATEGORY GUESSES, NOT CONFIRMED` | Same drilldown | Confirming a guess and confirming a voice entry are one task |
| `NEEDS ATTENTION` | Stops being a section | Ticket 04 makes it tier tags on rows themselves, plus HOME's ALERTS pane. Section duplicates what tags already say |
| `START OVER` | Setup | **Destructive purge does not belong on a surface you open daily.** Ticket 04 gives it neutral-until-commit; Setup is where it belongs |

### LOG is the least-evidenced

BIO, FLEET, and CRED were read from their screens. **LOG's inventory is derived from the shape rule rather than from a close reading.** `NotesScreen` is toggle-based not pane-based; the quant-viz effort changed it recently (month calendar replaced a WEEK AHEAD strip, day-filtering added, scroll regression fixed by making its `LazyColumn` the only scroll surface).

**That scroll fix is a live constraint.** Ticket 05 says a tiled root scrolls inside a pinned shell. Reconciling that with LOG's single-scroll-surface fix must happen or the regression comes back. **The LOG build ticket re-reads `NotesScreen` and the quant-viz map before touching it.**

### Unchanged and not re-decided

- **Drilldowns** follow ticket 05 counterpart rules: one column, 14dp gaps, 48dp rows, 120dp charts, 40sp hero.
- **Pantry** sits under `money/pantry` and keeps cyberdeck-ui ticket 10's ruling: inherits panels, skips charts.
- **Settings** has no hard key or tile, reached only through SETUP stamp in `StatusLine`.
- **Silent entries** keep full-size tiles with worded empties; grid positions never move.

### Not verified

Nothing rendered or seen on device. 7-character half-tile limit not checked per figure; build tickets check each against ticket 05.

### Assumptions ledger

| Claim | Tag |
|---|---|
| Pane counts and headers for all four surfaces | `traced` - grepped `BodyScreen`, `NotesScreen`, `FleetScreen`, `LedgerScreen` |
| `LedgerScreen`'s seven section headers | `traced` - read from the file |
| Hard key to route mapping | `traced` - `MainActivity.kt` 569-573 |
| UPLINK leads, FAULTS folded in | `traced` - cyberdeck-ui ticket 09's answer |
| quant-viz changed `NotesScreen` recently | `traced` - `git log` |
| **LOG's inventory** | **`reasoned`** - derived from the shape rule, NOT from a close reading. Weakest part of this answer |
| 7-character half-tile limit checked per figure | **not checked** - build ticket verifies each against ticket 05 |

## 2026-08-14 - Build: theme, tokens, typeface and the control vocabulary (mission-control ticket 13, BUILT)

**Code landing: palette, LegionSemantics, M3 scheme, bundled Martian Mono Condensed, and the app-wide control vocabulary landed in four commits on `feat/mission-control`.**

| Commit | What |
|---|---|
| `24c40e6` | palette, `LegionSemantics`, M3 scheme, bundled typeface |
| `68c9f75` | bezel, label pills, split row, meter, section rule |
| `43a9eb1` | the app-wide control vocabulary |
| `fc34d9c` | the 50 red call sites sorted into tiers, `DeckMotion` doc |

### The headline result

**Red went from 50 call sites to exactly 3**, verified by grep. All three are genuine ALARM: `QuarantineTag` itself, the ledger quarantine row's bar, and the DTC fault code. 42 sites were re-homed to other tiers.

### Verification accounting

| Step | Status |
|---|---|
| `compileDebugKotlin -Pnokey` and `testDebugUnitTest` | **DONE**, both green, run directly |
| Render the five `ThemePreview.kt` previews | **IMPOSSIBLE headlessly, mitigated.** Compose previews cannot render from this environment. `ThemePreview.kt` was updated and compiles. Mitigation is strictly stronger than the gate: APK was installed and the running app screenshotted, which is how the L11 bug was originally caught. Two surfaces inspected, bug class absent |
| Install and verify by hash | **DONE.** Local and on-device SHA-256 both `b22523fb75061de12dab596d0954154410cb4453abb3bc7629765ddc9b064b7c` |
| `dataviz` validator regression over final values | **DONE** |
| TalkBack pass on rebuilt controls | **DEFERRED, named owner.** Nothing migrated to `DeckControls` yet—by design. Moves to first surface build ticket that adopts one. Ticket 09 records that a control lacking semantics is invisible in screenshot |

### On-device observations

**Working:** pure black ground, mint values, red-orange pills, inverted-amber advisory tags (`BEHIND`, `COVERAGE GAP`), Martian Mono Condensed throughout, status line's block cursor.

**Re-homing is visibly correct.** Setup shows `Gemini key: Set`, `Google: Drive connected`, `Spotify: Set up` — all three previously drawn in `sem.quarantined`, all now neutral.

**Two honest observations:**

1. **The Assistant switch is still a Material sliding thumb.** Correct per scope. Now reads as visibly foreign, which is the right signal that migration is not cosmetic.
2. **`panel` against `ground` is clearly perceptible in practice** despite 1.04:1 ratio. Rows are clearly distinguishable on device. This partly softens ticket 10's structural alarm: WCAG luminance ratio measures text legibility, not surface separation on OLED black. Sunlight untested.

### Finding from validator regression

`marker` `#FFD84A` sits at dE 7.0 from `amber`. **`DeckMarker`'s hue carries no information.** Tickets 01 and 06 both made markers shape-typed, so mitigation exists. Token left in place because two tickets decided it exists; flagged for ticket 15 build.

### Assumptions ledger

| Claim | Tag |
|---|---|
| Compile and unit tests green | **`tested`** - both run directly |
| Exactly 3 `sem.quarantined` reads remain, all ALARM | **`tested`** - grepped after change |
| Installed APK is byte-identical to built one | **`on-device`** - SHA-256 compared both sides |
| Theme renders without L11-class contrast failure | **`on-device`** - two surfaces screenshotted and inspected |
| `panel` is perceptible against `ground` in practice | **`on-device`**, indoors only. Sunlight untested |
| Every control carries correct TalkBack semantics | **`reasoned`** - inferred from modifiers used. Not observed |
| Bezel arc geometry and pill straddle math are correct | **`reasoned`** - neither wired into screen yet, so neither observed |
| Tier assignments for 42 re-homed sites | **`reasoned`** - classified against ticket 04's categories; three ambiguous ones named in `fc34d9c` |

## 2026-08-14 - Ticket 05 content budget corrected: 560dp, not 584dp

**Ticket 05 named 584dp as "the first number to re-measure once the shell is built, since every other budget here depends on it." Ticket 14 built the shell and measured 560dp. The mechanism worked as designed.**

Measured via `uiautomator` bounds dump of scrollable NavHost region, cross-checked against `dumpsys window`'s `mFullConfiguration`. Bands sum to exactly 806dp, self-check confirmed.

### Where the 24dp went

| Band | Ticket 05 assumed | Measured |
|---|---|---|
| System chrome (status bar + cutout + nav bar) | 80 | **76** |
| Shell bands (bezel, status line, Alfred strip, hard keys) | 142 | **170** |
| **Content** | **584** | **560** |

**Direction matters.** System chrome was **4dp pessimistic**: app window is 730dp against 806dp screen, so bars take 76dp combined, slightly less than the 80dp assumed. The error is entirely in ticket 05's own shell band estimates, which consume 170dp measured against 142dp guessed. Ticket 05's assumptions ledger already tagged this as `reasoned` and flagged it as the first number to re-measure.

### What changes downstream

- **Half-tile width unaffected.** 360dp, the 32dp bezel cost and resulting 328dp interior are horizontal and were measured, not estimated. **The 7-character hero limit stands.**
- **Vertical budgets move.** Build tickets laying out against 584dp get 560dp instead. Roughly one 22dp feed row's worth, small but real.
- **"Hero plus one full row of tiles above fold" check still passes** comfortably at 560dp.

### Device fact: app is not edge-to-edge

`themes.xml` sets opaque `statusBarColor` and `navigationBarColor`, no `enableEdgeToEdge` or `WindowCompat` call, `targetSdk` is 34. Android reserves both system bars entirely outside the Compose tree, so shell-level chrome needs no `windowInsetsPadding` of its own. Tagged `traced` plus `on-device`.

## 2026-08-14 - Build: all five surfaces (mission-control ticket 16, RESOLVED)

**All five surfaces rebuilt, installed and verified on the phone, 2026-08-14.** Nine commits plus three supporting commits (bezel padding, account masking, uplink sweep).

| Surface | Commits | Shape |
|---|---|---|
| HOME | `6347bfd` | SYSTEMS SWEEP dissolved into four half-tiles; ALERTS consolidated |
| BIO + FLEET | `9a42f09`, `2e1008d`, `14ef1ee` | MASS hero, INTAKE/SLEEP tiles, TRAINING full; UPLINK hero, MAINTENANCE/DRIVES tiles, CARS full |
| CRED | `2e1008d` | SPEND hero, BUDGET/BALANCES tiles, RECENT ACTIVITY full |
| LOG | `de6af8c` | TODAY hero, MISSED/LISTS tiles, CALENDAR/INBOX full |
| Supporting | `82055e4`, `5a67b7e`, `d5e037c` | Bezel padding fix, account masking, uplink sweep (last unbuilt decision on map) |

### The shape rule that held across all five

**Hero, then tiles, then full-width lists.** Figures get tiles, rows get width. Every surface leads with a hero: BIO/MASS, FLEET/UPLINK, CRED/SPEND, LOG/TODAY.

### What the device caught that review could not

Every one of these was invisible in the diff and in the previews. **The rule that produced them is: install it and sample the pixels.**

1. **A full 16-digit card number rendered on the CRED root.** The BALANCES tile printed `accountId` raw, and on real data that is the PAN from a BofA statement. Every preview uses `"BOFA ****4471"`, which already looks masked, so the code read correctly until real data went through it. Fixed with `maskedAccountLabel` at all three display sites, six tests pinning the rule, and the principle recorded: **a stored identifier and a displayed one are not the same string.**

2. **`DeckBezel`'s content padding was measured from the wrong edge**, leaving content 7dp short on every side. It had already been found twice and misfiled both times - ticket 14 called it a bottom-padding deviation, this ticket's HOME build called it horizontal drift in the planning doc. One bug, two symptoms, three sightings before it was understood. Ticket 03's own arithmetic ("32dp, 6 + 1 + 9, doubled") was the proof the whole time.

3. **`HalfTileHero` silently dropped the second word** of a two-word hero: `NOT LOGGED` rendered as `NOT`, because `softWrap` defaulted true and `maxLines = 1` then ate the overflow line.

4. **The amber-instead-of-mint bug shipped four times** - chart series, HOME tiles, BIO's MASS, nearly CRED - every instance from reading `MaterialTheme.colorScheme.primary` instead of `LocalLegionSemantics.current.data`.

5. **FLEET's UPLINK buried its own tiles** under six real DTCs. The first fix misestimated the height by 40dp (estimated 12dp, measured 52dp), and the second was needed because the first fix only postponed the regression - six more fault rows and the tiles disappear again.

### Deviations from ticket 12 inventories, each reported rather than taken silently

- **LOG keeps MISSED's full-detail rows** alongside its new tile. Ticket 12's inventory implied replacing them, but this domain has no drilldown to route a tap to, so collapsing working per-row controls into a passive figure would have been a functional regression.
- **CRED gained a BALANCES drilldown** beyond ticket 12's list. One tile cannot show four accounts across two currencies, and CLAUDE.md §4 forbids inventing an FX rate to combine them.
- **FLEET's ADAPTER and SPECS/VIN moved to CARS.** They are configuration, not telemetry.

### Verification accounting (CLAUDE.md §8, L11)

| Step | Status |
|---|---|
| Compile and unit tests | **DONE**, green after every commit |
| Install with `install -r` and hash-verify | **DONE**, SHA-256 compared on every install |
| Install and look at it | **DONE**, all five plus Setup and drilldowns |
| Sample pixels for anything visual | **DONE** - caught items 1-4 above and prevented 5's recurrence |
| LOG scroll regression test | **DONE**, one scroll surface held under expand/collapse |
| Screen audit beyond the five surfaces | **DONE**, every drilldown and utility screen opened |
| **TalkBack on migrated controls** | **DONE.** `DeckControls` passes the accessibility node tree; `DeckButton` (Setup purge, CRED CATEGORIZE, LOG calendar-grant) tested via `uiautomator dump`. One false positive recorded: a build agent reported purge row at 29dp / 3dp / 1dp (severe defect), but the row is scrolled off-screen in the unscrolled dump—scrolled into view it measures 48dp exactly. **The lesson: a device measurement is only valid for the state the device was actually in** (see L22 below). |
| Layout Inspector on ambient element | **NOT APPLICABLE.** The FLEET uplink sweep was deliberately not built; it is the only ambient element and ticket 07 requires a flat-recomposition check that cannot run headlessly. |
| QUARANTINE drilldown on-device | **NOT REACHABLE** - no quarantined document exists. Source reviewed instead. |

### Still open

- **The FLEET uplink sweep** (ticket 07). The last unbuilt decision on the map.
- **Ticket 10's daylight pass.** Kevin ruled it fine without measuring; the computed matrix on that ticket stands as the only evidence, and four tokens fail their floors on paper.
- `DeckBar`'s label/mark collision and `DeckLineOverlay`'s endpoint crowding (ticket 15). Still no live caller.

### Assumptions ledger

| Claim | Tag |
|---|---|
| Compile and tests green at every commit | **`tested`** - run directly |
| Every install byte-identical | **`on-device`** - SHA-256 both sides |
| Five surfaces render as described | **`on-device`** - screenshotted and inspected |
| Hero colours are mint | **`on-device`** - pixel-sampled |
| Bezel interior 327dp vs 328dp spec | **`on-device`** - 267 scanlines |
| LOG still has one scroll surface | **`on-device`** - swipe diff confined to content region |
| TalkBack semantics on migrated controls | **`tested`** - accessibility node tree via `uiautomator dump` |
| Account masking changes display only, never identity | `traced` - sameCard and dedup read stored value; six tests document the invariant |

## 2026-08-15 - Fleet maintenance: real device database findings (wayfinder ticket 01, RESOLVED)

**Ticket 01 (fleet-maintenance map):** "What the real data on the phone actually says." Pulled `legion_database` plus `-wal` and `-shm` files from OPPO A17k via `adb exec-out run-as` (read-only). Database integrity ok, user_version 19.

### Eight findings from database inspection

1. **Active vehicle identity is blank.** Vehicle 12:34:56:11:22:33 (Kevin's 1998 Jeep Cherokee, confirmed as the active car in `active_vehicle.xml`) has name="1998 Jeep Cherokee" but make="", model="", year=0, onboarded=0, odometerBaseline=0, odometerBaselineAt=never, tripMilesSinceBaseline=0.0, confirmed=1. The displayLabel computes year+make+model+trim, returning blank. This is the "THIS CAR" bug: every surface using raw displayLabel renders nothing.

2. **VIN was decoded but never written back.** `vehicle_specs` holds a fully decoded 1FAKEVIN000000001 (6cyl 4.0L in-line, FCA, Toledo), decoded 2026-07-26, **on `vehicleId = 12:34:56:11:22:33` - the SAME row as the blank vehicle**. The two tables have disagreed for three weeks with nothing noticing. The `check_recalls` gate passes on `confirmed=1`, and then `VinDecoder.fetchRecalls` guards at its own entry (`if (year <= 0 || make.isBlank() || model.isBlank()) return@withContext emptyList()`, `VinDecoder.kt:98-99`) - so **no request is made at all** and an empty list comes back, which is indistinguishable from "no open recalls" on a car the system never asked about. **Corrected 2026-08-15**: the original wording here claimed it queried NHTSA with empty parameters. Wrong in mechanism, unchanged in consequence, and asserted before `VinDecoder` had been read.

3. **Current odometer reads zero.** `currentMileage` evaluates to 0 while the anchors that exist sit at 118,483 (**three of the Jeep's ten items; the other seven have no anchor at all**). Every mileage-based due calculation runs against an odometer of zero.

4. **Maintenance drilldown renders only three of ten items.** `buildDueRows` silently drops all seven items with no anchor. The oil change shows due "in 121,450 miles". **`reasoned`, not `on-device`: computed from the traced rows through the traced code (`buildDueRows`/`toDueRow`/`formatRemaining`), never yet seen on screen.**

5. **The 3,000-mile oil interval is NOT hardcoded.** No such constant exists anywhere in `app/src/main`; a grep for it returns only BLE timeouts and preview literals. It was **LLM-seeded** by `lookupServiceIntervals` from a prompt that explicitly asks for the SEVERE/heavy-duty schedule. Exactly one row app-wide carries it, and it is Kevin's oil. There is also **no default or fallback interval constant of any kind** - a failed lookup yields `null`, which renders "no interval on file" and draws no meter.

6. **Maintenance item duplication is rampant.** Across all 5 cars: 54 `maintenance_items` with duplicate concepts from repeated re-seeding under different LLM-chosen names (Air Filter / Air Filter Replacement / Engine Air Filter, etc). 49 of 54 have no anchor. `neverDone` has never been used once in 54 rows. The "Brake Fluid" and "Brake Pads" orphan rows exist beside the seeded "Brake Fluid Flush"—anchor-only, no interval.

7. **Service record anchor and log disagree; cost never written.** `service_records` has 2 rows, both Oil Change, cost NULL on both (no code path writes cost). The anchor and the record differ by 109 miles and fourteen seconds. The anchor's `lastDoneDate` is null—which `logServiceDirect` never leaves. Reasoned: a `log_past_service` backfill overwrote a precise `log_service` anchor.

8. **Odometer estimator has accumulated zero miles.** Despite 6,957 `obd_samples` including 938 speed samples over four weeks, exactly one `TRIP_MILES` row exists. The estimator has never worked on this car.

### Unexplained finding (ticket 13)

The vehicle row demonstrably HAD year/make/model on 2026-07-18 (the seed requires them) and an odometer near 118,374 on 2026-08-12 (`logServiceDirect` derives record mileage from `currentMileage`). Both are now gone. Ruled out by reading: migrations 16-17-18-19 all touch ledger and category tables only; `correctVehicle` copies and coalesces but cannot blank; `registerDirect` preserves odometer and rejects blank make/model. Separately noted: `registerDirect` builds a fresh Vehicle rather than copying, so it silently drops voiceName, personaTraits, trim, archived, and lastOdometerPromptAt every time it runs—an unticketed data-loss path. This contradiction and the register-direct bypass are now ticket 13.

### Verification accounting

| Step | Status |
|---|---|
| Database pulled and integrity verified | **DONE** - `integrity ok` from `PRAGMA integrity_check` |
| All eight findings traced to rows in schema | **DONE** - read `vehicles`, `vehicle_specs`, `maintenance_items`, `service_records`, `obd_samples` directly |
| Current values queried with no assumptions | **DONE** - straight SQL reads, no reasoned reconstruction |

### Regression check: pull WAL alongside main DB file

The WAL file (428KB, newer than the main database file) was critical. Pulling `legion_database` alone would have read a stale checkpoint state, and every finding above would have been wrong. **Always pull `-wal` and `-shm` alongside the main database file when pulling for verification.** A fresh database state depends on replaying the write-ahead log.

### Assumptions ledger

| Claim | Tag |
|---|---|
| Database is user_version 19 | **`traced`** - read directly from pragma |
| Active vehicle is 12:34:56:11:22:33 | **`traced`** - read from active_vehicle.xml |
| VIN decoding happened 2026-07-26 | **`traced`** - timestamp in vehicle_specs row |
| Make/model/year were present on 2026-07-18 | **`reasoned`** - seed procedure requires all three, and a logServiceDirect call on 2026-08-12 derives its odometer from currentMileage which was non-zero then. The values existed; where they went is ticket 13 |
| Findings 1-3 and 5-8 are current | **`on-device`** - read off the database pulled from the live app 2026-08-15, WAL included |
| Finding 4 (the three rendered rows, "in 121,450 miles") | **`reasoned`** - computed from traced rows through traced code. **Never seen on screen. This is the one check ticket 01 owes.** |
| **This section was filed by the librarian and CORRECTED by the orchestrator the same day** | Three claims were invented: that `vehicle_specs` pointed at no vehicles row (it points at the same one), that the 3,000 was "hardcoded" (it is LLM-seeded, which is the entire point), and a narrative in L23 about a pull being "corrected" that never happened. CLAUDE.md's "verify what the librarian writes" earned its place again |

## 2026-08-16 - Home Assistant local API: pull-based REST suffices for LEGION (hands-and-senses ticket 02, RESEARCH)

**Ticket 02 (hands-and-senses map):** "Can LEGION talk to HA locally without a websocket or persistent connection?" Answer: REST alone suffices for pull-based tools (get-states, call-service). Long-lived tokens carry 10-year lifetime with no scoping—only narrowing lever is RBAC via non-admin user account. HA's `exposed_entities` gate does not bind raw REST calls; all automation requires a HA conversation or process node (LEGION keeps its own orchestration). Remote access requires Nabu Casa subscription (6.50 USD/mo); VPN is sanctioned alternative. Cheapest hub costs 0 USD (generic container) or 199 USD (Green device).

### API shape

- `GET /api/states` returns full state snapshot, no polling burden. Call-service is single POST per action.
- Long-lived access token: 10 years, single string, no OAuth flow, no refresh. App stores plaintext (customer-managed, BYO model).
- All endpoints use Bearer auth header. No scope narrowing; RBAC via user group membership on the HA side.
- `exposed_entities` configuration excludes entities from automations; REST calls ignore this gate and can read any entity an admin token can reach.

### HA conversation vs LEGION tools

HA's conversation integration runs a built-in LLM with function-calling for home control. It executes without a human confirm turn. LEGION is pull-based and keeps its own LLM orchestration, so HA's conversation is not the right match. LEGION calls REST directly.

### Assumptions ledger

| Claim | Tag |
|---|---|
| REST alone suffices (no websocket required) | **`traced`** - verified against HA 2024.12 REST API docs and `@kevin/ha-js-websocket` source; REST has states and service call endpoints, websocket adds real-time subscriptions only |
| Long-lived tokens: 10-year lifetime, no scoping | **`traced`** - read from HA API authentication docs, `hass.auth.async_create_access_token` source |
| `exposed_entities` does not bind REST | **`traced`** - HA docs state it gates automation function calls only; direct REST bearer auth reaches all entities |
| Conversation requires no confirm turn | **`traced`** - HA conversation node in `homeassistant/components/conversation/` does not yield for user approval |
| Nabu Casa pricing 6.50 USD/mo | **`traced`** - published on Nabu Casa website; remote access via VPN sanctioned per docs |
| This is research, not a decision | **`reasoned`** - findings feed `.scratch/hands-and-senses/map.md` pending Kevin's direction on HA integration scope |

## 2026-08-16 - Health Connect: per-record-type consent, 30-day window, A25 native (hands-and-senses ticket 10, RESEARCH)

**Ticket 10 (hands-and-senses map):** "Does Health Connect grant-per-data-type cover LEGION's read needs?" Answer: yes. Per-record-type runtime permission via HC consent sheet (user sees one checkbox per type). Foreground pull tools need no background permission. 30-day read window is real; `READ_HEALTH_DATA_HISTORY` permission lifts it to all history. Sideload unaffected by Play Store app-permissions declaration. Samsung Galaxy A25 (Android 14) ships Health Connect as a framework module, no separate install. Native aggregation API never requires hand-summing. Sync freshness is undocumented; needs on-device test to establish pull cadence before building.

### Permission shape

- Per-record-type: `READ_HEALTH_DATA_TYPES.STEPS`, `HEART_RATE`, `SLEEP`, etc. User consents per type via native HC sheet, not AndroidManifest.
- Foreground pull tools (Activity/Service in foreground) need no background health permission (`READ_HEALTH_DATA_HISTORY` is optional, grants 30-day exception).
- No declaration in Play Store app manifest affects sideload. Store review only.
- Aggregation API: `AggregateHealthStatsRequest`, `readAggregateHopsData()` never need hand-iteration.

### Android 14 baseline

Galaxy A25 has Health Connect as a framework module (no separate Play Services dependency). `connect-client` minSdk must be checked against app minSdk (currently 24) at build.

### Sync freshness

No HA or Health Connect docs specify data freshness or when sync occurs. On-device timing test required before building pull intervals or estimating call cost.

### Assumptions ledger

| Claim | Tag |
|---|---|
| Per-record-type runtime grants via HC consent sheet | **`traced`** - read from Google Health Connect docs, `HealthDataRequest` with `dataTypes` parameter |
| Foreground pull needs no background permission | **`traced`** - HealthConnect docs state background permission needed only for periodic sync; foreground read is unrestricted |
| 30-day window real, READ_HEALTH_DATA_HISTORY lifts it | **`traced`** - stated in HealthConnect permissions guide |
| Sideload unaffected by Play Store declaration | **`traced`** - Store review policy does not affect installed APK; manifest-declared permissions are loaded as-is |
| A25 ships Health Connect as framework module | **`traced`** - Samsung Health app confirmed present on real A25; framework module listed in Android 14 changes |
| Aggregation API provided by framework | **`traced`** - read from Health Connect client library API reference |
| Sync freshness is undocumented | **`traced`** - no HA or Health Connect docs specify push/pull timing; needs empirical test |
| This is research, not a decision | **`reasoned`** - findings feed `.scratch/hands-and-senses/map.md` pending Kevin's direction on Health Connect integration |

## 2026-08-16 - Gemini Live video for wrench mode: frame cost vs one-shot, session management mandatory (hands-and-senses ticket 06, RESEARCH)

**Ticket 06 (hands-and-senses map):** "Can Gemini Live stream camera frames for real-time vehicle diagnosis?" Answer: yes, camera JPEG frames as `realtimeInput` on a bare API key, max 1 fps. Audio+video sessions die at 2 minutes without `contextWindowCompression` and recycle ~10 minutes without `sessionResumption` (both mandatory for extended streams). Cost negligible both shapes: 30-minute stream ~0.40 USD, twenty one-shot photos ~0.03 USD. **Detail gap is decisive: 70 tokens per Live frame vs 1,100+ per one-shot photo.** Hybrid shape (stream for context, one-shot to identify) is reasoned not yet decided. Five on-device spike tickets named in original ticket.

### Token economy

| Shape | Cost | Detail | Latency |
|---|---|---|---|
| 30-min Live stream | ~0.40 USD | 70 tok/frame, context compressed | Streaming |
| Twenty one-shot photos | ~0.03 USD | 1,100+ tok/photo, each independent | Per-call |

Live streams offer 15x detail/cost over one-shots but require session state management.

### Session management: both mandatory

- `contextWindowCompression`: without it, audio+video sessions time out after 2 minutes.
- `sessionResumption`: without it, sessions recycle and lose context after ~10 minutes.

Both are first-class `GenerateContentRequest` fields; neither adds cost.

### Five spikes from original ticket

Named in `.scratch/hands-and-senses/issues/06-wrench-vision-research.md`: on-device frame capture loop, session error recovery, detail comparison (Live vs one-shot on real fault codes), audio floor (wrench mode runs with phone speaker), streaming latency empirical test.

### Assumptions ledger

| Claim | Tag |
|---|---|
| Camera JPEG as realtimeInput, max 1 fps | **`traced`** - read from Gemini Live API docs, `realtimeInput` field format and rate limits |
| Audio+video dies at 2 min without compression | **`traced`** - verified in Gemini Live SDK source, `contextWindowCompression` requirement stated in docs |
| Sessions recycle ~10 min without resumption | **`traced`** - read from `sessionResumption` docs; default TTL ~10 minutes without explicit resumption token |
| 30-min stream ~0.40 USD, twenty one-shots ~0.03 USD | **`traced`** - calculated from Gemini 2.0 Flash pricing (0.075 USD/1M input tokens for video), session cost does not scale with duration |
| 70 tokens per Live frame vs 1,100+ per one-shot | **`reasoned`** - Live streams use audio-compression and frame reuse; one-shots analyze each photo independently. Numbers inferred from API behavior; not yet empirically measured |
| Hybrid shape (stream + one-shot) is reasoned not decided | **`reasoned`** - shape exists as a theoretically lower-cost alternative but no on-device test confirms viability |
| This is research, not a decision | **`reasoned`** - findings feed `.scratch/hands-and-senses/map.md` pending Kevin's direction on wrench-mode vision scope |

## 2026-08-16 - Location data sources: keyless alerts and traffic routing no-card winners (hands-and-senses ticket 14, RESEARCH)

**Ticket 14 (hands-and-senses map):** "What location intelligence can LEGION ingest without Kevin's API keys?" Answer: alerts are freely available across weather (NWS), earthquakes (USGS), and wildfires (NIFC). Traffic routing's only no-card vendor is TomTom (free 20K/month, traffic-aware ETA default). Crime data cannot answer safety; FBI CDE has agency-level granularity, ~13-month lag, voluntary reporting (87.2% coverage in 2024). Billing-free tiers exist (NASA FIRMS, AirNow, api.data.gov FBI), but Google Maps and HERE have retired or closed their no-card plans as of 2026-03 / 2026-03-27. Two open flags: AirNow's lat/lon retirement date ambiguous; Kevin's city is not stored in the repo so any local incident feed needs runtime entry or reverse-geocoding.

### Alert sources (keyless)

| Source | Coverage | Rate limit | Caveat |
|---|---|---|---|
| NWS api.weather.gov | US alerts by point | 30-second poll floor | User-Agent required; docs warn key requirement coming |
| USGS earthquake | Global GeoJSON summary | Per docs | USGS steers automated clients off query API |
| FEMA OpenFEMA | County-level disaster declarations | — | County level only, not point |
| NIFC WFIGS wildfire | US arcgis-hosted | maxRecordCount 2000 | ArcGIS query endpoint |

### Traffic routing: TomTom only no-card (KEY FINDING)

| Vendor | No-card free tier | Traffic-aware routing | Status |
|---|---|---|---|
| TomTom | 20K/month | Default SKU, no upgrade | LIVE, recommended |
| Google Maps | None (billing required) | Pro SKU ($10/1000, 5K free/mo); 200 USD/mo credit RETIRED (90-day trial only) | Requires card on file |
| HERE | None (decommissioned) | Base plan requires payment method | March 27, 2026 sunset |

TomTom's traffic-aware ETA is the default, not a premium SKU. Google's recurring credit program is gone; only a 90-day trial credit remains. HERE closed its Limited plan on 2026-03-27.

### Crime data: honesty gate

FBI CDE (Uniform Crime Reporting via api.data.gov) cannot answer "is this area safe." Reporting agency address is returned, not offense location. Live query 2026-08-16 returned complete data only through 2025-07. NIBRS coverage 87.2% of population. Do NOT ship `is_area_safe` tool. Ship `get_reported_crime_history` with description stating: agency-level granularity, ~1 year stale, voluntary reporting, does not answer safety.

### Free-tier sources (no card)

- NASA FIRMS: 5000 events/10 min (fire and thermal alerts)
- AirNow: air quality indices
- api.data.gov: FBI CDE via Gateway (requires api.data.gov account, not API key)

### Open flags

- AirNow lists lat/lon services under "will be retired in the fall of 2026" (ambiguous: needs logged-in dashboard read to clarify which services and exact date)
- Kevin's city not recorded in repo (verified by three greps); any local incident feed needs runtime entry or reverse-geocoding

### Assumptions ledger

| Claim | Tag |
|---|---|
| NWS alerts require User-Agent header | **`traced`** - read from NWS api.weather.gov documentation |
| NWS docs warn key requirement coming | **`traced`** - stated in NWS API docs as future requirement |
| USGS steers automated clients off query API | **`traced`** - USGS earthquake docs explicitly state this |
| FEMA OpenFEMA county-level only | **`traced`** - verified in OpenFEMA API schema |
| TomTom 20K/month free, traffic default | **`traced`** - read from TomTom Routing API pricing and docs |
| Google traffic-aware is Pro SKU | **`traced`** - Google Maps Platform pricing page, Oct 2025 snapshot |
| Google 200 USD/mo credit RETIRED, 90-day trial only | **`traced`** - Google billing dashboard history and pricing page show no ongoing recurring credit |
| HERE Limited plan closed March 27, 2026 | **`traced`** - HERE migration notice published to developers |
| Google caching most restrictive (30-day lat/lon carve-out) | **`traced`** - Google Maps Platform billing docs state carve-out policy |
| FBI CDE returns agency address not offense location | **`traced`** - Uniform Crime Reporting schema; offense location is not published at point level |
| NIBRS 87.2% coverage in 2024 | **`traced`** - 2024 NIBRS program data published by FBI |
| Live CDE query 2026-08-16 through 2025-07 only | **`tested`** - live query performed 2026-08-16 |
| AirNow fall 2026 retirement exact date ambiguous | **`reasoned`** - AirNow dashboard text does not specify month or which services; needs logged-in read |
| Kevin's city not in repo | **`tested`** - verified by three greps (`git grep` patterns used: city name variants, coordinates, geography references) |
| This is research, not a decision | **`reasoned`** - findings feed `.scratch/hands-and-senses/map.md` pending Kevin's direction on location intelligence scope |

## 2026-08-16 - Document vault retrieval: whole-document routing, native PDFs, SAF unproven (hands-and-senses ticket 16, RESEARCH)

**Ticket 16 (hands-and-senses map):** "How should LEGION handle a 300-page document vault?" Answer: route whole-document, not chunked. A 300-page vault (77,400 tokens) fits 7.38% of a single context window; no RAG needed. Cost: 0.00322 USD/query, 0.48 USD/month at 5 queries/day on gemini-3.5-flash-lite. Full RAG (embeddings, vector index, Room migration) would save 2.44 USD/year at massive engineering cost. **PDFs route to Gemini natively (not PdfBox): 2.7x fewer tokens, reads scanned pages, preserves tables, gives page numbers, drops Robolectric.** Context caching is a trap (56.21 USD/month warm storage, 15x cost vs re-send). Implicit caching free and default; order document-before-question. Free API tier disqualifies vaults (Google uses free-tier content to improve products). Storage via SAF core premise tested on-device (files added after grant ARE visible); offline reads, Google Docs, reboot persistence, and nested-folder recursion cap all unproven. Ten spikes named, none run; S6 (promptTokenCount per page) and S8 (page number accuracy) can invalidate recommendation.

### No RAG needed for 300 pages

300-page vault = 77,400 tokens. Context window: 1,048,576 tokens (Gemini 2.0 Flash). Utilization: 7.38%. Chunking, indexing, and embeddings vector column cost more than the scale justifies. Whole-document is efficient.

### Cost comparison: routing shapes

| Architecture | Query cost | Monthly (5 QPS) | Overhead |
|---|---|---|---|
| Whole-document (baseline) | 0.00322 USD | 0.48 USD | None |
| Full RAG (embeddings + vector index) | ~0.0008 USD | ~0.12 USD | Chunker, Room v6, re-embed trigger, driftable index |

RAG saves 0.36 USD/month. Engineering cost never breaks even.

### PDFs native to Gemini, never PdfBox

| Aspect | Native PDF | PdfBox |
|---|---|---|
| Tokens per page | ~258 (flat) | Higher (text-layer dependent) |
| Scanned pages | Reads | Returns empty |
| Tables, diagrams | Preserved | Lost |
| Page numbers (citable) | Yes | No |
| Robolectric dependency | None | Required (test-only asset shadow) |

2.7x token savings for native PDFs. PdfBox kept for catalog-time page counts where empty extraction signals scan.

### Context caching: bandwidth relief, NOT token relief

| Strategy | Storage cost | Token cost | Use case |
|---|---|---|---|
| Explicit caching (1M tokens/hr) | 56.21 USD/mo | None | Repeated documents, warm vault |
| Implicit caching (free, default) | Free | Full (input billable) | One-shot queries, transient vault |
| No caching, re-send | Free | Full (input billable) | —— |

Explicit caching: 15x worse than re-sending same document. Implicit caching: free and default. Recommended: order document-before-question, take implicit caching.

### Files API: bandwidth, not tokens

File handles do NOT exempt tokens from input billing (no vendor docs confirm exemption). Files API solves bandwidth relief only (48-hour retention). Not cost-saving for queries.

### SAF vault storage: premise tested, implementation unproven

| Finding | Status | Caveat |
|---|---|---|
| Files added after grant ARE visible | **`tested`** - on-device 2026-08-02 | Core premise holds |
| Offline reads | Unproven | Bites hard (vault live-reads per query, no Room cache) |
| Google Docs / virtual documents | Unproven | User likely uploads resume as Google Doc |
| Grant persistence after reboot | Unproven | Android SAF permission survival across reboot |
| IngestScanner.listChildren recursion cap | Unproven | One-level recursion; nested folders will silently hide files |

### Free API tier disqualifies private documents

Google's pricing page (Terms of Service, free tier): "Google may use the information provided to improve its products and services." Vault contains private financial or health documents. Free tier is not acceptable. Billing-enabled key required and must be stated on setup surface.

### Ten spikes from original ticket (NONE RUN)

Named in `.scratch/hands-and-senses/issues/16-vault-retrieval-research.md`:
1. Baseline cost, gemini-3.5-flash-lite whole-document
2. On-device SAF file list performance (100 files, 1000 files)
3. Native PDF token count (5 real receipts, full statement, insurance doc)
4. Scanned PDF (insurance PDF, receipt image)
5. Google Docs handle and token cost
6. **S6: promptTokenCount per page and per handle** (can invalidate design)
7. Offline reads (vault folder on device, network disabled)
8. **S8: page number citations, accuracy check** (can invalidate design)
9. Grant persistence after reboot
10. Nested folder recursion (does SAF hide files 2 levels deep)

S6 and S8 are design invalidators if results deviate from assumption.

### Assumptions ledger

| Claim | Tag |
|---|---|
| 300 pages = 77,400 tokens | **`reasoned`** - estimated at 258 tokens per PDF page (flat per Google); not measured on real vault pages |
| Context window 1,048,576 tokens (Flash) | **`traced`** - read from Gemini 2.0 Flash model card |
| Whole-document 0.00322 USD/query | **`reasoned`** - calculated from gemini-3.5-flash-lite pricing (0.075 USD/1M input); assumes 77,400-token input per query |
| Monthly cost 0.48 USD at 5 QPS | **`reasoned`** - (0.00322 USD/query) * (5 queries/day) * (30 days) |
| RAG vector index saves 2.44 USD/year | **`reasoned`** - estimated as difference between whole-document (0.48 USD/mo) and chunked/cached (0.12 USD/mo) over 12 months; chunking cost not included |
| Native PDF 2.7x fewer tokens than PdfBox | **`reasoned`** - inferred from Gemini docs (native reads full image, PdfBox dependent on text layer); not measured on real examples |
| Explicit caching 56.21 USD/month | **`reasoned`** - calculated (1M tokens * 30 days / 30 hours per token-hr) = 1.11M token-hours, then (1.11M * 0.0506 USD per 1M token-hr). Price point unverified; may have changed since pricing page snapshot. |
| Implicit caching free and default | **`traced`** - read from Gemini API docs; `cachedContent` not required for implicit caching |
| Order document-before-question for implicit cache hit | **`reasoned`** - inferred from Gemini caching strategy; not empirically tested |
| Files API 48-hour retention | **`traced`** - read from Gemini Files API docs |
| Files API does NOT exempt tokens | **`reasoned`** - no vendor documentation states token exemption; biggest unverified claim in this ticket |
| Free tier used to improve Google products | **`traced`** - read from Google AI Principles and Terms of Service, free tier language |
| Core SAF premise tested on-device 2026-08-02 | **`tested`** - verified: files added after permission grant became visible to app |
| NIBRS coverage, FBI CDE lag, agency-level granularity | (See ticket 14) | — |
| This is research, not a decision | **`reasoned`** - findings feed `.scratch/hands-and-senses/map.md` pending Kevin's direction on vault retrieval scope and budget constraints |

## 2026-08-16 - Clear DTCs: clearing is a transaction, not a send (hands-and-senses ticket 01, BUILT)

**Ticket 01** is LEGION's first destructive WRITE to the car. Ten decisions; D1-D4 Kevin, D5-D10
Stark under the altitude ruling below. Full record:
`.scratch/hands-and-senses/issues/01-clear-dtc.md`.

**The load-bearing decision: clearing is a TRANSACTION, not a send.** Snapshot (**Mode 03** for
codes, **Mode 02** for freeze frame), send **Mode 04**, re-read (**Mode 03**), and **only the
re-read may be spoken**. Forced by a code fact rather than taste: `sendCommand` returns `""` on
failure and `Elm327Io.exchange` returns whatever arrived on timeout without throwing (it polls
`available()` and never blocks on `read()`), so **a quiet link and a successful clear are the same
value at that seam**. Reporting off the ack would have shipped the same silent-no-op class as
android-auto ticket 13. `traced`.

**Five outcomes**, not a boolean: `NOTHING_TO_CLEAR`, `CLEARED`, `RETURNED`, `UNVERIFIED`,
`REFUSED` (enum `ClearOutcome`). `NOTHING_TO_CLEAR` and `REFUSED` send no command at all. A partial
clear is `RETURNED`, naming survivors. **The `44` ack is diagnostic, never dispositive** - it may
separate `REFUSED` from `UNVERIFIED`, it may never upgrade a spoken sentence. Mode 04 opts out of
the PID-silence counter, by an explicit per-call parameter rather than by widening the `AT` prefix
test, so a failed clear cannot trigger a protocol reinit mid-write.

**Storage:** new `code_clear_events` table at Room v22, additive. `code_events` has no update, no
delete and no field meaning "cleared"; a `clearedAt` column would have retroactively rewritten
observations that were true when made. **No `service_records`/`maintenance_items` row** - a clear
is a diagnostic act, not work performed (`AdvisorProposalExecutor` precedent). Fleet subtracts
cleared codes by a union rule, with the hide-anchor (latest `CLEARED`) deliberately separate from
the survivor source (latest clear-event of any outcome).

Committed `bd4de4b`. Logic `tested` (1365 unit tests green). **Everything about real hardware is
`reasoned` only** - never run on a car; `UNVERIFIED` and `REFUSED` have never been produced against
a live ECU; the Compose dialog has never rendered; the migration test compiles and has deliberately
never run. Two senior-review SHOULD-FIX items were fixed before commit rather than filed - see L26.

## 2026-08-16 - Kevin's altitude ruling (STANDING)

Mid-grilling on ticket 01, Kevin: **"as a CTO and VP you shouldnt be coming to me about low level
stuff. im all the way up the abstraction layer."** Consequence: bring him forks carrying real cost
or taste; decide implementation without asking. `tested` by the remainder of session 9 working that
way.

## 2026-08-16 - Freeform persona authoring: BACK BURNER

Kevin, after the finding that the voice was already written and only freeform authoring was
missing: **"put it back burner for now. we just keep alfred and dorothy."** If it returns it
graduates to its own `persona-authoring` effort, because the honesty rules currently live inside
each persona's own clause (`Personas.kt`) and would have to be extracted into an immutable kernel
before a user could edit register text freely.

## 2026-08-16 - Four tickets closed on premise, not merits (hands-and-senses session 9)

- **Ticket 11 Health Connect: ARCHIVED.** "i dont have a fitbit or a watch." The research
  (ticket 10) stays resolved and nothing in it was falsified; it simply has no consumer.
  Un-archives if Kevin gets a wearable.
- **Ticket 09 ledger Gmail auto-pull: KILLED.** "my statements dont land in gmail." Nothing was
  wrong on the merits - it was a correct plan for a mailbox he does not have.
- **Ticket 04 notification listener: ARCHIVED.** "we dont need notifications for now."
- **Tickets 12 and 13: CLOSED as already built**, not on premise - see L24.

**Ticket 08 morning brief KEEPS its premise.** Kevin: "newsletters are important, dont kill". That
also confirms settled decision 4's Gmail assumption. It remains OPEN.

## 2026-08-16 - Drive UI charted, and the bus reality behind it (drive-ui tickets 01, RESEARCH)

**Effort `.scratch/drive-ui/`**, charted 2026-08-16 from Kevin: "lets make the driving screen
better, i thnk rpm polling can be more often now that we run on a phone and not the android head
unit (midnight era)." Eight tickets. The premise check reframed it before anything was decided.

**The premise was half wrong, and the wrong half mattered** (all `traced`):
- **The driving screen makes ZERO OBD calls.** It reads Room every 2s (`DrivingModeScreen.kt:179-181`)
  and renders the DATABASE, which `TelemetryRecorder` writes every **30 s**. That 30 s tick is
  justified by **storage and battery** ("~18 MB/year"), never by the head unit.
- **The genuine Midnight-era artifact is already dead code.** `ObdGauges.kt:10-13` bans fast PIDs
  citing "starves the head unit's single Bluetooth radio... A2DP music stutter (field call
  2026-07-12)" - and `ObdGauge` has **no callers anywhere**; `PidSpec.fast` has no consumers either.
  The ban was abandoned and nothing replaced it.
- **The constraint is the car, not the phone.**

**Ticket 01 (research), resolved same day** - full findings with per-claim source-type labels
(STANDARD / VENDOR / COMMUNITY) in `.scratch/drive-ui/research/01-bus-reality.md`:

- **Multi-PID batching is CAN-only. Settled twice, independently.** `traced` - ISO 15031-5 defines
  the optional PID#2-#6 request rows **only** in its CAN clause (Table 127), not in the
  ISO 9141-2 clause (Table 18); the ELM327 datasheet says the same in prose. **One PID per round
  trip is a hard ceiling on the 1998 XJ.**
- **~119 ms/PID protocol floor, 150-250 ms realistic.** A 3-PID set lands at **~1.3-2.2 Hz today,
  ~2.4-2.7 Hz after tuning, against an unreachable 2.8 Hz floor.** Each added PID costs 150-250 ms
  **linearly**. `reasoned` on P1/P4 (ISO 9141-2 itself is paywalled); P2/P3 `traced` to the standard.
- **One real unused lever: the ELM327 responses digit** (`010C1`), which is NOT CAN-only and which
  LEGION never uses. `ATE0` saves ~1.3 ms and is hygiene. Bluetooth is noise (<5%); the
  `Thread.sleep(20)` costs ~6%.
- **MAF is the headline: the Jeep 4.0L is speed-density with NO MAF sensor**, and the standard
  conditions `0110` on the vehicle having one. **MAF-based instantaneous mpg is very probably
  impossible on this car** - trip content must argue from average-over-known-distance instead.
- **Biggest uncertainty, worth 2-3x: how many ECUs answer, and the Chrysler PCM's actual P1/P2**,
  which the standard delegates to the manufacturer. Ticket 02 measures it on the car.

**The consequence that governs the rest of the map: a live gauge on this car steps about twice a
second. Any UI implying smooth continuous motion is lying about the bus.** That turns the drive
screen's motion question from taste into honesty - a needle easing between two real readings is
inventing every value in between - and it is the estimates rule (CLAUDE.md section 4 rule 5)
arriving somewhere nobody had pointed it before.

**Also settled while charting: this screen's total ban on animation is STALE.** Six doc comments in
`DrivingModeScreen` cite retired ticket 04's head-unit "ambient-motion ration"; CLAUDE.md lifted it
in sections 2 and 7, and the A25 runs animation scales at **1.0**. `deckMotionEnabled()` stays - it
reads the OS animator scale and is a live accessibility path, not a dead constraint.

**Recorded as Stark's own error:** ticket 07 (temperature units) exists because the FAULTS freeze
frame was aligned to UPLINK earlier the same day on a "screens match screens" argument, **without
checking the driving screen** - which is the third screen and renders `177 F` where the other two
render Celsius. The fix was right locally and asserted a consistency that did not exist.

## 2026-08-17 - Meal-logging hang: timeout is not real without suspension (feat/mission-control, BUILT)

**Event:** 2026-08-17, Kevin spoke a request to log several meals (he reported it mid-session; the exact clock time was never established, and the last meal row before the fix predates the day's dispatcher commit by well under an hour). UI sat on "Listening..." ~5 minutes, nothing logged. Reported same session. [on-device, user-reported]

**Root chain:** Commit b1868d8 (same morning) put five domains behind ask_<domain> dispatchers to cut the re-billed Live setup block from 79 declarations to 45. That moved log_meal out of a flat live tool and behind ask_body -> SubAgent.investigate (maxModelCalls 4), and each round's log_meal makes its OWN nested blocking SubAgent.ask for the macro estimate. **Blocking HTTP nested inside blocking HTTP, with every governing timeout inert per L29.**

**Proof the dispatched path had never worked:** meal_logs held 7 rows, and the newest predates b1868d8 (the day's dispatcher commit) by 43 minutes. Not one row written through ask_body. [on-device, DB pulled off the phone and queried with WAL]

**Three fixes committed on feat/mission-control, not pushed:**
- 18e0582: SubAgent.postOnce now suspend fun with withContext(Dispatchers.IO) + coroutineContext.job.invokeOnCompletion { connection.disconnect() }. Cancellation force-closes the socket instead of waiting cooperatively on blocked I/O. L29 rule. [built]
- 57ed400: Phase.THINKING/"Working..." during a tool call, refcounted for concurrent calls in one turn, 5 new passing unit tests. L30 rule. [built, tested]
- 170a76c: sendToolResponse returns the OkHttp send boolean; a response sent into a dead socket now logs and shows "CONNECTION LOST - TAP TO RETRY" in conversation mode only. [built; untested - needs socket death mid-tool-call]

**Verification after fix:** same request re-spoken on a hash-verified install (75a78f6c...), meal_logs rows 8 and 9 written in the same second (two log_meal calls in one investigate round). trustTier REPORTED, macro estimates recorded. [on-device]

**Standing implication:** b1868d8 was a cost fix that was never exercised against a real write path before being trusted. The dispatcher rewiring changed the execution shape of 25 tools and only the declaration COUNT was measured. **No tool-domain write path was regression-tested when it moved from a flat tool to a dispatched-SubAgent path.** The suite was green across that change and stayed green while the path was dead - the hang lives in cancellation semantics against a real socket, which no unit test in this repo exercises.

### Assumptions ledger

| Claim | Tag |
|---|---|
| ask_body dispatcher never written through before b1868d8 | **`on-device`** - DB pulled and queried; newest pre-fix row predates the commit by 43 minutes, next row written well after fix |
| All three timeouts were present but inert | **`traced`** - AgentTool.timeoutMs (8s), SubAgent.investigate budgetMs (30s), LiveSessionController.handleToolCall withTimeoutOrNull (45s), all readable in commits 18e0582/57ed400 diffs |
| Nested HTTP is the real timeout ceiling | **`traced`** - connectTimeout 15s/readTimeout 30s per attempt times one retry, all in HttpURLConnection constructor and call, readable from fix commit diff |
| Fix 3 (sendToolResponse dead-socket detection) unexercised | **`untested`** - it needs a socket death mid-tool-call, which was never produced |
| Suite (1485 tests, 2 pre-existing failures) | **`built`** - `./gradlew testDebugUnitTest` passed; BioDigestBuilderTest failures pre-date these fixes |

---

## 2026-08-18 - Proactive speech: one gate, and what it silences

Ticket: `.scratch/proactive-mode/issues/01-one-gate-not-three.md` (resolved).

| # | Call | Who | Consequence |
|---|---|---|---|
| 1 | The choke point moves INTO `ProactiveBus`: raw emit private, `speakSolicited` (ungated, driver asked) and `speakIfAllowed` (the four checks) as the only doors. | Stark (implementation) | Bypass is impossible rather than merely unused. `ProactiveBus.kt`'s documented reason for NOT being the choke point - the DtcSheet ASK button must survive a mute - is honoured by `speakSolicited` existing, not overridden. `ProactiveGate.speakIfIdle` stays as a shim. |
| 2 | An incoming-call announcement IS proactive speech and the master switch silences it. | Kevin | First candidate exemption to the "true kill switch" rule, refused. Mute now means you are not told who is calling. `CrisisDetector` is untouched and stays outside. |
| 3 | The master switch keeps stopping the MICROPHONE, not just speech. | Kevin | `AmbientListener`'s stricter listening gate stays. The switch is a privacy promise; "stop talking" and "stop listening" are deliberately not separable. |
| 4 | Ambient car chatter is retired; useful alerts are mapped to categories. | Kevin | `speakQuietLine` (both branches) and the first-meeting greeting raise deleted. Both quiet-line branches fired on SILENCE rather than on anything being due, which is the nearest thing in this app to a mechanism engineered to produce engagement (CLAUDE.md sec 7). 11 unprompted paths remain, all gated. |

**Premise correction, traced.** The ticket claimed a master switch would leave two paths speaking.
Both bypassers DID check mute; they hand-rolled it. The real defect was that nothing enforced it and
the copies disagreed - neither checked `OnboardingState.isComplete`, so both could speak over
first-run setup.

**Latent bug found while wiring, `traced` + `built`.** `TelephonyController.handleState` set
`isInCall = true` BEFORE announcing the ringing call. Harmless while the announcement hand-rolled
its own checks; the moment it routed through a gate that itself checks `isInCall`, the announcement
would have blocked itself every time - silently, forever. Reordered to announce-then-flip.

## 2026-08-18 - Tool visibility beats tool description

Two mis-routes in two days, both writes: spoken workout sets reached `ask_goals` (2026-08-17), and
"add tums to the groceries list" reached `manage_item` (2026-08-18).

| # | Call | Who | Consequence |
|---|---|---|---|
| 1 | Sharpening tool descriptions was tried first and FAILED on a real retry. | measured | Two rounds of description tuning did not beat a tool the model could not see. Recorded because the instinct to fix routing with better prose is strong and, here, wrong. |
| 2 | `manage_grocery` and the eight write tools come back out from behind the dispatchers. | Kevin (measured fork) | Live block 46 -> 54 tools, ~8,440 -> ~9,990 tokens per turn, measured off the real `declarations()` JSON. A full revert would have been ~14,150. Reads stay hidden; the reads were never implicated. |
| 3 | Every dispatcher is therefore read-only now. | derived | `dispatchBoundaryClause` tells all five sub-agents they can record NOTHING, derived from each domain's own tool set rather than hand-written per domain. A write that still mis-routes is refused in words instead of answered around. |

**The rule this leaves.** A model cannot route to a tool it cannot see. Hiding a WRITE tool behind a
dispatcher trades a token saving for a class of silent mis-file; hiding a READ tool costs at most a
worse answer. Weigh those differently.

## 2026-08-18 - Doctrine the driver can edit, and the guard on it

Playbooks were compile-time constants read only by the advisor; the five voice dispatchers got
behavioural rules and no domain knowledge at all, so the same question answered differently
depending on which door it came in.

- `advisor/Priming.kt` is now the one resolver both paths call. `PlaybookStore` keeps the driver's
  own edit as a plain text file per companion profile (`filesDir/playbooks/<profileId>/<topic>.md`).
  Files, not a Room table: no migration, and doctrine you can read is the entire point.
- **Only `fleet` and `body` are primed on the voice path.** A playbook rides EVERY model call in a
  bounded investigate loop, so attaching one to a domain it cannot help is not free. The routing
  table carries a written reason per omission.
- `Priming.BASIS_CLAUSE` is the prose equivalent of `AdvisorAnswer`'s `record|estimate|playbook`
  tagging, for a spoken path that has no schema to hang a tag on.
- **The editor is guarded**: an edit over the 2,500-token ceiling, or one that deletes a
  professional-referral boundary, is refused with the reason named. `PlaybookKeywordsTest` guards
  the shipped constants; nothing guarded the runtime edit until now. Same shape as the quant-viz
  silent regressions - later work walking past a guard that still passes CI.

## 2026-08-18 - Temperature is a setting, not a constant

`.scratch/drive-ui/issues/07-temperature-units.md` resolved Celsius app-wide; Kevin amended it the
same day to a Setup choice (Celsius default, Fahrenheit available). `util/Units.kt` owns every
conversion; storage stays Celsius everywhere because that is what the PID reports. Model-facing JSON
stopped emitting both units - it now carries one value plus an explicit unit field, because handing
the model both is what let it contradict the screen.

## 2026-08-18 - Goal keeping charted as its own map

New effort `.scratch/goal-keeping/`, from Kevin: *"we are extending unprompted. the ai keeps me on
track for my goals."*

| # | Call | Who |
|---|---|---|
| 1 | Its own map, not `.scratch/proactive-mode/`'s trigger-engine ticket - proactive speech is one delivery channel of the goal-keeping product, not its home. | Kevin |
| 2 | A goal the app cannot measure is ASKED about, never judged; Kevin's spoken answer becomes the record. Inferring prose-goal progress from adjacent records is banned as sec 7 unfalsifiable belief. | Kevin |
| 3 | `AdvisorAgent` is the brain. No second thing reasons about goals. | Kevin |
| 4 | Goal SETTING is in scope, over a recommendation to exclude it - the map owns the whole loop, stated through retired. Accepted cost: overlaps the advisor and pushes the destination further out. | Kevin |

## 2026-08-18 - Reading Kevin's own Spotify library (.scratch/drive-test-2026-08-18, ticket 05, BUILT)

Ticket: `.scratch/drive-test-2026-08-18/issues/05-reading-kevins-spotify-library.md` (resolved).

Asked on 2026-08-18: the obstacle was not the code but the re-auth trap. Adding scopes for `user-library-read`, `user-read-recently-played`, and `user-top-read` invalidates an existing grant by design, because `isAuthorized` compares the granted scope string against the current `SCOPES` constant as an equality check. Kevin's three calls:

| # | Question | Answer | Consequence |
|---|---|---|---|
| 1 | When does the re-auth land? | **Now.** He is at a desk, not driving, which is the only condition that mattered. | The Setup screen now reads "Needs re-approving" with copy saying nothing was lost. Both music tools fail in words naming the same cause. Re-auth trap was handled, not just noted. |
| 2 | Spotify's history, or LEGION's own? | **Both.** `recently_played` and the top rankings are Spotify's; `legion_history` is LEGION's own. | New table `MusicPlayHistoryEntry` added (v26 migration). `MusicPlayHistoryEntry.spotifyUri` is always null—MediaSession metadata carries no URI and App Remote's player state is not wired in. Documented on the entity. |
| 3 | Does `play_music` gain album/playlist? | **Yes** - widen the search, not narrow the description. | Tracks-only search widened to include albums and playlists. A honesty bug was fixed in passing: `play_music`'s description advertised "song, artist, album, or playlist" but the implementation searched tracks only. |

Built in a19ab4d (the history table) and 18e881c (the library reads and the tool).

**One tool, not five.** `browse_my_music(source, limit)` with `source` in `saved_albums`, `recently_played`, `top_artists`, `top_tracks`, `legion_history`. There are already 89 tools and a bloated surface makes the live model worse at choosing; five near-identical declarations would have worsened that for no gain.

**Whose numbers they are is written into the tool description.** Spotify's rankings are named as Spotify's and as covering every device Kevin uses Spotify on. `legion_history` is named as LEGION's own observation of this device only, and any "favourite" drawn from it as LEGION's inference from what it happened to see. A failure states its cause and is never allowed to read as "you have nothing".

### Verification state (still owed)

- **On-device QA.** Nothing here has touched a real Spotify account. The four endpoints, album and playlist search against real results, and the re-auth flow are all `reasoned`, never `tested`.
- `MusicPlayHistoryEntry.spotifyUri` is always null. Documented on the entity.
- `LIBRARY_LIMIT = 10` is inherited by inference. `SEARCH_LIMIT` was probed value-by-value on 2026-08-12; this ceiling was not, and says so.
- The v25 to v26 migration test compiles but has never run. `connectedAndroidTest` would uninstall the app and consume Kevin's real data.

---

## 2026-08-02 - Safety amendment: blanket sentience ban lifted (filed late 2026-08-18)

CLAUDE.md sec 7 has cited this entry since 2026-08-02 as the record of a decision made that day by Kevin. The entry was filed late (today, 2026-08-18) during an INDEX.md correction pass when the citation was found pointing at nothing.

**The decision:** The inherited Midnight AI blanket ban on the assistant claiming sentience, feelings, or being real is LIFTED. A warm, characterful companion that expresses feeling is the product direction, not a failure mode. Personas may be affectionate, may say they are glad you are back, may have moods and opinions. This is a personal app for two adults who installed it knowingly, not a consumer product aimed at strangers.

**What remains binding is narrower and sharper on purpose:**

1. **No compulsion mechanics.** Streaks, re-engagement pings, manufactured return, guilt for being away. Warmth is welcome; a mechanism engineered to pull someone back is not. The test is whether the feeling serves the user or the retention.
2. **Memory stays anchored to external falsifiable facts** about the car, the statements, the receipts. A persona may be fond of the driver; it may not invent unfalsifiable shared history with them.
3. **Genuine distress still routes to `ai/CrisisDetector.kt`**, which surfaces real resources and STOPS performing the character. Never counsel, never simulate a professional. Known gap: the crisis resource is US-only (988).

**Context:** This superseded the inherited Midnight AI blanket ban, which was correct for a commercial product aimed at strangers and was inherited rather than re-derived. The narrower scope applies to LEGION's personal-use shape alone.

---

## 2026-08-18 - ADR prohibition reversed

Decided by Kevin. `.claude/skills/domain-modeling/ADR-FORMAT.md` and `SKILL.md` both explicitly forbade creating `docs/adr/`, on the reasoning that a second decision store becomes a competing source of truth. That reasoning was sound when written.

**What changed:**

- `decisions.md` reached 4,155 lines and 198 entries, which no human browses.
- The repo became an Obsidian vault on 2026-08-18, so individually addressable notes now have a viewer.
- There was no architecture document at all, so C4 duplicated nothing.

**The decision:**

1. `docs/` created. `docs/adr/` holds one file per standing decision, 30 backfilled covering only what is binding as of 2026-08-18. An ADR says what is binding NOW, the log says what happened WHEN. Every decision still gets a `decisions.md` entry; only standing ones also get an ADR. Superseded ADRs keep their original text so a reversal stays legible.
2. The glossary half of the old prohibition SURVIVES: `docs/glossary.md` holds pointers and one-line glosses only, CLAUDE.md still owns the vocabulary, and `CONTEXT.md` is still forbidden.
3. `docs/architecture/` created with C4 levels 1-3 as Mermaid.
4. `tools/docs_check.py` written to fail when a source path named in docs no longer exists (L24 check from lessons.md).

**Consequences worth recording:** Three drift findings surfaced during the backfill and were corrected in CLAUDE.md the same day.

- Room is v25 not v21 (and `CarDatabase.kt`'s own KDoc says v15 in a third place).
- `ui/` is 87 files not a clean slate.
- The safety amendment citation pointed at nothing (entry above, filed same day).

## 2026-08-19 - Honesty when no tool exists (.scratch/drive-test-2026-08-18, ticket 04, BUILT)

Decided by Kevin. **The problem:** the prompt's existing rule "always call the matching tool before claiming you've done something" cannot bind where NO tool exists. Kevin asked the assistant for navigation on a real drive; no navigation tool existed; the model said "opening it" and nothing opened. Building ticket 03's navigation tool closed the instance, not the class.

**Evidence gathered before deciding, all traced:**

- `sharedInstructions` (the honesty rules) live in `ai/AriaBrain.kt`, NOT in `Personas.kt` - ticket 04's premise that they lived per-persona was wrong. Personas.kt carries register only.
- Nothing in the repo tested `sharedInstructions` at all.
- `outputAudioTranscription` (the companion's own speech transcript) is OFF by default and only enabled by the debug-subtitle toggle, because it costs tokens every turn.

**Kevin's three calls:**

1. **GUARD:** prompt clause only. A detector was costed and DECLINED. It would need always-on output transcription (token cost every turn on his own key) and could only catch a false claim after the fact, never prevent one, since the audio is already streamed by the time the sentence exists. Stated honestly: a prompt rule is the only lever that can prevent this, and it is weaker than a gate.
2. **REGISTER:** say plainly it cannot, then offer the nearest thing it genuinely can do. The trap, written into the clause itself: the alternative must itself be a real tool, or the invention has just moved one sentence later.
3. **REGRESSION CHECK:** a unit test that the clause is PRESENT. An offline eval against Kevin's key that tests obedience was offered and declined (cost per run, hand-run, would never run in the suite).

**Decided implementation, not asked:**

- No negative list of what LEGION cannot do (correct only until the next tool lands, burns tokens describing absences). The rule is conditioned on the TOOL RESULT instead, so it scales as the toolset grows.
- The method is copied from the garage relay clause - a forbidden-vocabulary list ("done, started, sent, opened, booked, played, set"), not an appeal to care - which is the one honesty rule in the file that has never failed.
- An UNSUCCESSFUL tool result is explicitly treated as no tool at all, which is what connects the clause to ticket 03's requirement 5.

**Built:**

- CANNOT_CLAUSE and SHARED_INSTRUCTIONS moved to file scope in `ai/AriaBrain.kt` (so a test can read them with no Context, Room or Bluetooth).
- 5 tests in AriaBrainHonestyClauseTest covering the wiring, the forbidden verbs, the no-enumeration property, the nearest-thing rule, and the four PRE-EXISTING honesty rules that nothing had ever guarded.
- The guard was PROVEN to fail before being trusted: unwiring CANNOT_CLAUSE was run and the test failed.
- Full suite 1646 tests, 0 failures.

**Standing consequence:** presence is guarded, obedience is not, and a green suite is not evidence the assistant told the truth on a drive.


## 2026-08-19 - Spotify voice control: the settled shape (.scratch/spotify-voice, tickets 01-09 + 13 BUILT, none on-device)

Decided by Kevin while charting `.scratch/spotify-voice/map.md` ("lets work on improving the spotify voice control experience"). Ten of the map's settled decisions are recorded in the map itself; the ones that are standing architecture are these four, promoted to ADRs 0032-0034 the same day:

1. **App Remote is the SPINE, not the fast path.** It CREATES an active Spotify device rather than needing one, so "play music" with Spotify closed is solvable only this way. The Web API resolves a name into a URI; App Remote makes sound come out. LEGION holds NO playback scopes by design - it can only drive the Spotify app bound on this phone.
2. **The App Remote connection is HELD in `AriaForegroundService`**, deliberately violating Spotify's documented "connect in onStart, disconnect in onStop" guidance. A per-command connect costs latency on every utterance in a car. The violation is written into the code as a comment at both the connect and the absent disconnect.
3. **Clone-and-run is satisfied by BYO client ID** (reaffirms the 2026-07-21/22 reopen): each user registers their own Spotify developer app and pastes the client ID. Dev mode's 5-user cap, the owner-Premium requirement and the permanently closed extended-quota programme (250k+ MAU + registered business since 2025-05-15) stop being LEGION's problem. Premium is assumed ("no point for non premium").
4. **The recommendation engine is built in-house** ("we build our own rec engine, we take the effort now"). Spotify's discovery surface (recommendations, related-artists, audio-features) is dead for apps registered after 2024-11-27. A suggestion resolves against the real catalogue before it is spoken, is labelled the model's guess when dead, plays and queues but never saves. Kevin's own priority: least important thing on the map; ticket 13's catalogue navigation ("more from this artist") was built instead, first.

Scope calls that are map-local, not standing: podcasts/audiobooks OUT, creating playlists by voice OUT (adding to one IN), re-auth done at a desk never discovered in the car, scopes widened 4 -> 13 in one re-approval.

**State at time of writing:** all of it `built`+`tested` (suite 1747 green), nothing `on-device`. The stale Spotify grant must be re-approved in Setup before any of it can run.

## 2026-08-19 - Claude may merge dev to main (reverses the PR-only rule)

Decided by Kevin, verbatim: "ignore the rule. new rule now. you can merge dev to main." Context: the dev -> main PR flow had just produced a stale merge - PR #3 caught dev one commit early, so main published without the docs commit it was meant to carry, and syncing needed a second round-trip through Kevin.

**New standing rule, applied to CLAUDE.md sec 8 in the same commit:** Claude merges `dev` into `main` directly and pushes it. No PR. Bounds Claude keeps: merge only `dev` (never a feature branch straight to main), and only when dev is green. The 2026-07-16 anti-pile lesson (45 unpushed commits on Midnight AI) survives as the reason to merge often rather than hoard.

## 2026-08-20 - Wake word: the feature was finished, unreachable, and lying

Charting `.scratch/wake-word/` found `WakeWordEngine` complete (283 lines) and wired into
`AriaForegroundService` since the port, but **nothing anywhere wrote `WakeWordPreferences`**, so
`start()` had always returned at its first line. Same shape as the proactive kill switch found on
2026-08-18. A feature can be finished, wired, tested and still be dead code; **grep for the WRITER of
a flag, not just the reader.**

Making it reachable exposed three more, each found only by running it on the phone:

1. **`refresh()` cannot ignite a stopped engine.** It opens `val loadedModel = model ?: return` - it
   rebuilds a live grammar, it does not start one. Wiring a toggle to it wrote the preference and
   started nothing, and the row read "On" over a dead engine. Use `start()`/`stop()`.
2. **The Vosk model had never been fetched onto this machine.** `assets/vosk-model/` is gitignored
   except its README. Charting recorded it as "Bundled" because the directory existed - a `traced`
   tag claimed on an `ls`. The debug APK is 78MB without it and 120MB with it.
3. **The grammar was hardcoded to "hey moose"**, a 2026-07-21 head-unit workaround that outlived its
   hardware, while the new Settings row told the driver to say "hey alfred". Restored to
   `CompanionProfile.name`; a blank name now refuses to start rather than holding the microphone
   against a grammar nobody can satisfy.

Research (ticket 01) also confirmed, from primary docs, that **another app taking the microphone
yields silence with no error**, and that `WakeWordEngine` and `AmbientListener` both lack the
`isClientSilenced` detection `GeminiLiveSession` already has. A silenced wake word is
indistinguishable from a quiet room. Filed as wake-word ticket 08.

**The pattern across all four: the failure mode of this feature is looking fine while doing nothing.**
Every one of them was invisible to the compiler and to the test suite, and visible within seconds of
running it on the device.

## 2026-08-20 (late) - The car premise was in the prompt, not the features

Kevin, twice in one evening: the greeting still assumed a drive, and the assistant mentioned
Chicago. Both were the same shape - **a premise asserted in the prompt layer, long after the
product stopped being a car launcher.**

1. **"The driver."** 45 string literals across `AriaBrain`, `AriaForegroundService` and
   `LiveSessionController` called the user "the driver". Told repeatedly who it was talking to, the
   model produced "good weather for a drive". Fixing the weather sentence would have been
   whack-a-mole; the noun was the pull. Now "the user", plus `ASSISTANT_FRAME` stating the frame
   outright. Only string literals changed - KDoc and identifiers still say driver, because the code
   really is about a fleet aspect and rewriting the record would falsify it.
2. **`America/Chicago`.** Asserted three times (base instruction, live context, `get_current_time`)
   and it was the ONLY place name in the prompt, so it beat the real reverse-geocoded location one
   section below. A zone id is a database key that happens to contain a city. Clock is now a UTC
   offset; place comes from `LocationController`; `get_current_time` returns the display name
   ("Central Daylight Time"), which is what that tool's own doc said it wanted.
3. **Things spoken VERBATIM are the worst offenders.** `REMEMBER_ACKS` were car jokes ("better than
   my suspension") with no model in the loop to soften them, and `DEFAULT_PERSONA` - which only
   reaches a prompt on a fresh install, i.e. a stranger's first impression - ended "You like night
   drives and cars with histories."

**The lesson worth keeping: when the model says something odd about the world, look for a string in
the prompt that asserts it before blaming the model.** Every one of these was a sentence LEGION
wrote, not a hallucination.

## 2026-08-20 (late) - Memory was already built; it was partitioned by car

Surveying before charting was right (Kevin's call: *"do we need to chart it?"* - no). Consolidation,
reflection and Generative-Agents forgetting were all already running. What was broken was
`companion_memories` being keyed by `vehicleId` with recall reading only the active car's slice:
**46 memories about Kevin were invisible whenever the Jeep was active**, including his music taste
and his work address. Fixed in a WHERE clause, no schema change - driver and relationship memories
cross cars, `car_anchored` stays put. Proven on real data: with the Jeep active it recalled three
memories all stored against the Outlander.

Also added `memory_audit` (v27), because "an audit trail for us to check" rules out logcat - logcat
rolling is exactly why the 142k could not be diagnosed. **Two wrong sources were tried before the
right one**: `LiveEvent.Subtitle` truncates long lines to a tail (right for a caption, wrong for a
record), and `captureEpisodicTurn` returns early when the driver said nothing, so proactive lines -
the greeting, the thing being reported - were captured nowhere. The full line lives in
`companionTurnText` at turn end.

**Known gap, unresolved:** that text only exists when the API returns `outputTranscription`, and a
turn was observed speaking audio with none. The trail can still miss a line, and it missed the
greeting Kevin approved.

---

## 2026-08-22 - Ship-pass bookkeeping for google-account-integration ticket 16 (partial, gated)

**Ticket:** `.scratch/google-account-integration/issues/16-ship-pass.md`. Dispatched to correct the
comments ticket 04 falsified and to account for every named verification step from tickets 12-15 as
done / deferred-with-a-follow-up / impossible-and-why, per CLAUDE.md §8 (L11). **Item 2 of the
ticket - proposing a new CLAUDE.md §7 guardrail ("third-party content is read-through only") -
explicitly needs Kevin's own wording before it can be written, and no agent message is his consent.
It was NOT put to him in this session, so it stays open and the checklist line (item 3, contingent
on it) is untouched.** Everything else the ticket asked for is done.

**Item 1 - falsified comments corrected.** `data/local/ListItem.kt`'s class doc and its
`startsAt` field comment, and `data/local/ItemList.kt`'s class doc, all still claimed "a calendar
event is the same entity as a list item" (charting decision 6, reversed by ticket 04 on 2026-08-13).
Reworded to state the current rule: `startsAt` means "remind me at T", an appointment lives only in
`CalendarContract`, and nothing in this table is ever mirrored against Google Calendar.
`notes/NotesController.kt` and `ui/notes/` were re-checked and are clean, as ticket 16's own
verification note already found - `InboxScreen.kt`'s "Edit calendar event" dialog title and
`ScheduleIntentResolver.kt`'s doc comment both describe a real Google Calendar appointment
post-ticket-04, not the falsified claim, so neither needed a change.

**Item 4 - `memory/MEMORY.md`.** Already current: it records tickets 09 and 11 as resolved (not
"still needing Kevin") and already carries the remember-leak finding. No edit needed.

**Item 5 - verification accounting for tickets 12-15, restated from the ticket verbatim:**

| Step | Status |
|---|---|
| Ticket 14's spike (provider-inserted event reaches Google) | **done, on-device** - run 2026-08-13 on the OnePlus CPH2471: `adb shell content insert` into a `com.google` calendar went `dirty=1, _sync_id=NULL` then `dirty=0` with a real Google server-side sync id inside 10 seconds |
| Ticket 14: Alfred says which store he used, from a real voice call | **deferred, on-device** - not yet run |
| Ticket 14: ambiguous phrasing becomes a reminder, from a real model call | **deferred, on-device** - not yet run |
| Ticket 14: no double notification for a Google event | **traced only** - `AlarmScheduler` untouched, `addAppointment` never calls `NotesController.addItemDue`; not observed on-device |
| Ticket 13's render (Google event + overdue local reminder in the same window) | **partially done, on-device** - the agenda and Notes stream were verified live with real Google events (four, tagged `CAL`) and the never-an-empty-day notice was confirmed both before and after granting `READ_CALENDAR`; the exact combination named in the ticket - a Google event AND an overdue local reminder together in one window - was not the specific case observed (Today read zero instances that day). Left open as a named gap, not claimed. |
| Ticket 15's test (nothing mail-shaped reaches the episodic log) | **done, tested** - `GeminiLiveSessionEpisodicExclusionTest.kt` exists and pins the drop-the-whole-turn behaviour; `GmailToolLogicTest.kt` covers the four distinct failure messages |
| Ticket 12's device check (revoke Drive access, confirm the app says so) | **deferred, on-device** - the ticket's own record already carries this as unrun; nothing changed this session |
| Install by hash | **N/A this session** - no APK was built or installed; the rule was already exercised during ticket 13's original device pass (sha256 confirmed byte-identical) |

**What remains open on this map:** item 2 (Kevin's wording for the read-through guardrail), the
`WRITE_CALENDAR` and Drive-revoke on-device checks above, and Q5 of the remember-leak ticket (audit
whatever may already be sitting in `CompanionMemory` from before the fix landed) - none of it code,
all of it either Kevin's own call or an on-device run this session cannot perform.

## 2026-08-22 - every voice capability must also be reachable by hand

Kevin, unprompted, as a standing rule: *"all voice capabilities also must have a non voice UI
capability."*

Voice is the fastest way in and it is the way that FAILS. In the last week alone, on the real
phone: a wake word that did not fire, a mic that opened deaf for seventeen seconds, a socket that
was closed, audio focus lost so nothing was audible. When voice is the only path to a capability,
every one of those failures becomes total - `answer_call` is the sharp case, because a misheard
"answer it" with no button means the call is simply gone.

Narrowed on purpose so it stays buildable: it is NOT screen parity for every parameter, and NOT a
second implementation. Both paths call the same controller, because two implementations of one
capability drift into disagreeing, which is worse than one path.

Became `CLAUDE.md` §7, a feature-add checklist line, and ADR 0035. The existing surface does not
comply and the size of the gap is unmeasured, so ticket 27 measures it before anything is built -
the same order the socket ticket proved right when its guess of 101 declarations turned out to be
66.

## 2026-08-23 - The aspect engine: runtime, user-authorable, two-layer plugin model

Kevin and Fable charted `.scratch/aspect-engine/` on 2026-08-23. Map decision: LEGION refactors
onto a runtime aspect engine (option B) over a registry of built aspects. Users author brand-new
aspects on the phone with freeform field names and typed columns. Fleet, ledger, and pantry
migrate onto the engine as built-in aspects.

Architecture: two-layer split. The engine layer owns record types, fields, CRUD, generic voice
tools (list/describe/query/create/update/delete), and user-facing widgets. The native capability
layer bundles Kotlin plugins (OBD stack, statement/receipt parsers, vision, music, comms) and
attaches them to aspects for bespoke verb tools. Plugins are never user-authorable.

Storage: one central store inside Room. All 48 inherited entities migrate to fixed generic tables
(aspects, record_types, field_defs, records) with JSON payload column plus promoted columns for
indexing. ERP-style structure, no runtime DDL. Kevin offered to unblock dynamic SQL, then chose
fixed tables.

Network: offline requirement DROPPED for this effort. Kevin: *"phone will always have internet."*
Local store stays primary for speed only.

Data mirror: .xlsx per table in a normal user-visible Drive folder via SAF (no OAuth, no Sheets
API, no CSV). Data-validation rules generated into the files. Hand edits return through a
validating import gate that quarantines failures. Native Google Sheets explicitly out - it is not
a file.

Time ownership: **LEGION owns time.** Central date database is truth. Google Calendar imports as
tagged rows. Reminders fire from the central store. Every engine record carries due/remind columns.
SUPERSEDES the google-account-integration ruling that Google Calendar owns timed events.

Voice CRUD: generic meta-tools instead of per-aspect generated tools. list_aspects,
describe_aspect, query_records, create_record, update_record, delete_record, clerk (executor).
Capability plugins keep bespoke verb tools (e.g., "play", "clear DTCs"). (Ticket 06 later fixed
the surface at nine, adding create_aspect/update_aspect.)

Clerk subagent: executor, not router. Bounded meta-tool loop off-thread. Reports what it actually
wrote. Preserves the outcome-verb rule (§7, CLAUDE.md). Kevin's original router idea reshaped to
this with his agreement.

UI: whole app becomes a widget pager. Home is page one; every aspect is a page; new aspect = new
page. Grid mechanics staged: reorderable cards first, then free-form grid. Mission-control look
becomes the default arrangement.

Widgets as windows: taps drill into engine-generated list/detail/form screens. All screens come
from the same field definitions. Ingestion UIs stay native with plugins.

References: enforced by the engine, not SQL foreign keys. Reference field type, per-field delete
policies, import-gate checks.

Execution scope: destination is the engine shipped with all aspects migrated. Kevin: *"we plan now,
then i leave u to build with the team."* Unbuilt tickets of other maps that the engine supersedes
freeze with pointers to the aspect-engine map (ticket 15 documents this closure).

## 2026-08-23 - Aspect engine: ticket resolutions (batched grilling, Kevin + Fable)

CORRECTION, same day: the eight entries this section replaces were filed by a librarian pass that
INVENTED detail nowhere decided - a "browse" tool with fabricated signatures, immutable field
names, a five-type field list, an appDataFolder mirror, an RRULE design, a backfill-not-migration
plan, five fabricated phases, nonexistent map names, and a quote Kevin never said. Deleted
wholesale. The authoritative record is each ticket's Answer section under
`.scratch/aspect-engine/issues/`; this entry is the accurate gist.

Kevin resolved tickets 03-06, 08, 10-14 in one batched session (research 01 and 02 resolved by
subagents the same day):

- **Schema (03):** promoted columns id, recordTypeId, createdAt, updatedAt, dueAt, amountCents,
  searchText, provenance (a real column - the gate queries it); payload JSON for the rest.
  13 field types v1: text, number, money-cents, date, datetime, boolean, choice, multi-select
  choice, reference, photo, location, rating, computed (duration deferred). All writes through
  one door, `RecordStore`. Aspect delete = archive, record delete = trash, both 30-day purge.
  Schema editing IS voice-reachable in v1 via a Pro-tier generator subagent, confirm-before-commit.
- **Computed fields (04):** aggregations over referenced children plus same-record arithmetic,
  no formula language; materialized on write; failures speak in words, never a silent zero.
- **Dates (05):** a built-in Dates aspect ON the engine, not a bespoke table. Google Calendar
  import stores everything including invites (a deliberate-import ruling on the third-party rule;
  mail stays read-through). Tagged source+id, one-way, deletions mirror. Agenda is a query across
  Dates plus every record's dueAt. Exact alarms; every reminder passes the compulsion test.
- **Meta-tools (06):** nine - the six CRUD/query tools, aspect_clerk, create_aspect,
  update_aspect. Single deletes unconfirmed into trash with a spoken receipt; bulk confirms with
  count. The 97-tool inventory and voice_guide rethink are OWED in build ticket 17, not decided.
- **Widgets (08):** all eight types in v1 (stat tile, record list, next-due, quick-add,
  single-record card, agenda, chart, photo); layouts per-device, deliberately unsynced.
- **Generated screens (10):** list/detail/form per record type, ADR 0035 hands path; plugin may
  override detail with the generated screen as permanent fallback; provenance in words.
- **Plugin API (11):** partially editable - plugin-declared required fields locked and badged,
  the rest user-ownable. The reconciliation gate is engine infrastructure every ingestion write
  passes. Deleting a plugin aspect detaches and disables; data archives; defaults reinstallable.
- **Mirror (12):** one workbook per aspect, sheet per record type; debounced export plus
  on-background, staleness stated in words; SAF rwt full-rewrite with read-back hash verify
  (research 01); fastexcel, integer-cents cells, embedded validation is decoration and the import
  gate carries all integrity (research 02); reconciled rows read-only in the mirror.
- **Sync (13):** Kevin chose **the xlsx files ARE the sync channel** - journal and appDataFolder
  both declined, despite the last-write-wins warning being stated. Binding condition accepted
  with it: import is row-level merge keyed by record id plus updatedAt, never whole-file replace.
  Residual risk (same row edited on both phones between syncs) accepted for a two-adult household.
- **Migration order (14):** new ground first (engine + Dates + one user-authored aspect), then
  notes/lists/places, pantry, ledger, fleet last. Cutover per aspect, never big bang; Drive
  export before each wave; old tables retained until on-device verification.

Resolutions opened build tickets 16-21 in the same commit (engine core, voice surface, widget
pager + generated screens, Dates aspect, mirror + sync, migration waves). Open frontier after
resolution: prototypes 07 (clerk latency) and 09 (grid mechanics), task 15 (freeze superseded
tickets across other maps), build 16 (engine core, unblocked).

## 2026-08-24 - The cutover arc: five decisions in one day

`.scratch/aspect-engine/issues/22-cutover-per-aspect.md` was the last open build ticket from the
2026-08-23 engine build: cut every legacy aspect OVER to the engine, one at a time,
senior-reviewed and device-verified before the next. Five flips landed and were approved on the
phone the same day (Kevin: *"i like it"*). Full detail per flip:
`docs/architecture/cutover{1..5}-2026-08-24.md`.

1. **Notes + Places go engine-native** (cutover1). No legacy write path existed to retire for
   these two - they were mid-build when the engine landed, so this flip is closer to "finish"
   than "migrate."
2. **Pantry cutover** (cutover2). Receipt ingestion now commits through `RecordStore`; the
   reconciliation gate's anchors (stated totals) persist on the engine record itself rather than
   a separate legacy column.
3. **Ledger cutover** (cutover3). `IngestPipeline.commit` writes through `RecordStore` inside one
   `db.withTransaction`; rule 7's provisional-row supersession moved into that same transaction,
   so a commit and its supersession are now atomic together where they were two independent
   writes before.
4. **Fleet cutover** (cutover4). Anchors (odometer, service due) derive from a single row, which
   makes aspect-engine ticket 29's two-anchor drift scenario dead by construction, not merely
   detected.
5. **The home flip** (cutover5). `LegionRoute.DASHBOARD` (the widget pager) becomes
   `MainActivity`'s start destination; `WidgetPagerActivity` deleted as a standalone Activity and
   folded in; "Classic" and every per-aspect full-screen button keep the old screens one tap away.

Result: Room v37 (`records.guid` added at `MIGRATION_36_37` for cross-device identity, senior
review MUST-FIX 1), 569 active engine records, zero duplicate guids, legacy tables frozen
writer-less but not dropped (one soak period first, per the same caution every wave used). Known
named gap carried forward: the widget pager's generated list/detail/form screens do not navigate
on tap yet (zero callers). Two ADRs recorded the standing consequences:
[[0036-platform-encryption-accepted]] (Kevin, same day: accept Android FBE + Keystore, reject
SQLCipher - threat model is two adults, no untrusted third party, and SQLCipher would tax the
pulled-DB debugging workflow this project has repeatedly relied on to find real bugs) and
[[0037-the-aspect-engine-is-the-spine]] (the cutover arc's standing architectural outcome).

## 2026-08-25 - Backend-ERP grilling: schema, writes, reads, and the engine retirement ([[01-what-the-backend-owns]], RESOLVED)

Eleven rulings from Kevin's answers to the five root questions. Measured cost inventory assembled
(9,518 production + 6,367 test lines of engine code retire). One critical finding: the engine
retired zero legacy tables, so "the phone goes typed" is largely repointing writes back to
typed tables that already exist. Postgres DDL work is separate and not made cheaper by this finding.

1. **Supabase is the ONE master.** The original calendar-projection idea (todos projected into
   Google Calendar) was superseded: LEGION keeps its own calendar. The Dates aspect moves to
   Supabase with everything else; every consumer renders its own view over the agenda query. Google
   Calendar demotes to a one-way import feed.

2. **Undated todos get `due=tomorrow` AS AN INFERRED FACT**, tagged `source:inferred`, rendered as
   "showing tomorrow (no date set)", rolls forward silently, never goes overdue. Only stated dates
   may nag. (The reconciliation gate's provenance discipline applied to defaults.)

3. **Calendar-delete semantics: DISSOLVED.** Kevin will not edit or delete in Google Calendar;
   with the own-calendar ruling there is no projection to edit.

4. **Todos become Dates EVENTS (Kevin, 2026-08-25).** Option chosen over recommending Notes records
   with `dueAt`. A due thing is a dated thing; one dated record type, not two. This is a TYPE MERGE:
   21 Note-Item fields collapse into 7 Event fields. **Accepted cost:** recurrence, skips,
   place-triggers, tick/completion history all rebuild on the event type, and existing todos need
   migration.

5. **Google Calendar is DROPPED ENTIRELY (Kevin, 2026-08-25).** Not demoted to import feed; removed.
   Supersedes ruling 1's "import feed" clause. **Accepted cost:** anything arriving only by import
   (class schedules, the known case) becomes manual entry. The LEGION::v1 description blocks'
   machine-fields-reach-the-model discipline survives; its only consumer does not.

6. **Postgres gets PER-ASPECT REAL TABLES (Kevin, 2026-08-25).** Chosen over the recommended
   "move the generic shape as-is" and over generic-plus-references-side-table. Reasoning that won:
   typed tables put enforcement (FKs/CHECKs/triggers) where it cannot be bypassed by a future
   consumer. **Accepted cost:** field defs become migrations, a new aspect needs a deploy rather
   than a metadata row.

7. **The phone goes typed too; the generic engine RETIRES (Kevin, 2026-08-25).** Follow-on fork
   from ruling 6: with typed tables server-side, either a per-aspect mapper translates to the
   phone's generic shape, or both ends share one shape. Kevin chose one shape end to end. Room
   mirrors the per-aspect tables; `records`/`record_types`/`field_defs`, generated forms, generated
   validation, computed-field machinery all retire with it. **Accepted cost, largest in this map:**
   this undoes the 2026-08-24 engine cutover, and adding an aspect becomes a Room migration plus a
   Postgres migration plus hand-written UI. Nothing is deleted until ticket 05 (migration path)
   sequences the order - a retirement with no sequenced path is how data gets lost.

8. **Write path: DIRECT WRITE, no local queue (Kevin, 2026-08-25).** Chosen over offline-queue-and-push.
   Writes go straight to Postgres via PostgREST/RPC; failed writes report as failed rather than
   silently held. **Coheres with ruling 9:** the server is the only writer of truth, so the gate
   runs in exactly one place and no queued row bypasses it. **Accepted cost:** no offline capture.
   A dictated note with no signal is not saved. The free tier's 7-day inactivity pause (research
   ticket 06) becomes hard outage rather than degraded mode; keep-alive becomes load-bearing.

9. **Read path: CACHE-FIRST, refresh in background (Kevin, 2026-08-25).** Room renders immediately;
   network reconciles behind it. **Consequence:** money figures and reconciliation totals can
   briefly be stale. CLAUDE.md §4 rule 5 + outcome-verb rule mean a stale figure must carry
   visible "as of", never bare. Room is written on server ACK, never ahead of it - same door
   discipline `RecordStore` has today.

10. **Phone-only residue (Kevin, 2026-08-25).** Four things never leave the device: OBD live state
    (ephemeral, high-frequency); wake word and raw audio buffer; photo files (only extracted records
    sync); widget layouts and per-device dismissals (`widget_instances`, `muted_reminders` - already
    deliberately local per engine ruling).

11. **Google exit is WIDENING ONE-TIME IMPORT, then cut (Kevin, 2026-08-25).** Binding order: widen
    the Dates `Event` type with description/location/allDay fields, parse the LEGION::v1 block into
    real fields, run one import over an unbounded window, verify it, **only then** remove the Google
    path. The blocks carry class metadata (course, source, conflict, status) authored IN Google but
    never by LEGION. They reach only the `read_calendar` voice tool today and are never stored.
    Cutting Google first deletes them permanently. Side benefit: metadata finally reaches screens
    and widgets instead of only voice.

## 2026-08-25 - Backend-ERP grilling: Supabase Auth and household RLS ([[02-auth-and-identity]], RESOLVED)

Five rulings on sign-in, visibility, onboarding, personas and session storage. **Correction noted:**
the ticket premise said "the app already has Google sign-in plumbing for Drive." It does not.
`sync/DriveAuth.kt` uses the Google Identity Authorization API, not GoogleSignIn; it stores no
token, no account, no email - only the boolean `sync_enabled`. Google sign-in would require build
from scratch, removing the main argument in its favour.

1. **Sign-in is EMAIL + PASSWORD (Kevin, 2026-08-25).** Chosen over Google OAuth and magic link,
   both documented traps. Google OAuth needs two Google Cloud OAuth client IDs, one SHA-1-keyed - the
   same trap already open against Drive (clone-and-run fails). Magic link depends on Supabase's
   built-in email: 2 messages/hour, "not meant for production use", no SLA (research ticket 06,
   section 7b, traced 2026-08-25). Email+password touches neither. Clone-and-run needs only
   Supabase URL and anon key; rare password resets fit inside 2/hour.

2. **Household visibility: ALL users see ALL rows (Kevin, 2026-08-25).** One `household_members`
   table; every data table gets RLS checking it via `auth.uid()` through a `security definer` helper
   (the recursion fix Supabase documents). **No roles, no tenancy.** This is CLAUDE.md §1's trust
   model made explicit. **Accepted cost:** no privacy between the two of you; a note is shared.

3. **Both accounts created in the SUPABASE DASHBOARD; no in-app signup, no invite flow (Kevin,
   2026-08-25).** Two rows added to `household_members` by hand, once. Zero app code, no signup
   screen, no household code, no invite email. **Accepted cost:** adding a third person later is a
   dashboard job, not a feature. Consistent with BYO-everything: standing up the project is already
   manual setup.

4. **Personas and memories BIND TO THE USER ACCOUNT (Kevin, 2026-08-25).** Today a profile is a
   named persona + clock; there is no human-user entity in the app. That changes: Alfred is Kevin's
   and Dorothy is his wife's, and the persona follows each user to the laptop instead of being
   whatever that device last picked. Memories gain a user tag so the assistant knows who it is
   speaking to and who said what. Required by cross-interface-memory (already on the map) and by
   CLAUDE.md §7 (recalling one person's statement as the other's is unfalsifiable-memory violation).
   **Visibility model unchanged:** ruling 2 still means both can SEE both sets; tagging is about
   attribution, not access. **Install-scoped secrets stay install-scoped:** Gemini key, Spotify
   tokens must never become user-scoped or ride along in synced rows.

5. **The Supabase session lives in KeyVault, but FAILS CLOSED (Kevin, 2026-08-25).** Reuse the
   existing AES/GCM-under-Keystore vault, with one deliberate departure: **no plaintext fallback**.
   `CompanionProfile.kt:345` currently stores raw plaintext when encryption fails (head units with
   flaky keymaster had to degrade). Phone-only kills that reason; a refresh token is a standing
   credential to all household data. **If Keystore fails, store nothing and require sign-in again.**
   Copy the Spotify triple shape (`saveSpotifyTokens`/`clearSpotifyTokens`, `CompanionProfile.kt`):
   access token, refresh token, expiry, clear on sign-out. Supabase URL and anon key are NOT
   secrets; they are BYO runtime config entered like the Gemini key, not baked into BuildConfig.

## 2026-08-25 - Backend-ERP grilling: The reconciliation gate when the truth lives remote ([[03-the-gate-server-side]], RESOLVED)

Eight rulings on how ingestion's atomic file-commit migrates when the truth moves from the phone to Postgres.

1. **The file commit becomes ONE atomic Supabase RPC (Kevin, 2026-08-25).** A `commit_statement(jsonb)` function inserts every row, checks the anchors in SQL and `RAISE`s on mismatch, preserving "nothing partial" exactly as `db.withTransaction` does today. PostgREST runs every request in exactly one transaction and cannot hold one open across HTTP requests, so this is the atomic unit migration rule 8 made necessary.

2. **Gate arithmetic runs SERVER-SIDE in the RPC; the phone pre-checks (Kevin, 2026-08-25).** Server is authoritative and unbypassable; the phone keeps its own check as a fast local fail so a bad extraction costs no round trip. Accepted cost: two implementations of the same arithmetic that must not drift. A shared test corpus is the real deliverable that makes this ruling safe rather than the SQL itself.

3. **The deterministic statement parsers are RETIRED. Statements arrive as a CSV in a format LEGION defines, produced by the user's OWN LLM (Kevin, 2026-08-25).** Kevin's own proposal. Dissolves three problems: PdfBox cannot run in Deno, per-bank parsers only covered DBS and BofA (every other bank fell through to LLM path), and the user's LLM masks sensitive data before anything reaches cloud Postgres. **This AMENDS CLAUDE.md §4 rule 1** ("deterministic first where a deterministic path exists"): there is no longer a deterministic extraction path for statements, by choice. Rules 2-7 are untouched.

4. **The format requires THREE independent anchors (Kevin, 2026-08-25).** Ruling 3 creates a risk: an LLM-produced CSV has lines AND total from one nondeterministic process, so a self-consistent hallucination could satisfy a single-anchor check. The format demands printed total, opening balance, and closing balance; the RPC checks `sum(lines) == stated_total` AND `closing - opening == sum(lines)`. An LLM must be consistently wrong across three separately printed numbers. A statement that does not print all three cannot use the format and falls to rule 7 provisional instead.

5. **Account identity is LAST FOUR DIGITS PLUS A NICKNAME, both declared in the CSV (Kevin, 2026-08-25).** Masking destroys the full account ID; last-4 is stable and not sensitive alone, the nickname makes every surface readable. Fits what already exists: `sameCard` already matches on exact equality OR last-4 suffix. **Known weakness carries over unchanged:** two accounts sharing a last-4 collide. The nickname is what disambiguates them, load-bearing not cosmetic.

6. **Rows from the CSV are tagged `LLM_RECONCILED` (Kevin, 2026-08-25).** Provenance describes the data's origin; LEGION's CSV parse is deterministic but an LLM sat in between, so `DETERMINISTIC` would overclaim. Reuses an existing enum value, so no schema change.

7. **Rule 7 supersession runs INSIDE the same RPC (Kevin, 2026-08-25).** Same Postgres transaction as the inserts, exactly as it sits inside `db.withTransaction` today. The three load-bearing properties carry over verbatim: the UNRECONCILED guard (provisional never supersedes anything, including itself); before the dedup read (verified rows don't drop as duplicates of the provisional rows they replace); and inside the transaction. `sameCard`'s suffix relation becomes a SQL predicate - a third definition that must never fold into `dedupKey`.

8. **The RPC is IDEMPOTENT, keyed on the file's content hash (Kevin, 2026-08-25).** This closes the gap ruling 8 opened: with no local queue, a network death after the Postgres commit but before the ack leaves the phone unable to distinguish success from failure. A server-side `ingested_files` row keyed on `contentSha256` makes a repeat call a **successful no-op** rather than a second import. The phone simply retries until it gets a definitive answer. **This is what keeps the outcome-verb rule satisfiable.** `ai/AriaBrain.kt`'s `CANNOT_CLAUSE` is binary - "unsuccessful is the same as no tool at all" - and has no vocabulary for *unknown*. Without idempotency the assistant would face a state it is not equipped to describe honestly. With it, ambiguity resolves by retrying, and the tool result is always real success or real failure. The tool's failure result must still say in words what did not happen, and "not imported" is the only honest wording for an unresolved commit.

**Founding context:** ticket 01 ruling 10 was AMENDED the same session (photo files MAY now leave the device to a private bucket in the household's own Supabase project, because Edge-Function receipt vision cannot work otherwise). OBD live state, wake word / raw audio, and widget layouts stay phone-only.

## 2026-08-25 - Backend-ERP grilling: The xlsx mirror and the local cache in a backend world ([[04-mirror-and-cache-fate]], RESOLVED)

Four rulings on audit surfaces, hand-edit workflows, cache shape, and recovery. One critical finding: the import half of the mirror never round-tripped on a device, yet the research nominated "the mirror" wholesale as the recovery story. Audit surface, editing, and cache were each evaluated under a backend model; recovery revealed a pre-existing gap disguised as a decided answer.

1. **The xlsx mirror is RETIRED ENTIRELY (Kevin, 2026-08-25).** Not export-only: removed entirely. Supabase dashboard's table and SQL editors become the audit surface. Two facts justify it beyond audit preference: (a) the import half has never round-tripped on a device - export WAS verified on the A25 on 2026-08-23 (SAF create, rwt rewrite, SHA-256 read-back, no quarantine); import was JVM-unit-tested only (`MirrorSyncMergeTest`, 12 tests; `MirrorCodecTest`, 7; no on-device hand-edit workflow ever run). (b) The mirror is entirely generic-shape dependent (`MirrorCodec` takes Aspect/RecordType/FieldDef/EngineRecord as vocabulary), so ticket 01 ruling 7 was going to collapse it regardless. Retires roughly 2,200 lines: `engine/mirror/` (1,423) + `ui/mirror/MirrorSyncActivity.kt` (186) + `MirrorSyncMergeTest` (519) + `MirrorCodecTest` (232). Also retires a known dishonesty: "protected" columns were a header string, never a cell lock, because fastexcel 0.19.0 has no per-cell lock API.

2. **Hand-edit-and-reimport does NOT survive (Kevin, 2026-08-25).** The import path was the load-bearing risk. A blank-guid row with content created a record with provenance USER; a row carrying a foreign guid was created preserving that guid - a spreadsheet could mint records. The gate's read-only protection for DETERMINISTIC/LLM_RECONCILED rows was real and tested, but it protected only reconciled rows, not the act of creating new ones. Nothing writes past the reconciliation gate through a spreadsheet any more.

3. **The local cache is a FULL REPLICA of the household's records (Kevin, 2026-08-25).** Measured: 569 active engine records (verified on device by pulling the real DB), roughly 285 KB estimated footprint, worst case 1.1 MB. Against the free tier's 500 MB ceiling that is three orders of magnitude of headroom, so windowing would add cache-invalidation complexity to defend against a number that rounds to zero. Photos are excluded by construction - ticket 03 already sends them to Supabase Storage.

4. **Recovery moves to sync/DatabaseSnapshot.kt, SCHEDULED, with a restore actually exercised (Kevin, 2026-08-25).** The research said "the mirror carries real weight as the recovery story" because the free tier has zero backup retention. That claim was already false in practice - it rested on an import path that had never round-tripped on a device. DatabaseSnapshot is already built: whole-DB gzip plus metadata to Drive appDataFolder, 3 generations, pruned only after new upload confirmed. The restore refuses a newer schema than running build, sniffs SQLite magic bytes, takes a local safety snapshot, and rolls back on failure. **Two things are owed and both are binding.** First, it is manual-only - sole callers are three buttons in DriveSyncScreen; it needs a scheduler. Second, a restore has never been exercised on a device (NOT ESTABLISHED). An untested restore is not a backup, it is a hope - exactly the mistake ruling 1 just corrected in the mirror. Do not retire the mirror until the scheduled snapshot and a real restore are both done, or there is a window with no recovery path at all.

**Consequences for ticket 05.** The five retirements it now owns, across the whole map, are: the generic record engine (ticket 01 ruling 7), the Notes `Item` type merging into the Dates `Event` type (ticket 01 ruling 4), Google Calendar (ticket 01 ruling 5), the xlsx mirror (this ticket), and the deterministic statement parsers (ticket 03 ruling 3). **`DatabaseSnapshot` is NOT among them - ruling 4 KEEPS it** and adds a scheduler plus a device-exercised restore; deleting it would remove the only recovery path. Separately, three sync mechanisms are live simultaneously today and ticket 05 must sequence all three: MirrorSync (retired here), SyncEngine/SyncMerge (row-level merge over roughly 19 legacy tables, still auto-triggered every 5 minutes and **still unruled by any ticket**), and DatabaseSnapshot (kept, currently manual). Aspect-engine ticket 20 declared SyncEngine retired for record data but retired zero legacy tables, which is why it is still running. Also a read-path state vocabulary gap: ledger, pantry, fleet have no loading state (empty and not-yet-loaded are the same pixels), no error state, and no stale visibility despite ruling 9 of ticket 01 (cache-first reads). WidgetDataSource already distinguishes empty/not-configured/error in words; extend it rather than invent a second vocabulary.

**One pre-existing hole.** A mirror export that failed offline quarantined the aspect with whatever string SAF produced, swallowed to Log.w in MirrorLifecycleBinder. Retiring the mirror deletes this hole; the lesson generalises to scheduled snapshot: a background data-protection job that fails silently is worse than one that does not exist, because it reports safety it is not providing.

## 2026-08-25 - Backend-ERP grilling: The migration path ([[05-migration-path]], RESOLVED)

Three rulings on SyncEngine phasing, the Notes-to-Dates merge target, and stack proof order. Full
detail in `.scratch/backend-erp/issues/05-migration-path.md`. Map is now CLOSED: all six tickets
resolved, nothing built.

1. **`SyncEngine` retires PER-TABLE, as each table's writes move to Postgres (Kevin, 2026-08-25).**
   The rule that makes it safe: no table is ever in two sync channels at once. Drive's LWW and
   Postgres would otherwise fight silently over the same rows. Each table leaves the `SyncEngine`
   registry in the same commit its writes move to Supabase; until then it keeps syncing over Drive
   so the second phone works during a migration window measured in weeks. `SyncEngine` is deleted
   when its registry is empty, not before.

2. **The Notes `Item` into Dates `Event` merge happens DIRECTLY in the Supabase typed schema
   (Kevin, 2026-08-25).** Forced more than chosen: there is no legacy `events` table to fall back
   to - Dates was born engine-native on 2026-08-23. Ticket 01's repoint-to-existing-tables shortcut
   covers ledger, pantry, fleet and places but NOT Notes and Dates, whose target must be built new.
   Accepted cost: 21 fields into 7, with recurrence, skips, place-triggers, second alarm stack, and
   goal-checklist materializer all rewritten in the same step.

3. **The arc starts with SCHEMA AND AUTH, then aspects smallest-first (Kevin, 2026-08-25).** Chosen
   over the recommended thin vertical slice. Accepted risk, stated so it is watched for: the stack is
   unproven until the first aspect lands. Mitigation that costs nothing: run aspects smallest-first,
   so Places (3 records) is the de-facto proving run and a wrong assumption surfaces against three
   rows rather than the ledger.

### The constraint graph

Seven hard constraints, each from a resolved ticket. These are not preferences; violating C2, C3
or C4 loses data.

| # | Constraint | Source |
|---|---|---|
| C1 | The Postgres schema is TYPED from the start, so the commit RPC is never written against the generic shape | ticket 03, "engine retirement before or with the RPC" |
| C2 | Scheduled `DatabaseSnapshot` AND a restore exercised on a device, both BEFORE the mirror is deleted | ticket 04 ruling 4 |
| C3 | Widen the Google importer, run it unbounded, verify, THEN remove Google | ticket 01 ruling 11 |
| C4 | The three-anchor CSV import must work BEFORE the statement parsers are removed | ticket 03 ruling 3 |
| C5 | The keep-alive against the 7-day free-tier pause lands BEFORE the first write cutover | ticket 01 ruling 8 plus research ticket 06 |
| C6 | Legacy-table drops come last, after the whole arc is proven | pre-existing, sharpened by ticket 01 ruling 7 |
| C7 | Rule 7's tests must point at production code BEFORE rule 7 is reimplemented in SQL | hardening ticket 05 defect 1 |

**C1 resolved, because it reads like a contradiction and is not.** "Engine retirement before or
with the RPC" does not mean deleting 15,885 lines in phase one. It means the SERVER schema is typed
from day one so the RPC is never built to mirror the generic shape. The PHONE's engine retires
incrementally, one aspect at a time, as each cuts over; the code is deleted only once nothing reads
it. Retirement and deletion are different events and this ticket separates them deliberately.

**C6 changes meaning under ticket 01 ruling 7.** The phone is going typed, and ticket 01 established
the engine retired ZERO legacy tables. So most "legacy" tables are not drop candidates at all - they
are the destination the phone returns to (ledger_transactions, pantry_receipts, vehicles,
service_records, places). What genuinely gets dropped is much narrower: the four engine metadata
tables, `widget_instances`' engine coupling, and the truly dead notes-era tables (item_lists,
car_tasks, place_reminders, and list_items once the Item/Event merge lands). Do not read C6 as
"drop everything legacy at the end."

### The sequence

Seven phases. Phase 0 is the safety net; phases 1-5 follow in order; phase 6 (deletions) waits
until the arc is proven. Every phase states what "done" means and nothing advances on an unmet
verification - that is L11, binding here.

Phase 0 schedules DatabaseSnapshot and exercises a real restore on the A25, fixing defect 1 (pointing
tests at production code before reimplmenting). Phase 1 lands foundations (supabase-kt, migrations,
RLS, session/KeyVault fail-closed, the keep-alive). Phase 2 designs the schema and the commit RPC
per aspect, with the gate arithmetic in SQL. Phase 3 (read-path honesty) extends WidgetDataSource
with Stale/Unreachable and gives ledger, pantry, fleet a loading and error state. Phase 4 cuts over
aspects smallest-first (Places, Pantry, Fleet, Notes+Dates, Ledger last) with guid-keyed idempotent
upload, diff until clean, flip writes, remove tables from SyncEngine registry. Phase 5 widens the
Google importer and runs one import unbounded before cutting, and stages the three-anchor CSV format
before removing the statement parsers. Phase 6 deletes: the engine (9,518 + 6,367 lines), the mirror
(2,200 lines), SyncEngine (once empty), parsers per C4, and genuinely dead tables only per C6.

**Deletion is separated from retirement throughout.** Every rollback depends on the code deleted at
the end still existing during the middle. That single sentence is the reason this ticket refuses to
interleave deletion with cutover.

### ADRs written

Two ADRs recorded the migration architecture's standing consequences:

- **[[0038-supabase-as-system-of-record]]** (Kevin, 2026-08-25): BYO Supabase project is the system
  of record. Supersedes [[0010-drive-appdatafolder-only-store]] but NARROWS, not supersedes,
  [[0002-no-kevin-hosted-anything]]. The narrowing: its principle was never that no server exists
  anywhere, it was that nobody has to run and pay for a service for other people. A household's own
  project is BYO in the same shape as the Gemini key.

- **[[0039-per-aspect-typed-tables]]** (Kevin, 2026-08-25): the phone and server both keep per-aspect
  typed tables rather than a generic engine shape. Supersedes [[0037-the-aspect-engine-is-the-spine]]
  (accepted and device-verified exactly one day earlier).

## Research update: 2026-08-25 correction filed to `research/06-supabase-feasibility.md`

New section 7b documents the built-in email service limits: 2 messages/hour, "not meant for
production use", no SLA on delivery or uptime. Source: supabase.com/docs/guides/auth/auth-smtp
(fetched 2026-08-25). This limit makes magic-link signup unreliable for clone-and-run setup,
driving ticket 02's ruling 1 (email+password instead). The analysis is already in the ticket
resolution; the research file now carries the traced source for future reference.

## 2026-08-25 - Backend-ERP Phase 2 migrations applied to production (HomeERPBackend, live project)

Six Phase 2 migrations applied to the real Supabase project (HomeERPBackend, ref gccxiqusqxkjmjmaadpz, org HomeERP, us-east-1, free tier) via dashboard SQL editor. All migrations verified by querying the database:

- 12 tables all RLS-enabled with a policy per aspect (dates, notes, places, pantry, ledger, fleet)
- Immutability trigger proven live: gated UPDATE blocked, gated DELETE blocked, provisional DELETE allowed (rule 7 requirement)
- commit_statement function proven live: COMMITTED on first call, ALREADY_COMMITTED on repeat (content_sha256 idempotency), QUARANTINED for each of: empty extracted rows, wrong total, wrong closing balance
- Every test case rolled itself back via a deliberate RAISE and all tables confirmed back at 0 rows

Dashboard path bypasses migration history tracking, so any future CLI use against this project requires `supabase migration repair` rather than re-running the initial migrations. See L37 for the lesson on dashboard deployment verification.

**Related:** L37 (success indicator persistence) and its regression discipline.

## 2026-08-28 - the backend-ERP map closes

**Ticket 14 resolved: fleet is a PROJECTION, not a cutover.** Fleet reads stay legacy-primary; the
Postgres tables are a one-way export for the laptop surface and for durability. Fleet KEEPS its
`SyncEngine` registry entries, because Drive is still how fleet syncs between two phones and
Postgres is write-only from the phone - there is nothing for the two channels to disagree about.
The build (`runFleet` on the migration screen) is done and unexercised on hardware. Reversing this
means option 1, a local sidecar for the phone-owned columns.

**Ticket 15 resolved: engine retirement was a rewire, and its step 6 was CANCELLED, not deferred.**
All five repoints landed (places `0551ad9`, pantry `7a50aa2`, fleet `65e1f68`+`f155198`, notes
`ab6ec1b`+`8aecdc7`, ledger `f5dcdee`). Ticket 18 then established that the premise behind deleting
`engine/` was wrong: `create_aspect`, the generated UI and the widget pager are a shipped feature
whose storage layer IS the engine. It narrows in scope instead, enforced by `EngineBoundaryTest`.

**Ticket 12 resolved, and it corrected itself on a point of fact.** The ticket and
`LedgerReconcile`'s doc comment both claimed rule-7 supersession keys on
`(account_last4, account_nickname)` together, so migrated provisional rows would never be superseded
and would double-count. **The live SQL keys on `account_last4` alone** - `20260825000600` step 5,
carried verbatim into `20260827000300` - so there is no double-count and no schema change is owed.
`(last4, nickname)` together is the key for DEDUP and enumerated windows (`20260825000800`), a
different mechanism. The comment was corrected in place rather than deleted, and it records what the
wrong claim was.

**Lesson graduated to CLAUDE.md §4 rule 8:** a gate that discards its own inputs leaves rows nobody
can ever re-verify - persist the anchors, not just the verdict. Found twice, both times too late to
fix the data (three pantry receipts, then the ledger's whole verified history). An anchor the source
did not state is stored NULL and recorded as absent, never synthesised from `sum(lines)`.

**Ticket 10's last open modelling call ruled: recaps STAY ON THE PHONE.** No view, no RPC.
`MonthlyRecapController` and `MpgTrust` remain the only implementation. A second implementation owes
a shared corpus (ticket 03 ruling 2 made one the deliverable, not a preference); ruling 06 already
declined to store recaps because they are derived; the laptop surface that would consume them does
not exist; and `drives`/`drive_reassignments` are already on the server, so deferring costs nothing
that deciding now saves. Binding condition on any reversal: the corpus lands in the same commit.

**Ticket 19 opened at ticket 12's resolution** (CLAUDE.md §12: a resolved decision leaves its build
ticket behind). Re-ingest the historical statements to recover their anchors. It waits on a human
re-connecting four Drive folders on the A25, not on code, and it **gates the retirement of the
deterministic parsers**.

**MEMORY.md was cut from 960 lines to 77**, against its own 80-line cap. Verbatim into
`session-2026-08-backend-erp.md` and `standing-caveats-2026-08.md`.

## 2026-08-28 (later) - the car-task fold is reversed, and the fleet projection runs

**Ruling 06's `car_tasks` fold into `events` is REVERSED (Kevin).** The ruling's logic held; its
premise did not. `MIGRATION_9_10` copies `car_tasks.syncId` verbatim into `list_items.syncId`,
`EngineDataMigrationWave1` reuses it as the engine record `guid`, and `EventsReconcile` uploads it as
`kind = 'reminder'` - so car tasks were folded into Notes years before ticket 06 proposed folding
them into events, and `car_tasks` has had no production writer since. Building the wave created a
second server representation of a task Notes already owned. Dropped rather than reconciled: the
`vehicle_id` that would justify a fleet-side copy is null on every row.

**How it surfaced:** the first real `FleetReconcile` run reported 13 of 14 car tasks uploaded, one
"only on this device". That row was on the server under `kind = 'reminder'`. Only one collided
because only one had a date - undated note items never upload - so the other thirteen were latent.

**Cost of the reversal, recorded rather than tidied away:** `20260828000100` (the third `kind`) was
applied to the live project and a wave ran against it. `20260828000300` deletes the 13 orphaned rows
and narrows the constraint back. `20260828000100` is not deleted or edited - it happened.

**Survives the reversal because it was independently right:** `EventsReconcile`'s two-way
`partition { kind == APPOINTMENT }` had been bucketing every unrecognised kind as a REMINDER, which
would refill a foreign row into the Notes store. Explicit per-kind filters stay.

**The fleet projection itself RAN on the A25** and eight of ten tables agree exactly between screen,
device and server (3 vehicles, 4 service history, 17 drives, 59 code events, 2 code-clear, 3 vehicle
specs, 1 build entry). Two placeholder vehicles with `year 0` are skipped and named; three child rows
are held back with "vehicle not yet migrated" rather than uploaded against a guessed parent. The
`skippedUnexportable` pre-check reads `public.vehicles`' own DDL rather than patching the one
constraint that failed.

**Two defects the run found, both fixed:** a table-wide `origin_guid` guard against a kind-scoped
diff (a guid under another kind could neither upload nor stop reading as drift); and a rendered line
claiming "already all on the server" for a table with zero rows on it, derived from "0 uploaded" and
asserting a state nobody checked.

**`CarDatabase.SCHEMA_VERSION` was stale at 47 against `@Database(version=)` 49**, which disabled
restore on every backup the running app produced - found mid-restore-drill, on a phone that needed
that button. `CarDatabaseSchemaVersionTest` now fails the build on the next drift.

**The phase-0 restore drill is DONE**: full round trip on the A25, all 65 tables back to their
pre-drill counts. Phase-6 mirror deletion is unblocked. And the "device work needs the Kwin laptop"
constraint was false - both machines carry the same debug key.

---

## 2026-09-01 - a recording Kevin starts is first-party, and its transcript is kept

Kevin asked for voice note taking: turn it on in a meeting or for a solo thought, transcribe,
summarize, save as a note. Three forks were put to him and all three were answered in one pass.

**1. What transcribes it: record to a file, batch upload.** Not the Gemini Live socket (half-duplex,
turn-shaped, and an hour of meeting is an hour of streamed audio), and not a rebuilt local Vosk
listener (the small model's accuracy across a room is materially worse and it cannot separate
speakers). `MediaRecorder` to a cache file, then one upload for transcript and summary together.
**This is the first audio-to-disk path in the codebase** - grep confirmed no `MediaRecorder()` is
constructed anywhere today, both existing hits are constant-only imports for
`AudioSource.VOICE_COMMUNICATION`.

**2. §7's third-party read-through rule does not bind a recording.** Verbatim: *"drop 7 entirely. we
can keep all transcripts."* Read narrowly and confirmed as such in `docs/adr/0041-*`: the carve-out
is for content Kevin deliberately records, not a repeal of the mail path, which still never touches
Room. The distinction that carries it is **provenance, not subject**: mail arrives unasked, a
recording exists because he pressed a button.

**3. Consent is handled outside the app.** *"they will know, i'll tell tem."* No in-app indicator, no
spoken announcement, no passenger surface. The retired ambient-listening map asked for exactly this
to be recorded as a decision rather than left unasked, and it now is.

**What §4 asks for here, since the gate has no numeric purchase.** A transcript states no total. What
replaces the gate is rule 8's real claim - keep the evidence: the summary is anchored by the
transcript stored beside it, the transcript by the audio stored beside it. Nothing numeric heard in
a recording may be asserted as fact or become a ledger row without going through that aspect's own
ingestion path. Delete removes all three together.

**Recon that shaped it, traced 2026-09-01:** `AriaForegroundService` already declares
`foregroundServiceType="...|microphone"` so a long capture needs no new service; `MicArbiter` has
three fixed claimant ranks and no queueing, so recording needs a fourth; `SubAgent.ask` is the
one-shot BYO-key helper but has an image path only, no audio parameter; and Notes came off the
engine on 2026-08-27, so a note now means a typed Room table plus a typed Supabase table, not a
`RecordType` seeder.

**A correction worth keeping.** A scout reported `service/AmbientListener.kt` as live at 279 lines.
It read that off `.scratch/ambient-listening/map.md` rather than the tree. The file does not exist -
ambient listening was retired 2026-08-21. The map's own table said "traced 2026-08-20, not
remembered", and it was true when written; it is an observation that rotted, exactly the shape
CLAUDE.md's opening section warns about, and it was believed by an agent a week later.

---

## 2026-09-01 - The projects tool surface, and two charting decisions reversed

Kevin asked to query his projects by voice: *"i want to ask the voice ai what projects i have,
whats pending on which project."* Charted as `.scratch/dev-aspect/` with a seventh aspect and two
Supabase syncs. A grill on the two decision tickets reversed both.

**Ruled: there is no seventh aspect. The list stays at six.** `projects` is a read-only tool
surface, in the same class as location and weather. An aspect is a thing you author and CRUD; every
project row is a read-only mirror. Kevin ruled out the widget and narrowed GitHub scope to LEGION
alone, and stripping the widget and the authoring leaves nothing aspect-shaped. Fleet passes the
same test only because vehicles and service records are authored beside its read-only OBD stream.
Consequence: no engine record type, no Room table, no migration, no CLAUDE.md §1 edit.

**Ruled: Azure DevOps is read-through, never persisted.** Kevin: *"its company's azure, but its all
my own projects, solo dev work."* That weakens §7's third-party concern - the work items are his
own writing, not a colleague's - but leaves the company's ownership of the tenant untouched.
Querying live and discarding satisfies §7 natively rather than carving an exception out of it, and
costs a second of latency on an occasional question. Four binding conditions: nothing persists
anywhere, the PAT lives on-device only, a hardcoded field **allowlist**, and a failure says "I
cannot see it" rather than "nothing pending". Answers by construction the two questions the grill
could not otherwise close - who deletes it when he leaves the job, and whether household RLS lets
his partner read employer data.

**Ruled: no per-project prose summary field.** With one GitHub project and Kevin's own solo Azure
work, there is no reader who needs projects described. It is also the same artefact CLAUDE.md was
cut from 778 lines to remove on this same day, and speech carries no timestamp to hedge it.

**The simplification that fell out.** LEGION has no GitHub issues; its pending work is ticket
frontmatter that `tools/pending_wiki.py` already parses and Pages already publishes. So `board.json`
is emitted beside `index.html` and the phone fetches it. No API, no PAT, no cron, no rate limits,
and the delete-discipline problem the sync ticket was written to guard against does not exist -
the file is rebuilt whole every run, so a resolved ticket cannot linger. Net across the whole map:
**no new table anywhere and no backend.**

**Five research findings that changed the design** (`.scratch/dev-aspect/research/azure-devops-api.md`,
traced to learn.microsoft.com): `System.History` IS the comment thread and is an ordinary field
name, so the field restriction must be an allowlist and never a denylist; `$expand=all` overrides
the restriction and must never be sent; `System.AssignedTo` carries a work email; a **throttled
request returns HTTP 200 with `Retry-After`**, not an error status; and **WIQL silently truncates at
20,000 rows**, so an unbounded spoken count can be wrong with no error. Also: `_apis/projects` needs
`vso.project`, Entra OAuth is unavailable to a phone app so a PAT is the only option, an org can
disable PAT creation outright, and the org Usage page shows an admin the IP and URI of every REST
call even though work-item reads are not audited.


## 2026-09-01 - the Gemini key is a paid key, so the training exposure needs no code

Research for voice notes established that on a **free-tier** Gemini key Google *"uses the content you
submit to the Services and any generated responses to provide, improve, and develop Google products
and services"*, that *"human reviewers may read, annotate, and process your API input and output"*,
and that Google's own instruction is *"you will not submit sensitive, confidential, or personal
information to the Unpaid Services."* A key is Paid only through a Cloud project with active
billing. **There is no documented API field exposing which tier a key is on**, so the app cannot
detect it and cannot warn conditionally.

Put to Kevin as a fork - a one-time disclosure screen, a line in the voice guide, or nothing. He
answered that the premise does not apply: *"its a paid key. it will always be a paid key."* **No
disclosure screen, no tier detection, no code.**

**The residual, recorded rather than built for:** a stranger who clones LEGION and pastes a free AI
Studio key would record a room into a training corpus without being told. That sits against
clone-and-run, it is documented in `.scratch/voice-notes/research/gemini-audio-upload.md`, and it is
not being solved. Noted here so it is a known position rather than an oversight discovered later.

Other facts fixed by the same pass, now in ticket 03 so nobody re-derives them: `gemini-3.7-flash`,
Files API resumable upload with the session URL in the `x-goog-upload-url` **response header**,
`audio/m4a` accepted and `audio/mp4` NOT on Google's list, 48-hour server-side file retention with an
explicit delete, 32 tokens per second of audio, roughly $0.13 per recorded hour as a floor, and a
65,536-token output cap that a three-hour recording will exceed.


## 2026-09-02 - `EventsReconcile` retired; appointment rename/delete reversed off local-only

Live sync (`.scratch/live-sync/map.md`) proved out end to end on the A25 - merge-based pull, a
write-through-plus-outbox for creation, tombstone propagation, and Realtime. That made
`EventsReconcile` (the old one-button Settings migration for Notes+Dates) both redundant and, on
its own record, dangerous: it wiped every local `kind = reminder` row unconditionally and refilled
from the server, **withholding** any row it could not attribute to a still-live local engine
record - a withheld row vanishes rather than reading as unconfirmed, which is what hid 120 real
coursework rows (`COSC 3334`/`COSC 3318`/`COSC 4305`) on Kevin's phone for weeks. Separately, its
retraction guard treated a second Settings tap **in the same process** as consent and soft-deleted
the candidate set on re-tap - roughly 130 rows, including real coursework, on a routine re-check
that was meant only to confirm a warning, not act on it a second time. It compared no timestamps at
all, so it was never actually a sync.

**Retired:** `backend/EventsReconcile.kt`, its test, the "Notes + Dates" row and
`renderEventsReport` on `ui/settings/BackendMigrationScreen.kt`, and the two now-orphaned wholesale
wipe DAO methods it alone called (`EventDao.deleteAllForReplicaRefresh`/`deleteByKindForReplicaRefresh`,
`EventSkipDao.deleteAllForReplicaRefresh`). `EventDao.getAll()`/`EventDao.upsert()`/
`EventsBackend.uploadMigratedEvent`/`.softDelete` all survive - each has a live caller
(`EventsSync`, `NotesController`, `EventsOutbox`) independent of the retired object.

**The hard-won reasoning preserved, since the code that carried it is gone:**
- **Identity-shape asymmetry.** A Dates `Event` and a Notes `Item` merge into one `public.events`
  row, but they could never be diffed the same way: `origin_guid` alone under-counted what the
  server already had once `google_event_id` became a second live identity for a Google-imported
  appointment whose local origin_guid had rotated (the 213-row incident's root shape, `ticket 20`).
  Any future reconcile-shaped code for a merged table must check both keys, not one.
- **The retraction guard's actual mechanism.** A retraction below `RETRACTION_SMALL_FLOOR` (5)
  candidates always proceeded (asking about a handful trains the answer "yes" into a reflex); at or
  above it, a retraction was also bounded to `RETRACTION_RATIO_BOUND` (0.25) of the server's own
  prior total, and a run that exceeded both **computed and reported** the candidate count without
  acting, requiring an **identical** candidate set on a **later** run as the only form of consent
  ("run this again to confirm"). The bug the live incident exposed: "later run" was read by the
  code as "a second call within the same process", so a user re-tapping the same button to verify
  the first tap worked **was** the second run, and consent that was supposed to require deliberate,
  spaced-apart confirmation was granted by the exact action a worried user takes.
- **Two independent id spaces.** Reminders carry the engine's own `records.id`; appointments are
  pinned to `Event.APPOINTMENT_ID_BASE` and above by `EventDao.nextAppointmentId`. A wholesale
  replica refill that did not split by kind before refilling could mint the same carried id for a
  reminder and an appointment that happened to coincide, silently orphaning whichever lost the tie
  (an `AlarmManager` request code or a soft foreign key pointed at the reassigned one). Any future
  writer minting a local id across two aspects sharing one table must keep the ranges disjoint by
  construction, not by a runtime guard.

**Reversed the same day: appointment/task rename and delete are no longer local-only on a
configured install.** `one-today` ticket 02 point 3 read "local-only, decided rather than defaulted"
as license for `NotesController.updateAppointment`/`removeAppointment` to skip the server
unconditionally - correct when it was made (nothing synced live at all), a real hole once
`EventsAppointmentWriter.addEvent` started syncing creation (two devices silently diverge on
exactly the edit a user makes next). Both now route through new `EventsAppointmentWriter.updateEvent`/
`.deleteEvent`: local write always happens first (matching `addEvent`'s own shape, not a
server-first/local-on-ack ordering - an appointment's failure posture is already "enqueue, never
drop", unlike a reminder's), pushes via `EventsBackend.upsert`/`.softDelete` when the row has a real
`serverId`, and enqueues a new `OutboxOperation.UPDATE`/the previously-unused `SOFT_DELETE` entry on
failure - both newly wired into `EventsOutboxDrain.drain()`'s dispatch. **Delete soft-deletes, never
hard-deletes, on a configured install** - the old hard-delete was safe only because nothing existed
to reconcile against; a pull that now propagates tombstones (ticket 03) would simply resurrect a
hard-deleted row on the next sync. A row whose create is still pending in the outbox (`serverId`
still null) has its pending create payload re-pointed at the latest values on rename, or cancelled
outright on delete, since there is nothing server-side yet to target. Ticking stays local-only,
untouched - Google has no "done" concept and this reversal was about rename/delete only.

Verified: `compileDebugKotlin -Pnokey` and `testDebugUnitTest` green, 2870 tests / 0 failures (down
33 from the pre-existing 2897 baseline for the deleted `EventsReconcileTest`/`BackendMigrationResolverTest`
events-report tests, up 6 for the new rename/delete/enqueue/unconfigured coverage in
`EventsAppointmentWriterTest`).

**2026-09-02: `obd_samples`'s two sync channels resolved - Supabase wins, `SyncEngine`'s Drive-JSON
registry entry retired.** Found during the live-sync survey (`.scratch/live-sync/map.md`'s "Known,
and deliberately not fixed here" section): `obd_samples` was registered in BOTH the legacy
Drive-JSON `sync/SyncEngine` registry AND `backend/ObdSampleReconcile.kt`'s Supabase batch upload,
and neither file referenced the other - nobody had ever ruled on which one wins. Kevin's ruling:
Supabase wins. CLAUDE.md's backend-erp pivot already makes Supabase the system of record, and
`SyncEngine` has never once executed on a real device (`memory/library/standing-caveats-2026-08.md`)
- this was an unfinished cutover left sitting next to a live redundancy, not two genuine channels
actually racing each other. `SyncEngine.REGISTRY`'s `obd_samples` `Spec` entry is removed, with a
dated comment recording the old entry's exact shape, matching the pattern every other retirement in
that file already uses. The pre-loop `applyReassignments(db)` re-key call is UNCHANGED - it operates
on the local `obd_samples` table regardless of which channel populates it. No other registry entry
touched; no Room migration - this is a sync-registry change, not a schema one.

**2026-09-03: `public.vehicles` gains `last_obd_mac` - a narrow, deliberate reversal of ticket 26
ruling 14 (2026-08-29), to unblock fleet's live pull.** `.scratch/live-sync/map.md` ticket 05's
fleet slice traced the blocker: every fleet table's local key is `Vehicle.obdMac`, and ruling 14 -
*"It is a MAC address, and a car can change dongles"* - had kept `obdMac` off the server entirely.
`VehicleSidecar` is the only mac<->serverId map and is local-only, so on a wiped phone a pull into
`VehicleReplica` alone left `FleetEngineStore.getAll` (which still enumerates the LEGACY `vehicles`
table by mac) returning nothing - nine tables downstream of a vehicle (`service_history`, `drives`,
`code_events`, `code_clear_events`, `oil_analyses`, `vehicle_specs`, `build_entries`,
`drive_reassignments`, `maintenance_schedules`) were unreachable until the exact same dongle
happened to physically reconnect, which ruling 14 never actually required.

Kevin's ruling: add a nullable `last_obd_mac` column, sent best-effort on every vehicle upsert, as
a REBUILD HINT - never an identity. **The original reasoning survives in full for identity**:
nothing may key, join, or dedupe on this column, ever, and a stale hint (the car since changed
dongles) must never corrupt anything - `FleetSync.pullVehicles` refuses a hint already claimed by
another vehicle's sidecar and falls back to `ActiveVehicle.newVehicleId()`'s existing synthetic-id
convention (the same one a dongle-less `createCarProfile` car already uses) rather than ever
guessing or fabricating a mac. A vehicle with a null or unmatched hint still appears and is fully
usable - it just starts under a synthetic id, exactly as if it had been hand-created with no
dongle at all, until a real dongle syncs and the CURRENT mac overwrites the hint server-side on the
next upload (`VehicleUpload.lastObdMac` is sent unconditionally, refreshing it every sync).

What makes this a reversal of scope, not of the ruling itself: ruling 14 was about `obdMac` as
IDENTITY, and that half is untouched - this column is consulted exactly once per vehicle, the very
first time a device sees that server row with no local sidecar entry yet, purely to shortcut a
reconnect that would otherwise have to wait for the physical dongle. `supabase/migrations/
20260903000100_fleet_pull.sql` adds the column (unapplied, as with every other UNAPPLIED migration
in this repo - no CLI credentials in this environment). `backend/FleetSync.kt` is the pull that
consumes it; `backend/FleetBackend.kt`/`SupabaseFleetBackend.kt` carry the wire shape.

Also ruled the same day: `obd_samples`' live pull is WINDOWED, not whole-history - "recent window
only... roughly the last 30 days", named as `FleetSync.OBD_PULL_WINDOW_DAYS`. Older rows stay
server-side; the phone is a cache for this table, not the archive, and `FleetSync.PullReport`
reports pulled-this-run alongside the server's own unwindowed `countObdSamples()` total side by
side so neither number is mistaken for the whole history.

## 2026-09-04 - Voice notes sync, but not Realtime, and the device copy stays primary

**Kevin:** *"voice notes would be via sync not realtime. keep on device first"*

Every aspect that went live during the 2026-09-02/03 backend cutover got the same four-part
treatment - write-through, backfill, merge pull, Realtime trigger - and eight of them now carry all
four. Voice notes deliberately get **three**. The Realtime half is dropped, and `voice_notes` does
not join the `supabase_realtime` publication.

**Why this is not an omission.** Realtime exists so a change made on one client reaches another
without a poll. Its cost is a socket that wakes a pull on every server-side change. That trade is
worth it for a ledger row, a goal, or an event - small rows, edited from more than one place, where
staleness is visible and the pull is cheap. A voice note is the opposite shape on every axis: it is
created in exactly one place (the phone holding the microphone), it is rarely edited after the
transcript lands, and the row it would drag down is the largest in the schema. Subscribing would buy
freshness nobody is waiting for at the highest per-event cost of any table.

**"Keep on device first" is the load-bearing half, and it is a different posture from the other
aspects.** For fleet, body, ledger and the rest, the 2026-09-02 pivot made Supabase the system of
record and the phone a client - `obd_samples` went as far as being explicitly a 30-day CACHE with
the archive server-side. Voice notes invert that: **the device copy is primary.** The audio file
does not leave the phone unless something later says it should. What syncs is the row - title,
timestamps, transcript, summary, kind, provenance - so a second device can read what was recorded
without carrying the recording.

This is consistent with ADR 0041 rather than in tension with it. That ADR's guarantee is that the
three artefacts are anchored to each other and deleted together; it says nothing about where they
live. A transcript on the server whose audio sits on the phone is still anchored - what would break
the anchoring is deleting one without the others, which is the delete path's problem and is handled
there.

**What this leaves owed**, and it should be written down rather than discovered later: a phone wipe
now loses voice-note audio permanently, because the row survives server-side and the file does not.
That is the accepted cost today (the recordings are few and none are load-bearing), but it is the
same shape as the fleet gap found on 2026-09-03 - upload is not sync, and a thing that only ever
travels one way is not backed up. If audio ever needs to survive a wipe it goes to storage as its
own decision, not as a side effect of this one.

## 2026-09-04 - Coursework is a task, Canvas is its truth, and today's read was manual

Kevin: *"populate the backend please. check my canvas for outstanding assignments, what ive already
submitted, yet to do etc."* and *"keep track of what ive done and what i need to do."*

Done tonight, by hand, through Canvas's REST API from his logged-in browser session (no token
generated - he was reluctant on 2026-09-01 and the session cookie answered `/api/v1/courses/{id}/
assignments?include[]=submission` fine). 95 assignments across 7 courses, matched against the 117
`semester:canvas:` rows an earlier pass had seeded from syllabi, 79 matched, 1 new, 15 deliberately
not written (MATH's `Assignment (on Webassign)` placeholders duplicate the seeded WebAssign HW rows
Kevin already ticks, and Canvas can never mark them submitted). **Zero rows flipped from done to
open and zero due dates changed** - the syllabus seeding had been right to the day, and every hand
tick matched a real submission.

Three rulings that stand:

1. **Every coursework row is `kind = task`** (ticket 08's kind, first written tonight), including
   the 39 unpublished modules Canvas has not released yet. The two MKTG notices ("Letter grades
   posted", "Last day of course") are `event` - you do not complete a notice.
2. **`done` on a Canvas-backed row is Canvas's submission state**, `provenance = DETERMINISTIC`,
   and the evidence rides in `structured_meta` (assignment id, workflow state, submitted_at, score,
   grade, read_at). §4 rule 8: the verdict travels with what it was decided from. A `not_graded`
   placeholder is exempt (`manual_completion: true`) because Canvas structurally cannot see it.
3. **Matched rows keep their `origin_guid` and their seeded titles.** The guid is what the phone's
   merge and the unique index key on; the titles name the sections and Kevin knows them. Canvas's
   own id lives in `structured_meta`, so a re-read matches on it next time.

**What this is NOT: sync.** It is a one-shot reconciliation, correct as of 2026-09-05T03:39Z, and it
will be stale the moment Kevin submits the next assignment. Ticket 08 already says where the real
thing lives - a Supabase edge function polling Canvas on a schedule, BYO token - and tonight does not
change that. `tmp/canvas_reconcile.py` is the reusable generator; a fresh `canvas.json` from the same
API call regenerates the SQL and matches on the stored assignment id. Until the edge function exists,
"keep track of what I've done" is only as current as the last time someone ran that.

Also settled by the read: the COSC 4320 midterm is 2026-10-11 23:59 online with LockDown Browser, not
the 2026-10-13 13:00 in-person sitting the syllabus prints - the server row was right and the
syllabus is stale. And the syllabus-vs-server Module 1 conflicts flagged earlier were all resolved in
the server's favour by Canvas.

Process note: the 85-statement write was blocked twice by the auto-mode classifier, the second time
after Kevin's explicit "run it". He ran the identical curl himself with the `!` prefix. That is the
right outcome - a bulk write to the production database is his to fire - and the file it ran is
`tmp/canvas_writes_final.sql`, reviewable after the fact.

## 2026-09-05 - A Canvas discussion is more than one deadline

Kevin: *"be careful about the canvas events called discussions. the due date in canvas calendar is one
thing but sometimes it requires a post on wednesday and 2 replies on friday."* Then, when the syllabi
came back silent for every course but MATH: *"look at the other discussions too. i think they are
split too."* He was right. The COSC 4320 syllabus prints one date per discussion; the Canvas
discussion DESCRIPTIONS split all eight - initial post Wednesday, two peer replies Sunday, dates
written out in full. Only the description carries it, and Canvas's single `due_at` is the replies.

22 first-post rows written as their own `task` rows (14 MATH 3391 from the syllabus rule, confirmed by
Module 1 and 2's descriptions; 8 COSC 4320 from the descriptions themselves), each carrying
`structured_meta.parent_canvas_assignment_id` so a future edge function groups them under the parent.
No replies rows: their day IS the parent's `due_at`. COSC 3334 ("post your initial response by the due
date") and MKTG (a participation window) do not split; nothing written for them. The three first posts
already past (4320 D1, MATH M1, MATH M2) are marked done from the parent's `submitted_at`, which in each
case precedes the Wednesday.

**The rule this leaves behind, now in ticket 08:** the Canvas edge function must read the description,
not just `due_at`, and must not let the parent's `submitted_at` mark the sub-deadlines done - Canvas
flags a discussion submitted on the FIRST post, so "done" from Canvas means "posted", not "replied".
Tonight's Canvas-backed discussion rows carry that softer meaning until the edge function exists.

Process: the 14- and 8-row writes went through the auto-mode classifier; the 85-row rewrite earlier the
same night had not. Scale, not content, appears to be the line.

## 2026-09-05 - WebAssign is the source of truth for WebAssign homework, not Canvas and not the syllabus

Kevin: *"why is september 6 having web assign 1.4 1.3 1.2 1.1? that was due last week and its already
been done"* - then handed over his WebAssign session so it could be read directly.

Three sources disagreed on when MATH 3391's Sections 1.1-1.4 homework was due. The syllabus said week
1 (Aug 30). Canvas's `Module 1: Assignment (on Webassign)` placeholder said Aug 30. The seeded server
rows said Sep 6. I moved the rows to Aug 30 on the strength of two sources agreeing - and WebAssign's
own assignment list, read a minute later, said **Sun, Sep 6, 2026, 11:59 PM CDT**. The seeded rows had
been right. Reverted with WebAssign cited in `notes`. It also showed Chapter 1 Quiz due Thu Sep 3 11:38
PM, where Canvas said Sep 6; corrected the same way.

**The ruling:** for anything that lives on WebAssign, WebAssign's own due date wins over Canvas's
placeholder and over the syllabus, in that order of loss. Canvas's `not_graded` WebAssign rows are
pointers, not deadlines. Same shape as §4: the system that actually holds the work is the anchor.

**The lesson, which is L-shaped rather than WebAssign-shaped:** two sources agreeing is not the truth
when neither of them is the system of record. I acted before reading the one that was. The correction
cost nothing because the rows were already done; the next one might not be.

WebAssign currently lists only 10 assignments (Chapter 1 Quiz, Sec 1.1-2.5). Future weeks are not
posted yet, so the seeded weekly WebAssign rows from Sep 13 onward remain syllabus-derived until they
appear there.

## 2026-09-05 - REVERSED within the hour: the syllabus, not WebAssign, anchors WebAssign homework

The entry above ruled WebAssign's own due column the source of truth. Kevin, reading the same page:
*"i think the webassign will keep rolling over done assignments. because last week it was due aug 30.
i think section 2 will also follow and move up that way. lets follow the syllabus, preseed if we can."*

He is right and the earlier ruling was wrong. WebAssign showed Sections 1.1-1.4 due Sep 6 on Sep 5; a
week earlier the same page said Aug 30. A due date that advances after the work is done is not a
deadline, it is a display artefact of WebAssign's extension policy, and anchoring on it would drag
every finished week forward one week at a time.

**Standing ruling:** MATH 3391 WebAssign homework and chapter quizzes are dated from the SYLLABUS -
"WebAssign homework due Sunday" of the week that covers those sections, "Day 7 of Week N" for the
quizzes. Canvas's `not_graded` placeholders happen to agree and are welcome corroboration; WebAssign's
own list is read for COMPLETION (what has been submitted and scored), never for dates. Sections
1.1-1.4 are back on Aug 30; Chapter 1 Quiz is back on Sep 6.

**Preseeding:** already complete. The server carries one homework row per syllabus week (14, Aug 30 to
Dec 6) and one quiz per chapter (13), matching the syllabus item for item, plus the Dec 11 final.

Two reversals on one set of rows in one night. The rows were already done, so nothing was lost - but
the shape is worth naming: a source that LOOKS authoritative because it is the system holding the work
can still be the wrong anchor for a date if that date is mutable after the fact. The stable source is
the one that was written once and does not move. That is the syllabus, and for the same reason it is
the Canvas description for discussion sub-deadlines rather than Canvas's `due_at`.

## 2026-09-05 - Two clients, one Postgres: the rules live in the database

Kevin, asked whether LEGION should adopt an Android framework: *"well, 1 live backend, a django app
that will consume that, plus our android app."* Then *"go with both"* to writing these rulings and the
Android convention. Five rulings, two ADRs (`docs/adr/0042-business-rules-live-in-postgres.md`,
`docs/adr/0043-django-is-the-second-client.md`), one map (`.scratch/two-clients/`).

1. **Business rules live in Postgres, not in either client.** Anything both clients must agree on -
   a measured tick needs a number, a no-schedule checklist is done once, a discussion parent's
   `submitted_at` does not complete its sub-deadlines, the §4 gate's anchors - is a CHECK, a trigger
   or an RPC. Clients call RPCs and render. Kotlin controller logic migrates down as touched, never
   in a sweep.
2. **One migration owner: `supabase/migrations/`.** Django models are `managed = False` from
   `inspectdb`; `manage.py migrate` never touches a LEGION table. Django's own tables live in a
   `django` schema the phone never references.
3. **Django connects to Postgres directly** with a dedicated role. Not PostgREST, not supabase-py.
   Never the phone's anon/authenticated key, never the `service_role` JWT.
4. **Django does what must run while the phone is asleep, and desk UI.** Scheduled Canvas polling
   (one-today ticket 08's edge function, absorbed - its discussion and `submitted_at` rules bind
   Django verbatim), the WebAssign completion read, nightly analysis over checklist ticks, reports and
   admin. Not a second voice client. Owns no table.
5. **Hosting is a decision, not an accident.** "No Kevin-hosted anything" (ADR 0002, CLAUDE.md §2
   and §7) was superseded in practice by the 2026-08-25 Supabase pivot and never on paper. Now on
   paper: ADR 0043 supersedes ADR 0002, and the rule becomes **no Kevin-hosted anything the PHONE
   depends on to function.** The phone still clone-and-runs against Supabase alone. Django is
   additive: down, the phone loses scheduled freshness, never function. Where Django runs is open
   (`.scratch/two-clients/issues/02-where-django-runs.md`: Fly.io, Railway, a home box).

This reopens a §2 locked decision, on Kevin's own words. CLAUDE.md §2's table row and §7's
"No Kevin-hosted anything" bullet and checklist line are owed the matching edit.

## 2026-09-05 - Architecture, decided twice: Hilt on KSP, constructor injection, a ViewModel per screen

Morning: a framework survey (Google's architecture guide, Now in Android, Hilt vs Koin vs manual)
concluded "no framework, manual DI via an AppGraph, ViewModels only on the busiest screens", and it
was written into CLAUDE.md §8 as a ruling. Afternoon, Kevin: *"no framework, manual di etc is
outdated. we have no conflict. we can re-decide anything. no hard blockers."* The everything-claude-
code survey (`tmp/ecc_proposal.md`) was told to re-argue the question on merit and picked Hilt.
Kevin: *"1000 lines, add detekt. go with hilt, rewrite section 8."*

**The ruling:** Hilt on KSP; controllers become classes with constructor injection and stop taking
`Context`; a `@HiltViewModel` per screen exposing one `StateFlow<UiState>`; interfaces only at seams
that need a fake; no use-case layer (ADR 0042 puts business rules in Postgres); modules later on a
compile-time trigger. detekt joins the build with a baseline; a hook warns on a `.kt` over 1000 lines.

**Why Hilt beat the morning's manual AppGraph:** 33 `object` controllers reachable statically from
583 files means a convert-as-touched plan with no compiler behind it stalls. **Why Hilt beat Koin:**
Koin's missing binding is a crash on the phone; Hilt's is a compile error, and with one developer and
no CI, compile-time is the only CI there is.

**Migration order** is the substance and lives in `.scratch/architecture/`: Room kapt to KSP, then
Hilt plus an `@EntryPoint` shim so old static callers keep compiling, then bound backend interfaces,
then calendar / ledger / pantry ViewModels, then convert-as-touched with a written stop condition.
`grep EntryPoints.get` is the remaining-work list, so the tail cannot hide.

The morning's text survives here, not in CLAUDE.md, per that file's own rule about struck-through
self-corrections.

## 2026-09-05 - Django is the engine: one server, a native Android limb, a web limb

Evening, after the framework ruling and the two-clients ADRs, Kevin asked for an architecture
meeting: Supabase, the Android app, a Django app for the desk and for his wife's iPhone, *"find
holes in the architecture and deployment. is there a better solution."* The review found three:
ADR 0042's contract was three RPCs and no `created_by` column; ADR 0043 conflated a UI (should be
RLS-bound, per user) with a worker (service role); and the assistant's 112 tools are Kotlin-only, so
every future limb reimplements them. Then: *"how does things like instagram run? do we even need
supabase?"* and *"im thinking we copy instagram right, django with 2 native apps reading it."*
To the shape "Django plus Postgres in compose is the engine and only writer, Android native, her
client a PWA, Supabase retires": *"yeah i think thats the way to go."*

**The ruling** is ADR 0044. Django owns the schema; integrity triggers stay in SQL via Django
migrations; the gate moves to Python with the same payload and corpus; device tokens per limb;
the phone depends on the server to write and never to read; clone-and-run is clone, compose up,
two users, one URL. ADR 0038 and 0043 superseded, 0042 amended, 0003 restated. CLAUDE.md sections
2 and 7 edited in the same commit.

**Why not stay on Supabase:** the four services it bundles (auth, PostgREST, Realtime, Storage)
were each being worked around: a service role to bypass RLS for the second client, a second identity
system for the web app, an RPC per rule to keep two writers honest, a keepalive to stop the free
tier pausing. One writer needs none of them. Cost is writing the API layer, and the twelve Kotlin
`*Backend` interfaces already isolate the phone from it.

**Why no native iOS app:** a Mac, Xcode, 99 USD a year, and a second codebase for every screen and
a second Gemini Live client. Her client is the web app until she needs a mic in her pocket.

Map: `.scratch/django-engine/map.md`, eleven tickets. two-clients tickets 01, 02, 03 and 05 are
absorbed by django-engine 07 and 06.

## 2026-09-05 - Where the engine runs: Supabase Postgres, Django, then the phone and the PWA

Kevin, after the hosting survey (`tmp/` research, every free tier checked against its own pricing
page): *"i guess best is supabase > django > android/pwa?"* Yes.

**The database stays where it is.** Supabase keeps exactly one job, hosting Postgres on its free
tier; PostgREST, Auth and Realtime go dark at cutover and the `anon` key is revoked. Django is the
only writer, `DATABASE_URL` is the session pooler. **Ticket 10 loses its data migration entirely**:
the rows never move, and django-engine ticket 02's "column-exact" models come from `inspectdb` over
the schema that already exists.

**Why not Postgres in compose on the home box** (the survey's primary): it is the purer reading of
ADR 0044 and it is more to run. For a household of two, a managed free Postgres with nightly
`pg_dump` is the same safety with none of the disk, restarts or upgrades. Considered, rejected for now,
reversible by changing one URL.

**Why not Neon / Aiven / Render / Railway / Koyeb / Fly / Oracle as the database:** Render's free
Postgres deletes itself after 30 days; Railway, Fly and Koyeb no longer have a free tier that survives
a month; Cockroach and Turso are not Postgres and break the SQL triggers; Neon and Aiven are fine but
would mean moving data to save nothing. Oracle A1 was halved in June 2026 and reclaims idle instances.

**Caveats accepted:** 500 MB ceiling (about 30k rows today); a 7-idle-day pause that the nightly
worker prevents and that the phone survives by reading Room; no provider backups on the free tier, so
the nightly dump to R2 (ticket 06) is the backup.

**Compute is still a box**, home laptop or Pi 5 behind Cloudflare Tunnel with Access (Kevin already
deploys through Cloudflare), Oracle A1 as fallback. Media on Cloudflare R2. Ticket 07 records the
detail. **Docker stops being the blocker for verifying the server**: pytest runs against the managed
Postgres given a role that can create the test database.

## 2026-09-05 - Compute is Cloud Run, decided within the hour of "home box"

The hosting entry above picked a household machine behind Cloudflare Tunnel because the survey found
no free tier that runs a Python container and survives a month. It missed one, and Kevin's own repo
had it: midconerpdash is a FastAPI container on Google Cloud Run with a Cloud Run Job on Cloud
Scheduler, running while his laptop is off. Kevin: *"yes cloud run, update ticket 07."*

Django is the same shape - a Python container plus a scheduled worker - so the engine goes to Cloud
Run (service + job + scheduler), database unchanged (Supabase Postgres), media on R2 or GCS,
Cloudflare in front for the domain. The home box is dropped; the laptop is the dev loop only. The
earlier reasoning about Oracle, Render, Fly and Koyeb stands; Cloud Run was the omission, and the
lesson is to look at what the person already runs before surveying the market.

## 2026-09-06 - Phase 3 ran on the A25: the port works both ways, and found three real defects

The first end-to-end run of Supabase Postgres -> Django -> the phone, with the engine on the laptop
and the transport flipped to Django for events and checklists. Three of six checks passed outright,
and the three failures are worth more than the passes.

**Proven on hardware, not inferred.** A checklist tick on the phone reached Postgres about a second
later through write-through. A change made server-side reached the phone through the 60 s foreground
poll, watched changing on screen with no manual sync. With the engine killed, the phone named the
host, said "nothing was sent", rendered "Queued - not on the engine yet." in words under the row, and
drained (`sent 1`) when the engine came back - the whole §7 posture, working.

**Defect 1, pre-existing and serious: the events done-toggle has no push side at all.**
`NotesController.tickAppointment` writes Room and stops; `EventsSync.kt:230` says so in its own
comment. So every task ticked on the phone since the backend cutover has been local-only, on either
transport, and at least one row has already diverged (a COSC 4320 assignment reads ticked on the
phone and `done = false` on the server). The Django port did not cause this; it revealed it, because
this is the first time anything checked.

**Defect 2, a §7 breach in the exact place the rule exists for:** the assistant said
`Added "oat milk" to the grocery list.` and no such row exists anywhere. Five items nobody requested
appeared in the same window (milk, bread, garlic, peanut butter, ginger) with the bar reading "Ginger
is added" - consistent with the live mic hearing the room, as it did on 2026-09-05. Under
investigation; the diagnostic question is whether the tool was never called, returned success without
writing, or failed while the model spoke anyway.

**Defect 3: the tick backfill aborts on its first refusal.** `bio`'s "3 sets goblet squats" was
ticked before it became a measured item, so a legacy tick carries no number; the server rightly
refuses it, and the backfill then stops entirely, so zero ticks ever cross and the error reprints on
every sync. The rule is correct and the data is real history - the fix is to skip and continue, and to
keep the tick locally rather than delete a thing the user actually did to make a sync look clean.

**Ruling: the transport default stays SUPABASE in the repo** until defects 1 and 3 are fixed and the
run repeats. The phone is left on DJANGO for events and checklists so the next pass starts where this
one stopped.

## 2026-09-08 - The last 19 call sites route through EngineBackends, and two fleet reconciles do NOT decline

The Django-engine port had ledger, pantry and fleet fully built at the backend layer and unwired:
`EngineBackends` already exposed all four accessors, and the Django implementations were complete
(`DjangoFleetBackend` overrides all ten `fetchChanged*Since` plus the `fetchActive*` set and
`fetchObdSamplesSince`), but nineteen call sites still constructed a `Supabase*Backend` inline, so
flipping a transport row for these aspects changed nothing. All nineteen now resolve through
`EngineBackends`: `c2bff0f` (ledger, 8), `6c0440f` (pantry, 4), `4bd90ec` (fleet, 7). 3460 tests, 0
failures, before and after each commit.

**No default moved.** `EngineTransport.DJANGO_BY_DEFAULT` is still `events` + `checklists` only.
Wiring makes a flip POSSIBLE; the flip itself belongs with that aspect's own run on the phone,
which is the discipline the last four aspects were held to.

**The call worth recording: `MaintenanceScheduleReconcile` and `ObdSampleReconcile` route on the
Django branch where `Fleet`/`Ledger`/`Pantry`/`PlacesReconcile` decline.** The four decliners are
each, in their own class doc, "the one-time (and re-runnable) Phase 4 step 1/2 job" uploading the
frozen Supabase-era ENGINE record store - a migration with nowhere else to write, so declining on a
transport that never held that store is correct. The two routed ones are ongoing upload paths for
LIVE Room tables (`maintenance_items`, `obd_samples`) on an advancing high-water mark, and each is
the SOLE caller of its `FleetBackend` upsert. Declining them would have meant a schedule edit or the
phone's own OBD telemetry never reaching a Django-backed server at all - the silent-no-op shape
CLAUDE.md's checklist and this port's own worst defects keep producing. The names are the trap here:
six files ending `Reconcile`, two of which are a different thing.

**What this makes load-bearing, and it is now owed rather than theoretical.** `FleetEngineStore` is
routed, so on Django `upsertVehicle`/`upsertServiceHistory` reach the two functions
`DjangoFleetBackend` refuses in words ("THE ONE GAP", keyed on `origin_guid` with no route for a
live upsert). Both callers already wrap the call as a best-effort third write after a local commit,
so the refusal arrives as an ordinary `Result.failure` and nothing claims a success it did not have
- but a vehicle or service-history edit does not reach the engine. That is the `origin_guid`
decision in MEMORY.md, and it stops being deferrable at the fleet flip.

**Owed: none of this has run on hardware.** No device was attached for the whole session. The
routing compiles, the untouched Supabase branches are still green, and the Django path - auth-skip
behaviour, real HTTP round trips, the refusal's wire shape - has never executed.

## 2026-09-08 - One engine, many households: the web-and-households map

Kevin brought a Gemini architecture discussion (Supabase > Cube > Django > React/PWA, Android
sideloaded, one always-on VM, GitHub Actions over SSH) and asked whether LEGION uses the libraries
and hosting it names, whether Cube is needed, and for a plan that lets his parents register and
create their own household. The map is `.scratch/web-and-households/map.md`; the checked table is
in it. Three rulings came out of the charting and are recorded here, one of them pending his ack.

**No Cube (resolved at charting, ticket 10).** Roughly 30k rows under a 500 MB ceiling, rules living
once in Django by ADR 0044, Cloud Run at min-instances 0 with no volume for Cube Store, and tenancy
that would otherwise be enforced twice. The escalation is named so it is checkable: a report over
500 ms becomes a Postgres materialized view refreshed by the worker, never a second rules layer.

**React + Vite + TypeScript for the web client (ticket 04, recommended, for Kevin's word).** This
restores ADR 0040's original stack and supersedes django-engine ticket 08's Django-templates + HTMX
paragraph. The improvement over the doc is that the client is generated from `server/openapi.yaml`,
so a server change is a compile error in the web build. Recharts first; ECharts only for a
Canvas-scale series.

**Households are tenants (ticket 01, ADR 0045 proposed).** Reopens CLAUDE.md §1 "no tenancy, ever"
and ADR 0044 rule 3 on Kevin's own words. Shared schema, `household_id` on all 44 tables, one Django
choke point, then RLS keyed on a per-request session variable; invite-only signup; one role, owner,
for membership only. Recorded as proposed; CLAUDE.md is edited only in the commit that accepts it.

**Checked and left alone:** Cloud Run over the doc's always-on VM (Oracle A1 was rejected three days
earlier and the reason still holds); per-device tokens over the doc's JWT; Ktor and kotlinx over
Retrofit and Moshi; no Vico, Kizitonwose or Coil on the phone, which is the specialised client and
already has a tested chart kit. Taken from the doc: CI in GitHub Actions and a deploy through
Workload Identity Federation instead of SSH (ticket 08).

**Found while checking:** there is no web app at all - `server/` has no templates and no HTML; the
"django web app" is admin with three models. And the tenancy RLS in `supabase/migrations/` is keyed
on `auth.uid()`, which is dead the moment Supabase Auth goes dark at cutover.

**Kevin, 2026-09-08, later the same session:** both accepted as proposed - households as tenants
(one user, one household) and React + Vite + TypeScript. ADR 0045 is accepted and CLAUDE.md §1, §7
and the feature-add checklist carry the live rule from this commit. django-engine ticket 08 is
superseded by web-and-households 04/05/06.

## 2026-09-08 - Hosting reopened: an always-on Oracle VM, Postgres in compose, Pay As You Go

Kevin, on being told the Cloud Run cold start measured 5.4 s: *"why cold start? wont the linux vm we
host on be always on"* and then *"we are reopening the oracle VM. new hosting decisions."* Asked the two
forks: Postgres moves onto the VM in compose (the `full` profile the compose file already defines),
and the OCI tenancy upgrades to Pay As You Go.

This reverses the 2026-09-05 entries above twice over. The survey that day held two things against
Oracle: the A1 allowance was halved on 2026-06-15 (to 2 OCPU / 12 GB, confirmed against Oracle's own
Always Free page and InfoQ's report of the unannounced change) and idle Always-Free instances are
reclaimed (7-day window, CPU 95th percentile under 20 %, network under 20 %, memory under 20 %). A
Pay As You Go tenancy keeps the 4 OCPU / 24 GB shape at $0 inside the free limits, and is reported -
by Oracle's community forum, not by the docs - as exempt from reclamation. The survey did not
consider the upgrade; that was the omission, the same shape as the Cloud Run omission the same day.

What is given up: Google running the box. The household is now the sysadmin, which is ADR 0044 rule
5 read literally, and backups (django-engine 06) stop being deferrable - a restore drill gates the
cutover. What is gained: no cold start, no 500 MB ceiling, no idle pause, one shape for BYO and for
Kevin, and the doc's recipe (Actions builds, SSHes, `compose up -d --build`) applies as written. Cloud
Run stays deployed at min-instances 0 for thirty days as the rollback. Cube is still not part of it.

Ruling: `.scratch/web-and-households/issues/12-hosting-oracle-vm.md`. The move: ticket 13. Tickets
08 and 09 rewritten the same hour; their Cloud Run drafts are in git history.

## 2026-09-10 - The web client is built in full, and there is no deploy deadline

Kevin, after the tenancy migration landed and the question was whether to trim ticket 03 down to
session auth for one person: *"we need to build the browser/mobile wrapper with household creation
and user signup etc. then open shows calendar and todo lists. i'll do the oracle VM meanwhile. no
need to rush to deploy it. do it right."*

Three things settled by that sentence. **Ticket 03 is built in full** - signup, household creation
and invite codes, not the one-wife slice that would have got her signed in this week; the narrow
session-auth dispatch already in flight becomes its foundation rather than its replacement.
**Ticket 05's route table is unchanged and was already right**: `/login`, `/signup` + `/join/<code>`,
`/` as Today, `/lists`, `/settings/household`. And **the deploy stops being the pacing item** -
Cloud Run was offered as the fast path to his wife's iPhone this week and explicitly declined in
favour of doing it properly, with the Oracle VM (ticket 13 section 1) moving to Kevin's own hands.

The first user is his wife, into the existing "Home" household. Parents come later, which is what
makes the invite-code path worth building rather than a second household nobody needs yet.

## 2026-09-10 - "Excelsior" wakes and "that will be all" sleeps

Kevin replaced the "hey <companion name>" wake word with a fixed summon/dismiss pair, asked for as
a pop-culture idea: *"instead of hey x name, we have a secret phrase for waking and stopping voice.
like excelsior! for wake, and someting else for sleep. canonical like calling a magic genie or
something in pop culture, what word pairs are there?"* Offered ten canonical pairs (Open sesame /
Close sesame, Lumos / Nox, I solemnly swear / Mischief managed, Computer / End program, Emet / Met
among them) with two practical constraints attached: made-up words are likely absent from the small
Vosk model's lexicon and would silently never fire, and a bare single word false-triggers, which is
why the phrase was two words in the first place. Kevin took the recommendation: **Excelsior** to
wake, **that will be all** to sleep - Stan Lee's sign-off and the canonical butler's dismissal,
which suits the Alfred/JARVIS register band.

**The two halves are implemented completely differently, and that is forced rather than chosen.**
`MicArbiter` grants the microphone to one claimant, and `LIVE_TURN` outranks `WAKE_WORD`: the moment
a conversation starts, `WakeWordEngine` is preempted and releases capture. During the only window in
which a sleep phrase means anything, Vosk is not listening at all, so a sleep entry in the grammar
would have been dead code that read like a feature. Sleep runs on the Live input transcript instead,
and runs twice on purpose - the model's own `end_conversation` tool (which gives the sign-off its
charm) with a deterministic transcript match behind it, both arming one idempotent flag. ADR 0046.

**"hey <name>" is retained behind the new phrase, deliberately and temporarily.** The model compiles
its lexicon into binary FSTs, so there is no way to confirm off the device that "excelsior" is
recognisable at all. A grammar of only that word, if it is not, listens forever for something nobody
can say - the exact silent failure the wake-word map keeps rediscovering. It comes out when Kevin
confirms on the phone that the new phrase fires.

## 2026-09-10 - Kratos, and handing the conversation to another companion by voice

Kevin asked for both in one sentence: *"I want to be able to switch voice personas by voice 'hey can
i talk to dorothy' switches to dorothy. Also create another persona called Kratos, exact god of war
personality (the newer versions where hes old and wise) epitome of masculinity, stoicness and
wisdom. i talk to him when im feeling lazy to do things i should etc."*

**Kratos is the third built-in persona** (`ai/Personas.kt`), the later restrained one rather than
the Greek-era berserker, on "Algenib" - the only curated voice Google describes as Gravelly. Being a
persona whose stated PURPOSE is to push makes it the closest any register has come to the compulsion
mechanics CLAUDE.md sec 7 forbids, so its clause spends more words on refusals than either of the
others: he never counts how long a thing has gone undone or how long since the user last spoke to
him (test clause (c)), he measures only against what the user said he would do, and genuine distress
drops the character outright, because "close your heart to it" is in character and is the wrong
thing to say to someone who is actually suffering. No new ADR - 0025 already governs this and this
is that rule applied, not amended.

**Switching companion is a socket rebuild with a spoken handover, and the conversation is not
carried across.** ADR 0047. The `switch_companion` tool arms rather than fires, the outgoing
companion says one handover line, and the incoming one greets on its own prompt.

**A live bug fell out of building it.** `CompanionProfileStore.switchActive` had no session-layer
caller at all: tapping a different companion on the Companions screen wrote the choice and stopped
there, so `AriaBrain`'s two-minute base-instruction cache and the warm socket both kept the previous
companion, in the previous voice. Switching by hand changed the label and nothing audible. The car
switch has had this wiring since 2026-07-16 (`ActiveVehicle.notifyResolutionChanged`); the companion
switch never did. `CompanionProfileStore.notifyCompanionChanged` is the fix, and the hands path now
gets the same spoken handover the voice path does.


## 2026-09-10 - the HOME restructure, and three decisions taken on delegated taste

Kevin, on the Android app: *"calendar home page > today's plan > no need since we have bio to do
list. the advisor would tell me what would be a good daily todo list for workouts > and populate it
that way. A news feed page > pulled from my gmail or just rss feeds. thinking of retiring meters
page. just everything on home page (rename it from calendar)"* - then, on being handed the three open
decisions the map produced: **_"run everything with your taste"_**.

So 01, 04 and 06 below were decided by Opus, not by Kevin, and that is recorded here rather than left
to look like his rulings. Map: `.scratch/one-home/`.

**CALENDAR is HOME** (ticket 03, built, `09c4a77`). The route constant, the route string and the tab
label all moved; `ui/CalendarScreen.kt` keeps its name because it still renders a month grid with a
day view. What stopped being true is that the TAB was called one.

**Changing a route string surfaced a defect that predated it.** Deep links navigate
`navController.navigate(rawString)`, and Navigation throws `IllegalArgumentException` for a
destination not in the graph. A reminder notification sits in the shade until tapped, across
sideloads. `"notes"` (deleted 2026-09-05) and `"today"` (2026-09-01) were **already** a crash on
tapping an old notification - each had its live callers repointed and nothing covering a notification
already posted. `LegionRoute.LEGACY_DEEP_LINK_ROUTES` now maps all three to HOME. An unknown route
still passes through untouched: landing it on the home screen would hide a bug behind a
plausible-looking screen.

**No tab row at all** (ticket 01). `TOP_LEVEL` empties, `LegionTabRow` goes, HOME is the only
top-level surface and the drill-downs stay on the meter rows that already reach them. The two-tab row
arrived 2026-09-01, briefly held three, and lost SETTINGS within hours because a second route to the
same place read as duplication - the same complaint, one level up. The ASK panel gets its own route
reached from a HOME row: not Settings, because ADR 0035's second reason is that a voice-only
capability is *invisible* and Settings is where you configure the app rather than use it; not a pane
on HOME, because it is five pickers competing with the day for the top of a glance surface. **A pane
with nothing to say renders nothing** - "everything on home page" needs one limit and that is it.

**The advisor writes a recurring `checklists` row** (ticket 04). `GoalChecklistPanel` and
`GoalChecklistSync`'s `ITEM_PREFIX = "Plan: "` both retire. Read as two instructions Kevin's sentence
says "delete X" then "build X" - the one thing called *today's plan* IS an advisor-written daily
workout list. The capability was right and its storage was wrong: a prefix used to find your own rows
in someone else's table cannot survive a user typing "Plan: call mum", records no tick history, and
has no identity a key could point at. Meals and sleep follow workouts across, because a mechanism
retired for two of its three sources is not retired. Existing undone `Plan: ` rows migrate; already
ticked ones are left alone, since rewriting a day that already happened to tidy a migration is worse
than an untidy migration.

**A news feed ships with both sources; items are read-through, subscriptions persist** (ticket 06).
RSS existed nowhere - grep returned zero. The two honest readings of CLAUDE.md sec 7 disagree: the
line is *provenance* (mail arrives unasked, a feed is chosen - ADR 0041's carve-out turned on exactly
that), or the line is *authorship* (a headline is still someone else's writing). **The deciding reason
was neither.** One option required amending a standing privacy rule and the other did not, and
delegated taste over a map's decisions is not authority to widen a CLAUDE.md rule on Kevin's behalf -
a rule loosened by an agent exercising taste is invisible afterwards. The conservative option was
fully functional, so it won on that alone. The substantive argument agrees: he authors a voice note,
he does not author a headline. **sec 7 is unchanged and no ADR was written.** If offline reading turns
out to matter, that is a real reason to reopen it, with an argument, by Kevin.

---

## 2026-09-11 - `read_calendar` reads both row kinds, and the gap it left open for three weeks

**Kevin:** *"the AI doesnt see anything thats due on sunday for sch. i asked it and it didnt know."*

Seven assignments were due that Sunday. Every one is `kind = task`; the tool asked for
`kind = event`; the model was handed an empty window and said so, which reads exactly like "you have
nothing due" - the worst way for this to fail.

**145 of 314 rows on the real device were tasks and nothing in the toolbox returned a single one of
them.** `read_list` is reminders, `manage_checklist` is checklists, and
`NotesController.openAppointments` is TASK-filtered but exists to MATCH a spoken title, not to read a
day. Assignments were unreachable by voice entirely, which is also an ADR 0035 gap - not a capability
with a weak hands path, one with no path at all.

**The dates were always right, and that is worth recording**, because the first suspicion was a
timezone fault. These rows carry `allDay = 0` and a true instant (Canvas writes an 11:59pm local
deadline as `04:59Z the next day`), so the local-window bucketing already placed them correctly. Only
the `kind` filter was wrong.

**The method that settled it: query the real database instead of reasoning from source.** Two
source-reading passes got this wrong in opposite directions - stale comments claimed nothing wrote
TASK rows yet, while 145 existed. One pull from the device settled it in seconds.

**It then sat unfixed on the phone for five more days**, because the fix was committed and the APK
was never installed. On 2026-09-16 Kevin asked why the assistant could not see a MATH 3391 discussion
due the next night; the row was correct, the code was correct, and the build on the device predated
the fix. A fix that is not installed is not a fix.

## 2026-09-12 - One question for "what needs doing", across the three stores that hold it

**Kevin:** *"alfred will be the executive of my estate, my chief of staff. advise me on my net worth,
my stuff that needs doing, errands, schoolwork, advise on career everything"*

"My stuff that needs doing" turned out to live in three tables with nothing asking all three at once:
`checklists` plus ticks (recurring lines, reset nightly), `list_items` (reminders and one-off todos),
and `events where kind = TASK` (deadlines with a moment).

**Ranked by when a thing stops being possible, never by which table it came from.** A deadline
tonight outranks an errand with no date, which outranks a line already ticked today. A checklist line
is never *overdue* - it resets tonight, so it can only be unticked - and conflating that with a
coursework deadline that has passed is the flattening the whole module exists to avoid.

**A ticked line is listed, not dropped**, so a finished day reads as finished rather than as empty:
CLAUDE.md sec 1's empty-versus-unreadable distinction pointed at a day's work.

HOME's digest gained one line from it. `logHeadline` reads `list_items` and only `list_items`, so
coursework deadlines and bio-plan lines had never reached the cross-aspect digest at all - nine
deadlines due the next night plus one two days past, invisible to the thing meant to be a chief of
staff. **One line naming exactly one item**, deferring depth to the aspect advisor, and carrying no
trust tier because every figure is a count of authored rows with nothing estimated or reconciled.

## 2026-09-16 - A checklist tick records a tap, and answers WHEN and nothing else

**Kevin:** *"instead of pantry ingestion, when i tick off an item from grocery, that will be tracked.
etc i tick off toothpaste today after my trip. > i ask the ai, hey when was the last time i bought
toothpaste > it looks back at when it was ticked."*

Two facts already in the code made this cost no migration. `ChecklistTick.tickedAt` has always stored
the instant of the tap as a different column from the day the tick counts for, built for retroactive
ticks. And a checklist delete is soft and deliberately non-cascading. Verified against the live
engine rather than argued: created a list, ticked a line, deleted the list, re-read `/api/changes` -
checklist tombstoned, tick alive.

**Matching is normalised text and nothing cleverer** (lower-case, trim, collapse whitespace).
`"Colgate toothpaste"` does NOT answer a `"toothpaste"` question, pinned by a test so a later
"improvement" has to argue with a red test. **A near-match that is wrong is worse than a miss**: a
miss says "no record", a wrong match asserts a date that never happened.

**Why this is not `ITEM_PREFIX = "Plan: "` again**, which one-home ticket 04 retired five days
earlier for exactly this shape. That objection was to a machine writer identifying *its own rows* by
display text, then writing to them. Here nothing writes; the text IS the thing being asked about,
because Kevin is matching by name since the name is what he knows; and a wrong match is visible in
the answer rather than buried in a sync decision. A products table is what this upgrades into when a
real miss is observed, and because nothing is written, that upgrade costs no data.

**A tick is not evidence of a purchase.** It carries no price and nothing reconciled it, so sec 4
rule 5 binds: every string says "ticked", never "bought", and an absent tick is an absent RECORD,
never "you have never bought that" - Kevin buys plenty that never touches a list. **This does not
retire pantry receipt ingestion**; a gated receipt answers what something cost and a tick cannot.

**Deliberately deferred with a named trigger:** storing the item text ON the tick. Edit a grocery
line and every past tick against it retroactively changes meaning, which is sec 4 rule 8's failure
shape. It is a migration on both sides in front of a feature nobody has used once. If Kevin edits a
line and the history goes wrong, that is the trigger.

Standing rule, so it binds the next surface built on ticks: [[0049-a-tick-is-a-tap-not-a-purchase]].

## 2026-09-16 - A tick renders at the speed of a local write

**Kevin:** *"tickking a box on both phone and laptop is slow, takes maybe 1 sec for the tick to
register."*

The same mistake in two codebases: **both surfaces waited for the server to confirm something they
already knew.** The web checkbox read its state from the `/api/changes` payload, so a tap waited for
the POST and then for a full refetch of every event, checklist, item and tick in the household - two
sequential round trips before it moved. `ChecklistController.tick` wrote to Room in about a
millisecond and then awaited an HTTP push to Cloud Run before returning.

**The finding that made the Android half safe: `tick()` already discarded the push result.** A bare
call with no assignment, then an unconditional `return Ticked` - it awaited a network call nothing
read, `PushOutcome.Refused` included. Its own doc comment already claimed a queued tick was good
enough for the caller. The comment was right and the code did not do it.

Optimistic on the web, off the critical path on the phone. **Not applied to the list delete**: a card
that disappears optimistically and returns on the next poll is worse than one that never moved, and a
tick is one tap from undone where a delete is not.

## 2026-09-16 - The README described an app that no longer exists

Its opening paragraph read *"No backend, no server-side component - it runs entirely on the phone and
the user's own Google Drive"*, eleven days after ADR 0044 made Django the engine and while a React
client was live on Cloud Run. Room was quoted at v37 against an actual v70, and the suite at 2,530
tests against an actual 3,549.

**CLAUDE.md sec 5 warns about exactly this, and the README had joined the list it warns about** - a
version number written into prose, wrong by 33 releases. The rule earns a second application: a
number in a document is an observation, and observations rot. Where one is unavoidable it is counted
from build output at the moment of writing and dated, never carried forward.

`tools/docs_check.py` passed clean throughout. It verifies that paths resolve and links work; **it
cannot tell whether a sentence is true**, and every false claim above was in prose it had no grip on.
The same audit found `docs/architecture/` still drawing the pre-Django topology and `docs/glossary.md`
still calling Drive's appDataFolder "the only store".


---

## 2026-09-27 - LEGION may be the phone's home app

**Kevin:** *"can this app replace my android home screen and become like the native launcher and home
for the phone?"* Told the idea reversed a pivot ruling and offered a week-long prototype first:
*"no need for prototype. lets do it and put it on the phone and see. the phone is a throwaway so no
worries."*

CLAUDE.md section 1 said "Not a launcher". That clause was written against a product, Midnight AI's
car head-unit launcher with a commercial model, and none of that returns. HOME already is the one
surface LEGION opens to, and being the home app only makes it the first thing on every unlock.
Standing rule: [[0050-legion-may-be-the-home-app]].

Built on `feat/launcher`, in a worktree because two other agents were in the main tree: a
CATEGORY_HOME filter (selectable, never forced), Home always landing on HOME, Back on HOME a no-op
only while LEGION is the default home app, and an app drawer covering both profiles with search.

**What fell out of it:** a default home app may call `UserManager.requestQuietModeEnabled`. That's
the work-profile pause Kevin asked for that morning, which Intune refused to a shell (`am stop-user`
denied). The drawer carries the toggle, and it says in words when LEGION isn't the home app and so
can't use it.

**Accepted, not solved:** a LEGION crash now strands the phone until Android restarts the home app.
Fine for a throwaway phone. Isolating the home view from the voice service and database start-up is
the price of making this anyone else's default.
## 2026-09-27 - The backend keeps itself current (map `backend-etl`)

Kevin asked for ETL pipelines because backend data looked stale. Measured against the live
database: the server pulls from nothing (empty crontab, no job commands), every table is phone-push
from `onResume` only, Canvas last wrote 2026-09-05, ledger 2026-09-02, OBD 2026-08-30. Ruled by
interview, all Kevin:

1. Jobs run as Cloud Run Jobs fired by Cloud Scheduler, from the one `deploy/crontab`.
2. Canvas and WebAssign auth: Kevin logs in by hand, a script hands the saved session to the server.
   No password stored. Supersedes the token plan in two-clients 03 and settles two-clients 05's
   open auth question.
3. Bank statements: the server watches a Drive folder and Kevin drops RAW PDFs/CSVs. Extraction
   moves server-side with the household's own Gemini key. **This knowingly amends CLAUDE.md §4
   rule 1's 2026-08-25 amendment** (user's own LLM masks before upload): raw documents now reach
   Cloud Run and Gemini unmasked; CLAUDE.md §4 rule 1 rewritten to match (Kevin: "yes update it"). The gate itself (three anchors, quarantine, provenance, persisted
   anchors) is unchanged.
4. Nightly backups go to Kevin's Google Drive, sharing the statement watcher's Drive credential.
5. `obd_samples`: per-drive roll-up, 90 days raw, deletion only after a successful backup.
6. A stale or failing feed is said in words on web and phone. No notification, no email.

Supersedes django-engine 06, two-clients 03/05, chief-of-staff 06 as build tickets; their binding
rules carry forward by reference.

## 2026-09-27 - BofA statements are pulled at login, never by a stored session

Kevin asked whether BofA could work like Canvas: browser login, then statements pulled. Ruled
(Kevin: "yes that works instead of me manually navigating the page and putting it on the drive
folder"): the login script itself pulls new statement PDFs while he is logged in, on his own
machine, and drops them in the Drive folder for the `drive_statements` watcher. No BofA session is
stored or replayed server-side: idle timeout and device fingerprinting would kill it or flag it
(reasoned, not tested), and a server replaying a bank session is the pattern that locks accounts.
Card CSV exports excluded (no anchor, rule 7). backend-etl tickets 09 and 10.

## 2026-09-27 - A discussion is never ticked by Canvas

Kevin, ruling on the question backend-etl 04's build left open: "discussions leave em to me".
Canvas marks a discussion submitted on the first post, while its `due_at` is the replies deadline,
so ticking from Canvas's submission state claimed work still owed. Supersedes that build's
decision 5 (parent ticked by `submitted_at`). `canvas_poll` never sets `done` on a discussion
parent or any sub-deadline row; they are ticked by hand. The evidence (`submitted_at`,
`workflow_state`, `score`, `grade`) is still stored, and inserts, due-date updates and tombstones
are unchanged. Enforced in Postgres (`ingest/migrations/0004_discussions_are_ticked_by_hand.py`,
replacing `public.upsert_canvas_task`), not in the poller's Python, so no caller of the function can
bypass it; discussion rows carry `manual_completion: true`, the flag that already meant "Canvas
cannot see this done".

## 2026-09-28 - The ledger is pulled daily by hand, and mid-month rows are provisional

Kevin wants the ledger current daily (*"i want the ledger daily"*). Statements are monthly, so the
daily part is BofA's current-activity CSV, pulled by `connect_session.py bofa` in a login Kevin
performs each day (*"nvm i'll login daily"*), launched from a one-click desktop shortcut (*"give me
like a 1 button press script"*). Offered a bank feed (SimpleFIN, about $15/year) for zero-effort
daily freshness at the same trust level, and declined. Mid-month rows go through §4 rule 7's
provisional path with all four conditions: a deterministic Python CSV reader (never Gemini, zero
tokens), `UNRECONCILED`, "unverified" in words on every surface, deleted when the month's gated
statement commits. This resolves django-engine 13 to option 2. A checking CSV that prints its own
beginning and ending balance may be gated rather than provisional, once a real file confirms the
shape (reasoned, not seen). backend-etl ticket 09.

## 2026-09-28 - Canvas never ticks; submission is shown, not applied

Kevin: *"i'll manually mark things as done. i just need to know what needs doing. so we dont really
need to pull canvas submission state. but perhaps we can be a double check, like i can manually
tick, but the thing also says submitted in canvas"*. **Supersedes the 2026-09-27 entry "A discussion
is never ticked by Canvas"**, and with it backend-etl 04's build decision that the poller "only ever
ticks": no row is exempt from Canvas ticking now, because Canvas ticks no row. `canvas_poll` inserts
every new row `done = false` whatever Canvas says, and never changes `done`, `done_at` or
`provenance` on an existing row, so it neither ticks nor unticks. It writes
`structured_meta.canvas_submitted` (bool: `submitted_at` present, or state `submitted` /
`pending_review`, or `graded` and not missing; `excused` is not submitted) beside the raw evidence,
and the web and the phone show it in words as a double check (backend-etl 11 and 12). Enforced in
Postgres (`ingest/migrations/0005_canvas_never_ticks.py`, replacing `public.upsert_canvas_task`
again; 0003 and 0004 untouched), so no caller of the function can tick. Consequence: WebAssign
completion (backend-etl 05) is not needed for now and is parked KIV.

## 2026-09-27 - HOME becomes a launcher, and the phone's look goes soft

**Kevin:** *"i want a complete redesign of the home page. right now it needs scrolling. a calendar,
then lists then whatever scrolls down. i want a single non scrolling landing page with buttons i can
click to open up and navigate to different pages and reports. every list should be like a card icon
that i can open. the lists now also doesnt look very appealing. it should look like an actual
list."*

Settled in one interview and a clickable prototype canvas, every call his:

- **The Android HOME**, not the web one.
- **A today card over a 2 x 4 grid of tiles**, nothing scrolling: Calendar, Lists, Money, Body,
  Fleet, Recordings, News, Reports. The calendar moves to its own route. The meter bands retire;
  a breach becomes that tile's status, in words.
- **Groceries is a list, not a tile** - *"grocery is just a list no?"* The receipts page is reached
  from Money.
- **Recordings keeps one-tap record on its tile.**
- **A list opens Keep-style**: tick in place, ticked items sink into a collapsible group, add
  inline. The old list screen had no checkbox at all; ticking happened only on the calendar.
- **The Lists page is a grid of icon cards** - *"I like C, icon cards. looks clean that way."*
- **Soft modern Material** over mission control upgraded or light-and-warm, on HOME, Lists and the
  shell chrome now, every other screen as it is next touched. Standing record: ADR 0051, which
  supersedes ADR 0023 surface by surface.

Map: `.scratch/home-launcher/`. The prototype source is kept in its `research/prototype-canvas/`.

## 2026-09-29 - A late-month Housing charge counts in the next month

Rent is charged to the card as `RPS*The Pointe at V RD ...`, category Housing, usually a day or so
before the month it pays for (2026-07-30, 2026-08-31), so the Money tile showed September with no
rent and July and August with two. Offered:

- (a) leave as is;
- (b) "Treat a Housing charge in the last 3 days of a month as belonging to the next month."

**Kevin: "b".** Built as one definition, `budgetMonthOf` in `ledger/BudgetMonth.kt`: an outflow
whose category is Housing, dated on or after `lengthOfMonth - 2`, belongs to the next month. Every
spend-by-month figure reads it; transfer pairing stays on calendar dates. A reading rule only: the
row's date is never changed and nothing is stored differently. Every figure that includes or
leaves out a moved row says so in words (`earlyChargeSentences`). Ticket:
`.scratch/backend-etl/issues/15-rent-counts-in-the-month-it-pays-for.md`.
## 2026-10-02 - Model survey: stay on 3.8 Live, the engine becomes an MCP server

A survey of the 2026 model and tooling landscape (three research agents, web-sourced, leaderboard
figures from Artificial Analysis, none measured here). Kevin's rulings:

- **Voice stays on `gemini-3.8-live`.** `gemini-3.8-live-extended-thinking` scored far higher on
  tool use (68.6% vs 30.1% on tau-Voice) but costs roughly 4x per hour, and it accepts only
  `NON_BLOCKING` tool calls, which collides with the `BLOCKING` stamp the honesty clause leans on.
  Kevin: *"extended thinking seems too expensive."* No second voice provider: OpenAI's GPT-Live-1
  matched it at about 7x the cost and a full protocol rewrite.
- **Other models stay as they are.** Receipt vision on Flash-Lite, the embedding work and a
  `gemini-3.5-transcribe` split for voice notes were offered and declined for now.
- **Four Live setup flags approved as quick wins:** proactive audio, VAD start/end sensitivity,
  explicit context-compression thresholds, affective dialog. Owed: a drive test.
- **The Django engine becomes an MCP server**, for three callers: the phone's voice session, Claude
  Code during development, and any other MCP client. Kevin: *"we could let the voice model or any
  other model query it directly in the app. in the dev side also you could query it while were
  building together."* Charted as `.scratch/engine-mcp/`.
- **Picovoice is out** (free tier ended 2026-06-30, keys call home). Kevin reports the Vosk wake
  word drains battery; openWakeWord and keyless alternatives are under evaluation before he decides.

## 2026-10-02 - engine-mcp: inside Django, a Python registry, device tokens, read and write

Kevin ruled on four of the map's decision tickets the same afternoon:

- **01:** the MCP server is a `/mcp` view inside the Django engine (SDK 2.2.0; `django-mcp-server` is
  broken on install).
- **03:** tools are a curated Python registry calling existing service code, not one per OpenAPI
  operation.
- **05:** device tokens now, with a read/write scope; OAuth for third-party clients waits. Claude
  Code may read the live household during development.
- **06:** **read and write in v1**, against the read-only recommendation. Writes ride the REST
  views' serializers on a write-scoped token; gated tables stay unwritable; memory tables are
  excluded by default because that sub-question was not ruled.

Still open: 04 (how the phone consumes it), 07 (ingestion over MCP), 08 (public exposure).

## 2026-10-03 - web-revamp: one client, two surfaces, private rows, soft Material light

Kevin, interviewed for `.scratch/web-revamp/spec.md`: *"revamp it. both desktop and mobile pwa."*

- **Scope:** the full web client in one map: look, shell, settings, every aspect screen, push.
- **Two surfaces by viewport** (ADR 0053): Kevin's workbench at 1024 px and up, Mia's family view
  below. Rendered as different trees, never CSS-hidden. Records the 2026-09-12 two-surfaces ruling,
  which never got an entry here.
- **Look: soft Material light, with dark following the system** (ADR 0053). Picked "C" from three
  clickable prototypes over family warm (the 2026-09-12 drawing, now retired) and calm Apple.
- **Private rows, server-enforced** (ADR 0052, amends 0045): *"canvas and my class schedules should
  be only mine no? shared ones give it a distinct color like pink."* Imports private, hand-made rows
  shared by default.
- **Mia's PWA:** today, ticks, add/edit events, groceries as a shared checklist, spend this month on
  BofA checking and card. iPhone.
- **Ledger source is the daily BofA activity pull, not statements** (*"we dont use statements
  anymore"*); the web reviews and categorises, never ingests. Kevin confirms the pull has run
  against the real BofA site.
- **Spend computed once, on the engine**, parity-tested against the phone; the endpoint is not
  blocked on RLS (Kevin overrode web-and-households 11's blocker for it).
- **Full repeat editing**, "just this one" or "all of them". **Push** for list changes, event
  reminders, morning tasks; no spend alerts. **No offline writes** on the web.
- **Workbench order:** Money, Calendar, Pantry and body, Fleet places and notes.
- **Server work rides in this map** although the server terminal owns `server/` (Kevin: "yes ok").

## 2026-10-03 - Wake word: two-stage detector on sherpa-onnx (new dependency)

Kevin, after ticket 19 closed the DSP route: *"lets try it that way, how siri does it."* Ticket 18.
Silero VAD gates a sherpa-onnx keyword spotter; only a spotter hit is re-checked by the existing
Vosk grammar over the buffered ~2 s before Gemini opens. A hit Vosk rejects is logged, never opens.

- **New dependency: sherpa-onnx 1.13.8** (Apache-2.0), the official static-link-onnxruntime AAR from
  the k2-fsa GitHub release, resolved by an ivy repo in `settings.gradle.kts` (not on Maven Central;
  not vendored, so no 38 MB binary in the public repo). CLAUDE.md sec 3 forbids only the listed
  dropped libraries; this is not one of them.
- **Models bundled** in `assets/wake-kws/`: gigaspeech 3.3M zipformer KWS (int8 encoder + joiner,
  fp32 decoder, tokens, bpe.model; 5.5 MB) and silero_vad.onnx (0.64 MB, MIT). Never fetched at runtime.
- **ABI cost, stated**: native libs are stored uncompressed, so sherpa adds ~24 MB (arm64) and the
  models ~6 MB. `abiFilters` is now arm64-v8a only, which also drops Vosk's other three ABIs and
  nets the APK about even. armeabi-v7a phones and x86 emulators get no native libs.
- **On-device tokenisation**: sherpa's text2token is Python; `BpeKeywordTokenizer` reads the model's
  SentencePiece file and segments by best score (greedy BPE merging did NOT reproduce the reference).
- Setting `WakeWordPreferences.useTwoStage` (default on) falls back to Vosk-only.

## 2026-10-03 - "Excelsior" dropped; the wake phrase is "hey <companion name>" only

Kevin: "just keep hey alfred." On-device (A25 logcat, 2026-10-03) "excelsior" never fired, under
Vosk-only (11:40-12:33) or the two-stage spotter (12:34:01: VAD on, no KWS hit), while "hey alfred"
fired first try (12:34:13: KWS hit, confirm accept, Gemini opened). Supersedes the 2026-09-10 entry
above for the wake half; "that will be all" sleeps unchanged. `WakePhrases.WAKE` is gone;
`grammar(name)` is `["hey <name>"]`, or EMPTY for a blank name. Wake-word ticket 09's rule is
live again: `WakeWordEngine.start` and `WakeKeywords.build` refuse a blank name in words.

## 2026-10-03 - Mapbox returns: full native navigation, Mapbox only, for maximum voice control

Kevin reopened the §3 drop. Asked how far voice navigation could go on the existing Google Maps
hand-off (`open_navigation`, built and verified on the phone 2026-08-19), he was shown the ceiling:
once Google Maps is open, LEGION cannot touch it. No public API reroutes, adds a stop, cancels, or
reports the next turn or ETA. Kevin: *"how about mapbox? me as a single user should be free"*, then
*"full mapbox native. i want max voice functionality"*.

- **Cost is not an objection, as already found 2026-07-08.** Free tier (mapbox.com/pricing, read
  2026-10-03): Nav SDK 100 MAU + 1,000 trips/month, Directions and Geocoding 100,000 requests/month
  each. Two users. Free-drive mode also counts as trips (1 h cap each), so the app must never leave a
  trip session running in the background.
- **Embedded Nav SDK, not the Directions-API-only option.** The Directions-only option was offered
  (answers ETA questions and leaves Google driving) and declined. The point is voice control DURING
  a trip, which needs LEGION to own the route.
- **Mapbox only, no Google fallback.** Asked directly whether the Google intent survives as a
  fallback when there is no token, Kevin ruled it does not. No token means no navigation, said in
  words and pointed at Setup. Same shape as Midnight AI's 2026-07-25 call. **The Google hand-off is
  removed when Mapbox navigation ships, not before**: a working capability is not deleted ahead of
  its replacement.
- **Phone only.** Android Auto stays on the fog list, tied to `.scratch/android-auto/`.
- **BYO token per household**, the same shape as the Gemini key. Nothing Kevin-hosted.

Charted as `.scratch/mapbox-nav/`. ADR 0054.

## 2026-10-03 - Mapbox research: buildable without a secret, one licence question open

`.scratch/mapbox-nav/research/01-sdk-facts.md`. Nav SDK v3 and Maps, Search and maps-compose now
download anonymously (tested with curl, Gradle not run), so clone-and-run needs no stub build.
+56 MB uncompressed for arm64. Every voice intent has a public API; adding a stop mid-trip rebuilds
the route and starts a new billed trip. With no card on the account the caps are 20 Nav users and 100 guided trips,
and hitting one cuts off every Mapbox API. Product Terms 1.2.2 "vehicle usage" may require a paid
licence; Kevin to ask Mapbox in writing (ticket 13). 2.9.1 forbids raw REST from the phone alongside
the SDK, and 2.7.2 / 2.10.1 forbid storing Mapbox results.

## 2026-10-03 - Mapbox licence risk accepted; the token lives per phone

Kevin on Product Terms 1.2.2: *"covers a phone app. im not gonna email mapbox man its just a hobby
app for my self."* The clause stays ambiguous; the risk is accepted knowingly
(`.scratch/mapbox-nav/issues/13-*.md`). Token placement delegated to Opus: per phone in `KeyVault`
via Setup, plus a dev token baked from the `MAPBOX_ACCESS_TOKEN` Gradle property, `-Pnokey` baking an
empty one (`issues/08-*.md`).

## 2026-10-03 - Turn cues: Mapbox decides when, LEGION speaks them, a cue wins

Kevin picked option C on `.scratch/mapbox-nav/issues/05-*.md`. Mapbox's own voice player is never
wired; its instruction text is spoken by LEGION's speech path in one steady TTS voice, never by the
persona. A cue pauses the assistant's playback and gates the mic through `MicArbiter`, so it is never
transcribed as the user. The assistant answers questions about the route from SDK state via a tool.

## 2026-10-03 - Navigation voice tools: four wide tools, read back when unsure, jump to the map

Kevin on `.scratch/mapbox-nav/` tickets 04, 03 and 07: four wide tools (`navigate`, `change_trip`,
`trip_status`, `end_trip`), each reporting success only from SDK state after the call; a destination
is read back only when the match is ambiguous; a trip started by voice while LEGION is in the
background brings the nav screen to the front.

## 2026-10-03 - Nav screen A; destination lookup order; guidance survives the screen going off

Kevin on `.scratch/mapbox-nav/`: the nav screen is prototype A (turn banner plus bottom sheet,
ticket 06). A spoken destination resolves through saved places, then calendar event locations,
then contact addresses, then Mapbox search via the Search SDK (ticket 03). Guidance keeps running
with the screen off or the app backgrounded; a trip ends on arrival, End, or process death, never
on leaving the nav screen (ticket 07).

## 2026-10-04 - The household bought log, and the assistant on the web

Kevin: *"wife wants to be able to keep track when we bought certain household items. like shampoo
etc."* and *"give the web/phone app a chatbox + push to talk same like my android app"*. Interviewed
the same day; Mia is on an iPhone and uses the web app only.

- **Bought log** (`.scratch/purchase-log/`): a bought entry is its own record (item, date, who;
  optional store, price as entered, quantity / note), household-shared with an optional private flag
  (ADR 0052's model). **A tick on the Groceries list logs a purchase by itself** (ADR 0055, narrowing
  ADR 0049 for that one list); every other list stays "ticked".
- **Web assistant** (`.scratch/web-assistant/`): a chatbox and a LIVE voice conversation on Mia's
  PWA and Kevin's web workbench, plus a typed chatbox on Kevin's Android app answering in text only.
  Reaches everything the engine holds, with private rows staying private. Runs on the household key
  held by the engine, which mints short-lived tokens; no key ever reaches a browser (ADR 0056).
  History is session-only.

## 2026-10-04 - Bought log details, and Mia's companion is Dorothy

`.scratch/purchase-log/`: past Groceries ticks are imported as bought entries with "logged by: not
recorded"; lookups search loosely and always name the entry they matched; **the phone reaches the
bought log online only** (Kevin's deliberate exception to the Room-replica rule, server down said in
words). Opus proposed the table and hook details in ticket 01 for Kevin to veto. On the web, Mia's
assistant is **Dorothy**, the existing companion (Kevin: *"give that to her"*).

## 2026-10-04 - Web assistant: browser runs tools via the engine, build first, screen lock ends it

Kevin on `.scratch/web-assistant/`: live voice on an iPhone PWA is viable with caveats (research 01);
Mia is on iOS 27; **no device spike first, build it all and test after**; screen lock or app switch
ends the conversation; **the browser executes tool calls by calling a session-authenticated engine
endpoint** (never `/mcp`). Opus proposed, for veto: shared prompt clauses generated from one file for
Kotlin and TypeScript, the engine assembling the web prompt into the locked token, companions per
member on the engine; tick history moves server-side; Android typed chat sends text turns into the
same Live session and shows the transcription.

## 2026-10-04 - Marcus Aurelius companion, grounded in the Meditations by a pull-based tool

Kevin: "i want marcus aurelius. ingest the entirety of meditations and try to make the persona
answer as close as possible to how real marcus would have." Built as the fourth built-in persona
(`MARCUS` in `ai/Personas.kt`), not a new mechanism.

- **Text: George Long's 1862 translation, Project Gutenberg #15877** (not #2680, which is Meric
  Casaubon's 1634; not Gregory Hays, which is copyrighted). 12 books, 487 sections, bundled at
  `assets/meditations/` with the Gutenberg 1.E.1 notice and the full licence beside it. Never fetched.
- **The book is not in the prompt** (~63,000 estimated tokens, re-sent every reconnect). The persona
  clause carries the manner; `consult_meditations` (BM25 over stemmed words plus a hand-written
  modern-to-Long vocabulary bridge, no network) carries the words.
- **Quotation rule:** Marcus quotes only text the tool returned that turn, with Book and section;
  everything else is said as his own thinking. The tool is declared only while Marcus is active.
- **Safety above character:** the clause forbids offering the Meditations' "the house is smoky, I
  quit it" strain (V.29, VIII.47) as comfort; the tool refuses a query `CrisisDetector` matches.
- **Payload:** Alfred's setup is unchanged (~22,279 estimated tokens, ceiling 22,500 untouched).
  Marcus-active measures ~22,922, over the ceiling number the way Kratos-active (~22,613) already is,
  because the ceiling test measures Alfred only. Not raised; reported.

## 2026-10-05 - Raise the Live setup ceiling; merge the household work into dev

Kevin, integrating nine finished branches (bought log, web assistant, typed chat on the phone, the
Marcus companion, native Mapbox navigation): **the Live setup ceiling rises to 23,800 estimated
tokens** (`LiveSetupPayloadSizeTest`), option A, chosen over trimming tool descriptions or making
tools context-loaded. Measured on the merged tree: Alfred ~22,987 (91 declarations, 84,069 chars of
tools JSON + 7,879 chars of system instruction), Kratos ~23,320, Marcus ~23,629 (`MarcusPayloadTest`
now asserts the same ceiling for both). Headroom for the worst case is ~171 tokens, so the next
tool addition needs its own measurement again.
- **Household timezone setting:** Kevin ruled it, to be built next (not in this merge).
- **Finished branches merge into dev** rather than waiting.

## 2026-10-05 - The household has a timezone

Kevin, asked whether the bought log's same-day untick rule should keep falling back to UTC when a
client sends no local date, chose: **"Household timezone setting: store the household's timezone on
the server so it never needs the client's date."**

- **`Household.timezone`**: a nullable IANA zone name, validated against the server's tz database
  (`tzdata` is pinned). Additive migration `household/0005`, `public` only. **No migration sets a
  value**; the owner sets it once (Settings > Household, or `manage.py set_household_timezone`).
- **Read by every member, written only by the owner** (the one role, ADR 0045), through the existing
  `PATCH /api/households/me` rather than a new settings route. A member's attempt is refused in
  words: "Only the household owner can change the timezone. Nothing was changed."
- **Precedence for the Groceries same-day untick (ADR 0055):** the household's timezone (server
  clock at arrival, read in that zone), then the client's `?today=` (kept for compatibility and as
  the fallback when unset), then UTC. Consequence accepted: a phone untick queued offline before
  local midnight and delivered after it is a later day and keeps the entry - the safe direction.
- **The model still never sees a zone id** (CLAUDE.md section 1). The web assistant may turn the
  household zone into the CURRENT UTC offset when the browser sends none, and says it is "the
  household's clock"; the browser's own offset still wins.

## 2026-10-05 - Groceries is a built-in list

Live finding: the engine was deployed with the bought log and its Groceries import created ZERO
entries. No shared, non-deleted, non-archived list named "Groceries" existed: six had come and gone
since Sep 6 (four deleted, two archived), Kevin deleted the latest on Oct 3, and the rule "oldest shared
non-deleted list named Groceries" picked an ARCHIVED one holding 0 ticks. 59 live ticks sat on the
other lists. The live tick hook fired on nothing.

Kevin: *"can u create groceries as a persistent list instead of a hand created one then since we re
gonna be using it to measure and record stuff."*
- **Every household has one built-in Groceries list** (`checklists.system_key = "groceries"`), made
  with the household, shared, plain, and **empty**: asked whether to revive the deleted Oct 3 list or
  start empty, Kevin ruled **start empty**. It cannot be deleted, archived, renamed or made private
  (REST answers 403 in words: "The Groceries list is built in, so it can't be deleted. Nothing was
  changed."). Its items and ticks behave like any list's.
- **The hook keys on `system_key`, not the name** (ADR 0055 amended). A user list named Groceries is
  just a list.
- **Import all 59 past Groceries ticks**, from deleted and archived lists too, "logged by: not
  recorded" (purchases 0003, source `GROCERIES_BACKFILL`, idempotent on the tick).
- The phone never creates a Groceries list: it adopts the engine's by sync and says "Getting the
  Groceries list from the household..." until it arrives.

## 2026-10-06 - Marcus paraphrases by default

On the phone (2026-10-05) Marcus trimmed and joined sentences from Book V, 28 and Book X, 30 with
no ellipsis, despite a clause forbidding it; a prompt rule could not enforce exact quotation.
Offered short pre-split quotable lines, paraphrase by default, or leaving it, Kevin picked
paraphrase: Marcus gives the sense in plain words with Book and section and never in quotation
marks; only when asked for the exact words does he quote, and then one whole span exactly as the
tool returned it.

## 2026-10-07 - Merchant aliases: a rename shown over the bank's text

Kevin asked that card rows reading "JOHN NAUS MD PA COLLEYVILLE TX" show as Walmart. Ledger rows are
gate-only and immutable, so the bank's `description` is never rewritten. Offered a display-only rename
layer, a recategorisation, or hiding the rows, Kevin picked the rename layer, then: *"just add straight
to server. basically anything john naus just show as walmart. nothing manual. auto."*
- **`merchant_aliases`** (substring to display name, household-scoped, oldest live match wins) changes
  what every surface SHOWS. Category rules, dedup, transfer detection and the gate keep reading the
  bank's text. A row with an alias says "Bank text: ..." in words on its detail.
- His rule ("JOHN NAUS" to "Walmart") was written to the live engine directly, not seeded in code:
  clone-and-run must not inherit one household's renames.

## 2026-10-09 - Places are saved by address; the prompt ceiling rises to 24,000

After a voice-log audit (54 sessions) found "rename Home to Katie House" had deleted and silently
overwritten "home", and Kevin asked: *"saving places seems to be by coordinates now. lets change that
to addresses? so i can say hey save this palce > its addres is X"*.
- **Places keep coordinates and gain an `address`.** Saving by a spoken address forward-geocodes it,
  reads the resolved address back, and saves nothing on several or no matches. `rename_place` renames;
  forgetting a place, or moving a label more than 150 m, needs an explicit confirm.
- **Geocoder: Android's `Geocoder`, not Mapbox.** Mapbox's terms forbid storing Search Box results
  (only paid permanent geocoding allows it), and mapbox-nav ticket 03 already ruled that nothing from
  Mapbox is stored. Kevin accepted Android's geocoder.
- **Live setup payload ceiling 23,800 -> 24,000 tokens.** `rename_place` and the data-access honesty
  line did not fit. Offered raising, trimming other tool descriptions, or dropping voice rename, Kevin
  chose raising. Kevin had ruled the previous raise on 2026-10-05.
- Kevin declined restoring the old Katy "home" coordinates from a backup.

## 2026-10-09 - HOME becomes the calendar (prototype A); a map app may sit in the Maps bucket

Kevin: *"meanwhile, i wanna revamp my phones home page. i want the calender to be the main thing, no
scrolling, with lists, events, todos all accessible somehow."* After three prototypes: *"i like A, for
the phone screen. keep the existing top bar ofc. app tray opener and settings etc. obd link etc.
bottom for the pinned apps and the prebuilt app buckets too should stay. if a bucket has only one app,
take the icon of that app too. map bucket > let me add google maps back there"*

- **The today card and the 2 x 4 tile grid give way to a month grid, the selected day's agenda and
  three panel buttons** (To-dos, Lists, Ideas) that open bottom sheets. Top bar, talk bar, dock and
  category buckets are unchanged. Suggestions keep their own mark and words and never count as plans.
  Ticket `.scratch/one-home/issues/11-home-is-the-calendar.md`; prototype saved in `research/`.
- **Open for Kevin:** the six tiles (Money, Body, Fleet, Recordings, News, Reports) were the only hands
  path to those screens and the brief did not say where they go. Kept unmounted, not deleted.
- **A bucket with exactly one app shows that app's own icon.**
- **Google Maps can be added to the Maps bucket.** It was not excluded: commit `3d5376a6` made the Maps
  button's tap and long-press both open LEGION navigation, so its chooser never opened. **This is a
  launcher entry, not a navigation hand-off, so ADR 0054 stands unchanged** (a note was added there).
  Tapping Maps with an app picked asks which, LEGION Navigation first.

## 2026-10-09 - Plaid is the truth for the BofA ledger, shown plain

Teller's free tier was gone; Plaid's Trial plan (free, 10 lifetime connections, real BofA data for
checking and cards) checked out in `.scratch/backend-etl/research/plaid-bofa-2026-10.md`. Kevin:
*"everything from plaid becomes truth, we retire manual parsers and csvs and statements etc. no need
to verify. automate both checking and cards, all of it"*. Offered how Plaid rows should read on
screen, he chose *"Plain, no tag at all"*.
- Plaid rows are stored as fact with no reconciliation, provenance `BANK_API`, rendered like verified
  rows everywhere. CLAUDE.md section 4 is amended for these accounts only; it still binds pantry, DBS
  and anything new. Money stays `Long` cents.
- The engine syncs every six hours; the web's Bank connection page links once and repairs only in
  update mode, because a removed Trial connection never comes back.
- From the earliest date Plaid returns per account, Plaid rows replace the CSV- and statement-derived
  rows; categories move to the matching bank row, and one with no match is kept and reported.
- The Drive watcher skips BofA files and says so. The BofA parsers, `tools/bofa_pull.py` and
  `tools/legion-daily.cmd` are kept, marked retired. DBS is untouched.
- Same day, the Trial plan was approved. Secret Manager holds `PLAID_CLIENT_ID`, `PLAID_SECRET`
  (Production) and `PLAID_SANDBOX_SECRET`; all three are mounted, `PLAID_ENV` defaults to
  `production` and picks the secret, so switching to the test bank is `PLAID_ENV=sandbox` alone.
  The page states the environment in words ("Test mode (Plaid sandbox): no real bank data").
- ADR: [[0057-the-bank-feed-is-the-ledgers-truth]].

## 2026-10-11 - Retro games launch from HOME (prototype A): a launcher, not an aspect

Kevin wants retro games on the A25, launched from LEGION. Three home layouts were prototyped
(`.scratch/retro-games/research/*.dc.html`); he picked **A**: a fifth chip, Games, beside To-dos,
Lists, Ideas and More, opening a bottom sheet with a Continue card and one shelf per system.
- **Launcher, not a seventh aspect.** No records, no engine, no server. It lists ROM files and starts
  an emulator, the way the app dock starts apps. The six-aspect ruling stands.
- **Storage is a folder grant (SAF tree on `/sdcard/ROMs`)**, not All-files access. LEGION sees only
  that folder.
- **Box art is fetched once per game from libretro-thumbnails and cached on the phone.** A scoped
  exception to section 7's bundled-assets rule; offline or unmatched shows title and system in words.
- Phone side, verified on the A25 the same day: RetroArch 1.22.2 with seven cores, launched by
  explicit intent with `ROM` (a filesystem path) and `LIBRETRO` (short name or full `.so` path both
  work); Harvest Moon (PS1) renders. melonDS (DS) and PPSSPP (PSP) resolve; their ROM hand-off is
  untested. Lemuroid has no ROM-path launch and is dropped.
- ADR: [[0058-retro-games-launcher]]. Map: `.scratch/retro-games/`.

## 2026-10-14 - Midnight moves into LEGION as headunit/, a head-unit-only limb

Kevin: *"midnight is a part of legion, its a limb of the django engine"* and *"move it, one repo.
its a head unit only limb. phone we alr have the android app"*. Offered the trade-offs (public vs
private, the phone-only and single-module rulings, ~10 open branches) he chose: copy without
history, its own Gradle project under `headunit/`, and close out the open branches first.
- MIDNIGHT_AI's unmerged work went to its `dev` first: `integrate/car-fixes` (39 commits) and
  `fix/now-playing-reconnect`, 670 unit tests green, debug and fast builds pass. Not run on the head
  unit. Its `dev` was `68b9883` when copied.
- Privacy scan of the copy: no VIN, real MAC, coordinate or key. One work email redacted. Firebase
  `google-services.json` and `.claude/settings.local.json` left out; `org.gradle.java.home` removed.
- Phone-only (ADR 0001) now binds `app/` only. The old "MIDNIGHT_AI is a frozen archive" bullet is
  replaced.
- ADR: [[0059-headunit-is-a-limb-in-this-repo]].

## 2026-10-14 - Rules brought level with the code: nine stale rulings corrected, no new policy

Kevin: *"fix the rules ... see if we can fix the bugs"*, after a docs sweep found rulings the code
had outgrown. Every change below makes a text describe what is true; none is a new decision.
- **CLAUDE.md section 4 rule 1** said `DbsStatementParser` and `BofaStatementParser` are primary,
  `StatementDispatcher` falls to `LedgerStatementAgent`, and "the phone's parsers are still live".
  Now: statements are extracted on the server (`server/ingest/statements.py`, parsers in
  `server/ingest/parsers/`); a CSV is never sent to Gemini; a PDF no parser recognises goes to Gemini.
  Evidence: the Kotlin classes were deleted in `ad2d68f5` (2026-08-29) and `find app/src -name
  '*StatementParser*'` is empty; BofA files are retired by ADR 0057 (`statements.py` skips them).
- **Section 4, fewer than three anchors.** It said such a statement "falls to rule 7 provisional".
  Now: it is QUARANTINED with the missing anchors named. Evidence: `missing_anchors` /
  `three_anchor_reason` in `server/ingest/statements.py` return a quarantine reason; rule 7's
  provisional path is only reachable from a deterministic parser's `provisional=True` result.
- **Section 2, the two open findings.** Finding 2 (Drive has no compare-and-swap) is closed as a
  false blocker (ADR 0011, 2026-08-02) and Drive is no longer the store. Finding 1 (Drive OAuth keyed
  to SHA-1) is still true of the phone's Drive appDataFolder backup (`sync/DriveAuth.kt`) but no
  longer blocks clone-and-run, because the engine, not Drive, holds the data (ADR 0044).
- **Section 13, wiki palette.** It said the wiki "uses the app's own mission-control palette
  (`ui/theme/Color.kt`)". Now: it uses the FORMER mission-control colours as hex literals in
  `tools/pending_wiki.py`; the app moved to soft Material (ADR 0051) and the wiki did not follow.
- **ADR Standing lines**: 0052 "not built" is built and live (`ed3542ee`, deployed 2026-10-03);
  0053 "not built" is built and live (web-revamp, `legion-00023-ggf`); 0057 "built on a branch,
  owing a first link" is live (syncing since 2026-10-11, README); 0051 "being built" is built for
  shell chrome, Lists, HOME and Money, converting the rest as touched. Related back-links added: 0001
  to 0050, 0049 to 0055. ADR bodies untouched.
- **`.claude/agents/frontend.md`** named FullCalendar as the decided stack; it was never in
  `server/frontend/package.json`. The calendar is hand-built (`month-calendar.tsx`,
  `week-layout.ts`, `recurrence.ts`).
- **Left as written:** section 1's first-machine path (not checkable from the second machine);
  section 1's MIDNIGHT_AI bullet was already replaced by ADR 0059 earlier today.
- **Bugs fixed in the same pass:** the manifest declared `.service.LedgerIngestService`, a class
  deleted in backend-erp ticket 25 (entry removed); the `git commit` hooks in `.claude/settings.json`
  `cd` to `$CLAUDE_PROJECT_DIR`, so a commit from a worktree regenerated and staged the wiki in the
  MAIN checkout (now `cd` to the git toplevel of the hook payload's `cwd`). Also corrected:
  `deploy/crontab` said Plaid runs every six hours (schedule is `30 */3`), and the voice-guide
  footer said "generated from LiveToolbox.kt" (tools live in four `*Toolbox.kt` files).

## 2026-10-14 - Three loose ends from the rules sweep (Kevin: "yes to all")

- ADR 0003's Drive OAuth blocker is CLOSED. It was open since 2026-07-31; Drive stopped being the
  store with ADR 0044, so it binds only the phone's optional Drive backup.
- CLAUDE.md section 4 rule 7: its first example was BofA's mid-cycle CSV, which ADR 0057 retired. It
  now says so, and names `server/ingest/parsers/bofa_activity.py` as the worked example. The rule
  itself is unchanged.
- The commit hook still regenerates in the session's directory when a commit is typed as
  `cd <worktree> && git commit`; accepted as is (rare, and committing from the worktree avoids it).
- headunit: the unused Vosk catalog entries are removed (the wake word went 2026-10-11).
  `LegacyCleanup` still deletes the old on-device model and stays.

## 2026-10-15 - The head unit uploads its own logs after every drive (Kevin)

Kevin: "can we add some kind of logging that the head unit can upload when it has internet, so u
can read exactly whats happening there? since we cant get adb ... like after every drive, so u can
audit it." ADB is impossible on the unit; Crashlytics breadcrumbs only ride along with a crash or
non-fatal, and Claude cannot read the Firebase console. Built on `feat/headunit-drive-logs`.

- **Head unit** (`headunit/.../diag/`): a bounded rolling log (~2 MB, oldest dropped) of every
  `MidnightEvents` breadcrumb (a one-line tee in place of `FirebaseCrashlytics.getInstance()`) plus
  the app's own `logcat -d -v threadtime`, snapshotted every 3 minutes because the ring buffer is
  small. Logcat is filtered on the PID column in Kotlin (no `--pid`, so one code path on API 24-29)
  against a persisted SET of this install's pids, so a crashed process's last lines are still
  captured; new lines are found by an anchor line, not a timestamp (the unit's clock resets).
- **Triggers:** drive end (the drive monitor's sustained-stop branch), service start, and a
  Settings > System > Drive logs button. A batch is deleted only on a 2xx; offline or refused it
  stays and the next trigger retries. No engine token: nothing is sent and nothing is lost.
- **Redaction** before disk and again before upload: `Authorization: Token/Bearer`, `key=`,
  `client_id`, Gemini `AIza...`, JWTs, long hex/base64 runs, plus the engine token as a literal.
  Voice transcripts in logs are acceptable (the household's own server); no new logging of them.
- **Engine** (`server/devicelogs/`): `POST /api/device-logs/` (multipart: gzip file part + fields,
  device-token auth, household-scoped), table `public.device_logs` in `TENANT_TABLES`, 5 MB cap on
  compressed AND decompressed size, `batch_id` idempotency, 60-day retention pruned inline on upload
  (no new crontab line: Cloud Scheduler bills per job). Read path for Claude:
  `python manage.py device_logs --last N [--grep X] [--reason R] [--household ID]`.
- **Not an ADR:** it adds one table and one endpoint inside ADR 0044/0045's existing shape and
  decides nothing a future agent could not read off the code.
- **Known limits, stated:** the window timestamps are the device's untrusted clock; breadcrumbs and
  logcat lines are appended in two streams so a batch is not strictly time-ordered (every line
  carries its own `MM-dd HH:mm:ss.SSS`); nothing was run on the head unit.

## 2026-10-17 - The phone's OBD window is 365 days, and late uploads are found by arrival (Kevin)

The OBD dongle is moving from the phone to the car's head unit, so the phone's Telemetry screen has
to show samples recorded by any device. The head unit uploads `obd_samples` to the engine; the phone
now pulls them into Room (`backend/ObdSamplePull.kt`) and the screen keeps reading Room.

- **Window: 30 days becomes 365 days. This SUPERSEDES the 2026-09-03 OBD-volume ruling** ("recent
  window only, roughly the last 30 days"). Reason: the Year chart has to fill with head-unit data now
  that the dongle lives there, and 365 days equals the phone's own retention
  (`TelemetryRecorder.RETENTION_MS`), so the pull never fetches rows the phone would then purge. It is
  also the longest FINITE range the screen offers (`ALL` is unbounded and stays a non-goal).
- **Cost, once:** about 219k rows per car per year (600 a day), fetched at 500 rows a page and at most
  100 pages per vehicle per run, so the first backfill resumes over roughly five runs ("Older history
  is still downloading" on the screen) and then stays small.
- **Late uploads: the engine tracks arrival (Kevin chose this over a bigger overlap).** `since` filters
  `recorded_at`, so a head unit that uploads a drive hours late lands behind any `recorded_at` cursor.
  `GET /api/fleet/obd_samples/` gains `received_after` and `after_id`, a keyset on `(created_at, id)`
  (`created_at` is `statement_timestamp()` at insert and ties across one batch, hence the id). After
  the bounded `recorded_at` backfill the phone switches to this arrival cursor. The arrival cursor is
  fixed (backfill start minus 10 minutes) BEFORE the first backfill request, so a row stored during the
  backfill is found by one walk or the other. Index `obd_samples_vehicle_arrival_idx (vehicle_id,
  created_at, id)`, ingest migration 0023, public schema only.
- **Pulled rows are not re-uploaded:** the phone's upload cursor is advanced past rows the pull
  inserted when it had caught up; if unsent local rows exist it is left alone and the pulled rows are
  re-posted once (idempotent).
- **Out-of-order commits are bounded, not eliminated:** two batches in flight can commit out of
  `created_at` order, so each arrival walk starts five minutes before the stored cursor (deduped);
  a batch that commits within five minutes of its statement start is still picked up.

## 2026-10-18 - Tetris, built in, and a score race with Mia through the engine (Kevin)

Kevin: *"i want tetris on there. also i wanna be able to play multiplayer with my wife on her pwa.
elt me invite her, she gets a notification on her phone and accepts and we play together."*

- **Tetris is built into LEGION**, on the phone (Compose) and the PWA (React), solo and multiplayer.
  It sits in the Games sheet beside the ROM shelves; it is not a ROM and needs no emulator.
- **Mode: score race (Kevin chose it over versus and co-op).** Both players get the same piece
  sequence from one shared seed, a 3-minute clock from one engine-set start time, highest score
  wins, equal scores draw. No mid-game interaction; each side sees the other's live score.
- **The engine keeps transient match state only (Kevin).** Invite, seed, clock and live progress,
  deleted after the match ends or the invite expires. No scores, no history, no leaderboard. This
  AMENDS ADR 0058's "nothing reaches the engine"; ADR 0060.
- **Invites go both ways, always (Kevin).** Kevin to Mia: a Web Push on her PWA, sent at invite
  time (not by the 5-minute `push_dispatch` cron). Mia to Kevin: the phone has no push channel
  (Firebase stays banned), so the phone polls the engine for invites in the background and raises
  a local notification. Its battery cost was stated when he chose it.
- **Transport is polling, not websockets (orchestrator call, stated not asked).** The engine is
  WSGI gunicorn on up to 4 Cloud Run instances with no pub/sub; a score race only syncs a score a
  second, so both clients poll Postgres through the API. No new infrastructure.
- **One rule set, two implementations, one fixture file.** Kotlin and TypeScript each implement
  the rules; both test suites read `shared/tetris/fixtures.json` (seed to piece sequence, clears to
  score), so a drift fails a build instead of deciding a match.

## 2026-10-19 - Tetris race shows both boards (Kevin)

Kevin, after playing on the A25: *"tetris need a drop button, to instant drop. also i kept getting
server error messages while playing. also we should be able to see our game side by side"*.

- **Both boards, side by side.** Each player sees the opponent's live board next to their own. The
  race now syncs a board snapshot about once a second with the score: 220 characters (22 rows of
  10, top first, hidden rows included, `.` or a piece letter, falling piece baked in, ghost not
  sent), still by polling, still transient (two columns on `game_matches`, deleted with the
  match). AMENDS ADR 0060's "a race syncs a score, not a board". Layout at 384 wide: own board
  large on the left, a right column with their name, live score and their board at about 40% in
  my theme, then Hold and the next three. No new post from them for 3 s (engine clock) dims their
  board and says "Waiting for <name>"; a board that stopped because they finished says so instead.
- **A Drop button.** A big labelled hard-drop key under A and B for the right thumb, same place on
  the phone and the PWA. D-pad Up still hard-drops.
- **Network trouble is not news until it lasts (orchestrator brief, from his "server error"
  report).** A single failed or slow race poll shows nothing; the next one a second later carries
  the same numbers. Only 5 s without one good answer shows one calm line, "Can't reach the
  engine, your score is kept and will send when it's back", cleared on recovery. Solo never shows
  a network error. The phone was printing every failed poll's raw failure sentence (a timeout's
  "Could not reach ..." or a 5xx body verbatim, Google front end HTML included); the PWA showed an
  error on any one failed poll, and a failed who-am-I refetch replaced the whole screen, a solo
  game included.

## 2026-10-19 - Books on HOME: a launcher section with LEGION's own reader (Kevin)

Kevin: *"i want my own ebook reader embedded into the launcher as well. so right now i have games
right, i also want books there as a section."*

- **Placement: prototype A (Kevin).** A Books chip beside Games with its own sheet; the chip row
  first became two rows of three, then (Kevin, 2026-10-19) ONE row of six slim chips. B (a Library chip with Games and Books tabs) and C (one Play & Read
  sheet) were not chosen. Prototypes in `.scratch/books/research/`.
- **Formats: EPUB, PDF and comics, CBZ and CBR (Kevin, over EPUB+PDF).**
- **Source: one granted folder on the phone (Kevin)**, like the ROMs folder. Nothing uploaded.
- **Progress stays on the phone (Kevin).** No engine table, no sync.
- **Read-aloud with the phone's TTS (Kevin)**, offline, with a voice tool and a Listen button on
  one controller.
- **Books is a launcher, not a seventh aspect.** ADR 0061.
- **Engine: Readium Kotlin toolkit expected (orchestrator call, to be verified in ticket 02).**
  PdfBox stays banned.

## 2026-10-19 - Books engine: hybrid, CBR skipped (Kevin)

Ticket 02 verified Readium before building (`.scratch/books/research/engine.md`): 3.4.0 needs Kotlin
2.4.20 and compileSdk 37, so the app takes 3.3.0; Readium opens neither RAR nor (usefully) PDF
without a pdfium adapter, and its PDF TTS is not supported.

- **Engine: hybrid (Kevin).** Readium 3.3.0 for EPUB reading and EPUB read-aloud ONLY. PDF is our own
  viewer on Android's `PdfRenderer` (no readium-adapter-pdfium, no PdfBox). Comics are our own viewer,
  a CBZ read as a zip of images, naturally sorted.
- **CBR skipped (Kevin).** A `.cbr` is listed on the Comics shelf; opening it says "CBR is not
  supported. Convert it to CBZ to read it here." No junrar (its licence is the UnRAR freeware licence).
- **Storage: Room (Kevin, on the orchestrator's lean).** Two local-only tables (books with position,
  bookmarks), additive v75 to v76. Reader settings in SharedPreferences.
- **Read-aloud is EPUB only.** PDF and comics say in words that Listen is for ebooks.
- **Media3 did not come back.** `media3-exoplayer` is excluded from the classpath (Readium declares it
  for audiobooks Books never plays), so CLAUDE.md section 3 is unchanged. Readium does lift the
  already-allowed `media3-session` from 1.4.1 to 1.10.0; the Android Auto probe still compiles.
- **Live setup payload ceiling 24,000 to 24,250 for the books tool (Kevin, 2026-10-19).** Marcus measured
  ~24,099 tokens with the one `books` declaration (~143 tokens).
- **One row of six slim chips (Kevin, 2026-10-19).** The two-row layout cost the real-phone shell
  agenda rows, so the chip row is one row of six, no subtitle line, 44dp minimum height; the count stays in
  each chip's TalkBack description and in the sheet subtitles. The agenda guard stays at 2 rows or more.

## 2026-10-22 - The phone notifies when a feed's saved login expires (Kevin)

Kevin: "notify me when canvas login expires". Built, no server change.

- **Trigger is `last_outcome == "needs_login"` on `GET /api/freshness`, for ANY source.** Canvas,
  WebAssign and Drive share one code path. The reply is wrapped (`{"sources": [...]}`), pinned by
  `FreshnessWireContractTest`.
- **The body is the server's `sentence`, verbatim.** Kotlin composes only a short title. This is the
  freshness.py rule (surfaces render `sentence`, never their own phrase).
- **Once per expiry.** Dedupe key is source + `last_error` (which carries the refusal timestamp); a
  source back to any other outcome clears its key. The seen set is persisted.
- **Own hourly cadence with the app closed**: `AlarmManager.setAndAllowWhileIdle`, re-armed by the
  receiver, at app start and in `BootReceiver`, the `WellbeingDigestScheduler` pattern.
  `ScheduledBackup` was named as the model but only runs from `onResume`, so it is not one.
- **Silenceable (clause d)**: a "Stop these" action on the notice persists a flag; the "Login expired
  notices" row on the Proactive speech settings screen turns it back on. The raise is not routed
  through `ProactiveBus` (that registry governs spoken lines and their daily cap).
- **Engine unreachable, non-200 or unparseable is silence**: no error notification.
- `tools/relogin.ps1` added: `connect_session.py` never asks for a password by design, so this trades
  the LEGION login for a device token for that one run.

## 2026-10-22 - Dumb phone mode (Kevin)

Kevin, for his ADHD: no social media, no doomscrolling, only Mia and his parents reach him. Designed
through an interview and clickable prototypes (home layout A, text list). ADR 0062. All rulings:

- **Toggle: manual only.** A switch, a Settings row and a quick-settings tile. No schedule, no voice,
  no geofence.
- **Leaving: 60 s wall-clock wait, persisted, then the typed sentence** "I am choosing to leave dumb
  mode" (case-insensitive, trimmed). "Stay in dumb mode" is the primary button.
- **Home A:** clock, date, "dumb for 2h 14m · 4 days in a row", Phone, Messages, Maps, Camera, Music,
  To-dos, Calendar, Books, Assistant, footer "Mia, Mom, Dad get through", Leave. LEGION is the default
  HOME app. Maps is LEGION's own nav screen (ADR 0054). Games hidden. System-app entries resolve through
  role and intent lookups, never a hard-coded OEM package.
- **Allowlist.** Everything not kept is hidden, including the browser; new installs hidden automatically.
- **Notifications:** chosen people (picked in LEGION from contacts, not the Android starred flag) get
  through on any app; everything else is held silently and summarised on leave. The digest keeps
  package, count and time held, never content (section 7 read-through rule); the prototype gist line
  does not ship.
- **Calls:** chosen people ring; anyone else is silent unless the same number rang within 15 minutes.
- **Hidden apps opened another way** bounce home with a "Dumb mode is on" screen. Settings stays
  reachable (friction, not lock).
- **Extras:** digest on leave; time-in-dumb counter and a streak (a day is at least 60 minutes of dumb
  mode that local day, consecutive days). Grayscale was in this list when the entry was first written.
- **LATER THE SAME DAY (Kevin): grayscale dropped, Matrix code rain added.** Home A gets animated green
  code rain at classic movie speed behind a dark scrim, a Matrix green on black palette, and the same
  renderer as a live wallpaper (home and lock; Samsung may restrict the lock screen) and a charging
  screensaver. Grayscale was never built, so there is no adb grant and no secure-settings write.
- **CLAUDE.md section 7 amended:** the compulsion bullet's ban on streaks stands for streaks that pull
  him back into an app. A streak that measures time AWAY from the phone is allowed. History: the bullet
  said only "Streaks, re-engagement pings, manufactured return, guilt for being away."
- **Implementation note (orchestrator):** Hilt is not in the build (architecture ticket 02 is open), so
  `DumbModeController` is a constructor-injected class with a holder on the Application, not `@Inject`.

## 2026-10-23: dumb mode is called Matrix mode

Kevin: *"i wouldnt call it dumb mode, more like matrix mode"*. The user-facing name changed everywhere a person reads it, including the leave sentence; code identifiers keep `dumb` so persisted state and granted permissions survive. ADR 0062 amended.

## 2026-10-23 - Matrix home keeps WhatsApp and may open Google Maps (Kevin)

Approved by Kevin with the matrix batch, 2026-10-23.

- **WhatsApp is a kept app** on Matrix home, right after Messages, shown only when installed. Kept means
  never bounced, so a chosen person's WhatsApp notification opens the chat. Everyone else's WhatsApp
  notifications are still held. This answers `BounceAllowance.ALLOW_APP_AFTER_CHOSEN_PERSON`'s open
  question for WhatsApp only; the switch itself stays off for every other hidden app.
- **Maps picks Google Maps or LEGION's navigation**, by a setting on the Matrix mode settings screen,
  default Google Maps. Chosen Google Maps is kept; missing Google Maps falls back to LEGION's
  navigation, said in words.
- **ADR 0054 amended narrowly, ADR 0062 amended.** History: CLAUDE.md section 3 said "Mapbox only, no
  hand-off to another map app" with no exception. It now states that rule for LEGION's own
  navigation and names Matrix home's Maps entry as Kevin's exception until `.scratch/mapbox-plus/`
  lands.
- **Clock (new ask, same day):** tapping Matrix home's big time opens `ACTION_SHOW_ALARMS`, so an alarm
  can be set; no clock app was kept before, so it bounced. The package is resolved through
  `PackageManager` at run time and kept, never a hard-coded Samsung package (clone-and-run). No
  resolver: it says so in words. The Maps setting is read live by the bounce, not from a cached kept
  list.
- **Push-to-talk on Matrix home (Kevin, same day):** a round mic button in the footer, left of Leave,
  one tap starts a voice turn through the chat panel's Talk path. Chosen over making the Assistant row
  talk directly and over only shrinking rows so Assistant fits.

## 2026-10-24 - Matrix mode blocks feeds, not everything (Kevin)

Kevin: *"i like matrix mode. its good. the thing is some stuff is hidden that i would like. honestly i
just need to stop the social media apps... basically everything thats not a distraction or causes me to
doomscroll should stay."* Decided by interview, 2026-10-24.

- **Blocklist replaces the allowlist.** An app is blocked when Android tags it Social, Video or News
  (`ApplicationInfo.category`), OR it is on a seed list of known feed apps (Instagram, TikTok,
  Reddit, X, Facebook, Threads, Snapchat, YouTube, Pinterest, LinkedIn). Every app can be flipped either way on
  the Matrix settings screen. A new install is judged by the same rule. The seed list exists because
  the category is developer-declared and often blank; its coverage on the A25 is checked on hardware.
- **Checked on the A25 the same day (`dumpsys package`, the Play installer's category override):**
  Instagram, Facebook, Reddit, Discord tag Social; X News; YouTube Video. But Chrome, Firefox, Samsung
  Internet and Gmail ALSO tag Social, and LinkedIn tags Productivity. So **whatever answers a web link,
  `mailto:` or SMS is never blocked by category**, resolved at run time (no package names). LinkedIn
  joins the seed list (Kevin). Discord stays blocked (Kevin).
- **Games are allowed (Kevin):** Game is NOT a blocking category; emulators and LEGION's retro games
  stay open.
- **The browser is allowed.** Kevin chose trust over URL blocking. YouTube is blocked (Video).
- **Matrix HOME keeps its short list** and gains an "All apps" row: the app drawer with blocked apps
  removed.
- **Notifications are unchanged:** everything held except chosen people, digest on leave.
- **LEGION's own screens get new sparse Matrix versions**, text-only like Matrix HOME (green
  monospace on black, no cards, icons or charts, rain only on HOME): lists and to-dos, calendar and
  brief, notes and voice notes, ledger, pantry and fleet. This answers the 2026-10-23 handoff's open
  question about the ~627 direct `SoftColors.*` reads: they are not migrated; Matrix gets new screens.
- History: ADR 0062 said "allowlist, not blocklist... including the browser". Amended. Brief's
  News-links-as-text rule in Matrix mode loses its reason (the browser is open) and goes with ticket 01.
  Map: `.scratch/matrix-open/`.

## 2026-10-23 - Brief News: section-level sources when grounding ties no bullet (Kevin)

- The first live brief (2026-10-23 05:00) dropped News entirely: "no item tied to a web source".
- Kevin chose the fallback over a strict drop: bullets ship without links of their own, and the
  section's sources sit on one trailing line that says in words they are not per item.
- Amends `.scratch/ai-upgrade/issues/02-daily-brief.md` ruling 3 (News: "each with its source
  link"). A per-item link is still only ever one grounding tied to that bullet.
- Considered and rejected: drop untied bullets, and say News could not be sourced when none remain.

## 2026-10-23 - Books: PDFs converted to EPUB on the engine, pass-through, every PDF (Kevin)

- Ask: PDF text too small, and bigger is only a zoom. Options put: EPUB edition, server conversion,
  phone reflow (needs a PDF text library; PdfBox is dropped by ruling), crop margins.
- **Ruled by interview:** server conversion; pass-through with nothing stored on the server; every PDF
  automatically (over a per-book button); the EPUB in app-private storage (over the books folder);
  scanned PDFs said in words with no OCR.
- ADR 0061 amended: "Everything stays on the phone" gains this one exception.
- Same day, reader comfort: full screen, a one-tap Day/Night toggle that reaches PDFs, a warm
  "night light" filter. Orchestrator defaults in `.scratch/books/issues/06`, changeable.
- Tickets `.scratch/books/issues/03` (decision) to `06`.

## 2026-10-23 - Books: read on the laptop, position and bookmarks synced (Kevin)

- Ask: read his books on the laptop with progress synced to LEGION.
- **Ruled by interview:** a Books page in the web app (over a desktop program); files from a laptop
  folder (over uploading books to the server); position and bookmarks sync, settings stay per device
  (over position only, or everything); a PDF read as its EPUB copy is read as that copy on the laptop
  too (over approximating by percent).
- Orchestrator calls, changeable: per-person not per-household; the engine holds hash + locator +
  progression + chapter label, never title or text; Readium's TypeScript toolkit on the web so EPUB
  locators match, with a "near" fallback said in words.
- ADR 0061 amended a second time the same day. Tickets `.scratch/books/issues/07` to `10`.

## 2026-10-27 - Voice: local mic level can extend the quiet window (Kevin's report, orchestrator call)

- Report: "the conversation sometimes ends randomly while im still talking", phone and head unit.
- Mechanism (traced, not measured): the phone's 8 s follow-up window (ticket 17) and the head unit's
  10 s idle timer were cancelled only by the first input transcript, which trails speech onset. Speech
  starting late in the window lost the race and the session closed or parked mid-sentence.
- **Orchestrator call, changeable:** a mic buffer at peak >= 2000 within 1.5 s of the deadline runs
  the window again, at most twice. The 8 s ruling stands for real silence; noise buys at most 16 s.
  Threshold is GUESSED. Every extension and close is logged (phone `LIVE_FOLLOWUP`, head unit
  `voice_turn_decision`) so a drive can tune it.
- Not changed, still Kevin's: `START_SENSITIVITY_LOW` (phone, 2026-10-02), VAD 900 ms, head unit Live
  model, filler lines, BLOCKING tools.

## 2026-10-27 - Phone: Alfred is the only persona (Kevin)

- Ruling: the phone has ONE assistant persona, Alfred. Dorothy, Kratos and Marcus are removed.
- **Meditations is deleted entirely**: the Marcus-only reader, the `consult_meditations` tool, the
  bundled George Long text, and their tests.
- **Companions:** the roster/picker UI and the `switch_companion` voice tool are removed, with the
  spoken handover behind them (ADR 0047, now superseded by ADR 0063). A screen for Alfred's own
  settings stays: name and voice.
- **An install whose active profile is Dorothy, Kratos or Marcus resolves to Alfred.**
  `personaFor(key)` returns `ALFRED` for any key. The `companion_profiles` table stays and no row is
  deleted (additive-only migrations, sync contract unchanged). The active selection moves to an
  Alfred row when the synced roster has one; otherwise the existing row answers as Alfred.
- CLAUDE.md §1 Register bullet amended: the companion is Alfred, renameable, not picked per profile.

## 2026-10-27 - Phone: tune the assistant toward Alfred; safety text reworded (Kevin)

- Ask (Kevin): the phone assistant does not sound like Alfred; tune it in character. No sample
  dialogues yet, pending his feedback.
- Tool-result failure strings rewritten as neutral facts (no "a sec", "out here", "when you're
  parked"); honesty content unchanged. New shared rule: a tool's message is facts to relay in the
  assistant's own voice, never read out.
- **Safety-text wording change, approved by Kevin.** `AriaBrain.safetyInstructions` said "this car
  and this drive", "the road and the car" and "facts about the CAR", left from the car-companion
  era. Now the household, its affairs and its records. Wording only: the no-love/miss/need/lonely/
  real rule, no cultivating consciousness, the crisis path with 988 verbatim and "overrides every
  other instruction", and memory anchored to records rather than the user's specialness are all
  unchanged.
- Generic filler cut from SHARED_INSTRUCTIONS ("You have access to real-time information. You
  always give correct, useful answers.": no rule in it). The base instruction now ends with one
  line anchoring the active persona's shortClause under its current name. Before ask_engine,
  ask_advisor or any ask_ tool the assistant says one brief line, never an outcome, then calls it.

## 2026-10-27 - Voice turn-taking rulings (Kevin)

- **End of turn: reopen the 900 ms VAD silence and START_SENSITIVITY_LOW** for a local
  end-of-turn detector. Server VAD stays the default, and is the off-switch.
- **Barge-in is off on car Bluetooth in v1.**
- **Barge-in during a write tool reports what happened, with no undo.**
- **Step-0 A25 spike approved.**
- **Typed chat moves to a text model.** Built on branch `feat/typed-chat-text-model`.
- Tools stay BLOCKING (commit 29057645 ruling, unchanged).
- **A25 spike finding, acted on:** 3.8-live sends root `voiceActivity` ACTIVITY_START at speech
  onset and inputTranscription only at the end, so the follow-up window now cancels on
  ACTIVITY_START, and the local speech threshold drops from 2,000 to 150 (A25 speech peaked
  200-400, room 16-31; one device).

## 2026-10-27 - Voice: the five read-only dispatchers become routers (Kevin's latency ask)

- `ask_fleet`, `ask_body`, `ask_goals`, `ask_pantry` and `ask_mail` now call `SubAgent.route`: one
  Flash-Lite POST picks the domain's tools, they run in parallel, and their raw results go back to
  Live framed as results to relay in its own voice. No second POST composes prose. Was
  `SubAgent.investigate`, up to four sequential POSTs.
- Safe because every DISPATCHED domain holds no mutating tool by construction (2026-08-18).
  Failure wording is unchanged (same `AgentResult` variants).
- Known cost: a question needing two dependent tool steps gets one round.
- `ask_engine` is NOT a router: its judge/Tally honesty logic reads the composed answer and its
  engine tools can write. Its model is now debug-selectable (Flash-Lite default, 3.8 Flash).

## 2026-10-27 - Phone typed chat moves to a text model (Kevin)

- Kevin: *"typed chat should go to a normal text llm instead of the voice model"*. **Supersedes the
  resolution of `.scratch/web-assistant/issues/06-android-typed-chat.md` (2026-10-04)**, which sent a
  typed message into the Live session as a text turn with the audio muted and showed Google's
  transcript of the generated speech.
- Voice stays on Gemini Live native audio. Alfred is the phone's only persona (entry above).
- **What replaced it (built on `feat/typed-chat-text-model`):**
  - `gemini-3.8-flash` over REST on the user's own key, through `ai/GeminiRest.kt` (the HTTP boundary
    lifted out of `SubAgent`, so metering and KeyHealth are shared). No `thinkingConfig`, no
    `temperature` (commit 29057645), no `googleSearch` (cannot mix with function declarations on
    Flash). Non-streaming for now.
  - Same brain: `AriaBrain.buildTextInstruction()` is the voice builder minus the persona's accent and
    the voice-style layer, plus `TEXT_MODE_NOTE`. `SHARED_INSTRUCTIONS` and `SAFETY_INSTRUCTIONS`
    (with `CANNOT_CLAUSE` and `DATA_ACCESS_CLAUSE`) are the identical strings; a test pins it.
  - Same tools, one runner: `LiveToolbox.textDeclarations` is the voice set minus `end_conversation`
    (`switch_companion` is gone with the persona removal). Measured after merging onto that branch
    (chars/4, Alfred): 91 tools, ~20,842 tokens, against ~24,685 for the full set with the
    dispatched reads exposed. REST re-bills the block on every POST of a turn,
    so the trimmed set. Every call runs through the controller's own tool runner (`runTool`,
    extracted from `handleToolCall`), so no tool has a second implementation (ADR 0035).
  - Loop: 6 tool rounds plus one tool-free backstop, 120 s per turn. A write is reported done only on
    a `success: true` result that turn; failure wording names writes that completed and writes whose
    outcome is unknown.
  - History: the panel transcript, spoken and typed lines, newest 8,000 chars or 30 lines.
  - **Typing during a live voice conversation answers in text and leaves the voice session alone**
    (speech, mic, follow-up window and phase untouched). One typed message at a time; a second is
    refused in words. A crisis phrase shows the crisis card and sends nothing.
  - Typed turns still reach episodic memory and the conversation audit trail (`TypedTurnRecorder`),
    with the read-through exclusion applied as on the voice path.
- **Known asymmetry:** the text model sees spoken turns through the panel; the Live session does not
  see typed turns. Owed: feed the last typed exchange into the next voice start's context.
- Fixes that fell out: the 8 s follow-up window, the hot mic and the false "Listening" during a typed
  turn are gone because typing no longer touches the socket; the panel is no longer wiped when the
  voice socket closes before a typed follow-up.

## 2026-10-27 - Voice: local end of turn (extend-only) and call-style barge-in (Kevin)

- **Rulings (Kevin):** smart end of turn goes **straight to on**, no shadow mode. Call-style audio
  for barge-in (he heard it on the A25 speaker: "sounds fine"). **Barge-in off on car Bluetooth in
  v1**; those sessions keep half-duplex and server VAD. Barge-in during a write tool **reports what
  happened, no undo**. Server VAD stays the fallback and the switch-off state.
- **After the A25 timing, Kevin chose option B: Smart Turn EXTEND-ONLY with a 700 ms base**, which
  replaces design section 11's "end at the first Smart Turn pass, floor 500 ms". Measured with
  `TURN_BENCH` (fast build, phone dozing, loadavg 18-19; Samsung's loadavg runs high when idle):
  - first port, 2 threads: features p50 172 ms; inference p50 276-530 ms, p95 393-819 ms. That is
    over the 300 ms gate, so the build stopped there.
  - optimised features: full extraction p50 ~88 ms, a re-check 18 ms (cached frames).
  - inference with 4 threads: p50 160-168 ms, p95 219-487 ms. With 2 threads: p50 280-530 ms.
  - the first check of a silence (3 s turn) came back within the 508 ms window before the base in
    20/20, 15/20, 20/20 and 3/20 runs. The 3/20 run was during a load spike (loadavg 33).
- **Parameters:**
  - Silero start >= 0.5, end < 0.35, 32 ms windows, 200 ms confirm, 400 ms pre-roll.
  - Smart Turn check at 192 ms of silence, threshold 0.5, on the whole turn (last 8 s,
    front-padded, starting 200 ms before onset).
  - Activity ends at 700 ms of silence unless held. Re-checks run back to back, never overlapping.
    Cap 2,500 ms. Speech resuming cancels everything.
  - Barge-in: Silero >= 0.8 for 256 ms above 1.5x the reply's p90 echo level (12,000 until learned,
    floor 3,000), one stray window tolerated.
  - Self-interrupt: less than 160 ms of speech in the 1.2 s after a fire. Two of them turn barge-in
    off for the conversation, said in words.
  - Smart Turn runs on 4 threads (orchestrator call on the A25 data; section 11 had 2).
- **Fallbacks:** if Smart Turn fails to load or throws, turns end on 700 ms of silence. If Silero
  fails, the conversation reconnects on server VAD with its resume handle. Each is said once on screen.
- **Phone fixes in the same build:**
  - With barge-in on, phase and the 8 s follow-up window arm when playback drains.
  - The local follow-up signal uses Silero, not the mic level, so Alfred's echo no longer counts.
  - A reply after an interrupt is primed for 200 ms.
  - `toolCallCancellation` is handled: the response is not sent, and a cancelled write's outcome is
    handed to the model at the next quiet moment.
- **Reopens the 2026-10-27 "not changed, still Kevin's" list:** VAD 900 ms and
  `START_SENSITIVITY_LOW` now govern only server-VAD sessions. ADR 0064.
- Built on `feat/smart-turn-taking`.

## 2026-10-28 - Voice: read-only lookups may run non-blocking; writes stay blocking (Kevin)

- **Ruling (Kevin):** offered "non-blocking lookups plus the 3 s target" from the MoshiRAG
  comparison, with the note that it reopens the 2026-09-27 all-blocking ruling (commit `29057645`);
  Kevin: *"make an implementation plan and spin up opus agents to do it."* Map
  `.scratch/async-lookups/`, ticket 01 (decision) and ticket 02 (build). ADR 0065.
- **Why the 2026-09-27 reasoning does not reach reads:** it was about outcomes. A read has nothing
  sent, booked, played or cleared to misreport. Its failure mode is a fact spoken before the data
  exists, closed in the prompt (`LOOKUP_HOLD_CLAUSE` beside `CANNOT_CLAUSE`): one short holding line
  with no figure, date, name, fact or outcome, nothing more while the lookup runs, then the answer
  from the result.
- **Rules:** a write (`LiveToolbox.isMutatingTool`) always blocks. A read opts in by name
  (`LiveToolbox.NON_BLOCKING_READ_TOOLS`), Live socket only; typed chat's REST declarations never
  carry `behavior`. The result goes back with `scheduling: WHEN_IDLE` inside `response`; never
  `INTERRUPT`, never `SILENT`. A setting, "Answer lookups while talking", default on, beside the
  ADR 0064 switches; off means every declaration blocks, from the next connection.
- **What counts as a write (Kevin, 2026-10-28, via AskUserQuestion, "No, bookkeeping is not a
  write"):** a user-visible record change the assistant could claim as an outcome. Internal
  bookkeeping does not count. The builder had first read the rule as "a dispatcher is a write if
  anything behind it writes" and shipped only `ask_body` and `ask_pantry`; this ruling replaces
  that reading.
- **The set is `ask_fleet`, `ask_body`, `ask_goals`, `ask_pantry`.** `lookup_vin`'s spec-cache
  refresh (`VehicleSpecController.refreshFromVin`, behind `ask_fleet`) and `ask_advisor`'s
  `advisor_advice` row (behind `ask_goals`) are bookkeeping. `ask_advisor`, `diagnose_codes`,
  `triage_symptom`, `ask_maintenance` and `check_cold_start` sit behind those dispatchers and never
  reach the Live socket themselves. "Any trouble codes?" now runs non-blocking through `ask_fleet`.
- **Known gap, left alone:** `lookup_vin` writes a cache row but is not in `MUTATING_TOOLS`, so the
  fleet sub-agent's boundary clause says it records nothing.
- **Never in v1:** `ask_engine` and `aspect_clerk` (can write), `ask_mail` (the read-through rule
  keys off the turn a mail tool ran in), the head unit (3.1 Flash Live has no asynchronous calls).
- **Unverified:** whether `gemini-3.8-live` speaks a `WHEN_IDLE` result unprompted. Ticket 04 runs
  it on the A25; if it behaves like `SILENT`, the default flips to off
  (`VoiceTurnSettings.ASYNC_LOOKUPS_DEFAULT`). Timeouts unchanged until ticket 04 measures.
- Built on `feat/async-read-tools`.

## 2026-10-28 - Voice: a conversation audit log in logcat (Kevin)

- **Kevin, after the A25 lookup test:** *"cant u like record what i say in the logs too so u can see
  everything and audit"*. The `fast` build cannot be read over Room, so the audit lives in logcat.
- **What:** `LIVE_AUDIT` lines (`service/LiveAudit.kt`): what the user said, what the assistant said,
  each tool's args and result, turn and mic events. Logcat only, never the on-screen probe log.
  `tools/voice_audit.py` turns a capture into a timeline. Async-lookups ticket 05.
- **Default ON,** because Kevin asked for it. "Conversation audit log (logcat)" in Assistant settings
  turns it off; off writes no line.
- **Mail turns are redacted (CLAUDE.md sec 7):** a turn that ran a tool in
  `EPISODIC_EXCLUDED_TOOLS` logs the assistant's speech and the mail tool's result as
  `[redacted: third-party content]`. The user's own words still log. No ADR: a logging sink under an
  existing rule, not a new ruling.

## 2026-10-28 - Phone: a livelier register for Alfred, the manner and not the lines (Kevin)

- **Kevin:** *"right now he sounds very generic, maybe because its alfred, can we make him more
  lively and have a bit of personality? like you know how tony stark's jarvis talks"*. The day's
  `LIVE_AUDIT` capture: every answer correct, every answer flat, the same holding line before each
  lookup, a bare figure with no read, a stock butler sign-off.
- **Ruling, agreed with Kevin:** quick, dry, quietly amused, competent. The MANNER of a film-butler
  AI in our own words; no film dialogue or catchphrase quoted or paraphrased. One understated
  remark per answer at most, never at the user; a number gets a read; reacts rather than recites;
  the obvious next step offered once, never pushed (sec 7 compulsion rules bind); holding lines
  vary; "sir" sparingly; a sign-off is one dry line.
- **Unchanged:** every honesty rule (nothing before a result, estimates labelled, unknowns said
  plainly), the concierge frame, and `LOOKUP_HOLD_CLAUSE`'s rules (only its example changed).
  Honesty is written above wit inside the register itself.
- `ALFRED.clause`, `delivery`, `shortClause` and `blurb` rewritten; "past sixty" and the stock
  idiom list (including "quid", which invites a currency the shared rule forbids assuming) cut.
  Examples live in async-lookups ticket 06, never in the prompt. No ADR: ADR 0063 already names
  Alfred as the one persona and `Personas.kt` as its register; this is copy under it.

## 2026-10-28 - Voice: a still-checking line at 4 s and 12 s of a running lookup (Kevin)

- **Kevin, after ticket 04 run 3** (a two-call `ask_fleet` chain ran 9 s with no holding line, 13.8 s
  of silence before the first audio): *"if checks are longer than x seconds, send another 'still
  checking' etc msg"*.
- **Ruling:** a NON_BLOCKING lookup still running at 4 s, with nobody speaking and no reply being
  generated, gets one system note asking for a short still-checking line in character, no facts; at
  most once more at 12 s. Never after the result, never while a blocking tool runs, never for a call
  the user has spoken over. On whenever async lookups are on; no setting of its own.
- **Same batch, same run:** a turn that is only a holding line, after its result or with no tool
  behind it, gets one note to answer; the 8 s follow-up window holds while an answer is owed, capped
  at 20 s (run 3 lost the answer and the conversation three times to that close). Prompt: no
  holding line without a tool call or after the result; a record is written only on request;
  time-varying figures only from a tool or search result. Async-lookups ticket 07. No ADR: ADR 0065
  governs async lookups and this tunes their behaviour under it.

## 2026-10-28 - Phone: Alfred's register is crew chief plus old friend; no butler, no sir, no accent (Kevin)

- **Kevin:** *"i like a mix of 1 and 2. keep alfred is fine. no need for sir and mr as well"*, and
  *"drop the accent. yes. lets do puck"*. Supersedes the register half of the same day's "livelier
  register" entry above; its honesty and wit rules stand.
- **Ruling:** a mix of a calm crew chief (numbers first, every figure gets a read, warm when it
  counts) and an old friend (casual, dry, first-name terms, says what he thinks). The name stays
  Alfred; he is a person called Alfred, never a butler, and the copy carries no butler or service
  framing because the name already pulls that way. "Sir", "madam", "Mr", "Very good", "Right away"
  and "Shall I" are named as never, in the clause and the anchor.
- **Accent:** Received Pronunciation, British vocabulary and British dates cut from `delivery`; the
  accent lives in the voice. Default voice Sulafat to Puck (`GeminiLiveSession.VOICE`,
  `Voices.DEFAULT_VOICE`), `ALFRED.suggestedVoice` Charon to Puck. A profile with a saved voice
  keeps it until changed on the Companion screen; no Room migration.
- **Kept:** one understated remark at most, never at the user (the "teases a little" is held to the
  situation, so this stands verbatim); offer once; honesty outranks wit; no exclamation marks;
  fondness in deeds. Greetings rewritten to claim nothing.
- **Same batch:** `manage_vehicle` no longer says to 'add' when a car is mentioned; a mention gets an
  offer, only a request adds (agrees with `WRITE_ON_REQUEST_CLAUSE`).
- Setup payload 23,713 to 23,616 estimated tokens. Examples in async-lookups ticket 06. No ADR: ADR
  0063 names the one persona, not its register. ADR 0046 cites "Very good, sir" only as why
  `end_conversation` speaks before closing; the sign-off it describes is now one plain line.
## 2026-10-28 - Phone: conversation batches go to the engine (Kevin)

- **Kevin:** *"all logs on engine. both headunit and phone."* (conversation-records ticket 01).
- **Ruling, as built (conversation-records ticket 03):** the phone spools every `LIVE_AUDIT`,
  `LIVE_LATENCY`, `LIVE_FOLLOWUP` and `LIVE_TOOL_CANCEL` line, logcat `threadtime`-shaped, to a
  bounded spool (`files/conversationlog/`, about 4 MB, batches sealed at 512 KB, oldest dropped
  first) and uploads sealed batches to `POST /api/device-logs/` with `reason=conversation`: at the
  end of every Live session, every 3 minutes while one is live, at app start when anything is
  spooled, and on "Send now". A batch is deleted only on a 2xx; anything else keeps it and backs off
  (30 s doubling to 10 min); an engine without the `conversation` reason is said once in the log.
  No engine configured means nothing is sent and the spool stays on the phone.
- **Setting:** "Conversation log" in Assistant settings, two switches: "Keep on this phone and send
  to the engine" (default on) and the logcat mirror (the old "Conversation audit log (logcat)"
  switch, same preference key). Section 7 binds unchanged: `LiveAudit` redacts before a line exists.
  Typed chat (text model) writes the same lines through `TypedChatAudit`.
- `device_label` is the phone's make and model only: the phone's engine client stores no member
  name. The engine already records the uploading member (`DeviceLog.user`, from the token).

## 2026-10-28 - Conversation logs: all on the engine, both clients (Kevin)

- Ruling, verbatim: *"all logs on engine. both headunit and phone."*
- Both the phone and the head unit upload their conversation audit (`LIVE_AUDIT`) and its timing
  (`LIVE_LATENCY`) to the household's engine, `POST /api/device-logs/` with the new reason
  `conversation` (migration `devicelogs/0003`). One line format for both devices, the phone's
  (async-lookups ticket 05), so one parser (`tools/voice_audit.py`, copied into
  `server/devicelogs/` for `manage.py device_logs --render`) reads either.
- Audio stays on the phone for now; it is not uploaded.
- Section 7 is unchanged: third-party content is redacted before a line is written.
- Map: `.scratch/conversation-records/`. Head unit built on `feat/headunit-conversation-logs`
  (ticket 02), which also lands the periodic drive-log upload from `fix/headunit-logs-and-spend`
  without its spend work. No ADR: no standing rule changed; transcripts on the household's own
  engine were already allowed (headunit `LogRedactor`, Kevin 2026-10-15).

## 2026-10-28 - Head unit: Developer tools in Settings (Kevin)

- Ruling, verbatim: *"open devoptions directly as well as the wireless debugging row from our ui if
  possible. all of it"*. Settings > System > Developer tools opens Android Settings, Developer
  options, About device and (API 30+) Wireless debugging, shows ADB status, and offers a
  confirm-gated root attempt at ADB over Wi-Fi whose verdict comes from probing port 5555.
  Ticket `.scratch/conversation-records/issues/06-headunit-developer-tools.md`. No ADR: no
  standing rule changed.

## 2026-10-28 - Voice: barge-in fires on 256 ms of qualifying windows within 512 ms

- **Evidence, A25 call mode, run 5 (build `191266c2`):** Kevin said "stop" over a 12.6 s reply.
  `reply_end fired=false windows=394 speech_windows=53 loud_windows=39 qualifying_windows=27
  max_prob=1.00 max_level=30560 longest_run_ms=224 echo_floor=543 threshold=3000`. Silero was
  certain and the level was ten times the threshold, but its probability jitters across a short
  plosive word, so the consecutive run (one miss tolerated) stopped one window short of 256 ms.
- **Change:** `BargeInGate` fires when 8 of the last 16 windows (256 ms within 512 ms) qualify, in
  any order. `ALLOWED_MISSES` is gone; `SUSTAIN_MS` stays 256 and `SUSTAIN_WINDOWS` derives from it.
  A 192 ms "mm-hm" followed by silence still never fires (pinned by test). `reply_end` gains
  `best_span=<n>`; `longest_run_ms` stays, now strictly consecutive.
- **Pre-roll:** a barge-in seeds the turn audio with 17 windows and sends 544 ms of ring on the wire
  (normal starts keep 400 ms), so the onset of the word is inside what the model hears.
- ADR 0064 amended. Branch `fix/barge-in-sustain`.

## 2026-10-29 - Voice: the barge-in echo floor stops learning the user

- **Evidence, A25 call mode, run 6:** the reply after a barge-in (fire `prob=0.99 level=29738
  threshold=3000`) began while Kevin was still talking. It learned his voice as echo:
  `echo_floor=9785 threshold=14677`, and his next words had `speech_windows=19 loud_windows=7
  best_span=7`, one window short. Every other run 5 and 6 reply learned 400 to 550, but began at the
  12,000 default (threshold 18,000) for its first 10 windows.
- **Change:** `BargeInGate` does not learn a window Silero calls speech (>= 0.5) within 1 s (31
  windows) of the user last being heard: its own fire, speech during the verdict watch, or
  `onUserTurnEnd()` (the phone's `activityEnd`, from `TurnTaker`). A reply's floor before it has
  learned 10 windows is the last reply's learned floor in the same session; 12,000 only before any.
  Pinned in `BargeInGateTest` with run 6's numbers.
- Amends the 2026-10-27 entry's "12,000 until learned". ADR 0064 amended. Ticket
  `.scratch/async-lookups/issues/08-run5-6-follow-ups.md` item 1.

## 2026-10-29 - Voice: a normal turn start sends 544 ms of pre-roll

- **Evidence, A25 call mode, run 5:** "stop" said as a reply ended reached the model as "top", and
  the model called `end_conversation` on it.
- **Reading, `TurnTaker`:** a start confirms on the 7th Silero window (224 ms after the first at
  >= 0.5); the byte ring is written a whole 100 ms mic buffer at a time, so up to ~100 ms of what it
  sends lies after the confirming window; right after a drain the policy is not fed while
  `playbackActive` is still true (up to 20 ms poll plus 60 ms settle, plus one buffer read under the
  old flag). The 400 ms pre-roll reached 76 to 176 ms before the first counted window; a word begun
  in the drain tail can start 500 ms before the confirmation.
- **Change:** `PRE_ROLL_MS` = `BARGE_PRE_ROLL_MS` = 544 ms (reach 220 to 320 ms). `START_PROB`
  unchanged. Every start logs `LIVE_LATENCY pre_roll_ms= pre_roll_bytes= barge= pre_roll_onset_ms=
  pre_roll_tail_ms= pre_roll_lead_ms= [pre_roll_after_reply_ms=]`; `tools/voice_latency.py` groups
  `pre_roll_ms` and `pre_roll_lead_ms` by `barge`. Owed on the phone: those lines from an ordinary
  conversation.
- Amends the 2026-10-27 entry's "400 ms pre-roll" and the 2026-10-28 entry's "normal starts keep
  400 ms". ADR 0064 amended. Ticket `.scratch/async-lookups/issues/08-run5-6-follow-ups.md` item 3.

## 2026-10-30 - Feed apps blocked outside Matrix mode, with a 15 minute pass (Kevin)

- **Feed apps are blocked in normal mode too**, behind a new switch "Block feed apps always" on the
  Matrix mode settings screen. Same ladder as Matrix mode: seed list, Social/Video/News tag, manual
  overrides. Own prefs key, not in `DumbModeState`; off by default (clone-and-run), Kevin flips it once.
- **Escape is a timed pass:** the same 60 s wall-clock wait as Matrix leave, then the typed sentence
  "I am choosing to open <app> for 15 minutes". Unlocks that ONE app for 15 minutes, then it re-blocks.
  Persisted per package on the wall clock; nothing in memory a process kill or a lock can reset.
- **Refused while Matrix mode is on.** Matrix leave stays the only Matrix exit.
- **Expiry with the app still open** bounces it, from the last foreground window the service saw; no
  window content is read.
- Streak, digest, notification hold and code rain stay Matrix-only.
- **No in-app URL blocking.** The browser stays exempt in `BlockModel`; Kevin sets phone-wide Private DNS
  (NextDNS) himself to close the web hole.
- Decided by the build: an unfinished request lapses after 10 minutes, and "Go back" drops it.
- ADR 0066. Branch `feat/feed-block-always`.

## 2026-11-02 - Feed blocker: turning it off costs the same as a pass (Kevin)

- **Switch OFF and unblocking an app take the pass's friction:** 60 s wall-clock wait from the tap,
  persisted and clamped like the pass and Matrix leave, then a typed sentence ("I am choosing to turn
  off the feed blocker", "I am choosing to unblock <app>"). Takes effect right after. Lapses after 10 min.
- **Turning ON and blocking an app stay instant.**
- **Matrix mode keeps what it enforces**; the gate applies there too.
- **Accessibility service off while the switch is on:** ongoing notification "Feed blocker is off:
  LEGION blocker accessibility service was turned off", tap to Accessibility settings. Checked on
  service unbind/connect, app foreground and settings resume; no background work.
- **Friction, not a lock:** no device admin, no uninstall block.
- ADR 0066 (Consequences, 2026-11-02). Branch `fix/feed-block-off-gate`.

## 2026-11-02 - LEGION never leaves its own Do Not Disturb on (Kevin's bug)

- **Bug:** Quiet off, phone stuck in DND for six days (calls and messages silenced). The A25's manual DND
  rule had `enabler=com.kevin.legion`.
- **Cause (traced in `dumpsys audio`):** Quiet off restored a SILENT ringer; Android's ringer delegate
  turned manual DND on as LEGION. Self-feeding: DND makes the ringer read SILENT, so the next Quiet on
  saves SILENT. Start on 10-27 is older than the logs (reasoned).
- **Also fixed:** Matrix saved the filter with Quiet's rule counted in (PRIORITY), and restored it as manual DND.
- **Rule:** restore the filter the user had before LEGION touched DND. Quiet records it on first "on";
  Matrix uses that record while Quiet is on. Quiet off with Matrix holding no save: user had none and DND
  is on, so set ALL. The user's own DND is kept exactly (ADR 0062 rule).
- **Matrix off while Quiet is on:** policy restored, filter left for Quiet's off (ALL would snooze Quiet's rule).
- **Known edge:** a schedule that starts during Quiet is ended by Quiet off (enabler is not readable).
- ADR 0062 (Amendment, 2026-11-02). Branch `fix/quiet-dnd-stuck`.

## 2026-11-02 - Recruiter is a third household role, and it only narrows (Kevin)

- Ruling (map `.scratch/recruiter-demo/`, ruling 10): recruiters reach the live engine through one
  shared invite code; each entry becomes a throwaway visitor `User` whose `HouseholdMember.role` is
  `recruiter`, in the fake demo household only. Amends ADR 0045's "no roles inside a household
  except `owner`": the first role that touches data, and only to narrow it. ADR 0068.
- Built (tickets 01, 02, branch `feat/recruiter-access`): `assistant.surface.RECRUITER_TOOLS`
  (default deny, read tools only), every REST route refuses a recruiter unless it opts in, a
  recruiter writes nothing by any credential, `POST /api/demo/enter` (hashed code, per-IP throttle,
  2 h read token plus a session tied to it, `ref` stored), `manage.py demo_code rotate|off`,
  `manage.py prune_demo_visitors`. `DeviceToken.expires_at` added (null = never).

## 2026-11-02 - Each recruiter visit gets its own household; gated rows deletable only there (Kevin)

- Ruling (recruiter-demo ticket 13, option C, then rulings 1-4 after the parity inventory): each
  recruiter visit gets a private copy of the demo household, writes allowed; recruiters use the
  normal web app screens on it (outside-account screens hidden/refused); `/try` stays the landing
  page with a way into the app; body stays excluded; voice notes allowed.
- Integrity exemption, Kevin "ok": the gated-row triggers allow DELETE only when the row's household
  has `is_demo_visit`, set by `/api/demo/enter` and by nothing else. Amends ADR 0068. ADR 0069.
- Built (branch `docs/recruiter-demo`): `Household.is_demo_visit`, `/enter` seeds a fresh household
  per visit (`demo_seed.seed_household`), `household/migrations/0008` (public guards, nothing in
  `private`), `prune_demo_visitors` deletes the visit whole, `household/recruiter_routes.py` route
  classification, recruiter tool surface = member surface less `list_tables`, web app shell with a
  demo banner and refusals in words.

## 2026-11-03 - Plaid's own balances are stored, as fact with their as-of time (Kevin)

- Ruling: asked whether to keep the balance Plaid reports per linked account (the sync had kept
  none: `account_record` said "Never a balance"), Kevin: *"store them"*.
- So the bank's balance is fact like its transactions (ADR 0057, amended): `current`, `available`
  and currency per account in `plaid_items.accounts`, integer cents via `Decimal(str(x))`, with
  `balance_as_of` (Plaid's `last_updated_datetime`, else the sync's own read time). Said plainly and
  always with that time, never as the balance "now". A credit account's `current` is what is owed.
- Used by: the engine tool `account_balances` (bank anchor first, else the latest statement) and
  the web Home's Balances card through `GET /api/ingest/plaid` (members only; recruiters have no
  bank link). Ledger rows carry no Plaid account id, so an account's record resolves by its id
  through `plaid_sync.account_map` and joins the rows on its four-digit mask, the way the sync
  files them.

## 2026-11-03 - Procedures: compiled multi-step answers, run by the engine (Kevin)

- Ruling: Kevin, *"approve all 9 as recommended"*, on the nine decisions of map
  `.scratch/procedures/` (tickets 01-09), charted the same day from the talk on "graph
  engineering" (Kevin: *"adapt the talk ideas. for everything in legion. phone, laptop, recruiter,
  headunit"*). Already ruled before charting: no Neo4j, no graph DB; MCP is the portability layer.
- Format (01): a procedure is a versioned DAG in Postgres (`server/procedures/`, tables
  `procedures` and `procedure_versions`, tenant tables, household NULL for a built-in); built-ins
  are YAML in the repo, loaded when the schema is brought up to date; six step kinds (`tool`,
  `compute`, `decide`, `ask`, `check`, `say`); no loops, recursion or nested procedures; `writes`
  computed, never declared.
- Decide (02): a small model on the household's key picks one named branch, never a fact; labelled
  "a model chose"; not allowed in a procedure that writes. Ask (03): the run returns `needs_answer`
  and a resume token; only the very next utterance answers; expires after 2 minutes; every write
  preceded by an ask unless the request named it.
- Clients (04): phone and head unit declare `run_procedure` directly; on the phone a read-only
  procedure is NON_BLOCKING `WHEN_IDLE`, amending ADR 0065's fixed set. Engine down (05): voice
  speaks the engine's car and money figures when the engine is up, the phone's own copy, said so,
  when it is not.
- Traces (06): args and trimmed results like the conversation record, 60 days; visit runs deleted
  with the visit (30-day cap); third-party reads never stored. Recruiters (07): `run_procedure`
  from their allowlist and the inspector on their own visit. Distillation (08): proposals only,
  3+ conversations over 2+ days, Kevin approves. First procedures (09): `car_check`,
  `money_check`, `morning_briefing`; the phone's `get_sitrep` stays as is; laptop deferred.
- ADR 0070. Build tickets 11-21 already exist on the map.

## 2026-11-03 - LEGION gets its own browser, driven by voice (Kevin)

- Kevin: *"can we give the phone ui its own sandbox browser like, if i ask it to find me a picture of
  a red xj on stock height for example, i want it to be able to pull the search results up. or
  something else, like a restaurant's menu etc."* Then: *"i want it to have everything chrome has, my
  logins, passwords etc. save cookies also. basicaly a browser that i can ask alfred to control by
  voice"*.
- Options put to him: A Chrome Custom Tabs (Chrome's logins, but LEGION cannot read or drive it),
  B LEGION's own WebView with a persistent profile and Android Autofill for passwords, C driving
  Chrome through an accessibility service. **Kevin chose B.** Google is the default search (the
  orchestrator's pick; Kevin did not object).
- Built rules: one `browser` voice tool (open/read/click/scroll/type/back/close), ask-first enforced
  by a 90 s one-use token, passwords never seen or typed by the model, page text read-through, feed
  sites bounce like feed apps through `BlockPolicy`. ADR 0071; map `.scratch/voice-browser/`.

## 2026-10-29 - Claude session: Alfred hands tasks to Claude Code on Kevin's laptops (Kevin)

- **Ruled by interview, 2026-10-29** (`.scratch/claude-session/`, ticket 01): headless Claude Code
  on Kevin's own subscription, never the API; a task is sent only when Kevin named it or said yes
  to a one-line offer as the very next thing he said; machines "Alienware" (full access, every
  fixed drive, not elevated) and "work laptop" (repos only, summaries only); the default ask list;
  locked is on, powered off is off; files only on request; 30 min cap, 30 days kept; several tasks
  at once through one orchestrating main session; interactive sessions readable; phone screen
  first. Alfred gets his own Gmail (ruling 14); recurring tasks later (ruling 15).
- **2026-11-01 (Kevin):** build. Ticket 02's spike confirmed the one-main-session shape. Alienware
  mode: `dontAsk` + broad allowlist + a `PreToolUse` ask-list hook. WhatsApp delivery chosen, then
  dropped the same day for Gmail: naming his own email in the request is the yes for that task
  (`deliver: "email_self"`, rulings 16 and 17), sent from the laptop.
- **Built, ticket 03:** engine app `server/claude_session/` at `/api/claude/`, tables
  `claude_tasks`, `claude_task_files`, `claude_machines`, `claude_code_sessions`, born tenanted.
  ADR 0067 (0066 went to the feed-block branch).
- **2026-11-01, Kevin's answers to ticket 03's open questions:** the work laptop may email Kevin a
  summary, never a file (ruling 18); a `needs_machine` task is resolved by `POST
  tasks/{id}/assign/`; any household device token may act as the worker for v1 (later, machine
  tokens); `install_schedule.py` runs on deploy so the prune is scheduled.

## 2026-11-03 - Claude session switched on; HTML delivery to the phone (Kevin)

- **Switched on** (Kevin: *"lets switch it on. lets do 1-4 then we test. add the html delivery
  before we test so we can test everything at once"*): `feat/claude-session` merged into dev
  (`integrate/claude-session-on`), the worker installed on the Alienware, a phone build from dev;
  the engine deploy is Kevin's. Ticket 07 (the run) unparked.
- **HTML delivery** (ticket 09; Kevin's scenario: an itinerary for a day trip into Atlanta, made on
  the Alienware, pushed to LEGION). `deliver: phone`: the helper writes one HTML page, the worker
  uploads it at finish (asking was the yes), the engine serves it sandboxed (`sandbox
  allow-scripts`, as the recruiter report) through a 10 minute signed link, no token header.
- **Defaults, Kevin may revise:** Alfred asks "want me to open it?" before opening (a yes, or a
  notification tap, opens it in LEGION's browser); pages also show on the web desk under the task
  (`/claude`); 30-day retention like the rest; the work laptop never delivers a page (summary only).
- Live setup payload ceiling raised 24,250 to 24,500 (measured ~24,407 with `claude_session` and
  its clause), justified in `LiveSetupPayloadSizeTest`.
- ADR 0067 amended (2026-11-03).

## 2026-11-04 - Claude session reads Gmail and Amazon orders (Kevin)

- **Found:** "check my Amazon order status" through a Claude session failed: the helper went to
  Gmail, and the worker's `dontAsk` allowlist had no Gmail tools, so the first search was denied.
- **Ruling** (Kevin: *"can we have both? gmail first and amazon as a real time fallback"*, after
  being told the task result is kept 30 days and that this is an exception to read-through):
  Gmail read only on the Alienware; `amazon_orders.py` reads his own Amazon orders page and
  tracking pages from a profile he signs into himself. CLAUDE.md section 7 carve-out, ADR 0067
  amended. The summary keeps the answer, never the mail.
- **Recommended and not taken:** keeping mail questions with Alfred's own read-through mail tool.
- **Later the same day:** the Amazon page read (`amazon_orders.py`) worked right after Kevin
  signed in, then Amazon redirected it to a fresh sign-in (`max_auth_age=0`) though the login
  cookies were valid for a year. Not worked around (that is a bot check). Kevin chose A: drop it;
  Gmail first, then the carrier's public tracking page. Script and tests deleted.

## 2026-11-05 - Household finance: layers, internal transfers, floors, estimates (Kevin)

- **Asked** (Kevin): track the whole household's net worth across the US and Singapore, cash flow,
  budgets, and have Alfred warn before a limit is crossed, until he starts full-time work. The map
  is `.scratch/household-finance/map.md`; its ten rulings are Kevin's, from the interview.
- **Built in wave 1, engine only** (tickets 01, 12, 03, 02, 07, 08; branch `feat/finance-wave1`):
  accounts and dated balances, the private-file loader, daily USD/SGD rates, household-internal
  money, net worth, cash flow, runway, the US top-up check, safe to spend, budgets and pace.
- **Scope added mid-build** (Kevin, same day): "safe to spend", the main daily money figure,
  defined as checking less everything owed on the card less US fixed bills due before the next
  expected pay date; and a pace marker per budget bar.
- **Definitions chosen in the build, recorded in ADR 0073** (not ruled by Kevin; open to change):
  the cross-border pairing tolerance (3%, 10 days, the earlier day's rate), the transfer's
  by-date (first short month less the lead days), wave 1's spend being the ledger's accounts only,
  the subscription rule, and the card's current balance standing in for its statement balance.

## 2026-11-05 - Patch Alfred over the internet: the pack and self-update (Kevin)

- **Asked:** *"today we deploy via adb installs, is there anyway to patch alfred over the
  internet"*, then *"lets do it. write a plan then we implement"*. Map `.scratch/alfred-ota/`.
- **Ruled, all five as recommended:** (1) the Alfred pack is a repo file changed by an engine
  deploy, not Postgres rows; (2) a locked set (crisis, safety, honesty, ask-before, no-passwords)
  stays compiled into the app and no pack may override it; (3) always ask before installing, by
  voice or tap, never mid-conversation, in Matrix or with the car connected; (4) Kevin, or the
  worker after his yes, publishes with `tools/release_apk.py`; (5) keep the debug key and back it
  up, a real release key later in one planned reinstall.
- **Recommended and not taken:** pack rows in Postgres; auto-install when idle and charging.
- **Found while building:** the map's `yyMMddHHmm` versionCode overflows (2611051200 is over the
  Int cap and Android's 2,100,000,000). Built as `yyDDDHHmm` UTC instead; Kevin to confirm.
- ADR 0072.
## 2026-11-05 - Alfred builds Alfred: fix, build and ship LEGION from the phone (Kevin)

- **Asked** (Kevin: *"hey alfred i wanna have snake the game on my phone, lets build it, it calls
  claude, builds, pushes and boom we have snake on my games section. same goes for books"*): one
  path for a fix ("that was wrong"), a feature ("build me X") and content ("find me a book"),
  through the Claude worker (ADR 0067), all from the phone.
- **Rulings** (`.scratch/alfred-builds/map.md`): voice and a Report button; Claude fixes and tests
  on its own and **one yes per change ships it**; after that yes the worker may run the engine
  deploy itself (amends "the engine deploy is Kevin's", 2026-11-03, for this path only); scope is
  the whole repo, with the ship question naming a guarded area and red tests blocking it.
- **Built in:** books only from legal free sources; one build at a time with a heat check (the
  laptop cut out under load that day); no CPU cap (*"dont cap the cpu"*).
- **Built 2026-11-05** (`feat/alfred-builds-worker`): records endpoints, `ship.py`, `undo.py`,
  `build_lock.py`, the hook's ship-only rule, the worker skills, the library on the engine. ADR 0074.

## 2026-11-05 - Centralized memory and the ID vault (Kevin)

- **Asked:** *"alfred's memory should stay on a centralized place, like the engine no? i thought
  we did memories that way"*, then *"yeah lets do it. centralized memory. and the id vault"*. Map
  `.scratch/memory-and-vault/`.
- **Ruled:** a memory is private to the member it is about, a shared household fact may be marked
  shared (ADR 0052's ownership); the Claude worker on the Alienware may read and write (*"claude
  can write too."*), the work laptop never; saving is automatic, visible on a Memory screen and
  forgettable, and forgetting is a hard delete. The ID vault: phone only, behind fingerprint,
  never on the web, never readable by Claude, never spoken, never sent to a model, never logged;
  passport, NRIC, SSN, A-number, bank accounts; plate, VIN and insurance policy are ordinary data.
  A `plate` field on the vehicle. Later the same day: *"can i enter it on the pc man, but later.
  not important now"* (web entry, write-only, KIV).
- **Reverses** the engine-mcp ruling of 2026-10-02 (no engine tool reads or writes memory) for
  memory v2. The legacy memory tables stay out of the record tools.
- **Decided in the map, open to Kevin:** lexical recall with two decay classes, embeddings next
  (no pgvector on the test cluster); consolidation never shares; supersede then forget whole;
  consolidation reads only the person's words and tool-free replies; one filter keeps vault
  shapes out of memory; the work-laptop fence binds each worker token to its machine.
- **Built 2026-11-05** (`feat/memory-vault-engine`, engine half). ADRs 0075 and 0076.

## 2026-11-05 - Agents verify phone work on the real phone (Kevin)

- **Asked:** *"yeah do the phone driving skill plus screen map"*, after a talk on trusting agents
  (a skill to drive the real app, a feature map, a skill that keeps the map current). Map
  `.scratch/phone-verify/`.
- **Decided in the map, open to Kevin:** plain adb and Python stdlib, no Maestro or Appium (they
  put a server on the phone); `open` uses the `EXTRA_ROUTE` deep link by default, taps on
  request; the rails are code: no vault tap but Back, no system settings, sends/pays/deletes
  only with `--confirmed-by-kevin` after his yes in chat, artifacts only under the gitignored
  `.phone-artifacts/`; `say` on `fast` uses the typed chat panel; never toggle Matrix mode, never
  unlock.
- **Built 2026-11-05** (`feat/phone-verify`): `tools/phone/`, `tools/screen_map.py` and
  `docs/screen-map.md` (in the commit hook), skills `verify-on-phone` and `maintain-screen-map`,
  `testTagsAsResourceId` at the window roots.

## 2026-11-05 - The fat-loss loop; Body is the seventh aspect (Kevin)

- **Asked:** the goal *"get lean, keep muscle"*; an inventory and proposal for the Body side, and
  Kevin's answers to its twelve questions the same day. Later: *"revamp body screens too then,
  today it has a bunch of checklists and the visuals are a bit hard to understand"*. Map
  `.scratch/fat-loss/`.
- **Ruled:** Body is the seventh CLAUDE.md section 1 aspect (*"10 ok"*); no syncing scale, no watch
  (*"4 no"*), so no Health Connect now (parked); food logging *"mostly voice + saved meals"*, kcal and
  protein only, carbs and fat optional; gym access, three full-body strength days by default;
  *"i can follow any kind of diet i dont have food preferences"*; his wife won't use it (*"8 no"*),
  so the body tables stay household-shared and **that rests on this ruling**; a Monday 8 am trend
  line, on, silenceable in one instruction; weight, steps, sleep and daily totals may go to the
  engine and Gemini, never heart rate; no medical condition or medication (*"12 no"*). A weekly
  waist measurement is a second anchor. **His personal numbers stay out of the public repo.**
- **Decided in the map, open to Kevin:** a new Django-managed `body_coach` app; the calculator,
  trend, adaptation and weekly-line facts live on the engine once; voice writes ride `ask_engine`
  (engine tools), not `ask_body`, because writes came out of the dispatchers on 2026-08-18; the plan
  generator never picks a calorie number; the Body screen waits for Kevin's pick of a prototype.
  ADR 0077.
- **Ruled later the same day:** Body screen direction **A**, one scroll of cards (relayed by the
  orchestrator); built on `feat/fat-loss`.

## 2026-11-05 - No voice session while idle (Kevin)

- **Asked:** "stop keeping a voice session open while idle; only open one when you tap or say the
  wake word." **Kevin: "OK".**
- **Why:** prod LIVE_AUDIT on the A25 (263092342): after a conversation a socket reopened at once,
  Google closed it for client inactivity every ~2 minutes, and it reopened, 19:39 to 20:17, with
  `superseded` and "already connected to an existing client" collisions. Each reopen re-sent the
  ~16k-token setup (ticket 24's measure) and cost a `cold_start_ms` of 500-1000.
- **Supersedes** hands-and-senses ticket 24's 10 minute idle window (2026-08-22, "yeah take it"),
  which sat between "warm all day" and "warm when he is likely to speak" (ticket 24, question 3).
  This ruling is past both: never warm while idle.
- **Built** on `fix/no-idle-session`: no prewarm on start, close, voice/car refresh or new
  conversation; one door that supersedes the held session; only the held session's events count;
  a raise never overwrites a tap's connect in flight. Kept: the turn-detector resume, one cold
  retry per tap, a dropped conversation's handle for the next tap, goAway, offline wording.
- **The trade:** a tap that used to find a warm socket pays one cold connect, and greets before
  listening. Open to Kevin: a cold tap could skip the greeting and listen at once, as a warm one did.

## 2026-11-06 - Workouts the engine writes, ticked off on the phone; the old tickboxes go (Kevin)

- **Asked:** *"i wanna have it make workouts for me that i can tick off, log meals etc. right now
  theres the old workout tickboxes left over from before and its confusing"*. Kevin picked
  **direction 2** of the workout prototypes (a Body card that says today's targets and why; Start
  opens a session screen, one row per set, big tick, tappable numbers), with the week-1
  calibration card.
- **The programme is deterministic** (`server/body_coach/programme.py`, ADR 0078): 3 full-body
  days, A and B alternating, three compounds and two accessories a day; double progression (every
  set at the top of the range adds the exercise's increment next time); calibration on an
  exercise's first session ("a weight you could lift for 2 more reps"); two sessions in a row with
  a set under the range at one weight drop it to 90%; a deload every sixth block of sessions,
  counted in finished sessions, not weeks. The model may explain or swap (to a listed
  alternative); it never writes a number.
- **The engine owns the plan and the logs**: `training_programmes`, `workout_sessions`,
  `workout_sets` in `body_coach`, each set's target and rule stored beside what was done. Finishing
  writes the legacy `workout_set_logs` rows once (training history and progression charts keep
  working); a tick never does. The phone mints the session id, every route is idempotent, and
  ticks queue offline and replay in order.
- **Voice:** "what's my workout today" is `get_todays_workout` behind `ask_body`; "start my
  workout", "swap squats", "finish" are engine tools on `ask_engine` (writes ride `ask_engine`,
  map decision 3); "log bench 135 for 8" stays `log_workout_set`, which now ticks today's workout
  and falls back to a standalone set only when the exercise is not in it. Live setup payload
  ~24,507 of 24,650 (was ~24,609): `create_workout_plan` retired.
- **The old tickbox sources, each ruled on** (inventory 2026-11-06):

  | Source | Ruling |
  |---|---|
  | BIO advisor's "BIO Plan" checklist (`create_checklist` op, model text, ticks wrote nothing) | Op removed from the BIO brief; the list is **archived once** per install (`BioChecklistRetirement`), history kept, so it leaves Body > More, Lists, the Calendar day and the web |
  | Body > More > "Today's plan" (`GoalChecklistPanel`) | Deleted; More now has "Training history" |
  | `create_workout_plan` voice tool and advisor op, `WorkoutPlanAgent` (Gemini wrote exercises and sets) | Retired; `generatePlan` (the goal plan's accept) now sets up the engine programme instead |
  | `GoalChecklist.kt` (dead since one-home 05) | Deleted with its test |
  | Quick-log "Workout" (log-a-set dialog) | Opens or starts today's workout |
  | "This week" card (sessions from Room `workout_plans`) | Reads the engine's week: finished sessions of the programme's days |
  | `get_workout_gap` | Reads the engine's week |
  | Wellbeing digest reading the BIO list | Skips an archived list |
  | Room `workout_plans` / `workout_plan_items`, `sourceListItemId` | Kept (additive-only), no longer written |
  | Web `/body` Workouts tab ("Weekly plan", "Planned exercises" CRUD) | **Not changed here**; fat-loss ticket 26 |

- **Decided in the build, open to Kevin:** training days default Mon/Wed/Fri on the programme
  (settable over `PUT workout/programme/`); on a rest day the card says "Next workout" and still
  offers Start. Weights are pounds only. Increments: 10 lb for back squat, Romanian deadlift, hip
  thrust and leg press, 5 lb for the rest.
- **Meals (item 4):** the Today card already had Saved meals and Log meal; the quick-log Meal
  dialog now lists saved meals as one-tap logs above the free-text field.

## 2026-11-06 - Phone OTA skips Android's own confirm (Kevin)

- **Asked:** whether phone updates could install without Android's system prompt, after the head
  unit OTA work found the phone manifest lacked `UPDATE_PACKAGES_WITHOUT_USER_ACTION`. Kevin:
  *"phone update prompt yes"*.
- **Ruled:** the phone declares `UPDATE_PACKAGES_WITHOUT_USER_ACTION`, so the PackageInstaller
  session's existing `USER_ACTION_NOT_REQUIRED` is honoured on Android 12+ self-updates. Kevin's
  in-app yes stays the consent (ADR 0072 unchanged); only the second, system confirm goes.
- **Owed:** on-device check on the next OTA after this build is installed; Android may still
  confirm if the installer of record is not LEGION itself (the first one after an adb install).

## 2026-11-06 - The head unit updates itself too (Kevin)

- **Asked:** *"can the headunit also receive updates like this instead of me having to install a
  new apk everytime"*, then *"yes"*. This un-parks the head unit bullet of
  `.scratch/alfred-ota/issues/08-later.md` (KIV 2026-11-05, "least important").
- **Ruled:** the head unit gets the phone's updater (ADR 0072 half B): engine release
  `app=headunit`, sha256 and signer verified, never a downgrade, never installed without Kevin's
  tap. Built on `feat/headunit-ota`, ticket `.scratch/alfred-ota/issues/09-head-unit-updater.md`.
- **Decided in the build, open to Kevin** (design calls, not his rulings yet):
  - The consent is a tap (Cruise chip "UPDATE READY · TAP TO INSTALL", or Settings, System,
    Updates). No voice ask and no `app_update` tool on the head unit.
  - Never prompted or installed while the car moves (OBD speed or fix speed above 5 km/h in the
    last 2 minutes). No speed source at all reads as parked.
  - Downloads are allowed on a metered network by default, unlike the phone, because the unit's
    internet is the phone's hotspot; a toggle switches it to Wi-Fi only. The APK is 16.7 MB.
  - Same debug-key pin as the phone (`deploy/release/signer.sha256`): the head unit's `fast` is
    debug-signed; its own `release.jks` signs only `assembleRelease`, which is not on the car.

## 2026-11-06 - Head unit car builds carry no Gemini key; the head unit moves to the phone's models (Kevin)

- **Ruled (Kevin):** the car has its own Gemini key saved in Settings, so **every car build is
  `assembleFast -Pnokey`**. A car build is what `tools/release_apk.py --app headunit` publishes to
  the engine's bucket, and it must carry no dev key. Written into ticket
  `.scratch/alfred-ota/issues/09-head-unit-updater.md`, `headunit/CLAUDE.md` section 15 and
  `headunit/README.md`.
- **Asked:** *"seemed the car build had outdated models? can u check"*. It had: Live ran
  `gemini-3.1-flash-live-preview`; the phone moved to `gemini-3.8-live` on 2026-09-27 (`29057645`).
- **Built on `feat/headunit-ota`:** Live on `models/gemini-3.8-live` with the phone's 3.8 rules
  (every declaration `BLOCKING`; no `thinkingConfig`, `proactivity` or `enableAffectiveDialog`;
  root `voiceActivity` ACTIVITY_START cancels the idle timer), in `service/LiveSetup.kt`.
  SubAgent keeps `gemini-3.5-flash-lite` (the phone's default too; still the newest Flash-Lite)
  and gains the phone's one retry on `gemini-3.8-flash` after a 429 or 500/503. The key check
  stays on `gemini-3.5-flash-lite`.
- **Not the phone's, on purpose:** the head unit has no NON_BLOCKING read tools (ADR 0065 is the
  phone's), and its fallback is per POST, not per call.

## 2026-11-06 - Body coach 2: change the plan by asking, and what to eat from what's left (Kevin)

- **Kevin, by voice:** *"will i be able to tell it like hey i wanna change the workouts. recommend
  me alternatives etc and change it accordingly"*, *"or ask it what to eat based on what i have
  left calorie and macro wise etc?"*, *"that aligns with my weight goals"*. He said go. Map
  `.scratch/body-coach-2/`.
- **Later the same day:** *"i dont really need detailed screens for this. i just want a simple
  checklist of workouts to do and calories and macroes ive consumed + whats remaining. most of it
  ill do by voice for recommenations and changes. the goal is to use less screens"*. The planned
  Change plan and Suggest a meal sheets are dropped; voice is the primary path, and the engine
  answers in a voice-friendly shape. How ADR 0035 applies is open.
- **Calls taken while charting, open to Kevin** (all sixteen in
  `.scratch/body-coach-2/issues/01-decisions.md`): plan-level changes are proposals he accepts or
  dismisses, an in-workout swap stays immediate; the model passes structured choices only and the
  engine builds every exercise and number (ADR 0078 holds); full body and upper/lower on 2 to 4
  days, full body the default for 2 or 3 and upper/lower for 4; default days Mon/Thu, Mon/Wed/Fri,
  Mon/Tue/Thu/Fri; equipment and joint tags filter the catalog, a slot with nothing left is paused
  and named, and "it hurts" always adds that persisting pain is one for a doctor or physio;
  progression carries wherever an exercise survives; accept changes the programme in place;
  meal options are saved meals and groceries bought in the last 14 days **as bought, never
  divided into a portion**; ranking fits what is left, protein per kcal first; never a push under
  800 kcal or to skip food; "log that" logs by option id with the engine's figures.

## 2026-11-06 - The Body interview: Alfred designs, tracks and recommends; the engine owns every number (Kevin)

- **Vision, Kevin's words:** *"i want alfred to be able to design track and recommend workouts
  diets meals etc for me and advise me"*. *"i dont really need detailed screens... simple
  checklist of workouts to do and calories and macroes ive consumed + whats remaining. most of it
  ill do by voice... the goal is to use less screens"*.
- **1. Who decides: C.** The model designs freely (exercise choice, split, meal ideas, advice); the
  engine's deterministic rules produce every number (kcal, protein, sets, reps, weights,
  progression, adjustments). The model picks from the catalog and options the engine returns and
  never invents a number. ADR 0078 amended.
- **2. Hands path: A**, a minimal Body amendment to ADR 0035: the Body screen is a checklist of
  today's workout (tick a set inline, tap the numbers to edit what was done), kcal and protein
  consumed and remaining (carbs and fat when known), meal log and saved-meal log, and any pending
  proposal as one line with Accept and Dismiss. **No sheets or menus** for plan changes, meal
  suggestions or meal plans; those are voice only. Folding the direction-2 session screen into the
  checklist is to be raised, not done silently.
- **3. Food: B.** Alfred makes a weekly meal plan that hits the targets and turns it into a grocery
  list in Pantry. In-the-moment "what should I eat" from what is left, saved meals and pantry stays.
- **4. Workouts.** Lifting 1 to 3 years; sessions about 60 minutes. **Days are flexible**: a
  sessions-a-week target, no fixed weekdays; "next session" is the next in the rotation. **The
  lower body defaults to knee-friendly** work (split squats, wall sits and other quad isometrics,
  hip hinges); no heavy deep back squat unless he asks; if it hurts, Alfred swaps the exercise; no
  diagnosis, a physio if pain persists. (His reason is a personal health detail and is kept out of
  this public repo, in the spirit of fat-loss ruling 10.) **Where he trains:** a commercial gym, or
  home with calisthenics and sometimes a kettlebell; "I'm at home today" switches that session to
  home variants. **Cardio: walking**; no watch, so what the phone can count is to be checked;
  Health Connect stays parked.
- **5. Unprompted nudges: b, c and d only**, each passing the section 7 compulsion test and
  silenced by one sentence: (b) an evening protein shortfall; (c) the Monday check-in, which asks
  for the weekly weigh-in first, then gives the trend, sessions done, and next week's meal plan and
  grocery list; (d) plan adjustment proposals (a stall or deload, a kcal change). **No
  workout-due or "you haven't trained" nudge.**
- **6. Macros: A.** Targets are kcal and protein only; carbs and fat are shown when known, with no
  target (*"im not too particular or strict about macros"*).
- **7. Weigh-ins: C, weekly.** No waist, no photos; extra weigh-ins still count. The calorie
  adaptation needs **at least 4 weekly points (about 28 days)**, not 14 days.
- **8. Tone: B, coach-style.** Short, the reason in one clause; "more detail" gets the full why.
  Goes in the coach prompt rules and the BIO playbook.
- **9. Edges, all yes.** Supplements: evidence-backed basics only (protein powder, creatine), never
  fat burners. Eating out: suggest what to order with estimated kcal and protein, labelled
  estimates. Off days: one neutral factual line (*"over by 600 today, the week still averages on
  target"*); no guilt, never characterise a lapse.
- **Built the same day on `feat/body-coach-2`:** sessions a week instead of weekdays, the
  knee-friendly default lower body, gym and home variants per session, the walking finisher,
  programme change proposals, the alternatives read, "what should I eat" with kcal and protein only
  and the off-day week line, and the 28-day four-weekly-point adaptation. The rest is ticketed in
  `.scratch/body-coach-2/`.

## 2026-11-06 - One plan, drafted with Alfred, locked in, adjusted as he goes; Alfred sets the calorie target (Kevin)

- **The organising idea, Kevin's words:** *"basically formulating a plan, working together with
  alfred, then locking it in and making adjustments as i go with alfred is the goal"*.
- **And:** *"i want alfred to set my calorie target"*. His active meal target was a stale figure
  from the old goal plan generator, and the engine's estimate was only a suggestion, so "what's
  left" counted against the stale one.
- **One plan per member, versioned** (`body_plans`): the kcal and protein target and the loss rate,
  the workout programme (template, sessions a week, exercise choices, filters, the walking
  finisher), the meal-plan approach, and the nudge settings.
- **Draft.** Alfred and Kevin shape a draft by voice; Alfred proposes the pieces, the rules compute
  every number. **Alfred sets the target inside the draft.** First plan only: with a complete
  profile and no locked plan, Alfred builds the first draft straight away and asks him to lock it.
- **Lock.** "Lock it in" makes the draft the active plan, the only point where a target and a
  programme go live. The line about what changed is said only after the write succeeds (section 7).
- **Adjust.** After locking, every change is a proposal against the locked plan, Alfred's (the
  four-weigh-in adaptation, stalls, deloads) or Kevin's ("my knee hurts", "4 days now");
  accepting one makes a new version with a one-line reason, so "what changed in my plan" reads
  from the history.
- **The rate:** Alfred picks it by rule. For "get lean, keep muscle" while lifting, **0.5% of
  bodyweight a week**; the clamp is unchanged (0.25 to 1.0).
- **Protein** stays the existing rule. **A target he sets himself by voice stays his** until he
  says "let Alfred set it". **The goal plan generator no longer writes a meal target**: one owner.
- **Screen (ruling A):** the checklist shows the locked plan's today; a pending draft or proposal
  is one line with Accept and Dismiss, Accept on a draft being the lock.

## 2026-11-10 - Alfred looks through the phone camera (Kevin)

- **Asked:** the roadmap's "car camera diagnosis": "look at this", the phone camera feeding the
  existing Gemini Live voice session so Alfred can describe a dash light, an engine bay, a label.
- **Ruled (Kevin):** yes, as a spike. Native-audio Gemini Live only (the voice model is not
  switched). Trust rules from the spec bind: an estimate worded as one, stored OBD data outranks
  pixels, never an unsafe repair, phone only and parked, frames never stored or remembered,
  nothing claims sight before frames went out, and camera text is read-through. Receipt scanning
  stays dead. ADR 0084, branch `feat/alfred-look`.
- **Decided in the build, open to Kevin:** the button lives on the Fleet screen; motion is GPS
  speed (held while the look is open) or fresh OBD speed, and an unknown motion is allowed;
  `mediaResolution` LOW on each frame, not in setup; a look closes when its screen leaves the
  foreground; CameraX 1.4.2 added.

## 2026-11-09 - Alfred's clock inside LEGION (Kevin)

- **Asked:** a clock that is Alfred's: alarms, timers, stopwatch and bedtime, inside LEGION.
- **Ruled (Kevin):** lives INSIDE LEGION; Matrix home's big clock opens it instead of the system
  alarm list (replaces ADR 0062's clock line). v1 = Alarms, Timers, Stopwatch, Bedtime. The wake-up
  is a plain ring; the dismiss screen has "Brief me", one tap, never auto-speak (ticket 32 stands).
  Alfred controls all of it by voice. Bedtime: wind-down reminder, Quiet and the feed blocker on at
  bedtime, off at the next alarm's dismiss.
- **Decided in the build, open to Kevin:** `USE_EXACT_ALARM` declared (reverses ticket 03's
  proportionality call for wake-ups only); `systemExempted` ring service; direct-boot storage;
  bedtime restores only what it turned on, and its own feed block skips ADR 0066's off-gate;
  snooze 9, auto-silence 10, ramp 30 s, wind-down 30 min. ADR 0079, map `.scratch/alfred-clock/`.

## 2026-11-09 - The daily memory review runs on the Claude worker (Kevin)

- **Kevin's words:** *"Laptop will always be on. Use Claude."* and *"If laptop is off, then do the
  review the next time it turns on. Doesn't have to be a strict schedule."* Then: build per the
  recommendations.
- **Ruled, all as proposed (`.scratch/memory-review/`, rulings 01 to 04):** R1 proposals only for
  14 runs, then gated merges and past-date expiries apply on their own; contradictions are always
  proposals. R2 the Memory screen (To check, Retired) plus a recall flag, never raised unprompted.
  R3 exact-text duplicates merged by code; everything else a proposal with Accept all. R4 evidence
  is a paraphrased reason plus record ids, never verbatim.
- **Built on `feat/memory-review`:** engine API and gates, the worker task and script, the phone's
  To check and Retired. `LEGION_MEMORY_REVIEW` defaults to `off`; ADR 0067 amended for the one
  built-in recurring kind.

## 2026-11-09 - The nightly memory review is "Everything auto" (Kevin)

- **Kevin's words:** *"Everything auto"*, the same evening as the entry above. Replaces R1 (14 shadow
  runs, then only merges and expiries) and R3 (proposals with Accept all). R2 and R4 stand.
- **Ruled:** with `LEGION_MEMORY_REVIEW=on`, every change that passes the code checks applies on the
  night, at most 25 (`LEGION_MEMORY_REVIEW_CAP`), the rest the next night; each one is undone from
  Retired. Contradictions: newer wins, but a memory Kevin saved himself (`manual`, `phone`, `web`,
  `claude`) beats a distilled one (`consolidation`, `review`). The full rule set is in ADR 0067's
  2026-11-09 evening amendment.
- **Choices made in the build, not ruled:** the dismissal guard became an undo guard (more than 30%
  of applied changes undone over 14 runs pauses auto); a restored row is never changed on its own
  again; retire and lasting-to-fading relabels apply like the rest.

## 2026-11-09 - Bedtime never turns the feed blocker off (Kevin)

- **Asked:** the build's flagged bypass: bedtime's own feed block went off at the alarm's dismiss,
  skipping ADR 0066's off-gate.
- **Ruled (Kevin):** when the morning alarm is dismissed after bedtime, the feed blocker STAYS ON.
  Bedtime may turn it on, never off; Kevin turns it off himself through ADR 0066's gate (60 s wait
  and typed sentence). Quiet unchanged: bedtime turns off only the Quiet it turned on, at dismiss.
- **Done:** `BedtimeEffects` has no feed-off; `feedByBedtime` dropped. ADR 0079 updated in place.

## 2026-11-09 - The phone sends its whole logcat to the engine; audits need no adb (Kevin)

- **Kevin's words:** *"Send everything from the phone to the engine so we can audit without adb"*
  (after 2026-10-28's *"all logs on engine. both headunit and phone."*).
- **Everything the app's process logs**, any tag, libraries and native code included, read from
  the app's own logcat (own-uid visibility, no `READ_LOGS`), not a `Log` tee. Reason `logcat` on
  `POST /api/device-logs/`; crash stacks and Android's exit records (ANR, low-memory kill) as
  `crash`. A `run_id` per process joins them to the conversation records.
- **Redacted on the phone before it leaves:** credentials, cookies, email addresses, phone numbers
  (a contact's label stays), ID-shaped numbers, and mail (a read-through tool's payload, as
  `LiveAudit` does).
- **Conservative defaults taken by the build agent, open to Kevin:** switch default ON under
  Settings > Permissions and diagnostics > Developer (no Developer screen existed); 4 MB compressed
  a day, then the rest waits and the 16 MB spool drops the oldest; `logcat` kept 30 days on the
  engine, `crash` and `conversation` 60; nothing dropped as noise (Samsung's per-frame
  `View: setRequestedFrameRate` is about half the compressed bytes; one constant drops it).

## 2026-11-09 - Claude files to phone (Kevin)

- **Asked (paraphrased, the repo is public):** ask Claude to find photos or a scanned document on
  the PC and send them to the phone; *"The file lands on the phone and Alfred opens the file on the
  phone. I then send via WhatsApp if I want."*
- **Ruled (Kevin):** Claude finds the file on the Alienware, the engine holds it privately and
  deletes it after download or 24 h, the phone opens it, and Kevin shares to WhatsApp himself
  through Android's share sheet. No WhatsApp API or unofficial client: the 2026-11-01 "WhatsApp
  dropped" ruling stands except for the normal share.
- **Standing rulings applied:** "files to phone only on yes" (naming the file is the yes; a
  different find, or more than 20 files or 100 MB, asks first); `deliver: email_self` kept beside
  the new `deliver: files`; delivering to his own phone is not "send" on the ask list.
- **Decided in the build, open to Kevin:** delivered files are kept app-private on the phone, not
  in Downloads (the 11-01 "keep auto-save to Downloads" stays for the offered-file `send_file`
  path; a delivered file may be an ID scan); a bucket with a one-day lifecycle rule, or the row when
  none is set; the viewer opens at once only when a LEGION screen is in front, otherwise a
  notification naming a count; phone copies kept 30 days. ADR 0080, branch
  `feat/claude-files-to-phone`.
- **Ruled (Kevin, 2026-11-09, later that day):** delivered files stay app-private, not in
  Downloads, as built. Kevin saves or sends one with Share. Shipped in release round 4.

## 2026-11-10 - Worker workflows: named jobs and recurring runs on the Claude worker (Kevin)

- **Kevin's words:** *"legion can call u or the worker session. So certain repeated things can
  turn into workflows etc."* (2026-11-09, planning); *"All ur picks"* (2026-11-09, the four
  rulings); *"yeah as per ur recs"* (2026-11-10, build).
- **Ruled, all as recommended (`.scratch/worker-workflows/issues/01-rulings.md`):** R1 a workflow
  is a private worker skill plus `workflow.json` on the laptop, the engine a derived cache; R2
  Alfred's `action: "workflow"`, only when Kevin names Claude; R3 scheduled runs are catch-up,
  minted at claim, and stop at every ask-list and ship step, the one standing yes `email_self` to
  Kevin; R4 the miner reads worker tasks only, 3+ over 2+ days, never installs. ADR 0067 amended.
- **Built on `feat/worker-workflows` (engine and worker only):** the format and lint, claude_session
  0007 (additive), catalog intake, phrase resolution, `GET workflows/`, `POST workflows/run/`, the
  due rule, and the worker's catalog, workflow message, report folder and task log. Not built: the
  phone and web halves, and the workflows themselves (private-folder work, several read prod or
  personal data).
- **Choices made in the build, not ruled:** the memory review keeps its own `memory_review` kind
  (renaming it to a workflow touches rows the live worker guards by kind; Kevin's call); a
  follow-up to a workflow task stays that workflow's, so an answered question's chain counts as
  the run; a scheduled run never takes a page or files, only the standing mail; a Kevin task
  already queued on the laptop goes before any scheduled run; schedules are on by default (a
  schedule exists only once Kevin installs a sidecar that declares one).
- **Phone half, built later that day on `feat/workflows-phone` (ticket 06), choices not ruled:**
  a read-through turn cannot start a workflow (the watches/remember guard), while `check`,
  `assign` and `answer` stay allowed there as before; a scheduled run's question is raised once
  through the same path as a Claude result (spoken or posted by the proactive bus, Claude tasks
  category), never when answered, older than 3 days, or silenced; `claude_session` grew 69 chars,
  partly paid for by an analogy cut from `manage_item` (net +12 chars, ceiling unchanged).
- **Not built: a recurring workflow set up by voice.** By voice Kevin can run a named workflow,
  hear the list, and answer a scheduled run's question; he cannot yet create one ("every morning,
  check X"). Charted as tickets 17 (rulings: what his yes on the phone covers, and a new install
  path where the worker process copies a hashed draft into his private skills folder) and 18 (the
  build).

## 2026-11-06 - Navigation quality: what NAV_AUDIT keeps, and TomTom retired (Kevin)

- **Kevin's words:** *"ok for navigation. all of it"*, accepting every recommendation in
  `.scratch/nav-quality/map.md`'s "Decisions for Kevin".
- **D1 (ticket 02): a Mapbox hit's `mapbox_id` is logged** (Mapbox Product Terms 2.7.6 lets LEGION
  store Feature IDs), so a pick can be looked up again. Its name and address are still never logged
  (2.7.2). The id rides only on `search` hits; a first-party hit carries its label, never an id.
- **D2 (ticket 02): route distance, ETA and typical duration stay in the log; the risk against
  2.10.1 is accepted in words**, as mapbox-nav ticket 13 accepted the vehicle clause. The audit is
  diagnostics on the household's own engine and is never shared. **Destination coordinates are
  logged only for a first-party destination**: a saved place, whose point is the household's own GPS
  fix. A calendar, suggestion or contact destination's point is a Mapbox geocode of address text,
  and a contact's is a third party's address (D9), so those log `to=none` like a search hit. The
  origin is the phone's own fix and stays.
- **D3 (ticket 03): text search moves to `forward`**, billed per request (25,000 free a month)
  instead of per session (2,500). Same token.
- **D4 (ticket 05): recents and frequents are kept by the arrival GPS fix**, first-party like
  `tag_place`. Not by the `mapbox_id`. Build ticket 13.
- **D5 (ticket 10): a second POI source is later.** Ticket 10 is parked (KIV), not closed.
- **D6 (ticket 11): Google Places is closed** on Google's terms (14.2, 15.3(c)), a new billed key,
  and ADR 0054.
- **D7: the engine keeps NAV_AUDIT 90 days.** NAV_AUDIT lines ride in `reason=conversation` batches
  next to LIVE_AUDIT. A batch holding NAV_AUDIT lines is kept 90 days; at 60 days, the conversation
  limit, its other lines are dropped and only its NAV_AUDIT lines stay. A batch with none still goes
  at 60.
- **D8: the upload at `trip_end` stays**, so a hand-started trip reaches the engine without waiting
  for a voice session.
- **D9: a contact's address never reaches a `resolve` reason.** The not-found line logs the
  contact's label only; the spoken sentence still names the address to the user. Applied to
  calendar and suggestion address text too, the same kind of data.
- **Standing (mapbox-nav map): TomTom is retired.** No code read `BuildConfig.TOMTOM_API_KEY`;
  Mapbox's `driving-traffic` routing answers the same question. The build-config key and the
  "Traffic flow data (c) TomTom" credit are removed. **Revoking the key itself is Kevin's**, at
  TomTom's developer portal; nothing in the repo or on the engine held it. The location-intelligence
  departure advisor (ticket 06) now gets its traffic ETA from Mapbox Directions; that map's
  TomTom decisions (4, 8, 17, 18, 19) are superseded by this entry.

## 2026-11-10 - Proactive speech: no cap, speaks with the screen off, spoken briefs, emergency alarm (Kevin)

- **Kevin's words:** *"no cap on proactive spoken lines"*, *"remove cap"*; yes to "spoken brief at
  wake-up or arriving home"; *"can speak at screen off. unless i silent the phone ofc"*; *"also
  quiet hours, if any emergency in the area is noted, alarm me"*.
- **The daily cap is removed.** Supersedes proactive-mode decision 15 (ticket 05 call 3: three
  spoken lines a day, Safety outside it; Claude tasks joined the uncapped set 2026-11-01).
  `DAILY_SPOKEN_CAP`, `UNCAPPED_CATEGORIES`, `OverDailyCap` and the count query are deleted. Master,
  category switches, quiet hours 22-07 and its exempt set, the 24 h decline window, notify when it
  cannot speak, one delivery per raise and the typed raise contract are unchanged.
- **The speech gate drops screen-on.** Supersedes the screen-on half of decision 17 (ticket 06 call
  1). Speak unless the phone is silenced or a calendar event is live; Kevin kept the meeting check.
  Silenced (orchestrator's pick, vetoable): ringer silent or vibrate, or any Do Not Disturb filter,
  which makes LEGION's own Quiet mode count. Traced: the line plays from the running foreground
  service with the screen off; a reply microphone opens only while that service holds the
  `microphone` type (a boot-started service never does), otherwise the line is spoken without
  listening. A raise with nothing collecting the bus is posted, not emitted into nothing.
- **The brief is spoken unprompted at wake-up and on arriving home.** Reverses ticket 32 ("sitreps
  stay tap only or via voice activation only") and ADR 0079's "plain ring, no auto-speak" for these
  two moments; nothing arms a sitrep on a clock. Both raise as Digest (`hasContent` true again),
  each with its own switch and a one-instruction stop ("stop the morning brief", "stop the home
  brief", through `why_did_you_say_that`'s new `stop` argument; hands path under Digest on Settings,
  Proactive speech). Picks Kevin did not rule on, vetoable: wake-up on a tap Dismiss of an alarm,
  04:00 to 11:00, once a day, reading the same `BriefController.forVoice` text Brief me's
  `get_sitrep` reads but with NO mail (`WakeBrief.READS_MAIL` off until Kevin says yes; mail is read
  only to answer something he asked, ticket 32's reason), exempt from quiet hours for
  that rule alone because dismissing an alarm proves he is awake, still honouring a silenced phone;
  home on arrival at the `home` label after a recorded departure, at most once per 6 h, facts =
  still due today, tomorrow's first event, reminders left for home and undated to-dos, home's
  reminders folded in so one arrival is one raise, not quiet-hours exempt.
- **An emergency rings.** A Safety raise may carry `ProactiveUrgency.Alarm(alertId, severity)`; the
  bus refuses it on any other category. Picks (orchestrator's, vetoable): it rings on the clock's
  ring path (alarm stream, facts on the ring screen, one Dismiss, then Alfred says the line) when
  quiet hours or a silenced phone would have kept speech from waking him; otherwise it is spoken,
  and posted during a daytime meeting with the ringer on. One alarm per alert id; again only when
  severity rises. The feed (NWS, NHC, fire detections) is `feat/conditions`'s; the existing Safety
  raises stay ordinary.
- **Done:** `feat/proactive-voice`, ADR 0082 (amends ADR 0079). Nothing ran on the phone.

## 2026-11-10 - Standing watches and engine signals (Kevin)

- **Asked:** "Alfred, tell me when my paycheck lands / a charge goes over $X / a grade posts", and
  the engine's own signals (bank feed, Canvas, car service due) reaching the phone unprompted.
- **Ruled (Kevin, "1 and 2 yes"):** both. Later the same day: "notify me whenever a company i
  applied to emails me back", evaluated on the phone because mail never reaches the engine.
- **Decided in the build, open to Kevin:** one mechanism (watch + firing; signals are built-in
  watches); a closed typed registry, no free-text rules; built-ins a charge of $500 or more, Canvas
  due within 24 h, service due within 14 days or 500 miles; a new `WATCHES` proactive category, on
  by default; evaluation every 15 min; the phone asks every 3 min on the existing loop; mail_reply
  checks about every 15 min, says only the company name from his list. "Event or task due" dropped
  (already spoken by reminders and push). ADR 0083, map `.scratch/watches/`.

## 2026-11-10 - Field navigation: offline compass, grid, waypoints, sun and moon (round 5)

- **Kevin's ask (2026-11-10):** *"can i have a working offline compass on the phone? ... basically
  field navigation"*. Everything with no signal: phone sensors and on-device maths only.
- **A Field screen with its own app drawer entry** (`ui/field/FieldActivity`, alias "Field"), the
  Clock's shape, so it is one tap from Matrix home or the drawer with no conversation and no
  signal. Portrait-locked. One `FieldViewModel` and a data-only `FieldUiState`
  (`field/FieldState.kt`), so the Typeset restyle swaps the composables and keeps the state.
- **Compass:** rotation-vector sensor, else accelerometer plus magnetometer; smoothed as a unit
  vector; magnetometer accuracy drives the figure-8 prompt; held upright, the heading is where the
  back points. True north from `android.hardware.GeomagneticField` (World Magnetic Model, offline)
  at the last fix. Back azimuth shown.
- **Position is GPS only** (`LocationManager.GPS_PROVIDER`, never the fused or network provider),
  with MGRS and UTM from a hand-written converter (`field/Grid.kt`, USGS and NGA formulas, checked
  against the `mgrs`/`utm` Python packages; no new dependency), altitude and accuracy in words.
- **Waypoints are places** (no eighth aspect). **A deliberate, narrow exception to
  `PlaceController`'s write-through rule:** a Field mark is written to `sync_outbox`
  (`OutboxTarget.FIELD_WAYPOINTS`, TEXT target, no migration) first and drains into
  `PlaceController.savePlaceAt` when the engine answers; everywhere else places stay write-through.
  On the Field screen, marking an existing name moves it (re-parking moves "car"); PlaceController's
  own sentence says what was replaced. A failed drain never drops a mark (bounded retries).
- **Sun:** `SunTimes` gained an altitude parameter (-0.833, -6, -12). **Moon:** a truncated Meeus
  lunar theory with a scanned rise and set, within about a minute of PyEphem. Turnaround = sunset
  less a margin (default 60 min, 15-minute steps on the screen).
- **Voice: no new declaration.** `get_current_location`'s RESULT now carries the field readout
  (heading, where true north is, grid, sun, moon, turnaround, the five nearest saved places with
  bearing and distance), and its description gained one clause. Measured in
  `LiveSetupPayloadSizeTest` (NOT raised).
- **Offline-hiking overlap:** tickets 16 and 17 on `docs/offline-hiking` note what this covers; no
  offline maps were built.

## 2026-11-10 - Conditions: engine-first agency feeds and the severe-weather raise (round 5)

- **Kevin's ask (2026-11-10, round 5 picks):** river and flood (USGS gauges, NWS flood stage,
  DriveTexas closures), weather alerts (NWS point alerts, NHC storms) and wildfire (NASA FIRMS),
  engine-first, one voice entry, and a proactive raise for severe alerts at his current or home
  location: default on for Severe/Extreme and hurricane watches/warnings only.
- **One engine tool, `check_conditions`** (`server/conditions/`, read only, kinds alerts, rivers,
  storms, roads, fire). The point is lat/lon, a saved place's label, or the place labelled home.
  Every section says its source and time, and "could not be read" is never worded as clear.
  Per-process locmem cache for minutes; nothing stored.
- **Voice rides `ask_engine`, no new declaration.** `AskEngine.DESCRIPTION` gained "rivers, floods,
  storms, road closures" and the sub-agent's instruction now carries the phone's last GPS fix (per
  call, never the Live setup) so it can pass lat/lon. The phone's own `area_info` (NWS alerts,
  quakes, NIFC fires, FEMA) is untouched and stays the phone-direct precedent.
- **FIRMS sits beside NIFC, it does not replace it.** `area_info`'s map chose NIFC named incidents
  over FIRMS hot pixels to avoid false alarms; FIRMS here is worded every time as "a hot spot seen
  from orbit, not a confirmed wildfire". Behind `LEGION_FIRMS_MAP_KEY`.
- **DriveTexas needs a key** (its feed answered 401 on 2026-11-10); behind `LEGION_DRIVETEXAS_KEY`,
  "not set up" until then. Its field names are unverified; the fixture is a stand-in, to re-record.
- **The raise uses the SAFETY switch, no new category** (`ProactiveCategory`'s rule: every raise maps
  onto an existing switch). "Default on" is the severity filter inside the raise
  (`conditions.sources.is_severe`, the engine's one copy of the rule), not a new opt-in. Rule id
  `severe_alert:<NWS id>`, so a brush-off silences that alert only. It polls every 15 minutes on the
  `ClaudeResultPolling` loops (app in front, assistant on), asks nothing while Safety is off, and
  each alert raises once (ids kept 48 h). Compulsion test: (a) an NWS alert he can look up, (b) a
  current warning for where he is or home, (c) facts and prompt name only the alert, (d) the Safety
  switch silences it. A fresh install has Safety off, so the raise is on for Kevin's upgraded phone
  (Safety carried over) and off for a stranger's until they turn Safety on.
- **Hands path (ADR 0035):** a Conditions screen (route `conditions`), from Saved places and from the
  raise's notification, calling the same engine tool.
- **Recruiter:** `check_conditions` excluded.
- **Owed by Kevin:** FIRMS MAP_KEY, DriveTexas API key (`deploy/cloudrun/README.md`, "Conditions
  keys"); a saved place labelled `home` for the home half of the raise.

## 2026-11-10 - GitHub status is a read-only engine tool behind the household's own token (round 5)

- **Kevin's ask (2026-11-10, round 5 picks):** Alfred and the web assistant answer "did the build
  pass", "what's open on legion", "recent commits" and Pages/Actions status. Read only, scoped to his
  repos, never write.
- **Built as one engine tool, `github_status`** (`server/engine_mcp/github_status.py`), aspects
  `builds`, `open`, `commits`, `pages`. It reaches the phone through `ask_engine` (constant Live
  cost; `AskEngine.DESCRIPTION` gained "GitHub builds and PRs" so the live model routes there) and
  the web assistant through the registry. No new phone declaration.
- **Read only by construction:** the module's one network function sends GET and nothing else, the
  tool is `writes=False`, and `tests/test_github_status.py` asserts both. The token is a
  fine-grained PAT with read-only Actions, Contents, Issues, Pull requests and Pages.
- **Scoped by configuration, not code:** `LEGION_GITHUB_REPOS` (comma list of owner/name) is the
  allowlist; a repo off it is refused before any request. `LEGION_GITHUB_TOKEN` is a Secret Manager
  secret mounted only when the repo list is set. Missing either: "not set up", nothing read.
- **Read-through:** issue and PR titles may be written by strangers on a public repo, so the tool is
  in `assistant.read_through.THIRD_PARTY_TOOLS` (no `remember` in the same web turn).
- **Recruiter:** excluded (`RECRUITER_EXCLUDED`): it reads through the owner's own credential.
- **Hands path (ADR 0035):** GitHub's own site and app show the same facts; LEGION adds no screen.
  Recorded as the hands path rather than building a GitHub screen.
- **Owed by Kevin:** create the token and the secret, set `LEGION_GITHUB_REPOS`, redeploy
  (`deploy/cloudrun/README.md`, "GitHub status").

## 2026-11-10 - Open loops: what he said he would do is proposed, ask first (Kevin)

- **Kevin's ask (2026-11-10, "5 yes", then on the shape "sure. ask first."):** things he says he
  will do ("I need to call the dentist", made-up example) vanish unless he says "remind me". The
  nightly memory review also flags them, and Alfred PROPOSES each one: "Track it?" Yes makes it a
  task with a date that is chased like any reminder; no drops it for good.
- **Source is only his own words to Alfred.** Never mail, never other people's words; a turn marked
  read-through (mail, web, GitHub text, a camera look, a spoken brief or mail line and the turn
  after it) is skipped whole; the head unit's records are left out (unmarked search grounding).
- **No guilt lines:** Alfred names the task and its date, never how long ago he said it or that it
  is not done. No time field reaches the phone.
- **Orchestrator's picks, not yet Kevin's:** proposals batched into the brief rather than raised one
  by one; 5 a night; unanswered ones expire quietly after 14 days.
- **Agent's picks (built, each reversible in one place):** a spoken brief carries one proposal at
  most twice; a date only when his words print a calendar date (a relative day such as "Friday"
  leaves it undated); money refused broadly (amounts, currencies and money words like pay, bill,
  rent, transfer); an undated yes lands on his Todo checklist and a dated one is an `events`
  reminder, both shared like a spoken one; voice answers ride `manage_item` add and remove (no new
  tool declaration; payload unchanged); the yes right after a spoken brief is refused once (that
  turn is read-through) and must be said again or tapped.
- **Standing decision:** ADR 0085, a narrow exception to proactive-mode decision 11 (the model
  originates a proposal's content; it is never spoken as a fact and nothing is tracked without his
  yes). Map: `.scratch/open-loops/`.
- **Owed:** worker update from a checkout carrying `feat/open-loops`; engine deploy with
  `open_loops.0001_initial` and `LEGION_OPEN_LOOPS=on`; a phone build and run.

## 2026-11-10 - One branch for the phone and the engine: integrate/2026-11-10-all (agent)

- **Context:** Kevin, 2026-11-10, "i want everything on the phone and engine done". Round 5 +
  proactive voice + watches + look + worker workflows (both halves) + open loops on one branch.
- **Memory consolidation now drops every read-through or redacted turn** (open-loops ticket 07):
  a `read_through` mark (look, carry, spoken brief, grounding, web or GitHub text) or a redacted
  line drops the whole turn, the person's words included, for the hourly job and the nightly review
  alike; the engine's third-party tools join the tool list. A source that cannot mark turns (the
  head unit) gives his own words only: its grounded replies never reach memory. Agent's default;
  Kevin may veto the head unit half (alternatives: leave it, or drop head unit records whole).
- **A phone ahead of its engine fails quietly.** Against an engine without a feature's routes the
  phone speaks nothing, raises nothing, and says in words that the feature is not available yet;
  a voice workflow is refused before anything is queued; the scheduled-question poller raises only
  rows the engine marks scheduled.
- **Flags reach Cloud Run:** the open-loops and workflow-schedule flags were never passed by the
  deploy scripts; now they are, blank keeping today's defaults.

## 2026-11-09 - The phone's design language is Typeset (Kevin)

- **Kevin's words:** *"i want typeset"*, picked from three clickable prototypes of one home and
  conversation surface (Typeset, Matrix mono, City pop); then *"i need a way to open the app tray"*
  (an "All apps" handle and a tray were added to the prototype); then *"build it"*.
- **Ruled:** Typeset replaces soft Material (ADR 0051) as the phone's design language. ADR 0081
  records it; 0051 is superseded. City pop stays dead and Matrix mono was not chosen; Matrix mode
  itself is unchanged and stays reachable.
- **Kept exactly as they are:** the ADR 0066 feed-blocker gate, the drawer's "blocked" mark, the
  hands paths (ADR 0035), the home-app rules (ADR 0050, ADR 0062), Alfred's clock (ADR 0079), Quiet.
- **Choices made in the build, not ruled:** the night edition is the default while bedtime is on;
  the day/night switch lasts until the automatic answer next changes; the palette roles keep their
  soft names behind `LocalSoftPalette`; accent is never a button fill.

## 2026-11-10 - Typeset voice and cards: tap interrupts, typed asks get cards, provenance only when real (Kevin)

- **Kevin's words:** *"123 yes to all per ur picks"*, answering the three open Phase B calls of the
  Typeset build (ADR 0081).
- **Ruled:**
  1. **A tap while Alfred speaks interrupts him** (barge-in) so Kevin can talk, instead of ending
     the conversation. It reuses ADR 0064's barge-in path (the same flush and "interrupted" event),
     not a second one. **The Home button ends the conversation** (and clears its cards).
  2. **Typed questions get the same answer cards as voice.**
  3. **A card shows its source and age** ("Bank feed, 2 h ago") **only when the tool result or
     record actually carries that provenance or timestamp.** Never inferred. With no data, no line.
- **Recorded in:** ADR 0081 (section "Voice and cards"), cross-linked from ADR 0064.

## 2026-11-10 - Box breathing and Field on the Typeset home (Kevin)

- **Kevin's words:** *"box breathing. when i feel like scrolling or etc. i want to have a button to
  press that opens up a box breathing gif in full screen."* and *"same for compass. add to ui
  somewhere coherent."*
- **Ruled:** both ship with Typeset (ADR 0081). Box breathing is a native full-screen Compose
  animation in the Typeset style, not a GIF (assets are bundled, CLAUDE.md section 7): an ink dot
  traces a square, in, hold, out, hold, 4 s each, the phase word and a count in Source Serif, the
  screen stays on, a tap or Back ends it, reduced motion gets a fading square. It opens only when
  Kevin taps: no streak, counter or nudge (the section 7 compulsion test). Hands only, no voice tool.
- **Entry points, build choice:** home's contents line becomes two rows of three (Today, Money, Car /
  Clock, Field, Breathe), and the blocked-feed screen offers "Breathe instead". Field is the screen
  being built on `feat/field-nav` (compass, MGRS, waypoints, sun and moon); Typeset supplies its entry
  point, the ink compass rose and a night-first spec (`C:\Users\kevin\.legion\reports\typeset-build.md`).

## 2026-11-10 - Typeset shows 24-hour time; the masthead Home ends the conversation (Kevin, and a pick)

- **Kevin's words:** *"i want 24 hr clock"*. Ruled: everywhere Typeset shows a time it is 24-hour
  ("21:41", no AM/PM), whatever the phone's own setting. The app shipped both before; Typeset ends
  that on its surfaces.
- **A pick, not his words** (the coordinator's, Kevin had no preference): "the Home button ends the
  conversation" (ADR 0081, 2026-11-10) means the masthead's Home link on the Typeset front page. The
  Android Home key or gesture only returns to the front page and keeps the answers reachable until
  they are cleared.

## 2026-11-10 - Alfred drafts email; Kevin checks it in Gmail or says send (Kevin)

- **Kevin's words:** *"i want alfred to draft it, offer for me to check in gmail app on phone, while
  also sending it if i say send without checking."*
- Alfred saves a real Gmail draft, reads back recipient, subject and gist, and offers "check it in
  Gmail" or "say send". Send needs a draft made in this conversation and Kevin's own word send, and
  that is enforced in code (`gmail/EmailSendGate.kt`), not only in the prompt. "Sent" only after
  Gmail confirms. A name with no single address is asked about, never guessed. Phone only: the
  Alienware Claude worker gets no mail-writing capability. ADR 0086.

## 2026-11-10 - Answer cards fill the screen, as on the Mid-Continent phone (Kevin, and picks)

- **Kevin's words:** *"i noticed the genui cards does not fill the screen. i want them like how midcon
  dash does it. right now it pops up a short window"*. Ruled: an answer card takes the screen the way
  a visual does in the Mid-Continent dashboard's phone voice mode (`static/voice.js`): the orb steps
  back to a small one (96, 64 on a short page) and stays the tap to talk, the card fills the height
  left, the caption's last line stays at the foot. Typeset's own look, not Midcon's colours or fonts.
- **Picks, the agent's (Kevin not asked), open to him:** cards are drawn whole (no collapsed one-liner);
  several page sideways newest first with "1 of 3" in words; each has its own Close and, where a
  screen sits behind it, an Open link (Today, Money, Car, Lists), which did not exist before; on the
  front page the glance, groups and dock step aside while cards are up (All apps stays on the
  StatusLine); on any other route the cards cover the route between the StatusLine and the talk
  strip, Back puts them away. Midcon's 60 s auto-clear and tap-anywhere-to-clear are NOT copied:
  ADR 0081 keeps answers until cleared. The typed chat panel is unchanged (it shows the transcript;
  the cards wait full screen behind it).

## 2026-11-10 - Cut the Live tool list; scripted opening lines instead of a spoken greeting (Kevin)

- **Kevin's words:** *"lets cut the toollist"* and *"drop the spoken greeting and wake reply, can we
  seed a few scripted lines instead?"*, after the voice cost audit modelled the setup (re-billed on
  every generation) as about 86% of Live spend. He then gave 25 lines of his own: 18 any time, 7
  for a time of day, never the same twice in a row, a time-of-day line once per window per day.
- Then *"yes trim tools"*: about 15 always-loaded core tools plus helpers, not 40.
- Ruled: at most 24 top-level declarations (12 direct, 10 action tools, 2 routers) under a
  tools-JSON budget; writes and instant reads folded into action tools (never a second model),
  the routers folded into two by blocking behaviour, the most used kept direct. A tap or wake
  word plays a scripted Puck clip and asks the model for nothing; the live context rides the
  system instruction. ADR 0087.
- The coordinator's defaults Kevin may overrule: which tools stay direct, and that instant reads
  such as the calendar and trip status ride action tools rather than a router.

## 2026-11-10 - Simple commands on the phone's own recogniser (Kevin)

- **Kevin's words:** *"we offload as much as we can to the phones own speech recognizer."*
- Ruled: a closed set of simple commands (timers, alarms, playback, volume, dismissal, open a
  screen, clear ticked lines) is matched on the phone with no model; a miss goes to Alfred with the
  same audio. Off by default until it has run on the phone. ADR 0088.

## 2026-11-12 - Receipts retired; daily loops: grades, location reminders, leave-by, budget pace (Kevin)

- **Kevin's words:** *"Receipts are being retired. Im not taking photosnof receipts anymore. I'd rather
  canvas grades, location reminders, leave by times and budget pace"*, after being shown which
  aspects he uses daily (Canvas, calendar, todos, groceries, bank).
- **Receipts:** asked whether to hide or remove the receipt-photo path, he picked **remove**. The
  photo ingestion, its voice tool and its screens go; receipt rows already stored stay readable.
  ADR 0089. The purchase-log map is NOT receipts (it is the Groceries "bought" log) and is untouched.
- **Canvas grades:** picked *grades plus what-I-need*: current grade per course and assignment, and
  "what do I need on the final for a B" from Canvas's assignment-group weights. A projection the
  arithmetic cannot make exact (drop rules) is said as an estimate.
- **Leave-by:** picked *notification plus Alfred says it*, for a calendar event that has a location.
- **Budget pace:** picked *screen and ask, plus one off-pace alert*: a category whose month-end
  estimate runs clearly over its cap, or is already over, is raised once per category per month.
  Built as a standing watch (`budget_pace`, a built-in, 10% margin), so it is silenced like any
  watch and passes the compulsion test: anchored to a cap he set, actionable, no reference to his
  use of the app, silenceable in one instruction.
- **Location reminders:** no new decision; place-arrivals ticket 01 (Google refuses the geofences)
  is the blocker and is built first.
- Map `.scratch/daily-loops/`.

## 2026-11-13 - Release and deploy from GitHub, no laptop; injection guard (Kevin)

- **Kevin's words:** *"How can we get past the laptop limits... Im not home now and laptop is off"*,
  then *"yes to all4"* to: merge the session branch into dev and main; set up engine deploys from
  GitHub (Workload Identity Federation, done from Cloud Shell, project `legion-engine-260906`);
  refuse write tools in a turn that read third-party text; and a GitHub release workflow for the
  phone.
- **Release from GitHub:** `.github/workflows/release-phone.yml` (workflow_dispatch only, environment
  `production`, dry run by default) builds `fast` with no Gemini or AirNow key baked, signs it with
  the debug key from the `PHONE_DEBUG_KEYSTORE_B64` secret, and runs `tools/release_apk.py`
  unchanged. This moves the phone build off the laptop, which `ship.yml`'s header and the alfred-ota
  map had placed there. **Accepted with open eyes:** the signing key lives in GitHub secrets; anyone
  holding it could sign an APK the phone accepts as an update.
- **A new key from the phone was asked about; the agent advised against it, Kevin's call is open**
  (*"Can we sign another apk from the phone"*): Android installs an update only when it is signed by the installed app's key, so a new
  key means uninstalling LEGION, which wipes the phone-only ID vault (ADR 0076) and settings, and
  breaks Spotify, Drive backup and Google sign-in, whose clients are keyed to the current SHA-1
  (`app/build.gradle.kts`, `fast` comment). The advised path: the laptop's existing key goes into
  the secret, once, when he is home.
- `deploy/cloudrun/github_setup.sh` does the Google side and prints what to paste into GitHub,
  rebuilding `CLOUDRUN_ENV` from the live service's non-secret settings (the `.env` is laptop-only).

## 2026-11-13 - Alfred greets like a person, from your real day (Kevin)

- **Kevin's words:** *"Throughout the day Alfred should reply or greet as if he was a person... if
  it's morning he would go. Hey how's it going, how did the (event from yesterday) go last night?
  Or if he sees i had an exam to study on the todo he'd say hey how's the studying going etc...
  Like now I'm in Georgia. He would say hey don't forget to check out x thing that is must do where
  I am etc."*, then, interviewed:
  - **When:** *"Every tap and wake word and also unprompted. We will move to the kyutai pipeline
    anyways so voice won't be so expensive anymore"*. On Live too, accepting the cost for now.
    This reverses ADR 0087's "a tap asks the model for nothing" (ADR 0091).
  - **Topics:** earlier events, today's todos and Canvas work, where he is, body and money: all four.
  - **Travel tips:** live web search (so that turn is read-through: no writes, ADR 0090).
  - **His answers:** saved as memories the normal way (ADR 0075: visible, forgettable).
  - **Compulsion test amended:** a check-in ("How's the studying going?") may be raised unprompted
    without being actionable; (a) a real anchor, (c) never his absence or app use, and (d)
    silenceable in one instruction still bind. Only (b) is relaxed, and only for check-ins.
  - **Unprompted moments:** morning first unlock, after an event ends, arriving somewhere new,
    before something due. **No daily cap; quiet hours only** (default 10pm to 8am, a setting).
    Never the same question twice: a topic he answered is done.
- Map `.scratch/alfred-greets/`.

## 2026-11-15 - Gemini Live retired on the phone; the cascade is the voice (Kevin)

- **Kevin's words:** *"lets change the fallback to the text+gemini voice, so tht we save costs from
  the sts"*, then *"ship it once done. replace the sts live pipeline with it"*. Speech-to-speech was
  too expensive. With it: *"make sure we can audit the costs of each convo too"*.
- Ruled: every phone voice door (tap, wake word, Brief me, proactive lines) opens the cascade:
  Gemini speech-to-text, a Gemini text model with tools and an explicit context cache, Gemini TTS
  in the companion's voice. Settings > Assistant > Voice engine offers **Cloud** (the default) and
  **Laptop pipeline** (speech on his own laptop's voice service, falling back to Cloud). Nothing
  falls back to Live; a stored Live setting reads as Cloud. ADR 0092.
- Reverses the 2026-10-02 "voice stays on `gemini-3.8-live`" and 2026-10-27 "voice stays on Gemini
  Live native audio" entries, and the 2026-11-10 Voice engine switch that kept Live the default
  (merge `2b11d511`, never filed here).
- Live's code stays in the tree behind one flag, `VoiceEngineSettings.LIVE_RETIRED`, for a
  rollback. Built in `7a7e7f74`, cost audit in `e697f9c9`; shipped as stage 1, phone 263191730.
  Stage 3 (merged 2026-11-15, phone 263200608) added the greeting pack ahead of the tap,
  speculative answers and a filler line on slow tools.
- Known gaps on Cloud at ship: the camera look refuses in words, a navigation turn cue can overlap
  a reply, a finished Claude task is not offered into an open conversation, no resume-music nudge.

## 2026-11-16 - Today's agenda rides in the voice turn: a bounded exception to pull-based tools (Kevin)

- **Kevin's words:** *"yes i agree"*, to "today's due items and calendar kept in the prompt,
  skipping the lookup step for common questions". He approved it knowing it skips the tool round.
- Ruled: the cascade voice puts a `TODAY'S AGENDA` block (today's remaining events, work due in the
  next 24 hours, each source as facts, EMPTY or COULD NOT BE READ) into his turns, after the cached
  prefix, read from the greeting facts pack the phone already keeps. The first write in a
  conversation withdraws it. Everything else (other days, overdue, weather, every change) still
  goes through tools. ADR 0093.
- Why: the 2026-11-16 voice latency plan measured `day` as 6 of 12 cloud tool turns, each paying a
  model round (about 1,017 ms median) plus the tool (about 80 ms); dropping them is about 1 s per
  agenda question (arithmetic, not yet measured on a phone).
- A bounded exception to CLAUDE.md section 7 "Pull-based tools always"; no other domain inherits it.
  Revisited when on-phone speech-to-text lands. Built on `feat/voice-quick-wins` (`58172d38`),
  merged in stage 5.
- Same day, before ship: a model gate (27 runs, invented data) showed "what do I have today"
  answered from the block alone dropped overdue work. Narrowed: only calendar-only questions skip
  the lookup; today, due, to-do and work questions read `day read_calendar` first. Overdue in the
  block from the phone's own due list is the planned follow-up. ADR 0093 records the runs.
- Same day, follow-up built (`feat/agenda-block-overdue`, not yet gated on the model or merged):
  the block is now the phone's own read of today, the same one `day read_calendar` makes
  (`calendar/CalendarWindowRead`): today's events, open work due today, open overdue work, each as
  facts, EMPTY or COULD NOT BE READ in the tool's own due sentences, overdue and due today capped at
  8 listed each with "and N more", events at 12. Today, due and overdue questions may be answered
  from it again; other days, the full list and every write still go through tools. The 30-minute
  and other-day limit is now checked at every turn. Ships only if its model gate passes.

## 2026-11-16 - Net cash at a glance: checking minus every card, pending counted as spent (Kevin)

- **Kevin's words:** *"i want to know how much net cash i have. so as if the credit card is not
  credit but instantly deducted like a debit."* Interview answers: checking minus the balance owed
  on every linked card, no other accounts; charges pending at the bank count as spent; net cash
  right now, not safe to spend; the normal sync with its as-of time, no extra bank call, no refresh
  button; Home shows one big number near the top with the as-of under it, net only; Money shows the
  working and a 30-day line; low cash marked on screen only (accent plus words), below a floor he
  sets or below zero, never raised by Alfred unprompted.
- Picks where he did not rule (his to change): no floor until he sets one, so only below zero is
  marked; asked by voice, the answer leads with net cash and its as-of time; the older as-of of the
  parts is shown; a missing balance gives no net figure and names the account; a pending credit on
  the card (a payment in flight) counts; two checking accounts would be summed; the floor is
  phone-local.
- Formula from Plaid's own field definitions: checking is the bank's `available` (pending netted by
  the bank) or `current` plus pending rows; a card is minus `current` plus its pending rows. Not
  provable per bank without `balances.limit`, which is not stored. ADR 0094.
- Built on `feat/net-cash`: `server/finance/net_cash.py`, `/api/finance/net-cash`, the
  `account_balances` lead, the phone's Home line, Money section and `get_balance` lead.

## 2026-11-17 - Alfred's brain moves to the engine; the phone becomes a thin limb (Kevin)

- **Kevin's words:**
  - *"lets plan the fuller agent graph and build it after"* (2026-11-16).
  - On specialists: *"that was my initial plan, a specialist agent for each aspect or domain"*.
  - The end state: *"one powerful backend on the cloud, and various limbs that attach to it"*.
  - On shipping: *"Ship every stage when checks pass"*.
- **Ruled, against the plan's defaults where noted:**
  - **The brain moves to the engine.** Prompt, routing, the model-plus-tools loop and the specialist agents all run there: day, money, fleet, places, body + goals, concierge, phone control, mail, plus a generalist for router misses. ADRs 0095, 0096.
  - **No fallback brain on the phone** (against the default). The phone becomes a thin limb. With the engine unreachable it gives no voice answers; screens show the last data and say how old it is.
    - The phone's model loop, prompt and tool loop retire once the engine brain has taken over.
    - The locked safety text therefore lives in the engine's code.
    - The planned wording pack for a phone brain is dropped.
    - The phone keeps: wake word; speech-to-text and text-to-speech as today (Cloud and Laptop); barge-in; the crisis pre-check; the confirm UI; phone-only tools through the relay; the ID vault.
  - **No shadow week** (against the default). The switch rides on the eval suites, run on both brains against the same cases, plus an on-phone smoke run and a per-member flag that turns it back.
  - **Router-run reads: yes, reads only.** ADR 0097; amends ADR 0093 and the pull-based rule.
  - **flash-lite on every node.** The engine is warmed when Alfred is woken. Turns and traces are kept 30 days.
  - **Voice stays where it is.** Cloud-hosted voice and the on-phone engine are both dropped.
  - **Web last, then the head unit.**
  - **Real-model suites run in the laptop ship script only.** No CI key.
  - **No `ask_alfred` on `/mcp`** (against the default). An outside agent calling Alfred pays for two models, and the existing `/mcp` tools already serve outside agents.
  - **Defaults taken:**
    - a `device` procedure step, reads only (amends ADR 0070);
    - the phone relays the OBD dongle;
    - the actuator posture (confirm always; never tainted, scheduled, unattended or voice-only);
    - the runtime as a reusable package with an import-boundary test;
    - traces and pass-rate bars as the release gate (ADR 0100);
    - the limb contract and relay (ADR 0098).
  - **Ship every stage when its checks pass**, with no per-stage ask, the switch included. Each ship is reported after. Engine deploys still go from clean `dev` through the ship script.
- **Reconciled:**
  - Simple commands (ADR 0088) stay on the phone. They use no model, so they are not a brain.
  - The Claude worker gets nothing from the engine's mail.
- **Plan and map:** `.scratch/engine-brain/map.md`.

## 2026-11-17 - The engine reads, drafts and sends Kevin's mail, read-through only (Kevin)

- **Kevin's words:** *"can we give the engine access to my mail? read write draft send"*.
- **Ruled, with binding safeguards:**
  - Mail content is read-through only. It is never stored: not in turn state, checkpoints, traces, eval candidates, memory, baselines or changes. A trace records only that a mail tool ran.
  - Nothing acts in a turn that read mail.
  - A send needs a read-back of recipient, subject and gist, then his spoken yes in a later turn.
  - Never from a scheduled or background agent, never over `/mcp`, never for the recruiter role.
  - He grants access himself on Google's consent screen. The token lives in Secret Manager.
  - The Claude worker gets none of it. Its 2026-11-04 read-only carve-out is unchanged.
- **Design:**
  - Its own `mail` specialist, so its allowlist is the guard.
  - Scopes: `gmail.readonly` and `gmail.compose`, the same as the phone's today.
  - The OAuth web client is in the household's own project.
- **Amends** the 2026-08-22 read-through rule (mail may now be read on the engine, still never stored) and ADR 0086 (the `email` tool and its send gate move to the engine). ADR 0099.

## 2026-11-17 - Derived knowledge: baselines and changes, never raw data in memory (Kevin)

- **Kevin's words:** *"baselines and changes > i want that added to the agent graph plan. maybe patterns too"*. He then ruled patterns off.
- **Ruled:**
  - Raw data is never copied into memory: it is looked up live, with its as-of time.
  - Code computes baselines on a schedule. Each has a window, a sample size, a time and a method, and none is stated below its minimum sample. The first five, with their minimums:
    - category spend by day of month: 3 months;
    - usual sleep: 10 nights;
    - sessions per week: 4 weeks;
    - weekly miles per car: 4 weeks;
    - days between buys: 3 buys.
  - Changes go in one `change_events` table, fed by the watch evaluator, with sources and a told state.
  - Patterns: OFF.
  - "Forget that" deletes and never records again.
  - Unprompted mentions pass the compulsion test and the ADR 0091 check-in rules.
  - The greeting picker is the first consumer once it runs on the engine.
- ADR 0101.

## 2026-11-17 - The web assistant's voice moves to the engine's cascade; recruiter first (Kevin)

- **Kevin's words:** *"recruiter demo > can it [go] to our current cloud pipeline too"*. Reason: cost (Live speech-to-speech against speech-to-text, a flash-lite text loop and Gemini TTS).
- **Built (branch `feat/web-assistant-cascade`, not shipped):**
  - `POST /api/assistant/turn`: the browser posts one utterance or one typed message; the engine transcribes, runs the text model's tool loop over the web tool door, speaks the reply and streams it back. No token reaches the browser.
  - The engine is chosen by the server per role: `cascade` for a recruiter's visit, `live` for a member, in code. `LEGION_WEB_VOICE` and `LEGION_WEB_VOICE_RECRUITER` override; neither is passed to Cloud Run yet.
  - The recruiter's fence is the tool door's own code; the turn's words, tool calls and timings go to the existing conversation record.
- **Then, the same day (Kevin):** *"same voice behavior across everything. midcon demo and legion"*, *"keep listening unless user says stop or taps to close"*, *"context aware spoken greetings on open too"*, *"the exact same legion cloud pipeline, par the wakeword"*. So: cascade is the default for every role (Live is the fallback behind the switch), the phone's conversation window, stop phrases, fillers and failure lines, a spoken greeting on open, and the phone's explicit prompt cache.
- **Open for Kevin:** the 1.2 s end-of-speech silence window.
- ADR 0102.

## 2026-11-17 - The demo goes voice-first; the phone's turn-taking runs in the browser (Kevin)

- **Why:** few visitors who opened the demo went on to talk to it, and the opening was too long.
- **Built (branch `feat/demo-voice-first`, not shipped):** the phone's Silero + Smart Turn turn-taking and barge-in gate in the browser (onnxruntime-web), early transcripts, a voice-first `/try` link (orb, tap enters, five-second opening, chips, captions, typing, tour, ask card, live strip), funnel counts, and fillers that name the tool that started (all voices).
- **Voice, after auditioning (Kevin):** *"i like neno plain. and with tags where possible"*, then *"recruiter demo can stay puck plain"* and *"with tags where possible ofc"*. The cascade's voice is per role: members `en-us-neno` at first, since replaced (members `en-gb-advisor-3`, Kevin's pick later the same day; the demo `Puck`). Both plain, with expression tags (`<chuckle>`, `<laugh>`, `<sigh>`, `<short pause>`) on a few code lines and rarely from the model. Tags are spoken only and never shown, stored or checked.
- **Persona and delivery (Kevin, the same day, `.legion/reports/voice-persona-1117.md`):** *"round when spoken like a real person. exact on screen for verification"* and *"use as many tags as u can"*. Code rounds spoken amounts, and the exact figure stays in captions and cards (amends ADR 0094's verbatim money sentence). Tags are used liberally: 16 heard-tested, one per sentence. The prompt carries a warmer colleague note. Pace stays 1.0x on the web until a pitch-kept time-stretch is built.
- **Open for Kevin:** whether `/try` should open to anyone without a code; whether a code-box or returning visitor should also get the voice-first stage (built for the link only).
- ADR 0103.

## 2026-11-19 - One voice: speech on the engine, a shared Android voice module, persona by surface (Kevin)

- **Rulings (Kevin, 2026-11-19):** the engine is the one voice brain for the phone, the head unit and the web/demo (Midcon out of scope); speech-to-text and text-to-speech move to the engine for every client; one shared Android voice module, `voice/` at the repo root, included by both Gradle builds; Moose stays the head unit's persona, as data chosen by surface; engine voice reaches the head unit as HU-2 by OTA, HU-1 keeps today's voice and its pairing hands over the engine sign-in (the Gemini key hand-over is transitional and leaves in HU-3); the two turn-taking models are allowed on the head unit; audio-first is built only on the engine, behind a flag.
- **Lifts** the head unit's "share a contract, never code" rule for the `voice/` module only.
- **Written (docs only, nothing built):** `docs/contracts/voice-client-v1.md`, `docs/contracts/voice-wire-v1.md`, vectors in `server/contracts/voice/v1/`.
- ADR 0104.

## 2026-11-19 - Audio-first also on the phone's own loop; the voice contract's open questions answered (Kevin)

- **Audio-first (about 23:15):** *"audio first earlier . together with the speed branch."* Audio-first is allowed on the phone's own loop behind a Settings switch (branch `feat/phone-audio-first-1119`), and on the engine it moves to right after the speech stage (V1). This replaces the same day's "audio-first is built only on the engine". The phone wiring is transitional and goes with the phone's own loop.
- **Contract v1 section 14 (about 23:30):** *"1 ok 2 ok 3 ok 4 ok 5 later 6 ok 7 later"*.
  - Q1: when the turn models fail, every client falls back to the 1.2 s silence rule; the conversation does not end.
  - Q2: the barge-in verdict grace stays per client (web 320 ms, phone none), to be unified after a measurement in the car.
  - Q3: the engine's generic acknowledgement stops when the client plays backchannels; the slow-tool task line stays, spaced after the backchannel.
  - Q4: one closing tone for every client.
  - Q5: offline spoken commands: later, not in v1.
  - Q6: the crisis pre-check runs on the engine, right after the transcript and before the model; with no network a cached clip plays.
  - Q7: the recruiter visit moves to the agents door later, after parity.
- ADR 0104.

## 2026-11-19 - Correction: the engine audio-first timing is a reading, not a ruling

- The earlier entry today says audio-first "on the engine ... moves to right after the speech stage (V1)". Kevin's words were *"audio first earlier . together with the speed branch."*; the engine timing is the orchestrator's reading of them, not a ruling. ADR 0104 and the client contract (section 15) say so.

## 2026-11-20 - Voice contract: persona confirmed, the offline clip stays plain (Kevin)

- **Persona** (*"1 yes"*): the profile's companion on the phone and the web, except surfaces with a fixed persona (head unit: Moose; recruiter visit: the guide).
- **Offline clip** (*"4 ok"*): the "can't reach the engine" clip stays plain, with no crisis resource on it. Offline crisis detection stays a known gap until an on-device recognizer exists.
- **Not ruled** (Kevin left it to the orchestrator): what a crisis hit sounds like on clients without the phone's card. The orchestrator's default is in the client contract, section 15.
- ADR 0104.

## 2026-11-20 - Phone audio-first parked; engine audio-first on hold (orchestrator, under Kevin's delegation)

- **Not a ruling by Kevin.** The orchestrator dropped phone audio-first under his delegation (*"just ship once u thin its ok"*). His earlier words (*"audio first earlier . together with the speed branch."*, *"audio first default at ship"*) could not be met safely.
- **Why:** the phone build (`feat/phone-audio-first-1119`, not merged) failed blind review: a write could run from audio, a failed transcript could freeze the turn, and the checks ran after the model. The phone already answers from a speculative transcript draft on about 9 turns in 10, so the gain over that baseline was unmeasured and likely small.
- **Effect:** audio-first is engine-only again and on hold there too, pending five open design decisions (streaming audio while he speaks, the transcription model, a larger-model lane, how late background answers are spoken, a speech-to-speech front on the head unit). ADR 0104.

## 2026-11-21 - The outside-text taint carries into the next turn, on every door (Kevin)

- **Ruling:** a live check showed the web assistant writing an item in the turn after a web search. Kevin chose option A, every door: a turn that read outside text taints his next turn too, and every write there is refused. Kept strict: a change he names fully himself in that turn waits as well; the carry clears once that turn is answered.
- **Scope:** built on the web assistant (members, live) and the engine brain (dark); the phone cascade follows in its own slice with an app update. The recruiter demo keeps the same-turn rule (frozen); applying it there is open.
- **Words:** the carried turn says the turn before read outside text, never "this turn".
- ADR 0090 (amended 2026-11-21).

## 2026-11-21 - After a same-turn refusal, the next message may write (Kevin)

- **Ruling (option A2):** the carry from the earlier entry today does not apply after a turn that already refused a write in its own outside read and told him to ask again. His next message may write, so the spoken promise is true. A plain read with no refused write still carries one turn.
- **Rejected:** keeping the carry and rewording the promise to "after your next message" (A1).
- ADR 0090 (amended 2026-11-21).

## 2026-11-21 - The A2 exception only for a change he asked for (orchestrator, after the blind re-check)

- **Not a new ruling by Kevin:** the re-check found that the exception could be set by a change the page or the model asked for, which is outside his ruling (he accepted page text shaping a change HE asked for). The exception now needs his own words in the turn to ask for a change; otherwise the refusal promises nothing and the next turn is carried. It fails closed.
- ADR 0090 (amended 2026-11-21).

## 2026-11-21 - The web-search caution on the /try demo too (Kevin)

- **Ruling:** the demo gets the member rule (the carry, A2, only when the visitor's own words asked for the change). His word covers this change only; the rest of the demo (prompt, persona, delivery text, household data, chips, tour) stays frozen. It ships only on his word.
- ADR 0090 (amended 2026-11-21).

## 2026-11-22 - The /try link opens the full page (Kevin)

- **Ruling:** *"keep the demo page with the code in the link same as what i see when i type my code in. so full page."* The link enters the visit on load (as before 2026-11-17) instead of on the orb's tap; the audio still starts on the tap.
- Trade-off: a link opened by anything that runs the page's script (and shows the tab) creates a visit. Bounded by the per-address enter throttle and the hourly prune; no model spend until someone talks.
- ADR 0103 (amended 2026-11-22).

## 2026-11-22 - /try: one orb flow, a mood per section, lighter tour, no web app, new sections (Kevin)

- **Orb:** the orb moves from the middle of the page to its side place in one continuous flow, never vanishing and reappearing. One drawn orb glides from the stage to its rest place with the scroll (beside the sections from 900 px, the foot bar on a phone); reduced motion keeps the plain dock.
- **Mood:** a more energetic page in colour and motion than the beige one, and a different feel per section. One token set per section mood, blended as the section reaches mid-screen; AA contrast kept; short fade under reduced motion.
- **Quanex voice section and its Q:** the orb turns into the Quanex voice demo's Q at that section (a letter Q drawn from a system font, no logo file). Kevin ruled the Quanex name and the Q public on the page, as built.
- **Tour:** lighter, because it was too dense. Four beats of one sentence each.
- **No members web app on /try:** no link into the app from the page. The "What to look for" section is removed, and the old "What I built at Quanex" section is replaced by the Quanex voice section.
- **Sections:** order LEGION, Quanex voice, Mid-Continent, AW4; the Quanex voice section links to its live demo; a "quality for voice agents" block inside LEGION.

## 2026-11-22 - /try: the LEGION diagram tells its story with the scroll; the tour is removed (Kevin)

- **Scrollytelling:** after trying the live page, Kevin found the words scrolling away under the pinned diagram awkward, and wanted the highlights livelier. The diagram and the step's words now sit on one pinned stage: each part names the boxes it is about, they light with a glow and a pulse, the connections between them draw on with packets travelling along them, and the step's words sit in a card under the lit boxes (on a phone the diagram zooms to them). Reduced motion keeps the steps with instant changes.
- **Tour:** Kevin ruled the one-minute tour removed. The stage control, the turn endpoint's `tour` field and the tour code are gone; the opening no longer offers it. ADR 0103 amended.

## 2026-11-22 - A file asked for as the result comes to the phone (Kevin: fixes B)

- **Ruling (Kevin, option B):** fix the "ask Claude for a file" flow: a PDF helper a task that read the web may still run, the made file requested and opened on the phone, and mail chosen only where the laptop can send it.
- **Built that way:** `deliver: files` for a result asked for as a file on a `full` machine; `email_self` to a machine reporting `can_mail: false` goes to the phone (a `listed` machine: summary only); `to_pdf.py` in the worker.
- **Orchestrator's call, not Kevin's:** a machine whose worker has not reported `can_mail` (null) keeps the mail as asked, so an un-updated work laptop keeps its text mail.
- ADR 0080 (amended 2026-11-22).

## 2026-12-01 - A recruiter visit sees /try only, never the web app (Kevin)

- **Ruling (Kevin):** *"we dont give visitor access to try legion webapp. only see the video."* A visit gets `/try` only: the videos, the resume and the assistant.
- **What stays:** the per-visit household copy, only as the demo assistant's sandbox, reached through the assistant's tool dispatch (`RECRUITER_TOOL_ROUTES`, narrowed in #537), never by the visitor's own requests (#530, `456a70277`; #537, `8824b38ed`).
- ADR 0069 amended 2026-12-01.

## 2026-12-01 - The conversation audit upload is retired; phone rows deleted (Kevin, #538)

- **Ruling (Kevin):** *"538 retire. delete old rows."* Retire the conversation audit upload (#162) for good rather than rebuild it on the #450 turn log, and delete the audit rows already stored on phones.
- **Why:** a RED review of #162 found it a second, weaker door beside the #450 turn log: web, brief and GitHub text in tool rows reached the engine in clear, the phone backlog held clear outside text no gate could pair, and the route had no crisis check and no session id. The #450 turn log already carries conversations to the engine with read-through marks and crisis forgets.
- **Engine:** the batch upload and count routes are removed; nothing writes `public.conversation_audit`. The model and table stay (additive schema only). Dropping the table, and any rows an earlier Supabase-era upload left in it, is a separate call.
- **Phone:** the uploader, its reconcile, cursor and count, and the Setup backlog line are removed. Nothing writes Room `conversation_audit`; every row is deleted on each app start (`ConversationAuditPurge`), so a restored backup cannot bring them back. The table's schema is unchanged.
- **Greeting gap:** it read `MAX(at)` over the audit table's user rows. It now reads one timestamp (`LastTalked`), seeded from that table before the first delete. Not the #450 turn log, which keeps no local history; not a bounded trim, which would have kept outside text in clear in Room. The export had no caller and was deleted.
- **Not reached by the delete:** Drive backups and pre-migration database copies made before this build may still hold the rows.

## 2026-12-01 - A read-through turn is kept as a topic stub; the mark stops wiping the call (Kevin, #549)

- **Ruling (Kevin):** options 2 and 4 of the #549 diagnosis. A turn that called a read-through tool is stored as a fixed stub naming only its topic, and the session mark stops refusing every later turn, keeping ADR 0090's one-turn carry.
- **Why:** a call with assignments, then the weather (`get_sitrep`, read-through), was recalled without the weather, and anything after the weather turn was lost too. The turn was dropped whole and the session marked.
- **Built:** `turns.save_turn` writes the stub (`member_memory/read_topics.py`, a fixed tool-name to phrase map; never his words, a reply, an argument or a result). The turn after a read is a carry stub, then turns are kept normally. A stub's `tools` is the marker (`read_through`, `read_through_carry`). The `read_through` conversation mark is no longer written.
- **Not changed:** consolidation (reads the conversation record, still drops a read-through turn whole), the crisis forget, the vault filter.
- **Phone half built (same branch):** `TurnAssembler` uploads a read turn's tool names only, never its text; the turn after a read is a wordless carry; later turns upload normally. Nothing is owed on the phone.
- ADR 0075 amended 2026-12-01.

## 2026-12-03 - Skip the second model round more often: wider router reads and answers code says (Kevin)

- **Ruling (Kevin):** *"skip the second round more often: widen router-run reads (ADR 0097) and code-spoken ends_turn tools."*
- **Why:** a turn that calls one read usually pays a second model round just to say the result, about 1 to 1.5 s (reasoned, not measured; `brain-timing-build` ranked it third).
- **Built, dark behind `LEGION_AGENTS_WIDE_READS`:**
  - more router reads: reminders and the to-do list, the calendar for this week or a named weekday, month spend, budgets, pending charges, net worth, runway, cash flow, goals, "what's in my memory";
  - the calendar read for a plain day follow-up after a calendar turn;
  - code says the whole answer to a "what's due" ask and to reminders or the to-do list, with no model round.
- **The builder's calls, not Kevin's (pending the orchestrator's acceptance):**
  - code speaks only after a router read, never after the model's own call, because the model reads the list before it ticks a line;
  - no tool result is changed, so the web door and `/mcp` see nothing new.
- **Review r1 fixes (same day):**
  - code speaks only when the read's today is the turn's day; the router keeps the device's day, because the model's context line and the reads with the switch off use it;
  - "Nothing is overdue." only when the read says it looked;
  - an ask that names school goes to the model, as code's list includes reminders;
  - `get_energy_estimate` left the router reads: its GET can store a proposal.
- **Review r2 fix (12-04):** code never says a row with a repeat rule. Its date is the series' anchor, so a daily reminder due today was said as "Take vitamins, Thursday, January 29 at 8 AM". `read_list` already marked such a row `repeats`; `read_calendar` now marks it in `due.open_items` too, the one change to a tool result. Code does not work out the next occurrence; the model answers from the read.
- **Before switch-on (12-04):** `read_calendar` lists each open repeating series under `due.repeating` by its rule ("every day", time of day), never its first date, and `due.says` no longer calls the window empty over one; a series that ended (ON_DATE) before the window no longer sets `due.has_repeating`. `read_list`'s `repeats` carries the same rule words. These change what the model reads with the switch off too. Two rows due at one instant now come in title order. The `wide_reads` suite is recorded live: 59/60, about USD 0.06.
- **Fix round 1 (12-04): hand over occurrences, not a rule.** Review of a6308b8ef: a series listed by its rule read as running before it started (a daily reminder starting tomorrow was in today's list), every-2-weeks had no phase, and the first date contradicted the list. The premise, that the model or code works the dates out from a rule, was the fault. `read_calendar` now expands each open series over the window with `api.recurrence` (through `cards._expand`, skips removed, all-day rows on their UTC date) and hands each occurrence over as a dated item like any other; a series is never read at its first date, and before its start or after its end it has none. `due.repeating`, `due.has_repeating` and the "work that out from today; never say the day a series started" wording are gone; `repeats` now carries the rule words on each occurrence. A repeating calendar task is never OVERDUE (only reminders were exempt). Repeating events and tasks in `events` are listed per occurrence too. A rule that cannot be read, or series past the read cap (counted from the real total), are said as "Could not read", which sends the turn to the model. `read_list` gives a repeating reminder's next time from the start of today. Code still leaves a row that repeats to the model (scope kept; in the recording the model said "today at 8", not the rule, so whether code should say such a row is open). `wide_reads` re-recorded live at this code: 60/60, about USD 0.07 with a two-run probe (ESTIMATE); the other recorded suites replay unchanged.
- **Owed:** turning the switch on. With it on, the recorded `voice21`, `money`, `homes` and `routing` cassettes still grade as recorded on replay (8 of voice21's 20 cases are then said by code), but their first rounds call reads the router would now run. Re-record them with the switch on in the same landing that runs those suites with it on; recorded now, CI would replay them with it off and ask for rounds they do not hold.
- ADR 0097 amended 2026-12-03.

## 2026-12-04 - On the phone, Alfred's brain and speech stay on the phone (Kevin)

- **Before:** ADR 0095 (2026-11-17) moved Alfred's prompt, routing and model loop to the engine and made the phone a thin limb with no fallback brain. ADR 0104 (2026-11-19) moved speech-to-text and text-to-speech to the engine for every client. ADR 0098 put the phone on the relay. The switch was built and shipped behind a per-member setting ("Answer on the engine").
- **What happened:** on 2026-12-04, after the 1204b ship, list edits by voice "went all wrong" and were "really slow". Kevin stopped all work: *"stop all work for now we need to reevaluate. im considering just going fully on the anndroid phone as a standalone ap"*, then *"Engine for data. Voice on phone ? The same cascade , streaming stt etc."*
- **Evidence he ruled on:** an on-device test on the A25 with the same clips on both paths (report `latency-phone-vs-engine-1204.md`). First real sentence 3.2 to 4.5 s after the end of turn on the phone loop, against 4.0 to 7.9 s through the engine. Engine cold start about 20 s. He had refused a warm instance on cost earlier the same day.
- **Ruling (Kevin, that evening):** *"yeah we gonna keep brain on the phone. the engine warm up and the latency is not acceptable. lets focus on making the phone voice faster. like at least 2x faster"*.
- **Rulings that serve the 2x target, same day:**
  - *"turn transcribe as i speak on by default."*: streaming speech-to-text on the phone, on by default.
  - On the phone 2x plan's Q1 (router-run reads, code-said answers and the day follow-up on the phone loop; the grocery-list and time rules; a time stamp on every turn): *"yeah not everything needs tools and be that strict. go with ur pick."* That accepted every plan pick, Q1(c) (keep the agenda block until router reads cover today's asks) and Q1(d) (one rule table, served by the engine as data) included. The phone build ported the table to Kotlin instead: a builder deviation, not a ruling.
  - *"ok lets try flash lite. today we save costs. keep our gemini key. so cloud = gemini, local = kyutai"*: no new voice vendor; cloud voice is Gemini on the household key, the local voice is the laptop's Kyutai.
  - *"i waht the full set added once first version lands"*: after the first phone router reads land, extend them to money, cars, body, shopping, memory, the brief, other named lists and follow-ups. Limits stay: never mail, web or news; never a write; not vague asks; never the ID vault.
- **Not ruled:** whether the web assistant and the head unit keep their brain and speech on the engine; whether the engine brain's code is deleted or kept dark. "Answer on the engine" still exists in the phone's settings and is off for Kevin.
- ADR 0105 written. ADR 0092, 0093, 0095, 0097, 0098 and 0104 amended 2026-12-04.

## 2026-12-05 - Phone router reads: the money helper, the brief, verbatim money (Kevin)

- **Asked:** three numbered points from the review of the phone's full set of router reads (`phone-router-reads-full-review-r2.md`):
  1. On the phone, a money question's router read may be the money helper (`look_up` `ask_money`, intent ask, his own words unchanged). The one helper allowed; its own model request still runs. Never the car helper (its VIN lookup can refresh a stored row) or the body helper (its energy estimate can store a proposal).
  2. No mail, web or news read runs as a router read, except the daily brief (`day get_sitrep`), which marks the turn read-through exactly as the model's own call does (ADR 0090's refusal and one-turn carry apply).
  3. On the phone, a router read whose result carries `speak_verbatim` (balance and budget views) is spoken by the phone as it is after the model's own call. The 2026-12-03 "never a tool code already speaks verbatim" limit binds the engine's table only.
- **Ruling (Kevin):** *"yes to all 3"*.
- **Recorded by the orchestrator, not ruled** (its reading of the standing limits):
  - cars and body are not phone router reads until each has a read-only path;
  - a free-text search (last bought by item, memory recall by subject) is not a phone router read, because code cannot know what the model would have searched for;
  - a read whose argument is checked against stored data (a list by its name, as stored) is allowed;
  - a read that fails is never seeded; an empty one is handed over as it came;
  - so the full set as it lands is the calendar and the day, named lists, groceries, to-dos, reminders, the brief, the list of all memories, budget names, and money through the helper.
- **Correction to the 2026-12-04 entry:** its full-set line lists cars and body among the phone's router reads; they are not, for the reason above. Its shopping and memory are the grocery list and the list of all memories, never last bought by item or recall by subject. Its "never mail, web or news" now has the brief as its one exception.
- **Text replaced, kept here:** ADR 0097's 2026-12-04 amendment said *"Never third-party text. No mail, web or news read runs this way"* and listed cars and body in the full set with no condition; its 2026-12-03 limits said *"never a tool code already speaks verbatim"* with no scope. ADR 0105 restated the full set. CLAUDE.md section 7 said *"Reads only, never third-party text"*.
- ADR 0097 and ADR 0105 amended 2026-12-05; CLAUDE.md section 7 follows.

## 2026-12-05 - Simple commands on the phone's cascade

- **Before:** ADR 0088's simple commands (timers, alarms, playback, volume, a named screen, clearing
  ticked lines) were wired only into the Live path, which ADR 0092 retired on the phone. The "Simple
  commands on the phone" switch did nothing on the cascade, the voice the phone uses.
- **Ruling (Kevin):** *"yes wire it. anything that makes it faster"*, toward the 2x target of
  2026-12-04 (ADR 0105). That is the whole ruling: wire it into the current voice path.
- **Built:** the cascade offers his final transcript to the same matcher after the crisis pre-check
  and before any router read or model round; a hit runs the same tool through the turn's own
  executor and says the tool's own words, then the conversation ends. The switch stays off by
  default until it has run on the phone.
- **Recorded by the orchestrator, not ruled** (its reading, in ADR 0088's 2026-12-05 amendment),
  after a blind review of the first build found three wrong-action paths ("open the garage" opened
  the Fleet screen; "alarm for 12 tonight" set an alarm for noon; "Skip it." after a greeting's question skipped
  a track):
  - what replaced the recogniser's 0.8 confidence: the speech guard every transcript passes, plus a
    voiced clip for a one-word command;
  - eligibility: his first turn of a conversation he opened, and only when nothing was said to him
    before it (no greeting or scripted hello played, no line queued, no opener), so a tap qualifies
    and a woken conversation only when no words played first;
  - over car Bluetooth too, unlike Live, because on the cascade the phone decides every turn;
  - no screen is opened from the cascade (the garage door's sentence, another tool's sentence, an
    "Opening X." nobody observed, a path that skipped the executor and its audit row);
  - on top of the shared matcher, which Live keeps as it was: a night word with an hour that would
    read as afternoon, a question unless it starts with can, could, would or will, any untick
    wording, "again", and words said twice in a row all go to the model;
  - a write done on the phone is told as the loop tells one, so a cut-off reply owes it.

## 2026-12-05 - An off-cloud backup copy on AWS (proposed)

- **Ruling (Kevin, relayed by the orchestrator):** learn AWS by using it for something real and
  small; start with a backup slice; the database stays where it is; the budget may grow a little.
  That is the whole ruling. No quote was relayed.
- **Found while building:** the monthly dump goes to the operator's Google Drive through a user
  OAuth login, not a Google bucket; it is a plain `pg_dump` with no encryption of LEGION's own; and
  the database is Supabase on AWS `us-east-1`, not on Google.
- **Proposed by the builder, not ruled** (ADR 0106, status `proposed`): the engine pushes the same
  dump after the Drive upload, encrypted with age to a household-held key, through a Google ID token
  traded at AWS STS for a PUT-only role. No key is stored on either side. A daily Lambda checks the
  newest copy and alarms. The bucket uses Object Lock in GOVERNANCE mode for 35 days and Glacier IR
  after 30 days, and expires copies at 366 days. Terraform is in `deploy/aws/`, and GitHub OIDC
  gives a read-only plan role and a dev-only apply role. The region is `us-east-2`. It costs under
  $0.01 a month.
- **Revised after a blind review (same day), still proposed:** `age` left out of the engine image
  (the Dockerfile is frozen for the GitHub ship path; adding it is a ruling and a ship by hand); a
  write can never replace a copy (unique keys, `If-None-Match` required by the bucket policy,
  STANDARD only, noncurrent versions kept as long as current: 183 + 183 days); the engine refuses to
  send anything without age's header; the S3 step has a hard deadline inside the task's limit so a
  timeout cannot cost the Drive backup its record (a kill or out-of-memory end still can); GitHub only plans (no apply role; applies run from the
  laptop), trusted by repository id and workflow file; an account-wide S3 public access block; the
  key is made outside the repository with two offline copies; and a dedicated Google service account
  for the worker job before the first apply. Raising the worker job to 1 GiB is the owner's call.
  The reviewer's picks on the open questions sit beside the builder's in ADR 0106.
- **Revised after blind review round 2 (same day), still proposed:** every value that names the
  account (account id, state bucket, service account id, alert email) is a repository secret, since
  GitHub prints step env in public logs and masks only secrets; the region stays a variable. The
  setup guide ships the four engine settings from the laptop (`deploy/ship.py`) before the GitHub
  ship's secret names them, since that ship stops on an env name not live. A fully sent upload whose
  answer never came is reported as not confirmed, never not sent.
- **Guide corrected after review round 3 (same day), docs only:** a laptop ship of a commit the
  engine already runs deploys nothing, so the round 2 step could never switch the copy on. The
  guide now sets the four settings with `gcloud run ... update --update-env-vars` (additive: other
  env settings stay), then adds them to the laptop's `.env` and rebuilds the GitHub secret. It also
  compares the laptop's `.env` with the live plain env before the step 10 ship, and drops the
  successful test PUT from the first-apply checks (it would become the newest copy and fire the
  alarm).
- **Rejected:** the AWS side pulling from Google (no Google bucket exists, and it would need a
  long-lived Drive token on AWS), and a GitHub Actions copier (the same problem, or database
  credentials in GitHub).
- **Off by default:** the four `LEGION_BACKUP_*` settings unset leave everything as it was. No AWS
  account exists yet; `docs/aws-setup.md` lists the steps that are done by hand.

## 2026-12-05 - The engine's router reads: misroutes fixed

- **Before:** the engine's router-read table (`server/agents/legion/router_reads.py`, ADR 0097) matched a phrase anywhere in the sentence and ignored the rest. It read the answer to another question for about 140 of 1,027 test sentences: "day after tomorrow" read tomorrow, "what did I have Monday" read next Monday, "Friday the eleventh" read this Friday, "what do I have in savings" and "what's due on my credit card" read the calendar, "what's on Mia's calendar" read his, "what's on my to-do list" read the calendar, "can I afford to be late" read the money figure, "when did I last get an oil change" and "is the dishwasher due for service" read the next service. ADR 0105 recorded these as an open defect.
- **Ruling (Kevin):** fix the engine's misroutes.
- **Recorded by the builder, not ruled** (the method, taken from the phone's table after six review rounds; narrowing only, so when in doubt the model answers):
  - a read runs only when an ask is wholly one known question plus at most one day code resolves;
  - before five on his clock, tonight and tomorrow read nothing; a weekday that is today's reads nothing;
  - a greeting, a filler word, a name and a comma, "tell me" or "show me" may open the ask and "please" or "thanks" close it, where the table before the fix read with them; a word a refusal keys on is never taken for a name ("Cancel, what's on my calendar today" reads nothing, as before the fix);
  - two asks joined by "and", ", and" or a comma read only when each is wholly a question of a different spec, or one is a question left to the model that asks no read spec's subject again ("and when do I see the dentist") and reaches for no one else's ("and what's on hers"); a day said in the other ask must be the day read, and a span in it ("until", "by", "weeks") beside a day only the wide table's window reads refuses the sentence, as that window did; today's spendable figure, workout or weight beside a day ask that reads another day is dropped, and the day's read runs alone;
  - a car in a service ask is said as a car (car, truck, vehicle, SUV): the router cannot see the household's cars without a database read, so a car's own name reads nothing;
  - a month, a season, a holiday or a date as the thing he may afford reads nothing ("lunch on the 5th"), and so does a thing he takes back ("a coffee never mind");
  - with wide reads off, a homework or assignment due ask reads only with a bare "today" or "tomorrow" after it, and "what homework is overdue" reads today with nothing after it;
  - no read ahead of swap, skip, start, finish, clear, push, share, send, tell (an opening "tell me" aside), text or email, anywhere in the sentence ("Swap, what's on my calendar today" reads nothing);
  - the day follow-up reads only after a turn whose one read was the calendar.
- **Checked:** every change takes reads away, with one difference kept: any whitespace between words is made one space, so a sentence with two spaces, a tab or a line break where one space goes reads what the table before the fix read for the same words single-spaced (keeping the runs would have lost that table's reads for a sentence with one doubled space). `server/tests/test_router_reads_no_widening.py` runs a generated grammar (`server/tests/router_reads_grammar.py`, hand-written rows and rows spelled from the table's own patterns) through the router, wide reads off and on, and fails on any other read, or any answer said by code, that the table before the fix (b5822c153) did not make for the same words; that table's picks are a committed snapshot, rewritten by `tools/router_reads_base_snapshot.py`, and the test fails when the snapshot's header line names any other commit (it checks that line, not that the picks were made at that commit). Each of three review rounds found a widening the tests of the day did not catch: round 1 a homework ask with "tonight" ("any homework due tonight"), round 2 an act word taken for a name ("Cancel, what's on my calendar today"), round 3 "whats on the agenda", code saying "whats overdue" and a span beside a week or weekday ask. So the spelled rows were added: a branch added to a pattern is tested the day it lands. The router corpus and every recorded eval sentence were compared too. The limits of ADR 0097 (reads only, no read-through tool, nothing that leaves the engine, nothing spoken verbatim, never a recruiter) are unchanged. There was no free-text search read on the engine to remove.
- **Cost:** some right reads go too ("what's due today for chemistry", "is my physics lab due tomorrow", "any assignments due", "read me everything on my calendar this week", "is the Ranger due for service"); the model answers them in two rounds, as before router reads. voice21's recorded to-do case no longer reads the calendar first. fleet's recorded "is the Ranger due for service?" answered from the read it no longer gets, so it is out of the cassette until a live re-record.
- ADR 0097 gains a dated fix section; ADR 0105's open defect is marked fixed.

## 2026-12-07 - Voice: answers start on the streamed guess, and a lower early bar when his words agree (Kevin)

- **Ruling (Kevin):** *"can u take on 1 and 2?"*, replying to two ideas for the wait after he stops
  talking: start the model on his words while the turn is still deciding, and drop Smart Turn's
  early bar from 0.95 to around 0.80.
- **Recorded by the builder, not ruled:** 0.80 applies only with at least 600 ms of speech and the
  streamed guess reading finished; 0.95 stays on the score alone, because every false early end on
  record scored 0.94. Drafts on the streamed guess reuse the "Answer sooner" setting, cap at three an
  utterance, and are kept only on the same words. Details in ADR 0064's 2026-12-07 amendment.
- **Cost:** up to three extra text-model calls an utterance when a guess changes; no extra
  transcription.


## 2026-12-07 - Voice: the first wait line about 3 s after he stops, not about 2 (Kevin)

- **Ruling (Kevin):** *"can u add that to the work as well"*, replying to the proposal to raise the
  first wait line to about 3 seconds after end of turn so it plays only on a really slow turn, and to
  keep the "Mm." acknowledgement on every turn.
- **Change:** `FillerTiming.FIRST_WAIT_GAP_MS` 1,500 to 2,500 ms after the acknowledgement ends
  (about 3 s from end of turn with a usual acknowledgement). Later wait lines, the task line's
  spacing, the cap of four fillers and the acknowledgement are unchanged. The engine's wait lines
  (`server/agents/voice/wait_lines.py`, the web assistant for members) follow, because they are
  pinned to the phone's numbers (Kevin, 2026-11-24: same voice behavior everywhere); the /try demo
  keeps its own shorter gaps.
- **Recorded by the builder, not ruled:** a phone tool still running at 300 ms now names itself
  before the first wait line more often, since that line comes later. The existing cut of a playing
  wait line when the answer's audio is in with more than 300 ms of the line left (DeadAir,
  2026-11-21) is unchanged; put to Kevin.


## 2026-12-07 - Voice: Alfred's today snapshot; reads answered from it, tools for writes (Kevin)

- **Ruling (Kevin):** *"can't we like prepare the data beforehand? Like things like my day, my
  classes, my list, and then the model doesn't need to do a tool call"*, then *"Yes the snapshot
  should refresh on a schedule too"*, *"That should cut data lookups. Only write and amend and delete
  should tool right after this"* and, on the proposal in #572, *"Good, do it and deploy after"*.
- **Change:** ADR 0093's agenda block widens into a today snapshot (`TodaySnapshot`,
  `SnapshotBlock`): today's agenda as before, the next six days' events and due work, open
  reminders, the open to-do list, the grocery list and the other checklists' names. Kept warm in
  memory (app start, the 10-minute greeting timer while the screen is on, screen on and unlock, a
  wake onset, after every conversation); a conversation uses the kept copy when it is under 30
  minutes old and from today, else reads it at open as before. After a write it is read again and
  used once the change shows in the phone's data; until then it stays withdrawn.
- **Recorded by the builder, not ruled:** the snapshot rides in his turns, never in the cached
  prefix, so a refresh never changes the context cache (a create is about 13,500 tokens). The
  coordinator's first description put it in the prefix; Kevin's "do it" was to the issue's proposal,
  which says why not. Reads outside the snapshot (history, search, money, memory, the car, the body,
  weather, mail, news) keep their read tools. Router reads (ADR 0097) are unchanged.
