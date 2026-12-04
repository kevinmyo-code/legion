"""The lab (LAB-517 T2): `board/lab.py`, `GET /api/lab` and `lab_status`, dark behind the board.

Proved from the outside: the switch, a board never sent, per-project counts and questions, member
privacy on the Claude machines, GitHub not set up, GitHub counts from a fake `_get` keyed by path,
the GitHub cache (a success kept 120 s, a failure asked again), a GitHub that stalls (read after
every database read, inside its budget, never blanking the rest), the marker test that keeps
`lab_status` out of `THIRD_PARTY_TOOLS` (no GitHub text anyone can write reaches any door), the
tool's code-spoken contract, and the card's shape against `shared/cards/lab.json`. Every card,
machine, session, repo and title is invented.
"""

from __future__ import annotations

import json
from datetime import timedelta
from pathlib import Path

import pytest
from django.core.cache import cache
from django.test.client import RequestFactory
from django.utils import timezone
from rest_framework.request import Request
from rest_framework.test import APIClient

from board import lab, reading
from board.flags import BOARD_ENV
from board.tool import LAB_NOT_FOR_RECRUITER, LAB_OFF, lab_status
from engine_mcp import github_status as gh
from engine_mcp.tools import ENDS_TURN, FOR_MODEL, REPLAY_AS, SPEAK_VERBATIM
from tests.conftest import _client_for, _member

pytestmark = pytest.mark.django_db

LAB = "/api/lab"
BOARD = "/api/board"
WRITER = "/api/board/writer"
FIXTURE = Path(__file__).resolve().parents[2] / "shared/cards/lab.json"
REPO = "example-user/sample"


@pytest.fixture(autouse=True)
def _fresh_cache():
    cache.clear()
    yield
    cache.clear()


@pytest.fixture
def on(monkeypatch):
    monkeypatch.setenv(BOARD_ENV, "on")


def _fixture() -> dict:
    if not FIXTURE.exists():
        pytest.skip("shared/cards/lab.json is not in this checkout")
    return json.loads(FIXTURE.read_text(encoding="utf-8"))


def _card(card_id, col, title, project, **extra):
    return {"id": card_id, "col": col, "kind": "agent", "title": title, "project": project, **extra}


def _push(client, *cards):
    response = client.post(WRITER)
    assert response.status_code == 201, response.content
    laptop = APIClient()
    laptop.credentials(HTTP_AUTHORIZATION=f"Token {response.json()['token']}")
    body = {"generated": "2031-04-02T10:00:00+00:00", "cards": list(cards)}
    pushed = laptop.put(BOARD, data=json.dumps(body), content_type="application/json")
    assert pushed.status_code == 200, pushed.content


def _request(user):
    django_request = RequestFactory().post("/api/assistant/turn")
    django_request.user = user
    request = Request(django_request)
    request.user = user
    return request


def _machine(household, user, name="Workshop PC", scope="full"):
    from claude_session.models import ClaudeMachine
    from household.models import DeviceToken

    worker, _ = DeviceToken.issue(user, f"claude-session-{name}")
    return ClaudeMachine.objects.create(
        household=household,
        name=name,
        scope=scope,
        token=worker,
        last_seen_at=timezone.now(),
        reported_state="busy",
    )


def _session(machine, session_id, name, state="waiting"):
    from claude_session.models import ClaudeCodeSession

    now = timezone.now()
    return ClaudeCodeSession.objects.create(
        household=machine.household,
        machine=machine,
        session_id=session_id,
        project="garden",
        name=name,
        state=state,
        waiting_since=now - timedelta(minutes=12) if state == "waiting" else None,
        last_seen_at=now,
    )


def _approval(household, user, machine, status="needs_confirmation"):
    from claude_session.models import ClaudeTask

    return ClaudeTask.objects.create(
        household=household,
        user=user,
        machine=machine,
        origin="named",
        request="Brew the green one",
        status=status,
        question="Brew the green one?",
    )


def _github(monkeypatch, table: dict, repos: str = REPO) -> list[str]:
    """`_get` answering by path (the part before `?`); every asked path is recorded."""
    monkeypatch.setenv(gh.TOKEN_ENV, "test-token-not-real")
    monkeypatch.setenv(gh.REPOS_ENV, repos)
    asked: list[str] = []

    def fake(cfg, path):
        asked.append(path)
        answer = table.get(path.split("?", 1)[0])
        if answer is None:
            raise AssertionError(f"unexpected path {path}")
        if isinstance(answer, Exception):
            raise answer
        return answer

    monkeypatch.setattr(gh, "_get", fake)
    return asked


