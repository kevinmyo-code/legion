"""Hybrid recall (#272, memory-and-vault ticket 07): a memory is found by its meaning as well as its
words, and recall falls back to words alone when there is no key or the model does not answer.

No test reaches Google: `tests/conftest.py` makes every embedding call fail as unreachable, and
the tests here hand in `FakeEmbedder`, which gives texts about the same thing the same direction.
"""

from __future__ import annotations

import io
import json

import pytest
from django.core.management import call_command

from ingest.drive import Response
from llm.models import LlmUsage
from member_memory import embeddings, scoring
from member_memory.models import SOURCE_CONSOLIDATION, MemberMemory

URL = "/api/member-memories/"
KEY = "test-gemini-key"

# Each concept is one axis; a text points along every concept it mentions.
CONCEPTS = [
    ("gym", "work out", "workout", "exercise", "lift"),
    ("sister", "sibling"),
    ("jeep", "car", "drive"),
    ("coffee", "latte", "espresso"),
]


def _vector(text: str) -> list[float]:
    lowered = text.lower()
    values = [0.0] * embeddings.DIMENSIONS
    for axis, words in enumerate(CONCEPTS):
        if any(word in lowered for word in words):
            values[axis] = 1.0
    # A small shared component, so unrelated texts are not exactly orthogonal.
    values[-1] = 0.1
    return values


class FakeEmbedder:
    """A four-argument transport answering embedContent and batchEmbedContents like Google."""

    def __init__(self, status: int = 200):
        self.status = status
        self.calls: list[tuple[str, list[str]]] = []

    def __call__(self, method, url, headers, body, **kwargs):
        assert headers["x-goog-api-key"] == KEY
        payload = json.loads(body)
        if url == embeddings.BATCH_URL:
            texts = [r["content"]["parts"][0]["text"] for r in payload["requests"]]
            assert all(
                r["output_dimensionality"] == embeddings.DIMENSIONS for r in payload["requests"]
            )
            answer = {"embeddings": [{"values": _vector(t)} for t in texts]}
        else:
            assert url == embeddings.EMBED_URL
            texts = [payload["content"]["parts"][0]["text"]]
            answer = {"embedding": {"values": _vector(texts[0])}}
        self.calls.append((url, texts))
        if self.status != 200:
            return Response(self.status, {}, b"{}")
        return Response(200, {}, json.dumps(answer).encode())


@pytest.fixture
def fake(monkeypatch):
    embedder = FakeEmbedder()
    monkeypatch.setenv("LEGION_GEMINI_KEY", KEY)
    monkeypatch.setattr(embeddings, "_transport", embedder)
    return embedder


def _save(client, text, **fields):
    response = client.post(URL, {"text": text, **fields}, format="json")
    assert response.status_code == 201, response.data
    return response.data


def _save_and_sweep(client, text, **fields):
    """A save, then the hourly run's sweep: the row as recall sees it an hour later."""
    saved = _save(client, text, **fields)
    embeddings.sweep()
    return saved


def _recall(client, query):
    response = client.post(f"{URL}recall", {"query": query}, format="json")
    assert response.status_code == 200, response.data
    return [row["text"] for row in response.data["results"]]


# =============================================================================
# The ticket's two checks
# =============================================================================


def test_a_paraphrase_recalls_a_memory_the_words_miss(auth_client, fake):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    _save_and_sweep(auth_client, "Kevin's sister lives in Austin")
    # No word of the query is in the memory: lexical recall finds nothing here.
    assert (
        scoring.relevance(
            scoring.terms("where do I usually work out"), "Kevin's gym is on Main Street"
        )
        == 0
    )
    assert _recall(auth_client, "where do I usually work out") == ["Kevin's gym is on Main Street"]


def test_with_no_key_recall_is_lexical(auth_client, fake, monkeypatch):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    monkeypatch.delenv("LEGION_GEMINI_KEY")
    before = len(fake.calls)
    assert _recall(auth_client, "where do I usually work out") == []
    assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]
    assert len(fake.calls) == before  # nothing was sent


