"""A small Gmail REST client for one member (ADR 0099): search, read, draft, send.

Over `transport.http` (so a fake can stand behind it), with the member's refresh token read from
Secret Manager at use (`secrets.py`) and an access token cached IN MEMORY for at most 55 minutes.
Nothing here is written to a table, a log or an exception message:

- a Gmail URL carries the search query, so a failure says what happened ("Gmail answered 500"),
  never the URL;
- what Gmail returns is handed to the caller and dropped with the request.

`invalid_grant` from Google's token endpoint is the consent lapsing (a Testing-status app lapses
every seven days, or he revoked it): the grant row is marked lapsed, `MailLapsed` is raised, and
the tools say so in words. Nobody is notified (Kevin: no push for it).
"""

from __future__ import annotations

import base64
import binascii
import email.policy
import email.utils
import html
import json
import re
import time
import urllib.parse
from dataclasses import dataclass, field
from email.message import EmailMessage

from agents.legion.mail import grants, secrets, transport

API = "https://gmail.googleapis.com/gmail/v1/users/me"
TOKEN_URI = "https://oauth2.googleapis.com/token"
ACCESS_TTL_S = 55 * 60
MAX_RECIPIENTS = 5
_ADDRESS = re.compile(r"^[^@\s<>,;\"]+@[^@\s<>,;\"']+\.[^@\s<>,;\"']+$")


class MailError(Exception):
    """Base: the message is words for the person, with no mail text, URL or query in it."""


class NotConnected(MailError):
    pass


class MailLapsed(MailError):
    pass


class MailFailed(MailError):
    pass


@dataclass
class Summary:
    message_id: str
    thread_id: str
    sender: str
    subject: str
    date: str
    snippet: str


@dataclass
class Message(Summary):
    text: str = ""
    headers: dict[str, str] = field(default_factory=dict)


_tokens: dict[str, tuple[float, str]] = {}


def reset_caches() -> None:
    _tokens.clear()


def _grant(user):
    grant = grants.get(user)
    if grant is None:
        raise NotConnected("mail is not connected")
    if grant.status != "connected":
        raise MailLapsed("mail access lapsed")
    return grant


def access_token(user, fresh: bool = False) -> str:
    grant = _grant(user)
    key = str(user.pk)
    cached = _tokens.get(key)
    if cached and cached[0] > time.monotonic() and not fresh:
        return cached[1]
    try:
        refresh = secrets.refresh_token(user.pk)
        client = secrets.oauth_client()
    except secrets.NotConfigured:
        raise NotConnected("mail is not connected") from None
    except secrets.SecretsError:
        raise MailFailed("the engine could not read its Google credentials") from None
    body = urllib.parse.urlencode(
        {
            "client_id": client["client_id"],
            "client_secret": client["client_secret"],
            "refresh_token": refresh,
            "grant_type": "refresh_token",
        }
    ).encode()
    try:
        response = transport.http(
            "POST",
            TOKEN_URI,
            {"Content-Type": "application/x-www-form-urlencoded"},
            body,
        )
    except transport.TransportError:
        raise MailFailed("Google could not be reached") from None
    if response.status == 200:
        payload = response.json()
        token = payload.get("access_token")
        if not token:
            raise MailFailed("Google answered with no access token")
        ttl = min(int(payload.get("expires_in") or ACCESS_TTL_S) - 60, ACCESS_TTL_S)
        _tokens[key] = (time.monotonic() + max(ttl, 60), token)
        grants.mark_ok(grant)
        return token
    try:
        error = (response.json() or {}).get("error")
    except ValueError:
        error = None
    if response.status in (400, 401) and error == "invalid_grant":
        _tokens.pop(key, None)
        grants.mark_lapsed(grant)
        raise MailLapsed("mail access lapsed")
    raise MailFailed(f"Google's token step failed (HTTP {response.status})")


def _call(
    user,
    method: str,
    path: str,
    query: dict | None = None,
    body: dict | None = None,
) -> dict:
    url = f"{API}{path}"
    if query:
        url += "?" + urllib.parse.urlencode(query, doseq=True)
    raw = json.dumps(body).encode() if body is not None else None
    for attempt in (0, 1):
        token = access_token(user, fresh=bool(attempt))
        headers = {"Authorization": f"Bearer {token}"}
        if raw is not None:
            headers["Content-Type"] = "application/json"
        try:
            response = transport.http(method, url, headers, raw)
        except transport.TransportError:
            raise MailFailed("Gmail could not be reached") from None
        if response.status == 401 and attempt == 0:
            continue  # the cached token went stale: one fresh one, then give up
        if response.status in (200, 204):
            return response.json() if response.body else {}
        if response.status == 404:
            raise MailFailed("Gmail has no such message or draft")
        if response.status in (401, 403):
            raise MailFailed(f"Gmail refused the request (HTTP {response.status})")
        raise MailFailed(f"Gmail answered HTTP {response.status}")
    raise MailFailed("Gmail refused the request (HTTP 401)")