def _run(workflow_id, conclusion, name="Server", status="completed", branch="main"):
    return {
        "workflow_id": workflow_id,
        "name": name,
        "status": status,
        "conclusion": conclusion,
        "head_branch": branch,
    }


def _repo_table(repo=REPO, runs=(), pulls=(), open_issues=5, **meta):
    return {
        f"/repos/{repo}": {"default_branch": "main", "open_issues_count": open_issues, **meta},
        f"/repos/{repo}/actions/runs": {"workflow_runs": list(runs)},
        f"/repos/{repo}/pulls": list(pulls),
    }


def _pull(n, title="Add a kettle timer", ref="feat/kettle"):
    return {"number": n, "title": title, "head": {"ref": ref}}


# ---- 1. the switch ------------------------------------------------------------------------------


def test_off_the_lab_is_404_and_lab_status_is_in_no_list(auth_client, household_user, monkeypatch):
    from agents.evals.runner import member_request
    from agents.legion import specs
    from agents.legion.gateway import LegionGateway
    from assistant.surface import tools_for

    def generalist() -> set[str]:
        gateway = LegionGateway(member_request(household_user))
        return {d["name"] for d in gateway.declarations(specs.spec("generalist"))}

    assert auth_client.get(LAB).status_code == 404
    assert "lab_status" not in {t.name for t in tools_for(household_user)}
    assert "lab_status" not in generalist()
    result = lab_status(_request(household_user), {})
    assert result.is_error and result.text == LAB_OFF
    monkeypatch.setenv(BOARD_ENV, "on")
    assert "lab_status" in {t.name for t in tools_for(household_user)}
    assert "lab_status" in generalist()


# ---- 2. a board never sent ----------------------------------------------------------------------


def test_a_board_never_sent_says_so_and_the_machines_are_still_listed(
    on, auth_client, household_a, household_user
):
    _machine(household_a, household_user)
    body = auth_client.get(LAB).json()
    assert body["spoken"][0] == reading.NEVER_SENT
    card = body["card"]
    assert card["board"] == "never_sent" and card["note"] == reading.NEVER_SENT
    assert card["projects"] == []
    assert [p["name"] for p in card["places"]] == ["Workshop PC"]
    assert card["places"][0]["state"] == "busy"


# ---- 3. projects --------------------------------------------------------------------------------


def test_projects_count_per_project_in_the_laptops_order_with_their_own_questions(
    on, auth_client
):
    # Jeep's cards are pushed first: the lab still lists the phone first (`PROJECTS` order).
    _push(
        auth_client,
        _card("brakes", "needs_kevin", "Order the softer pads?", "jeep", ask="Soft or hard?"),
        _card("wax", "queued", "Wax the hood", "jeep"),
        _card("orb", "working", "Bigger orb", "phone"),
        _card("fonts", "testing", "Serif sizes", "phone"),
        _card("icons", "done", "New icons", "phone"),
        _card("teapot", "needs_kevin", "Pick a teapot", "phone", ask="Blue or green?", age_min=5),
        _card("kettle", "needs_kevin", "Kettle colour", "phone", ask="Red?", age_min=30),
        _card(
            "toast", "needs_kevin", "Toast level", "phone", ask="Dark?", answer={"choice": "yes"}
        ),
    )
    card = _client_get_card(auth_client)
    assert card["board"] == "ok"
    assert [p["id"] for p in card["projects"]] == ["phone", "jeep"]
    phone, jeep = card["projects"]
    assert (phone["name"], phone["working"], phone["testing"], phone["queued"], phone["done"]) == (
        "LEGION phone",
        1,
        1,
        0,
        1,
    )
    # Longest wait first; an answered question waits on the card's owner, not on him.
    assert [n["title"] for n in phone["needs"]] == ["Kettle colour", "Pick a teapot"]
    assert {n["kind"] for n in phone["needs"]} == {"question"}
    assert [n["title"] for n in jeep["needs"]] == ["Order the softer pads?"]
    assert (jeep["queued"], jeep["more"]) == (1, 0)
    assert "Toast level" not in json.dumps(card["projects"])
    # Counted as well as listed, so a project whose cards all wait on him is never "nothing open";
    # the answer he gave and nobody picked up is open too.
    assert (phone["waiting"], phone["answered"]) == (2, 1)
    assert (jeep["waiting"], jeep["answered"]) == (1, 0)


