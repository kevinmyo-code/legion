"""Secret Manager over REST, for the two secrets mail needs (ADR 0099 rule 5).

- `LEGION_GMAIL_OAUTH_CLIENT`: the household's own Google web OAuth client, JSON
  `{"client_id": ..., "client_secret": ...}`. Created by Kevin once (README "Mail"). Read at use,
  never mounted as an environment variable, so an engine without it still boots and ships.
- `LEGION_GMAIL_TOKEN_<member id>`: one member's refresh token, one version per consent. Created by
  the engine at the OAuth callback, read when an access token is needed, deleted on disconnect.
  **Never Postgres, never a log** (`GoogleGrant` records only that the grant exists).

REST rather than `google-cloud-secret-manager`: that library is not in `requirements.txt`, and a new
dependency has no gate on a ship (`deploy/ship_checks.py` FROZEN). The engine's own service account
authenticates (`transport.gcp`), through the same injectable seam as everything else here.

A secret's value is never put in an exception message or a log line: errors say what failed and
for which secret NAME.
"""

from __future__ import annotations

import base64
import json
import time
import urllib.parse

from agents.legion.mail import transport

BASE = "https://secretmanager.googleapis.com/v1"
CLIENT_SECRET = "LEGION_GMAIL_OAUTH_CLIENT"
CLIENT_TTL_S = 600
GCP_TTL_S = 50 * 60


class SecretsError(Exception):
    """Secret Manager did not do it. The message is words and a secret NAME, never a value."""


class NotConfigured(SecretsError):
    """The secret does not exist (not created yet, or the member never connected)."""


def token_secret(user_id) -> str:
    return f"LEGION_GMAIL_TOKEN_{str(user_id).replace('-', '')}"


_gcp_cache: tuple[float, str, str] | None = None
_client_cache: tuple[float, dict] | None = None


def reset_caches() -> None:
    global _gcp_cache, _client_cache
    _gcp_cache = _client_cache = None


def _gcp() -> tuple[str, str]:
    global _gcp_cache
    now = time.monotonic()
    if _gcp_cache is None or _gcp_cache[0] < now:
        token, project = transport.gcp()
        if not token or not project:
            raise SecretsError("the engine has no Google project or credentials to read secrets")
        _gcp_cache = (now + GCP_TTL_S, token, project)
    return _gcp_cache[1], _gcp_cache[2]


def _call(method: str, path: str, secret: str, body: dict | None = None) -> transport.Response:
    try:
        token, project = _gcp()
        raw = json.dumps(body).encode() if body is not None else None
        response = transport.http(
            method,
            f"{BASE}/projects/{urllib.parse.quote(project)}/{path}",
            {"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
            raw,
        )
    except transport.TransportError as exc:
        raise SecretsError(f"Secret Manager could not be reached for {secret} ({exc})") from None
    return response


def access(secret: str) -> str:
    """The secret's latest version. `NotConfigured` when the secret or its version is absent."""
    response = _call("GET", f"secrets/{secret}/versions/latest:access", secret)
    if response.status == 404:
        raise NotConfigured(f"{secret} does not exist")
    if response.status != 200:
        raise SecretsError(f"Secret Manager refused {secret} (HTTP {response.status})")
    data = (response.json().get("payload") or {}).get("data") or ""
    try:
        return base64.b64decode(data).decode()
    except (ValueError, UnicodeDecodeError):
        raise SecretsError(f"{secret} holds no readable value") from None


def put(secret: str, value: str) -> None:
    """A new version of `secret`, creating the secret when it is absent."""
    created = _call(
        "POST",
        f"secrets?secretId={urllib.parse.quote(secret)}",
        secret,
        {"replication": {"automatic": {}}},
    )
    if created.status not in (200, 409):
        raise SecretsError(f"Secret Manager would not create {secret} (HTTP {created.status})")
    added = _call(
        "POST",
        f"secrets/{secret}:addVersion",
        secret,
        {"payload": {"data": base64.b64encode(value.encode()).decode()}},
    )
    if added.status != 200:
        raise SecretsError(f"Secret Manager would not store {secret} (HTTP {added.status})")


def delete(secret: str) -> None:
    response = _call("DELETE", f"secrets/{secret}", secret)
    if response.status not in (200, 404):
        raise SecretsError(f"Secret Manager would not delete {secret} (HTTP {response.status})")


def oauth_client() -> dict:
    """`{"client_id", "client_secret"}`, cached for ten minutes in this process."""
    global _client_cache
    now = time.monotonic()
    if _client_cache is None or _client_cache[0] < now:
        try:
            parsed = json.loads(access(CLIENT_SECRET))
        except ValueError:
            raise SecretsError(f"{CLIENT_SECRET} is not the client's JSON") from None
        if not parsed.get("client_id") or not parsed.get("client_secret"):
            raise SecretsError(f"{CLIENT_SECRET} lacks client_id or client_secret")
        _client_cache = (now + CLIENT_TTL_S, parsed)
    return _client_cache[1]


def refresh_token(user_id) -> str:
    return access(token_secret(user_id))


def store_refresh_token(user_id, value: str) -> None:
    put(token_secret(user_id), value)


def forget(user_id) -> None:
    delete(token_secret(user_id))
