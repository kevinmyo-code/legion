"""Hybrid recall's embeddings (#272, memory-and-vault ticket 07, map decision A's next step).

Recall used to match words only, so "where do I work out" missed "Kevin's gym is on Main Street".
Each memory now also carries an embedding of its text, and recall compares the query's embedding
with it (`scoring.semantic`). Words stay the fallback: with no key, a failed call, or a row not yet
embedded, recall is exactly the lexical recall it was.

**The model.** `gemini-embedding-2` on the household's own `LEGION_GEMINI_KEY`, the key the
engine already uses for consolidation and summaries, at 768 dimensions (one of the model's
recommended sizes; it normalises truncated vectors itself, and `_unit` normalises again so a
change there cannot skew a score). The model takes no `task_type`; the embeddings page (read
2026-11-29) asks for a prefix instead: `task: search result | query: ...` for a query and
`title: none | text: ...` for a stored memory.

**Cost, an ESTIMATE.** $0.20 per million input tokens (repo research note
`.scratch/hands-and-senses/research/16-vault-retrieval.md`, traced 2026-08-16). A memory is at
most 500 characters, about 125 tokens; a spoken query about 15. A thousand new memories and
three thousand recalls in a month come to about 170,000 tokens, roughly three and a half cents.
Each call is an `llm_usage` row (`feature` `memory_embed`) with that estimate, so the Usage
screen shows the real figure.

**Storage.** `member_memories.embedding` holds the vector as `real[]` (the ticket's column, 3 KB
on disk at 768 dimensions) and `embedding_model` the tag `gemini-embedding-2:768`. A vector is
only ever compared with a query embedded under the same tag; a model or size change leaves every row
"not embedded" until the sweep re-embeds it. No pgvector: the ticket adds it only where the
database offers the `vector` extension, and neither the deploy's stock `postgres:16` nor the CI
cluster does (ADR 0075). The dot product is plain SQL over `real[]` instead (`cosines_in_db`), so
a recall moves one number per scanned row off the database, not 768 floats (egress, #504).

**The switch.** Embeddings are OFF unless `LEGION_MEMORY_EMBEDDINGS` is set on (blind review
2026-12-01: the 0.65 floor in `scoring.py` is uncalibrated). Off, no embedding call is made
(recall, saves, the sweep), no vector column is read, and recall is word matching only, without
taking the Gemini key from consolidation and summaries.

**When a row is embedded.** A save through `service.create`, or a text change through
`service.update`, is embedded once its transaction has committed (`embed_on_commit`), never inside
it: a "remember that" runs in a tool's database transaction, and a slow network there could roll
the memory back (blind review, 2026-11-29). That call has a hard total of
`WRITE_TIMEOUT_SECONDS`, inside a tool never more than the time the tool has left less
`DEADLINE_MARGIN_SECONDS`, and is skipped while cooling down; a miss costs nothing but the vector.
Every other writer (the consolidation job, the memory review, the one-time import) leaves the
column empty, and `sweep` fills it and any miss: the hourly `consolidate_memories` run calls it for
each household, and `manage.py embed_memories` runs it on demand (the backfill for rows written
before this ticket).

**The query's wait is a hard total.** The call runs on a small thread pool and recall waits at
most `QUERY_TIMEOUT_SECONDS` (less inside a tool's deadline) for it, DNS included, then goes
lexical; any failure at all, of any type, is the lexical recall it was. A failure or an overrun
also skips the query embedding for `COOLDOWN_SECONDS`, so a bad network costs one recall its
wait, not every recall.

**What is sent to Google.** Only the memory's own text, or the query, with the prefix. Nothing is
logged: a failure records its type, never the text or the key, and the key goes in a header.

`_transport` is replaced in every test (`tests/conftest.py`), so no test reaches Google.
"""

from __future__ import annotations

import concurrent.futures
import functools
import json
import logging
import math
import threading
import time
import urllib.error
import urllib.request
from array import array
from collections.abc import Sequence
from dataclasses import dataclass

from ingest.drive import _OPENER, Response, Transport
from ingest.statements import gemini_key
from legion import deadline

logger = logging.getLogger(__name__)

MODEL = "gemini-embedding-2"
DIMENSIONS = 768
MODEL_TAG = f"{MODEL}:{DIMENSIONS}"
_BASE = f"https://generativelanguage.googleapis.com/v1beta/models/{MODEL}"
EMBED_URL = f"{_BASE}:embedContent"
BATCH_URL = f"{_BASE}:batchEmbedContents"
FEATURE = "memory_embed"