def _client_get_card(client) -> dict:
    response = client.get(LAB)
    assert response.status_code == 200, response.content
    card = response.json()["card"]
    assert card is not None
    return card


# ---- 4. member privacy ---------------------------------------------------------------------------


def test_a_members_machines_sessions_and_approvals_are_his_alone(
    on, auth_client, household_a, household_user
):
    machine = _machine(household_a, household_user)
    _session(machine, "s-1", "garden planner")
    _session(machine, "s-2", "quiet one", state="busy")
    task = _approval(household_a, household_user, machine)
    stray = _approval(household_a, household_user, None)
    # Waits for him to pick a machine (LAB-517 T2 review 2); a queued one waits on nobody.
    unplaced = _approval(household_a, household_user, None, status="needs_machine")
    _approval(household_a, household_user, None, status="queued")
    _push(auth_client, _card("teapot", "needs_kevin", "Pick a teapot", "phone", ask="Blue?"))

    card = _client_get_card(auth_client)
    workshop, nowhere = card["places"]
    assert (workshop["name"], workshop["sessions"]) == ("Workshop PC", 2)
    assert [(n["kind"], n["title"]) for n in workshop["needs"]] == [
        ("session", "garden planner"),
        ("approval", f"Claude task {task.id}"),
    ]
    assert workshop["needs"][0]["age_min"] == 12
    assert nowhere["name"] == lab.NO_MACHINE and nowhere["state"] == lab.NO_MACHINE_STATE
    assert [(n["kind"], n["title"]) for n in nowhere["needs"]] == [
        ("approval", f"Claude task {stray.id}"),
        (lab.PICK_MACHINE, f"Claude task {unplaced.id}"),
    ]
    # Said and handed to the model as a count, the one on no machine included.
    body = auth_client.get(LAB).json()
    assert "2 Claude tasks wait for your yes." in body["spoken"]
    assert "2 Claude tasks wait for your yes." in body["for_model"]

    member_b = _member(household_a, "b@example.com")
    as_b = _client_for(member_b)
    seen_by_b = [json.dumps(as_b.get(LAB).json())]
    result = lab_status(_request(member_b), {})
    seen_by_b += [result.text, json.dumps(result.structured), json.dumps(result.card)]
    for words in (
        "Workshop PC",
        "garden planner",
        "quiet one",
        f"Claude task {task.id}",
        f"Claude task {stray.id}",
        f"Claude task {unplaced.id}",
        "Pick a teapot",
        "teapot",
        "for your yes",
    ):
        for seen in seen_by_b:
            assert words not in seen, words
    assert json.loads(seen_by_b[0])["card"]["places"] == []


# ---- 5. GitHub not set up ------------------------------------------------------------------------


def test_github_not_set_up_is_a_sentence_and_no_spoken_line(on, auth_client):
    body = auth_client.get(LAB).json()
    assert body["card"]["github"] == {
        "state": "not_configured",
        "note": lab.NOT_SET,
        "repos": [],
        "more": 0,
    }
    assert not any("GitHub" in line for line in body["spoken"])
    assert body["for_model"].endswith("GitHub is not set up.")
    assert _fixture()["words"]["github_not_set"] == lab.NOT_SET


# ---- 6. GitHub counts ----------------------------------------------------------------------------


def test_github_counts_builds_per_workflow_id_and_issues_less_pull_requests(
    on, auth_client, monkeypatch
):
    runs = [
        _run(1, "success"),
        # The same name, another workflow: latest per workflow_id, never per name.
        _run(2, "failure"),
        _run(1, "failure"),  # older than workflow 1's latest
    ]
    asked = _github(monkeypatch, _repo_table(runs=runs, pulls=[_pull(1), _pull(2)]))
    body = auth_client.get(LAB).json()
    repo = body["card"]["github"]["repos"][0]
    shown = ("repo", "read", "builds", "pull_requests", "issues", "capped")
    assert {k: repo[k] for k in shown} == {
        "repo": REPO,
        "read": True,
        "builds": "failing",
        "pull_requests": 2,
        "issues": 3,
        "capped": False,
    }
    assert asked == [
        f"/repos/{REPO}",
        f"/repos/{REPO}/actions/runs?event=push&branch=main&per_page=20",
        f"/repos/{REPO}/pulls?state=open&per_page=100",
    ]
    assert body["spoken"][-1] == (
        "On GitHub, sample: a build is failing, 2 pull requests open and 3 issues open."
    )
    assert "sample builds failing, 2 open pull requests, 3 open issues" in body["for_model"]


