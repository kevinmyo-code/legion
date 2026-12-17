"""The one list of tenanted tables, and the helpers that scope a query to a
household.

ADR 0045 ("Households are tenants"): every data row belongs to exactly one
household, every user belongs to exactly one household, and a member sees
everything in their household and nothing outside it. That is one column,
`household_id uuid NOT NULL`, on every data table - and one list naming
those tables, because three copies of a forty-name list is three chances to
miss one. The migration that adds the column, `api/registry.py`'s coverage
check, and `tests/test_tenancy.py` all read `TENANT_TABLES` from here.

`tests/test_tenancy.py` closes the loop the other way as well: it reads
`information_schema.columns` on the test database and asserts the set of
`public` tables carrying a `household_id` column is EXACTLY this list. A
table added to the schema and forgotten here fails there, and a name typed
here that no table carries fails there too.
"""
from __future__ import annotations

import os
import uuid

# Every `public` table that carries `household_id`, in aspect order - the same
# grouping `api/registry.py` uses, so the two read down in the same order.
#
# A hundred and twenty-two names (count it with len(); this line was stale six times before).
# One more `public` table, `household_members`, is
# DELIBERATELY ABSENT and its absence is the one thing in this file that is a
# judgement rather than an inventory:
#
#   `public.household_members` is the Supabase-Auth-era membership roster
#   (`legacy/models/household.py`), keyed on `auth.users(id)` in a schema
#   Django does not own. It is superseded by `household_householdmember`,
#   which ticket 02 gives its own `household_id`, and it is read by no view,
#   no serializer and no permission class in this server - only by the
#   `LEGION_PG_URL`-gated round-trip suite. Putting a tenancy column on the
#   roster that tenancy replaces would be adding a scope to a table with no
#   reader; leaving it out means it never appears in a scoped query, because
#   there is no scoped query over it to appear in.
#
#   **What that leaves for ticket 02b (RLS):** every other `public` table gets
#   a policy keyed on `household_id`. This one cannot, so 02b must decide
#   between a deny-all policy and leaving it unprotected, and must decide it
#   in words rather than by skipping the table because the loop over
#   TENANT_TABLES did not reach it. Named here so it cannot be missed.
TENANT_TABLES: tuple[str, ...] = (
    # dates
    "events",
    "event_skips",
    # Kevin, 2026-10-09: one member's "I want to go" on a suggestion. Born
    # tenanted; its household must equal its event's, by composite FK
    # (`api/suggestion_pins.py`), and it has its event's visibility.
    "suggestion_pins",
    # checklists (Django-managed, `public` schema - see checklists/models.py)
    "checklists",
    "checklist_items",
    "checklist_ticks",
    # places
    "places",
    # notes
    "voice_notes",
    "item_lists",
    "list_items",
    # body
    "bodyweight_logs",
    "sleep_logs",
    "sleep_targets",
    "workout_plans",
    "workout_plan_items",
    "workout_set_logs",
    "goals",
    # fat-loss map (tickets 03 to 07): Django-managed and born tenanted like `member_memories`
    # (`body_coach/models.py`). A profile is private to its member (`OWNER_PATHS`); the waist log,
    # saved meals and energy proposals are shared in the household (map ruling 6).
    "body_profiles",
    "waist_logs",
    "saved_meals",
    "energy_proposals",
    # workouts (2026-11-06): the deterministic programme, its sessions and their sets
    # (`body_coach/programme.py`). Shared in the household like every body table (ruling 6).
    "training_programmes",
    "workout_sessions",
    "workout_sets",
    # body coach 2 (2026-11-06): a proposed programme change, shared like the programme.
    "programme_proposals",
    # body coach 2: the versioned plan, private to its member like the profile.
    "body_plans",
    # memory
    "memories",
    "memory_audit",
    "companion_memories",
    "conversation_audit",
    # ledger
    "categories",
    "category_rules",
    "budget_targets",
    "statements",
    "ledger_transactions",
    # backend-etl ticket 14 option 2: a category laid over a gated row. Born
    # tenanted; its household must equal its transaction's, by composite FK
    # (`ingest/category_overrides.py`).
    "ledger_transaction_categories",
    # Kevin, 2026-10-07: a merchant name shown in place of a gated row's bank
    # text, display only. Born tenanted like the overrides above
    # (`ingest/merchant_aliases.py`), and like them not Django-managed.
    "merchant_aliases",
    # pantry
    "grocery_staples",
    "meal_logs",
    "meal_targets",
    "receipts",
    "receipt_line_items",
    # ingest
    "ingested_files",
    # Django-managed, `public` schema, like checklists (see ingest/models.py).
    # backend-etl ticket 01: one row per run of one scheduled pipeline.
    "ingest_runs",
    # backend-etl ticket 02: the session vault. Ciphertext only; the key is
    # LEGION_VAULT_KEY in the environment, never in the database.
    "source_credentials",
    # ADR 0057: the household's bank connection (Plaid Item). The access token
    # is sealed by the same vault; born tenanted like `ingest_runs`.
    "plaid_items",
    # engine-mcp ticket 10 (ticket 08's audit ruling): one row per `/mcp`
    # call, Django-managed, born tenanted like `ingest_runs`.
    "mcp_calls",
    # web-revamp ticket 15: Web Push, Django-managed and born tenanted like
    # `ingest_runs` (`push/models.py`).
    "push_subscriptions",
    "push_preferences",
    "push_sent",
    # purchase-log ticket 06: the household bought log, Django-managed and born
    # tenanted like `push_*` (`purchases/models.py`). Carries ADR 0052 privacy.
    "purchases",
    # web-assistant ticket 07: each member's companion and the web assistant's
    # audit trail, Django-managed and born tenanted like `mcp_calls`
    # (`assistant/models.py`).
    "assistant_companions",
    "assistant_calls",
    # #475: an open web conversation's transient context (`assistant.context`).
    "assistant_turn_context",
    # Kevin, 2026-10-15: a device's uploaded log batches, Django-managed and
    # born tenanted like `push_*` (`devicelogs/models.py`).
    "device_logs",
    # retro-games ticket 05 (ADR 0060): a Tetris race while it lives, deleted
    # ten minutes after it closes. Born tenanted like `device_logs`
    # (`games/models.py`).
    "game_matches",
    # ai-upgrade ticket 02: the daily brief, one row per member per build,
    # Django-managed and born tenanted like `mcp_calls` (`brief/models.py`).
    "briefs",
    # books ticket 08: where each member is in a book, and their bookmarks,
    # keyed by the file's SHA-256 and per member. Django-managed and born
    # tenanted like `briefs` (`books/models.py`).
    "book_positions",
    "book_bookmarks",
    # alfred-builds ticket 06: the household's legal book library, with the files.
    # Django-managed and born tenanted like `book_positions` (`books/models.py`).
    "book_library",
    # procedures ticket 11 (ADR 0070): procedure definitions and their
    # versions. A built-in has NO household (visible to all, `procedures.models
    # .visible_to`), like a recruiter visit's `device_logs` row; a hand-made or
    # distilled one is one household's.
    "procedures",
    "procedure_versions",
    # procedures ticket 13 (ruling 06): run traces. Always one household's,
    # a built-in's run included; a visit's go with the visit household.
    "procedure_runs",
    "procedure_steps",
    # claude-session ticket 03 (ADR 0067): Alfred's tasks for Claude Code on
    # Kevin's laptops, their files, the machines and their interactive
    # sessions. Django-managed and born tenanted like `device_logs`
    # (`claude_session/models.py`).
    "claude_machines",
    "claude_tasks",
    "claude_task_files",
    "claude_code_sessions",
    # household-finance map (ADR 0073): the household's accounts, their dated
    # balances, the people money moves between, the income plan and the limits
    # Kevin set. Django-managed and born tenanted like `device_logs`
    # (`finance/models.py`). Every member sees all of them (no private finance
    # rows). `fx_rates` has no household and is not here.
    "finance_members",
    "finance_accounts",
    "finance_balance_snapshots",
    "finance_income_plans",
    "finance_policies",
    # memory-and-vault map (ADR 0075): memory v2, each memory private to the member it is about
    # unless shared (`OWNER_PATHS`), and the consolidation job's ledger. Django-managed and born
    # tenanted like `finance_*` (`member_memory/models.py`).
    "member_memories",
    "memory_consolidations",
    # memory-review ticket 05: the daily review's runs and changes, private to the member like
    # the memories they judge (`OWNER_PATHS`).
    "memory_reviews",
    "memory_review_changes",
    # issue #450: each finished conversation turn, saved as it ends, private to the member who
    # spoke it (`OWNER_PATHS`; `member_memory/models.py`).
    "member_conversation_turns",
    # issue #451: a few sentences on each finished conversation, private to the member like its
    # turns (`OWNER_PATHS`; `member_memory/models.py`).
    "member_conversation_summaries",
    # issue #450 review: a conversation forgotten or that read third-party text, so no later turn
    # of it is kept; private to the member like its turns (`OWNER_PATHS`).
    "member_conversation_marks",
    # #559: per member, the time a forget has reached, so a late upload cannot re-learn it
    # (private to the member, `OWNER_PATHS`; `member_memory/models.py`).
    "member_forget_cutoffs",
    # memory-and-vault map (ADR 0076): the ID vault and its reveal audit, always private to one
    # member (`id_vault/models.py`).
    "vault_items",
    "vault_reveals",
    # watches map (ADR 0083): standing watches and their firings, always private to the member
    # who set them (`OWNER_PATHS`; `watches/models.py`).
    "watches",
    "watch_firings",
    # Architecture review 2026-11-10, item 15: model-call and Live-mint accounting, per member
    # where known (`llm/models.py`). Born tenanted; read only by the member cap (`llm/cap.py`).
    "llm_usage",
    # open-loops map (ADR 0085): proposed to-dos, the ledger of records read for them, and the
    # member's switch, always private to the member (`OWNER_PATHS`; `open_loops/models.py`).
    "open_loops",
    "open_loop_runs",
    "open_loop_settings",
    # Kevin, 2026-11-12: each Canvas course's totals as Canvas stated them, always private to the
    # member whose Canvas login was read (`OWNER_PATHS`; `grades/models.py`).
    "canvas_course_grades",
    # alfred-greets ticket 01 (ADR 0091): the topics Alfred raised and the member answered or
    # silenced, always private to the member (`OWNER_PATHS`; `greeting/models.py`).
    "greeting_topics",
    # engine-brain ticket 02 (ADR 0100): the agent turn's conversations, turns, checkpoints, model
    # calls and tool calls, always private to the member (`OWNER_PATHS`; `agents/models.py`).
    "agents_conversation",
    "agents_turn",
    "agents_checkpoint",
    "agents_model_call",
    "agents_tool_call",
    # engine-brain ticket 04 (ADR 0098): one row per device attached as a limb, private to the
    # member whose device token it is (`OWNER_PATHS`; `agents/models.py`).
    "agents_limb",
    # engine-brain ticket 04 (debt (g)): which brain answers one member's turns, private to that
    # member (`OWNER_PATHS`; `agents/models.py`).
    "agents_member_brain",
    # Sprint 3b T4 (ADR 0099): which Google service a member granted the engine, no token in it;
    # always private to the member (`OWNER_PATHS`; `agents/models.py`).
    "agents_google_grant",
    # Late-answer path (design 2026-11-20): his background tasks and the lines Alfred owes him,
    # always private to the member (`OWNER_PATHS`; `agents/models.py`).
    "agents_late_task",
    "agents_owed_line",
    # engine-brain ticket 03 (ADR 0095): homes for what lived only on the phone. Advice and raises
    # are always private to their member (`OWNER_PATHS`); a pending transaction is shared like
    # every ledger row (`homes/models.py`).
    "advisor_advice",
    "pending_transactions",
    "proactive_raises",
    # T3b: a head unit's own engine sign-in, private to the member who paired it (`OWNER_PATHS`;
    # `headunit_signin/models.py`). Only a hash of each token is stored.
    "headunit_credentials",
    # The factory board's latest snapshot and its laptop writer's hash, private to the member
    # (`OWNER_PATHS`; `board/models.py`). Backlog ideas said to Alfred, private the same way.
    "board_snapshots",
    "board_ideas",
    # Control room (C2, C3): his answers, votes, the laptop's action records and his tap log.
    "board_answers",
    "board_votes",
    "board_actions",
    "board_action_taps",
    # fleet
    "vehicles",
    "vehicle_specs",
    "drives",
    "drive_reassignments",
    "code_events",
    "code_clear_events",
    "obd_samples",
    "oil_analyses",
    "service_history",
    "maintenance_schedules",
    "chassis_quirks",
    "build_entries",
)

