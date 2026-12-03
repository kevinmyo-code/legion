"""The ONE place the engine's mail code reaches the network (ADR 0099, sprint 3b T4).

Gmail, Google's OAuth token endpoint and Secret Manager all go through the two seams here, so a
test, the eval runner or a local session can put a fake behind them and never touch Google:

- `http`: `(method, url, headers, body) -> Response`, the shape `ingest/drive.py` uses.
- `gcp`: `() -> (access_token, project_id)` for the engine's own service account, which Secret
  Manager's REST API wants (`google.auth.default()` in production).

**The real ones refuse to run under pytest or the eval runner** (`forbidden()`): a developer laptop
with `gcloud` on its path resolves REAL application-default credentials, and a test that forgot to
install a fake would then read a real mailbox. Refusing is the test-wide deny; a test that needs
the real function's own code (its URL handling) installs nothing and calls
monkeypatches `transport.forbidden` to False and points `real_http` at a local server instead.

**Never logged.** A mail URL carries the search query (`q=`) and a body carries mail; neither this
module nor its callers log either, and every failure is reduced to its exception class name
(`TransportError`), never the exception's own text (urllib puts the URL in some).
"""

from __future__ import annotations

import contextlib
import json
import os
import urllib.request
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field

TIMEOUT_SECONDS = 20


@dataclass
class Response:
    status: int
    headers: dict[str, str] = field(default_factory=dict)
    body: bytes = b""

    def json(self):
        return json.loads(self.body or b"{}")


Http = Callable[[str, str, dict[str, str], bytes | None], Response]
Gcp = Callable[[], tuple[str, str]]


class TransportError(Exception):
    """The request did not complete (no network, a timeout, a refused real transport). The message
    names the class of the failure only: no URL, no query, no body."""


class RealTransportRefused(TransportError):
    pass


_http: Http | None = None
_gcp: Gcp | None = None
_forbidden = False


def forbidden() -> bool:
    """True when the real network functions must not run: under pytest (it sets
    `PYTEST_CURRENT_TEST` for the running test) or while the eval runner holds `forbid_real`."""
    return _forbidden or bool(os.environ.get("PYTEST_CURRENT_TEST"))


@contextlib.contextmanager
def forbid_real() -> Iterator[None]:
    """The eval runner's guard: no real transport inside it, whatever else is installed."""
    global _forbidden
    before, _forbidden = _forbidden, True
    try:
        yield
    finally:
        _forbidden = before


@contextlib.contextmanager
def using(http: Http | None = None, gcp: Gcp | None = None) -> Iterator[None]:
    """Installs fakes for the block (tests, the eval runner)."""
    global _http, _gcp
    before = (_http, _gcp)
    if http is not None:
        _http = http
    if gcp is not None:
        _gcp = gcp
    try:
        yield
    finally:
        _http, _gcp = before


class _ReturnEverything(urllib.request.HTTPErrorProcessor):
    """Every status goes back to the caller; a redirect is never followed."""

    def http_response(self, request, response):
        return response

    https_response = http_response


_OPENER = urllib.request.build_opener(_ReturnEverything)


def real_http(method: str, url: str, headers: dict[str, str], body: bytes | None) -> Response:
    if forbidden():
        raise RealTransportRefused("RealTransportRefused")
    request = urllib.request.Request(url, data=body, method=method, headers=headers)
    try:
        with _OPENER.open(request, timeout=TIMEOUT_SECONDS) as reply:
            return Response(reply.status, dict(reply.headers.items()), reply.read())
    except Exception as exc:  # noqa: BLE001 - class name only: urllib puts the URL in some text
        raise TransportError(type(exc).__name__) from None


def real_gcp() -> tuple[str, str]:
    """The engine's service-account access token and project (Application Default Credentials: on
    Cloud Run, the metadata server)."""
    if forbidden():
        raise RealTransportRefused("RealTransportRefused")
    try:
        import google.auth
        from google.auth.transport.requests import Request

        credentials, project = google.auth.default(
            scopes=["https://www.googleapis.com/auth/cloud-platform"]
        )
        credentials.refresh(Request())
        return credentials.token, project or os.environ.get("GOOGLE_CLOUD_PROJECT", "")
    except Exception as exc:  # noqa: BLE001 - class name only
        raise TransportError(type(exc).__name__) from None


def http(method: str, url: str, headers: dict[str, str], body: bytes | None = None) -> Response:
    return (_http or real_http)(method, url, headers, body)


def gcp() -> tuple[str, str]:
    return (_gcp or real_gcp)()
