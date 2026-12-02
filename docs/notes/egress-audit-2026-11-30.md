---
title: "Supabase egress audit and engine-only migration inventory (2026-11-30)"
tags: [docs, notes, supabase, egress]
---

# Supabase egress audit and engine-only migration inventory

Written 2026-11-30 from the code on `origin/dev`, with no production access. Every byte figure is an
estimate unless it says measured, and measured ones come from the earlier production report
`supabase-egress-1123` (Cloud Run request logs and catalog reads of 2026-11-23, not repeated here).
The invoice figures are as given: Supabase restricted requests after 5.73 GB of 5.5 GB this cycle,
and the November 2026 cycle before the first cuts ran to 12.39 GB. They are not reconciled here.

**Ruling that frames this:** LEGION must fit the Supabase free tier. The phone talks only to the
engine (Cloud Run Django). The database stays on Supabase, as the engine's database only (the
2026-11-28 ruling, ADR 0044's note, still holds). This is not a plan to retire Supabase.

Tags: `measured` (production, 2026-11-23), `traced` (read in code), `estimated` (arithmetic from
traced shapes, not measured), `unknown`.

## Part 1. Where egress comes from

Supabase counts bytes leaving the database (pooler and API alike). Only reads count; writes are
ingress. Wire size matters: Django (psycopg3) and `pg_dump` both use text format, so bytea leaves
hex-encoded at about 2x its raw size (`reasoned`, corroborated twice in the 11-23 report).

### Engine to database (almost all of it)

| # | Source | How it reads | Est. bytes per day | Est. GB per month | Tag | Cheapest fix |
|---|---|---|---|---|---|---|
| 1 | Nightly `pg_dump` (`ingest/backup.py`, crontab `0 3 * * *`) | Whole schemas django, public, private every night through the pooler, uncompressed COPY stream. `device_logs` rows are back in after the revert of the exclusion (054fe247b) | 120 to 150 MB | 3.6 to 4.5 | measured 11-23 (120 MB a night, DB 94 MB, 54.6 MB of it bytea), growth traced (about 3 to 5 MB a day) | Weekly full plus a small nightly dump; shorten raw logcat retention to 7 days; fix the foreign keys into `device_logs` that blocked the exclusion. Target under 0.8 |
| 2 | Claude worker control plane (heartbeat and claim, about 9,500 requests a day) | Row reads per request | 40 MB | about 1.2 | request count measured, bytes estimated | Poll every 60 s instead of 22 s, or long-poll |
| 3 | `GET /api/ledger/transactions/` | Full list, no `since`, 228 KB a call, about 117 calls a day (`api/ledger.py` comment says clients fetch the whole list) | 27 MB | about 0.8 | measured | Add `since` and a limit, or an ETag, and move callers |
| 4 | Memory recall (`member_memory/service.recall`) | Scans up to 1000 memories, then loads the 768-float `real[]` vector (about 8 to 9 KB as text) for every scanned row when the query embeds | 17 MB at 100 memories, 170 MB at 1000, at 20 recalls a day | 0.5 now, up to about 5 at 1000 memories | estimated, new since the 11-23 report | Fetch vectors for the top candidates only, cache by newest `updated_at`, or pgvector so the database returns the top few |
| 5 | `push_dispatch` (`*/5`, 8,640 runs a month) | Loads every reminder-bearing event for each subscribed member each run | 7 to 55 MB | 0.2 to 1.7 | estimated, never measured (the 11-23 report did not open it) | `.only()` the needed fields, skip members with no reminder events, and measure with row counters |
| 6 | Small scheduled jobs (about 620 runs a day: heartbeat, canvas_poll, evaluate_watches, morning_brief, consolidate_memories, claude_files_prune, prune_ticked_items, prune_demo_visitors, plaid_sync, others) | Household, member and marker reads per run, a fresh container each time | 6 to 30 MB | 0.2 to 0.9 | estimated | Largely fine; trim only what the egress meter shows |
| 7 | `consolidate_memories` hourly | `pending()` selects `body_gz` for up to 50 device logs a household (`member_memory/consolidate.py`, not deferred) | under 17 MB | up to 0.5 | measured row size (10.4 KB average), volume estimated | `.defer("body_gz")`, read the blob per row |
| 8 | Voice turns (about 60 a day) | Turn store, history, tool reads; checkpoints are writes. `HEAD /api/agents/warm` returns 204 without a database read (`agents/views.py`) | 6 to 12 MB | 0.2 to 0.4 | estimated | None needed; recall (row 4) is the only heavy read in a turn |
| 9 | Phone `/api/changes` poll (`EnginePoll`, 60 s, foreground only) | Cursor-based, small | about 2 MB | about 0.05 | measured | None. A push stream is for feel, not egress |
| 10 | Duplicate-batch check in `devicelogs/views.py` | Fetches the full row including `body_gz` on a retried upload | spiky | small | traced | `.only(...)` |
| 11 | Books: daily wifi worker download, Claude task files, device log reads in admin | bytea served through Django, about 2x raw on the wire | small at the current library size | under 0.3 | estimated | Keep `content` out of list queries (books already does); size grows with the library |