# The tables Django itself owns the DDL for (`managed = True`). They are in
# `public` alongside the legacy forty.
#
# The three `checklists` tables predate tenancy, so the migration's SQL loop
# added their column exactly like the rest - one code path, one set of
# behaviours to reason about - and they need EXTRA a state-only migration
# (`checklists/migrations/0002_household.py`) telling Django's model state
# about a column the SQL already created; without it `makemigrations` would
# propose adding it a second time.
#
# `ingest_runs` (backend-etl ticket 01, `ingest/models.py`) is born tenanted:
# its `household` is an ordinary ForeignKey in its own first migration, so the
# SQL loop finds the column already there and has nothing to do. So is
# `source_credentials` (ticket 02, same file, same pattern).
DJANGO_MANAGED_TENANT_TABLES: frozenset[str] = frozenset(
    {
        "checklists",
        "checklist_items",
        "checklist_ticks",
        "ingest_runs",
        "source_credentials",
        "plaid_items",
        "mcp_calls",
        "push_subscriptions",
        "push_preferences",
        "push_sent",
        "purchases",
        "assistant_companions",
        "assistant_calls",
        "assistant_turn_context",
        "device_logs",
        "game_matches",
        "briefs",
        "book_positions",
        "book_bookmarks",
        "book_library",
        "procedures",
        "procedure_versions",
        "procedure_runs",
        "procedure_steps",
        "claude_machines",
        "claude_tasks",
        "claude_task_files",
        "claude_code_sessions",
        "finance_members",
        "finance_accounts",
        "finance_balance_snapshots",
        "finance_income_plans",
        "finance_policies",
        "member_memories",
        "memory_consolidations",
        "memory_reviews",
        "memory_review_changes",
        "member_conversation_turns",
        "member_conversation_summaries",
        "member_conversation_marks",
        "member_forget_cutoffs",
        "vault_items",
        "vault_reveals",
        "body_profiles",
        "waist_logs",
        "saved_meals",
        "energy_proposals",
        "training_programmes",
        "workout_sessions",
        "workout_sets",
        "programme_proposals",
        "body_plans",
        "watches",
        "watch_firings",
        "open_loops",
        "open_loop_runs",
        "open_loop_settings",
        "llm_usage",
        "canvas_course_grades",
        "greeting_topics",
        "agents_conversation",
        "agents_turn",
        "agents_checkpoint",
        "agents_model_call",
        "agents_tool_call",
        "agents_limb",
        "agents_member_brain",
        "agents_google_grant",
        "agents_late_task",
        "agents_owed_line",
        "advisor_advice",
        "pending_transactions",
        "proactive_raises",
        "headunit_credentials",
        "board_snapshots",
        "board_ideas",
        "board_answers",
        "board_votes",
        "board_actions",
        "board_action_taps",
    }
)

