"""The Claude session tables (claude-session ticket 03, ADR 0067).

Alfred hands a task to Claude Code on one of Kevin's laptops; a worker there
claims it, runs it in a long-lived main session, and reports back. Four
tables, all in `public`, all born tenanted (`household` is an ordinary
foreign key, each table is in `household.tenancy.TENANT_TABLES`):

- `claude_machines`: one row per laptop worker, keyed by its spoken name
  ("Alienware", "work laptop"), unique per household ignoring case.
- `claude_tasks`: one row per request Kevin sent. Integer ids on purpose: the
  main session sees "[task 41] ...", and a uuid there would be noise.
- `claude_task_files`: files a task found (listed) and, on Kevin's yes, the
  bytes the worker uploaded. A `deliver: phone` task's HTML page is one of
  these rows too, requested at finish because asking for it was the yes
  (ticket 09). Bytes live in Postgres (`content`), like
  `device_logs.body_gz`, because Cloud Run's filesystem is ephemeral and the
  upload and the download land on different instances.
- `claude_code_sessions`: the interactive Claude Code sessions open on each
  machine, posted by hooks (ticket 06).

**Nothing here may put a request, summary or file name in a log.** That
includes Django admin's `LogEntry.object_repr`, which stores `str(obj)` on
every admin save, so every `__str__` below names ids and states only.

**The stored status is not the whole truth.** A running task past 30 minutes,
or on a machine silent for 10, is failed; a machine silent for 180 s is
offline (three 60 s beats, so one missed beat never flaps it). Both are computed at read time from the clock (`claude_session.state`),
never written, so nothing has to run on a schedule for them to be true.
"""

from __future__ import annotations

import uuid

from django.db import models
from django.db.models.functions import Lower, Now

# Task statuses. `needs_machine` and `cancel_requested` are the two the map's
# state list leaves implicit: the first is a create-time answer (unnamed, more
# than one machine online), the second is a running task Kevin cancelled that
# the worker has not stopped yet.
QUEUED = "queued"
NEEDS_MACHINE = "needs_machine"
RUNNING = "running"
CANCEL_REQUESTED = "cancel_requested"
DONE = "done"
FAILED = "failed"
NEEDS_CONFIRMATION = "needs_confirmation"
CANCELLED = "cancelled"
TASK_STATUSES: tuple[str, ...] = (
    QUEUED,
    NEEDS_MACHINE,
    RUNNING,
    CANCEL_REQUESTED,
    DONE,
    FAILED,
    NEEDS_CONFIRMATION,
    CANCELLED,
)
TERMINAL: frozenset[str] = frozenset({DONE, FAILED, NEEDS_CONFIRMATION, CANCELLED})
IN_FLIGHT: frozenset[str] = frozenset({RUNNING, CANCEL_REQUESTED})

ORIGIN_NAMED = "named"
ORIGIN_OFFERED = "offered"
# memory-review ticket 15: minted by the engine itself, the daily memory review being the only one.
ORIGIN_SCHEDULE = "schedule"
ORIGINS: tuple[str, ...] = (ORIGIN_NAMED, ORIGIN_OFFERED, ORIGIN_SCHEDULE)

# What a task is. `ask` is everything Kevin sends; `memory_review` is the one built-in kind the
# engine mints on the Alienware at most once a day (memory-review ticket 15, ADR 0067 amended).
# `workflow` is a named job from the machine's published catalog (worker-workflows ticket 03, ADR
# 0067 amended 2026-11-10): `workflow` names it, `params` holds Kevin's words after its alias.
KIND_ASK = "ask"
KIND_MEMORY_REVIEW = "memory_review"
KIND_WORKFLOW = "workflow"
TASK_KINDS: tuple[str, ...] = (KIND_ASK, KIND_MEMORY_REVIEW, KIND_WORKFLOW)

