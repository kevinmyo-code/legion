"""One source for the test counts the README, the working-with-agents doc and the recruiter page
state (QA sweep 2026-12-01, #531: the README said 5,379, the page 8,600+, CI ran 9,151).

`tools/test_counts.json` holds the numbers read from a CI run's JUnit XML; `tools/test_counts.py`
rewrites the rows that state them and fails `--check` on drift. The agreement tests skip where the
repo root is not present (the engine image carries server/ only).
"""

from __future__ import annotations

import importlib.util
import json
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "tools" / "test_counts.py"
pytestmark = pytest.mark.skipif(not SCRIPT.is_file(), reason="the repo's tools/ is not here")

COUNTS = {
    "android": {"tests": 9151, "failures": 0, "skipped": 58, "date": "2026-11-29", "run": 111},
    "server": {"tests": 6511, "failures": 0, "skipped": 86, "date": "2026-11-30", "run": 222},
}


@pytest.fixture(scope="module")
def tc():
    spec = importlib.util.spec_from_file_location("test_counts_under_test", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    sys.modules["test_counts_under_test"] = module
    spec.loader.exec_module(module)
    return module


def _tree(tmp_path, readme_android="5,379 tests, 0 failures (2026-10-27)"):
    (tmp_path / "docs").mkdir()
    (tmp_path / "tools").mkdir()
    (tmp_path / "tools" / "test_counts.json").write_text(json.dumps(COUNTS), encoding="utf-8")
    (tmp_path / "README.md").write_text(
        "## Status\n\n| Area | Status |\n|---|---|\n"
        f"| Android unit tests | {readme_android} |\n"
        "| Server tests | 718 passed, 42 skipped, against real Postgres (2026-09-16) |\n"
        "| Known gaps | none |\n",
        encoding="utf-8",
    )
    (tmp_path / "docs" / "working-with-agents.md").write_text(
        "| Android unit tests | 5,379, 0 failures | README status table, 2026-10-27 |\n"
        "| Server tests | 718 passed | README status table |\n",
        encoding="utf-8",
    )
    return tmp_path


def test_figures_are_written_with_thousands_separators_and_a_floor_for_the_page(tc):
    assert tc.fmt(9151) == "9,151"
    assert tc.page_figure(9151) == "9,100+"
    assert tc.page_figure(6511) == "6,500+"
    assert tc.page_figure(980) == "900+"


def test_drift_is_named_and_a_write_fixes_every_row(tc, tmp_path):
    root = _tree(tmp_path)
    drift = tc.sync(root, write=False)
    assert len(drift) == 4 and all("README.md" in d or "working-with-agents" in d for d in drift)
    assert tc.sync(root, write=True)
    assert tc.sync(root, write=False) == []
    readme = (root / "README.md").read_text(encoding="utf-8")
    assert (
        "| Android unit tests | 9,151 tests, 0 failures, 58 skipped (2026-11-29, CI run 111) |"
        in readme
    )
    assert "| Server tests | 6,425 passed, 86 skipped, 0 failures, against real Postgres" in readme
    assert "| Known gaps | none |" in readme  # a row it does not own is untouched
    guide = (root / "docs" / "working-with-agents.md").read_text(encoding="utf-8")
    assert "| Android unit tests | 9,151, 0 failures |" in guide


def test_a_missing_row_is_drift_not_silence(tc, tmp_path):
    root = _tree(tmp_path)
    (root / "README.md").write_text("| Area | Status |\n", encoding="utf-8")
    assert any("no 'Android unit tests' row" in d for d in tc.sync(root, write=False))


def test_the_repo_states_the_counts_its_source_holds(tc):
    """The guard: a README or doc edited by hand, or a new run recorded without rewriting them,
    fails here. Fix with `python tools/test_counts.py`."""
    assert tc.sync(ROOT, write=False) == []


def test_the_source_is_read_from_a_run_not_a_guess():
    recorded = json.loads((ROOT / "tools" / "test_counts.json").read_text(encoding="utf-8"))
    for kind in ("android", "server"):
        entry = recorded[kind]
        assert entry["tests"] > 0 and entry["failures"] == 0
        assert entry["run"] and entry["sha"] and entry["date"]
