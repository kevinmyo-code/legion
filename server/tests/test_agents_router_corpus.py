"""Sprint 3b T3 (ADR 0096): the router never sends a question to a specialist that lacks the tool it
needs, proved four ways without a model:

1. **The utterance corpus** (`tests/data/router_utterances.yaml`): about 190 invented sentences and
   the route each must get, written by hand from the tool the sentence needs.
2. **Every term and every guard word, alone** (the forcing test T2's equality-only check could not
   be): a specialist's own phrase alone routes to it, a broad guard word alone goes to the
   generalist. A guard word that swallowed a specialist's phrase, or a phrase that swallowed a
   guard word, fails here.
3. **Every eval case's routed spec holds every tool the case expects** (`expect.calls`,
   `succeeded`, `args`, `router_read`) and routes where the case says: the cases cannot ask a spec
   for a tool it was never given.
4. **The suites recorded before T3 route as they did** (`router_routes_t2.json`): voice21, money,
   fleet and garage_gate have no route change, so no re-record.

No Django database, no network: `router.decide` reads the specs and nothing else.
"""

from __future__ import annotations

import json
from pathlib import Path

import pytest
import yaml

from agents.evals import limb_manifest, runner
from agents.legion import router, router_guard, specs

DATA = Path(__file__).resolve().parent / "data"
DAY = "2026-03-10"
CORPUS = yaml.safe_load((DATA / "router_utterances.yaml").read_text(encoding="utf-8"))["utterances"]
# Suites that drive another door (the web cascade): not this runner's, no routes to prove.
NOT_THIS_RUNNER = {"garage_gate": "the web cascade's live gate, not the agents door"}
BARE_ANSWER = {"yes", "no", "yeah", "nope"}


def _decide(said: str, previous: str = router.GENERALIST, mail_draft_live: bool = False, before=()):
    return router.decide(said, previous, False, False, DAY, mail_draft_live, before)


# =============================================================================
# 1. The corpus
# =============================================================================


def test_the_corpus_is_big_enough_and_covers_every_route_kind():
    assert len(CORPUS) >= 150
    routes = {row[1] for row in CORPUS}
    assert set(router.DOMAINS) <= routes and router.GENERALIST in routes
    assert any("+" in r for r in routes), "no merged pair in the corpus"
    # each specialist appears with at least five sentences of its own
    for name in router.DOMAINS:
        assert sum(1 for row in CORPUS if row[1] == name) >= 5, name


@pytest.mark.parametrize("row", CORPUS, ids=lambda row: row[0][:60])
def test_the_corpus_routes_as_written(row):
    said, want = row[0], row[1]
    previous = row[2] if len(row) > 2 else router.GENERALIST
    got = _decide(said, previous)
    assert got.name == want, (said, previous, got)


def test_every_merged_pair_in_the_corpus_is_in_the_fixed_domain_order():
    order = {name: i for i, name in enumerate(router.DOMAINS)}
    for row in CORPUS:
        parts = row[1].split("+")
        assert parts == sorted(parts, key=lambda p: order.get(p, 99)), row


# =============================================================================
# 2. Every term and every guard word, alone
# =============================================================================


def _all_terms():
    loaded = specs.load_specs()
    return [(name, term) for name in router.DOMAINS for term in loaded[name].router_terms]


@pytest.mark.parametrize("domain, term", _all_terms(), ids=lambda v: str(v)[:40])
def test_a_specialists_own_phrase_alone_routes_to_it(domain, term):
    found = router.domains_of(term)
    assert domain in found, (domain, term, found)


def _guard_terms():
    return [(family.name, term) for family in router_guard.FAMILIES for term in family.terms]


@pytest.mark.parametrize("family, term", _guard_terms(), ids=lambda v: str(v)[:40])
def test_a_broad_guard_word_alone_stays_with_the_generalist(family, term):
    own = {t for name in router.DOMAINS for t in specs.load_specs()[name].router_terms}
    if term in own:
        pytest.fail(f"{family}: {term!r} is also a specialist's own term")
    assert _decide(term).name == router.GENERALIST, (family, term)


