"""The agent turn's tables (engine-brain ticket 02, ADR 0095 and 0100; plan section 13.5).

Six tables, all in `public`, all born tenanted (`household`, listed in
`household.tenancy.TENANT_TABLES`) and all **private to their member**: `owner_user` is never
null, so `household.tenancy.visible()` hands a member only their own conversations and traces
(ADR 0052), and the owner guard trigger (`household/visibility_sql.py`) refuses an owner from
outside the row's household. Every child row carries its own `household` and `owner_user` rather
than inheriting them through the turn, so each table is guarded by the same one-column rule.

- `agents_conversation`: one conversation of one member on one client.
- `agents_turn`: one turn: what was said, the route, the guards that fired, the final text, the
  turn's own history items (model turns verbatim, tool results trimmed), timings and cost.
- `agents_checkpoint`: the turn state after every graph node (resume and replay).
- `agents_model_call`: numbers only, one row per model round (`node="agent"`), plus one
  `node="stt"` row (`round=-1`) for the speech-to-text a spoken turn paid for, and the wasted
  drafts of the preempt path (`node="preempt"`). **Cost has two meanings, kept apart:**
  `agents_turn.cost_micro_usd` is the turn's MODEL ROUNDS only (the budget's figure); a turn's
  TOTAL is the sum of its `agents_model_call.cost_micro_usd` rows, and that is the figure the
  `agents_voice_turn` log line's `cost_micro_usd=` tail and `manage.py agent_costs` print
  (`agents/voice/turn_cost.py`). Speech out is not in the trace; it is metered in `llm_usage`.
- `agents_tool_call`: one row per tool call, arguments redacted, result trimmed.
- `agents_limb` (ticket 04, E1, migration 0002): one row per device attached on the limb contract
  (ADR 0098), keyed by its device token, with its manifest.
- `agents_member_brain` (ticket 04, migration 0004): which brain answers one member's turns, his
  own Settings choice and the operator's override, one row per member.
- `agents_google_grant` (sprint 3b T4, migration 0005): which Google service (today `mail`) one
  member granted the engine, its scopes and whether it still works. No token: that is a Secret
  Manager version (ADR 0099).

**Retention** (ruling 6): turns, traces and tool calls 30 days, checkpoints 7 days, model-call
numbers 90 days (`agents/legion/retention.py`, run at every turn and by the hourly
`prune_demo_visitors`). A demo visit's rows go with the visit household.

**Mail never lands here** (ADR 0099): the redaction hook (`agents/legion/redact.py`) drops a
mail tool's arguments and result before any of these rows is written, so a trace says only that
a mail tool ran. The one exception is `agents_conversation.mail_draft`, which holds Gmail's opaque
draft id (never text) for 15 minutes so a "send" in a later turn can find it (Kevin, 2026-12-02).

The plan names the member column `member`; it is `owner_user` here because that is the column
`OWNER_PATHS`, `visible()` and the owner guard key on. The plan's sixth table,
`agents_eval_candidate`, is not built in this stage: ticket 02 lists five, and the candidate
export belongs with the trace page (ticket 04).

- `agents_late_task` (late-answer path, migration 0003): one background task he asked to be told
  about later, run read-only by `manage.py late_tasks` in its own conversation.
- `agents_owed_line` (0003): one line Alfred owes him, said once at his next turn.
- `agents_late_heartbeat` (0003): engine-wide, one row: when the late-answer runner last ran.

Additive: 0001 made five tables; 0002 adds `agents_limb`, `agents_turn.pending_relay` and the
`awaiting_limb` status; 0003 adds the three late-answer tables. Unused by any live code path while
their switches are off. 0004 adds `agents_member_brain`, which the member's Settings switch writes
whatever the turn switch says (`GET` / `PUT /api/agents/brain`).
"""

from __future__ import annotations

import uuid

from django.db import models
from django.db.models.functions import Now

from household.tenancy_sql import household_unique_name

TURN_RUNNING = "running"
TURN_DONE = "done"
TURN_CANCELLED = "cancelled"
TURN_FAILED = "failed"
TURN_REFUSED = "refused"
# Ticket 04 (E1): a turn paused on a limb's tool (`pending_relay` holds what it waits for). Nothing
# sets it until the relay ships (E2); the constraint is widened first so that ship is code only.
TURN_AWAITING_LIMB = "awaiting_limb"
TURN_STATUSES: tuple[str, ...] = (
    TURN_RUNNING,
    TURN_DONE,
    TURN_CANCELLED,
    TURN_FAILED,
    TURN_REFUSED,
    TURN_AWAITING_LIMB,
)

