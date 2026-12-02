---
title: "Sprint 3: Engine only"
tags: [docs, process, sprint]
---

# Sprint 3: Engine only

**Goal:** The phone talks only to the engine, and LEGION fits Supabase's free tier.

Part 3b adds engine brain phase 2 under the same label (see below).

**Dates:** starts 2026-12-14, after [[sprint-02-engine-brain|Sprint 2]] ends on 2026-12-13. Kevin can
pull it forward. On 2026-11-30 Kevin ruled that engine brain phase 2 is priority one and merges into
this sprint, so it runs longer than two weeks and is split in order:

| Part | Window | What |
|---|---|---|
| **3a** | 2026-12-14 to 2026-12-28 | The phone talks only to the engine, and the free-tier fixes (backup, job and read patterns, demo media check) |
| **3b** | 2026-12-29 to about 2027-01-18 (provisional, set when 3a closes) | Engine brain phase 2 (priority one) |

3a goes first because the free tier is a hard stop: the engine stops serving when the cap is hit,
and 3b's new traffic (turns, mail, specialists) would add egress. The audit gives no reason to
reverse that order.

**Label:** `sprint:3-engine-only`. Process: [[sprint-process]]. Audit and inventory:
`docs/notes/egress-audit-2026-11-30.md`.

Kevin set the constraint on 2026-11-30: no paid Supabase plan, build to fit the free tier. Supabase
stopped serving requests this cycle after 5.73 GB of egress against a 5.5 GB cap. The phone goes
through the engine (Cloud Run Django) only, and Django keeps its database on Supabase.

**This is not retiring Supabase.** The 2026-11-28 ruling (see the note in
[[0044-django-is-the-engine]]) stands: Supabase is the engine's database. Only the phone's direct
client, and the egress, go.

## Tickets, part 3a

Sizes: S is under half a day, M is one to two days, L is three or more. Engine-side tickets are
listed first because they remove most of the egress.

| # | Ticket | Size | Tier | Depends on |
|---|---|---|---|---|
| #502 | 01 Cheap backup: weekly full dump, small nightly dump | M | RED | none |
| #503 | 02 Trim the engine reads that cost egress (ledger `since`, consolidate defer, push_dispatch, worker poll) | M | YELLOW, RED if the worker is touched | none |
| #504 | 03 Recall reads vectors for only the rows it needs | S | YELLOW | none |
| #505 | 04 Monthly egress check that warns at 70 and 90 percent | M | YELLOW | none |
| #506 | 05 Engine live-update push (SSE) to replace the 60 s poll | L | RED | none (does not block 15) |
| #507 | 06 Phone: goals off Supabase | S | YELLOW | none |
| #508 | 07 Phone: events and checklists off Supabase | M | YELLOW | none |
| #509 | 08 Phone: places off Supabase | S | YELLOW | none |
| #510 | 09 Phone: voice notes off Supabase | S | YELLOW | none |
| #511 | 10 Phone: body off Supabase | M | YELLOW | none |
| #512 | 11 Phone: memory and conversation audit off Supabase (audit upload since retired, #538) | S | YELLOW | none |
| #513 | 12 Phone: ledger off Supabase | M | YELLOW | 02 (ledger `since`) |
| #514 | 13 Phone: pantry and receipt photos off Supabase | L | RED (new engine photo route) | none |
| #515 | 14 Phone: fleet and OBD samples off Supabase | L | YELLOW | A25 run first |
| #516 | 15 Drop supabase-kt from the build | M | YELLOW | 06 to 14 |

Total: 15 tickets: S x 5, M x 7, L x 3. Order: 01 and 03 first (largest egress), then 02 and 04, then the phone slices in
parallel, then 15. 05 can run alongside and must not hold up 15.

## Tickets, part 3b: engine brain phase 2 (priority one)

All carry `sprint:3-engine-only` and `priority:p1`; cards are on Sprint. Source tickets are in
`.scratch/engine-brain/issues/`. Sizes are not set here; the engine-brain map owns them.

