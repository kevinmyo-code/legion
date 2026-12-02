"""`public.member_memories`: what the assistant remembers about a member (memory v2, ADR 0075).

Kevin, 2026-11-05: *"alfred's memory should stay on a centralized place, like the engine no?"*,
then *"yeah lets do it. centralized memory. and the id vault"*. One store on the engine that the
phone, the web assistant and the Claude worker on the Alienware all read and write.

**A memory is private to the member it is about** (ruling 2). `member` is who it is about and
never changes; `owner_user` is ADR 0052's visibility column, equal to `member` while private and
null when the memory is a shared household fact (an address, a car). A check constraint holds
`owner_user is null or owner_user = member`, so a memory can never be private to someone it is
not about, and the owner guard trigger (`household/visibility_sql.py`) holds that the owner is a
member of the row's household. Every read and write goes through `household.tenancy.visible()`
(`OWNER_PATHS["member_memories"]`), so another member's private memory is a 404 on every surface,
`/mcp` and the web assistant included.

**Forgetting is a hard delete** (ruling 4): the row is removed, with every older version it
superseded (`member_memory.service.forget`). Nothing is hidden, nothing tombstoned. **Only the
member a memory is about may change or forget it** (Kevin, 2026-11-24): since a row becomes shared
only through its own member, a shared household fact can be edited or deleted only by the member
who shared it, and `member` is the record of who that was. That is why
there is no `deleted_at`, and why a phone cache refreshes from the whole list rather than a
`?since=` feed (map decision F).

**Supersede, do not overwrite** (map decision C). A newer fact that contradicts an older one
names it in `supersedes`; the older row gets `superseded_at` and leaves recall and the default
list, but stays until the newer one is forgotten.

The three legacy tables (`memories`, `companion_memories`, `memory_audit`, `api/memory.py`) are
the phone's replica and stay out of the generic record tools. One exception, since #552: forgetting
a memory also deletes the legacy rows it was imported from and the audit lines quoting it
(`member_memory/forget_copies.py`), because a hard delete that left those would keep the words.

`memory_consolidations` is the consolidation job's ledger: one row per conversation record it
has read, so a record is distilled once.
"""

from __future__ import annotations

import uuid

from django.contrib.postgres.fields import ArrayField
from django.db import models
from django.db.models.functions import Now

from household.tenancy_sql import household_unique_name

KIND_FACT = "fact"
KIND_PREFERENCE = "preference"
KIND_EVENT = "event"
KINDS: tuple[str, ...] = (KIND_FACT, KIND_PREFERENCE, KIND_EVENT)

DECAY_DURABLE = "durable"
DECAY_EPISODIC = "episodic"
DECAY_CLASSES: tuple[str, ...] = (DECAY_DURABLE, DECAY_EPISODIC)

SOURCE_PHONE = "phone"
SOURCE_WEB = "web"
SOURCE_CLAUDE = "claude"
SOURCE_MANUAL = "manual"
SOURCE_CONSOLIDATION = "consolidation"
# memory-review ticket 05: a row the daily memory review wrote (a correction). Never a client's.
SOURCE_REVIEW = "review"
SOURCES: tuple[str, ...] = (
    SOURCE_PHONE,
    SOURCE_WEB,
    SOURCE_CLAUDE,
    SOURCE_MANUAL,
    SOURCE_CONSOLIDATION,
    SOURCE_REVIEW,
)
# What a client may say it is when it writes over REST. The other three are the engine's own
# doors (the web assistant, `/mcp`, the consolidation job) and are set by the engine.
CLIENT_SOURCES: tuple[str, ...] = (SOURCE_PHONE, SOURCE_MANUAL)

# Why a row left recall through the memory review (memory-review ticket 05). Null for a row a
# newer fact superseded the ordinary way, and for every live row.
RETIRED_MERGED = "merged"
RETIRED_CONTRADICTED = "contradicted"
RETIRED_EXPIRED = "expired"
RETIRED_RELABELLED = "relabelled"
RETIRED_NOT_ABOUT_PERSON = "not_about_person"
RETIRED_REASONS: tuple[str, ...] = (
    RETIRED_MERGED,
    RETIRED_CONTRADICTED,
    RETIRED_EXPIRED,
    RETIRED_RELABELLED,
    RETIRED_NOT_ABOUT_PERSON,
)

