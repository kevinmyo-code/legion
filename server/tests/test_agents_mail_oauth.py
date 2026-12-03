"""Sprint 3b T4 step 6 (ADR 0099 rule 5): connecting a member's Gmail from the web app.

The consent flow on a FAKE Google (`agents/evals/fake_gmail.py`): `connect` builds the consent URL
(access_type offline, prompt consent, PKCE S256, a signed state kept in his session), `callback`
spends the state, exchanges the code, checks both scopes and stores the refresh token in Secret
Manager (the fake's `stored`), never in a table. Browser session only; a device token, a read
scope and a recruiter get nothing."""

from __future__ import annotations

import base64
import hashlib
import urllib.parse

import pytest
from django.core import signing
from rest_framework.test import APIClient

from agents.evals.fake_gmail import FakeGmail
from agents.legion.mail import gmail, grants, secrets, transport
from agents.mail_views import CALLBACK_PATH, SESSION_KEY, STATE_SALT
from agents.models import GoogleGrant
from tests.mail_canary import scan_tables

pytestmark = pytest.mark.django_db

BASE = "/api/agents/google/mail"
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


def _consent(browser) -> dict:
    url = browser.post(f"{BASE}/connect").data["url"]
    return {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlparse(url).query).items()}


def test_every_route_answers_404_while_mail_is_off(browser, monkeypatch):
    monkeypatch.delenv("LEGION_MAIL", raising=False)
    assert browser.post(f"{BASE}/connect").status_code == 404
    assert browser.get(f"{BASE}/callback").status_code == 404
    assert browser.get(f"{BASE}/status").status_code == 404
    assert browser.post(f"{BASE}/disconnect").status_code == 404


def test_the_consent_url_asks_for_offline_access_with_pkce_and_both_scopes(google, browser):
    query = _consent(browser)
    assert query["access_type"] == "offline" and query["prompt"] == "consent"
    assert query["response_type"] == "code" and query["client_id"] == "client-id.example"
    assert set(query["scope"].split()) == set(grants.SCOPES)
    assert query["redirect_uri"] == f"https://testserver{CALLBACK_PATH}"
    assert query["code_challenge_method"] == "S256"
    pending = browser.session[SESSION_KEY]
    digest = hashlib.sha256(pending["verifier"].encode()).digest()
    assert query["code_challenge"] == base64.urlsafe_b64encode(digest).rstrip(b"=").decode()
    assert query["state"] == pending["state"]


def test_connect_without_a_google_client_says_so(browser, monkeypatch):
    monkeypatch.setenv("LEGION_MAIL", "on")
    secrets.reset_caches()
    with transport.using(http=FakeGmail().http, gcp=FakeGmail().gcp):
        response = browser.post(f"{BASE}/connect")
    assert response.status_code == 503 and "Nothing was started" in response.data["detail"]
    assert SESSION_KEY not in browser.session


def test_a_completed_consent_stores_the_refresh_token_in_secret_manager_alone(
    google, browser, household_user
):
    query = _consent(browser)
    verifier = browser.session[SESSION_KEY]["verifier"]
    response = browser.get(f"{BASE}/callback", {"code": "auth-code", "state": query["state"]})
    assert response.status_code == 302 and response["Location"] == "/settings/google?mail=connected"
    # The code was exchanged with the PKCE verifier and the registered redirect.
    (sent,) = google.exchanges
    assert sent["code_verifier"] == verifier and sent["code"] == "auth-code"
    assert sent["redirect_uri"] == f"https://testserver{CALLBACK_PATH}"
    # The token is in Secret Manager's fake, not in any table.
    assert google.stored[secrets.token_secret(household_user.pk)] == NEW_REFRESH
    assert scan_tables({"refresh": NEW_REFRESH}) == []
    grant = GoogleGrant.objects.get(owner_user=household_user)
    assert grant.status == "connected" and grants.has_scopes(grant)
    # The state is spent: the same callback again is refused.
    again = browser.get(f"{BASE}/callback", {"code": "auth-code", "state": query["state"]})
    assert again["Location"] == "/settings/google?mail=expired"