| # | Ticket | Overlap with 3a, and who wins |
|---|---|---|
| #182 | 06 Specialists, code router and router-run reads | none |
| #206 | 05 Mail on the engine, with the safeguards | none; read-through rule applies |
| #199 | 08 Engine-native write twins; the relay shrinks to device tools | none; engine-side writes, not phone sync |
| #201 | 09 Derived knowledge: five baselines, change log, greeting picker | none |
| #192 | 10 Procedures: router-direct starts and the device step | none |
| #189 | 11 Telemetry: the phone relays the OBD stream to the engine | **Overlaps #515** (fleet and OBD samples), see below |
| #207 | 12 First scheduled agent: the evening due sweep | adds a job; count its reads in the egress meter (#505) |
| #195 | 13 Web assistant onto the engine's turn endpoint | none |
| #175 | 14 Head unit as a thin limb | head unit is also a caller of ledger transactions (#503 adds `since`); #503 wins, #175 uses it |
| #212 | 07 Retire the phone brain: the phone becomes a thin limb | none on sync, but it deletes phone code; it runs after 3a so the two do not collide in the same files |

### Dedupe: #189 against #515

- **#515 wins on removing the Supabase code.** It deletes `SupabaseFleetBackend`, `ObdSampleReconcile`
  and the Supabase branch of `ObdSamplePull`, and moves the existing sample upload and pull onto the
  engine's `/api/fleet/obd_samples/` route (already routed, paged by vehicle). That must land in 3a
  or #516 (drop supabase-kt) cannot.
- **#189 wins on the stream design.** The live relay of the OBD stream (what is sent, how often,
  buffering when the engine is down) is its own work and builds on #515's engine path in 3b.
  #515 must not invent a relay; #189 must not re-touch Supabase code.

### Other overlaps checked

- #212 and #199 shrink the phone's brain and relay; the phone-migration slices (#507 to #515) only
  touch sync backends. Different files, but both edit `EngineBackends` and Setup copy: land 3a first.
- Egress: 3b adds engine turns, mail reads and a nightly sweep. The meter (#505) must exist before
  3b ships, or the free tier is flying blind again.
- Demo media: the move of recruiter media out of Postgres is already in code on `dev` (egress cut 4);
  confirm it is live as part of the #502/#503 deploy, no separate ticket.

## Done means

- The phone makes no request to Supabase: a test fails the build on any `io.github.jan.supabase`
  import, and the dependency is gone from the Gradle files.
- A month's egress estimate, from the engine's own meter, is under 70 percent of the free cap, and
  the meter warns Kevin before the cap in words.
- A phone with no engine address syncs nothing and says so in words (a change from the old silent
  fallback to Supabase; stated in Setup copy and the README).

Engine deploys (01, 02, 03, 04, 05, 13) and the phone publish need Kevin's word as always (see
[[blast-radius]]). Merged is not shipped. Ledger, pantry and fleet have never run against Django on
hardware; their tickets own that run.

## Where Sprint 2's "next" list went

[[sprint-02-engine-brain|Sprint 2]] named a Sprint 3 of #182, #206, #175 and #212. Those, and six
more engine-brain tickets, are now part 3b above (Kevin, 2026-11-30: priority one). Free-tier work
comes first inside the sprint (3a), so 3b does not run ahead of the egress meter.

## Risks

- The weekly backup and the device log retention cut change restore behaviour. The restore drill
  must pass on the new shape before the old one is dropped.
- 3b is large: ten tickets after fifteen. If 3a slips, 3b's end date moves; nothing in 3b is allowed to start before #505 (the meter) is deployed.
- Database size cap is 500 MB on the free plan (about 94 MB on 2026-11-23, growing about 3 MB a
  day). Storing receipt photos in Postgres would push on it; ticket 13 prefers a bucket.
- Egress figures in the audit are estimates. The meter (04) replaces them with a number.

## Review

Written at the end of the sprint: what shipped, what carried over and why, the next goal.