# A recall is on a voice turn: the query's embedding gets this long, then recall goes lexical.
QUERY_TIMEOUT_SECONDS = 2.0
# The sweep is a job, not a request.
SWEEP_TIMEOUT_SECONDS = 30.0
# Inside a tool's deadline (`legion.deadline`), an embedding call leaves at least this much of the
# time for the database work after it, and is not started with less than `MIN_CALL_SECONDS`.
DEADLINE_MARGIN_SECONDS = 1.5
MIN_CALL_SECONDS = 0.3
# After a call fails or overruns, recall skips the query embedding for this long, so a bad
# network costs one recall its wait, not every recall (blind review, 2026-11-29).
COOLDOWN_SECONDS = 300.0
# A row whose own vector came back unusable, inside an otherwise good answer, is marked with this
# tag (and no vector) so the sweep does not send it again every hour. A text change clears the
# tag, and a model change makes it stale, so either is tried again (blind review, 2026-11-29).
UNUSABLE_TAG = f"unusable:{MODEL_TAG}"
# A save waits at most this for its row's embedding, after its commit; the sweep catches a miss.
WRITE_TIMEOUT_SECONDS = 1.5
# Texts per batchEmbedContents call, and rows per household per sweep.
BATCH_SIZE = 100
SWEEP_LIMIT = 1000

# $0.20 / 1M input tokens is 0.2 micro-dollars a token; tokens are estimated at four characters.
MICRO_USD_PER_TOKEN = 0.2
CHARS_PER_TOKEN = 4


def query_text(query: str) -> str:
    return f"task: search result | query: {query}"


def document_text(text: str) -> str:
    return f"title: none | text: {text}"


def _transport(
    method: str,
    url: str,
    headers: dict[str, str],
    body: bytes | None,
    timeout: float = QUERY_TIMEOUT_SECONDS,
) -> Response:
    request = urllib.request.Request(url, data=body, method=method, headers=headers)
    # `deadline.cap`: inside a tool, never longer than the time the tool has left.
    with _OPENER.open(request, timeout=deadline.cap(timeout)) as reply:
        return Response(reply.status, dict(reply.headers.items()), reply.read())


def budget(timeout: float) -> float | None:
    """The seconds an embedding call may take here, or None when there is no time for one: the
    caller's own timeout, less the margin the tool's remaining work needs."""
    left = deadline.remaining()
    if left is not None:
        timeout = min(timeout, left - DEADLINE_MARGIN_SECONDS)
    return timeout if timeout >= MIN_CALL_SECONDS else None


def enabled() -> bool:
    """True only when the operator switched embeddings on (`LEGION_MEMORY_EMBEDDINGS`)."""
    from django.conf import settings

    return getattr(settings, "LEGION_MEMORY_EMBEDDINGS", False)


_cooldown_until = 0.0
_cooldown_lock = threading.Lock()


def cooling_down() -> bool:
    return time.monotonic() < _cooldown_until


def _trip() -> None:
    global _cooldown_until
    with _cooldown_lock:
        _cooldown_until = time.monotonic() + COOLDOWN_SECONDS


def reset_cooldown() -> None:
    """Tests, and nothing else."""
    global _cooldown_until
    with _cooldown_lock:
        _cooldown_until = 0.0


# The query call runs here so its wait is a hard total, DNS included: a socket timeout bounds each
# read, not the name lookup. A call that overruns is abandoned to finish on its own.
_QUERY_POOL = concurrent.futures.ThreadPoolExecutor(max_workers=4, thread_name_prefix="memembed")


# --- vectors ----------------------------------------------------------------------------------


def _unit(values: Sequence[float]) -> array | None:
    """The unit vector, or None for one that has no direction: all zeros, a NaN or an infinity,
    or a number too big for float32 (Python's json reads NaN, Infinity and huge integers)."""
    try:
        vector = array("f", (float(v) for v in values))
        norm = math.sqrt(sum(v * v for v in vector))
        if not norm or not math.isfinite(norm):
            return None
        return array("f", (v / norm for v in vector))
    except (OverflowError, ValueError, TypeError):
        return None


def pack(vector: array) -> list[float]:
    """The column's value (`real[]`)."""
    return [float(v) for v in vector]


