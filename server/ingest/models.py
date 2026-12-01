"""`ingest_runs`: one row per attempt of one scheduled pipeline for one household
(backend-etl ticket 01).

Every pipeline in the backend-etl map is a management command wrapped by
`ingest.jobs.run_job`, and this is what that wrapper writes. It is the
evidence behind `GET /api/freshness`: a surface that says "Canvas last synced 3
hours ago" is reading the newest `ok` row here, never a timestamp a job chose
to report about itself.

**Physically in `public`, like `checklists`, and for the same reason.** It is
household data (ADR 0045: every data row belongs to one household, and this one
says what happened to a household's feeds), it is in
`household.tenancy.TENANT_TABLES`, and `tests/test_tenancy.py` asserts that
every `public` table carrying `household_id` is on that list and vice versa.
`migrations/0001_initial.py` uses the same temporary `search_path` swap
`checklists/migrations/0001_initial.py` documents.

**`outcome` is NULL while a run is in progress.** `run_job` writes the row
before calling the job and fills `outcome` and `finished_at` after, so a run
that is killed mid-flight (container OOM, Cloud Run timeout) stays visible as a
row that started and never finished, rather than leaving no trace at all.
"""
from __future__ import annotations

import uuid

from django.db import models
from django.db.models.functions import Now


class Source(models.TextChoices):
    """Every pipeline the backend-etl map names. `heartbeat` is not a data
    feed: it only proves the scheduler fires (ticket 01's own crontab line)."""

    CANVAS = "canvas", "Canvas"
    WEBASSIGN = "webassign", "WebAssign"
    DRIVE_STATEMENTS = "drive_statements", "Drive statements"
    BACKUP = "backup", "Backup"
    OBD_ROLLUP = "obd_rollup", "OBD roll-up"
    HEARTBEAT = "heartbeat", "Heartbeat"
    # web-revamp ticket 15: not a feed either; one row per household per run
    # of `manage.py push_dispatch`, so a stalled sender shows as stale.
    PUSH = "push", "Notifications"
    # ADR 0057: the bank's own transaction feed (Plaid), `manage.py plaid_sync`.
    PLAID = "plaid", "Bank connection"
    # ai-upgrade ticket 02: `manage.py morning_brief`. Not a feed: one row per
    # household per BUILD (the 05:00 build or a Refresh), so freshness can say
    # when the brief was last built.
    BRIEF = "brief", "Daily brief"
    # 2026-11-09: `manage.py consolidate_memories`, hourly. Not a feed: one row
    # per household per run, so a cron that never fires or a model that keeps
    # failing shows as stale instead of silently writing no memories.
    MEMORY = "memory", "Memory from conversations"


class Outcome(models.TextChoices):
    OK = "ok", "OK"
    FAILED = "failed", "Failed"
    # The upstream refused the saved session. Distinct from `failed` because
    # the fix is a person logging in again (map ruling 2), not the next run.
    NEEDS_LOGIN = "needs_login", "Needs login"
    # Another run of the same source for the same household held the lock.
    SKIPPED_LOCKED = "skipped_locked", "Skipped, already running"
    # The household has not configured this source. A stranger's clone without
    # Canvas records this, quietly, rather than crashing or recording `failed`.
    SKIPPED = "skipped", "Skipped, not set up"


class EgressDay(models.Model):
    """Estimated bytes the engine pulled from the database, per UTC day and per source (an HTTP
    route or a job). Counts only, never a row. ENGINE-WIDE, not a household's
    (`household.tenancy.ENGINE_WIDE_TABLES`). See `ingest/egress.py`."""

    day = models.DateField()
    label = models.TextField()
    bytes = models.BigIntegerField(default=0)
    queries = models.BigIntegerField(default=0)

    class Meta:
        db_table = "egress_day"
        constraints = [
            models.UniqueConstraint(fields=["day", "label"], name="egress_day_day_label_unique"),
        ]