# ADR 0098: the kinds of device that may attach as a limb, and the two brains a member's turns
# may be answered by. The web app is not a limb yet: it signs in by session, with no device token.
LIMB_KINDS: tuple[str, ...] = ("phone", "headunit")
BRAINS: tuple[str, ...] = ("phone", "engine")

TOOL_OUTCOMES: tuple[str, ...] = ("ok", "failed", "refused", "timed_out")
# Which guard stopped a call, if one did (plan section 14).
GUARDS: tuple[str, ...] = (
    "not_allowed",
    "tainted",
    "needs_confirm",
    "budget",
    "recruiter",
    "cancelled",
)

# Ruling 6: content 30 days, checkpoints 7, numbers 90.
TURN_RETENTION_DAYS = 30
CHECKPOINT_RETENTION_DAYS = 7
METRIC_RETENTION_DAYS = 90


class _Owned(models.Model):
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    owner_user = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    created_at = models.DateTimeField(db_default=Now())

    class Meta:
        abstract = True


class AgentConversation(_Owned):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    # phone / web / headunit / scheduled / eval
    client = models.TextField()
    # `agents.legion.graph_version()`: pinned at the first turn (plan section 17).
    graph_version = models.TextField(default="")
    last_turn_at = models.DateTimeField(db_default=Now())
    status = models.TextField(default="open")
    # The write waiting for a yes (plan section 14, confirm before write): the tool, the sha256
    # of its arguments, its read-back and the last turn it may be confirmed in. Null when none.
    pending_confirm = models.JSONField(null=True, blank=True)
    # The one Gmail draft this conversation made and may send (sprint 3b T4, ADR 0099 rule 3, Kevin
    # 2026-12-02 D-M2): `{draft_id, seq, at, tried_sha256}`, kept 15 minutes. `draft_id` is Gmail's
    # opaque id, not mail text: it is the ONLY mail-derived value the engine stores, here and
    # nowhere else (`tests/mail_canary.py`). Never the recipient, subject or body, and never a
    # message id. Null when none; cleared when sent or stale.
    mail_draft = models.JSONField(null=True, blank=True)
    # A voice test conversation (`client_facts.test_mode`, sprint 3b T5 PR3 fix round 1). Its words
    # are kept while it runs, so a confirm or a follow-up works, and scrubbed when the phone closes
    # it or it sits idle `agents.legion.test_scrub.IDLE` (`test_scrub.py`). Sticky: set before the
    # first turn row is written (so a turn that dies mid-way is covered) and never lowered.
    # `db_default`, not `default`: the previous revision's inserts never name it.
    test_mode = models.BooleanField(db_default=False)
    # Set once the scrub has run and no turn was still running; cleared if the conversation takes
    # another test turn. Null on a live test conversation: the idle sweep's one cheap filter.
    test_scrubbed_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        db_table = "agents_conversation"
        indexes = [
            models.Index(
                fields=["household", "owner_user", "last_turn_at"], name="agents_conv_owner_idx"
            ),
            # The idle sweep reads only live test conversations (`test_scrub.sweep_idle`).
            models.Index(
                fields=["last_turn_at"],
                name="agents_conv_test_live_idx",
                condition=models.Q(test_mode=True, test_scrubbed_at__isnull=True),
            ),
        ]


