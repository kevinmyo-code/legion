"""The member's Google mail connection (ADR 0099 rule 5, sprint 3b T4): four routes under
`/api/agents/google/mail/`, used by the web app's Settings > Google page.

- `POST connect`: starts Google's consent (authorization-code flow, `access_type=offline`,
  `prompt=consent`, PKCE S256). The `state` is signed (`django.core.signing`, bound to the member,
  ten minutes) AND must equal the copy kept in his server-side session, which also holds the PKCE
  verifier; the callback spends both. Answers `{url}` for the page to go to.
- `GET callback`: where Google sends him back. Exchanges the code, checks the grant carries both
  scopes, stores the refresh token in Secret Manager (`mail/secrets.py`: never Postgres) and marks
  the `GoogleGrant` row connected. Always ends in a redirect to the Settings page with a short
  result word; nothing about what went wrong beyond that word is put in a URL.
- `GET status`: not connected, connected or lapsed, for the page.
- `POST disconnect`: revokes at Google (best effort), deletes the secret and the row.

**Member only, browser session only.** A device token (the phone's, the Claude worker's) is
refused in words (`_MailView.initial`); it authenticates only so a recruiter's token meets the
household fence's own refusal like on every route, and a recruiter's visit is denied by
`household.recruiter_routes`. All four answer 404 while `LEGION_MAIL` is off.

The routes live under `/api/agents/` rather than `/api/google/` because `server/legion/urls.py` is
a frozen live path (`deploy/ship_checks.py`); the redirect URI Kevin registers is therefore
`https://<engine host>/api/agents/google/mail/callback`.
"""

from __future__ import annotations

import base64
import hashlib
import secrets as stdlib_secrets
import time
import urllib.parse

from django.core import signing
from django.http import HttpResponseRedirect
from drf_spectacular.utils import OpenApiParameter, OpenApiResponse, extend_schema
from rest_framework import exceptions, serializers, status
from rest_framework.authentication import SessionAuthentication
from rest_framework.response import Response
from rest_framework.views import APIView

from agents.legion import flags
from agents.legion.mail import gmail, grants, secrets, transport
from api.schema import DetailSerializer
from household.authentication import DeviceTokenAuthentication
from household.models import DeviceToken
from household.permissions import IsHouseholdMember
from household.tenancy import household_of

AUTH_URI = "https://accounts.google.com/o/oauth2/v2/auth"
TOKEN_URI = "https://oauth2.googleapis.com/token"
REVOKE_URI = "https://oauth2.googleapis.com/revoke"
CALLBACK_PATH = "/api/agents/google/mail/callback"
SETTINGS_PATH = "/settings/google"
SESSION_KEY = "google_mail_oauth"
STATE_SALT = "legion.google.mail.state"
STATE_MAX_AGE_S = 600
MAIL_TAGS = ["agents"]
OFF_WORDS = "Mail on the engine is switched off."
TOKEN_WORDS = (
    "Nothing was done: Gmail is connected from the web app's Settings, in a browser signed in "
    "as the member. A device token cannot connect or read it."
)

# The result words the Settings page reads from `?mail=`.
RESULT_CONNECTED = "connected"
RESULT_DENIED = "denied"
RESULT_EXPIRED = "expired"
RESULT_FAILED = "failed"
RESULT_SCOPES = "scopes"

NOT_SET_UP = (
    "Nothing was started: this engine has no Google client set up for mail yet, so there is "
    "nothing to connect to. Whoever runs the engine sets it up first (README, Mail)."
)


class MailConnectSerializer(serializers.Serializer):
    url = serializers.CharField(help_text="Google's consent page: the browser goes there next.")


class MailStatusSerializer(serializers.Serializer):
    enabled = serializers.BooleanField(help_text="Mail is switched on for this engine.")
    status = serializers.ChoiceField(
        choices=["not_connected", "connected", "lapsed"],
        help_text="`lapsed`: Google ended the consent (Testing status: every 7 days).",
    )
    connected_at = serializers.DateTimeField(allow_null=True)
    last_ok_at = serializers.DateTimeField(allow_null=True)
    scopes_ok = serializers.BooleanField(help_text="Both Gmail scopes were granted.")


