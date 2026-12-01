---
title: "Sprint 3: Engine only"
tags: [docs, process, sprint]
---

# Sprint 3: Engine only

**Goal:** The phone talks only to the engine, and LEGION fits Supabase's free tier.

**Dates:** 2026-12-14 to 2026-12-28 (two weeks, starting after [[sprint-02-engine-brain|Sprint 2]]
ends on 2026-12-13). Kevin can pull it forward.

**Label:** `sprint:3-engine-only`. Process: [[sprint-process]]. Audit and inventory:
`docs/notes/egress-audit-2026-11-30.md`.

Kevin set the constraint on 2026-11-30: no paid Supabase plan, build to fit the free tier. Supabase
stopped serving requests this cycle after 5.73 GB of egress against a 5.5 GB cap. The phone goes
through the engine (Cloud Run Django) only, and Django keeps its database on Supabase.

**This is not retiring Supabase.** The 2026-11-28 ruling (see the note in
[[0044-django-is-the-engine]]) stands: Supabase is the engine's database. Only the phone's direct
client, and the egress, go.

## Tickets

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
| #512 | 11 Phone: memory and conversation audit off Supabase | S | YELLOW | none |
| #513 | 12 Phone: ledger off Supabase | M | YELLOW | 02 (ledger `since`) |
| #514 | 13 Phone: pantry and receipt photos off Supabase | L | RED (new engine photo route) | none |
| #515 | 14 Phone: fleet and OBD samples off Supabase | L | YELLOW | A25 run first |
| #516 | 15 Drop supabase-kt from the build | M | YELLOW | 06 to 14 |

Total: 15 tickets: S x 5, M x 7, L x 3. Order: 01 and 03 first (largest egress), then 02 and 04, then the phone slices in
parallel, then 15. 05 can run alongside and must not hold up 15.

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

[[sprint-02-engine-brain|Sprint 2]] named a different Sprint 3 (#182 specialists and router, #206
mail on the engine, #175 head unit as a thin limb, #212 retire the phone brain). That list moves to
Sprint 4. Free-tier survival came first; those tickets do not serve this goal, so they wait.

## Risks

- The weekly backup and the device log retention cut change restore behaviour. The restore drill
  must pass on the new shape before the old one is dropped.
- Database size cap is 500 MB on the free plan (about 94 MB on 2026-11-23, growing about 3 MB a
  day). Storing receipt photos in Postgres would push on it; ticket 13 prefers a bucket.
- Egress figures in the audit are estimates. The meter (04) replaces them with a number.

## Review

Written at the end of the sprint: what shipped, what carried over and why, the next goal.
