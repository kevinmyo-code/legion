"""Forgetting a member memory leaves no other copy of its words on the engine (ADR 0075, #552).

Made-up words only. The live forget is `DELETE /api/member-memories/<id>` and the `forget_memory`
tool; both run `member_memory.service.forget`, which scrubs the legacy source rows (by origin key),
the audit lines quoting the words, and the review changes naming the row, in one transaction.
"""

from __future__ import annotations

import uuid

import pytest
from django.utils import timezone

from legacy.models.memory import CompanionMemory, Memory, MemoryAudit
from member_memory import forget_copies, importer
from member_memory.models import (
    MemberMemory,
    MemoryConsolidation,
    MemoryReview,
    MemoryReviewChange,
)
from tests.conftest import _client_for, _member
from tests.test_engine_mcp import call, client_with
from tests.test_member_memory import URL, _save

WORDS = "The locker code is blue"


@pytest.fixture
def mcp_on(settings):
    settings.LEGION_MCP = True


@pytest.fixture
def mia_client(household_a):
    return _client_for(_member(household_a, "mia@example.com"))


def _legacy(household, store, guid, text):
    now = timezone.now()
    common = {
        "id": uuid.uuid4(),
        "household": household,
        "text": text,
        "logged_at": now,
        "provenance": "USER",
        "created_at": now,
        "updated_at": now,
        "origin_guid": guid,
    }
    if store == importer.STORE_COMPANION:
        return CompanionMemory.objects.create(
            vehicle_id="car:x", category="driver", source="stated", importance=5, **common
        )
    return Memory.objects.create(**common)


def _audit(household, detail, store="speech", event="spoken"):
    now = timezone.now()
    return MemoryAudit.objects.create(
        id=uuid.uuid4(),
        household=household,
        event=event,
        store=store,
        detail=detail,
        ref_id=7,
        logged_at=now,
        provenance="USER",
        created_at=now,
        updated_at=now,
        origin_guid=str(uuid.uuid4()),
    )


def _details(household):
    return {line.detail for line in MemoryAudit.objects.filter(household=household)}


def _import(auth_client, store, guid, text):
    rows = [
        {"store": store, "origin_guid": guid, "text": text, "logged_at": "2026-09-01T12:00:00Z"}
    ]
    assert auth_client.post(f"{URL}import", {"rows": rows}, format="json").data["imported"] == 1
    return MemberMemory.objects.get(origin_key=f"phone:{store}:{guid}")


@pytest.mark.parametrize("store", [importer.STORE_FLAT, importer.STORE_COMPANION])
def test_forget_deletes_the_legacy_row_it_was_imported_from_by_origin_key(
    auth_client, household_a, store
):
    _legacy(household_a, store, "g1", WORDS)
    # Same words, but not the row this memory was imported from: matched by key, not by text.
    _legacy(household_a, store, "g2", WORDS)
    memory = _import(auth_client, store, "g1", WORDS)

    assert auth_client.delete(f"{URL}{memory.pk}").status_code == 204

    model = CompanionMemory if store == importer.STORE_COMPANION else Memory
    assert list(model.objects.values_list("origin_guid", flat=True)) == ["g2"]
    assert not MemberMemory.objects.filter(pk=memory.pk).exists()


def test_a_legacy_row_edited_after_import_goes_with_its_own_words_in_the_audit(
    auth_client, household_a
):
    old_words = "Locker code was green last year"
    _legacy(household_a, importer.STORE_FLAT, "g1", old_words)
    memory = _import(auth_client, importer.STORE_FLAT, "g1", old_words)
    MemberMemory.objects.filter(pk=memory.pk).update(text=WORDS)
    _audit(household_a, "You said Locker code was green last year, right")

    assert auth_client.delete(f"{URL}{memory.pk}").status_code == 204

    assert Memory.objects.count() == 0
    assert _details(household_a) == set()


def test_forget_does_not_bring_the_memory_back_through_a_fresh_import(
    auth_client, household_a, household_user
):
    _legacy(household_a, importer.STORE_COMPANION, "g1", WORDS)
    memory = _import(auth_client, importer.STORE_COMPANION, "g1", WORDS)
    assert auth_client.delete(f"{URL}{memory.pk}").status_code == 204

    again = importer.import_for(household_a, household_user, importer.legacy_rows(household_a))

    assert again["imported"] == 0
    assert MemberMemory.objects.count() == 0


def test_forget_sweeps_audit_lines_quoting_it_by_whole_words_in_this_household(
    auth_client, household_a, household_b
):
    memory = MemberMemory.objects.get(pk=_save(auth_client, WORDS)["id"])
    _audit(household_a, "Noted: the locker code is blue.")
    _audit(household_a, "  THE LOCKER   code is blue ", store="memories", event="written")
    keep = {
        "The locker code is bluest of all",  # not whole words
        "Your locker is fine",
        "the locker code",  # a prefix is not the words
    }
    for line in keep:
        _audit(household_a, line)
    _audit(household_b, "Noted: the locker code is blue.")  # another household's line

    assert auth_client.delete(f"{URL}{memory.pk}").status_code == 204

    assert _details(household_a) == keep
    assert _details(household_b) == {"Noted: the locker code is blue."}