@pytest.mark.parametrize(
    ("runs", "builds"),
    [
        ([_run(1, "success"), _run(1, "failure")], "passing"),
        ([_run(1, None, status="in_progress"), _run(2, "failure")], "running"),
        ([_run(1, "success"), _run(2, "skipped"), _run(3, "neutral")], "passing"),
        ([_run(1, "cancelled")], "unknown"),
        ([], "none"),
    ],
)
def test_build_states(runs, builds):
    assert gh._builds(runs) == builds


def test_a_hundred_pull_requests_is_capped_and_issues_are_not_counted(
    on, auth_client, monkeypatch
):
    pulls = [_pull(n) for n in range(100)]
    _github(monkeypatch, _repo_table(runs=[_run(1, "success")], pulls=pulls, open_issues=140))
    body = auth_client.get(LAB).json()
    repo = body["card"]["github"]["repos"][0]
    assert (repo["pull_requests"], repo["capped"], repo["issues"]) == (100, True, None)
    assert body["spoken"][-1] == (
        "On GitHub, sample: the latest builds passed, 100 or more pull requests open and issues "
        "not counted."
    )


# ---- 7. the GitHub cache -------------------------------------------------------------------------


class _SpyCache:
    """Django's cache, with every `set` recorded."""

    def __init__(self):
        self.sets: list[tuple[str, int]] = []

    def get(self, key):
        return cache.get(key)

    def set(self, key, value, ttl):
        self.sets.append((key, ttl))
        cache.set(key, value, ttl)


def test_a_success_is_cached_two_minutes_and_a_failure_is_asked_again(
    on, auth_client, monkeypatch
):
    gone = "example-user/gone"
    table = _repo_table(runs=[_run(1, "success")])
    table[f"/repos/{gone}"] = gh.GitHubFailed(gh._http_sentence(404), 404)
    asked = _github(monkeypatch, table, repos=f"{REPO},{gone}")
    spy = _SpyCache()
    monkeypatch.setattr(lab, "cache", spy)

    first = auth_client.get(LAB).json()["card"]["github"]["repos"]
    assert [r["read"] for r in first] == [True, False]
    assert first[1]["note"] == (
        f"Nothing was read from GitHub for {gone}. GitHub says it is not there (404), or the token "
        "cannot see it."
    )
    assert spy.sets == [(f"lab:github:{REPO}", 120)]
    assert len(asked) == 4  # three for the repo that read, one for the one that failed

    second = auth_client.get(LAB).json()
    assert [r["read"] for r in second["card"]["github"]["repos"]] == [True, False]
    # The success came from the cache; the failure was asked again.
    assert asked[4:] == [f"/repos/{gone}"]
    assert spy.sets == [(f"lab:github:{REPO}", 120)]
    assert second["spoken"][-1] == (
        "On GitHub, sample: the latest builds passed, no pull requests open and 5 issues open; "
        "gone could not be read."
    )


def test_every_repo_failing_is_one_sentence(on, auth_client, monkeypatch):
    _github(monkeypatch, {f"/repos/{REPO}": gh.GitHubFailed(gh._http_sentence(401), 401)})
    body = auth_client.get(LAB).json()
    assert body["spoken"][-1] == lab.ALL_FAILED
    assert body["for_model"].endswith("GitHub could not be read.")


def test_a_github_that_stalls_is_read_last_and_costs_only_its_budget(
    on, auth_client, household_a, household_user, monkeypatch
):
    """Every database read comes before GitHub, and GitHub gets `GITHUB_BUDGET_S` for every repo
    together: a GitHub that never answers costs that, the board and the machines still answer, and
    each repo says in words that nothing was read. The clock is faked (`legion.deadline` reads
    `time.monotonic`): each call to the stalled GitHub uses all the time it is given."""
    import time

    from django.db import connection
    from django.test.utils import CaptureQueriesContext

    from legion import deadline

    other = "example-user/other"
    _machine(household_a, household_user)
    _push(auth_client, _card("orb", "working", "Bigger orb", "phone"))
    monkeypatch.setenv(gh.TOKEN_ENV, "test-token-not-real")
    monkeypatch.setenv(gh.REPOS_ENV, f"{REPO},{other}")
    waited = [0.0]
    real = time.monotonic
    monkeypatch.setattr(deadline.time, "monotonic", lambda: real() + waited[0])
    asked: list[tuple[str, int]] = []

    with CaptureQueriesContext(connection) as queries:

        def stalls(cfg, path):
            asked.append((path, len(queries.captured_queries)))
            waited[0] += deadline.cap(gh.TIMEOUT_SECONDS)
            raise gh.GitHubFailed("GitHub could not be reached (TimeoutError).")

        monkeypatch.setattr(gh, "_get", stalls)
        out = lab.build(_request(household_user))

    assert waited[0] <= lab.GITHUB_BUDGET_S + 0.1
    # One call used the whole budget; the second repo was never asked.
    assert [path for path, _ in asked] == [f"/repos/{REPO}"]
    assert asked[0][1] == len(queries.captured_queries), "a database read came after GitHub"
    repos = out["lab"]["github"]["repos"]
    assert [r["read"] for r in repos] == [False, False]
    assert repos[1]["note"] == f"Nothing was read from GitHub for {other}. {lab.TOO_SLOW}"
    assert out["spoken"][-1] == lab.ALL_FAILED
    assert out["for_model"].endswith("GitHub could not be read.")
    assert [p["name"] for p in out["lab"]["places"]] == ["Workshop PC"]
    assert out["lab"]["projects"][0]["working"] == 1