class AgentTurn(_Owned):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    conversation = models.ForeignKey(
        AgentConversation, on_delete=models.CASCADE, related_name="turns"
    )
    seq = models.IntegerField()
    transcript = models.TextField()
    route_agents = models.JSONField(default=list)
    route_reason = models.TextField(default="")
    status = models.TextField(default=TURN_RUNNING)
    cancel_requested = models.BooleanField(default=False)
    tainted = models.BooleanField(default=False)
    taint_sources = models.JSONField(default=list)
    writes_ran = models.BooleanField(default=False)
    final_text = models.TextField(default="")
    honesty_flag = models.BooleanField(default=False)
    latency_ms = models.IntegerField(null=True, blank=True)
    first_sentence_ms = models.IntegerField(null=True, blank=True)
    cost_micro_usd = models.BigIntegerField(default=0)
    graph_version = models.TextField(default="")
    # This turn's own history items, model-format (the next turn's context): the user's words,
    # model turns verbatim (thought signatures kept), tool results as the model saw them, a mail
    # tool's replaced by a stub (`redact.history_for_storage`). The per-call trace row is trimmed.
    history = models.JSONField(default=list)
    # Ticket 04 (E1): the limb call a paused turn waits for (call id, tool, deadline). Null when
    # none. Nullable with no Python default, so the revision before it inserts without naming it.
    pending_relay = models.JSONField(null=True, blank=True)

    class Meta:
        db_table = "agents_turn"
        indexes = [
            models.Index(
                fields=["household", "owner_user", "created_at"], name="agents_turn_owner_idx"
            )
        ]
        constraints = [
            models.UniqueConstraint(
                fields=["household", "conversation", "seq"],
                name=household_unique_name("agents_turn", ["conversation_id", "seq"]),
            ),
            models.CheckConstraint(
                condition=models.Q(status__in=TURN_STATUSES), name="agents_turn_status_valid"
            ),
        ]


class AgentCheckpoint(_Owned):
    turn = models.ForeignKey(AgentTurn, on_delete=models.CASCADE, related_name="checkpoints")
    step = models.IntegerField()
    node = models.TextField()
    state = models.JSONField()
    events = models.JSONField(default=list)

    class Meta:
        db_table = "agents_checkpoint"
        indexes = [
            models.Index(
                fields=["household", "owner_user", "created_at"], name="agents_ckpt_owner_idx"
            )
        ]


class AgentModelCall(_Owned):
    turn = models.ForeignKey(AgentTurn, on_delete=models.CASCADE, related_name="model_calls")
    node = models.TextField()
    agent = models.TextField()
    model = models.TextField()
    round = models.IntegerField()
    prompt_tokens = models.IntegerField(null=True, blank=True)
    cached_tokens = models.IntegerField(null=True, blank=True)
    output_tokens = models.IntegerField(null=True, blank=True)
    first_token_ms = models.IntegerField(null=True, blank=True)
    total_ms = models.IntegerField(null=True, blank=True)
    cost_micro_usd = models.BigIntegerField(null=True, blank=True)
    finish_reason = models.TextField(default="")

    class Meta:
        db_table = "agents_model_call"
        indexes = [
            models.Index(
                fields=["household", "owner_user", "created_at"], name="agents_mc_owner_idx"
            )
        ]


class AgentToolCall(_Owned):
    turn = models.ForeignKey(AgentTurn, on_delete=models.CASCADE, related_name="tool_calls")
    call_id = models.TextField(default="")
    tool = models.TextField()
    # "engine", or a limb id once the relay exists (stage 3).
    where = models.TextField(default="engine")
    writes = models.BooleanField(default=False)
    args_redacted = models.JSONField(default=dict)
    result_trimmed = models.TextField(default="")
    outcome = models.TextField()
    guard = models.TextField(null=True, blank=True)
    ms = models.IntegerField(null=True, blank=True)

    class Meta:
        db_table = "agents_tool_call"
        indexes = [
            models.Index(
                fields=["household", "owner_user", "created_at"], name="agents_tc_owner_idx"
            )
        ]
        constraints = [
            models.CheckConstraint(
                condition=models.Q(outcome__in=TOOL_OUTCOMES), name="agents_tool_call_outcome_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(guard__isnull=True) | models.Q(guard__in=GUARDS),
                name="agents_tool_call_guard_valid",
            ),
        ]