def test_a_short_memory_deletes_only_a_line_that_is_exactly_it(auth_client, household_a):
    memory = MemberMemory.objects.get(pk=_save(auth_client, "Blue")["id"])
    _audit(household_a, "Blue is a colour")
    _audit(household_a, "Blue.", store="memories", event="written")

    assert auth_client.delete(f"{URL}{memory.pk}").status_code == 204

    assert _details(household_a) == {"Blue is a colour"}


def test_forget_blanks_the_words_of_review_changes_that_name_it_and_the_replayed_answer(
    auth_client, household_a, household_user
):
    mine = MemberMemory.objects.get(pk=_save(auth_client, WORDS)["id"])
    other = MemberMemory.objects.get(pk=_save(auth_client, "Kevin parks on level 3")["id"])
    run = MemoryReview.objects.create(
        household=household_a,
        member=household_user,
        owner_user=household_user,
        outcome="ok",
        answer={"words": WORDS},
    )
    quiet = MemoryReview.objects.create(
        household=household_a,
        member=household_user,
        owner_user=household_user,
        outcome="ok",
        answer={"words": "level 3"},
    )

    def change(review, target, text):
        return MemoryReviewChange.objects.create(
            review=review,
            household=household_a,
            member=household_user,
            owner_user=household_user,
            action="correct",
            status="pending",
            targets=[str(target.pk)],
            targets_updated_at=[],
            proposed={"text": text},
            reason=text,
        )

    gone = change(run, mine, WORDS + " and tall")
    kept = change(quiet, other, "Kevin parks on level 4")

    assert auth_client.delete(f"{URL}{mine.pk}").status_code == 204

    gone.refresh_from_db()
    kept.refresh_from_db()
    assert (gone.status, gone.proposed, gone.reason) == ("pending", {}, "")
    assert (kept.status, kept.proposed["text"]) == ("pending", "Kevin parks on level 4")
    run.refresh_from_db()
    quiet.refresh_from_db()
    assert run.answer == {}
    assert quiet.answer == {"words": "level 3"}


def test_forget_takes_the_sources_of_every_older_version_too(auth_client, household_a):
    _legacy(household_a, importer.STORE_FLAT, "old", "Locker code is green")
    old = _import(auth_client, importer.STORE_FLAT, "old", "Locker code is green")
    new = _save(auth_client, WORDS, supersedes=str(old.pk))
    _audit(household_a, "I have the locker code is green on file")

    assert auth_client.delete(f"{URL}{new['id']}").status_code == 204

    assert Memory.objects.count() == 0
    assert _details(household_a) == set()


def test_another_members_private_memory_is_untouched(auth_client, mia_client, household_a):
    hers = MemberMemory.objects.get(
        pk=_save(mia_client, "Mia keeps her badge in the red tin")["id"]
    )
    _audit(household_a, "Noted: Mia keeps her badge in the red tin.")
    mine = _save(auth_client, "Kevin parks on level 3")
    _audit(household_a, "Noted: Kevin parks on level 3.")

    assert auth_client.delete(f"{URL}{mine['id']}").status_code == 204

    assert MemberMemory.objects.filter(pk=hers.pk).exists()
    assert _details(household_a) == {"Noted: Mia keeps her badge in the red tin."}


def test_the_forget_tool_does_not_repeat_the_words_it_deleted(household_user, mcp_on):
    claude = client_with(household_user)
    _, _, structured = call(claude, "remember", {"text": WORDS})
    is_error, text, _ = call(claude, "forget_memory", {"id": structured["memory"]["id"]})
    assert not is_error and "Forgotten: that memory" in text
    assert "locker" not in text.lower()


def test_normalise_and_the_origin_key_parse():
    assert forget_copies.normalise("  The, LOCKER-code!  ") == "the locker code"
    assert forget_copies.legacy_source("phone:memories:abc") == ("memories", "abc")
    assert forget_copies.legacy_source("phone:companion_memories:a:b") == (
        "companion_memories",
        "a:b",
    )
    assert forget_copies.legacy_source("phone:elsewhere:abc") is None
    assert forget_copies.legacy_source(None) is None


def test_a_line_another_member_also_holds_is_kept_when_the_other_one_forgets(
    auth_client, mia_client, household_a
):
    shared_words = "Coffee is taken black here"
    mine = _save(auth_client, shared_words)
    _save(mia_client, shared_words)
    _audit(household_a, "Noted: coffee is taken black here.")
    _audit(household_a, "Noted: coffee is taken black here, said Kevin.")

    assert auth_client.delete(f"{URL}{mine['id']}").status_code == 204

    assert len(_details(household_a)) == 2  # both are Mia's words too, so they stay