# ---- 8. the marker test: no GitHub text anyone can write reaches any door --------------------


def test_no_github_text_reaches_the_lab_or_lab_status(on, auth_client, household_user, monkeypatch):
    """Why `lab_status` is not in `THIRD_PARTY_TOOLS`: a workflow name, a branch, a PR title and
    ref and an issue title are all writable by others on a public repo, and none is returned."""
    table = _repo_table(
        runs=[_run(1, "success", name="ZZMARK build", branch="ZZMARK-branch")],
        pulls=[_pull(7, title="ZZMARK pull request", ref="ZZMARK-ref")],
        description="ZZMARK repo description",
    )
    table[f"/repos/{REPO}/issues"] = [{"number": 8, "title": "ZZMARK issue"}]
    _github(monkeypatch, table)
    seen = [json.dumps(auth_client.get(LAB).json())]
    result = lab_status(_request(household_user), {})
    assert not result.is_error, result.text
    seen += [result.text, json.dumps(result.structured), json.dumps(result.card)]
    assert result.card["github"]["repos"][0]["read"] is True
    for text in seen:
        assert "ZZMARK" not in text

    from assistant.read_through import THIRD_PARTY_TOOLS

    assert "lab_status" not in THIRD_PARTY_TOOLS


# ---- 9. lab_status -------------------------------------------------------------------------------


def test_lab_status_speaks_the_labs_lines_by_code_and_hands_the_model_no_title(
    on, auth_client, household_a, household_user
):
    _machine(household_a, household_user)
    _push(
        auth_client,
        _card("teapot", "needs_kevin", "Pick a teapot", "phone", ask="Blue or green?"),
        _card("orb", "working", "Bigger orb", "phone"),
    )
    spoken = auth_client.get(LAB).json()["spoken"]
    result = lab_status(_request(household_user), {})
    assert not result.is_error, result.text
    assert result.structured[SPEAK_VERBATIM] == spoken
    assert result.structured[ENDS_TURN] is True
    # REPLAY_AS is the line the model's next turn sees in its history: no card text either.
    model_texts = (result.text, result.structured[FOR_MODEL], result.structured[REPLAY_AS])
    for title in ("Pick a teapot", "Bigger orb", "Blue or green", "Workshop PC"):
        for model_text in model_texts:
            assert title not in model_text, title
    assert any("Pick a teapot" in line for line in spoken)
    assert result.card["key"] == "lab" and result.card["card"] == "lab"


def test_a_recruiter_has_no_lab(on):
    import uuid

    from household.models import DeviceToken, Household, HouseholdMember, User

    visit = Household.objects.create(name="Invented visit", is_demo_visit=True)
    visitor = User.objects.create_user(email=f"visitor-{uuid.uuid4().hex[:8]}@demo.invalid")
    HouseholdMember.objects.create(user=visitor, household=visit, role=HouseholdMember.RECRUITER)
    _token, key = DeviceToken.issue(
        visitor,
        "Demo visit",
        DeviceToken.SCOPE_WRITE,
        expires_at=timezone.now() + timedelta(hours=2),
    )
    client = APIClient()
    client.credentials(HTTP_AUTHORIZATION=f"Token {key}")
    assert client.get(LAB).status_code == 403
    result = lab_status(_request(visitor), {})
    assert result.is_error and result.text == LAB_NOT_FOR_RECRUITER