# Tables that are deliberately NOT scoped by household, named so their absence from
# TENANT_TABLES is a decision rather than an omission. `tests/test_tenancy.py` checks each one
# exists, carries no `household_id`, and is not in TENANT_TABLES. Not an inventory of every
# unscoped table: Django's own bookkeeping, the household tables themselves and the demo's code
# tables predate it.
#
# Neither list fits the demo's own bookkeeping, `demo_demovisit` and `demo_sparevisithousehold`
# (demo-enter-slow, 2026-11-22): each names a household (so not engine-wide), but lives in the
# `django` schema and is served by no API (so not a public tenant table). They are the engine's
# record of which household a visit, or a waiting spare, is; `demo.visit_cleanup` deletes the
# households they name.
#
# `releases_apprelease` (alfred-ota ticket 04) was engine-wide too; it left the list with
# `releases/` in the demo-only prune (2026-12-16). Its table stays in production, unread.
# `agents_late_heartbeat` (late-answer path): when the engine's runner last ran, one row for the
# whole engine; it holds no household's data.
# `egress_day` (#505): the engine's estimate of its own database egress, per day and source.
ENGINE_WIDE_TABLES: frozenset[str] = frozenset({"agents_late_heartbeat", "egress_day"})

# Tables whose Django app left in the demo-only prune (2026-12-16). Archived, never dropped: the
# rows stay in the production database, no code reads or writes them, and no migration of this
# repo creates them any more, so a fresh database (the test suite's) does not have them. They stay
# in TENANT_TABLES and DJANGO_MANAGED_TENANT_TABLES on purpose: `demo.visit_cleanup` reads the
# Postgres catalog for every TENANT_TABLES name the database has, so a demo visit's rows in one of
# these (a brief built for a spare household, say) are still deleted with the visit, and their
# foreign keys to `household_household` never block a prune.
ARCHIVED_TABLES: frozenset[str] = frozenset(
    {
        "board_snapshots",
        "board_ideas",
        "board_answers",
        "board_votes",
        "board_actions",
        "board_action_taps",
        "claude_machines",
        "claude_tasks",
        "claude_task_files",
        "claude_code_sessions",
        "push_subscriptions",
        "push_preferences",
        "push_sent",
        "briefs",
        "watches",
        "watch_firings",
        "body_profiles",
        "waist_logs",
        "saved_meals",
        "energy_proposals",
        "training_programmes",
        "workout_sessions",
        "workout_sets",
        "programme_proposals",
        "body_plans",
        "book_positions",
        "book_bookmarks",
        "book_library",
        "game_matches",
        "canvas_course_grades",
        "greeting_topics",
        "advisor_advice",
        "pending_transactions",
        "proactive_raises",
        "member_memories",
        "memory_consolidations",
        "memory_reviews",
        "memory_review_changes",
        "member_conversation_turns",
        "member_conversation_summaries",
        "member_forget_cutoffs",
        "member_conversation_marks",
        "open_loops",
        "open_loop_runs",
        "open_loop_settings",
        "vault_items",
        "vault_reveals",
    }
)

