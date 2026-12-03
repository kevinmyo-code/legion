"""What a turn streams to its limb (plan section 13.1): one small typed event per thing that
happened, serialisable as one Server-Sent Event.

- `turn`: the turn's ids, first.
- `sentence`: one finished sentence of the reply, as soon as it is complete.
- `working`: a slow tool is about to run (the limb may play its filler).
- `tool`: a tool call ended: its name, whether it succeeded, and which guard stopped it, if one did.
  Never its arguments or result. It carries the tool's screen `card` when it built one.
- `done`: the turn ended: status, final text, whether any write ran.
- `error`: the turn could not run; `words` says so.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field


@dataclass(frozen=True)
class Event:
    type: str
    data: dict = field(default_factory=dict)

    def sse(self) -> str:
        """One Server-Sent Event: `event: <type>` and one `data:` line of JSON."""
        return f"event: {self.type}\ndata: {json.dumps(self.data, ensure_ascii=False)}\n\n"

    def to_json(self) -> dict:
        return {"type": self.type, "data": self.data}


def sentence(text: str) -> Event:
    return Event("sentence", {"text": text})


def working(tool: str, kind: str | None = None) -> Event:
    return Event("working", {"tool": tool} if kind is None else {"tool": tool, "kind": kind})


def waiting() -> Event:
    """A round has said nothing yet (`model.Waiting`): a moment the caller may act on time."""
    return Event("waiting", {})


def tool_ended(
    name: str, ok: bool, outcome: str, guard: str | None, card: dict | None = None
) -> Event:
    """`card` is the screen card the tool built (`engine_mcp/cards.py`), already filtered for the
    viewer. It rides the event only: never the model's history, state or a checkpoint."""
    data = {"name": name, "ok": ok, "outcome": outcome, "guard": guard}
    if card is not None:
        data["card"] = card
    return Event("tool", data)


def done(status: str, final_text: str, writes_ran: bool, **extra) -> Event:
    return Event(
        "done", {"status": status, "final_text": final_text, "writes_ran": writes_ran, **extra}
    )


def error(words: str) -> Event:
    return Event("error", {"words": words})
