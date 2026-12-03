"""`manage.py agent_routes`: how the code router (`agents/legion/router.py`, ADR 0096) has been
routing, over the last `--days` days. Read only; counts only, no words.

    manage.py agent_routes --days 7

Prints, for the turns the agent door answered:
- each route's share of turns, and the generalist rate (the router's miss rate: every turn it left
  to the generalist);
- misroutes: calls a specialist refused for a tool its generalist holds. The refusal is stored as
  the `not_allowed` guard (`agents.models.GUARDS` is a database check, a new value would be a
  schema change); the count is made here by comparing the call's tool with the turn's spec;
- router-run reads (calls with a `router-` id, ADR 0097) and one-round turns: turns that ran such a
  read and asked the model exactly once.
"""

from __future__ import annotations

from collections import Counter
from datetime import timedelta

from django.core.management.base import BaseCommand
from django.db.models import Count
from django.utils import timezone

from agents.legion import router
from agents.legion.specs import spec as spec_named
from agents.models import AgentModelCall, AgentToolCall, AgentTurn


def misrouted(turns) -> Counter:
    """Per specialist name: calls it refused (`not_allowed`) for a tool the generalist holds."""
    generalist = set(spec_named(router.GENERALIST).tools)
    out: Counter = Counter()
    refused = (
        AgentToolCall.objects.filter(turn__in=turns, guard="not_allowed")
        .exclude(turn__route_agents__0=router.GENERALIST)
        .values_list("turn__route_agents", "tool")
    )
    for agents, tool in refused:
        name = agents[0] if agents else ""
        try:
            held = set(router.spec_for(name).tools)
        except KeyError:
            continue
        if tool in generalist and tool not in held:
            out[name] += 1
    return out


class Command(BaseCommand):
    help = "How the code router routed the agent turns of the last N days."

    def add_arguments(self, parser):
        parser.add_argument("--days", type=int, default=7)

    def handle(self, *args, **opts):
        since = timezone.now() - timedelta(days=opts["days"])
        turns = AgentTurn.objects.filter(created_at__gte=since)
        total = turns.count()
        out = self.stdout.write
        out(f"agent turns in the last {opts['days']} days: {total}")
        if not total:
            return
        by_route = Counter()
        for agents, n in turns.values_list("route_agents").annotate(n=Count("id")):
            by_route[agents[0] if agents else "(none: refused or answered by code)"] += n
        for name, n in by_route.most_common():
            out(f"  {name}: {n} ({100 * n / total:.0f}%)")
        generalist = by_route.get(router.GENERALIST, 0)
        out(f"generalist rate: {100 * generalist / total:.0f}% ({generalist} of {total})")
        wrong = misrouted(turns)
        out(f"misroutes (a specialist refused a tool the generalist holds): {sum(wrong.values())}")
        for name, n in wrong.most_common():
            out(f"  {name}: {n}")
        reads = AgentToolCall.objects.filter(turn__in=turns, call_id__startswith=router.CALL_PREFIX)
        out(f"router-run reads: {reads.count()}")
        read_turns = set(reads.values_list("turn_id", flat=True))
        rounds = (
            AgentModelCall.objects.filter(turn_id__in=read_turns, node="agent")
            .values("turn_id")
            .annotate(n=Count("id"))
        )
        one = sum(1 for r in rounds if r["n"] == 1)
        out(f"one-round turns (a router read, one model call): {one} of {len(read_turns)}")