def _redirect_uri(request) -> str:
    uri = request.build_absolute_uri(CALLBACK_PATH)
    # Behind the engine's proxy the request may look like http; Google's client lists https only.
    return uri.replace("http://", "https://", 1) if not uri.startswith("http://localhost") else uri


def _challenge(verifier: str) -> str:
    digest = hashlib.sha256(verifier.encode()).digest()
    return base64.urlsafe_b64encode(digest).rstrip(b"=").decode()


def _back(result: str) -> HttpResponseRedirect:
    return HttpResponseRedirect(f"{SETTINGS_PATH}?mail={result}")


class _MailView(APIView):
    # A comment, not a docstring: the schema generator would publish a docstring as the
    # description of every subclass.
    # A device token is accepted to AUTHENTICATE only so the household fence sees who is asking
    # (a recruiter's token is refused there in the fence's own words, as on every route); `initial`
    # then refuses any token: connecting mail is a browser session's job.
    authentication_classes = [DeviceTokenAuthentication, SessionAuthentication]
    permission_classes = [IsHouseholdMember]

    def initial(self, request, *args, **kwargs):
        super().initial(request, *args, **kwargs)
        if isinstance(request.auth, DeviceToken):
            raise exceptions.PermissionDenied(TOKEN_WORDS)
        if not flags.mail_enabled():
            raise exceptions.NotFound(OFF_WORDS)


class MailConnectView(_MailView):
    @extend_schema(
        tags=MAIL_TAGS,
        operation_id="api_agents_google_mail_connect",
        summary="Start the member's Google consent for mail",
        request=None,
        responses={
            200: MailConnectSerializer,
            404: OpenApiResponse(DetailSerializer, description="Mail is switched off."),
            503: OpenApiResponse(DetailSerializer, description="No Google client is set up."),
        },
    )
    def post(self, request):
        try:
            client = secrets.oauth_client()
        except secrets.SecretsError:
            return Response({"detail": NOT_SET_UP}, status=status.HTTP_503_SERVICE_UNAVAILABLE)
        nonce = stdlib_secrets.token_urlsafe(24)
        verifier = stdlib_secrets.token_urlsafe(64)
        state = signing.dumps({"n": nonce, "u": str(request.user.pk)}, salt=STATE_SALT)
        request.session[SESSION_KEY] = {"state": state, "verifier": verifier, "at": time.time()}
        query = urllib.parse.urlencode(
            {
                "client_id": client["client_id"],
                "redirect_uri": _redirect_uri(request),
                "response_type": "code",
                "scope": " ".join(grants.SCOPES),
                "access_type": "offline",
                # Without it Google returns a refresh token only the first time ever.
                "prompt": "consent",
                "include_granted_scopes": "false",
                "state": state,
                "code_challenge": _challenge(verifier),
                "code_challenge_method": "S256",
            }
        )
        return Response({"url": f"{AUTH_URI}?{query}"})


