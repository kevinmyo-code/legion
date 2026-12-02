"""The live debug and audit panel beside a /try call (ticket 522, Kevin 2026-12-01).

A recruiter talking to the voice rep (or the guide) sees what the engine measured and decided:
latency per stage, the model's rounds and tokens, every tool call by name with its time and
outcome (refusals included), the guards that fired, the fillers, how the call ended.

Where it comes from: nothing new is stored. The engine already writes the visitor's conversation
record (`devicelogs.web_conversation`): the person's words, every tool call by name and how it
ended, a `cascade_turn` timing line, the browser's own two timings and its end. This module adds
ONE line per turn to that same record, `turn_debug`, written in the batch that already carries the
turn's `cascade_turn` line (no extra write): the model's rounds (first token, total, tokens), the
fillers and the guards that fired. Then it READS the record back, parsed. The record is the
existing per-visit row (one `DeviceLog` per conversation, deleted with the visit's retention,
`prune_visit_records`).

**What the record holds, and so what this shows (#475, CLAUDE.md section 7: no exception made
here, Kevin's coordinator ruling for round 3).** The record keeps the visitor's own words, tool
NAMES with how each ended and how long it took, times and markers. It never holds a tool's
arguments or reply, nor the assistant's words (only that it spoke and how many characters). So the
panel shows exactly that and nothing more: a call's arguments and replies are not here. Kevin's own
records and a member's conversations are never shown by this door: it is for a recruiter's visit
only (`demo.call_debug_views`), and it reads only the caller's own visit rows.

**What it never shows.** A guard is named and counted, never the sentence it blocked (showing a
dropped sentence would publish the claim the guard stopped). Nothing here changes or weakens a
guard.

No cost figure: Kevin's 2026-11-19 ruling hides cost from a recruiter's visit and he has not ruled
since (ticket 522, pending), so neither the panel nor the download carries one.
"""

from __future__ import annotations

import datetime
import json
import re

from demo.shop import tools as shop_tools
from demo.shop.call_card import _LINE, _TIMING
from devicelogs.models import DEVICE_LABEL_WEB, REASON_CONVERSATION, DeviceLog
from devicelogs.web_conversation import AUDIT, LATENCY, TID_BROWSER, TID_ENGINE, line

DEBUG_TAG = "turn_debug"

# What the panel cannot show on this path, said in words in the payload and on the page.
NOT_MEASURED = (
    "Speech-to-text runs once on the whole utterance on this engine, so there are no streamed "
    "partials: the final transcript is shown.",
    "The record keeps tool names, outcomes and times only: a tool's arguments and replies, and "
    "the assistant's words, are never stored (only how many characters it said).",
    "Time spent in the browser before the audio is sent (detecting the end of speech) is not "
    "timed; the browser's own reply and first-audio figures start when it posts the turn.",
)
ROUTE = "cascade: speech-to-text, then the text model with tools, then text-to-speech"
# Where a tool's data comes from, so the panel never calls real or published data "invented".
SOURCE_WORDS = {
    "shop": "the made-up shop (invented data)",
    "profile": "Kevin's published profile (his own page content, not invented)",
    "household": "this visit's throwaway household (invented data)",
    "public": "public data from outside LEGION (real, not invented)",
}
PROFILE_TOOLS = frozenset({"about_kevin", "show_resume"})
# Reach public sources: NHTSA's recall list, the web, LEGION's own published docs.
PUBLIC_TOOLS = frozenset({"vehicle_recalls", "web_search", "legion_docs"})
STATUS_WORDS = {
    "done": "answered",
    "greeting": "greeting",
    "cancelled": "cut off",
    "failed": "failed",
    "nothing_heard": "nothing heard",
    "echo": "own voice heard back",
    "not_addressed": "not for the assistant",
    "unsure": "not sure it was for the assistant",
}
_SESSION = re.compile(r"^session_start model=(?P<model>\S+)")
# The record's post-#475 shapes: a call has a name and no arguments, a result has an outcome word
# and no reply, the assistant's line says only how long it was.
_USER = re.compile(r"^user final=true(?P<typed> typed=true)? text=(?P<text>\".*\")$")
_ASSISTANT = re.compile(r"^assistant(?: kept=\S+)? chars=(?P<chars>\d+)")
_CALL = re.compile(r"^tool_call id=(?P<id>\S+) name=(?P<name>\S+)")
_RESULT = re.compile(
    r"^tool_result id=(?P<id>\S+) name=(?P<name>\S+) success=(?P<ok>true|false) "
    r"ms=(?P<ms>\d+) .*?outcome=(?P<outcome>\S+)$"
)
_BROWSER_MS = re.compile(r"^(?P<metric>cold_start|reply|first_audio)_ms=(?P<ms>\d+)$")
_INTERRUPT = re.compile(r"^interrupted source=(?P<source>\S+)")
_END = re.compile(r"^session_end reason=(?P<reason>\".*\")$")
_MIC = re.compile(r"^(?P<kind>mic_open|mic_closed) reason=(?P<reason>\S+)")
_SHOP_DROP = re.compile(r"^shop_dropped (?P<reasons>\S+)")
_READ_THROUGH = re.compile(r"^read_through source=(?P<source>\S+)")
_ADDRESSED = re.compile(r"^addressed decision=(?P<decision>\S+)")