class Limb(_Owned):
    """One device attached to the engine on the limb contract (ADR 0098; ticket 04, slice E1).

    Keyed by the authenticated device token, never by anything in a request body: one row per
    token, upserted by the manifest upload (`agents/legion/limbs.py`). Private to its member like
    every agent table (`OWNER_PATHS`).

    `brain_choice` is NO LONGER READ (ticket 04, debt (g), closed 2026-11-30): which brain answers
    is per member now, in `MemberBrain`. Migration 0004 copied any value set here into that row's
    `override`. The column stays so a rollback to the previous revision still finds it.
    """

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    device = models.ForeignKey("household.DeviceToken", on_delete=models.CASCADE, related_name="+")
    kind = models.TextField()
    app_version = models.TextField()
    contract_version = models.IntegerField()
    # The validated manifest: the tools this limb runs for the agents and the streams it sends.
    manifest = models.JSONField(default=dict)
    brain_choice = models.TextField(null=True, blank=True)
    last_seen_at = models.DateTimeField(db_default=Now())

    class Meta:
        db_table = "agents_limb"
        indexes = [
            models.Index(
                fields=["household", "owner_user", "last_seen_at"], name="agents_limb_owner_idx"
            )
        ]
        constraints = [
            models.UniqueConstraint(
                fields=["household", "device"],
                name=household_unique_name("agents_limb", ["device_id"]),
            ),
            models.CheckConstraint(
                condition=models.Q(kind__in=LIMB_KINDS), name="agents_limb_kind_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(brain_choice__isnull=True) | models.Q(brain_choice__in=BRAINS),
                name="agents_limb_brain_choice_valid",
            ),
        ]


# The late-answer path (`agents/legion/late.py`, dark behind `LEGION_LATE_ANSWERS`).
LATE_QUEUED = "queued"
LATE_RUNNING = "running"
LATE_DONE = "done"
LATE_FAILED = "failed"
LATE_CANCELLED = "cancelled"
LATE_STATUSES: tuple[str, ...] = (LATE_QUEUED, LATE_RUNNING, LATE_DONE, LATE_FAILED, LATE_CANCELLED)
# Where an owed line came from. Only `late_task` is made today; the others are named so worker
# results and speaking up first need no migration (design 2026-11-20, slices 2 and 3).
OWED_SOURCES: tuple[str, ...] = ("late_task", "claude_task", "budget", "traffic")


def _owner_cascading_in_the_database():
    """The owner key with no Django-made constraint: migration 0003 adds it itself, `ON DELETE
    CASCADE`, so code that predates these tables (a rollback) can still delete a member."""
    return models.ForeignKey(
        "household.User", on_delete=models.CASCADE, related_name="+", db_constraint=False
    )


class MemberBrain(_Owned):
    """Which brain answers one member's turns (ADR 0098; engine-brain ticket 04, debt (g)).

    One row per member per household, so the choice follows the member to every device he uses:
    a new phone, or the head unit, reads the same row (`GET /api/agents/brain`). No row is the
    default.

    - `asked`: the member's own choice, from Settings on the phone (`PUT /api/agents/brain`). Null
      means never chosen, so the server default decides (`phone` unless
      `LEGION_AGENTS_BRAIN_DEFAULT` says otherwise): off for everyone until he turns it on.
    - `override`: the SERVER's override, set only by an operator (the shell); no client route
      writes it. It beats his choice, so the engine can be flipped back without his phone.

    The precedence over both, with the two environment switches, is `agents/legion/limbs.py`'s.
    """

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    owner_user = _owner_cascading_in_the_database()
    asked = models.TextField(null=True, blank=True)
    override = models.TextField(null=True, blank=True)
    updated_at = models.DateTimeField(db_default=Now())

    class Meta:
        db_table = "agents_member_brain"
        constraints = [
            models.UniqueConstraint(
                fields=["household", "owner_user"],
                name=household_unique_name("agents_member_brain", ["owner_user_id"]),
            ),
            models.CheckConstraint(
                condition=models.Q(asked__isnull=True) | models.Q(asked__in=BRAINS),
                name="agents_member_brain_asked_valid",
            ),
            models.CheckConstraint(
                condition=models.Q(override__isnull=True) | models.Q(override__in=BRAINS),
                name="agents_member_brain_override_valid",
            ),
        ]


# Google grants (sprint 3b T4, ADR 0099): one row per member per Google service he connected.
GRANT_SERVICES: tuple[str, ...] = ("mail",)
GRANT_CONNECTED = "connected"
# Google said the refresh token no longer works (`invalid_grant`: a Testing-status consent lapses
# every 7 days, or he revoked it). The engine says so in words and the web page re-grants.
GRANT_LAPSED = "lapsed"
GRANT_STATUSES: tuple[str, ...] = (GRANT_CONNECTED, GRANT_LAPSED)


