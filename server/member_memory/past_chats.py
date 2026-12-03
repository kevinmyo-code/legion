"""Search the member's past chats: summaries first, then one chat's saved lines (issue #489).

Kevin, 2026-11-28: Alfred should look back further than the two chats a new chat opens with
(#452), the way Claude searches past chat transcripts. "What did we say about the RV last week?"
searches the caller's own conversation summaries (#451) by topic words and a date range, newest
and best first; when a summary does not hold the detail, one hit's saved turns (#450) are opened.

## What it reads, and what it never does

- **Only the caller's own rows**, through `turns.own_summaries` and `turns.own_turns`, which read
  through `visible()`. Another member's chats are never in a result. Callers run
  `service.refusal` first, so a recruiter, a visitor and the work laptop are refused.
- **Summaries first.** Raw turns are read only to open one chat the caller named by its session.
- **A forgotten chat is gone**: `turns.forget_session` and a crisis phrase delete the summary and
  the turns, so there is nothing to find.
- **The same transcript rule as the summary** (`summaries.transcript`, CLAUDE.md section 7): the
  person's words, the reply only from a turn that called no tool, and no turn that carries the
  redaction marker. Tool results never reached a turn row in the first place.

Plain word matching to start (issue #489 step 3): a summary matches a query word when a word in
it starts with that word, so "rv" finds "RVs" but not "server". If #272 (embeddings) lands, the
ranking here can use it without the callers changing.
"""

from __future__ import annotations

import re
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta

from django.db.models import Q
from django.utils.dateparse import parse_date, parse_datetime

from member_memory import summaries
from member_memory.models import ConversationSummary
from member_memory.turns import own_summaries, own_turns

SEARCH_LIMIT_DEFAULT = 5
SEARCH_LIMIT_MAX = 10
CANDIDATES_MAX = 300  # summaries scored per search, newest first
QUERY_WORDS_MAX = 8
OPEN_TURNS_MAX = 200
OPEN_CHARS_MAX = 4_000

# Words that say nothing about a topic. "What did we say about the RV last week?" searches "rv";
# the dates come from `since` and `until`, never from words like "week".
STOPWORDS = frozenset(
    """
    a about above after again all also am an and any are as at be been before being both but by
    can could did do does doing done for from had has have having he her here hers him his how i
    if in into is it its just me mentioned more most my no not now of on once only or our ours out
    over said same say saying she should so some such talk talked talking tell than that the their
    them then there these they this those through to told too under until up us very was we were
    what when where which while who whom why will with would you your yours yesterday today
    tonight week weeks month months year last ago earlier before recently remember chat chats
    conversation conversations discuss discussed something anything other day days slipped mind
    forgot forgotten recent lately
    """.split()
)

_WORD = re.compile(r"[a-z0-9][a-z0-9'-]*")


@dataclass(frozen=True)
class Hit:
    row: ConversationSummary
    matched: int


@dataclass(frozen=True)
class OpenedChat:
    summary: ConversationSummary | None
    lines: list[str]
    clipped: bool


def words(query: str | None) -> list[str]:
    """The topic words of a query, lowercased, in order, without repeats or stopwords."""
    found: list[str] = []
    for word in _WORD.findall((query or "").lower()):
        word = word.strip("'-")
        if len(word) < 2 or word in STOPWORDS or word in found:
            continue
        found.append(word)
        if len(found) >= QUERY_WORDS_MAX:
            break
    return found


def _matcher(word: str) -> re.Pattern:
    return re.compile(r"(?<![a-z0-9])" + re.escape(word))


def _matches(text: str, patterns: list[re.Pattern]) -> int:
    lowered = text.lower()
    return sum(1 for pattern in patterns if pattern.search(lowered))


