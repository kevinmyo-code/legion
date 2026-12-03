"""Sprint 3b T4 step 2 (ADR 0099 rule 5): the `GoogleGrant` row and `agents_conversation.mail_draft`.

A grant says which scopes a member gave the engine and whether it still works. It holds no token.
It is private to its member (`OWNER_PATHS`, ADR 0052), guarded in the database, one per member per
service, and deleted with the user. Invented members only."""

from __future__ import annotations

import pytest
from django.db import IntegrityError, connection, transaction

from agents.evals.runner import member_request
from agents.legion.mail import grants
from agents.models import AgentConversation, GoogleGrant
from household import tenancy
from household.tenancy import visible
from tests.conftest import _member

pytestmark = pytest.mark.django_db


@pytest.fixture
def mia(household_a):
    return _member(household_a, "mia-grant@example.com")


def test_the_table_is_registered_in_every_tenancy_list():
    assert "agents_google_grant" in tenancy.TENANT_TABLES
    assert "agents_google_grant" in tenancy.DJANGO_MANAGED_TENANT_TABLES
    assert tenancy.OWNER_PATHS["agents_google_grant"] == "owner_user"


def test_a_grant_is_private_to_its_member(household_user, household_a, mia):
    grants.mark_connected(household_user, household_a, " ".join(grants.SCOPES))
    assert visible(GoogleGrant, member_request(household_user)).count() == 1
    assert not visible(GoogleGrant, member_request(mia)).exists()


def test_the_database_refuses_a_grant_owned_by_a_non_member(household_a, household_user, user_b):
    fields = {"service": "mail", "scopes": "x"}
    with pytest.raises(IntegrityError), transaction.atomic():
        GoogleGrant.objects.create(household=household_a, owner_user=user_b, **fields)
    row = GoogleGrant.objects.create(household=household_a, owner_user=household_user, **fields)
    with pytest.raises(IntegrityError), transaction.atomic():
        GoogleGrant.objects.filter(pk=row.pk).update(owner_user=user_b)


def test_one_grant_per_member_and_service_and_only_known_values(household_user, household_a):
    GoogleGrant.objects.create(household=household_a, owner_user=household_user, service="mail")
    with pytest.raises(IntegrityError), transaction.atomic():
        GoogleGrant.objects.create(household=household_a, owner_user=household_user, service="mail")
    with pytest.raises(IntegrityError), transaction.atomic():
        GoogleGrant.objects.create(household=household_a, owner_user=household_user, service="x")
    with pytest.raises(IntegrityError), transaction.atomic():
        GoogleGrant.objects.filter(owner_user=household_user).update(status="open")


def test_connecting_again_after_a_lapse_makes_it_work_again(household_user, household_a):
    first = grants.mark_connected(household_user, household_a, "a b")
    grants.mark_lapsed(first)
    assert GoogleGrant.objects.get(pk=first.pk).status == "lapsed"
    again = grants.mark_connected(household_user, household_a, " ".join(grants.SCOPES))
    assert again.pk == first.pk and again.status == "connected" and again.lapsed_at is None
    assert grants.has_scopes(again)


def test_a_grant_has_no_column_that_could_hold_a_token():
    with connection.cursor() as cursor:
        cursor.execute(
            "select column_name from information_schema.columns "
            "where table_name = 'agents_google_grant'"
        )
        columns = {row[0] for row in cursor.fetchall()}
    assert not {c for c in columns if "token" in c or "secret" in c}


def test_a_member_who_is_deleted_takes_the_grant_with_him(household_a, mia):
    grants.mark_connected(mia, household_a, "x")
    mia.delete()
    assert not GoogleGrant.objects.filter(owner_user_id=mia.pk).exists()


def test_the_conversation_draft_column_is_nullable_and_json(household_user, household_a):
    row = AgentConversation.objects.create(
        household=household_a, owner_user=household_user, client="phone"
    )
    assert row.mail_draft is None
    row.mail_draft = {"draft_id": "d", "seq": 1, "at": 1.0, "tried_sha256": None}
    row.save()
    assert AgentConversation.objects.get(pk=row.pk).mail_draft["draft_id"] == "d"