class GoogleGrant(_Owned):
    """A member's grant of one Google service to the engine (ADR 0099 rule 5). Tracks WHICH scopes
    and whether it still works; it holds NO token: the refresh token is a Secret Manager version
    (`agents/legion/mail/secrets.py`), never Postgres, never a log. Private to the member like every
    agents table (`OWNER_PATHS`); the owner key deletes with the user at the database, as
    `MemberBrain`'s does."""

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    owner_user = _owner_cascading_in_the_database()
    service = models.TextField()
    # The scopes Google reported at consent, space separated (it may grant fewer than asked).
    scopes = models.TextField(default="")
    status = models.TextField(default=GRANT_CONNECTED)
    connected_at = models.DateTimeField(db_default=Now())
    # The last time the grant worked (a token refresh or a Gmail call that came back).
    last_ok_at = models.DateTimeField(null=True, blank=True)
    lapsed_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        db_table = "agents_google_grant"
        constraints = [
            models.UniqueConstraint(
                fields=["household", "owner_user", "service"],
                name=household_unique_name("agents_google_grant", ["owner_user_id", "service"]),
            ),
            models.CheckConstraint(
                condition=models.Q(service__in=GRANT_SERVICES),
                name="agents_google_grant_service_valid",
            ),
            models.CheckConstraint(
                condition=models.Q(status__in=GRANT_STATUSES),
                name="agents_google_grant_status_valid",
            ),
        ]


class LateTask(_Owned):
    """One background task: a question he asked to be answered later. Run by `manage.py
    late_tasks` under the read-only `background` spec, in its own conversation (`run_conversation`),
    never his live one. `question` is his words, kept like a turn's transcript (30 days)."""

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    owner_user = _owner_cascading_in_the_database()
    origin_client = models.TextField()
    question = models.TextField()
    status = models.TextField(default=LATE_QUEUED)
    attempts = models.IntegerField(default=0)
    lease_until = models.DateTimeField(null=True, blank=True)
    started_at = models.DateTimeField(null=True, blank=True)
    finished_at = models.DateTimeField(null=True, blank=True)
    answer = models.TextField(default="", blank=True)
    tainted = models.BooleanField(default=False)
    cost_micro_usd = models.BigIntegerField(default=0)
    # Web searches run for this task, over all its attempts (`late.MAX_SEARCHES`).
    searches = models.IntegerField(default=0)
    # The background conversation it ran in. A plain id, not a foreign key: code that predates
    # this table prunes conversations without knowing this row, and a key would block it.
    run_conversation = models.UUIDField(null=True, blank=True)

    class Meta:
        db_table = "agents_late_task"
        indexes = [
            models.Index(
                fields=["household", "owner_user", "created_at"], name="agents_late_owner_idx"
            ),
            models.Index(fields=["status", "lease_until"], name="agents_late_due_idx"),
        ]
        constraints = [
            models.CheckConstraint(
                condition=models.Q(status__in=LATE_STATUSES), name="agents_late_task_status_valid"
            ),
        ]


class OwedLine(_Owned):
    """One line Alfred owes him, built by code, said once at his next turn on an engine door
    (said, then marked by `delivered_at` and its text blanked, `late.deliver`; a door's claim on it
    before that is a lease in `delivered_client`), or never if it expires first."""

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    owner_user = _owner_cascading_in_the_database()
    source = models.TextField()
    source_id = models.TextField()
    text = models.TextField()
    ready_at = models.DateTimeField(db_default=Now())
    expires_at = models.DateTimeField()
    delivered_at = models.DateTimeField(null=True, blank=True)
    delivered_client = models.TextField(default="", blank=True)

    class Meta:
        db_table = "agents_owed_line"
        indexes = [
            models.Index(
                fields=["household", "owner_user", "ready_at"], name="agents_owed_owner_idx"
            )
        ]
        constraints = [
            models.UniqueConstraint(
                fields=["household", "source", "source_id"],
                name=household_unique_name("agents_owed_line", ["source", "source_id"]),
            ),
            models.CheckConstraint(
                condition=models.Q(source__in=OWED_SOURCES), name="agents_owed_line_source_valid"
            ),
        ]


class LateHeartbeat(models.Model):
    """When `manage.py late_tasks` last ran (one row, id 1): ENGINE-WIDE, not a household's
    (`household.tenancy.ENGINE_WIDE_TABLES`). The doors acknowledge a background ask only while
    it is fresh (`late.TICK_FRESH`), so "On it" is never said with no runner behind it."""

    id = models.SmallIntegerField(primary_key=True, default=1)
    seen_at = models.DateTimeField()

    class Meta:
        db_table = "agents_late_heartbeat"