def test_when_the_model_fails_recall_is_lexical(auth_client, fake):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    fake.status = 503
    assert _recall(auth_client, "where do I usually work out") == []
    assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]


def test_with_no_network_at_all_a_memory_is_still_saved_and_recalled_by_its_words(
    auth_client, monkeypatch
):
    # conftest's offline transport: every call fails as unreachable.
    monkeypatch.setenv("LEGION_GEMINI_KEY", KEY)
    saved = _save(auth_client, "Kevin's gym is on Main Street")
    row = MemberMemory.objects.get(pk=saved["id"])
    assert row.embedding is None and row.embedding_model is None
    assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]


# =============================================================================
# The gate and the blend
# =============================================================================


def test_an_unrelated_memory_does_not_pass_the_gate_on_meaning(auth_client, fake):
    _save_and_sweep(auth_client, "Kevin's sister lives in Austin")
    _save_and_sweep(auth_client, "Kevin drinks a latte every morning")
    assert _recall(auth_client, "where do I usually work out") == []


def test_words_and_meaning_together_rank_a_memory_once(auth_client, fake):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    _save_and_sweep(auth_client, "Kevin lifts on Mondays")
    found = _recall(auth_client, "gym schedule")
    assert sorted(found) == ["Kevin lifts on Mondays", "Kevin's gym is on Main Street"]
    assert len(found) == len(set(found))


def test_semantic_maps_the_cosine_between_floor_and_full():
    assert scoring.semantic(None) == 0.0
    assert scoring.semantic(scoring.SEMANTIC_FLOOR) == 0.0
    assert scoring.semantic(scoring.SEMANTIC_FULL) == 1.0
    assert scoring.semantic(1.0) == 1.0
    middle = (scoring.SEMANTIC_FLOOR + scoring.SEMANTIC_FULL) / 2
    assert scoring.semantic(middle) == pytest.approx(0.5)


def test_a_vector_from_another_model_is_never_compared(auth_client, fake):
    saved = _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    MemberMemory.objects.filter(pk=saved["id"]).update(embedding_model="gemini-embedding-001:768")
    assert _recall(auth_client, "where do I usually work out") == []


def test_an_empty_query_sends_nothing_to_google(auth_client, fake):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    before = len(fake.calls)
    assert _recall(auth_client, "") == ["Kevin's gym is on Main Street"]
    assert len(fake.calls) == before


# =============================================================================
# Embedding on write, the sweep and the backfill
# =============================================================================


def test_a_save_is_embedded_after_its_commit_never_inside_it(
    auth_client, fake, django_capture_on_commit_callbacks
):
    with django_capture_on_commit_callbacks() as callbacks:
        saved = _save(auth_client, "Kevin's gym is on Main Street")
        # A "remember that" runs inside a database transaction: nothing is sent from there.
        assert fake.calls == []
    row = MemberMemory.objects.get(pk=saved["id"])
    assert row.embedding is None
    # Found by its words straight away.
    assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]
    for callback in callbacks:
        callback()
    row.refresh_from_db()
    assert row.embedding_model == embeddings.MODEL_TAG
    vector = embeddings.row_vector(row)
    assert vector is not None and len(vector) == embeddings.DIMENSIONS
    assert sum(v * v for v in vector) == pytest.approx(1.0, abs=1e-5)
    url, texts = fake.calls[-1]
    assert url == embeddings.BATCH_URL
    assert texts == ["title: none | text: Kevin's gym is on Main Street"]
    # The vector never goes to a client.
    assert "embedding" not in saved and "embedding_model" not in saved
    assert _recall(auth_client, "where do I usually work out") == ["Kevin's gym is on Main Street"]


