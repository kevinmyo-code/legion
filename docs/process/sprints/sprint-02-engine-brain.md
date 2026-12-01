---
title: "Sprint 2: Engine brain"
tags: [docs, process, sprint]
---

# Sprint 2: Engine brain

**Goal:** Alfred answers from the engine brain for Kevin, behind a per-member flag.

**Dates:** 2026-11-29 to 2026-12-13 (two weeks).

**Label:** `sprint:2-engine-brain`. Process: [[sprint-process]]. Map: `.scratch/engine-brain/`
(ADRs 0095 to 0101).

Kevin chose this focus on 2026-11-29 (*"can we focus on engine brain switch instead"*). The switch
is too big for one sprint, so it is split: this sprint gets Alfred answering from the engine for
Kevin alone, and Sprint 4 moves the rest over and retires the phone brain.

## Overlap with Sprint 1

[[sprint-01-memory|Sprint 1]] runs to 2026-12-12 and stays open. Its code is merged; what is left
is the engine deploy (#493) and the acceptance run on the phone (#315), both waiting on Kevin. This
sprint's goal also needs an engine deploy, so the two share that step: the same deploy that ships
the memory work can carry this sprint's engine changes if they land first. Nothing in Sprint 1 is
changed by starting this one.

## Tickets

Where each one stands at the start, read from the code on `dev` on 2026-11-29 (the GitHub labels
still say `status:not-built` on all four, which is stale).

| # | Ticket | Already done | Left |
|---|---|---|---|
| #10 | engine-brain 01: measure the engine hop, Gemini from the engine, SSE through Cloud Run, Postgres, cold start, warm at wake | The tools: `manage.py voice_probe` (Postgres and Gemini first token from the engine), `tools/agents_hop_probe.py` (hop, SSE and cold start from a real network), the `warm` route on the engine, the phone's `turn_post_ms` / `first_event_ms` log lines | Run them and write the report (p50 and p90 for each number). The phone does not send the warm call when Alfred is woken yet. Running the probes costs a few cents of Gemini and needs a Cloud Run job execution |
| #152 | engine-brain 03: engine homes for Room-only data | `server/homes/` (advisor advice, pending transactions, proactive raises, REST doors for goals), the agent tools, the `homes` eval suite, the phone's `HomesSync.kt` backfill and write-through, the service-record push | The count gate: backfill counts equal the phone's Room counts, read from the `homes_backfill` device-log lines after install. User-aspect records were split to #190 and then cut by Kevin on 2026-11-24 |
| #158 | engine-brain 02: runtime and evals, dark | `server/agents/` runtime, graph, guards, traces, read twins, the generalist spec and the `agent_eval` runner with its suites | `voice21` at its bar on the engine (3 runs per case) is unconfirmed, and no release workflow runs the live suites or refuses a deploy on a bar miss (ADR 0100 says the ship step must) |
| #204 | engine-brain 04: the switch | The turn route (SSE), `tool_result`, `cancel`, `warm`, the `Limb` table and manifest, the relay on the engine, the phone's engine-brain client (`EngineBrain.kt`) and relay executor, debt (a) (`pending_relay` blanked at 30 days) | The flag: today it is a developer switch over adb with no Settings row, and the engine's `brain_choice` is stored per device, not per member (debt g). Debts (b) to (f) to check and close. The both-brains parity run on every suite, the 10-turn smoke on the phone, the flip back, and the locked-phone check. Turning it on needs `LEGION_AGENTS_TURN=on` in an engine deploy and a phone publish, both on Kevin's word |

## Done means

Kevin's phone, with the flag on for him, answers a turn from the engine, and he can flip it back
from Settings. That needs an engine deploy and a phone publish, and both wait for Kevin as always
(see [[blast-radius]]). Merged is not shipped.

## Next: Sprint 3b

Sprint 3 is [[sprint-03-engine-only]]: part 3a fits the Supabase free tier, and part 3b (priority one, Kevin 2026-11-30) carries these:

- #182 engine-brain 06: specialists, the code router and router-run reads.
- #206 engine-brain 05: mail on the engine, with the safeguards.
- #175 engine-brain 14: the head unit as a thin limb.
- #212 engine-brain 07: retire the phone brain.

## Left out on purpose

- #190 engine-brain 15 (user-aspect records): Kevin cut the user tracker 2026-11-24.
- #195 engine-brain 13 (web on the engine): Kevin ruled the web goes last.
- #199, #201, #192, #189, #207 (engine-brain 08 to 12): stages after the switch.

## Review

Written at the end of the sprint: what shipped, what carried over and why, the next goal.