Already fixed in code on `dev` (traced): the recruiter-page row read (`demo/models.py` `_page_rows`
defers the files) and the demo media move to a bucket (egress cut 4). Whether the live revision
carries them is not checked here. The deck poller that sent 3.1 GB in November is stopped and
outside this repo.

**Nightly backup, answered directly:** yes. It dumps the whole database through the pooler every
night. About 120 MB on the wire a night when measured, 36 MB on disk after client-side compression,
and it grows with `device_logs`. It is the largest steady source.

**Cloud Run warm-up:** the instance is `min-instances 0`, so cold starts exist, but a cold start
reads nothing large (Django boot, one connection). The phone's `HEAD /warm` does no database read.
Not a source.

### Phone to Supabase (direct), traced

- All nine aspects default to `Transport.DJANGO` once the phone has an engine address and token
  (`EngineTransport.DJANGO_BY_DEFAULT`). Every Realtime binder except one checks that and stays
  off, and the reconcile uploaders check it too.
- **One live hole:** `LastAspectsRealtime` has no guard. It opens four `postgres_changes` channels
  (goals, grocery_staples, item_lists, list_items) on every foreground, and each change triggers a
  direct PostgREST pull, if a Supabase URL and anon key are still saved on the device. Three of
  those tables are retired. Rows are tiny, so the bytes are small; the point is the open
  connection and the dependency. Device state is not readable from code (unknown).
- **Storage:** receipt photos go to a Supabase Storage bucket through `SupabasePhotoBackend`
  (called from `PantryController`). Uploads are ingress. Reads happen only when a photo is opened.
- **Auth:** `SupabaseAuth` still gates a few Supabase-only paths and the Setup screen.
- **Fallback:** a phone with no usable engine falls back to Supabase for every aspect. That is the
  clone-and-run behaviour the last ticket changes.
- Head unit: no Supabase client; it uses the engine config only.

### Totals (estimated)

- Steady state today, with the 11-23 cuts landed and no further fix: about 7 to 10 GB a month
  against a 5.5 GB cap (row 1 alone is most of the cap).
- After rows 1 to 5 are fixed: about 1.5 to 3 GB a month, with memory recall bounded.
- The invoice's 5.73 GB for this cycle is the real figure; this model is a ceiling-style estimate
  and has not been calibrated against it.

**Free tier is reachable.** What it takes: the backup change (largest), the ledger `since`, the
recall change, the worker poll, then the monthly meter so the next regression is seen at 70 percent
instead of at the cap. Two other free-tier caps are in play: database size 500 MB (about 94 MB on
11-23, growing about 3 MB a day, so it needs the log retention cut and #75 `obd_samples` rollup
inside a year), and Storage 1 GB.

## Part 2. Migration inventory: files using the Supabase Android client

37 files under `app/src/main/java/com/kevin/legion/backend/` import `io.github.jan.supabase`
(none outside `backend/`; `ui/KeyScreen.kt` uses `SupabaseConfig` and `SupabaseAuth` without the
library import). Does an engine endpoint already exist? "Django backend" means a
`backend/engine/Django*Backend.kt` class already speaks to it.