def unpack(raw) -> array | None:
    """A stored `real[]` as a vector, or None when it is empty or not numbers."""
    if not raw:
        return None
    try:
        return array("f", (float(v) for v in raw))
    except (TypeError, ValueError):
        return None


def row_vector(row) -> array | None:
    """The row's vector, only when it was made under the current model tag."""
    if getattr(row, "embedding_model", None) != MODEL_TAG:
        return None
    vector = unpack(getattr(row, "embedding", None))
    return vector if vector is not None and len(vector) == DIMENSIONS else None


def cosines_in_db(pks, query_vector) -> dict:
    """pk -> cosine with `query_vector`, computed by Postgres, for the rows embedded under the
    current model tag at the current size. Both sides are unit vectors, so the dot product is the
    cosine. A row with no vector, another model's or another size's is absent (no meaning share)."""
    from django.db import connection

    from member_memory.models import MemberMemory

    table = MemberMemory._meta.db_table
    sql = (
        f"SELECT id, (SELECT sum(a::float8 * b::float8) FROM unnest(embedding, %s::real[])"
        f" AS t(a, b)) FROM {table}"
        f" WHERE id = ANY(%s) AND embedding_model = %s AND cardinality(embedding) = %s"
    )
    with connection.cursor() as cursor:
        cursor.execute(sql, [list(query_vector), list(pks), MODEL_TAG, DIMENSIONS])
        return {pk: value for pk, value in cursor.fetchall()}


# --- calls ------------------------------------------------------------------------------------


