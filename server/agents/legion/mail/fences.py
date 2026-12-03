"""Who may use the mail tools at all (ADR 0099 rule 4 and 6), checked in code before the guards.

A mail call is refused, in words, unless EVERY one of these holds:
- `LEGION_MAIL` is on (`flags.mail_enabled`);
- the turn is answered by the `mail` specialist (`router.py` picks it) and by no other spec: never
  the late-answer runner's `background`, never the generalist, never a scheduled agent;
- the caller is the person's own phone: a device token with the `write` scope (not `read`, and not
  the Claude worker's `claude_worker` scope: ADR 0099 rule 6) that is an attached phone limb, on a
  conversation whose client is `phone`. So never `/mcp` (no turn there), never the web, never a
  head unit's credential, never a browser session;
- the person is not a recruiter (ADR 0068).

The eval runner's turns (client `eval`, no token) pass the caller checks only while the real
transport is forbidden (`transport.forbidden`): they can only ever reach a fake.
"""

from __future__ import annotations

from agents.legion import flags, redact, relay
from agents.legion.mail import transport
from household.models import DeviceToken, is_recruiter

OFF = "Nothing was done: mail is switched off on this engine, so {name} did not run."
NOT_MAIL_AGENT = (
    "Nothing was done: {name} is only available to the mail assistant, so it did not run."
)
NOT_HERE = (
    "Nothing was done: mail is only available from the person's own phone, so {name} did not "
    "run. Say so; do not offer another way."
)
RECRUITER = "Nothing was done: mail is not available on a demo visit, so {name} did not run."


def refusal(state, spec, request, name: str) -> str | None:
    if not flags.mail_enabled():
        return OFF.format(name=name)
    user = getattr(request, "user", None)
    if is_recruiter(user):
        return RECRUITER.format(name=name)
    if spec.name != redact.MAIL_SPEC:
        return NOT_MAIL_AGENT.format(name=name)
    if state.client == "eval":
        # No token on an eval turn: allowed only while nothing real can be reached.
        return None if transport.forbidden() else NOT_HERE.format(name=name)
    if state.client != "phone":
        return NOT_HERE.format(name=name)
    auth = getattr(request, "auth", None)
    if not (isinstance(auth, DeviceToken) and auth.scope == DeviceToken.SCOPE_WRITE):
        return NOT_HERE.format(name=name)
    limb = relay.limb_of(request)
    if limb is None or limb.kind != "phone":
        return NOT_HERE.format(name=name)
    return None