BOOTSTRAP_ID_ENV = "LEGION_BOOTSTRAP_HOUSEHOLD_ID"
BOOTSTRAP_NAME_ENV = "LEGION_BOOTSTRAP_HOUSEHOLD_NAME"
DEFAULT_BOOTSTRAP_NAME = "Home"


def bootstrap_household_id() -> uuid.UUID:
    """The uuid of the household every pre-tenancy row is backfilled into.

    Read from the environment and never minted here. A random uuid would be
    correct exactly once - on the machine that ran the migration - and then
    every other environment (a second engine, a restored dump, a fresh
    clone's compose stack) would hold a DIFFERENT id for the same household,
    with nothing written down anywhere to reconcile them. So this refuses in
    words rather than choosing, the same posture `legion/settings.required_env`
    takes for a secret.
    """
    raw = os.environ.get(BOOTSTRAP_ID_ENV, "").strip()
    if not raw:
        raise RuntimeError(
            f"{BOOTSTRAP_ID_ENV} is not set, so there is no household to put the "
            f"existing rows in. Nothing was migrated. Choose a uuid once, write it "
            f"into deploy/.env (see deploy/.env.example), and keep it: it is the id "
            f"every backfilled row will carry, in every environment this database is "
            f"ever restored into. Generate one with "
            f"`python -c \"import uuid; print(uuid.uuid4())\"`."
        )
    try:
        return uuid.UUID(raw)
    except ValueError as exc:
        raise RuntimeError(
            f"{BOOTSTRAP_ID_ENV} is {raw!r}, which is not a uuid. Nothing was "
            f"migrated. It must be a uuid because it becomes "
            f"`household_household.id`, a uuid column - and a random one is not "
            f"substituted for it, deliberately: see bootstrap_household_id()."
        ) from exc


