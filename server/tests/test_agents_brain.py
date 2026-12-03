"""engine-brain ticket 04, debt (g): the member's own engine-brain switch, `GET` and
`PUT /api/agents/brain`, stored per member (`agents_member_brain`) rather than per device.

Off for everyone until the member turns it on; his choice follows him to a new device; the
operator's per-member override and the force switch beat it; a head unit reads it and never
changes it. Every device and member below is invented.
"""

from __future__ import annotations

import pytest
from django.db import IntegrityError, transaction
from rest_framework.test import APIClient

from agents.legion import limbs
from agents.legion.flags import TURN_ENV
from agents.legion.limbs import BRAIN_DEFAULT_ENV, BRAIN_FORCE_ENV, CONTRACT_VERSION
from agents.models import MemberBrain

pytestmark = pytest.mark.django_db

_MANIFEST = {
    "contract_version": CONTRACT_VERSION,
    "kind": "phone",
    "app_version": "2026-01-01-abc1234",
    "tools": [],
}


@pytest.fixture
def switched_on(monkeypatch):
    monkeypatch.setenv(TURN_ENV, "on")
    monkeypatch.delenv(BRAIN_DEFAULT_ENV, raising=False)
    monkeypatch.delenv(BRAIN_FORCE_ENV, raising=False)


def _choose(client, brain) -> None:
    """The member's own Settings choice, as the phone's switch sends it."""
    response = client.put("/api/agents/brain", {"brain": brain}, format="json")
    assert response.status_code == 200, response.data


def _device(user, name) -> APIClient:
    from household.models import DeviceToken

    _token, raw = DeviceToken.issue(user, name)
    client = APIClient()
    client.credentials(HTTP_AUTHORIZATION=f"Token {raw}")
    return client


def _household_of(user):
    from household.models import HouseholdMember

    return HouseholdMember.objects.get(user=user).household


def test_off_for_everyone_until_the_member_turns_it_on(auth_client, switched_on):
    response = auth_client.get("/api/agents/brain")
    assert response.status_code == 200
    assert response.data == {
        "asked": None,
        "brain": "phone",
        "brain_reason": "default",
        "engine_answering": True,
        "answer_on_engine": False,
        "words": limbs.OFF_WORDS,
    }
    assert not MemberBrain.objects.exists()


def test_turning_it_on_and_back_off(auth_client, switched_on):
    on = auth_client.put("/api/agents/brain", {"brain": "engine"}, format="json")
    assert on.status_code == 200
    assert (on.data["asked"], on.data["brain"], on.data["brain_reason"]) == (
        "engine",
        "engine",
        "asked",
    )
    assert on.data["answer_on_engine"] is True
    assert "Your voice is sent to the engine" in on.data["words"]
    off = auth_client.put("/api/agents/brain", {"brain": "phone"}, format="json")
    assert off.status_code == 200
    assert (off.data["brain"], off.data["answer_on_engine"]) == ("phone", False)
    assert off.data["words"] == limbs.OFF_WORDS
    assert MemberBrain.objects.get().asked == "phone"


def test_a_new_device_inherits_the_members_choice(auth_client, household_user, switched_on):
    """The point of debt (g): the choice is the member's, not the device's."""
    _choose(auth_client, "engine")
    second = _device(household_user, "Invented second phone")
    assert second.get("/api/agents/brain").data["answer_on_engine"] is True
    attached = second.post("/api/agents/limb", _MANIFEST, format="json")
    assert attached.status_code == 200
    assert (attached.data["brain"], attached.data["brain_reason"]) == ("engine", "asked")


def test_saved_while_the_engine_answers_no_turns_says_so(auth_client, monkeypatch):
    monkeypatch.delenv(TURN_ENV, raising=False)
    response = auth_client.put("/api/agents/brain", {"brain": "engine"}, format="json")
    assert response.status_code == 200, response.data
    assert (response.data["brain"], response.data["engine_answering"]) == ("engine", False)
    assert response.data["answer_on_engine"] is False
    assert response.data["words"] == limbs.NOT_ANSWERING_WORDS
    assert MemberBrain.objects.get().asked == "engine"


def test_the_operators_override_beats_his_choice(auth_client, household_user, switched_on):
    _choose(auth_client, "engine")
    MemberBrain.objects.update(override="phone")
    read = auth_client.get("/api/agents/brain").data
    assert (read["asked"], read["brain"], read["brain_reason"]) == ("engine", "phone", "override")
    assert read["answer_on_engine"] is False and read["words"] == limbs.OVERRIDE_WORDS["phone"]
    # His own switch changes his choice, never the override.
    auth_client.put("/api/agents/brain", {"brain": "engine"}, format="json")
    assert MemberBrain.objects.get().override == "phone"


def test_the_force_switch_beats_everything(auth_client, switched_on, monkeypatch):
    _choose(auth_client, "engine")
    monkeypatch.setenv(BRAIN_FORCE_ENV, "phone")
    read = auth_client.get("/api/agents/brain").data
    assert (read["brain"], read["brain_reason"], read["answer_on_engine"]) == (
        "phone",
        "forced",
        False,
    )
    assert read["words"] == limbs.FORCED_WORDS["phone"]


def test_the_server_default_applies_only_where_he_never_chose(
    auth_client, switched_on, monkeypatch
):
    monkeypatch.setenv(BRAIN_DEFAULT_ENV, "engine")
    assert auth_client.get("/api/agents/brain").data["brain_reason"] == "default"
    assert auth_client.get("/api/agents/brain").data["brain"] == "engine"
    auth_client.put("/api/agents/brain", {"brain": "phone"}, format="json")
    assert auth_client.get("/api/agents/brain").data["brain"] == "phone"


