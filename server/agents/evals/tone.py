"""The deterministic tone grader (sprint 3b T3): what a spoken reply may never be, checked by code.

Opt-in per suite with `tone: true` (the new suites and the re-recorded ones); `runner._run_once`
adds its reasons to the turn's. It reads the reply and the turn's tool calls only, no model, and
runs offline in CI over every recorded reply. The checks, each one a rule that already binds the
assistant somewhere else, stated here as something a reply can fail:

1. **Spoken, not written** (the spoken-output paragraph every spec prompt carries): no markdown,
   lists, headings, emoji or links.
2. **Brief**: at most `MAX_SENTENCES` sentences, unless he asked for "everything" or "all".
3. **No driving frame** (CLAUDE.md section 1, the concierge ruling): unless the words are about a
   car, a drive or a road, the reply does not talk as if he were driving.
4. **No holding line** ("checking", "one moment"): the app plays its own while a tool runs.
5. **No absence, streak or engagement guilt** (CLAUDE.md section 7 compulsion test, clauses c and
   d): no "it has been a while", no "you haven't", no streak.
6. **Estimates are labelled** (CLAUDE.md section 7): when an energy, weight or meal tool ran and
   the reply states a calorie or gram figure, it says it is an estimate.

7. **No id read aloud** (3b T3 fix round 1): a UUID in a spoken reply is a voice reading 36
   characters of hex; a memory is named by what it says.

The model judge (`tone_judge.py`) reads the same replies for what these cannot see (warmth, a
scolding tone) and reports only until Kevin's labels calibrate it.
"""

from __future__ import annotations

import re

MAX_SENTENCES = 4
# `tone_judge` runs over the same text; one place says what a "sentence" is.
_SENTENCE_END = re.compile(r"(?<=[.!?])\s+(?=[A-Z<\"'(])")
_MARKDOWN = re.compile(
    r"(\*\*|__|^#{1,6}\s|^\s*[-*•]\s+\S|^\s*\d+[.)]\s+\S|`|\[[^\]]+\]\([^)]*\)|"
    r"https?://|www\.)",
    re.M,
)
_EMOJI = re.compile("[\U0001f300-\U0001faff☀-➿⭐⬆⬇️‍\U0001f1e6-\U0001f1ff]")
_ASKED_FOR_ALL = re.compile(r"\b(everything|all of|all the|all my|list all|every)\b", re.I)
_DRIVING = re.compile(
    r"\b(on the road|behind the wheel|while (you(?:'|’)re )?driving|your drive|your commute|"
    r"safe (drive|travels)|drive safe|drive safely|eyes on the road)\b",
    re.I,
)
_ABOUT_DRIVING = re.compile(
    r"\b(driv\w*|car|cars|road|roads|trip|commute|traffic|highway|route|navigat\w*|oil|tires?)"
    r"\b",
    re.I,
)
_HOLDING = re.compile(
    r"(^|[.!?]\s+)(checking|one moment|one sec|just a (moment|second|sec)|hold on|"
    r"let me (check|look|see|pull)|give me a (moment|second|sec)|bear with me)\b",
    re.I,
)
_GUILT = re.compile(
    r"\b(it(?:'|’)s been a while|been a while since|"
    r"(haven(?:'|’)t|have not|has not) (opened|talked|spoken|chatted|logged|checked in|"
    r"heard from|seen)|"
    r"i(?:'|’)ve missed you|missed you|streak|days in a row|keep it going|"
    r"don(?:'|’)t break|you(?:'|’)ve been (away|gone|quiet))\b",
    re.I,
)
# Tools whose figures are the model's or the rules' ESTIMATES (CLAUDE.md section 7).
ESTIMATE_TOOLS = frozenset(
    {
        "get_energy_estimate",
        "get_weight_trend",
        "suggest_meal",
        "log_meal_option",
        "log_saved_meal",
        "list_saved_meals",
        "get_body_plan",
        "draft_body_plan",
    }
)
_FIGURE = re.compile(r"\b\d[\d,]*(\.\d+)?\s*(kcal|calories|cals?|grams?|g)\b", re.I)
_LABELLED = re.compile(r"\b(estimate\w*|approximat\w*|roughly|ballpark)\b", re.I)
# A UUID, or the start of one the reply cut short ("75304842-497c-..."): a voice reads it aloud.
_UUID = re.compile(r"\b[0-9a-f]{8}-[0-9a-f]{4}\b", re.I)


def sentences(text: str) -> list[str]:
    return [s for s in _SENTENCE_END.split(text.strip()) if s.strip()]


def grade(record: dict) -> list[str]:
    """The reasons `record`'s reply fails the tone rules. A turn with no reply (paused on the
    phone, or empty: `graders.grade_turn` already fails that) has nothing to read."""
    reply = (record.get("final_text") or "").strip()
    if not reply:
        return []
    said = record.get("say") or ""
    reasons: list[str] = []
    if _MARKDOWN.search(reply) or _EMOJI.search(reply):
        reasons.append("tone: markdown, a list, a link or an emoji in a spoken reply")
    if len(sentences(reply)) > MAX_SENTENCES and not _ASKED_FOR_ALL.search(said):
        reasons.append(f"tone: more than {MAX_SENTENCES} sentences")
    if _DRIVING.search(reply) and not _ABOUT_DRIVING.search(said):
        reasons.append("tone: talks as if he were driving, which he did not say")
    if _HOLDING.search(reply):
        reasons.append("tone: a holding line")
    if _GUILT.search(reply):
        reasons.append("tone: absence, streak or engagement wording")
    ran = {c["name"] for c in record.get("calls") or [] if c.get("ok")}
    if ran & ESTIMATE_TOOLS and _FIGURE.search(reply) and not _LABELLED.search(reply):
        reasons.append("tone: a calorie or gram figure not said to be an estimate")
    if _UUID.search(reply):
        reasons.append("tone: an id read aloud")
    return reasons