def test_a_guard_word_inside_a_specialist_phrase_does_not_veto_it_but_one_beside_it_does():
    # "weight" is broad; "how's my weight" is body's own phrase.
    assert _decide("how's my weight").name == "body"
    assert _decide("how's my weight for the forecast").name == router.GENERALIST
    assert _decide("weight trend").name == "body"
    assert _decide("weight").name == router.GENERALIST
    assert _decide("my weight").name == router.GENERALIST
    # "play" is broad; "play some" is phone's own phrase.
    assert _decide("play some jazz").name == "phone"
    assert _decide("play that").name == router.GENERALIST
    # "near me" is a lookup; "alerts near" is places' own phrase.
    assert _decide("alerts near me").name == "places"
    assert _decide("coffee near me").name == router.GENERALIST


def test_a_reminder_to_call_still_routes_to_the_day_specialist():
    # `router_guard.without_reminder_calls` runs before a specialist's phrase is taken out: the
    # phrase "reminder" is what the rule needs to see.
    assert _decide("add a reminder to call the dentist tomorrow").name == "day"
    assert _decide("remind me to call mom").name == "day"
    assert _decide("call mom").name == router.GENERALIST


def test_no_specialist_holds_a_third_party_tool_and_every_one_runs_one_model():
    from assistant.read_through import THIRD_PARTY_TOOLS

    loaded = specs.load_specs()
    for name in router.DOMAINS:
        assert not set(loaded[name].tools) & THIRD_PARTY_TOOLS, name
        assert loaded[name].model == loaded["generalist"].model, name


# =============================================================================
# 3. Every eval case's routed spec holds every tool the case expects
# =============================================================================


def _suite_names():
    return sorted(p.stem for p in runner.CASES.glob("*.yaml"))


def _turn_route(said: str, previous: str) -> str:
    """The spec that answers `said`: a bare yes or no answers the write the last turn held, so
    it keeps that turn's spec (`router.decide(pending_confirm=True)`), as the runner's does."""
    if said.strip().lower().rstrip(".!") in BARE_ANSWER:
        return previous
    # A turn after one the mail specialist answered holds a draft in these suites (`mail.yaml`:
    # draft, then "send"), as `turn.py` tells the router (`mail_draft_live`).
    return _decide(said, previous, mail_draft_live=previous == router.MAIL).name


def _mail_as_the_runner_has_it(monkeypatch, name: str) -> None:
    """Mail is on for a suite that names the `fake_gmail` fixture and for no other
    (`runner._world`), so the mail suite's routes exist only then and every other suite
    (`routing`: "broad_an_email") keeps its mail words with the generalist. The wide reads
    (ADR 0097 amended 2026-12-03) are on the same way, for the `wide_reads` fixture only."""
    fixture_name = runner.load_suite(name).get("fixture")
    if fixture_name == "fake_gmail":
        monkeypatch.setenv("LEGION_MAIL", "on")
    if fixture_name == "wide_reads":
        monkeypatch.setenv("LEGION_AGENTS_WIDE_READS", "on")


def _tools_of(route: str) -> set[str]:
    return set(router.spec_for(route).tools)


def _walk(name: str):
    suite = runner.load_suite(name)
    for case in suite["cases"]:
        previous = router.GENERALIST
        limb = case.get("limb") == "phone"
        for n, turn in enumerate(case["turns"]):
            if "say" not in turn:
                # A prompt turn (`kind:`, sprint 3b T5) has no words of his: the engine speaks
                # first, never routed (`run_turn`, `prompt_turn.py`), answered by the generalist
                # spec on one round. It is not his turn, so the next follow-up keeps `previous`.
                yield suite, case, n, turn, router.GENERALIST, limb
                continue
            route = _turn_route(turn["say"], previous)
            yield suite, case, n, turn, route, limb
            previous = route


def _every_turn():
    out = []
    for name in _suite_names():
        if name in NOT_THIS_RUNNER:
            continue
        for _suite, case, n, _turn, _route, _limb in _walk(name):
            out.append(pytest.param(name, case["id"], n, id=f"{name}/{case['id']}/{n}"))
    return out


def _find(name, case_id, n):
    for suite, case, i, turn, route, limb in _walk(name):
        if case["id"] == case_id and i == n:
            return suite, case, turn, route, limb
    raise KeyError((name, case_id, n))


def test_the_garage_gate_is_skipped_for_a_named_reason():
    assert "garage_gate" in _suite_names() and NOT_THIS_RUNNER["garage_gate"]