class IngestRun(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    household = models.ForeignKey(
        "household.Household", on_delete=models.PROTECT, related_name="+"
    )
    source = models.TextField(choices=Source.choices)
    started_at = models.DateTimeField(db_default=Now())
    finished_at = models.DateTimeField(null=True, blank=True)
    outcome = models.TextField(choices=Outcome.choices, null=True, blank=True)
    rows_written = models.PositiveIntegerField(default=0)
    rows_unchanged = models.PositiveIntegerField(default=0)
    # Source-defined: a Canvas `updated_since`, a Drive page token, the last
    # file id seen. Opaque to everything but the job that wrote it.
    watermark = models.TextField(null=True, blank=True)
    # Never a secret. `ingest.jobs.scrub` runs over every message before it is
    # stored, because this column is served to every member by /api/freshness.
    error = models.TextField(null=True, blank=True)

    class Meta:
        db_table = "ingest_runs"
        indexes = [
            models.Index(
                fields=["household", "source", "-started_at"],
                name="ingest_runs_hh_src_start_idx",
            ),
        ]
        constraints = [
            # Section 7: an integrity rule that must hold even if Django has a
            # bug is SQL. `choices=` alone is validation Django only runs in a
            # form or serializer, never on `save()`.
            models.CheckConstraint(
                condition=models.Q(source__in=Source.values),
                name="ingest_runs_source_valid",
            ),
            models.CheckConstraint(
                condition=models.Q(outcome__isnull=True) | models.Q(outcome__in=Outcome.values),
                name="ingest_runs_outcome_valid",
            ),
        ]

    def __str__(self) -> str:
        return f"{self.source} {self.outcome or 'running'} @ {self.started_at}"


# =============================================================================
# The session vault (backend-etl ticket 02)
# =============================================================================


class SessionSource(models.TextChoices):
    """The upstreams a person hands a session to, one row each per household.

    Not `Source`: that enum names PIPELINES, and two pipelines (`backup`,
    `drive_statements`) share the one `drive` credential (map ruling 4).

    **`bofa` is deliberately absent and must stay absent** (map ruling 7,
    ticket 09): a BofA session never leaves Kevin's laptop. The PUT route
    refuses it by name, and the check constraint below refuses it again in
    SQL, so a bug in the view still cannot store one.
    """

    CANVAS = "canvas", "Canvas"
    WEBASSIGN = "webassign", "WebAssign"
    DRIVE = "drive", "Google Drive"


class CredentialKind(models.TextChoices):
    # A browser's cookies for one site, captured after a person logged in by
    # hand (Canvas, WebAssign). Never a password: none is ever asked for.
    COOKIE_JAR = "cookie_jar", "Cookie jar"
    # A Google installed-app OAuth refresh token plus the household's own
    # client id and secret, which the server needs to redeem it.
    OAUTH_REFRESH = "oauth_refresh", "OAuth refresh token"


# The script a person runs on their laptop to hand a session over. Named once:
# the freshness sentence and every vault message point at it. The sentence
# carries no trailing full stop after it, so a copied command is runnable.
LOGIN_SCRIPT = "tools/connect_session.py"

# Which saved session each pipeline runs on. A pipeline absent here needs no
# login (`heartbeat`, `obd_rollup`), so its freshness sentence never tells a
# person to run the login script.
SESSION_FOR_SOURCE: dict[str, str] = {
    Source.CANVAS: SessionSource.CANVAS,
    Source.WEBASSIGN: SessionSource.WEBASSIGN,
    Source.DRIVE_STATEMENTS: SessionSource.DRIVE,
    Source.BACKUP: SessionSource.DRIVE,
}


# The kind is decided by the source, never by the caller: a client cannot
# store a cookie jar under `drive` and have a job misread it.
KIND_FOR_SOURCE: dict[str, str] = {
    SessionSource.CANVAS: CredentialKind.COOKIE_JAR,
    SessionSource.WEBASSIGN: CredentialKind.COOKIE_JAR,
    SessionSource.DRIVE: CredentialKind.OAUTH_REFRESH,
}


class SourceCredential(models.Model):
    """One saved session for one upstream, for one household.

    `ciphertext` is a Fernet token over the JSON secret, under
    `LEGION_VAULT_KEY` (`ingest/vault.py`). Nothing else on this row is
    secret, and nothing that is secret is anywhere else on it: `config` holds
    what a job needs to know that is safe to show a member (the Canvas base
    URL, the Drive folder id), and it is served by `GET` as it is.

    **In `public`, like `ingest_runs`**, for the same reason and by the same
    migration pattern: it belongs to a household, so it is in
    `household.tenancy.TENANT_TABLES` and the tenancy tests hold it to that.
    A row here readable by anything with `public` access (the read-only
    role, a backup dump) exposes only ciphertext; the key lives in the
    environment, never in the database.
    """

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    household = models.ForeignKey(
        "household.Household", on_delete=models.PROTECT, related_name="+"
    )
    source = models.TextField(choices=SessionSource.choices)
    kind = models.TextField(choices=CredentialKind.choices)
    ciphertext = models.BinaryField()
    captured_at = models.DateTimeField()
    # The earliest expiry the captured cookies declared, if any did. A hint,
    # not a promise: servers end sessions early all the time.
    expires_hint = models.DateTimeField(null=True, blank=True)
    # Set when an upstream refused this session (401/403 or a login
    # redirect); cleared when a person hands over a fresh one.
    invalid_since = models.DateTimeField(null=True, blank=True)
    # ADR 0052 (web-revamp ticket 06): the member who handed this session
    # over. Canvas rows the poller inserts are private to them. Backfilled to
    # the household's one owner by `0011_source_credentials_user`; null when
    # that was ambiguous, and then the poller inserts shared rows. Never
    # served (`ingest/sessions.py` builds its body by hand).
    user = models.ForeignKey(
        "household.User", null=True, blank=True, on_delete=models.SET_NULL, related_name="+"
    )
    config = models.JSONField(default=dict, blank=True)

    class Meta:
        db_table = "source_credentials"
        constraints = [
            models.UniqueConstraint(
                fields=["household", "source"], name="source_credentials_hh_source_uniq"
            ),
            models.CheckConstraint(
                condition=models.Q(source__in=SessionSource.values),
                name="source_credentials_source_valid",
            ),
            models.CheckConstraint(
                condition=models.Q(kind__in=CredentialKind.values),
                name="source_credentials_kind_valid",
            ),
            # KIND_FOR_SOURCE, again in SQL (section 7).
            models.CheckConstraint(
                condition=(
                    models.Q(
                        source__in=[SessionSource.CANVAS, SessionSource.WEBASSIGN],
                        kind=CredentialKind.COOKIE_JAR,
                    )
                    | models.Q(source=SessionSource.DRIVE, kind=CredentialKind.OAUTH_REFRESH)
                ),
                name="source_credentials_kind_matches_source",
            ),
        ]

    def __str__(self) -> str:
        return f"{self.source} session ({self.kind})"


# =============================================================================
# The bank connection (ADR 0057)
# =============================================================================


class PlaidItem(models.Model):
    """One household's link to its bank through Plaid: an "Item" in Plaid's
    words, one login at one institution covering the accounts picked there.

    **One per household, by unique constraint.** Plaid's free Trial plan allows
    10 Items per Plaid team for its LIFETIME, and removing one never frees the
    slot (`.scratch/backend-etl/research/plaid-bofa-2026-10.md` section 1). So
    this engine never links a second Item for a household and never removes
    one: a broken connection is repaired in Plaid's update mode, which keeps
    the same access token and spends no slot.

    **The access token is sealed by the session vault** (`ingest/vault.py`:
    Fernet under `LEGION_VAULT_KEY`), the same machinery `source_credentials`
    uses, and it is never served: every response that describes this row is
    built by hand in `ingest/plaid_views.py`. Losing it loses the slot for good,
    which is why it is stored and never re-linked.

    In `public`, born tenanted like `ingest_runs`, and in
    `household.tenancy.TENANT_TABLES`.
    """

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    household = models.ForeignKey(
        "household.Household", on_delete=models.PROTECT, related_name="+"
    )
    # Plaid's own id for the Item. Not secret.
    item_id = models.TextField()
    # `vault.seal({"access_token": ...})`. Never served, never logged.
    access_token_ciphertext = models.BinaryField()
    institution_id = models.TextField(null=True, blank=True)
    institution_name = models.TextField(null=True, blank=True)
    # The accounts Plaid reports for this Item, as of the last sync:
    # [{"account_id", "mask", "name", "official_name", "type", "subtype"}].
    accounts = models.JSONField(default=list, blank=True)
    # `/transactions/sync`'s `next_cursor` after the last APPLIED sync. Null
    # before the first one. Saved in the same transaction as the rows it read.
    cursor = models.TextField(null=True, blank=True)
    # `/item/get`'s `consent_expiration_time` (BofA: 12 months after consent).
    consent_expires_at = models.DateTimeField(null=True, blank=True)
    # `/item/get`'s `item.error.error_code` at the last check, if any.
    error_code = models.TextField(null=True, blank=True)
    # Set when Plaid said the bank wants the person to sign in again
    # (ITEM_LOGIN_REQUIRED, PENDING_DISCONNECT and kin); cleared by the first
    # sync that succeeds afterwards. Keeps the FIRST time.
    needs_sign_in_since = models.DateTimeField(null=True, blank=True)
    linked_by = models.ForeignKey(
        "household.User", null=True, blank=True, on_delete=models.SET_NULL, related_name="+"
    )
    created_at = models.DateTimeField(db_default=Now())
    last_synced_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        db_table = "plaid_items"
        constraints = [
            models.UniqueConstraint(fields=["household"], name="plaid_items_one_per_household"),
            models.UniqueConstraint(fields=["item_id"], name="plaid_items_item_id_uniq"),
        ]

    def __str__(self) -> str:
        return f"Plaid item {self.item_id} ({self.institution_name or 'unknown bank'})"