def test_a_failed_embed_after_a_save_keeps_the_memory(
    auth_client, fake, django_capture_on_commit_callbacks
):
    fake.status = 503
    with django_capture_on_commit_callbacks(execute=True):
        saved = _save(auth_client, "Kevin's gym is on Main Street")
    row = MemberMemory.objects.get(pk=saved["id"])
    assert row.text == "Kevin's gym is on Main Street" and row.embedding is None
    assert embeddings.cooling_down()


def test_a_slow_embed_after_a_save_is_abandoned_within_its_budget(
    auth_client, fake, monkeypatch, django_capture_on_commit_callbacks
):
    import threading
    import time

    release = threading.Event()

    def slow(method, url, headers, body, **kwargs):
        release.wait(5)
        return fake(method, url, headers, body)

    monkeypatch.setattr(embeddings, "_transport", slow)
    monkeypatch.setattr(embeddings, "WRITE_TIMEOUT_SECONDS", 0.3)
    started = time.monotonic()
    try:
        with django_capture_on_commit_callbacks(execute=True):
            saved = _save(auth_client, "Kevin's gym is on Main Street")
        assert time.monotonic() - started < 3
        assert MemberMemory.objects.get(pk=saved["id"]).embedding is None
    finally:
        release.set()


def test_a_save_whose_transaction_rolls_back_sends_nothing(household_user, household_a, fake):
    from django.db import transaction

    from member_memory.models import SOURCE_CONSOLIDATION as SOURCE

    with pytest.raises(RuntimeError), transaction.atomic():
        row = MemberMemory.objects.create(
            household=household_a,
            member=household_user,
            owner_user=household_user,
            text="Kevin's gym is on Main Street",
            source=SOURCE,
        )
        embeddings.embed_on_commit(row)
        raise RuntimeError("rolled back")
    assert fake.calls == []


def test_changing_the_text_re_embeds_it(auth_client, fake, django_capture_on_commit_callbacks):
    saved = _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    with django_capture_on_commit_callbacks(execute=True):
        response = auth_client.patch(
            f"{URL}{saved['id']}", {"text": "Kevin drinks a latte every morning"}, format="json"
        )
    assert response.status_code == 200, response.data
    assert _recall(auth_client, "espresso habit") == ["Kevin drinks a latte every morning"]
    assert _recall(auth_client, "where do I usually work out") == []


def test_a_failed_re_embed_drops_the_old_vector(
    auth_client, fake, django_capture_on_commit_callbacks
):
    saved = _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    fake.status = 503
    with django_capture_on_commit_callbacks(execute=True):
        auth_client.patch(
            f"{URL}{saved['id']}", {"text": "Kevin drinks a latte every morning"}, format="json"
        )
    embeddings.reset_cooldown()
    embeddings.sweep()
    row = MemberMemory.objects.get(pk=saved["id"])
    assert row.embedding is None and row.embedding_model is None


def test_the_sweep_embeds_live_memories_the_other_writers_left_empty(
    household_user, household_a, fake
):
    user, household = household_user, household_a
    live = MemberMemory.objects.create(
        household=household,
        member=user,
        owner_user=user,
        text="Kevin's jeep is a 1998 XJ",
        source=SOURCE_CONSOLIDATION,
    )
    old = MemberMemory.objects.create(
        household=household,
        member=user,
        owner_user=user,
        text="Kevin's jeep is red",
        source=SOURCE_CONSOLIDATION,
    )
    MemberMemory.objects.filter(pk=old.pk).update(superseded_at=live.created_at)
    report = embeddings.sweep(household=household)
    assert (report.missing, report.embedded) == (1, 1)
    live.refresh_from_db()
    old.refresh_from_db()
    assert live.embedding_model == embeddings.MODEL_TAG
    assert old.embedding is None
    assert embeddings.sweep(household=household).sentence() == (
        "Memory embeddings: every live memory is embedded."
    )


