"""Hybrid recall (#272) when things go wrong: what the blind reviews of 2026-11-29 found, each with
its test. A failed, slow or useless answer never costs a recall or a save, pauses further calls,
and is not paid for again and again; the off switch, storage and visibility hold.

Split from `tests/test_memory_embeddings.py`, whose fake embedder and helpers these share. No test
reaches Google (`tests/conftest.py`).
"""

from __future__ import annotations

import io
import json

import pytest
from django.core.management import call_command

from ingest.drive import Response
from member_memory import embeddings, scoring
from member_memory.models import SOURCE_CONSOLIDATION, MemberMemory
from tests.test_memory_embeddings import KEY, FakeEmbedder, _recall, _save, _save_and_sweep


@pytest.fixture
def fake(monkeypatch, settings):
    settings.LEGION_MEMORY_EMBEDDINGS = True  # off by default; these tests are about it on
    embedder = FakeEmbedder()
    monkeypatch.setenv("LEGION_GEMINI_KEY", KEY)
    monkeypatch.setattr(embeddings, "_transport", embedder)
    return embedder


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
    # Kevin has an embedded memory of his own, so his recall does take the meaning path.
    _save(auth_client, "Kevin's sister lives in Austin")
    embeddings.sweep()
    assert MemberMemory.objects.get(member=mia).embedding_model == embeddings.MODEL_TAG
    before = len(fake.calls)
    # Kevin's recall by meaning finds nothing of Mia's private memory.
    assert _recall(auth_client, "where do I usually work out") == []
    assert fake.calls[before][0] == embeddings.EMBED_URL  # the query was embedded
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


def test_meaning_never_crosses_households(auth_client, user_b, fake):
    from tests.conftest import _client_for

    _save(_client_for(user_b), "Their gym is on Elm Street")
    _save(auth_client, "Kevin's sister lives in Austin")
    embeddings.sweep()
    before = len(fake.calls)
    assert _recall(auth_client, "where do I usually work out") == []
    assert fake.calls[before][0] == embeddings.EMBED_URL


def test_the_hourly_memory_run_embeds_new_memories(household_user, household_a, fake, monkeypatch):
    from member_memory import consolidate
    from tests.test_member_memory_consolidate import FakeModel, _log

    MemberMemory.objects.create(
        household=household_a,
        member=household_user,
        owner_user=household_user,
        text="Kevin's jeep is a 1998 XJ",
        source=SOURCE_CONSOLIDATION,
    )
    _log(household_a, household_user)
    monkeypatch.setattr(consolidate, "_transport", FakeModel())
    out = io.StringIO()
    call_command("consolidate_memories", stdout=out)
    assert "Memory embeddings: embedded 1 of 1" in out.getvalue()
    assert MemberMemory.objects.get().embedding_model == embeddings.MODEL_TAG


# =============================================================================
# The audit thread's review at 2ba8df3: answers that are not objects, lone bad rows, the backfill
# =============================================================================


@pytest.mark.parametrize("body", [b"[]", b"null", b"42"])
def test_a_200_that_is_not_an_object_pauses(auth_client, fake, monkeypatch, body):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    calls = []

    def odd(method, url, headers, payload, **kwargs):
        calls.append(url)
        return Response(200, {}, body)

    monkeypatch.setattr(embeddings, "_transport", odd)
    assert _recall(auth_client, "where do I usually work out") == []
    assert _recall(auth_client, "where do I usually work out") == []
    assert len(calls) == 1
    assert embeddings.cooling_down()
    assert embeddings.sweep().embedded == 0
    assert len(calls) == 1  # paused: the sweep sends nothing either


class OneBadRow(FakeEmbedder):
    """A good batch answer in which the vector for one text is the wrong size."""

    def __init__(self, bad: str):
        super().__init__()
        self.bad = bad

    def __call__(self, method, url, headers, body, **kwargs):
        response = super().__call__(method, url, headers, body)
        payload = json.loads(response.body)
        texts = self.calls[-1][1]
        for text, item in zip(texts, payload.get("embeddings", []), strict=False):
            if self.bad in text:
                item["values"] = item["values"][:10]
        return Response(200, {}, json.dumps(payload).encode())


