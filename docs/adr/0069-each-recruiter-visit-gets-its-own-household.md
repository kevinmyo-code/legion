---
status: amended
decided: 2026-11-02
decided-by: Kevin
source: "[[decisions#2026-11-02 - Each recruiter visit gets its own household; gated rows deletable only there (Kevin)]]"
tags: [adr]
amended: 2026-12-01
---

# 69. Each recruiter visit gets its own household, and only there may a gated row be deleted

## Standing

**Every recruiter visit has its own throwaway copy of the demo household**, flagged
`Household.is_demo_visit`, and the visitor is its only member. The recruiter uses the normal web
app and assistant on that copy, writes included. **The database lets a gated money row be deleted
only when its household carries that flag**, so a visit can be deleted whole when it ends. This
amends [[0068-recruiter-role-narrows-only]] ("no writes by any credential") and narrows the scope of
the gated-row immutability [[0042-business-rules-live-in-postgres]] keeps in SQL; it does not change
what a gated row means anywhere else.

**AMENDED 2026-12-01 (Kevin): the visitor never uses the web app.** A visit reaches `/try` only;
the household copy below survives as the demo assistant's sandbox. See the amendment at the end.

## Context

Kevin, 2026-11-02: *"everything i can do on the phone save the phone only functions i should be able
to do on the web legion page and by extension the recruiter on the demo mode"*, then option C: each
visitor gets a private copy. A shared read-only demo household cannot show writes, and writes in a
shared household would leak between visitors. A per-visit copy has to be cleaned up, and the
`forbid_mutation` triggers refuse to delete a verified statement, transaction, receipt or line item
anywhere (post a reversal instead), so without an exemption no visit could ever be removed. Kevin
approved the exemption the same day: *"ok"*.

## Decision

- **One household per visit.** `POST /api/demo/enter` creates `Demo visit <id>`, sets
  `is_demo_visit = true`, seeds it through the same gate and serializers as the shared demo household
  (`household.demo_seed.seed_household`), and makes the visitor its only member, role `recruiter`,
  all in one transaction. The shared "Demo" household is no longer joined by anyone.
- **The flag is set by that door and nothing else.** `editable=False`, named by no serializer, no
  admin form, no view. Kevin's household can never carry it.
- **The exemption is by household, checked last, DELETE only.** `public.gated_row_guard()`
  (statements, receipts, receipt line items) and `public.ledger_transactions_guard()` keep every
  existing rule (UPDATE refused everywhere; DELETE only for `UNRECONCILED`, and for the ledger
  ADR 0057's `BANK_API` and supersede cases) and add one last case: DELETE is allowed when the row's
  household has `is_demo_visit`. Shipped by `household/migrations/0008`, SQL in
  `household/demo_visit_sql.py`, nothing in `private`.
- **Prune deletes the visit whole, and nothing else.** `manage.py prune_demo_visitors` deletes every
  tenant-table row of an expired visit's household in foreign-key order, then the visitor, then the
  household, and refuses any household without the flag.
- **The recruiter fence moves, and still only narrows.** Routes: `household/recruiter_routes.py`
  names every guarded view as allowed, read-only or denied with a reason (outside accounts, devices,
  body, memory, settings, `/mcp` denied); a view in none of them is refused. Tools: the member web
  surface less `list_tables`, record tools narrowed to ledger, fleet, pantry, places and voice notes
  (body out, Kevin's ruling 3; voice notes in, ruling 4). A recruiter writes only inside a
  demo-visit household (`write_refusal`), and only through its browser session: the visitor token
  stays `read`.

## Consequences

- A bug that set the flag on a real household would make its gated rows deletable. The flag has one
  writer, the trigger reads it live, and `delete_visit_household` refuses an unflagged household, so
  that bug needs two independent mistakes. `tests/test_demo_visit.py` pins each fence.
- Seeding a visit runs the whole demo seed inside the request (measured about 0.2 s on a local
  Postgres with fsync off; Cloud Run will be slower).
- A recruiter made before this (a member of the shared household) is treated as an ended visit
  everywhere.

## Amendment, 2026-11-22: a visit's household may be seeded ahead of time

The engine ruling made for the slow door (demo-enter-slow): seeding inline took about 16 s on Cloud
Run, so visit households are now usually seeded before anyone asks and claimed at the door
(`demo/spares.py`). The invariants above are unchanged; four sentences above now read as follows.

- **"`POST /api/demo/enter` creates `Demo visit <id>` ... all in one transaction."** The door
  usually claims a spare, seeded ahead of time for today by the running build, inside the visit's
  transaction; the visitor's membership, token and `DemoVisit` are still made in that one
  transaction, and a failure puts the spare back. With no spare ready it seeds inline, as before.
- **"The flag is set by that door and nothing else."** It is set by one function,
  `demo.spares.make_visit_household`, called by the door's inline fallback and by the hourly
  refill. Still never by a serializer, admin form or view, and never on a household with a member
  who is not a recruiter visitor.
- **"Prune deletes the visit whole, and nothing else."** `prune_demo_visitors` also deletes, whole
  and through the same refusing cleanup, every spare that may no longer be handed out (another day,
  another build, too old, or the door closed), and tops the pool up to `LEGION_DEMO_SPARE_POOL`.
- **"Seeding a visit runs the whole demo seed inside the request."** Only when no spare is ready.
  The refill runs only in the hourly job, never in the request process.

## Amendment, 2026-12-01: the visitor sees /try only, never the web app

Kevin, 2026-12-01: *"we dont give visitor access to try legion webapp. only see the video."* A
recruiter visit gets `/try` only: the videos, the resume and the assistant. The per-visit household
copy stays, but only as the demo assistant's sandbox, reached through the assistant's tool dispatch
(`RECRUITER_TOOL_ROUTES`, narrowed in #537), never by the visitor's own requests (#530, `456a70277`;
#537, `8824b38ed`). The invariants above (flag, deletion exemption, prune) are unchanged; these
sentences now read as follows.

- **"The recruiter uses the normal web app and assistant on that copy, writes included."** The
  visitor uses the assistant on `/try`. The web app is not offered, and the visitor's own requests
  do not read or write the copy; only the assistant's tools do.
- **"The recruiter fence moves, and still only narrows. Routes: ..."** The route fence no longer
  serves a visitor a member-app page. What the assistant may touch is the named tool list
  (`RECRUITER_TOOL_ROUTES`), default deny.