@pytest.mark.parametrize("body", [{"brain": "cloud"}, {}, {"brain": None}, {"override": "engine"}])
def test_anything_but_phone_or_engine_changes_nothing(auth_client, switched_on, body):
    response = auth_client.put("/api/agents/brain", body, format="json")
    assert response.status_code == 400
    assert response.data["code"] == "brain_invalid"
    assert response.data["detail"].startswith("Nothing was changed.")
    assert not MemberBrain.objects.exists()


def test_a_client_never_writes_the_override(auth_client, switched_on):
    auth_client.put("/api/agents/brain", {"brain": "engine", "override": "phone"}, format="json")
    assert MemberBrain.objects.get().override is None


def test_one_members_choice_is_not_anothers(auth_client, household_user, household_a, switched_on):
    from tests.conftest import _member

    mia = _member(household_a, "mia@example.com")
    _choose(auth_client, "engine")
    mias = _device(mia, "Invented phone of Mia")
    assert mias.get("/api/agents/brain").data["brain"] == "phone"
    assert mias.post("/api/agents/limb", _MANIFEST, format="json").data["brain"] == "phone"


def test_a_read_only_token_cannot_change_it(household_user, switched_on):
    from household.models import DeviceToken

    _token, raw = DeviceToken.issue(household_user, "Invented reader", scope="read")
    client = APIClient()
    client.credentials(HTTP_AUTHORIZATION=f"Token {raw}")
    assert client.get("/api/agents/brain").status_code == 200
    assert client.put("/api/agents/brain", {"brain": "engine"}, format="json").status_code == 403
    assert not MemberBrain.objects.exists()


def test_a_head_unit_reads_it_and_never_changes_it(household_a, household_user, switched_on):
    from headunit_signin.models import HeadUnitCredential

    auth = _device(household_user, "Invented phone")
    _choose(auth, "engine")
    _unit, raw = HeadUnitCredential.mint(
        household=household_a, owner_user=household_user, label="Invented unit"
    )
    unit = APIClient()
    unit.credentials(HTTP_AUTHORIZATION=f"Token {raw}")
    read = unit.get("/api/agents/brain")
    assert read.status_code == 200 and read.data["brain"] == "engine"
    refused = unit.put("/api/agents/brain", {"brain": "phone"}, format="json")
    assert refused.status_code in (401, 403)
    assert MemberBrain.objects.get().asked == "engine"


def test_a_member_row_is_private_and_guarded(household_a, household_user, user_b):
    from agents.evals.runner import member_request
    from household.tenancy import visible

    row = MemberBrain.objects.create(household=household_a, owner_user=household_user)
    assert visible(MemberBrain, member_request(household_user)).count() == 1
    with pytest.raises(IntegrityError), transaction.atomic():
        MemberBrain.objects.create(household=household_a, owner_user=user_b)
    with pytest.raises(IntegrityError), transaction.atomic():
        MemberBrain.objects.filter(pk=row.pk).update(owner_user=user_b)
    with pytest.raises(IntegrityError), transaction.atomic():
        MemberBrain.objects.create(household=household_a, owner_user=household_user)
    with pytest.raises(IntegrityError), transaction.atomic():
        MemberBrain.objects.filter(pk=row.pk).update(asked="cloud")


def test_a_deleted_member_takes_the_row_with_them(household_a, household_user):
    MemberBrain.objects.create(household=household_a, owner_user=household_user, asked="engine")
    household_user.delete()
    assert not MemberBrain.objects.exists()


def test_a_device_whose_member_chose_the_phone_gets_no_engine_turn(auth_client, switched_on):
    assert auth_client.post("/api/agents/limb", _MANIFEST, format="json").status_code == 200
    response = auth_client.post("/api/agents/turn", {"transcript": "hello"}, format="json")
    assert response.status_code == 409 and response.data["code"] == "brain_phone"


# ---- the brain is the member's, so a caller with no limb is checked too (3b T0) -----------------


def _caller_without_a_limb(kind, household_a, household_user) -> APIClient:
    """A browser session, a head unit's token, or a phone token that never attached: none has a
    `Limb` row, which is what the first version of the check skipped."""
    if kind == "browser":
        from tests.test_assistant import browser

        return browser(household_user)
    if kind == "headunit":
        from headunit_signin.models import HeadUnitCredential

        _unit, raw = HeadUnitCredential.mint(
            household=household_a, owner_user=household_user, label="Invented unit"
        )
        client = APIClient()
        client.credentials(HTTP_AUTHORIZATION=f"Token {raw}")
        return client
    return _device(household_user, "Invented unattached phone")


@pytest.mark.parametrize("kind", ["browser", "headunit", "unattached_phone"])
def test_a_caller_with_no_limb_gets_the_members_brain_not_a_free_pass(
    kind, household_a, household_user, switched_on, monkeypatch
):
    from agents.models import Limb

    # No Gemini key: a turn the brain check lets through stops at 503 `no_key` before any model or
    # speech call, so "opened" is a named refusal further in, not any error that is not a 409.
    monkeypatch.delenv("LEGION_GEMINI_KEY", raising=False)
    caller = _caller_without_a_limb(kind, household_a, household_user)
    assert not Limb.objects.exists()
    body = {"transcript": "hello"}
    refused = caller.post("/api/agents/turn", body, format="json")
    assert refused.status_code == 409 and refused.data["code"] == "brain_phone"
    # The member's own choice opens it: the caller resolves the same brain a limb would.
    MemberBrain.objects.create(household=household_a, owner_user=household_user, asked="engine")
    opened = caller.post("/api/agents/turn", body, format="json")
    assert opened.status_code == 503 and opened.data["code"] == "no_key"
