"""The lab (LAB-517 T2): where things stand, per project, on his Claude machines and on GitHub.

Kevin, 2026-12-03: what waits on him goes under its own project, and the lab is worked by voice
first. One builder feeds every door so they cannot disagree: the lines a voice says
(`lab_status`, the phone's `claude_session` `where`), the words the model is handed, the Lab card
and `GET /api/lab` (`board.lab_views`). DARK with the rest of the board (`board.flags`).

**Card text never reaches a model.** Card titles and session names are agent-written; they sit in
`spoken` and in the card only, both said or shown by code (`board.reading`'s rule). `for_model`
holds freshness, counts and GitHub counts. GitHub is read through `github_status.counts`, which
returns counts and a build state and nothing else, so no title, branch or workflow name a stranger
can write on a public repo is anywhere in the lab (`tests/test_lab.py`'s marker test). That is why
`lab_status` is not in `assistant.read_through.THIRD_PARTY_TOOLS`.

**Unreadable is never empty.** A board the laptop never sent says so (`reading.NEVER_SENT`);
GitHub not set up says so (`NOT_SET`); a repo GitHub would not answer for says so on its own row.
A GitHub failure is never cached, so the next read asks again.

**GitHub is read last, on a budget.** Every database read is done first, then GitHub gets at most
`GITHUB_BUDGET_S` for every repo together (less when the tool's own deadline has less left). A
GitHub that stalls costs that budget and no more: the board and the machines still answer, and
each repo it had no time for says so on its own row (`TOO_SLOW`), never as zero.
"""

from __future__ import annotations

from datetime import timedelta

from django.core.cache import cache
from django.utils import timezone

from board import cards as board_cards
from board import queue, reading
from legion import deadline

GITHUB_TTL = 120  # s, per repo; a failure is never cached
# s, every repo together: well inside a tool's deadline (`assistant.cascade.LIMITS`) and the
# phone's HTTP read timeout on `GET /api/lab`, so a stalled GitHub never fails the whole lab.
GITHUB_BUDGET_S = 3.0
NEEDS_SHOWN = 5
REPOS_SHOWN = 5
SESSIONS_WITHIN = timedelta(hours=24)
# The brief's five sentences at most, then the approvals sentence, the pick-a-machine sentence and
# the GitHub sentence: none of the last three is cut for room (it was 6 before the approvals
# sentence, 7 before the pick-a-machine one; LAB-517 T2 reviews 3 and 4).
SPOKEN_MAX = 8
SPOKEN_REPOS = 2
NO_MACHINE = "No machine"
# Its place state: not "unknown", which the card words as "Unknown. 0 sessions." for a place that
# is no machine at all (LAB-517 T2 review 3).
NO_MACHINE_STATE = "none"
# A need's kind for a task waiting for him to pick a machine (the phone's `LabWords.PICK_MACHINE`).
PICK_MACHINE = "pick_machine"

NOT_SET = "GitHub is not set up on this engine, so builds and pull requests are not known."
ALL_FAILED = "GitHub could not be read just now, so builds and pull requests are not known."
TOO_SLOW = "GitHub did not answer in time, so nothing is known."
BUILD_WORDS = {
    "passing": "the latest builds passed",
    "failing": "a build is failing",
    "running": "a build is running",
    "none": "no builds yet",
    "unknown": "the builds are in an unclear state",
}


