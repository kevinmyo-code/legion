"""Recruiter demo answer fixes from the QA sweep of 2026-12-01 (#526, #527).

- #526: a profile section carried a stage direction for the assistant ("(Assistant says this and
  offers his contact details.)"). The profile is spoken verbatim, so the visitor was read the
  direction and given no contact route. Code now drops the direction and, when it promised
  contact, says the email and LinkedIn the content already shows. Never a phone number.
- #527: the privacy answer cited the bank feed's ADR. Privacy and tenancy now have curated
  picks, and every ADR number the demo's own text cites must exist and be the right decision.

Every name, address and link below is invented. No Google call, no database.
"""

from __future__ import annotations

import json
import re
from pathlib import Path

import pytest

from assistant import docs_search, personas, prompt
from demo import content as demo_content
from demo import profile, tools
from tests.test_recruiter_content import fake_content

LINKS = {
    "email": "pat@example.invalid",
    "linkedin": "https://linkedin.example.invalid/in/pat",
    "github": "https://github.example.invalid/pat",
}
SALARY = (
    "Pat discusses compensation directly. (Assistant says this and offers his contact details.)"
)


def _salary(links):
    (section,) = profile.sections_of({"Salary": SALARY}, links=links)
    return section.sentences


# =============================================================================
# #526: a stage direction is never spoken
# =============================================================================


def test_the_stage_direction_is_dropped_and_the_contact_route_is_given():
    assert _salary(LINKS) == (
        "Pat discusses compensation directly.",
        "You can reach him by email at pat@example.invalid or on LinkedIn at "
        "https://linkedin.example.invalid/in/pat.",
    )


def test_the_contact_line_gives_only_routes_the_content_has_and_never_a_phone():
    assert _salary({"email": "pat@example.invalid"})[1] == (
        "You can reach him by email at pat@example.invalid."
    )
    assert _salary({"linkedin": LINKS["linkedin"]})[1].endswith(f"LinkedIn at {LINKS['linkedin']}.")
    assert _salary({}) == ("Pat discusses compensation directly.",)
    assert _salary(None) == ("Pat discusses compensation directly.",)
    line = profile.contact_line(LINKS) or ""
    assert not re.search(r"\d{3}[ -.]?\d{3}[ -.]?\d{4}", line)
    assert profile.contact_line({"github": LINKS["github"]}) is None


def test_a_mailto_link_is_said_as_the_address():
    assert "mailto" not in (profile.contact_line({"email": "mailto:pat@example.invalid"}) or "")


def test_a_direction_that_promises_nothing_about_contact_adds_no_contact_line():
    (section,) = profile.sections_of(
        {"Hours": "Works days. (The assistant pauses here.)"}, links=LINKS
    )
    assert section.sentences == ("Works days.",)


def test_his_own_brackets_are_left_alone():
    text = "Studied Information Systems (GPA 3.8). Built a model (see the project section)."
    assert profile.strip_stage_directions(text) == (text, False)
    (section,) = profile.sections_of({"Education": text}, links=LINKS)
    assert " ".join(section.sentences) == text


@pytest.mark.parametrize(
    "direction",
    [
        "(Assistant says this.)",
        "(the assistant offers his email)",
        "(Alfred says this and shares his contact details.)",
        "(AI mentions his LinkedIn)",
    ],
)
def test_every_spelling_of_a_direction_is_caught(direction):
    clean, _wants = profile.strip_stage_directions(f"Open to talk. {direction}")
    assert clean == "Open to talk."


def test_live_about_kevin_never_hands_the_model_a_direction(monkeypatch):
    class _Row:
        content = {"profile": {"Salary": SALARY}}

    monkeypatch.setattr(
        "demo.models.RecruiterContent.for_user", staticmethod(lambda _user: _Row()), raising=True
    )
    result = tools._about_kevin(type("R", (), {"user": None})(), {})
    assert "(Assistant" not in str(result)
    assert "Pat discusses compensation directly." in str(result)


# =============================================================================
# The guard: no stage direction can sit in the persona or the prompts
# =============================================================================

# A parenthetical that speaks in the assistant's voice or tells it what to say. The page's own
# lines to the model ("(The visitor just joined the demo.)") are about the visitor and stay.
DIRECTION = re.compile(
    r"\(\s*(?:the\s+)?(?:assistant|alfred|ai|model|bot|narrator)\b[^)]*\)"
    r"|\(\s*(?:he|she|they)\s+(?:says?|offers?|explains?|mentions?|gives?|shares?)\b[^)]*\)",
    re.IGNORECASE,
)


def _text_constants(module):
    for name, value in vars(module).items():
        if name.startswith("__"):
            continue
        if isinstance(value, str) and len(value) > 20:
            yield f"{module.__name__}.{name}", value
        elif isinstance(value, tuple | list):
            for index, item in enumerate(value):
                if isinstance(item, str) and len(item) > 20:
                    yield f"{module.__name__}.{name}[{index}]", item
        elif isinstance(value, dict):
            for key, item in value.items():
                if isinstance(item, str) and len(item) > 20:
                    yield f"{module.__name__}.{name}[{key!r}]", item