# ---- writing: the one extra line per turn --------------------------------------------------


def slim_rounds(rounds: list[dict]) -> list[dict]:
    """The model rounds' numbers the panel shows; nothing else of a round is kept."""
    keep = (
        "model",
        "first_token_ms",
        "total_ms",
        "prompt_tokens",
        "cached_tokens",
        "output_tokens",
        "finish_reason",
    )
    return [{k: row.get(k) for k in keep if row.get(k) is not None} for row in rounds][:8]


def _int(value) -> int | None:
    return value if isinstance(value, int) and not isinstance(value, bool) else None


def debug_payload(timings: dict, *, model: str) -> dict:
    """Numbers and names only, from the turn's own `timings` (never words of the visitor or the
    assistant: the transcript is already in the record, and a guard is named, not quoted)."""
    guards = {
        key: n
        for key in ("money_dropped", "torque_dropped", "unbacked", "greeting_refused")
        if (n := _int(timings.get(key))) and n > 0
    }
    if timings.get("stop_phrase"):
        guards["stop_phrase"] = 1
    if timings.get("wait_reason"):
        guards["held_write_read_through_guard"] = 1
    fillers = {
        key: timings[key]
        for key in (
            "ack",
            "ack_ms",
            "ack_skip",
            "filler_ms",
            "filler_line",
            "wait_lines",
            "wait_ms",
        )
        if timings.get(key) is not None
    }
    rounds = slim_rounds(timings.get("_rounds") or [])

    def total(key: str) -> int:
        return sum(r.get(key) or 0 for r in rounds)

    return {
        "model": model,
        "rounds": rounds,
        # From the rounds themselves, so a round asked after the loop (ask-again) is counted.
        "tokens": {
            "prompt": total("prompt_tokens"),
            "cached": total("cached_tokens"),
            "output": total("output_tokens"),
        },
        "model_ms": total("total_ms"),
        "guards": guards,
        "fillers": fillers,
    }


def debug_line(at: datetime.datetime, timings: dict, *, model: str) -> tuple:
    """The `turn_debug` record line, stamped with the turn's other end-of-turn lines. Compact JSON,
    no spaces outside strings, so the record's line parsers read it as one field."""
    body = json.dumps(
        debug_payload(timings, model=model), ensure_ascii=False, separators=(",", ":")
    )
    return (at, line(at, TID_ENGINE, AUDIT, f"{DEBUG_TAG} json={body}"))


# ---- reading: the record as the panel's payload --------------------------------------------


def _json(text: str, fallback):
    try:
        return json.loads(text)
    except ValueError:
        return fallback


def _fresh() -> dict:
    return {
        "heard": None,
        "typed": False,
        "heard_at": None,
        "said_chars": 0,
        "tools": [],
        "guards": [],
        "browser": {},
        "interrupts": [],
        "debug": None,
        "addressed": None,
    }


def _stage_ms(kv: dict, key: str) -> int | None:
    try:
        value = int(kv.get(key, "-1"))
    except ValueError:
        return None
    return value if value >= 0 else None


def _guards(buf: dict, debug: dict) -> list[dict]:
    out = []
    for name, count in (debug.get("guards") or {}).items():
        out.append({"name": name, "count": count if isinstance(count, int) else 1})
    out.extend(buf["guards"])
    return out


def _fillers(debug: dict) -> list[dict]:
    f = debug.get("fillers") or {}
    out = []
    if f.get("ack"):
        out.append({"kind": "acknowledgement", "at_ms": _int(f.get("ack_ms")), "line": None})
    elif f.get("ack_skip"):
        out.append(
            {"kind": f"acknowledgement skipped: {f['ack_skip']}", "at_ms": None, "line": None}
        )
    if f.get("filler_ms") is not None:
        out.append(
            {
                "kind": "lookup line",
                "at_ms": _int(f.get("filler_ms")),
                "line": f.get("filler_line") if isinstance(f.get("filler_line"), str) else None,
            }
        )
    if _int(f.get("wait_lines")):
        out.append(
            {
                "kind": f"holding lines x{f['wait_lines']}",
                "at_ms": _int(f.get("wait_ms")),
                "line": None,
            }
        )
    return out