def test_a_lone_unusable_row_is_not_sent_again_every_hour(
    household_user, household_a, fake, monkeypatch, auth_client
):
    one_bad = OneBadRow("sister")
    monkeypatch.setattr(embeddings, "_transport", one_bad)
    for text in ("Kevin's gym is on Main Street", "Kevin's sister lives in Austin"):
        MemberMemory.objects.create(
            household=household_a,
            member=household_user,
            owner_user=household_user,
            text=text,
            source=SOURCE_CONSOLIDATION,
        )
    report = embeddings.sweep()
    assert (report.missing, report.embedded) == (2, 1)
    assert not embeddings.cooling_down()  # the answer as a whole was good
    bad = MemberMemory.objects.get(text__contains="sister")
    assert bad.embedding is None and bad.embedding_model == embeddings.UNUSABLE_TAG
    sent = len(one_bad.calls)
    assert embeddings.sweep().sentence() == "Memory embeddings: every live memory is embedded."
    assert len(one_bad.calls) == sent  # not sent again
    # A text change clears the mark, so the new words are tried.
    response = auth_client.patch(
        f"/api/member-memories/{bad.pk}", {"text": "Kevin's sibling lives in Dallas"}, format="json"
    )
    assert response.status_code == 200, response.data
    assert embeddings.sweep().embedded == 1


def test_the_backfill_reports_a_failure_in_words_not_a_traceback(household_user, monkeypatch):
    monkeypatch.setenv("LEGION_GEMINI_KEY", KEY)

    def broken(**kwargs):
        raise RuntimeError("Kevin's sister lives in Austin")

    monkeypatch.setattr(embeddings, "sweep", broken)
    out = io.StringIO()
    call_command("embed_memories", stdout=out)
    said = out.getvalue()
    assert "the backfill stopped (RuntimeError)" in said
    assert "Austin" not in said


def test_any_transport_error_on_the_backfill_path_is_no_answer(
    household_user, household_a, fake, monkeypatch
):
    MemberMemory.objects.create(
        household=household_a,
        member=household_user,
        owner_user=household_user,
        text="Kevin's gym is on Main Street",
        source=SOURCE_CONSOLIDATION,
    )

    def strange(method, url, headers, body, **kwargs):
        raise RuntimeError("unexpected")

    monkeypatch.setattr(embeddings, "_transport", strange)
    out = io.StringIO()
    call_command("embed_memories", stdout=out)
    assert "embedded 0 of 1" in out.getvalue()
    assert embeddings.cooling_down()


# =============================================================================
# The audit thread's review at 90cc808: a vector with no direction
# =============================================================================


@pytest.mark.parametrize(
    "values",
    [
        "[" + ",".join(["0"] * 768) + "]",
        "[" + ",".join(["NaN"] * 768) + "]",
        "[" + ",".join(["1e300"] * 768) + "]",
        "[" + ",".join(["Infinity"] + ["1"] * 767) + "]",
        "[" + ",".join(["1" + "0" * 400] * 768) + "]",
    ],
    ids=["zeros", "nan", "too-big-float", "infinity", "huge-int"],
)
def test_a_query_vector_with_no_direction_pauses(auth_client, fake, monkeypatch, values):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")
    calls = []

    def odd(method, url, headers, body, **kwargs):
        calls.append(url)
        if url == embeddings.EMBED_URL:
            return Response(200, {}, ('{"embedding": {"values": ' + values + "}}").encode())
        n = len(json.loads(body)["requests"])
        return Response(
            200,
            {},
            ('{"embeddings": [' + ",".join(['{"values": ' + values + "}"] * n) + "]}").encode(),
        )

    monkeypatch.setattr(embeddings, "_transport", odd)
    assert _recall(auth_client, "where do I usually work out") == []
    assert _recall(auth_client, "where do I usually work out") == []
    assert len(calls) == 1
    assert embeddings.cooling_down()


def test_a_batch_vector_with_no_direction_pauses_the_sweep(
    household_user, household_a, fake, monkeypatch
):
    calls = []
    zeros = "[" + ",".join(["0"] * 768) + "]"

    def odd(method, url, headers, body, **kwargs):
        calls.append(url)
        n = len(json.loads(body)["requests"])
        return Response(
            200,
            {},
            ('{"embeddings": [' + ",".join(['{"values": ' + zeros + "}"] * n) + "]}").encode(),
        )

    monkeypatch.setattr(embeddings, "_transport", odd)
    MemberMemory.objects.create(
        household=household_a,
        member=household_user,
        owner_user=household_user,
        text="Kevin's gym is on Main Street",
        source=SOURCE_CONSOLIDATION,
    )
    assert embeddings.sweep().embedded == 0
    assert embeddings.cooling_down()
    assert MemberMemory.objects.get().embedding_model is None  # the fault is not the row's


def test_an_answer_nested_too_deep_is_no_answer(auth_client, fake, monkeypatch):
    _save_and_sweep(auth_client, "Kevin's gym is on Main Street")

    def deep(method, url, headers, body, **kwargs):
        return Response(200, {}, b"[" * 100_000 + b"]" * 100_000)

    monkeypatch.setattr(embeddings, "_transport", deep)
    assert embeddings.sweep().embedded == 0
    assert _recall(auth_client, "which gym") == ["Kevin's gym is on Main Street"]
    assert embeddings.cooling_down()