class MailCallbackView(_MailView):
    @extend_schema(
        tags=MAIL_TAGS,
        operation_id="api_agents_google_mail_callback",
        summary="Where Google sends the member back after consent",
        parameters=[
            OpenApiParameter("code", str, required=False),
            OpenApiParameter("state", str, required=False),
            OpenApiParameter("error", str, required=False),
        ],
        responses={302: OpenApiResponse(description="To Settings, with `?mail=<result>`.")},
    )
    def get(self, request):
        pending = request.session.pop(SESSION_KEY, None)
        if request.query_params.get("error"):
            return _back(RESULT_DENIED)
        returned = request.query_params.get("state", "")
        code = request.query_params.get("code", "")
        if not pending or not code or returned != pending.get("state"):
            return _back(RESULT_EXPIRED)
        try:
            signed = signing.loads(returned, salt=STATE_SALT, max_age=STATE_MAX_AGE_S)
        except signing.BadSignature:
            return _back(RESULT_EXPIRED)
        if signed.get("u") != str(request.user.pk):
            return _back(RESULT_EXPIRED)
        try:
            tokens = self._exchange(request, code, pending["verifier"])
        except (secrets.SecretsError, transport.TransportError):
            return _back(RESULT_FAILED)
        if tokens is None:
            return _back(RESULT_FAILED)
        granted = str(tokens.get("scope", ""))
        if not set(grants.SCOPES) <= set(granted.split()):
            return _back(RESULT_SCOPES)
        refresh = tokens.get("refresh_token")
        if not refresh:
            return _back(RESULT_FAILED)
        try:
            secrets.store_refresh_token(request.user.pk, refresh)
        except (secrets.SecretsError, transport.TransportError):
            return _back(RESULT_FAILED)
        grants.mark_connected(request.user, household_of(request), granted)
        gmail.reset_caches()
        return _back(RESULT_CONNECTED)

    @staticmethod
    def _exchange(request, code: str, verifier: str) -> dict | None:
        client = secrets.oauth_client()
        body = urllib.parse.urlencode(
            {
                "code": code,
                "client_id": client["client_id"],
                "client_secret": client["client_secret"],
                "redirect_uri": _redirect_uri(request),
                "grant_type": "authorization_code",
                "code_verifier": verifier,
            }
        ).encode()
        response = transport.http(
            "POST", TOKEN_URI, {"Content-Type": "application/x-www-form-urlencoded"}, body
        )
        return response.json() if response.status == 200 else None


class MailStatusView(_MailView):
    @extend_schema(
        tags=MAIL_TAGS,
        operation_id="api_agents_google_mail_status",
        summary="Whether the member's Gmail is connected to the engine",
        responses={
            200: MailStatusSerializer,
            404: OpenApiResponse(DetailSerializer, description="Mail is switched off."),
        },
    )
    def get(self, request):
        grant = grants.get(request.user)
        if grant is None:
            return Response(
                {
                    "enabled": True,
                    "status": "not_connected",
                    "connected_at": None,
                    "last_ok_at": None,
                    "scopes_ok": False,
                }
            )
        return Response(
            {
                "enabled": True,
                "status": grant.status,
                "connected_at": grant.connected_at,
                "last_ok_at": grant.last_ok_at,
                "scopes_ok": grants.has_scopes(grant),
            }
        )


class MailDisconnectView(_MailView):
    @extend_schema(
        tags=MAIL_TAGS,
        operation_id="api_agents_google_mail_disconnect",
        summary="Disconnect the member's Gmail from the engine",
        request=None,
        responses={
            200: MailStatusSerializer,
            404: OpenApiResponse(DetailSerializer, description="Mail is switched off."),
            502: OpenApiResponse(DetailSerializer, description="The token could not be removed."),
        },
    )
    def post(self, request):
        user = request.user
        try:
            token = secrets.refresh_token(user.pk)
            self._revoke(token)
        except secrets.SecretsError:
            pass  # nothing stored, or it cannot be read: there is nothing to revoke
        try:
            secrets.forget(user.pk)
        except (secrets.SecretsError, transport.TransportError):
            return Response(
                {
                    "detail": (
                        "Nothing was disconnected: the engine could not remove the saved "
                        "Google token, so mail stays connected. Try again."
                    )
                },
                status=status.HTTP_502_BAD_GATEWAY,
            )
        grants.drop(user)
        gmail.reset_caches()
        return Response(
            {
                "enabled": True,
                "status": "not_connected",
                "connected_at": None,
                "last_ok_at": None,
                "scopes_ok": False,
            }
        )

    @staticmethod
    def _revoke(token: str) -> None:
        try:
            transport.http(
                "POST",
                REVOKE_URI,
                {"Content-Type": "application/x-www-form-urlencoded"},
                urllib.parse.urlencode({"token": token}).encode(),
            )
        except transport.TransportError:
            pass  # best effort: deleting our copy is what disconnects the engine
