"""gates.yml's phone voice eval keeps why a case failed its first try; the verdict does not move.

The two gates.yml steps (the eval with its fail_twice retry, and the scorecard-then-scrub) run here
as written in the workflow, in bash, against a fake voice_eval.py: no Gradle, no key, no network.
Each scenario asserts the step's exit code and the uploaded scorecard's statuses (the verdict) and
that the first try's reason lands in the log and in voice-first-try.json. Run from the repo root:

    python -m pytest tools/tests/test_gate_first_try.py -p no:cacheprovider
"""

from __future__ import annotations

import importlib.util
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

import pytest
import yaml

REPO = Path(__file__).resolve().parents[2]
GATES_YML = REPO / ".github" / "workflows" / "gates.yml"
SCRIPTS = REPO / ".github" / "scripts"

_spec = importlib.util.spec_from_file_location(
    "gate_first_try_under_test", SCRIPTS / "gate_first_try.py"
)
gft = importlib.util.module_from_spec(_spec)
sys.modules["gate_first_try_under_test"] = gft
_spec.loader.exec_module(gft)

BASH = shutil.which("bash")
KEY = "AIza" + "x" * 35  # shaped like a Google key; not one

FAKE_EVAL = r'''
import json, os, sys
fake = os.environ["FAKE_DIR"]
args = sys.argv[1:]
only = args[args.index("--only") + 1]
if "--json" in args:
    card = json.load(open(os.path.join(fake, "first.json"), encoding="utf-8"))
    json.dump(card, open(args[args.index("--json") + 1], "w", encoding="utf-8"))
    print("VOICE EVAL (laptop, fake data)  model=fake  pass ...")
    sys.exit(int(open(os.path.join(fake, "first_rc")).read()))
print("RETRY CONSOLE " + only)
sys.exit(int(open(os.path.join(fake, "retry_" + only + "_rc")).read()))
'''


def row(cid: str, ok: bool, **kw) -> dict:
    r = {
        "id": cid,
        "pass": ok,
        "proves_nothing": False,
        "inconclusive": None,
        "known_limit": None,
        "tools": "-",
        "ms": "1200",
        "failures": [],
        "answer": "",
        "notes": [],
        "timings": {},
    }
    r.update(kw)
    return r


def steps() -> dict[str, str]:
    wf = yaml.safe_load(GATES_YML.read_text(encoding="utf-8"))
    out = {s["name"]: s["run"] for s in wf["jobs"]["phone"]["steps"] if "run" in s}
    return {
        "eval": out["Phone voice eval (laptop harness, invented data)"],
        "scrub": next(v for k, v in out.items() if k.startswith("Scorecard only, then scrub")),
    }


