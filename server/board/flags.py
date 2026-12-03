"""The dark switch for the factory board snapshot. Every route in `board.urls` answers only when
`LEGION_BOARD=on` is in the engine's environment; unset (the default) each one is a 404 before
authentication, so nothing is read, written or queried, and the board's tools (`board_status`,
`add_backlog_idea`) are left out of every tool list (`engine_mcp.tools.dark_tools`).

Passed through by `deploy/cloudrun/_common.py` (`OPTIONAL_PLAIN_ENV_VARS`). On from milestone M2
(2026-12-03): the GitHub ship workflow carries `on` from `deploy/ship_checks.py` `SWITCHED_ON`, and
`deploy/cloudrun/flags.yaml` says `"on"` for the laptop `deploy/ship.py`. Until then it was pinned
unset in flags.yaml and listed among the ship's switches that must stay absent (backlog intake 1122:
Kevin's ruling, 2026-11-22, was to switch it on once the laptop's push works). On, it also opens
backlog intake (`add_backlog_idea`, `/api/board/ideas`) and its one scoring model call per idea.
"""

from __future__ import annotations

import os

BOARD_ENV = "LEGION_BOARD"


def board_enabled() -> bool:
    return os.environ.get(BOARD_ENV, "").strip().lower() == "on"


# Control room C3 (2026-11-22): the action records (`board.actions`) have their OWN dark switch,
# because `LEGION_BOARD` goes on for C2 first. Both must be on for any `/api/board/actions` route;
# off, each is a 404 before authentication. Pinned unset in `deploy/cloudrun/flags.yaml`; it stays
# off until Kevin has seen the settings rule for the deploy path (C3's open question 1).
ACTIONS_ENV = "LEGION_BOARD_ACTIONS"


def actions_enabled() -> bool:
    return board_enabled() and os.environ.get(ACTIONS_ENV, "").strip().lower() == "on"