def test_the_guard_pattern_catches_the_leak_it_is_named_for():
    assert DIRECTION.search(SALARY)
    assert not DIRECTION.search(prompt.RECRUITER_OPENER)
    assert not DIRECTION.search(prompt.RECRUITER_CONTINUE)


def test_no_persona_or_prompt_text_holds_a_stage_direction():
    found = [
        f"{where}: {m.group(0)}"
        for module in (prompt, personas, tools, profile)
        for where, text in _text_constants(module)
        for m in DIRECTION.finditer(text)
        # The pattern that catches directions is itself a constant of `profile`.
        if "STAGE_DIRECTION" not in where and "_MENTIONS" not in where
    ]
    assert not found, found


# =============================================================================
# #527: the ADR a demo answer cites is the right one
# =============================================================================

PRIVACY_QUESTIONS = (
    "How do you keep data private?",
    "How is privacy handled?",
    "How does tenancy work?",
    "Who can see my data?",
    "Is each household's data kept separate?",
)


@pytest.mark.parametrize("question", PRIVACY_QUESTIONS)
def test_a_privacy_question_is_pointed_at_tenancy_and_privacy_not_the_bank_feed(question):
    picks = docs_search.topic_picks(question)
    numbers = [int(path.split("/")[-1][:4]) for path, _heading in picks]
    assert numbers == [45, 52, 68, 69]
    hits = docs_search.search(question)
    assert [int(p.adr["number"]) for p in hits[:4] if p.adr] == [45, 52, 68, 69]
    assert not any(p.adr and int(p.adr["number"]) == 57 for p in hits[:4])


def test_other_questions_keep_their_own_ranking():
    assert docs_search.topic_picks("How does LEGION handle music?") == ()
    assert docs_search.topic_picks("How does memory work?") == ()
    first = docs_search.topic_picks("How does he keep the AI from making up numbers?")
    assert first and first[0][0].endswith("c3-ingestion.md")


def test_every_curated_pick_names_the_adr_it_says():
    """A pick is (file, heading). The file's number, the heading's number and the title all agree
    and the heading exists in the corpus: a renamed or renumbered ADR fails here, not in a demo."""
    titles = docs_search.adr_titles()
    headings = {
        (c["path"], c["heading"])
        for c in json.loads(docs_search.CORPUS.read_text(encoding="utf-8"))["chunks"]
    }
    picks = [pick for _pattern, group in docs_search.TOPIC_PICKS for pick in group]
    assert any(path.startswith("docs/adr/") for path, _ in picks)
    for path, heading in picks:
        assert (path, heading) in headings, f"{path}: no heading {heading!r}"
        if not path.startswith("docs/adr/"):
            continue
        file_number = int(Path(path).name[:4])
        heading_number, title = re.match(r"(\d+)\. (.+?)(?: > |$)", heading).groups()
        assert int(heading_number) == file_number, (path, heading)
        assert titles[file_number] == title, (path, title)


@pytest.mark.parametrize(
    ("cited", "expected"),
    [
        ('ADR 0045 "Households are tenants"', []),
        ("ADR 45 (amended)", []),
        ("ADR 0057 is the bank feed", []),
        ('ADR 0057 "Households are tenants"', "mismatch"),
        ("per ADR 9999", ["ADR 9999 does not exist"]),
    ],
)
def test_cite_problems_names_a_missing_or_mismatched_adr(cited, expected):
    found = docs_search.cite_problems(cited)
    if expected == "mismatch":
        assert len(found) == 1 and found[0].startswith("ADR 57 is ") and "not" in found[0]
    else:
        assert found == expected


def test_every_adr_the_demo_text_cites_exists_and_matches():
    """The static text the demo assistant is built from: prompts, personas, tool descriptions.
    (The page's content is private; its own text is checked when it loads, below.)"""
    found = [
        f"{where}: {problem}"
        for module in (prompt, personas, tools, profile)
        for where, text in _text_constants(module)
        for problem in docs_search.cite_problems(text)
    ]
    assert not found, found


def test_content_that_cites_a_missing_or_wrong_adr_is_refused_at_load():
    content = fake_content()
    assert demo_content.problems(content) == []
    content["legion"] = {
        "title": "LEGION",
        "intro": "Tenancy is ADR 9999.",
        "parts": [{"title": "Privacy", "body": 'See ADR 0057 "Households are tenants".'}],
    }
    found = demo_content.problems(content)
    assert any("legion/intro" in p and "ADR 9999 does not exist" in p for p in found), found
    assert any("legion/parts/0/body" in p and "ADR 57 is" in p for p in found), found


def test_content_that_cites_the_right_adr_loads():
    content = fake_content()
    content["legion"] = {
        "title": "LEGION",
        "intro": 'Tenancy is ADR 0045 "Households are tenants".',
        "parts": [],
    }
    assert demo_content.problems(content) == []