def bootstrap_household_name() -> str:
    return os.environ.get(BOOTSTRAP_NAME_ENV, "").strip() or DEFAULT_BOOTSTRAP_NAME


def household_of(request):
    """The household every read and every write in this request is scoped to.

    ADR 0045's choke point in one function. `IsHouseholdMember` has already
    refused a request from a user who belongs to no household by the time any
    view body runs, so the refusal below is unreachable through the routed API
    - it exists because "unreachable" is a claim about today's URL map, and the
    alternative to raising here is returning an UNSCOPED queryset, which is the
    one outcome this whole ticket exists to make impossible. Fail closed, in
    words.
    """
    from rest_framework.exceptions import PermissionDenied

    user = getattr(request, "user", None)
    household = getattr(user, "household", None)
    if household is None:
        raise PermissionDenied(
            "Nothing was read or written. This account belongs to no household, so "
            "there is no set of rows it can see. An owner has to add it to one."
        )
    return household


def scoped(model, request):
    """`model.objects` narrowed to the request's household. Every read path in
    `api/`, `checklists/` and `ingest/` goes through this or through an
    explicit `household=` filter; a bare `Model.objects.filter(...)` in those
    packages is a defect, and `tests/test_tenancy.py` is what catches it from
    the outside."""
    return model.objects.filter(household=household_of(request))


