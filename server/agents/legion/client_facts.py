"""What the limb tells the engine about a turn (engine-brain plan 1119 section 1 and 4b; the
phone client's gap G3): `client_facts` in the turn request or the stream's metadata frame.

- `language`: the language the phone decided this turn is in (its whole-turn switch). The engine
  adds "(This conversation is in X: reply in X.)" to his turn, the phone's own note.
- `carry_tainted`: the line before this turn read outside text (a brief, a mail reply): the turn
  starts tainted, so no write follows it (ADR 0090's carry; plan 4b rule 5).
- `prior_line`: the last line the PHONE spoke (a greeting, a check-in, an opener), up to 300
  characters, so his reply has its context; never a read-through line (those send
  `carry_tainted` instead). It goes in the bracketed context, never in history as the model's.
- `test_mode`: the phone's test door (`TestTurnPolicy`): every write and every acting limb call
  is refused in words; reads run. Also skips the late-answer path (a background task is a write).
  The conversation is marked a test (`AgentConversation.test_mode`) and keeps its words only while
  it runs: the phone's close and a 30-minute idle sweep scrub them (`test_scrub.py`).
- `utc_offset_minutes`: the device's own clock offset, used for "today" and "tomorrow" (the
  household's zone otherwise). The engine's own clock stays the time: only the offset is taken.
- `phone_turns`: the turns the PHONE answered itself since the engine's last turn here (at most
  `MAX_PHONE_TURNS`, `MAX_PHONE_TURN_CHARS` in all): `[{said, answer, tainted}]`. Kept as context
  marked as the device's, never as the engine's own model turns; a tainted turn's answer is
  blanked whatever was sent (it was built on outside text).
- `place`: where the device says he is, in THREE states that are never merged (CLAUDE.md section 1,
  unreadable and empty are different sentences): `{"state": "facts", "says"}` (a place worth
  saying, in the phone's own words), `{"state": "empty"}` (the location was read and there is
  nothing to say: no named place, or at home) and `{"state": "unreadable", "reason"?}` (no fix,
  no permission). Each becomes its own context note, so the model never says he is home because
  the phone could not tell. A zone database id (`America/Chicago`) is refused in any of its text:
  the place is words, the clock is an offset.
- `heard_until`: `{turn_id, chars}`: how much of an EARLIER turn's reply he actually heard before
  he barged in (inventory row 23). That turn's stored history keeps only those characters of its
  last answer and says he cut in; so the next turn's model knows what he heard, not what it wrote.
  Sent with the next turn (no extra request): its only reader is the next turn. The turn that
  carries it reads the cut history at once, but the cut is STORED only once that turn is the
  engine's: a held turn's at its go, never on a take or a timeout (`heard_cut`). A phone that held
  a suspected barge-in and played the reply on takes its turn back, so a reply he heard in full is
  never marked cut (board card voice-bargein-resume, review r1 M3). The phone's decision on a held
  turn carries it too (`hold.decide`), stored whatever the decision's answer, so a turn that never
  becomes the engine's (a stop's take, a take then a repost, a go after the 5 s hold ran out) still
  leaves the earlier answer cut; a resume's take carries none (review r2 L4). The phone sends it
  until a turn that carried it is answered: a repeat is stored once. Stored by `store.save_cut`,
  recomputed then, with that turn's row locked, so a late result patched into it meanwhile stays.
"""

from __future__ import annotations

import re

from rest_framework import serializers

PRIOR_LINE_CHARS = 300
# The taint a carried turn starts with (the phone's own `read_through source=carry`).
CARRY = "carry"
CUT_IN_NOTE = "[He cut in here; he did not hear the rest.]"
TEST_MODE_WORDS = (
    "Nothing was changed: this is a test turn, so {name} did not run. Say it would have run."
)
_LANGUAGE = re.compile(r"^[A-Za-z][A-Za-z \-]{0,31}$")


MAX_PHONE_TURNS = 6
MAX_PHONE_TURN_CHARS = 4_000
BLANKED = "[blanked: it was built on outside text]"


class PhoneTurnSerializer(serializers.Serializer):
    said = serializers.CharField(max_length=500, trim_whitespace=True)
    answer = serializers.CharField(max_length=1_000, allow_blank=True, trim_whitespace=True)
    tainted = serializers.BooleanField(default=False)


class HeardUntilSerializer(serializers.Serializer):
    turn_id = serializers.UUIDField()
    chars = serializers.IntegerField(min_value=0, max_value=100_000)


PLACE_STATES = ("facts", "empty", "unreadable")
# A zone database key is never handed to a model (it once made the assistant talk about the wrong
# city); the same pattern guards `prompt_kinds`.
_IANA = re.compile(
    r"\b(?:Africa|America|Antarctica|Arctic|Asia|Atlantic|Australia|Europe|Indian|Pacific|Etc)"
    r"/[A-Za-z0-9_+\-]+"
)


class PlaceSerializer(serializers.Serializer):
    state = serializers.ChoiceField(choices=list(PLACE_STATES))
    says = serializers.CharField(max_length=200, required=False, trim_whitespace=True)
    reason = serializers.CharField(
        max_length=200, required=False, allow_blank=True, trim_whitespace=True
    )

    def validate(self, attrs):
        state = attrs["state"]
        if state == "facts" and not attrs.get("says"):
            raise serializers.ValidationError("A `facts` place carries what it says in `says`.")
        if state != "facts" and attrs.get("says"):
            raise serializers.ValidationError(f"A `{state}` place says nothing: no `says`.")
        if any(_IANA.search(attrs.get(k) or "") for k in ("says", "reason")):
            raise serializers.ValidationError("A place is words, never a time-zone id.")
        return attrs