def test_the_backfill_command_prints_counts_never_a_memory(household_user, household_a, fake):
    household = household_a
    MemberMemory.objects.create(
        household=household,
        member=household_user,
        owner_user=household_user,
        text="Kevin's sister lives in Austin",
        source=SOURCE_CONSOLIDATION,
    )
    out = io.StringIO()
    call_command("embed_memories", stdout=out)
    said = out.getvalue()
    assert "embedded 1 of 1" in said
    assert "Austin" not in said and "sister" not in said


def test_the_backfill_with_no_key_embeds_nothing_and_says_so(household_user, monkeypatch):
    monkeypatch.delenv("LEGION_GEMINI_KEY", raising=False)
    out = io.StringIO()
    call_command("embed_memories", stdout=out)
    assert "no Gemini key" in out.getvalue()


def test_a_model_change_leaves_rows_for_the_sweep(auth_client, fake, monkeypatch):
    saved = _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    monkeypatch.setattr(embeddings, "MODEL_TAG", "gemini-embedding-3:768")
    row = MemberMemory.objects.get(pk=saved["id"])
    assert embeddings.row_vector(row) is None
    report = embeddings.sweep()
    assert (report.missing, report.embedded) == (1, 1)


# =============================================================================
# Cost and privacy
# =============================================================================


def test_every_embedding_call_is_counted_as_usage(auth_client, fake):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    _recall(auth_client, "where do I usually work out")
    rows = list(LlmUsage.objects.filter(feature=embeddings.FEATURE).order_by("pk"))
    assert len(rows) == 2
    assert all(r.model == embeddings.MODEL for r in rows)
    assert all(r.cost_estimate_micro_usd and r.cost_estimate_micro_usd > 0 for r in rows)


def test_the_query_goes_to_google_with_the_search_prefix(auth_client, fake):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    _recall(auth_client, "where do I usually work out")
    url, texts = fake.calls[-1]
    assert url == embeddings.EMBED_URL
    assert texts == ["task: search result | query: where do I usually work out"]


def test_pack_and_unpack_round_trip():
    vector = embeddings._unit([3.0, 4.0])
    assert list(embeddings.unpack(embeddings.pack(vector))) == pytest.approx([0.6, 0.8])
    assert embeddings.unpack([]) is None
    assert embeddings.unpack(None) is None
    assert embeddings.unpack(["not a number"]) is None
    assert embeddings._unit([0.0, 0.0]) is None


# =============================================================================
# Blind review 2026-11-29: a failed call never costs the recall; the deadline keeps its margin
# =============================================================================


def test_a_broken_answer_stream_falls_back_to_words(auth_client, fake, monkeypatch):
    import http.client

    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")

    def broken(method, url, headers, body, **kwargs):
        raise http.client.IncompleteRead(b"{")

    monkeypatch.setattr(embeddings, "_transport", broken)
    assert _recall(auth_client, "where do I usually work out") == []
    assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]


def test_any_unexpected_failure_falls_back_to_words(auth_client, fake, monkeypatch):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")

    def strange(method, url, headers, body, **kwargs):
        raise RuntimeError("something nobody planned for")

    monkeypatch.setattr(embeddings, "_transport", strange)
    assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]


def test_a_slow_answer_is_abandoned_within_the_budget(auth_client, fake, monkeypatch):
    import threading
    import time

    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    release = threading.Event()

    def slow(method, url, headers, body, **kwargs):
        release.wait(5)
        return fake(method, url, headers, body)

    monkeypatch.setattr(embeddings, "_transport", slow)
    monkeypatch.setattr(embeddings, "QUERY_TIMEOUT_SECONDS", 0.5)
    started = time.monotonic()
    try:
        assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]
        assert time.monotonic() - started < 3
    finally:
        release.set()


def test_with_too_little_time_left_no_call_is_started():
    from legion import deadline

    with deadline.within(embeddings.DEADLINE_MARGIN_SECONDS + 0.1):
        assert embeddings.budget(embeddings.QUERY_TIMEOUT_SECONDS) is None
    with deadline.within(10):
        assert (
            embeddings.budget(embeddings.QUERY_TIMEOUT_SECONDS) == embeddings.QUERY_TIMEOUT_SECONDS
        )
    assert embeddings.budget(embeddings.QUERY_TIMEOUT_SECONDS) == embeddings.QUERY_TIMEOUT_SECONDS