def _minutes(now, since) -> int:
    if since is None:
        return 0
    return max(0, int((now - since).total_seconds() // 60))


def _shown(needs: list[dict]) -> tuple[list[dict], int]:
    return needs[:NEEDS_SHOWN], max(0, len(needs) - NEEDS_SHOWN)


# ---- projects: the board's own cards, by the card's `project` --------------------------------


def _projects(read: reading.Reading) -> list[dict]:
    """Per project with any card, in the laptop's order (`board_cards.projects`' rule): the
    board's own column counts, how many questions wait on him and how many answers wait to be
    picked up (so a project whose cards all wait is never drawn as having nothing open), and
    the questions themselves, longest wait first."""
    cards = reading.cards_now(read)
    asks = reading.open_asks(cards)
    out = []
    for pid, name in board_cards.PROJECTS.items():
        mine = [c for c in cards if c.get("project", "other") == pid]
        if not mine:
            continue
        waiting = sorted(
            (c for c in asks if c.get("project", "other") == pid), key=lambda c: -c["age_min"]
        )
        shown, more = _shown(
            [{"kind": "question", "title": c["title"], "age_min": c["age_min"]} for c in waiting]
        )
        counted = {col: sum(1 for c in mine if c["col"] == col) for col in board_cards.COLS}
        out.append(
            {
                "id": pid,
                "name": name,
                "working": counted["working"],
                "testing": counted["testing"],
                "queued": counted["queued"],
                "done": counted["done"],
                # All of them: `needs` shows the first NEEDS_SHOWN.
                "waiting": len(waiting),
                "answered": len(board_cards.answered_waiting(mine)),
                "needs": shown,
                "more": more,
            }
        )
    return out


# ---- places: his own Claude machines ----------------------------------------------------------


def _place(name: str, state: str, sessions: int, tasks: int, needs: list[dict]) -> dict:
    shown, more = _shown(needs)
    return {
        "name": name,
        "state": state,
        "sessions": sessions,
        "tasks": tasks,
        "needs": shown,
        "more": more,
    }


def _approval(task, now, kind: str = "approval") -> dict:
    return {
        "kind": kind,
        "title": f"Claude task {task.id}",
        "age_min": _minutes(now, task.created_at),
    }


def _unplaced(request) -> list:
    """His Claude tasks waiting for him to pick a machine (`needs_machine`: nothing runs until he
    does), oldest first, among his newest `queue.SHOWN_TASKS`: the tasks the phone's Lab screen
    reads, so the card and the screen name the same ones (LAB-517 T2 review 2)."""
    from claude_session.fences import own_tasks
    from claude_session.models import NEEDS_MACHINE

    tasks = own_tasks(request)
    newest = tasks.order_by("-created_at", "-id").values_list("id", flat=True)[: queue.SHOWN_TASKS]
    waiting = tasks.filter(id__in=list(newest), status=NEEDS_MACHINE)
    return list(waiting.order_by("created_at", "id"))


def _places(request, now, approvals: list, unplaced: list) -> list[dict]:
    """The machines his own worker bound (`fences.own_machines`), full scope first, then by name.
    Sessions and running tasks follow the status screen's rules (`claude_session.views`): a
    session seen within the day and not ended, a running task the read-time state machine has
    not already failed (`state.failure_reason`). `approvals`: `queue.approval_tasks`, oldest
    first. `unplaced`: the tasks waiting for him to pick a machine (`_unplaced`); they have none,
    so they wait under "No machine" beside the approvals there."""
    from claude_session.fences import own_machines, own_sessions, own_tasks
    from claude_session.models import IN_FLIGHT, SCOPE_FULL, SESSION_WAITING
    from claude_session.state import failure_reason, machine_state
    from claude_session.views import SESSION_ENDED

    machines = sorted(own_machines(request), key=lambda m: (m.scope != SCOPE_FULL, m.name.lower()))
    sessions = list(
        own_sessions(request)
        .filter(last_seen_at__gte=now - SESSIONS_WITHIN)
        .exclude(state=SESSION_ENDED)
        .order_by("waiting_since", "id")
    )
    running = [
        t
        for t in own_tasks(request).filter(status__in=IN_FLIGHT, machine__isnull=False)
        .select_related("machine")
        if failure_reason(t, now) is None
    ]
    out = []
    for m in machines:
        here = [s for s in sessions if s.machine_id == m.id]
        needs = [
            {
                "kind": "session",
                "title": s.name or s.project or "A Claude session",
                "age_min": _minutes(now, s.waiting_since or s.last_seen_at),
            }
            for s in here
            if s.state == SESSION_WAITING
        ]
        needs += [_approval(t, now) for t in approvals if t.machine_id == m.id]
        tasks = sum(1 for t in running if t.machine_id == m.id)
        out.append(_place(m.name, machine_state(m, now), len(here), tasks, needs))
    mine = {m.id for m in machines}
    # An approval with no machine of his (unaddressed, or the machine is not his) never names one.
    stray = [_approval(t, now) for t in approvals if t.machine_id not in mine]
    stray += [_approval(t, now, PICK_MACHINE) for t in unplaced]
    if stray:
        out.append(_place(NO_MACHINE, NO_MACHINE_STATE, 0, 0, stray))
    return out


# ---- GitHub: counts only ----------------------------------------------------------------------


def _cached(key: str, ttl: int, load):
    """`conditions.sources._cached`'s pattern, copied on purpose rather than shared: a load that
    raises caches nothing, so a failure is asked again on the next read."""
    hit = cache.get(key)
    if hit is not None:
        return hit
    value = load()
    cache.set(key, value, ttl)
    return value


def _repo(repo: str, cfg, zone) -> dict:
    from engine_mcp import cards
    from engine_mcp import github_status as gh

    def load():
        # Only a cache miss asks GitHub; with the budget spent it is not asked at all.
        left = deadline.remaining()
        if left is not None and left <= 0:
            raise gh.GitHubFailed(TOO_SLOW)
        return {**gh.counts(repo, cfg), "read_at": timezone.now().isoformat()}

    try:
        got = _cached(f"lab:github:{repo}", GITHUB_TTL, load)
    except gh.GitHubFailed as exc:
        return {
            "repo": repo,
            "read": False,
            "note": f"Nothing was read from GitHub for {repo}. {exc.message}",
        }
    return {
        "repo": repo,
        "read": True,
        "builds": got["builds"],
        "pull_requests": got["pull_requests"],
        "issues": got["issues"],
        "capped": got["capped"],
        # When GitHub was actually read, which is earlier than `at` while the cache holds.
        "read_at": cards.local_at(got["read_at"], zone),
    }


def _github(zone) -> dict:
    """Inside `GITHUB_BUDGET_S`, or the time the caller's deadline has left when that is less:
    `github_status._get` caps each request by it (`deadline.cap`), and a repo reached with none
    left is not asked (`TOO_SLOW`). `deadline.within` alone would replace a shorter deadline."""
    from engine_mcp import github_status as gh

    cfg = gh.config()
    if cfg is None:
        return {"state": "not_configured", "note": NOT_SET, "repos": [], "more": 0}
    left = deadline.remaining()
    budget = GITHUB_BUDGET_S if left is None else max(0.0, min(GITHUB_BUDGET_S, left))
    with deadline.within(budget):
        repos = [_repo(r, cfg, zone) for r in cfg.repos[:REPOS_SHOWN]]
    return {"state": "ok", "repos": repos, "more": max(0, len(cfg.repos) - REPOS_SHOWN)}


def _approvals_line(n: int) -> str | None:
    """His Claude tasks waiting for his yes, as a count (each one is on the card under its
    machine): said, and handed to the model, since `reading.brief` counts sessions, not these."""
    if n == 0:
        return None
    return "1 Claude task waits for your yes." if n == 1 else f"{n} Claude tasks wait for your yes."


def _unplaced_line(n: int) -> str | None:
    """His Claude tasks waiting for him to pick a machine: nothing runs until he does, and
    `reading.brief` does not count them, so without this the voice says "0 waiting on you"."""
    if n == 0:
        return None
    if n == 1:
        return "1 Claude task waits for you to pick a machine."
    return f"{n} Claude tasks wait for you to pick a machine."


def _name(repo: str) -> str:
    return repo.split("/", 1)[-1]


def _counted(n: int, one: str, many: str) -> str:
    if n == 0:
        return f"no {many} open"
    return f"1 {one} open" if n == 1 else f"{n} {many} open"


def _spoken_repo(r: dict) -> str:
    name = _name(r["repo"])
    if not r["read"]:
        return f"{name} could not be read"
    if r["capped"]:
        prs = "100 or more pull requests open"
        issues = "issues not counted"
    else:
        prs = _counted(r["pull_requests"], "pull request", "pull requests")
        issues = _counted(r["issues"], "issue", "issues")
    return f"{name}: {BUILD_WORDS.get(r['builds'], BUILD_WORDS['unknown'])}, {prs} and {issues}"


def _spoken_github(github: dict) -> str | None:
    """One sentence for the voice; None when GitHub is not set up (the card says so instead)."""
    if github["state"] != "ok":
        return None
    repos = github["repos"]
    if not any(r["read"] for r in repos):
        return ALL_FAILED
    line = "On GitHub, " + "; ".join(_spoken_repo(r) for r in repos[:SPOKEN_REPOS]) + "."
    rest = len(repos) + github["more"] - SPOKEN_REPOS
    if rest > 0:
        line += f" And {rest} more {'repo' if rest == 1 else 'repos'}."
    return line


def _model_github(github: dict) -> str:
    """What the model may read about GitHub: the repo's short name (configuration, never GitHub
    text), the build state word and the counts."""
    if github["state"] != "ok":
        return "GitHub is not set up."
    if not any(r["read"] for r in github["repos"]):
        return "GitHub could not be read."
    parts = []
    for r in github["repos"]:
        name = _name(r["repo"])
        if not r["read"]:
            parts.append(f"{name} could not be read")
        elif r["capped"]:
            parts.append(
                f"{name} builds {r['builds']}, 100 or more open pull requests, issues not counted"
            )
        else:
            parts.append(
                f"{name} builds {r['builds']}, {r['pull_requests']} open pull requests, "
                f"{r['issues']} open issues"
            )
    return "GitHub, counts only: " + "; ".join(parts) + "."


# ---- the one builder --------------------------------------------------------------------------


def build(request, now=None) -> dict:
    """{"lab": parts (the card's body), "spoken": [str], "for_model": str}."""
    from engine_mcp import cards
    from engine_mcp.tools import _household_zone

    now = now or timezone.now()
    zone = _household_zone(request)
    read = reading.read(request, now)
    sent = read.row is not None and read.row.received_at is not None
    approvals = list(queue.approval_tasks(request, now).order_by("created_at", "id"))
    unplaced = _unplaced(request)
    parts = {
        "at": cards.local_at(now, zone),
        "board": "ok" if sent else "never_sent",
        "freshness": reading.freshness_line(request, read),
        "projects": _projects(read),
        "places": _places(request, now, approvals, unplaced),
    }
    brief = reading.brief(request, read)
    # Every database read is above this line: GitHub last, on its own budget (module docstring).
    github = parts["github"] = _github(zone)
    asked = _approvals_line(len(approvals))
    pick = _unplaced_line(len(unplaced))
    said = _spoken_github(github)
    spoken = (brief.lines + [line for line in (asked, pick, said) if line])[:SPOKEN_MAX]
    for_model = [brief.for_model, asked, pick, _model_github(github)]
    return {
        "lab": parts,
        "spoken": spoken,
        "for_model": " ".join(part for part in for_model if part),
    }