def real_households():
    """Every household that is a family's. The demo's are not candidates for
    anything `resolve_default_household` answers.

    The demo has TWO shapes and both have to go. Each recruiter visit gets its
    own throwaway copy, flagged `is_demo_visit` (ADR 0069; `demo/spares.py`
    seeds more ahead of time), and the one shared household the seed builds
    carries no flag and is found by its name (`household/demo.py`). Leaving
    either in makes an engine that merely RUNS a demo look like an engine
    holding several families, which is how the nightly backup stopped on
    2026-11-22: three households existed, none was named by
    `LEGION_BOOTSTRAP_HOUSEHOLD_ID`, and the one real one could not be picked.

    The shared household is excluded by name rather than through
    `household.demo.find_demo_household`, which raises when the name is
    ambiguous: a second household wearing the demo's name must not turn every
    caller below into an exception, and excluding both of them is the same
    answer that lookup would give anyway.
    """
    from household.demo import demo_household_name
    from household.models import Household

    return Household.objects.exclude(is_demo_visit=True).exclude(name=demo_household_name())


def resolve_default_household():
    """The household a NEW member joins when nobody said which, or None.

    web-and-households ticket 03 owns signup, invites and joining. Until it
    lands there are still two doors that create members - `createsuperuser`
    (through `household/signals.py`) and `manage.py add_household_member` -
    and ADR 0045 means neither can assume there is only one household to put
    them in any more. This answers the question those two ask, in the only
    order that is defensible:

    1. the household `LEGION_BOOTSTRAP_HOUSEHOLD_ID` names, if it exists. It
       is the one the operator chose and wrote into `deploy/.env`;
    2. otherwise the ONLY REAL household, if there is exactly one
       (`real_households`: the demo's own are never counted). A fresh clone's
       compose stack is this case, and it is the whole of clone-and-run;
    3. otherwise None, and the caller refuses in words. On an engine holding
       several families there is no honest guess: picking the oldest, or the
       first alphabetically, would put a person in someone else's house and
       report success.

    Reads the environment through `bootstrap_household_id`, so an unset or
    malformed variable falls through to case 2 rather than crashing a command
    that would otherwise have worked - unlike the migration, where the id IS
    the answer and a missing one has to stop everything.
    """
    from household.models import Household

    try:
        wanted = bootstrap_household_id()
    except RuntimeError:
        wanted = None
    if wanted is not None:
        household = Household.objects.filter(id=wanted).first()
        if household is not None:
            return household
    candidates = real_households()
    if candidates.count() == 1:
        return candidates.first()
    return None


# =============================================================================
# ADR 0052: a row may be private to one member
# =============================================================================
#
# Tenancy is still by household (`scoped` above). Inside one household,
# `events` and `checklists` carry `owner_user_id`: null is shared, set is
# private to that member, and `event_skips`, `checklist_items` and
# `checklist_ticks` inherit their parent's. `visible()` is the filter every
# read and write path for those five tables goes through, MCP included,
# because `engine_mcp/dispatch.py` runs the routed views. Another member's
# private row is then a 404, the same shape as another household's row.
#
# The database refuses an owner who is not a member of the row's household
# (`household/visibility_sql.py`); `tests/test_visibility.py` proves member
# isolation inside one household the way `tests/test_tenancy.py` proves
# household isolation. Neither substitutes for the other.

VISIBILITY_SHARED = "shared"
VISIBILITY_PRIVATE = "private"
VISIBILITY_CHOICES: tuple[str, ...] = (VISIBILITY_SHARED, VISIBILITY_PRIVATE)

# Spec D3, verbatim: the 403 when a member who did not add a shared row tries
# to make it private.
MAKE_PRIVATE_REFUSAL = "Only the person who added this can make it private."
# Unreachable through the routed API (another member's private row is a 404
# before any change is considered), and written down anyway so the rule is
# stated in words rather than implied by a lookup.
MAKE_SHARED_REFUSAL = "Only the person this is private to can share it."

