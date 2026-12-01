"""The brief's "Engine" section: shown only when the engine is near a free-tier cap (#505).

The Supabase free tier gives no warning before it stops serving, so the operator's own brief says,
in words, when the month's egress or the database size has passed 70 or 90 percent. Nothing is
added below that line, so a normal day's brief is unchanged.

Only the household that RUNS the engine sees it (`resolve_default_household`, the same rule the
backup uses): the cap belongs to the operator's Supabase project, and another family on the
engine has no way to act on it. The figures are estimates (`ingest/egress.py` says how).
"""

from __future__ import annotations

import datetime as dt

from brief.compose import line, section
from ingest import egress

KEY = "engine"
TITLE = "Engine"


def engine_section(member, today: dt.date) -> dict | None:
    if not egress.enabled():
        return None
    from household.tenancy import resolve_default_household

    try:
        report = egress.build_report(today)
    except Exception:  # noqa: BLE001 - a missing meter must never cost a member their brief
        return None
    lines = egress.warning_lines(report)
    if not lines:
        return None
    operator = resolve_default_household()
    household = member.household
    if operator is None or household is None or operator.pk != household.pk:
        return None
    return section(KEY, TITLE, "ok", [line(text) for text in lines])