| Aspect | Files | Reads | Writes | Realtime | Auth / Storage | Engine endpoint | Missing on the engine |
|---|---|---|---|---|---|---|---|
| Events and checklists | EventsBackend, EventsOutbox, EventsRealtime, SupabaseEventsBackend (events via PostgREST) | cursor pulls | outbox upserts | `postgres_changes` on `events` | session | Yes: `/api/events`, `/api/checklists`, `/api/changes` (DjangoEventsBackend, DjangoChecklistsBackend). Verified on the A25 | Push (ticket 05) |
| Places | PlacesReconcile, SupabasePlacesBackend | pulls | uploads | none | session | Yes: `/api/places` (pull path run only) | None |
| Voice notes | VoiceNotesBackend, SupabaseVoiceNotesBackend | pulls | uploads | none | session | Yes (pull path run only) | None |
| Body | BodyBackend, BodyRealtime, SupabaseBodyBackend | pulls | outbox | `postgres_changes` | session | Yes: `/api/body/*` incl. goals; verified on the A25 | Push |
| Memory and audit | MemoryBackend, MemoryRealtime, SupabaseMemoryBackend, SupabaseConversationAuditBackend | pulls | outbox, audit upload | `postgres_changes` | session | Yes (audit moved to the engine in #162; the audit upload is retired, #538, 2026-12-01) | None |
| Ledger and config | LedgerBackend, LedgerConfigBackend, LedgerConfigRealtime, LedgerTransactionsRealtime, SupabaseLedgerBackend, SupabaseLedgerConfigBackend | full list pull | config upserts, statements mirror | two channels | session | Yes: `/api/ledger/*`; never run on hardware against Django | `since` on transactions (ticket 02); push |
| Pantry | PantryBackend, SupabasePantryBackend, PantryReceiptsRealtime, PantryReconcile | pulls | receipt commit via RPC | `postgres_changes` | session | Yes: `/api/pantry/*`, `POST /api/ingest/receipt`; never run on hardware | Push |
| Receipt photos | PantryPhotoBackend, SupabasePhotoBackend | none | upload to Storage bucket `receipt-photos` | none | Storage | **No**: only a `photo_object_path` column | Photo upload and signed read route, storage choice |
| Fleet and OBD | FleetBackend, FleetRealtime, SupabaseFleetBackend (about 1,400 lines), ObdSampleReconcile | pulls, paged obd samples | many tables, batch obd upload | `postgres_changes` | session | Yes: `/api/fleet/*` (eleven tables in the feed), `/api/fleet/obd_samples/` paged by vehicle; never run on hardware | Push |
| Goals (LastAspects) | LastAspectsBackend, SupabaseLastAspectsBackend, LastAspectsRealtime | pull | outbox | four channels, unguarded | session | Yes: `/api/body/goals/`, HomesSync write-through | None |
| Shared | SupabaseClientProvider, SupabaseAuth, SupabaseSession | n/a | n/a | n/a | Auth session and client wiring | n/a | None |

**What is missing on the engine, in short:** (1) the receipt photo route; (2) a live-update push
(`GET /api/changes/stream`, SSE). Design: Cloud Run is `min-instances 0` and jobs run in a separate
container, so the push must read a per-household change counter from the database rather than
listen to process memory, and the pooler has no LISTEN/NOTIFY in transaction mode. The 60 s poll
already works and costs about 0.05 GB a month, so the push does not block removing supabase-kt;
(3) `since` on ledger transactions; (4) hardware runs for ledger, pantry and fleet against Django,
which have never happened.

## Sources

- Earlier production audit: `supabase-egress-1123` (agent report, 2026-11-23, measured figures).
- Code read: `server/ingest/backup.py`, `deploy/crontab`, `server/member_memory/service.py`,
  `server/push/dispatch.py`, `server/api/changes.py`, `app/src/main/java/com/kevin/legion/backend/`,
  `EngineTransport` (the per-aspect switch, since deleted in #516).
- Not checked: the live Supabase dashboard, the live revision, whether a Supabase URL and key are
  saved on Kevin's phone, the current database size.
