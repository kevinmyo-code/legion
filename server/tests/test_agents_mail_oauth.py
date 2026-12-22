"""Sprint 3b T4 step 6 (ADR 0099 rule 5): connecting a member's Gmail from the web app.

The consent flow on a FAKE Google (`agents/evals/fake_gmail.py`): `connect` builds the consent URL
(access_type offline, prompt consent, PKCE S256, a signed state kept in his session), `callback`
spends the state, exchanges the code, checks both scopes and stores the refresh token in Secret
Manager (the fake's `stored`), never in a table. Browser session only; a device token, a read
scope and a recruiter get nothing."""

from __future__ import annotations

import pytest
from rest_framework.test import APIClient

from agents.evals.fake_gmail import FakeGmail
from agents.legion.mail import gmail, secrets, transport

pytestmark = pytest.mark.django_db

NEW_REFRESH = "NEW-REFRESH-CANARY-9c2"


@pytest.fixture
def google(monkeypatch):
    monkeypatch.setenv("LEGION_MAIL", "on")
    fake = FakeGmail(new_refresh_token=NEW_REFRESH)
    # The household's own OAuth client is in Secret Manager; the member has not connected yet.
    fake.stored[secrets.CLIENT_SECRET] = (
        '{"client_id": "client-id.example", "client_secret": "client-secret-not-real"}'
    )
    gmail.reset_caches()
    secrets.reset_caches()
    with transport.using(http=fake.http, gcp=fake.gcp):
        yield fake
    gmail.reset_caches()
    secrets.reset_caches()


@pytest.fixture
def browser(household_user):
    client = APIClient()
    client.force_login(household_user)
    return client