# The lookup from each privacy-bearing table to the column that decides it.
# Keyed by table, so a model added to this list is one line, and a model
# missing from it fails loudly in `_owner_path` rather than reading unfiltered.
OWNER_PATHS: dict[str, str] = {
    "events": "owner_user",
    "event_skips": "event__owner_user",
    "suggestion_pins": "event__owner_user",
    "checklists": "owner_user",
    "checklist_items": "checklist__owner_user",
    "checklist_ticks": "item__checklist__owner_user",
    # purchase-log ticket 01: a bought entry may be private to the member who
    # logged it. Its own column, inherited by nothing.
    "purchases": "owner_user",
    # ADR 0075: a memory is private to the member it is about; null `owner_user` is a shared
    # household fact. A check constraint keeps `owner_user` equal to `member` when set.
    "member_memories": "owner_user",
    # memory-review ticket 05: never null, always the member the review judged.
    "memory_reviews": "owner_user",
    "memory_review_changes": "owner_user",
    # issue #450: never null, always the member who spoke the turn.
    "member_conversation_turns": "owner_user",
    # issue #451: never null, always the member whose conversation it sums up.
    "member_conversation_summaries": "owner_user",
    # issue #450 review: never null, always the member whose conversation it marks.
    "member_conversation_marks": "owner_user",
    # #559: never null, always the member who forgot.
    "member_forget_cutoffs": "owner_user",
    # ADR 0076: never null, so `visible()` gives a member their own vault items and no one else's.
    "vault_items": "owner_user",
    "vault_reveals": "owner_user",
    # fat-loss ticket 03: never null, so a member reads and writes their own profile only.
    "body_profiles": "owner_user",
    # body coach 2: the plan is one member's, never null.
    "body_plans": "owner_user",
    # ADR 0083: never null, so a member reads and changes their own watches and firings only.
    "watches": "owner_user",
    "watch_firings": "owner_user",
    # ADR 0085: never null, so a member sees and answers only the to-dos proposed from his words.
    "open_loops": "owner_user",
    "open_loop_runs": "owner_user",
    "open_loop_settings": "owner_user",
    # Kevin, 2026-11-12: never null, so a member reads only the course grades from his own
    # Canvas login.
    "canvas_course_grades": "owner_user",
    # ADR 0091: never null, so a member reads and records only the topics raised with him.
    "greeting_topics": "owner_user",
    # ADR 0100: never null on any of the five, so a member reads only their own turns and traces.
    "agents_conversation": "owner_user",
    "agents_turn": "owner_user",
    "agents_checkpoint": "owner_user",
    "agents_model_call": "owner_user",
    "agents_tool_call": "owner_user",
    # ADR 0098: a limb is one member's device, never null.
    "agents_limb": "owner_user",
    # Ticket 04 (g): a member's brain choice is his alone, never null.
    "agents_member_brain": "owner_user",
    # Sprint 3b T4: a Google grant is one member's, never null.
    "agents_google_grant": "owner_user",
    # Late-answer path: a task and an owed line are always one member's, never null.
    "agents_late_task": "owner_user",
    "agents_owed_line": "owner_user",
    # engine-brain ticket 03: advice and raises are always one member's (`homes/models.py`).
    "advisor_advice": "owner_user",
    "proactive_raises": "owner_user",
    # T3b: never null, so a member lists and revokes only the head units they paired.
    "headunit_credentials": "owner_user",
    # One row per member, never null: a member reads only their own board.
    "board_snapshots": "owner_user",
    # Never null: a member's backlog ideas are theirs alone (`board/models.py`).
    "board_ideas": "owner_user",
    # Never null: what he answered, voted, was asked to allow and tapped is his alone.
    "board_answers": "owner_user",
    "board_votes": "owner_user",
    "board_actions": "owner_user",
    "board_action_taps": "owner_user",
}

# For an inheriting table, the parent's `updated_at`. Turning a parent private
# moves the parent's `updated_at` and not the child's, so a feed that only
# compared the child's own timestamp would never tell a replica holding the
# child that it is gone. `feed_rows` compares the later of the two.
PARENT_UPDATED_AT: dict[str, str] = {
    "event_skips": "event__updated_at",
    "suggestion_pins": "event__updated_at",
    "checklist_items": "checklist__updated_at",
    "checklist_ticks": "item__checklist__updated_at",
}


def _owner_path(model) -> str:
    table = model._meta.db_table
    try:
        return OWNER_PATHS[table]
    except KeyError as exc:
        raise RuntimeError(
            f"Nothing was read. {table} carries no member privacy, so visible() has no rule "
            f"for it; use scoped() for a table every member sees in full."
        ) from exc


def _user_pk(request):
    user = getattr(request, "user", None)
    pk = getattr(user, "pk", None)
    if pk is None:
        from rest_framework.exceptions import PermissionDenied

        raise PermissionDenied(
            "Nothing was read or written. There is no signed-in member, so there is no way to "
            "tell which private rows are theirs."
        )
    return pk