def _tokens(texts: Sequence[str]) -> int:
    return sum(-(-len(t) // CHARS_PER_TOKEN) for t in texts)


def _record(household, user, texts: Sequence[str]) -> None:
    from llm.client import record

    tokens = _tokens(texts)
    record(
        household=household,
        user=user,
        feature=FEATURE,
        model=MODEL,
        usage={"prompt_tokens": tokens, "total_tokens": tokens},
        cost_estimate_micro_usd=math.ceil(tokens * MICRO_USD_PER_TOKEN),
    )


def _values(item) -> list | None:
    if not isinstance(item, dict):
        return None
    values = item.get("values")
    if (
        isinstance(values, list)
        and values
        and all(isinstance(v, (int, float)) and not isinstance(v, bool) for v in values)
    ):
        return values
    return None


def _post(url: str, body: dict, *, key: str, timeout: float, transport: Transport | None):
    # A test hands in its own four-argument transport; the real one also takes the timeout.
    send = transport or functools.partial(_transport, timeout=timeout)
    try:
        response = send(
            "POST",
            url,
            {"Content-Type": "application/json", "x-goog-api-key": key},
            json.dumps(body).encode(),
        )
    except Exception as exc:  # noqa: BLE001 - whatever the transport raised, there is no answer
        # (TimeoutError, URLError, OSError, http.client.HTTPException and anything else.)
        logger.warning("memory embed: no answer (%s)", type(exc).__name__)
        _trip()
        return None
    if response.status != 200:
        logger.warning("memory embed: HTTP %s", response.status)
        _trip()
        return None
    try:
        payload = response.json()
    except Exception as exc:  # noqa: BLE001 - not JSON, not UTF-8, nested too deep (RecursionError)
        logger.warning("memory embed: unreadable answer (%s)", type(exc).__name__)
        _trip()
        return None
    if not isinstance(payload, dict):
        # A 200 that is a list or null: paid for and useless, so pause as for any failure.
        logger.warning("memory embed: the answer was not an object")
        _trip()
        return None
    return payload


def embed_query(
    query: str,
    *,
    household=None,
    user=None,
    key: str | None = None,
    transport: Transport | None = None,
) -> array | None:
    """The query's unit vector, or None (no key, no answer, or an answer that is not one)."""
    query = " ".join((query or "").split())
    key = key if key is not None else gemini_key()
    if not query or not key or not enabled():
        return None
    if cooling_down():
        return None
    seconds = budget(QUERY_TIMEOUT_SECONDS)
    if seconds is None:
        return None
    text = query_text(query)
    body = {
        "model": f"models/{MODEL}",
        "content": {"parts": [{"text": text}]},
        "output_dimensionality": DIMENSIONS,
    }
    future = _QUERY_POOL.submit(
        _post, EMBED_URL, body, key=key, timeout=seconds, transport=transport
    )
    try:
        payload = future.result(timeout=seconds + 0.25)
    except concurrent.futures.TimeoutError:
        future.cancel()  # a call still queued behind busy workers never starts
        logger.warning("memory embed: no answer within %.1fs", seconds)
        _trip()
        return None
    except Exception as exc:  # noqa: BLE001 - recall goes lexical, whatever went wrong
        logger.warning("memory embed: the query call failed (%s)", type(exc).__name__)
        _trip()
        return None
    if payload is None:
        return None
    _record(household, user, [text])
    # embedContent answers `{"embedding": {...}}`; newer SDK pages show `embeddings: [...]`.
    items = payload.get("embeddings")
    item = payload.get("embedding") or (items[0] if isinstance(items, list) and items else None)
    values = _values(item)
    vector = _unit(values) if values is not None and len(values) == DIMENSIONS else None
    if vector is None:
        logger.warning("memory embed: the answer carried no usable %d-number vector", DIMENSIONS)
        # Paid for and useless: pause, so a model that answers this way is not paid every recall.
        _trip()
        return None
    return vector


def embed_documents(
    texts: Sequence[str],
    *,
    household=None,
    key: str,
    timeout: float = SWEEP_TIMEOUT_SECONDS,
    transport: Transport | None = None,
) -> list[array | None] | None:
    """One unit vector per text, in order (None for one that came back unusable), or None when
    the call failed as a whole."""
    out: list[array | None] = []
    for start in range(0, len(texts), BATCH_SIZE):
        chunk = [document_text(t) for t in texts[start : start + BATCH_SIZE]]
        payload = _post(
            BATCH_URL, _batch_body(chunk), key=key, timeout=timeout, transport=transport
        )
        if payload is None:
            return None if not out else out + [None] * (len(texts) - len(out))
        _record(household, None, chunk)
        vectors = _batch_vectors(payload, len(chunk))
        out.extend(vectors)
        if not any(v is not None for v in vectors):
            # Paid for and useless: pause, and send no more chunks, so a model that answers this
            # way costs one batch, not every row every hour (blind review, 2026-11-29).
            _trip()
            return out + [None] * (len(texts) - len(out))
    return out


def _batch_body(chunk: Sequence[str]) -> dict:
    return {
        "requests": [
            {
                "model": f"models/{MODEL}",
                "content": {"parts": [{"text": text}]},
                "output_dimensionality": DIMENSIONS,
            }
            for text in chunk
        ]
    }


def _batch_vectors(payload: dict, count: int) -> list[array | None]:
    items = payload.get("embeddings")
    items = items if isinstance(items, list) else []
    if len(items) != count:
        logger.warning("memory embed: %d vectors for %d texts", len(items), count)
        items = [None] * count
    out: list[array | None] = []
    for item in items:
        values = _values(item)
        out.append(_unit(values) if values and len(values) == DIMENSIONS else None)
    return out


# --- filling rows -----------------------------------------------------------------------------


def fill(rows, *, key: str | None = None, timeout: float = SWEEP_TIMEOUT_SECONDS, transport=None):
    """Embeds `rows` and stores each vector, returning how many were stored. A row whose text
    changed since it was read is left for the next sweep (the update filters on the old text).
    Never raises for a model failure: nothing is stored then, and no more batches are sent.

    A row whose own vector is unusable in an otherwise good answer gets `UNUSABLE_TAG`, so it is
    not sent again every hour; a call that failed, or an answer with no usable vector at all
    (`embed_documents` pauses then), marks nothing, since the fault is not the row's."""
    from member_memory.models import MemberMemory

    rows = [r for r in rows if r.text]
    key = key if key is not None else gemini_key()
    if not rows or not key:
        return 0
    stored = 0
    for start in range(0, len(rows), BATCH_SIZE):
        chunk = rows[start : start + BATCH_SIZE]
        vectors = embed_documents(
            [r.text for r in chunk],
            household=chunk[0].household_id and chunk[0].household,
            key=key,
            timeout=timeout,
            transport=transport,
        )
        if vectors is None or not any(v is not None for v in vectors):
            break
        for row, vector in zip(chunk, vectors, strict=True):
            if vector is None:
                MemberMemory.objects.filter(pk=row.pk, text=row.text).update(
                    embedding=None, embedding_model=UNUSABLE_TAG
                )
                row.embedding, row.embedding_model = None, UNUSABLE_TAG
                continue
            raw = pack(vector)
            stored += MemberMemory.objects.filter(pk=row.pk, text=row.text).update(
                embedding=raw, embedding_model=MODEL_TAG
            )
            row.embedding, row.embedding_model = raw, MODEL_TAG
    return stored


def embed_on_commit(row, *, transport=None) -> None:
    """Embeds a saved row once the transaction it was written in commits (at once when there is
    none). The memory is already stored by then: this can cost the caller at most its wait, never
    the memory."""
    from django.db import transaction

    pk, text, household_id = row.pk, row.text, row.household_id
    transaction.on_commit(lambda: _embed_saved(pk, text, household_id, transport=transport))


def _embed_saved(pk, text, household_id, *, transport=None) -> bool:
    """The after-commit call: True when the row now has its vector. Never raises."""
    try:
        from household.models import Household
        from member_memory.models import MemberMemory

        key = gemini_key()
        if not text or not key or not enabled() or cooling_down():
            return False
        seconds = budget(WRITE_TIMEOUT_SECONDS)
        if seconds is None:
            return False  # no time left in this tool: the hourly sweep embeds it
        chunk = [document_text(text)]
        # Only the network runs in the pool; the database stays on this thread.
        future = _QUERY_POOL.submit(
            _post, BATCH_URL, _batch_body(chunk), key=key, timeout=seconds, transport=transport
        )
        try:
            payload = future.result(timeout=seconds + 0.25)
        except concurrent.futures.TimeoutError:
            future.cancel()
            logger.warning("memory embed: the save's embedding took over %.1fs", seconds)
            _trip()
            return False
        except Exception as exc:  # noqa: BLE001 - the call itself failed: a network matter
            logger.warning("memory embed: the save's call failed (%s)", type(exc).__name__)
            _trip()
            return False
        if payload is None:
            return False
        household = Household.objects.filter(pk=household_id).first() if household_id else None
        _record(household, None, chunk)
        (vector,) = _batch_vectors(payload, 1)
        if vector is None:
            _trip()  # paid for and useless, as in `embed_documents`
            return False
        return bool(
            MemberMemory.objects.filter(pk=pk, text=text).update(
                embedding=pack(vector), embedding_model=MODEL_TAG
            )
        )
    except Exception as exc:  # noqa: BLE001 - a save never fails because its embedding did
        # The type only: a database error's text can quote the row, and so the memory. Not a
        # network failure, so no cooldown: recall's own calls are unaffected.
        logger.warning("memory embed: the save's embedding was not stored (%s)", type(exc).__name__)
        return False


@dataclass(frozen=True)
class SweepReport:
    missing: int
    embedded: int
    no_key: bool = False
    off: bool = False

    def sentence(self) -> str:
        if self.off:
            return "Memory embeddings: switched off on this server, so nothing was embedded."
        if self.no_key:
            return "Memory embeddings: no Gemini key on this server, so nothing was embedded."
        if not self.missing:
            return "Memory embeddings: every live memory is embedded."
        left = self.missing - self.embedded
        said = f"Memory embeddings: embedded {self.embedded} of {self.missing} live memories"
        return said + (f"; {left} left for the next run." if left else ".")


def sweep(*, household=None, key: str | None = None, limit: int = SWEEP_LIMIT, transport=None):
    """Embeds live memories with no vector under the current model tag, newest first."""
    from django.db.models import Q

    from member_memory.models import MemberMemory

    if not enabled():
        return SweepReport(missing=0, embedded=0, off=True)
    key = key if key is not None else gemini_key()
    # Not embedded under the current tag, and not already found unusable under it.
    rows = MemberMemory.objects.filter(superseded_at__isnull=True).filter(
        Q(embedding_model__isnull=True)
        | ~Q(embedding_model__in=[MODEL_TAG, UNUSABLE_TAG])
        | Q(embedding_model=MODEL_TAG, embedding__isnull=True)
    )
    if household is not None:
        rows = rows.filter(household=household)
    rows = list(rows.order_by("-created_at", "-pk").defer("embedding")[: max(0, limit)])
    if not key:
        return SweepReport(missing=len(rows), embedded=0, no_key=True)
    embedded = 0
    by_household: dict = {}
    for row in rows:
        by_household.setdefault(row.household_id, []).append(row)
    for group in by_household.values():
        if cooling_down():
            break  # the model failed or answered uselessly: the next hourly run tries again
        embedded += fill(group, key=key, transport=transport)
    return SweepReport(missing=len(rows), embedded=embedded)
