# ruff: noqa: F811 - the seeded fixture, imported from the router tests
"""Voice-natural review r2 (R2-1): every way he asks Alfred to remember something ends in a real
save, confirmed in words. The router's save trigger is the phone's own rule (`RememberAsk.kt`),
ported as `agents/legion/remember_ask.py`: an ask goes to the concierge, the one spec holding
`remember`, whatever other words the fact holds. Pinned against the Kotlin twice: its regexes, and
its test's own cases. Every model answer is scripted (`FakeModel`); every utterance is invented."""

from __future__ import annotations

import re
from pathlib import Path

import pytest

from agents.legion import flags, remember_ask, router
from agents.legion.lines import CHANGE_NOT_MADE
from agents.runtime import model as m
from tests.test_agents_router import _turn, seeded  # noqa: F401 - fixture

ROOT = Path(__file__).resolve().parents[2]
KOTLIN = ROOT / "app/src/main/java/com/kevin/legion/memory/RememberAsk.kt"
KOTLIN_TEST = ROOT / "app/src/test/java/com/kevin/legion/memory/RememberAskTest.kt"
_LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')


def _kotlin(path: Path) -> str:
    if not path.exists():
        pytest.skip("the phone source is not in this checkout")
    return path.read_text(encoding="utf-8")


def _unescape(literal: str) -> str:
    return re.sub(r"\\(.)", r"\1", literal)


def _kotlin_regex(source: str, name: str) -> tuple[str, bool]:
    """The pattern `private val <name> = Regex(...)` builds, and whether it ignores case: the
    call's arguments up to its own closing parenthesis, read past string literals."""
    rest = source.split(f"private val {name} = Regex(", 1)[1]
    depth, quoted, i = 1, False, 0
    while depth:
        c = rest[i]
        if quoted and c == "\\":
            i += 1
        elif c == '"':
            quoted = not quoted
        elif not quoted:
            depth += {"(": 1, ")": -1}.get(c, 0)
        i += 1
    call = rest[: i - 1]
    literals = _LITERAL.findall(call.split("RegexOption")[0])
    return "".join(_unescape(lit) for lit in literals), "RegexOption.IGNORE_CASE" in call


# The Kotlin name, the port's pattern. NAME_COMMA is translated (Python's `re` has no \p{L}) and is
# pinned by the Kotlin test's own "Alfred, remember that..." case below instead.
PORTED = {
    "SENTENCE_END": remember_ask._SENTENCE_END,
    "LEAD": remember_ask._LEAD,
    "ASK": remember_ask._ASK,
    "TRAILING_ASK": remember_ask._TRAILING_ASK,
    "NOT_A_FACT": remember_ask._NOT_A_FACT,
    "TAIL": remember_ask._TAIL,
}


@pytest.mark.parametrize("name", sorted(PORTED))
def test_the_port_holds_the_phones_regexes_word_for_word(name):
    pattern, ignore_case = _kotlin_regex(_kotlin(KOTLIN), name)
    assert pattern == PORTED[name].pattern
    assert ignore_case == bool(PORTED[name].flags & re.IGNORECASE)
    assert f"MAX_CHARS = {remember_ask.MAX_CHARS}" in _kotlin(KOTLIN)


def _kotlin_cases() -> tuple[list[tuple[str, list[str]]], list[str]]:
    """`RememberAskTest.kt`'s own cases: (words, facts kept) and the words that keep nothing."""
    text = _kotlin(KOTLIN_TEST)
    kept = [
        ([_unescape(f) for f in _LITERAL.findall(facts)], _unescape(words))
        for facts, words in re.findall(
            r'assertEquals\(\s*listOf\(((?:\s*"(?:[^"\\]|\\.)*",?)+)\s*\),'
            r'\s*kept\("((?:[^"\\]|\\.)*)"\)',
            text,
        )
    ]
    named = dict(re.findall(r'val (\w+) = listOf\("((?:[^"\\]|\\.)*)"\)', text))
    kept += [
        ([_unescape(named[var])], _unescape(words))
        for var, words in re.findall(r'assertEquals\((\w+), kept\("((?:[^"\\]|\\.)*)"\)', text)
        if var in named
    ]
    nothing = [
        _unescape(w)
        for block in re.findall(r"for \(words in listOf\((.*?)\)\) \{", text, re.S)
        for w in _LITERAL.findall(block)
    ]
    return [(words, facts) for facts, words in kept], nothing


def _saves(decision) -> bool:
    """The route holds the concierge, so `remember` is among its tools."""
    return "remember" in router.spec_for(decision.name).tools


def test_the_port_keeps_what_the_phone_keeps_on_the_phones_own_cases():
    kept, nothing = _kotlin_cases()
    # The parse found every case, so a case the regex missed cannot pass by being skipped.
    assert len(kept) >= 11 and len(nothing) >= 16, (len(kept), len(nothing))
    for words, facts in kept:
        assert remember_ask.facts(words) == facts, words
        assert _saves(router.decide(words)), words
    for words in nothing:
        assert remember_ask.facts(words) == [], words
        assert router.decide(words).reason != router.SAVE_ASK, words
    too_long = "remember that " + "word " * remember_ask.MAX_CHARS
    assert remember_ask.facts(too_long) == []