def visible(model, request):
    """`scoped(model, request)` narrowed to what this member may see: every
    shared row, and their own private ones. The ADR 0052 choke point."""
    from django.db.models import Q

    path = _owner_path(model)
    return scoped(model, request).filter(
        Q(**{f"{path}__isnull": True}) | Q(**{path: _user_pk(request)})
    )


def private_to_someone_else(model, request):
    """The complement of `visible` inside the household: rows private to
    another member. Read only to emit redacted tombstones, never served."""
    path = _owner_path(model)
    return (
        scoped(model, request)
        .filter(**{f"{path}__isnull": False})
        .exclude(**{path: _user_pk(request)})
    )


def visibility_of(row) -> str:
    return VISIBILITY_PRIVATE if row.owner_user_id is not None else VISIBILITY_SHARED


def owner_after_change(row, wanted: str, user) -> tuple[object, str | None]:
    """The `owner_user_id` a change to `wanted` leaves, or a refusal sentence.

    Spec D3: the owner may make a private row shared. A shared row may be made
    private by its creator, or by any member when the creator is unknown
    (legacy rows, `created_by_id` null). Anything else is refused in words.
    Asking for what the row already is changes nothing and is never refused.
    """
    current = row.owner_user_id
    if wanted == VISIBILITY_SHARED:
        if current is None or current == user.pk:
            return None, None
        return current, MAKE_SHARED_REFUSAL
    if current is not None:
        return (current, None) if current == user.pk else (current, MAKE_SHARED_REFUSAL)
    if row.created_by_id is None or row.created_by_id == user.pk:
        return user.pk, None
    return None, MAKE_PRIVATE_REFUSAL


def redacted_tombstone(row_id, at) -> dict:
    """What a replica is told about a row it may no longer see: that the id
    is gone, and when. Nothing else, by construction: the dict is built here
    from two values, never by stripping fields off a serialized row."""
    from rest_framework.fields import DateTimeField

    stamp = DateTimeField().to_representation(at)
    return {"id": str(row_id), "deleted_at": stamp, "updated_at": stamp, "redacted": True}


def render_rows(rows, serializer_cls, request, *, owner_of=None, changed_at_of=None) -> list:
    """Serialize `rows` in order: a row this member may see in full, a row
    private to someone else as a redacted tombstone.

    `owner_of(row)` is the deciding owner id (the row's own by default);
    `changed_at_of(row)` the instant the tombstone carries (`updated_at` by
    default). The caller passes rows from `scoped()`, never from outside the
    household.
    """
    me = _user_pk(request)
    owner_of = owner_of or (lambda row: row.owner_user_id)
    changed_at_of = changed_at_of or (lambda row: row.updated_at)
    rows = list(rows)
    shown = [row for row in rows if owner_of(row) in (None, me)]
    full = iter(serializer_cls(shown, many=True).data)
    out = []
    for row in rows:
        if owner_of(row) in (None, me):
            out.append(next(full))
        else:
            out.append(redacted_tombstone(row.pk, changed_at_of(row)))
    return out


def feed_rows(model, request, since):
    """Rows of a privacy-bearing table for an unpaged `?since=` feed
    (`api/changes.py`): every visible row changed at or after `since`, plus
    every row private to someone else whose own change OR whose parent's
    change is at or after it. Annotated with `_owner` and `_changed_at` for
    `render_feed`. Ordered by `updated_at`, then id."""
    from django.db.models import F, Q
    from django.db.models.functions import Greatest

    path = _owner_path(model)
    parent = PARENT_UPDATED_AT.get(model._meta.db_table)
    changed = Greatest(F("updated_at"), F(parent)) if parent else F("updated_at")
    me = _user_pk(request)
    shown = Q(**{f"{path}__isnull": True}) | Q(**{path: me})
    return (
        scoped(model, request)
        .annotate(_owner=F(path), _changed_at=changed)
        .filter((shown & Q(updated_at__gte=since)) | (~shown & Q(_changed_at__gte=since)))
        .order_by("updated_at", "pk")
    )


def render_feed(rows, serializer_cls, request) -> list:
    """`render_rows` over `feed_rows`' annotations."""
    return render_rows(
        rows,
        serializer_cls,
        request,
        owner_of=lambda row: row._owner,
        changed_at_of=lambda row: row._changed_at,
    )