# Ruling 17 (Kevin 2026-11-01): naming his own email in the request is the yes
# for that one task. The phone sets this; the worker's `send_mail.py` mails the
# file from Alfred's Gmail on the laptop. The engine only carries the flag.
DELIVER_EMAIL_SELF = "email_self"
# HTML delivery (claude-session ticket 09, Kevin 2026-11-03): the task's result is
# a web page the worker uploads; the phone and the web desk open it through a
# short-lived signed link (`views.PageView`). Asking for it is the yes for that
# one page (ruling 8's "Kevin asked"). A `listed` machine never takes it.
DELIVER_PHONE = "phone"
# Files to phone (ADR 0080, Kevin 2026-11-09): the files Kevin named come to his phone and open
# there. Naming them in the request is the yes, so at finish every found file is requested at
# once, within FILES_MAX_COUNT and FILES_MAX_TOTAL_BYTES; past either (or when the find is not
# clearly what he asked for) the worker asks first. The bytes are deleted the moment the phone
# says it has them, and FILES_KEEP_HOURS after upload whatever happens. A `listed` machine never
# takes it. Not `phone`: that value was already the HTML page (ticket 09).
DELIVER_FILES = "files"
DELIVERIES: tuple[str, ...] = (DELIVER_EMAIL_SELF, DELIVER_PHONE, DELIVER_FILES)

# Ruling 5. `full`: every fixed drive, files may come back. `listed`: the repos
# folder only, summaries only, never a file.
SCOPE_FULL = "full"
SCOPE_LISTED = "listed"
SCOPES: tuple[str, ...] = (SCOPE_FULL, SCOPE_LISTED)

MACHINE_IDLE = "idle"
MACHINE_BUSY = "busy"
MACHINE_OFFLINE = "offline"
# A session state the status screen puts first: Claude is waiting on Kevin
# (the `Notification` hook, ticket 06).
SESSION_WAITING = "waiting"
REPORTED_MACHINE_STATES: tuple[str, ...] = (MACHINE_IDLE, MACHINE_BUSY)
SHOWN_MACHINE_STATES: tuple[str, ...] = (MACHINE_IDLE, MACHINE_BUSY, MACHINE_OFFLINE)
# What a worker may finish a task as. `cancelled` only from cancel_requested.
FINISH_STATUSES: tuple[str, ...] = (DONE, FAILED, NEEDS_CONFIRMATION, CANCELLED)

# The ticket's rules.
REQUEST_MAX_BYTES = 4 * 1024
SUMMARY_MAX_BYTES = 16 * 1024
PROGRESS_MAX_CHARS = 120
# Step history (Kevin 2026-11-03, "see how many sessions are running etc."):
# the last 20 distinct progress lines per task, each with when it arrived.
STEPS_MAX = 20
FILE_MAX_BYTES = 25 * 1024 * 1024
RETENTION_DAYS = 30
# A delivered page (ticket 09): HTML only, at most 5 MB, opened through a
# signed link that lives 10 minutes.
PAGE_MAX_BYTES = 5 * 1024 * 1024
PAGE_SUFFIXES: tuple[str, ...] = (".html", ".htm")
PAGE_LINK_SECONDS = 10 * 60
TITLE_MAX_CHARS = 200
# Files to phone (ADR 0080).
FILES_MAX_COUNT = 20
FILES_MAX_TOTAL_BYTES = 100 * 1024 * 1024
FILES_KEEP_HOURS = 24
OFFLINE_AFTER_SECONDS = 180
TASK_CAP_MINUTES = 30
SILENT_FAIL_MINUTES = 10
# The Claude hub's thread (claude-hub-1123 slice S1). A session id as the hooks report it
# (`ClaudeCodeSession.session_id`, a uuid today), and the exact message Kevin approved. The text
# cap is the WORKER's own `sessions.TEXT_MAX` of 2000 characters measured in bytes, because 2000
# non-ASCII characters are up to 8 KB of UTF-8: a smaller cap here would refuse the whole finish
# and leave the task hanging to TASK_CAP_MINUTES.
SESSION_ID_MAX_CHARS = 200
SESSION_TEXT_MAX_BYTES = 8 * 1024
# Worker workflows (ticket 03): Kevin's words after the matched alias.
PARAMS_MAX_CHARS = 500