def test_mcp_neither_lists_nor_runs_lab_status(on, settings, household_user):
    from engine_mcp.server import _tools_for_request
    from tests.test_engine_mcp import call, client_with

    assert "lab_status" not in {t.name for t in _tools_for_request(_request(household_user))}
    settings.LEGION_MCP = True
    is_error, text, structured = call(client_with(household_user), "lab_status", {})
    assert is_error and text.startswith("Nothing was read."), text
    assert structured is None


# ---- 10. the card's shape is the shared fixture's --------------------------------------------


def _same_keys(built: list[dict], example: dict, where: str):
    for item in built:
        assert set(item) == set(example), (where, sorted(set(item) ^ set(example)))


def test_the_cards_keys_match_the_shared_fixture(
    on, auth_client, household_a, household_user, monkeypatch
):
    example = _fixture()["card"]
    gone = "example-user/gone"
    table = _repo_table(runs=[_run(1, "success")])
    table[f"/repos/{gone}"] = gh.GitHubFailed(gh._http_sentence(404), 404)
    _github(monkeypatch, table, repos=f"{REPO},{gone}")
    machine = _machine(household_a, household_user)
    _session(machine, "s-1", "garden planner")
    _approval(household_a, household_user, machine)
    _approval(household_a, household_user, None)
    _push(auth_client, _card("teapot", "needs_kevin", "Pick a teapot", "phone", ask="Blue?"))

    card = _client_get_card(auth_client)
    assert set(card) == set(example)
    _same_keys(card["projects"], example["projects"][0], "project")
    needs = [n for p in card["projects"] for n in p["needs"]]
    _same_keys(needs, example["projects"][0]["needs"][0], "need")
    _same_keys(card["places"], example["places"][0], "place")
    needs = [n for p in card["places"] for n in p["needs"]]
    _same_keys(needs, example["places"][0]["needs"][0], "need")
    assert set(card["github"]) == set(example["github"])
    read, not_read = card["github"]["repos"]
    _same_keys([read], example["github"]["repos"][0], "repo read")
    _same_keys([not_read], example["github"]["repos"][2], "repo not read")


def test_a_task_waiting_for_a_machine_is_said_and_counted(
    on, auth_client, household_a, household_user
):
    """Two machines online and no machine named: the task waits for him to pick one. The voice used
    to say "0 waiting on you" over it, and the model was given the same zero."""
    _machine(household_a, household_user, name="Alpha PC")
    _machine(household_a, household_user, name="Beta PC")
    _approval(household_a, household_user, None, status="needs_machine")
    _push(auth_client, _card("orb", "working", "Bigger orb", "phone"))
    body = auth_client.get(LAB).json()
    line = "1 Claude task waits for you to pick a machine."
    assert line in body["spoken"] and line in body["for_model"]
    # Not an approval: it is counted on its own line, never folded into the yes count.
    assert not any("wait for your yes" in x or "waits for your yes" in x for x in body["spoken"])
    result = lab_status(_request(household_user), {})
    assert line in result.structured[SPEAK_VERBATIM] and line in result.structured[FOR_MODEL]
    _approval(household_a, household_user, None, status="needs_machine")
    assert "2 Claude tasks wait for you to pick a machine." in auth_client.get(LAB).json()["spoken"]


def test_a_full_brief_still_speaks_all_three_trailing_sentences(
    on, auth_client, household_a, household_user, monkeypatch
):
    """The brief at its longest (5 lines), then asked, pick-a-machine and GitHub: 8 in all. A cap
    of 7 cut the GitHub sentence, so a failing build went unsaid (LAB-517 T2 review 4)."""
    machine = _machine(household_a, household_user)
    # The brief's five: freshness, counts, who waits, what is in flight, and the waiting session.
    _session(machine, "s1", "Greenhouse")
    _approval(household_a, household_user, machine)
    _approval(household_a, household_user, None, status="needs_machine")
    _github(monkeypatch, _repo_table(runs=[_run(1, "failure")]))
    _push(
        auth_client,
        _card("teapot", "needs_kevin", "Pick a teapot", "phone", ask="Blue or green?"),
        _card("orb", "working", "Bigger orb", "phone"),
    )
    spoken = auth_client.get(LAB).json()["spoken"]
    assert len(spoken) == 8, spoken
    assert "waits for your yes" in spoken[5] or "wait for your yes" in spoken[5]
    assert spoken[6] == "1 Claude task waits for you to pick a machine."
    assert "a build is failing" in spoken[7]
    assert len(lab_status(_request(household_user), {}).structured[SPEAK_VERBATIM]) == 8