TEXT_MAX_CHARS = 500
IMPORTANCE_MIN, IMPORTANCE_MAX = 1, 10
IMPORTANCE_DEFAULT = 5


class RealField(models.FloatField):
    """Postgres `real` (float4): an embedding needs no more than float32, at half the room."""

    def db_type(self, connection):
        return "real"


class MemberMemory(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    # Who it is about. CASCADE: a member's memories go with the member.
    member = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    # ADR 0052: equal to `member` while private, null when shared.
    owner_user = models.ForeignKey(
        "household.User", null=True, blank=True, on_delete=models.CASCADE, related_name="+"
    )
    text = models.TextField()
    kind = models.TextField(default=KIND_FACT)
    importance = models.SmallIntegerField(default=IMPORTANCE_DEFAULT)
    decay_class = models.TextField(default=DECAY_DURABLE)
    source = models.TextField()
    # Who wrote it, when a person or a token did. Null for the consolidation job.
    created_by = models.ForeignKey(
        "household.User", null=True, blank=True, on_delete=models.SET_NULL, related_name="+"
    )
    supersedes = models.ForeignKey(
        "self", null=True, blank=True, on_delete=models.SET_NULL, related_name="superseded_by"
    )
    superseded_at = models.DateTimeField(null=True, blank=True)
    last_recalled_at = models.DateTimeField(null=True, blank=True)
    recall_count = models.IntegerField(default=0)
    # The conversation record a consolidated memory came from.
    source_log = models.ForeignKey(
        "devicelogs.DeviceLog", null=True, blank=True, on_delete=models.SET_NULL, related_name="+"
    )
    # memory-review ticket 05: the row that replaced this one (a merge, a correction or a
    # relabel), and why it left recall. `forget()` follows `retired_by` as well as `supersedes`,
    # so forgetting a merged row takes every duplicate it absorbed.
    retired_by = models.ForeignKey(
        "self", null=True, blank=True, on_delete=models.SET_NULL, related_name="retired_rows"
    )
    retired_reason = models.TextField(null=True, blank=True)
    # Idempotency for the one-time import (`phone:<store>:<origin_guid>`).
    origin_key = models.TextField(null=True, blank=True)
    # Hybrid recall (#272, `member_memory/embeddings.py`): the text's embedding as `real[]` (the
    # ticket's column), and the model and size that made it (`gemini-embedding-2:768`). A vector
    # is only compared with one from the same model tag; a row with none, or an older tag, is
    # recalled by its words alone until the embed sweep fills it. Never sent to a client.
    embedding = ArrayField(RealField(), null=True, blank=True, editable=False)
    embedding_model = models.TextField(null=True, blank=True)
    created_at = models.DateTimeField(db_default=Now())
    updated_at = models.DateTimeField(db_default=Now())

    class Meta:
        db_table = "member_memories"
        indexes = [
            models.Index(fields=["household", "member"], name="member_memories_member_idx"),
        ]
        constraints = [
            models.UniqueConstraint(
                fields=["household", "origin_key"],
                name=household_unique_name("member_memories", ["origin_key"]),
            ),
            models.CheckConstraint(
                condition=models.Q(owner_user__isnull=True)
                | models.Q(owner_user=models.F("member")),
                name="member_memories_private_to_its_member",
            ),
            models.CheckConstraint(
                condition=models.Q(kind__in=KINDS), name="member_memories_kind_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(decay_class__in=DECAY_CLASSES),
                name="member_memories_decay_class_valid",
            ),
            models.CheckConstraint(
                condition=models.Q(source__in=SOURCES), name="member_memories_source_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(importance__gte=IMPORTANCE_MIN)
                & models.Q(importance__lte=IMPORTANCE_MAX),
                name="member_memories_importance_range",
            ),
            models.CheckConstraint(
                condition=models.Q(retired_reason__isnull=True)
                | models.Q(retired_reason__in=RETIRED_REASONS),
                name="member_memories_retired_reason_valid",
            ),
        ]

    def __str__(self) -> str:
        # Never the text: admin lists and log lines name the row, not what it says.
        return f"memory {self.id}"

    @property
    def shared(self) -> bool:
        return self.owner_user_id is None


OUTCOME_DONE = "done"
OUTCOME_FAILED = "failed"
OUTCOME_SKIPPED = "skipped"
OUTCOMES: tuple[str, ...] = (OUTCOME_DONE, OUTCOME_FAILED, OUTCOME_SKIPPED)
MAX_ATTEMPTS = 3


class MemoryConsolidation(models.Model):
    """One conversation record the consolidation job has read. `failed` with fewer than
    `MAX_ATTEMPTS` attempts is retried on the next run; anything else is never read again."""

    id = models.BigAutoField(primary_key=True)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    device_log = models.OneToOneField(
        "devicelogs.DeviceLog", on_delete=models.CASCADE, related_name="+"
    )
    outcome = models.TextField()
    attempts = models.IntegerField(default=1)
    memories_written = models.IntegerField(default=0)
    # Why it failed or was skipped, in words. Never transcript text.
    detail = models.TextField(blank=True, default="")
    processed_at = models.DateTimeField(db_default=Now())

    class Meta:
        db_table = "memory_consolidations"
        constraints = [
            models.CheckConstraint(
                condition=models.Q(outcome__in=OUTCOMES), name="memory_consolidations_outcome_valid"
            ),
        ]


# ---------------------------------------------------------------------------------------------
# The daily memory review's ledger (memory-review ticket 05). The review runs on the Claude
# worker on the Alienware; the engine hands it a snapshot (`GET review/context`), gates what it
# sends back (`POST review/changes`), and records both here. Private to the member like the
# memories themselves: `owner_user` is never null and always equals `member` (`OWNER_PATHS`).
# Nothing here stores transcript text (ruling 04): a change keeps a paraphrased `reason` and the
# ids of the conversation records it cites.
# ---------------------------------------------------------------------------------------------

REVIEW_CONTEXT_ONLY = "context_only"
REVIEW_OK = "ok"
REVIEW_FAILED = "failed"
REVIEW_OUTCOMES: tuple[str, ...] = (REVIEW_CONTEXT_ONLY, REVIEW_OK, REVIEW_FAILED)


class MemoryReview(models.Model):
    """One review run for one member: the snapshot it was judged on, and what came of it."""

    id = models.BigAutoField(primary_key=True)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    member = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    owner_user = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    # The worker task that ran it. SET_NULL: tasks are pruned at 30 days, the ledger is not.
    task = models.ForeignKey(
        "claude_session.ClaudeTask", null=True, blank=True, on_delete=models.SET_NULL,
        related_name="+",
    )
    context_id = models.UUIDField(default=uuid.uuid4, unique=True, editable=False)
    context_at = models.DateTimeField(db_default=Now())
    submitted_at = models.DateTimeField(null=True, blank=True)
    # `shadow` or `on`, as it applied to this run (the effective mode, after the guards).
    mode = models.TextField(default="shadow")
    machine = models.TextField(blank=True, default="")
    model = models.TextField(blank=True, default="")
    chars_in = models.IntegerField(default=0)
    chars_out = models.IntegerField(default=0)
    rows_seen = models.IntegerField(default=0)
    logs_read = models.IntegerField(default=0)
    # handle -> {"id": memory id, "updated_at": iso}; label -> device_log id; exact-text groups.
    # Ids and stamps only, never text, so a submit maps back to the snapshot it was judged on.
    handles = models.JSONField(default=dict, blank=True)
    logs = models.JSONField(default=dict, blank=True)
    code_groups = models.JSONField(default=list, blank=True)
    applied = models.IntegerField(default=0)
    proposed = models.IntegerField(default=0)
    refused = models.IntegerField(default=0)
    stale = models.IntegerField(default=0)
    counts = models.JSONField(default=dict, blank=True)
    # Token counts from the helper's stream-json, when the worker sent them. Numbers only.
    usage = models.JSONField(default=dict, blank=True)
    # The submit's answer, replayed unchanged for a repeated submit (idempotent).
    answer = models.JSONField(default=dict, blank=True)
    outcome = models.TextField(default=REVIEW_CONTEXT_ONLY)
    # Words only, never memory or transcript text.
    detail = models.TextField(blank=True, default="")

    class Meta:
        db_table = "memory_reviews"
        indexes = [
            models.Index(
                fields=["household", "member", "-context_at"], name="memory_reviews_member_idx"
            ),
        ]
        constraints = [
            models.CheckConstraint(
                condition=models.Q(outcome__in=REVIEW_OUTCOMES), name="memory_reviews_outcome_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(owner_user=models.F("member")),
                name="memory_reviews_private_to_its_member",
            ),
        ]

    def __str__(self) -> str:
        return f"memory review {self.id} ({self.outcome})"


ACTION_MERGE = "merge"
ACTION_CORRECT = "correct"
ACTION_EXPIRE = "expire"
ACTION_RELABEL = "relabel"
ACTION_RETIRE = "retire"
ACTIONS: tuple[str, ...] = (
    ACTION_MERGE, ACTION_CORRECT, ACTION_EXPIRE, ACTION_RELABEL, ACTION_RETIRE,
)

CHANGE_APPLIED = "applied"
CHANGE_PENDING = "pending"
CHANGE_ACCEPTED = "accepted"
CHANGE_DISMISSED = "dismissed"
CHANGE_STALE = "stale"
CHANGE_REVERTED = "reverted"
CHANGE_STATUSES: tuple[str, ...] = (
    CHANGE_APPLIED, CHANGE_PENDING, CHANGE_ACCEPTED, CHANGE_DISMISSED, CHANGE_STALE,
    CHANGE_REVERTED,
)
REASON_MAX_CHARS = 200


class MemoryReviewChange(models.Model):
    """One change a review applied or proposed. `proposed` holds the new text and labels of a
    pending change (gate-checked words the helper wrote, never a transcript quote)."""

    id = models.BigAutoField(primary_key=True)
    review = models.ForeignKey(MemoryReview, on_delete=models.CASCADE, related_name="changes")
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    member = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    owner_user = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    action = models.TextField()
    status = models.TextField()
    # True for the engine's own exact-text merge (ruling 03): no model judged it.
    by_code = models.BooleanField(default=False)
    # Memory ids and their `updated_at` as judged, for the staleness check.
    targets = models.JSONField(default=list)
    targets_updated_at = models.JSONField(default=list)
    result = models.ForeignKey(
        MemberMemory, null=True, blank=True, on_delete=models.SET_NULL, related_name="+"
    )
    proposed = models.JSONField(default=dict, blank=True)
    # What an applied change overwrote on a row it kept (a code merge's kept row's source).
    before = models.JSONField(default=dict, blank=True)
    reason = models.TextField(blank=True, default="")
    confidence = models.TextField(blank=True, default="")
    evidence_logs = models.JSONField(default=list, blank=True)
    gate = models.TextField(blank=True, default="")
    cluster = models.IntegerField(default=0)
    created_at = models.DateTimeField(db_default=Now())
    decided_at = models.DateTimeField(null=True, blank=True)
    decided_by = models.ForeignKey(
        "household.User", null=True, blank=True, on_delete=models.SET_NULL, related_name="+"
    )

    class Meta:
        db_table = "memory_review_changes"
        indexes = [
            models.Index(
                fields=["household", "member", "status"], name="memory_review_changes_idx"
            ),
        ]
        constraints = [
            models.CheckConstraint(
                condition=models.Q(action__in=ACTIONS), name="memory_review_changes_action_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(status__in=CHANGE_STATUSES),
                name="memory_review_changes_status_valid",
            ),
            models.CheckConstraint(
                condition=models.Q(owner_user=models.F("member")),
                name="memory_review_changes_private_to_its_member",
            ),
        ]

    def __str__(self) -> str:
        return f"memory review change {self.id} ({self.action}, {self.status})"


# Issue #450: who may say a turn came from them over REST. The web assistant's turns are the
# engine's own and would be written by the engine, never posted.
TURN_SOURCE_PHONE = "phone"
TURN_SOURCE_HEADUNIT = "headunit"
TURN_SOURCES: tuple[str, ...] = (TURN_SOURCE_PHONE, TURN_SOURCE_HEADUNIT)
# Generous for one spoken turn; a longer one keeps its end cut, not the turn refused.
TURN_TEXT_MAX_CHARS = 4000
TURN_SESSION_MAX_CHARS = 64


class ConversationTurn(models.Model):
    """`public.member_conversation_turns`: one finished turn, saved the moment it ends (#450).

    Kevin, 2026-11-25: a new chat asked "what did we talk about today?" knew nothing of a chat from
    minutes earlier, because a conversation reached the engine as a 3-minute log batch and memory
    only after the hourly job. This is the raw recent record, written per turn: the person's words
    and the reply that was spoken, tool turns included. It is not a memory and is never recalled
    as one; the hourly `consolidate_memories` job still distils long-term facts from the
    conversation records, unchanged.

    **What is never here** (CLAUDE.md section 7): a tool's arguments or result (only its name), the
    words of a turn that read third-party text or of the one right after it (each is a code-written
    topic stub instead, `member_memory.read_topics`, #549), a turn carrying the
    redaction marker, a turn that looks like it holds a vault identifier,
    and any part of a conversation in which a crisis phrase was heard (the whole
    session's turns are deleted, the ones said before it included: they are the same exchange).

    Private to the member who spoke it, like a memory review (`owner_user = member`, a check
    constraint and the ADR 0052 owner guard). One row per `(member, session, turn)`, so a client
    that retries a turn after a dropped reply rewrites the same row and never adds a second.
    """

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    member = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    owner_user = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    # The client's own id for one conversation (open to close), opaque here.
    session = models.TextField()
    # The turn's place in its conversation, counted by the client from 0.
    turn = models.IntegerField()
    source = models.TextField()
    user_text = models.TextField(blank=True, default="")
    assistant_text = models.TextField(blank=True, default="")
    # Names only, never arguments or results.
    tools = models.JSONField(default=list, blank=True)
    # When the turn ended, by the client's clock.
    spoken_at = models.DateTimeField()
    created_at = models.DateTimeField(db_default=Now())

    class Meta:
        db_table = "member_conversation_turns"
        indexes = [
            models.Index(
                fields=["household", "member", "-spoken_at"], name="member_turns_member_idx"
            ),
        ]
        constraints = [
            models.UniqueConstraint(
                fields=["member", "session", "turn"], name="member_turns_once_per_turn"
            ),
            models.CheckConstraint(
                condition=models.Q(source__in=TURN_SOURCES), name="member_turns_source_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(turn__gte=0), name="member_turns_turn_not_negative"
            ),
            models.CheckConstraint(
                condition=models.Q(owner_user=models.F("member")),
                name="member_turns_private_to_its_member",
            ),
        ]

    def __str__(self) -> str:
        return f"turn {self.turn} of {self.session}"


# Issue #451: how a conversation's summary came to be written. `closed` and `timeout` are the
# client's own word when it ends a chat (by hand, or the idle auto-close); `dropped` is a socket
# or session failure the client saw; `idle` is the engine's sweep for a chat whose end never
# arrived (the app was killed, the phone lost signal for good).
SUMMARY_ENDED_CLOSED = "closed"
SUMMARY_ENDED_TIMEOUT = "timeout"
SUMMARY_ENDED_DROPPED = "dropped"
SUMMARY_ENDED_IDLE = "idle"
SUMMARY_ENDED_BY: tuple[str, ...] = (
    SUMMARY_ENDED_CLOSED,
    SUMMARY_ENDED_TIMEOUT,
    SUMMARY_ENDED_DROPPED,
    SUMMARY_ENDED_IDLE,
)
SUMMARY_TEXT_MAX_CHARS = 1200


class ConversationSummary(models.Model):
    """`public.member_conversation_summaries`: a few sentences on one finished chat (issue #451).

    Kevin, 2026-11-25: past chats were not summarized; the hourly job writes up to five facts per
    record, never what was talked about. This row is written the moment a chat ends, by hand or
    by timeout, from that chat's saved turns (`ConversationTurn`): the topics, what was decided,
    anything promised. A new chat can read the last few (issue #452). It is not a memory and is
    never recalled as one.

    It is built only from turns, so nothing a turn row may not hold is here either (CLAUDE.md
    section 7), and the summary reads only the person's words and the replies of turns that called
    no tool, as consolidation does. Forgetting a conversation's turns deletes its summary too, and
    a crisis phrase forgets both.

    Private to the member who spoke, like a turn (`owner_user = member`, a check constraint and
    the ADR 0052 owner guard). One row per `(member, session)`: a chat that resumes and ends again
    rewrites its summary, never adds a second.
    """

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    member = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    owner_user = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    session = models.TextField()
    source = models.TextField()
    text = models.TextField()
    ended_by = models.TextField()
    # How many saved turns the summary read, so a chat that grew since is summarized again.
    turns_read = models.IntegerField()
    # The first and last turns' times, by the client's clock.
    started_at = models.DateTimeField()
    ended_at = models.DateTimeField()
    created_at = models.DateTimeField(db_default=Now())
    updated_at = models.DateTimeField(db_default=Now())

    class Meta:
        db_table = "member_conversation_summaries"
        indexes = [
            models.Index(
                fields=["household", "member", "-ended_at"], name="member_summaries_member_idx"
            ),
        ]
        constraints = [
            models.UniqueConstraint(
                fields=["member", "session"], name="member_summaries_once_per_session"
            ),
            models.CheckConstraint(
                condition=models.Q(source__in=TURN_SOURCES), name="member_summaries_source_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(ended_by__in=SUMMARY_ENDED_BY),
                name="member_summaries_ended_by_valid",
            ),
            models.CheckConstraint(
                condition=models.Q(owner_user=models.F("member")),
                name="member_summaries_private_to_its_member",
            ),
        ]

    def __str__(self) -> str:
        return f"summary of {self.session}"


# A per-conversation mark that outlives the conversation's turns: `forgotten` (a crisis forget,
# asked by the client or found by the engine) and `read_through` (the conversation read
# third-party text; no longer written since #549, which stores a read as a stub turn, and kept so
# the check constraint and old rows stay valid). Neither carries any words.
CONVERSATION_MARK_FORGOTTEN = "forgotten"
CONVERSATION_MARK_READ_THROUGH = "read_through"
CONVERSATION_MARKS: tuple[str, ...] = (CONVERSATION_MARK_FORGOTTEN, CONVERSATION_MARK_READ_THROUGH)


class MemberForgetCutoff(models.Model):
    """`public.member_forget_cutoffs`: per member, how far back a forget has already reached.

    A forget sets aside the unread conversation records the words may have come from, but a phone
    that was offline uploads a record long after, and by then its time of receipt is past every
    window. So the forget leaves one time per member, the newest forgotten row's date plus the
    slack, and the consolidation job sets aside any record that STARTED (its own clock) before it.
    Times only, never any words: it must not become a copy of what the forget removed. Private to
    its member (`owner_user = member`, a check constraint and the ADR 0052 owner guard).
    """

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    member = models.OneToOneField("household.User", on_delete=models.CASCADE, related_name="+")
    owner_user = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    cutoff = models.DateTimeField()
    updated_at = models.DateTimeField(db_default=Now())

    class Meta:
        db_table = "member_forget_cutoffs"
        constraints = [
            models.CheckConstraint(
                condition=models.Q(owner_user=models.F("member")),
                name="member_forget_cutoffs_private_to_its_member",
            ),
        ]


class ConversationMark(models.Model):
    """`public.member_conversation_marks`: what the engine must remember about a conversation
    whose turns it must not keep (CLAUDE.md section 7).

    Deleting a conversation's turns is not enough: a client that sends another turn of it later
    (one queued offline, or a client that does not know the rule) would start it again, and the
    summary sweep would write it up. So a forget leaves a `forgotten` mark and every later turn of
    that session is refused. (Until #549 a turn that read third-party text left a `read_through`
    mark and every later turn was refused; now a read is a stub row and only the next turn is a
    stub too, `member_memory.turns`.)

    Holds the session id and the kind, never any text. Private to its member like a turn
    (`owner_user = member`, a check constraint and the ADR 0052 owner guard).
    """

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    member = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    owner_user = models.ForeignKey("household.User", on_delete=models.CASCADE, related_name="+")
    session = models.TextField()
    kind = models.TextField()
    # A read (no longer written, #549): the turn that read. Null for a forget.
    turn = models.IntegerField(null=True, blank=True)
    created_at = models.DateTimeField(db_default=Now())

    class Meta:
        db_table = "member_conversation_marks"
        constraints = [
            models.UniqueConstraint(
                fields=["member", "session", "kind"], name="member_marks_once_per_kind"
            ),
            models.CheckConstraint(
                condition=models.Q(kind__in=CONVERSATION_MARKS), name="member_marks_kind_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(owner_user=models.F("member")),
                name="member_marks_private_to_its_member",
            ),
        ]

    def __str__(self) -> str:
        return f"{self.kind} mark on {self.session}"
