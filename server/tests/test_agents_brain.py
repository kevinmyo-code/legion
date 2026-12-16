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


def _device(user, name) -> APIClient:
    from household.models import DeviceToken

    _token, raw = DeviceToken.issue(user, name)
    client = APIClient()
    client.credentials(HTTP_AUTHORIZATION=f"Token {raw}")
    return client


def _household_of(user):
    from household.models import HouseholdMember

    return HouseholdMember.objects.get(user=user).household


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