def _header(payload: dict, name: str) -> str:
    for h in payload.get("headers") or []:
        if str(h.get("name", "")).lower() == name.lower():
            return str(h.get("value", ""))
    return ""


def _summary(raw: dict) -> Summary:
    payload = raw.get("payload") or {}
    return Summary(
        message_id=str(raw.get("id", "")),
        thread_id=str(raw.get("threadId", "")),
        sender=_header(payload, "From"),
        subject=_header(payload, "Subject"),
        date=_header(payload, "Date"),
        snippet=str(raw.get("snippet", "")),
    )


def search(user, query: str, limit: int) -> list[Summary]:
    listed = _call(
        user,
        "GET",
        "/messages",
        {"q": query or "in:inbox", "maxResults": max(1, min(limit, 5))},
    )
    out = []
    for item in (listed.get("messages") or [])[:limit]:
        raw = _call(
            user,
            "GET",
            f"/messages/{urllib.parse.quote(str(item.get('id', '')), safe='')}",
            {"format": "metadata", "metadataHeaders": ["From", "Subject", "Date"]},
        )
        out.append(_summary(raw))
    return out


def _decode(data: str) -> str:
    try:
        return base64.urlsafe_b64decode(data + "=" * (-len(data) % 4)).decode(
            "utf-8", errors="replace"
        )
    except (ValueError, binascii.Error):
        return ""


def _body_text(payload: dict) -> str:
    """The first `text/plain` part, else the first `text/html` with its tags stripped."""
    plain: list[str] = []
    rich: list[str] = []

    def walk(part: dict) -> None:
        mime = str(part.get("mimeType", ""))
        data = (part.get("body") or {}).get("data")
        if data and mime == "text/plain":
            plain.append(_decode(data))
        elif data and mime == "text/html":
            rich.append(_decode(data))
        for child in part.get("parts") or []:
            walk(child)

    walk(payload)
    if plain:
        return plain[0]
    if rich:
        without_code = re.sub(r"(?s)<(script|style).*?</\1>", "", rich[0])
        return html.unescape(re.sub(r"<[^>]+>", " ", without_code))
    return ""


def get_message(user, message_id: str) -> Message:
    raw = _call(
        user, "GET", f"/messages/{urllib.parse.quote(message_id, safe='')}", {"format": "full"}
    )
    base = _summary(raw)
    payload = raw.get("payload") or {}
    return Message(
        **base.__dict__,
        text=" ".join(_body_text(payload).split()),
        headers={
            name: _header(payload, name)
            for name in ("Reply-To", "Message-ID", "References", "In-Reply-To")
        },
    )


def _clean_header(value: str) -> str:
    return " ".join((value or "").replace("\r", " ").replace("\n", " ").split())


def addresses(value: str) -> list[str] | None:
    """The addresses in a comma-separated `value`, or None when any is not a plain address (or
    there are more than `MAX_RECIPIENTS`): a recipient is never guessed at."""
    # RFC 5322 parsing: a display name may hold a comma ('"Smith, Dana" <d@x.com>').
    found = email.utils.getaddresses([value or ""])
    if not found or len(found) > MAX_RECIPIENTS:
        return None
    parsed = [address for _name, address in found]
    if not all(_ADDRESS.match(a) for a in parsed):
        return None
    return parsed


def build_raw(to: list[str], subject: str, body: str, reply: Message | None = None) -> str:
    """The RFC 2822 message, base64url, for `drafts.create`. A reply carries its thread's headers
    (`In-Reply-To`, `References`); every header value is cleaned of line breaks first."""
    msg = EmailMessage(policy=email.policy.SMTP)
    msg["To"] = ", ".join(to)
    msg["Subject"] = _clean_header(subject)
    if reply is not None and reply.headers.get("Message-ID"):
        mid = _clean_header(reply.headers["Message-ID"])
        msg["In-Reply-To"] = mid
        msg["References"] = _clean_header(f"{reply.headers.get('References', '')} {mid}")
    msg.set_content(body)
    return base64.urlsafe_b64encode(msg.as_bytes()).decode()


def create_draft(user, raw: str, thread_id: str | None = None) -> str:
    message = {"raw": raw}
    if thread_id:
        message["threadId"] = thread_id
    made = _call(user, "POST", "/drafts", body={"message": message})
    draft_id = str(made.get("id") or "")
    if not draft_id:
        raise MailFailed("Gmail made the draft but returned no id for it")
    return draft_id


def send_draft(user, draft_id: str) -> None:
    sent = _call(user, "POST", "/drafts/send", body={"id": draft_id})
    if not sent.get("id"):
        raise MailFailed("Gmail did not confirm the send")