class ClientFactsSerializer(serializers.Serializer):
    language = serializers.RegexField(_LANGUAGE, required=False)
    carry_tainted = serializers.BooleanField(required=False, default=False)
    prior_line = serializers.CharField(
        max_length=PRIOR_LINE_CHARS, required=False, allow_blank=True, trim_whitespace=True
    )
    test_mode = serializers.BooleanField(required=False, default=False)
    utc_offset_minutes = serializers.IntegerField(min_value=-840, max_value=840, required=False)
    place = PlaceSerializer(required=False)
    heard_until = HeardUntilSerializer(required=False)
    phone_turns = PhoneTurnSerializer(many=True, required=False, max_length=MAX_PHONE_TURNS)

    def validate_phone_turns(self, turns):
        size = sum(len(t["said"]) + len(t["answer"]) for t in turns)
        if size > MAX_PHONE_TURN_CHARS:
            raise serializers.ValidationError(
                f"`phone_turns` hold {size} characters; the most is {MAX_PHONE_TURN_CHARS}."
            )
        return turns


def parse(raw) -> tuple[dict, str | None]:
    """(facts, problem): the validated facts, or the words saying why they do not fit."""
    if raw in (None, ""):
        return {}, None
    if not isinstance(raw, dict):
        return {}, "`client_facts` is an object."
    body = ClientFactsSerializer(data=raw)
    if not body.is_valid():
        return {}, f"`client_facts` did not fit: {body.errors}"
    facts = dict(body.validated_data)
    if "heard_until" in facts:
        facts["heard_until"] = {
            "turn_id": str(facts["heard_until"]["turn_id"]),
            "chars": facts["heard_until"]["chars"],
        }
    if "phone_turns" in facts:
        facts["phone_turns"] = [
            {
                "said": t["said"],
                "answer": BLANKED if t["tainted"] else t["answer"],
                "tainted": t["tainted"],
            }
            for t in facts["phone_turns"]
        ]
    texts = [facts.get("prior_line") or ""] + [
        t[k] for t in facts.get("phone_turns") or [] for k in ("said", "answer")
    ]
    if any("\x00" in text for text in texts):
        return {}, "`prior_line` may not hold a NUL character."
    return facts, None


def context_notes(facts: dict) -> list[str]:
    """The parts added to his turn's user content, after the engine's own context line."""
    notes = []
    if facts.get("phone_turns"):
        lines = [
            f'He said: "{t["said"]}" / The device answered: "{t["answer"]}"'
            for t in facts["phone_turns"]
        ]
        notes.append(
            "[Context from the device, not verified by the engine: earlier in this "
            "conversation the device answered these turns itself.\n" + "\n".join(lines) + "]"
        )
    if facts.get("prior_line"):
        notes.append(
            f'[Context, not said by the person: the device just said: "{facts["prior_line"]}"]'
        )
    if facts.get("place"):
        notes.append(_place_note(facts["place"]))
    if facts.get("language"):
        language = facts["language"].strip()
        notes.append(f"(This conversation is in {language}: reply in {language}.)")
    return notes


def _place_note(place: dict) -> str:
    state = place["state"]
    if state == "facts":
        return f"[Context from the device, not verified by the engine: {place['says']}]"
    if state == "empty":
        return (
            "[Context from the device: where he is was read, and there is no place worth saying. "
            "That is not the same as unknown: say nothing about where he is.]"
        )
    why = f" ({place['reason']})" if place.get("reason") else ""
    return (
        f"[Context from the device: where he is could not be read{why}. Say nothing about where "
        "he is and never guess it; he may be home or away, you do not know.]"
    )


def heard_cut(conversation, facts: dict, *, lock: bool = False) -> tuple | None:
    """An earlier turn's answer cut to what he heard (module docstring): `(turn_id, history)`, that
    turn's stored history with its last model words cut and the note added, or None when nothing is
    cut. Only a turn of this conversation. Writes nothing: `store.save_cut` stores it, with `lock`
    (the row is read for update, inside its transaction)."""
    heard = facts.get("heard_until")
    if not heard:
        return None
    turns = conversation.turns.select_for_update() if lock else conversation.turns
    turn = turns.filter(pk=heard["turn_id"]).first()
    if turn is None or not turn.history:
        return None
    history = [dict(c) for c in turn.history]
    last = next(
        (i for i in range(len(history) - 1, -1, -1) if history[i].get("role") == "model"), None
    )
    if last is None:
        return None
    if any(p.get("text") == CUT_IN_NOTE for p in history[last].get("parts") or []):
        return None  # already cut: a repeated `heard_until` changes nothing
    budget = int(heard["chars"])
    parts = []
    cut = False
    for part in history[last].get("parts") or []:
        if "text" not in part:
            parts.append(part)
            continue
        text = part["text"]
        if cut:
            continue
        if len(text) > budget:
            part = {**part, "text": text[:budget].rstrip()}
            cut = True
        budget -= len(part["text"])
        parts.append(part)
    if not cut:
        return None
    parts.append({"text": CUT_IN_NOTE})
    history[last] = {**history[last], "parts": [p for p in parts if p.get("text", "x")]}
    return turn.pk, history