def _tokens(debug: dict, kv: dict, key: str) -> int | None:
    """The debug line's total (it counts every round); the timing line's when a turn has none."""
    own = debug.get("tokens")
    if isinstance(own, dict) and _int(own.get(key)) is not None:
        return own[key]
    return _stage_ms(kv, f"{key}_tokens")


def _source(name: str) -> str:
    if name in PROFILE_TOOLS:
        return "profile"
    if name in PUBLIC_TOOLS:
        return "public"
    return "shop" if name in shop_tools.ALL_TOOLS else "household"


def _close(turns: list[dict], buf: dict, status: str, kv: dict, at, spoken: bool) -> None:
    debug = buf["debug"] if isinstance(buf["debug"], dict) else {}
    rounds = [r for r in debug.get("rounds") or [] if isinstance(r, dict)]
    tools = buf["tools"]
    first_round = rounds[0] if rounds else {}
    turns.append(
        {
            "n": len(turns) + 1,
            "kind": "greeting" if status == "greeting" else "turn",
            "status": status,
            "status_words": STATUS_WORDS.get(status, status.replace("_", " ")),
            "at": at,
            "spoken": spoken,
            "heard": buf["heard"],
            "heard_typed": buf["typed"],
            "said_chars": buf["said_chars"] or None,
            "stages": {
                "audio_ms": _stage_ms(kv, "audio_ms"),
                "stt_ms": _stage_ms(kv, "stt_ms"),
                "model_first_token_ms": _int(first_round.get("first_token_ms")),
                "model_total_ms": _int(debug.get("model_ms")) or _stage_ms(kv, "model_ms"),
                "first_sentence_ms": _stage_ms(kv, "first_sentence_ms"),
                "tts_first_audio_ms": _stage_ms(kv, "tts_first_audio_ms"),
                "first_sound_ms": _stage_ms(kv, "first_sound_ms"),
                "turn_ms": _stage_ms(kv, "turn_ms"),
            },
            "browser": {
                "reply_ms": buf["browser"].get("reply"),
                "first_audio_ms": buf["browser"].get("first_audio"),
            },
            "model": debug.get("model"),
            "rounds": rounds,
            "tokens": {
                "prompt": _tokens(debug, kv, "prompt"),
                "cached": _tokens(debug, kv, "cached"),
                "output": _tokens(debug, kv, "output"),
            },
            "tools": tools,
            "guards": _guards(buf, debug),
            "fillers": _fillers(debug),
            "interrupted": bool(buf["interrupts"]) or status == "cancelled",
            "addressed": buf["addressed"],
        }
    )