# The review's own wordings (R2-1), each with a word that once took it elsewhere.
ASKED = [
    "keep in mind I'm allergic to peanuts",
    "don't forget my passport expires in June",
    "don’t forget the boiler is serviced in May",
    "remember the wifi password is fish tank 42",
    "remember Sam likes tea",
    "the gate code is 4417, remember that",
    "the gate code is 4417. Remember that.",
    "Alfred, keep in mind that Mia takes her coffee black",
    "remember the game is on Friday",
    "remember that I parked on level 3",
    "okay so remember that the plumber comes Tuesday, thanks",
    "What's the weather? Also remember that the plumber comes Tuesday.",
]


@pytest.mark.parametrize("words", ASKED)
def test_every_wording_of_an_ask_goes_to_the_concierge(words):
    got = router.decide(words, router.GENERALIST, False, False, "2026-03-10")
    # By the trigger, or by the lexicon's own phrase ("forget my", "remember that") as before;
    # one domain the fact names may join ("wifi" is the phone's).
    assert router.CONCIERGE in got.domains and _saves(got), got
    assert got.reason in (router.SAVE_ASK, router.LEXICON)


@pytest.mark.parametrize(
    "words, want, reason",
    [
        # One other domain joins the concierge, as the lexicon already did (routing.yaml).
        ("remember that my budget is two hundred a week", "money+concierge", router.LEXICON),
        ("remember my meeting moved to Friday", "day+concierge", router.LEXICON),
        # No "remember that" for the lexicon: the trigger brings the concierge in beside money.
        ("keep in mind my budget is two hundred a week", "money+concierge", router.SAVE_ASK),
        ("don't forget the oil change is due in March", "fleet+concierge", router.SAVE_ASK),
    ],
)
def test_an_ask_keeps_one_other_domain_beside_the_concierge(words, want, reason):
    got = router.decide(words, router.GENERALIST, False, False, "2026-03-10")
    assert (got.name, got.reason) == (want, reason)
    assert _saves(got)


@pytest.mark.parametrize(
    "words, want",
    [
        # A memory question is the concierge's by its lexicon, never a save.
        ("do you remember when we went to Tahoe", "concierge"),
        ("do you remember where I parked", "places+concierge"),
        # A plain "remember" with no fact stays where it was: the generalist.
        ("I can't remember where I put my keys", "generalist"),
        ("I'll try to remember that", "concierge"),
        # "remember to ..." is a reminder, never a fact to keep: unchanged from the base router,
        # the generalist, which holds the day's reminder tools.
        ("remember to call mum", "generalist"),
        ("don't forget to buy milk", "generalist"),
    ],
)
def test_a_question_or_a_reminder_is_never_a_save(words, want):
    got = router.decide(words, router.GENERALIST, False, False, "2026-03-10")
    assert got.reason != router.SAVE_ASK
    assert got.name == want


def test_an_ask_beats_the_mail_words(monkeypatch):
    monkeypatch.setattr(flags, "mail_enabled", lambda: True)
    got = router.decide("remember that Sam's email is sam at example dot com")
    assert got.name == router.CONCIERGE and _saves(got)
    # A mail ask with no fact to keep is still the mail specialist's.
    assert router.decide("read my newest email and remember what it says").name == router.MAIL


def test_distress_and_a_waiting_yes_still_come_first():
    assert router.decide("remember that I can't go on").reason == router.DISTRESS
    assert router.decide("remember that I like tea", "day", True).reason == router.PENDING_CONFIRM


def test_an_asked_save_is_saved_and_said(seeded):
    model = m.FakeModel([m.call("remember", {"text": "I'm allergic to peanuts"}), m.say("Okay.")])
    events, state, _c = _turn(seeded, "keep in mind I'm allergic to peanuts", model)
    assert state.route["agents"] == ["concierge"] and state.route["reason"] == router.SAVE_ASK
    assert [a["name"] for a in state.actions if a["ok"] and a["writes"]] == ["remember"]
    spoken = [e.data["text"] for e in events if e.type == "sentence"]
    assert spoken == ["Okay.", "Done: saved I'm allergic to peanuts."], spoken
    assert CHANGE_NOT_MADE not in spoken
    # The real `remember` is the save: no not-saved line, and the phone is told nothing.
    assert events[-1].type == "done" and "save_ask_unsaved" not in events[-1].data


def test_a_slipped_ask_is_never_said_as_a_failed_change_of_something_the_phone_saved(seeded):
    """An ask the trigger misses is one the phone's `RememberAsk` misses too (the cases above
    agree), so the phone saved nothing. The generalist, told it holds no `remember`, says it has
    not saved it, and that is spoken as it is. If it claims a save anyway, the claim gate's line,
    "that change did not go through", is true: nothing was saved anywhere."""
    words = "note that the wifi password changed"
    assert remember_ask.facts(words) == []  # the phone keeps nothing from these words
    honest = 'I haven\'t saved that. Say "remember that" and the fact, and I will.'
    events, state, _c = _turn(seeded, words, m.FakeModel([m.say(honest)]))
    assert state.route["reason"] != router.SAVE_ASK
    assert "remember" not in router.spec_for(state.route["agents"][0]).tools
    spoken = [e.data["text"] for e in events if e.type == "sentence"]
    assert CHANGE_NOT_MADE not in spoken and "I haven't saved that." in " ".join(spoken)
    events, _s, _c = _turn(seeded, words, m.FakeModel([m.say("Saved.")]))
    assert [e.data["text"] for e in events if e.type == "sentence"] == [CHANGE_NOT_MADE]


def test_the_prompt_never_invites_a_save_the_spec_cannot_make():
    from agents.specs.locked import LOCKED

    flat = " ".join(LOCKED.split())
    assert "kept from their own words after your answer" not in flat
    assert "When it is not one of your tools, never say you saved, noted or will remember" in flat
