"""The dark switch (engine-brain ticket 02). The turn endpoint answers only when
`LEGION_AGENTS_TURN=on` is in the engine's environment; unset (the default, and every deploy that
does not name it) it refuses a member with 404 right after authentication, so nothing reaches
the model. A recruiter is
refused whatever the switch says (`household.recruiter_routes`, and the route in `turn.py`).

It is on in production from sprint 3b T0 (2026-12-02): `deploy/cloudrun/_common.py` passes the name
through and `deploy/ship_checks.py` `SWITCHED_ON` carries `on` on every ship (it used to be a dark
switch there; before that it was deliberately not passed at all, so no deploy could turn it on).
Rollback: `LEGION_AGENTS_BRAIN_FORCE=phone` (limbs.py) is NOT a rollback a ship can carry today: it
is not in `OPTIONAL_PLAIN_ENV_VARS`, so no ship passes it and a hand-set value makes the next ship
stop (it would drop a live env name). The rollback is traffic back to the previous revision, or this
name moved from `SWITCHED_ON` back to `SWITCHES` (the ship's rollback text spells out the order).
"On" opens the engine's door and nothing more: whose turns it answers is the member's own choice
(`agents/legion/limbs.py`, `MemberBrain`; the phone answers until he turns it on).
"""

from __future__ import annotations

import os

TURN_ENV = "LEGION_AGENTS_TURN"


def turn_enabled() -> bool:
    return os.environ.get(TURN_ENV, "").strip().lower() == "on"


# The speech-to-text hedge on the agents door (`agents/voice/hedge.py`): a second identical request
# beside a slow first. Off unless `on`: it can pay for one utterance's audio twice.
STT_HEDGE_ENV = "LEGION_AGENTS_STT_HEDGE"


def stt_hedge_enabled() -> bool:
    return os.environ.get(STT_HEDGE_ENV, "").strip().lower() == "on"


# Streaming speech-to-text on the agents door (`agents/voice/streaming.py`): one long request per
# utterance, its audio streamed in while he speaks. On top of LEGION_AGENTS_TURN. Three values:
# - `on`: the door takes spoken turns;
# - `probe`: the door answers only the diagnostic (`probe: true` in the metadata: frame arrival
#   times, no session, no model, no cost) and refuses every real turn as switched off (404), so a
#   deployed engine's upload path can be measured while the phone's turns stay on the batch path;
# - anything else, unset included: `off`, the route answers 404 before reading the body.
STREAM_STT_ENV = "LEGION_AGENTS_STREAM_STT"
STREAM_STT_MODES = ("off", "probe", "on")


def stream_stt_mode() -> str:
    value = os.environ.get(STREAM_STT_ENV, "").strip().lower()
    return value if value in STREAM_STT_MODES else "off"


def stream_stt_enabled() -> bool:
    return stream_stt_mode() == "on"


# The late-answer path (`agents/legion/late.py`, design 2026-11-20): background tasks and the lines
# Alfred owes at the next turn. Off unless `on`: with it off no door reads or writes a late-answer
# row and `manage.py late_tasks` does nothing. Not in `deploy/cloudrun/flags.yaml` or `_common.py`
# yet (`LEGION_AGENTS_TURN` was the same until sprint 3b T0): switching it on is a reviewed deploy
# change.
LATE_ANSWERS_ENV = "LEGION_LATE_ANSWERS"


def late_answers_enabled() -> bool:
    return os.environ.get(LATE_ANSWERS_ENV, "").strip().lower() == "on"


# Draft-start on the streamed door (`agents/legion/preempt.py`): the model's first round asked on
# the running guess of his words before he finishes, used only when the final words match. Off
# unless `on`, and only where the streamed door itself is on.
PREEMPT_ENV = "LEGION_AGENTS_PREEMPT"


def preempt_enabled() -> bool:
    return os.environ.get(PREEMPT_ENV, "").strip().lower() == "on"


# Mail on the engine (ADR 0099, sprint 3b T4): Alfred reads, drafts and sends the member's Gmail.
# Off unless `on`: with it off the mail tools refuse in words (`mail/fences.py`), the router never
# picks the mail specialist (`router.py`), the OAuth routes answer 404 (`mail/views.py`) and the
# phone's attach says `mail: phone` so its own mail path answers. On from milestone M2
# (2026-12-03): `deploy/ship_checks.py` `SWITCHED_ON` and `deploy/cloudrun/flags.yaml` both carry
# `on`. It was dark in flags.yaml until Kevin had made the Google client (README "Mail").
MAIL_ENV = "LEGION_MAIL"


def mail_enabled() -> bool:
    return os.environ.get(MAIL_ENV, "").strip().lower() == "on"


# Wide router reads (ADR 0097 amended 2026-12-03, Kevin: "skip the second round more often"):
# more reads the router runs before the model's first round, a day read for a plain follow-up,
# and the reads whose answer code speaks with no model round at all (`router_reads.WIDE_READS`,
# `read_words.py`). Off unless `on`: with it off the router picks exactly the reads it did before.
WIDE_READS_ENV = "LEGION_AGENTS_WIDE_READS"


def wide_reads_enabled() -> bool:
    return os.environ.get(WIDE_READS_ENV, "").strip().lower() == "on"


# The explicit Gemini context cache on the agents voice door (`assistant/prompt_cache.py`,
# `agents/views.py` `_voice_model`): the system prompt and tool declarations are sent once to a
# cache and each round names it, instead of re-sending about twelve thousand tokens per round. Off
# unless `on`: with it off the door builds the bare `GeminiClient` as before, request for request.
# A cloud ship carries `on` from `deploy/ship_checks.py` `SWITCHED_ON` (2026-12-04); the rollback is
# `--remove-env-vars` on the service and the job, then the name back to `SWITCHES`.
PROMPT_CACHE_ENV = "LEGION_AGENTS_PROMPT_CACHE"


def prompt_cache_enabled() -> bool:
    return os.environ.get(PROMPT_CACHE_ENV, "").strip().lower() == "on"


# A keep-alive transport to Gemini on the agents voice door (`agents/runtime/model.py`,
# `KeepAliveTransport`): one HTTPS connection per thread, reused across rounds, instead of a new
# TCP and TLS handshake per round. Off unless `on`: with it off the door uses `urlopen` as before.
# A cloud ship carries `on` from `deploy/ship_checks.py` `SWITCHED_ON` (2026-12-04); the rollback is
# `--remove-env-vars` on the service and the job, then the name back to `SWITCHES`.
KEEPALIVE_ENV = "LEGION_AGENTS_KEEPALIVE"


def keepalive_enabled() -> bool:
    return os.environ.get(KEEPALIVE_ENV, "").strip().lower() == "on"