def test_the_engine_tool_recalls_by_meaning_inside_its_deadline(household_user, fake, settings):
    from tests.test_engine_mcp import call, client_with

    settings.LEGION_MCP = True
    client = client_with(household_user)
    is_error, text, _ = call(client, "remember", {"text": "Kevin's gym is on Main Street"})
    if is_error:
        # `remember` may be retired as a model tool (#454); write it the REST way instead.
        from tests.conftest import _client_for

        _save(_client_for(household_user), "Kevin's gym is on Main Street")
    embeddings.sweep()
    is_error, text, structured = call(
        client, "recall_memory", {"query": "where do I usually work out"}
    )
    assert not is_error, text
    assert [row["text"] for row in structured["memories"]] == ["Kevin's gym is on Main Street"]


# =============================================================================
# Review 2 (2026-11-29): a bad network costs one recall, not every recall
# =============================================================================


def test_after_a_failure_recall_skips_the_model_for_a_while(auth_client, fake, monkeypatch):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    fake.status = 503
    assert _recall(auth_client, "where do I usually work out") == []
    tried = len(fake.calls)
    fake.status = 200
    # Cooling down: the next recall goes lexical without a call.
    assert _recall(auth_client, "where do I usually work out") == []
    assert len(fake.calls) == tried
    assert embeddings.cooling_down()
    # Once the cooldown is over, meaning comes back.
    monkeypatch.setattr(embeddings, "_cooldown_until", 0.0)
    assert _recall(auth_client, "where do I usually work out") == ["Kevin's gym is on Main Street"]


def test_a_slow_answer_also_starts_the_cooldown(auth_client, fake, monkeypatch):
    import threading

    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    release = threading.Event()

    def slow(method, url, headers, body, **kwargs):
        release.wait(5)
        return fake(method, url, headers, body)

    monkeypatch.setattr(embeddings, "_transport", slow)
    monkeypatch.setattr(embeddings, "QUERY_TIMEOUT_SECONDS", 0.3)
    try:
        _recall(auth_client, "which gym")
        assert embeddings.cooling_down()
    finally:
        release.set()


def test_a_recall_that_goes_lexical_never_loads_the_vectors(auth_client, fake, monkeypatch):
    from django.db import connection
    from django.test.utils import CaptureQueriesContext

    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    monkeypatch.delenv("LEGION_GEMINI_KEY")
    with CaptureQueriesContext(connection) as queries:
        assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]
    memory_reads = [q["sql"] for q in queries if "member_memories" in q["sql"]]
    assert memory_reads and not any('"embedding"' in sql for sql in memory_reads)


def test_a_cosine_that_is_not_a_number_counts_as_no_meaning():
    assert scoring.semantic(float("nan")) == 0.0
    assert scoring.semantic(float("inf")) == 0.0


# =============================================================================
# Review 3 (2026-11-29): a useless answer is not paid for again and again
# =============================================================================


class Useless(FakeEmbedder):
    """Answers 200 with vectors of the wrong size, as a model ignoring output_dimensionality."""

    def __call__(self, method, url, headers, body, **kwargs):
        response = super().__call__(method, url, headers, body)
        payload = json.loads(response.body)
        for item in payload.get("embeddings", []) + [payload.get("embedding") or {}]:
            if "values" in item:
                item["values"] = item["values"][:10]
        return Response(200, {}, json.dumps(payload).encode())