def parse(body: str) -> dict:
    """The conversation record as turns (each with its tools, guards, fillers and timings), a flat
    list of events, the model, the end reason, and the turn in flight (heard, no answer yet)."""
    turns: list[dict] = []
    events: list[dict] = []
    buf = _fresh()
    model: str | None = None
    end_reason: str | None = None
    opened_at = None
    for raw in body.splitlines():
        m = _LINE.match(raw)
        if m is None:
            continue
        tid, tag, msg, stamp = int(m["tid"]), m["tag"], m["msg"], m["stamp"]
        if tag == LATENCY:
            if (g := _TIMING.match(msg)) is not None:
                kv = dict(p.split("=", 1) for p in g["kv"].split() if "=" in p)
                _close(turns, buf, g["status"], kv, stamp, g["spoken"] == "true")
                buf = _fresh()
            elif (b := _BROWSER_MS.match(msg)) is not None and tid == TID_BROWSER:
                if b["metric"] == "cold_start":
                    events.append({"at": stamp, "kind": "cold_start", "detail": f"{b['ms']} ms"})
                elif buf["heard"] or buf["tools"] or not turns:
                    buf["browser"][b["metric"]] = int(b["ms"])
                elif turns[-1]["browser"].get(f"{b['metric']}_ms") is None:
                    # Posted after the turn's own line: it belongs to the turn just closed.
                    turns[-1]["browser"][f"{b['metric']}_ms"] = int(b["ms"])
            elif (d := _SHOP_DROP.match(msg)) is not None:
                for reason in d["reasons"].split(","):
                    buf["guards"].append({"name": f"shop sentence check: {reason}", "count": 1})
            continue
        if tag != AUDIT:
            continue
        if (s := _SESSION.match(msg)) is not None:
            model, opened_at = s["model"], stamp
        elif (t := _USER.match(msg)) is not None:
            words = _json(t["text"], "")
            if isinstance(words, str) and words.strip():
                buf["heard"], buf["typed"], buf["heard_at"] = words, bool(t["typed"]), stamp
        elif (a := _ASSISTANT.match(msg)) is not None:
            buf["said_chars"] += int(a["chars"])
        elif (c := _CALL.match(msg)) is not None:
            buf["tools"].append(
                {
                    "id": c["id"],
                    "name": c["name"],
                    "at": stamp,
                    "ok": None,
                    "outcome": None,
                    "ms": None,
                    "refused": False,
                    "source": _source(c["name"]),
                    "source_words": SOURCE_WORDS[_source(c["name"])],
                }
            )
        elif (r := _RESULT.match(msg)) is not None:
            for call in reversed(buf["tools"]):
                if call["id"] == r["id"] and call["ok"] is None:
                    outcome = r["outcome"] if r["outcome"] != "-" else None
                    call.update(
                        ok=r["ok"] == "true",
                        outcome=outcome,
                        ms=int(r["ms"]),
                        refused=outcome == "refused",
                    )
                    break
        elif msg.startswith(f"{DEBUG_TAG} json="):
            debug = _json(msg[len(DEBUG_TAG) + 6 :], None)
            if isinstance(debug, dict):
                buf["debug"] = debug
        elif (i := _INTERRUPT.match(msg)) is not None:
            buf["interrupts"].append(i["source"])
            events.append({"at": stamp, "kind": "interrupted", "detail": f"source: {i['source']}"})
        elif (e := _END.match(msg)) is not None:
            end_reason = _json(e["reason"], "") or "no reason given"
            events.append({"at": stamp, "kind": "session_end", "detail": end_reason})
        elif (k := _MIC.match(msg)) is not None:
            events.append({"at": stamp, "kind": k["kind"], "detail": k["reason"]})
        elif (rt := _READ_THROUGH.match(msg)) is not None:
            buf["guards"].append({"name": f"read-through: {rt['source']}", "count": 1})
        elif (a := _ADDRESSED.match(msg)) is not None:
            buf["addressed"] = a["decision"]
            buf["guards"].append({"name": f"addressed check: {a['decision']}", "count": 1})
    in_flight = None
    if buf["heard"] or buf["tools"]:
        in_flight = {
            "heard": buf["heard"],
            "heard_typed": buf["typed"],
            "tools": buf["tools"],
            "guards": buf["guards"],
        }
    return {
        "model": model,
        "opened_at": opened_at,
        "end_reason": end_reason,
        "turns": turns,
        "events": events,
        "in_flight": in_flight,
    }


def _totals(turns: list[dict]) -> dict:
    tools = [t for turn in turns for t in turn["tools"]]
    firsts = sorted(
        t["stages"]["first_sound_ms"] for t in turns if t["stages"]["first_sound_ms"] is not None
    )
    return {
        "turns": len(turns),
        "tool_calls": len(tools),
        "refusals": sum(1 for t in tools if t["refused"]),
        "guards_fired": sum(g["count"] for t in turns for g in t["guards"]),
        "median_first_sound_ms": firsts[len(firsts) // 2] if firsts else None,
    }


def _latest(user):
    return DeviceLog.objects.filter(
        user=user,
        demo_visitor=True,
        household__isnull=True,
        reason=REASON_CONVERSATION,
        device_label=DEVICE_LABEL_WEB,
    ).order_by("-window_start", "-received_at")


def build(user, since: str | None = None) -> dict:
    """The panel's payload for the caller's latest conversation.

    `since` is the `cursor` the caller last got. When the record has not grown, the answer is
    `unchanged` and the (compressed) body is never read, so a quiet poll reads one record head and
    writes nothing (the request's own session, visit-token and membership lookups are on top).
    The WHOLE parsed log is returned otherwise, never a slice: the record is re-sorted by time on
    every append, so a line count is not a stable offset."""
    from devicelogs.views import inflate_capped

    head = _latest(user).values("batch_id", "line_count", "window_end").first()
    if head is None:
        return {"state": "none", "cursor": ""}
    cursor = f"{head['batch_id']}:{head['line_count']}"
    if since is not None and since == cursor:
        return {"state": "unchanged", "cursor": cursor}
    row = _latest(user).first()
    parsed = parse(inflate_capped(bytes(row.body_gz)).decode("utf-8", errors="replace"))
    return {
        "state": "ok",
        "cursor": cursor,
        "conversation_id": str(row.batch_id),
        "started_at": row.window_start.isoformat(),
        "updated_at": row.window_end.isoformat() if row.window_end else None,
        "open": parsed["end_reason"] is None,
        "route": ROUTE,
        "source_words": list(SOURCE_WORDS.values()),
        "not_measured": list(NOT_MEASURED),
        "totals": _totals(parsed["turns"]),
        **parsed,
    }