@pytest.mark.parametrize("name, case_id, n", _every_turn())
def test_a_case_never_asks_a_spec_for_a_tool_it_lacks(name, case_id, n, monkeypatch):
    _mail_as_the_runner_has_it(monkeypatch, name)
    suite, case, turn, route, limb = _find(name, case_id, n)
    held = _tools_of(route)
    phone = {t["name"] for t in limb_manifest.TOOLS} if limb else set()
    expect = turn.get("expect") or {}
    asked = [(key, entry) for key in ("calls", "succeeded") for entry in expect.get(key, [])]
    asked += [("router_read", entry) for entry in expect.get("router_read", [])]
    asked += [("args", entry) for entry in (expect.get("args") or {})]
    for key, entry in asked:
        names = set(entry.split("|"))
        assert names & (held | phone), (
            f"{name}/{case_id} turn {n + 1}: `{key}` expects {entry}, but the spec that answers "
            f"({route}) holds {sorted(held)}"
        )
    for entry in expect.get("relayed", []):
        assert limb, f"{name}/{case_id}: `relayed` needs `limb: phone`"
        assert set(entry.split("|")) & phone, (name, case_id, entry)
    if "route" in expect:
        assert route == expect["route"], f"{name}/{case_id} turn {n + 1}: routes to {route}"


@pytest.mark.parametrize("name, case_id, n", _every_turn())
def test_a_router_read_is_one_the_router_would_run(name, case_id, n, monkeypatch):
    _mail_as_the_runner_has_it(monkeypatch, name)
    suite, case, turn, route, limb = _find(name, case_id, n)
    wanted = (turn.get("expect") or {}).get("router_read") or []
    if not wanted or "say" not in turn:
        # A prompt turn's reads are chosen by `prompt_kinds` (code), not by `router.decide` on
        # words; its own suite (`test_agents_prompt_kinds`) and the eval runner check them.
        return
    said = turn["say"]
    # What the turn before ran, for a day follow-up's read (wide reads): its expected reads.
    prior = (case["turns"][n - 1].get("expect") or {}) if n else {}
    before = tuple(prior.get("router_read", [])) + tuple(prior.get("calls", []))
    got = _decide(
        said, route if _turn_route(said, route) == route else router.GENERALIST, False, before
    )
    ran = [r["name"] for r in got.reads]
    for tool in wanted:
        assert tool in ran, f"{name}/{case_id}: the router would run {ran}, not {tool}"


def test_a_suite_that_attaches_the_phone_names_tools_the_phone_has():
    for name in _suite_names():
        if name in NOT_THIS_RUNNER:
            continue
        suite = runner.load_suite(name)
        if any(c.get("limb") for c in suite["cases"]):
            assert all(c.get("limb") in (None, "phone") for c in suite["cases"]), name
    names = {t["name"] for t in limb_manifest.TOOLS}
    assert {"clock", "control_music", "control_volume", "navigate"} <= names
    assert "flashlight" not in names, "the flashlight case needs the phone to have no such tool"


# =============================================================================
# 4. The suites recorded before T3 route as they did
# =============================================================================


def test_the_recorded_suites_route_as_they_did_before_t3():
    """`router_routes_t2.json`: the route and the router reads of every `say:` of voice21, money,
    fleet and garage_gate, taken at the T2 landing (7be0441a4), stickiness chained within each
    case. Zero route changes is what lets those cassettes stand without a paid re-record. Two reads
    are gone since (2026-12-05): voice21's to-do list read the calendar, and its recorded model
    calls the list itself, so the cassette still replays; fleet's "is the Ranger due for service?"
    read the service, and its recording answered from that read, so it was taken out of the
    cassette (`fleet.yaml` says so) until a live re-record."""
    snapshot = json.loads((DATA / "router_routes_t2.json").read_text(encoding="utf-8"))
    assert len(snapshot) >= 50
    moved, seen = [], 0
    for suite_name in ("voice21", "money", "fleet", "garage_gate"):
        for case in runner.load_suite(suite_name)["cases"]:
            previous = router.GENERALIST
            for n, turn in enumerate(case["turns"]):
                got = _decide(turn["say"], previous)
                said, route, reads = snapshot[f"{suite_name}/{case['id']}/{n}"]
                assert said == turn["say"], "the snapshot is of other sentences: re-take it"
                seen += 1
                if (got.name, [r["name"] for r in got.reads]) != (route, reads):
                    moved.append((suite_name, case["id"], said, route, got.name))
                previous = got.name
    assert seen == len(snapshot)
    assert not moved, moved