def run_gate(
    tmp: Path,
    ids: list[str],
    first: list[dict],
    first_rc: int,
    retry_rc: dict[str, int],
    writer: str | None = None,
) -> dict:
    """Both steps in a fake checkout: exit codes, the eval step's output, the artifact files."""
    work, fake, temp, shim = tmp / "work", tmp / "fake", tmp / "runner", tmp / "bin"
    for d in (
        work / "tools" / "voice_eval",
        work / "trusted" / ".github" / "scripts",
        fake,
        temp,
        shim,
    ):
        d.mkdir(parents=True)
    (work / "tools" / "voice_eval.py").write_text(FAKE_EVAL, encoding="utf-8")
    (work / "tools" / "voice_eval" / "gate_cases.txt").write_text(
        "# gate\n" + "\n".join(ids) + "\n", encoding="utf-8"
    )
    trusted = work / "trusted" / ".github" / "scripts"
    shutil.copy(SCRIPTS / "scrub_gate_out.sh", trusted)
    if writer is None:
        shutil.copy(SCRIPTS / "gate_first_try.py", trusted)
    else:
        (trusted / "gate_first_try.py").write_text(writer, encoding="utf-8")
    (fake / "first.json").write_text(json.dumps({"cases": first}), encoding="utf-8")
    (fake / "first_rc").write_text(str(first_rc))
    for c, rc in retry_rc.items():
        (fake / f"retry_{c}_rc").write_text(str(rc))
    for name in ("python", "python3"):
        p = shim / name
        p.write_text(
            f'#!/usr/bin/env bash\nexec "{Path(sys.executable).as_posix()}" "$@"\n',
            encoding="utf-8",
        )
        p.chmod(0o755)
    env = dict(
        os.environ,
        CASES="default",
        RUNNER_TEMP=temp.as_posix(),
        FAKE_DIR=fake.as_posix(),
        PATH=str(shim) + os.pathsep + os.environ["PATH"],
    )
    out = {}
    for name, script in steps().items():
        f = tmp / f"{name}.sh"
        f.write_text(script, encoding="utf-8", newline="\n")
        # GitHub runs a `run:` block as `bash -e {0}`.
        p = subprocess.run(
            [BASH, "-e", f.as_posix()],
            cwd=work,
            env=env,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        out[name] = (p.returncode, p.stdout + p.stderr)
    gate_out = work / "gate-out"
    card = (
        json.loads((gate_out / "voice-scorecard.json").read_text(encoding="utf-8"))
        if (gate_out / "voice-scorecard.json").exists()
        else None
    )
    reasons = (
        json.loads((gate_out / "voice-first-try.json").read_text(encoding="utf-8"))
        if (gate_out / "voice-first-try.json").exists()
        else None
    )
    return {
        "eval_rc": out["eval"][0],
        "log": out["eval"][1],
        "scrub_rc": out["scrub"][0],
        "scrub_log": out["scrub"][1],
        "statuses": {r["id"]: r["status"] for r in card["cases"]} if card else None,
        "all_passed": card["all_passed"] if card else None,
        "reasons": reasons,
    }


LONG = "word " * 34
TOO_LONG = row(
    "b",
    False,
    failures=["answer has 34 words, over 30"],
    answer=LONG.strip(),
    tools="day/read_calendar",
    ms="2100",
    timings={"open_cache_ms": 300},
    notes=["reply interrupted (barge)"],
    heard=["what's on tomorrow", "Five."],
    missed=["", "too_short"],
    voiced_ms=[900, 400],
)

needs_bash = pytest.mark.skipif(BASH is None, reason="no bash on PATH")


@needs_bash
def test_every_case_passes_first_time_no_retry_no_reason(tmp_path):
    g = run_gate(tmp_path, ["a", "b"], [row("a", True), row("b", True)], 0, {})
    assert g["eval_rc"] == 0 and "voice eval passed: every case, first run" in g["log"]
    assert "first try of" not in g["log"]
    assert g["scrub_rc"] == 0, g["scrub_log"]
    assert g["statuses"] == {"a": "pass", "b": "pass"} and g["all_passed"] is True
    assert g["reasons"] == {"first_try_failed": []}


@needs_bash
def test_retried_pass_keeps_the_first_try_reason(tmp_path):
    g = run_gate(tmp_path, ["a", "b"], [row("a", True), TOO_LONG], 1, {"b": 0})
    assert g["eval_rc"] == 0, g["log"]
    log = g["log"]
    assert "voice eval passed under fail_twice (retried: b)" in log
    # The reason sits right before its retry note, in the step's own log.
    assert log.index("first try of b failed:") < log.index("retry b: passed")
    assert "  x answer has 34 words, over 30" in log
    assert "said: word word" in log and "tools: day/read_calendar  turn ms: 2100" in log
    assert "open: open_cache_ms=300" in log and "~ reply interrupted (barge)" in log
    assert (
        "heard 1: what's on tomorrow" in log
        and "heard 2: Five.  (dropped as a miss: too_short)" in log
    )
    assert "voiced ms: 900/400" in log
    assert "RETRY CONSOLE" not in log  # the retry's raw console stays on the runner
    assert g["scrub_rc"] == 0, g["scrub_log"]
    assert g["statuses"] == {"a": "pass", "b": "pass_on_retry"} and g["all_passed"] is True
    (b,) = g["reasons"]["first_try_failed"]
    assert b["id"] == "b" and b["retry"] == "passed" and b["ran"] is True
    assert b["failures"] == ["answer has 34 words, over 30"]
    assert (
        b["said"] == LONG.strip()
        and b["turn_ms"] == "2100"
        and b["timings"] == {"open_cache_ms": 300}
    )
    assert b["heard"] == ["what's on tomorrow", "Five."] and b["missed"] == ["", "too_short"]
    assert b["voiced_ms"] == [900, 400]


@needs_bash
def test_failed_twice_still_fails_and_keeps_the_reason(tmp_path):
    g = run_gate(tmp_path, ["a", "b"], [row("a", True), TOO_LONG], 1, {"b": 1})
    assert g["eval_rc"] == 1
    assert "retry b: failed again" in g["log"] and "::error::failed twice: b" in g["log"]
    assert "x answer has 34 words, over 30" in g["log"]
    assert g["scrub_rc"] == 0, g["scrub_log"]
    assert g["statuses"] == {"a": "pass", "b": "fail"} and g["all_passed"] is False
    assert [(r["id"], r["retry"]) for r in g["reasons"]["first_try_failed"]] == [
        ("b", "failed again")
    ]


@needs_bash
def test_a_case_with_no_first_row_and_a_known_limit(tmp_path):
    first = [
        row("a", False, known_limit="lone_write: car/add", failures=[]),
        row("c", False, proves_nothing=True),
    ]
    g = run_gate(tmp_path, ["a", "b", "c"], first, 1, {"b": 0})
    assert g["eval_rc"] == 0 and "retried: b)" in g["log"]
    assert "first try of b: no row in the first run's scorecard" in g["log"]
    assert g["statuses"] == {"a": "known_limit", "b": "pass_on_retry", "c": "proves_nothing"}
    assert [(r["id"], r["ran"], r["retry"]) for r in g["reasons"]["first_try_failed"]] == [
        ("b", False, "passed")
    ]


@needs_bash
def test_key_like_text_in_a_reply_is_replaced_and_the_scrub_still_passes(tmp_path):
    leaky = row(
        "b",
        False,
        failures=[f"answer has /x/: Authorization: Bearer {KEY}"],
        answer=f"here\x08earer {KEY} token=" + "y" * 20,
    )
    g = run_gate(tmp_path, ["b"], [leaky], 1, {"b": 0})
    assert g["eval_rc"] == 0
    assert KEY not in g["log"] and "[redacted]" in g["log"]
    assert g["scrub_rc"] == 0, g["scrub_log"]
    text = json.dumps(g["reasons"])
    assert KEY not in text and "y" * 20 not in text and "[redacted]" in text


@needs_bash
def test_a_broken_writer_changes_no_verdict(tmp_path):
    broken = "import sys\nsys.exit('boom')\n"
    for rc, want_rc, want in ((0, 0, "pass"), (1, 1, "fail")):
        d = tmp_path / str(rc)
        g = run_gate(d, ["b"], [TOO_LONG], 1, {"b": rc}, writer=broken)
        assert g["eval_rc"] == want_rc
        assert g["scrub_rc"] == 0, g["scrub_log"]
        assert g["statuses"] == {"b": "pass_on_retry" if want == "pass" else "fail"}
        assert g["reasons"] is None and "no first-try reasons written" in g["scrub_log"]


@needs_bash
def test_a_writer_that_leaks_loses_only_its_own_file(tmp_path):
    leaky = (
        "import json, sys\n"
        "if sys.argv[1] == 'json':\n"
        f"    open(sys.argv[3], 'w').write(json.dumps({{'x': '{KEY}'}}))\n"
    )
    g = run_gate(tmp_path, ["b"], [TOO_LONG], 1, {"b": 0}, writer=leaky)
    assert g["eval_rc"] == 0
    assert g["scrub_rc"] == 0, g["scrub_log"]
    assert g["statuses"] == {"b": "pass_on_retry"} and g["reasons"] is None
    assert "first-try reasons matched the scrub: not uploaded" in g["scrub_log"]


def test_clean_bounds_and_flattens():
    assert gft.clean("a\nb\t\x1bc", 50) == "a b c"
    assert gft.clean("x" * 500, 20) == "x" * 14 + " [cut]"
    # 13 characters after token= is under the pattern's 16; a cut mark of dots would make it 16.
    cut = gft.clean("token=abcdefghijklm" + " z" * 10, 25)
    assert cut == "token=abcdefghijklm [cut]" and gft.KEY_LIKE.search(cut) is None
    for leak in (
        KEY,
        "Bearer abcdefghijkl",
        "Authorization: x",
        "x-goog-api-key",
        "api_key=" + "k" * 16,
        "secret: 'abcdefghijklmnopq'",
        "-----BEGIN RSA PRIVATE KEY",
    ):
        assert "[redacted]" in gft.clean(f"before {leak} after", 400), leak


def test_the_retry_set_matches_the_gates_own_predicate():
    rows = [
        row("a", True),
        row("b", False),
        row("c", False, known_limit="x"),
        row("d", False, proves_nothing=True),
    ]
    assert gft.failed_first(rows, ["a", "b", "c", "d", "e"]) == ["b", "e"]