@pytest.mark.parametrize("how", ["tampered", "someone_elses", "none_pending", "no_code"])
def test_a_callback_with_a_bad_state_is_refused_and_stores_nothing(
    google, browser, household_user, how
):
    query = _consent(browser)
    state, code = query["state"], "auth-code"
    if how == "tampered":
        state = state[:-3] + ("aaa" if not state.endswith("aaa") else "bbb")
    if how == "someone_elses":
        state = signing.dumps({"n": "x", "u": "not-this-user"}, salt=STATE_SALT)
        session = browser.session
        session[SESSION_KEY] = {**session[SESSION_KEY], "state": state}
        session.save()
    if how == "none_pending":
        session = browser.session
        del session[SESSION_KEY]
        session.save()
    if how == "no_code":
        code = ""
    response = browser.get(f"{BASE}/callback", {"code": code, "state": state})
    assert response["Location"] == "/settings/google?mail=expired"
    assert google.exchanges == [] and not GoogleGrant.objects.exists()
    assert secrets.token_secret(household_user.pk) not in google.stored


def test_a_denied_consent_stores_nothing(google, browser):
    _consent(browser)
    response = browser.get(f"{BASE}/callback", {"error": "access_denied"})
    assert response["Location"] == "/settings/google?mail=denied"
    assert not GoogleGrant.objects.exists()


def test_a_grant_missing_a_scope_is_not_stored(google, browser, household_user):
    google.granted_scope = "https://www.googleapis.com/auth/gmail.readonly"
    query = _consent(browser)
    response = browser.get(f"{BASE}/callback", {"code": "c", "state": query["state"]})
    assert response["Location"] == "/settings/google?mail=scopes"
    assert secrets.token_secret(household_user.pk) not in google.stored
    assert not GoogleGrant.objects.exists()


@pytest.mark.parametrize("fault", ["no_refresh_token", "google_refused"])
def test_a_failed_exchange_is_a_failure_word_and_nothing_stored(
    google, browser, household_user, fault
):
    if fault == "no_refresh_token":
        google.omit_refresh_token = True
    else:
        google.exchange_status = 400
    query = _consent(browser)
    response = browser.get(f"{BASE}/callback", {"code": "c", "state": query["state"]})
    assert response["Location"] == "/settings/google?mail=failed"
    assert secrets.token_secret(household_user.pk) not in google.stored
    assert not GoogleGrant.objects.exists()


def test_status_says_not_connected_connected_and_lapsed(google, browser, household_user):
    assert browser.get(f"{BASE}/status").data["status"] == "not_connected"
    query = _consent(browser)
    browser.get(f"{BASE}/callback", {"code": "c", "state": query["state"]})
    said = browser.get(f"{BASE}/status").data
    assert said["status"] == "connected" and said["scopes_ok"] and said["connected_at"]
    grants.mark_lapsed(grants.get(household_user))
    assert browser.get(f"{BASE}/status").data["status"] == "lapsed"


def test_disconnect_revokes_deletes_the_secret_and_the_row(google, browser, household_user):
    query = _consent(browser)
    browser.get(f"{BASE}/callback", {"code": "c", "state": query["state"]})
    response = browser.post(f"{BASE}/disconnect")
    assert response.status_code == 200 and response.data["status"] == "not_connected"
    assert google.revoked == 1
    assert secrets.token_secret(household_user.pk) not in google.stored
    assert not GoogleGrant.objects.exists()
    # Disconnecting again is not an error.
    assert browser.post(f"{BASE}/disconnect").status_code == 200


def test_a_device_token_never_connects_or_reads_mail(google, auth_client):
    # `auth_client` carries the member's own write-scoped device token: still not a browser session.
    for call in (
        lambda: auth_client.post(f"{BASE}/connect"),
        lambda: auth_client.get(f"{BASE}/status"),
        lambda: auth_client.post(f"{BASE}/disconnect"),
    ):
        assert call().status_code in (401, 403)


def test_the_four_routes_are_classified_for_the_recruiter_walk():
    # The walk of every routed view, and the refusal in words, is `tests/test_recruiter.py`'s.
    from household.recruiter_routes import RECRUITER_DENIED

    for name in ("Connect", "Callback", "Status", "Disconnect"):
        assert f"agents.mail_views.Mail{name}View" in RECRUITER_DENIED


def test_a_lapsed_member_who_connects_again_works_again(
    google, browser, household_user, household_a
):
    grants.mark_connected(household_user, household_a, "x")
    grants.mark_lapsed(grants.get(household_user))
    query = _consent(browser)
    browser.get(f"{BASE}/callback", {"code": "c", "state": query["state"]})
    assert grants.get(household_user).status == "connected"