class ClaudeMachine(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    # The spoken name: "Alienware", "work laptop".
    name = models.TextField()
    hostname = models.TextField(blank=True, default="")
    scope = models.TextField(default=SCOPE_LISTED)
    # What the worker last said: idle or busy. Offline is never stored.
    reported_state = models.TextField(default=MACHINE_IDLE)
    claude_version = models.TextField(blank=True, default="")
    # memory-review ticket 15: seconds since Windows last saw keyboard or mouse input, and whether
    # the laptop is on mains, as the last heartbeat said. Null from a worker that sends neither
    # (treated as not idle, so a review then waits for the 36 hour rule).
    input_idle_s = models.IntegerField(null=True, blank=True)
    on_mains = models.BooleanField(null=True, blank=True)
    # Whether this machine's worker can send mail (its config has Alfred's mail account and
    # Kevin's address), as the last heartbeat said. Null from a worker that predates the field:
    # unknown, so `email_self` is kept as asked. False: `claude_session.delivery` sends the result
    # to the phone instead (2026-11-22: mail was chosen on a laptop that cannot send).
    can_mail = models.BooleanField(null=True, blank=True)
    # Null for a machine only a session hook has ever reported: a hook binds the machine (`token`
    # below) but is no proof of life, so such a machine reads as offline until a heartbeat.
    last_seen_at = models.DateTimeField(null=True, blank=True)
    created_at = models.DateTimeField(db_default=Now())
    # memory-and-vault map decision G: the device token whose worker speaks for this machine.
    # Memory and the ID vault read it to tell a worker's token from a phone's
    # (`claude_session.tokens`), and `claude_session.fences` rule 2 reads it as the machine's
    # owner. Set by every heartbeat, and by the first session hook of a machine nothing has bound
    # yet; neither ever moves an existing binding. SET_NULL: revoking or deleting the token leaves
    # the machine row, bound to nobody.
    token = models.ForeignKey(
        "household.DeviceToken", null=True, blank=True, on_delete=models.SET_NULL,
        related_name="claude_machines",
    )
    # Worker workflows (ticket 03): the catalog this machine's worker last published, in
    # `claude_session.workflows.clean_entry` shape plus `seen_at`. Derived, never authored here:
    # the laptop holds the skills (ruling R1). `workflows_hash` is the worker's own hash of what it
    # sent, echoed so it resends only on a change; blank until a worker that knows workflows beats.
    workflows = models.JSONField(default=list, blank=True)
    workflows_hash = models.TextField(blank=True, default="")
    workflows_at = models.DateTimeField(null=True, blank=True)
    # Laptop health (2026-11-10, `claude_session/health.py`): the latest snapshot the worker sent
    # (`health.FIELDS`, nulls for unknown readings), when, one point every 10 minutes for 7 days
    # (`[epoch, cpu_c, gpu_c, ram_used_pct, disk_free_gb]`), and the alert rules' state. All null
    # or empty for a worker that sends no snapshot (the work laptop, or one from before this).
    health = models.JSONField(null=True, blank=True)
    health_at = models.DateTimeField(null=True, blank=True)
    health_history = models.JSONField(default=list, blank=True)
    health_alerts = models.JSONField(default=dict, blank=True)

    class Meta:
        db_table = "claude_machines"
        constraints = [
            models.UniqueConstraint(
                "household", Lower("name"), name="claude_machines_household_name_uniq"
            ),
            models.CheckConstraint(
                condition=models.Q(scope__in=SCOPES), name="claude_machines_scope_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(reported_state__in=REPORTED_MACHINE_STATES),
                name="claude_machines_state_valid",
            ),
        ]

    def __str__(self) -> str:
        return f"machine {self.id} ({self.scope})"


class ClaudeTask(models.Model):
    id = models.BigAutoField(primary_key=True)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    user = models.ForeignKey(
        "household.User", null=True, blank=True, on_delete=models.SET_NULL, related_name="+"
    )
    # Null while unaddressed: unnamed, and no single machine was online.
    machine = models.ForeignKey(
        ClaudeMachine, null=True, blank=True, on_delete=models.SET_NULL, related_name="tasks"
    )
    # A follow-up ("now email it to me") names the task it continues (ruling 10).
    parent = models.ForeignKey(
        "self", null=True, blank=True, on_delete=models.SET_NULL, related_name="+"
    )
    origin = models.TextField()
    kind = models.TextField(default=KIND_ASK)
    # Worker workflows (ticket 03): the workflow's name when kind is `workflow`, else null; and the
    # words Kevin said after its alias ("from this morning"), at most PARAMS_MAX_CHARS.
    workflow = models.TextField(null=True, blank=True)
    params = models.TextField(null=True, blank=True)
    deliver = models.TextField(null=True, blank=True)
    # The engine itself settled this task to `files` (a page or no delivery asked for a made file,
    # `claude_session.delivery`): only files in its own work folder go to the phone. Null on
    # every older row and on a task the client sent as `files`.
    made_only = models.BooleanField(null=True, blank=True)
    # True only on a follow-up that is Kevin's yes to a `needs_confirmation`
    # parent. The worker unlocks the asked ask-list step only when it is set.
    confirms = models.BooleanField(default=False)
    request = models.TextField()
    status = models.TextField(default=QUEUED)
    summary = models.TextField(null=True, blank=True)
    question = models.TextField(null=True, blank=True)
    turns = models.IntegerField(null=True, blank=True)
    duration_ms = models.BigIntegerField(null=True, blank=True)
    # The helper's current step while it runs ("reading Downloads"), from the
    # heartbeat (Kevin 2026-11-01, "yes to status extras"). Cleared on finish.
    progress = models.TextField(null=True, blank=True)
    progress_at = models.DateTimeField(null=True, blank=True)
    # The step history: `[{"at": iso8601, "text": "..."}]`, oldest first, at
    # most STEPS_MAX, appended from the same heartbeat field as `progress`
    # when the text changes (`views._store_progress`). Unlike `progress` it is
    # KEPT when the task finishes, so the screen can show how it got there.
    # Never kept for a `listed` machine (ruling 5's posture, the same as
    # `last_prompt_summary`): the work laptop sends summaries only. A column on
    # the task rather than its own table, so it is tenanted, pruned and
    # deleted exactly with the row it belongs to.
    steps = models.JSONField(default=list, blank=True)
    # The Claude hub's thread (claude-hub-1123 slice S1). `session_id` is the Claude Code session
    # this task is ABOUT, so the phone can draw one session's messages as a thread without
    # re-deriving the target by parsing the card's question prose. Set by the phone at create and
    # inherited by a follow-up from its parent; the worker may also name it at finish, for a card
    # Alfred drafted where the phone never knew the target. `session_text` is the exact message
    # Kevin approved, written at finish from the worker's hash-pinned plan, so the thread draws
    # HIS words rather than a re-reading of them. Blank and null respectively on every task that
    # is not about a session, which is nearly all of them.
    #
    # Columns on the task, not a new table, for the reason `steps` already records above: tenancy
    # (`household.tenancy.TENANT_TABLES`), the 30 day prune and the no-log `__str__` come free.
    # `db_default` too, for the same reason `ClaudeCodeSession.name` has one: the engine revision
    # still serving during a rollout inserts rows without naming the column.
    session_id = models.TextField(blank=True, default="", db_default="")
    session_text = models.TextField(null=True, blank=True)
    created_at = models.DateTimeField(db_default=Now())
    started_at = models.DateTimeField(null=True, blank=True)
    finished_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        db_table = "claude_tasks"
        indexes = [
            models.Index(
                fields=["household", "-created_at"], name="claude_tasks_household_created"
            ),
            models.Index(fields=["household", "status"], name="claude_tasks_household_status"),
            # One thread's read: `?session=<id>` newest first (views.TaskListCreateView.get).
            models.Index(
                fields=["household", "session_id", "-created_at"], name="claude_tasks_session"
            ),
        ]
        constraints = [
            models.CheckConstraint(
                condition=models.Q(status__in=TASK_STATUSES), name="claude_tasks_status_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(origin__in=ORIGINS), name="claude_tasks_origin_valid"
            ),
            models.CheckConstraint(
                condition=models.Q(deliver__isnull=True) | models.Q(deliver__in=DELIVERIES),
                name="claude_tasks_deliver_valid",
            ),
            models.CheckConstraint(
                condition=models.Q(kind__in=TASK_KINDS), name="claude_tasks_kind_valid"
            ),
            models.CheckConstraint(
                condition=~models.Q(kind=KIND_WORKFLOW)
                | (models.Q(workflow__isnull=False) & ~models.Q(workflow="")),
                name="claude_tasks_workflow_named",
            ),
        ]

    def __str__(self) -> str:
        return f"task {self.id} ({self.status})"


class ClaudeTaskFile(models.Model):
    id = models.BigAutoField(primary_key=True)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    task = models.ForeignKey(ClaudeTask, on_delete=models.CASCADE, related_name="files")
    # The path on the laptop, as the helper reported it. Only the worker reads it back.
    path = models.TextField()
    name = models.TextField()
    size = models.BigIntegerField(null=True, blank=True)
    # Set when Kevin said yes to "want it on your phone?" (send-file).
    requested_at = models.DateTimeField(null=True, blank=True)
    uploaded_at = models.DateTimeField(null=True, blank=True)
    content = models.BinaryField(null=True, blank=True)
    content_type = models.TextField(blank=True, default="")
    # A delivered page's <title>, read at upload (ticket 09). Blank otherwise.
    title = models.TextField(blank=True, default="")
    # Files to phone (ADR 0080): where the bytes sit when they are in the private bucket
    # (`claude_session.storage`), an opaque key that never carries the file's name. Blank when
    # they are in `content`, or gone.
    storage_key = models.TextField(blank=True, default="")
    # When the requesting member's phone said it had the file; its stored bytes are deleted then.
    received_at = models.DateTimeField(null=True, blank=True)
    # When the stored bytes were deleted (received, or FILES_KEEP_HOURS passed). The row stays,
    # with its name and size, for the task's 30 days.
    purged_at = models.DateTimeField(null=True, blank=True)
    created_at = models.DateTimeField(db_default=Now())

    class Meta:
        db_table = "claude_task_files"
        indexes = [models.Index(fields=["household", "task"], name="claude_task_files_task")]

    def __str__(self) -> str:
        return f"file {self.id} of task {self.task_id}"

    @property
    def is_page(self) -> bool:
        """A delivered page: an HTML file of a `deliver: phone` task."""
        return self.name.lower().endswith(PAGE_SUFFIXES)


class ClaudeCodeSession(models.Model):
    id = models.BigAutoField(primary_key=True)
    household = models.ForeignKey("household.Household", on_delete=models.PROTECT, related_name="+")
    machine = models.ForeignKey(ClaudeMachine, on_delete=models.CASCADE, related_name="sessions")
    session_id = models.TextField()
    project = models.TextField(blank=True, default="")
    state = models.TextField()
    # Never stored for a `listed` machine (ruling 5): the view drops it.
    last_prompt_summary = models.TextField(null=True, blank=True)
    # The session's own name (`/rename`, `--name`), from a `full` machine only; blank when unknown.
    # A report without one keeps the stored name (alfred-sessions 1122).
    # db_default too: the engine revision still serving during a rollout inserts rows without it.
    name = models.TextField(blank=True, default="", db_default="")
    # When this waiting episode began: set on the change INTO `waiting`, cleared on any other
    # state. The Notification hook repeats `waiting`, so this, not each report, keys an alert.
    waiting_since = models.DateTimeField(null=True, blank=True)
    # The laptop's clock, as sent. Ordering and retention use last_seen_at.
    reported_at = models.DateTimeField(null=True, blank=True)
    last_seen_at = models.DateTimeField()

    class Meta:
        db_table = "claude_code_sessions"
        constraints = [
            models.UniqueConstraint(
                fields=("household", "machine", "session_id"),
                name="claude_code_sessions_uniq",
            ),
        ]

    def __str__(self) -> str:
        return f"session row {self.id} ({self.state})"