def bound(value: str | None, zone, *, end: bool) -> datetime | None:
    """A `since` or `until` from a client: an ISO datetime with its offset, or a calendar day in
    `zone`. A day as `until` means the end of that day. Raises `ValueError` on anything else."""
    value = (value or "").strip()
    if not value:
        return None
    try:
        # A bare day first: `parse_datetime` would read "2026-11-24" as its midnight, and an
        # `until` of that day must mean its end.
        day = parse_date(value)
        stamp = None if day is not None else parse_datetime(value)
    except ValueError:
        day = stamp = None
    if day is not None:
        return start_of(day + timedelta(days=1) if end else day, zone)
    if stamp is None:
        raise ValueError(f"{value!r} is not a date (YYYY-MM-DD) or an ISO time.")
    return stamp if stamp.tzinfo is not None else stamp.replace(tzinfo=zone)


def start_of(day: date, zone) -> datetime:
    return datetime.combine(day, time.min, tzinfo=zone)


def search(
    request,
    *,
    query: str | None = None,
    since: datetime | None = None,
    until: datetime | None = None,
    limit: int = SEARCH_LIMIT_DEFAULT,
) -> list[Hit]:
    """The caller's own chat summaries that match `query`, in the range, best match then newest
    first. A chat is in the range when it was going on at any time from `since` to `until`. With
    no topic words, the newest in the range."""
    limit = max(1, min(int(limit or SEARCH_LIMIT_DEFAULT), SEARCH_LIMIT_MAX))
    rows = own_summaries(request)
    if since is not None:
        rows = rows.filter(ended_at__gte=since)
    if until is not None:
        rows = rows.filter(started_at__lt=until)
    topic = words(query)
    if not topic:
        return [Hit(row, 0) for row in rows.order_by("-ended_at")[:limit]]
    any_word = Q()
    for word in topic:
        any_word |= Q(text__icontains=word)
    patterns = [_matcher(word) for word in topic]
    scored = []
    for row in rows.filter(any_word).order_by("-ended_at")[:CANDIDATES_MAX]:
        matched = _matches(row.text, patterns)
        if matched:
            scored.append(Hit(row, matched))
    scored.sort(key=lambda hit: (-hit.matched, -hit.row.ended_at.timestamp()))
    return scored[:limit]


def open_chat(request, session: str, *, query: str | None = None) -> OpenedChat | None:
    """One of the caller's chats, its summary and its saved lines in order, or None when the
    caller has no such chat (never had it, forgot it, or it is another member's). Over
    `OPEN_CHARS_MAX`, the lines that hold a `query` word are kept first, each with the line after
    it, then the newest."""
    session = (session or "").strip()
    if not session:
        return None
    summary = own_summaries(request).filter(session=session).first()
    turns = list(own_turns(request).filter(session=session).order_by("turn")[:OPEN_TURNS_MAX])
    if summary is None and not turns:
        return None
    lines = [line for line in summaries.transcript(turns).splitlines() if line.strip()]
    kept, clipped = _fit(lines, words(query))
    return OpenedChat(summary=summary, lines=kept, clipped=clipped)


def _fit(lines: list[str], topic: list[str]) -> tuple[list[str], bool]:
    if sum(len(line) + 1 for line in lines) <= OPEN_CHARS_MAX:
        return lines, False
    patterns = [_matcher(word) for word in topic]
    wanted: list[int] = []
    for i, line in enumerate(lines):
        if patterns and _matches(line, patterns):
            wanted.extend(i2 for i2 in (i, i + 1) if i2 < len(lines) and i2 not in wanted)
    wanted.extend(i for i in reversed(range(len(lines))) if i not in wanted)
    chosen: set[int] = set()
    used = 0
    for i in wanted:
        cost = len(lines[i]) + 1
        if used + cost > OPEN_CHARS_MAX:
            continue
        chosen.add(i)
        used += cost
    return [lines[i] for i in sorted(chosen)], True


def as_hit_dict(hit: Hit) -> dict:
    body = summaries.as_dict(hit.row)
    body["matched_words"] = hit.matched
    return body