def test_a_line_only_the_forgetting_member_holds_goes_with_two_members_present(
    auth_client, mia_client, household_a
):
    mine = _save(auth_client, "Kevin parks on level three")
    _save(mia_client, "Mia keeps her badge in the red tin")
    _audit(household_a, "Noted: Kevin parks on level three.")
    _audit(household_a, "Noted: Mia keeps her badge in the red tin.")

    assert auth_client.delete(f"{URL}{mine['id']}").status_code == 204

    assert _details(household_a) == {"Noted: Mia keeps her badge in the red tin."}


def test_a_forget_sets_aside_unread_records_from_before_it_and_not_later_ones(
    auth_client, mia_client, household_a, household_user
):
    from datetime import timedelta

    from member_memory import consolidate
    from tests.test_member_memory_consolidate import _log

    mia = MemberMemory.objects.get(pk=_save(mia_client, "Mia keeps a spare key")["id"]).member
    mine = _save(auth_client, "Kevin parks on level three")
    older = _log(household_a, household_user, age=timedelta(hours=2))
    later = _log(household_a, household_user, age=timedelta(hours=-2))
    hers = _log(household_a, mia, age=timedelta(hours=2))

    assert auth_client.delete(f"{URL}{mine['id']}").status_code == 204

    ready = {log.pk for log in consolidate.pending(now=timezone.now() + timedelta(days=1))}
    assert older.pk not in ready
    assert later.pk in ready
    assert hers.pk in ready
    assert MemoryConsolidation.objects.get(device_log=older).outcome == "skipped"
    assert not MemoryConsolidation.objects.filter(device_log__in=[later, hers]).exists()


def test_a_record_uploaded_two_hours_late_cannot_bring_a_forgotten_memory_back(
    auth_client, mia_client, household_a, household_user
):
    """Recorded before the forget (by its own start time) but received long after it: the
    time-of-receipt window of the forget cannot see it, the forget's own cut-off must."""
    from datetime import timedelta

    from member_memory import consolidate
    from member_memory.models import MemberForgetCutoff
    from tests.test_member_memory_consolidate import FakeModel, _log

    mia = MemberMemory.objects.get(pk=_save(mia_client, "Mia keeps a spare key")["id"]).member
    mine = _save(auth_client, "Kevin parks on level three")
    assert auth_client.delete(f"{URL}{mine['id']}").status_code == 204
    assert MemberForgetCutoff.objects.filter(member=household_user).count() == 1

    started = timezone.now() - timedelta(hours=3)
    late = _log(household_a, household_user, age=timedelta(minutes=30), window_start=started)
    hers = _log(household_a, mia, age=timedelta(minutes=30), window_start=started)
    model = FakeModel(
        [{"text": "Kevin parks on level three", "kind": "fact", "importance": 5, "durable": True}]
    )

    report = consolidate.run(key="k", transport=model, household=household_a)

    assert MemoryConsolidation.objects.get(device_log=late).outcome == "skipped"
    assert MemoryConsolidation.objects.get(device_log=hers).outcome != "skipped"
    assert len(model.prompts) == 1  # only Mia's record reached the model
    assert report.skipped == 1
    assert not MemberMemory.objects.filter(member=household_user).exists()


def test_a_record_that_started_after_the_forget_cutoff_is_still_read(
    auth_client, household_a, household_user
):
    from datetime import timedelta

    from member_memory import consolidate
    from tests.test_member_memory_consolidate import FakeModel, _log

    mine = _save(auth_client, "Kevin parks on level three")
    assert auth_client.delete(f"{URL}{mine['id']}").status_code == 204
    fresh = _log(
        household_a,
        household_user,
        age=timedelta(minutes=30),
        # Past the forget's cut-off (the memory's own date plus the 15-minute slack): the device
        # clock runs ahead here only to put the start after it, the engine's clock being the test's.
        window_start=timezone.now() + timedelta(hours=1),
    )
    model = FakeModel([])
    consolidate.run(key="k", transport=model, household=household_a)
    assert len(model.prompts) == 1
    assert MemoryConsolidation.objects.get(device_log=fresh).outcome != "skipped"


def test_the_forget_cutoff_keeps_times_only_and_only_moves_forward(
    auth_client, household_user
):
    from member_memory.models import MemberForgetCutoff

    first = _save(auth_client, "Kevin parks on level three")
    assert auth_client.delete(f"{URL}{first['id']}").status_code == 204
    one = MemberForgetCutoff.objects.get(member=household_user).cutoff
    second = _save(auth_client, "Kevin likes the window seat")
    assert auth_client.delete(f"{URL}{second['id']}").status_code == 204
    assert MemberForgetCutoff.objects.get(member=household_user).cutoff >= one
    fields = {f.name for f in MemberForgetCutoff._meta.get_fields()}
    assert not {"text", "words", "detail"} & fields