def test_a_useless_batch_answer_stops_the_sweep_and_pauses(
    household_user, household_a, fake, monkeypatch
):
    useless = Useless()
    monkeypatch.setattr(embeddings, "_transport", useless)
    for n in range(embeddings.BATCH_SIZE + 5):
        MemberMemory.objects.create(
            household=household_a,
            member=household_user,
            owner_user=household_user,
            text=f"memory number {n}",
            source=SOURCE_CONSOLIDATION,
        )
    report = embeddings.sweep()
    assert report.embedded == 0
    assert len(useless.calls) == 1  # one batch, not every chunk
    assert embeddings.cooling_down()
    assert embeddings.sweep().embedded == 0
    assert len(useless.calls) == 1  # paused: the next run sends nothing


def test_a_useless_query_answer_pauses_recall(auth_client, fake, monkeypatch):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    useless = Useless()
    monkeypatch.setattr(embeddings, "_transport", useless)
    assert _recall(auth_client, "where do I usually work out") == []
    assert _recall(auth_client, "where do I usually work out") == []
    assert len(useless.calls) == 1
    assert embeddings.cooling_down()


def test_no_query_call_while_no_scanned_memory_has_a_vector(auth_client, fake):
    _save(auth_client, "Kevin's gym is on Main Street")  # never swept
    assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]
    assert fake.calls == []


def test_a_database_error_after_a_save_does_not_pause_recall(
    auth_client, fake, monkeypatch, django_capture_on_commit_callbacks
):
    from django.db.utils import OperationalError

    def broken(*args, **kwargs):
        raise OperationalError("no database")

    monkeypatch.setattr(embeddings, "_batch_vectors", broken)
    with django_capture_on_commit_callbacks(execute=True):
        _save(auth_client, "Kevin's gym is on Main Street")
    assert not embeddings.cooling_down()


# =============================================================================
# Review at 34e0de9 from the audit thread: storage, an off switch, visibility, the hourly run
# =============================================================================


def test_the_vector_is_stored_as_real_array(auth_client, fake):
    from django.db import connection

    saved = _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    with connection.cursor() as cur:
        cur.execute(
            "SELECT pg_typeof(embedding)::text, array_length(embedding, 1) "
            "FROM public.member_memories WHERE id = %s",
            [saved["id"]],
        )
        assert cur.fetchone() == ("real[]", embeddings.DIMENSIONS)


def test_switched_off_nothing_is_sent_and_recall_is_lexical(
    auth_client, fake, settings, django_capture_on_commit_callbacks
):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    settings.LEGION_MEMORY_EMBEDDINGS = False
    before = len(fake.calls)
    with django_capture_on_commit_callbacks(execute=True):
        _save(auth_client, "Kevin drinks a latte every morning")
    assert _recall(auth_client, "where do I usually work out") == []
    assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]
    report = embeddings.sweep()
    assert report.off and "switched off" in report.sentence()
    assert len(fake.calls) == before


def test_meaning_never_reaches_another_members_private_memory(auth_client, household_a, fake):
    from tests.conftest import _client_for, _member

    mia = _member(household_a, "mia-embed@example.com")
    _save(_client_for(mia), "Mia's gym is on Oak Street")
    embeddings.sweep()
    assert MemberMemory.objects.get(member=mia).embedding_model == embeddings.MODEL_TAG
    # Kevin's recall by meaning finds nothing of Mia's private memory.
    assert _recall(auth_client, "where do I usually work out") == []
    assert _recall(_client_for(mia), "where do I usually work out") == [
        "Mia's gym is on Oak Street"
    ]


def test_a_failed_sweep_never_fails_the_hourly_memory_run(
    household_user, household_a, fake, monkeypatch
):
    from member_memory import consolidate
    from member_memory.models import MemoryConsolidation
    from tests.test_member_memory_consolidate import FakeModel, _log

    _log(household_a, household_user)
    monkeypatch.setattr(consolidate, "_transport", FakeModel())

    def broken(**kwargs):
        raise RuntimeError("sweep broke")

    monkeypatch.setattr(embeddings, "sweep", broken)
    out = io.StringIO()
    call_command("consolidate_memories", stdout=out)
    assert "Memory embeddings: the sweep did not finish this run." in out.getvalue()
    assert MemoryConsolidation.objects.get().outcome == "done"
