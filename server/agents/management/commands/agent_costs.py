"""`manage.py agent_costs [--since 1h]` - what each engine turn cost and how long it took, from the
trace (`agents_turn` and its `agents_model_call` rows). Read only; numbers and the turn's id, never
a word anyone said.

A turn's cost here is the SUM of its model-call rows: the model rounds and the speech-to-text
row (`agents/voice/turn_cost.py`), the same figure the `agents_voice_turn` log line ends with.
`latency_ms` counts from the start of `run_turn`; the log's `turn_ms` counts from the stream's
own start, so the two differ by the speech-to-text and setup that came before the model."""

from __future__ import annotations

import re
from datetime import timedelta

from django.core.management.base import BaseCommand, CommandError
from django.db.models import Sum
from django.utils import timezone

from agents.models import AgentTurn

_SINCE = re.compile(r"^(\d+)([mhd])$")
_UNITS = {"m": "minutes", "h": "hours", "d": "days"}


def parse_since(text: str) -> timedelta:
    found = _SINCE.match(text.strip().lower())
    if not found:
        raise CommandError(f"--since wants a number and m, h or d (for example 90m), not {text!r}")
    return timedelta(**{_UNITS[found.group(2)]: int(found.group(1))})


def percentile(sorted_values: list[int], fraction: float) -> int:
    """The nearest-rank value at `fraction` of an ascending list (0 for none)."""
    if not sorted_values:
        return 0
    rank = max(int(len(sorted_values) * fraction + 0.9999999) - 1, 0)
    return sorted_values[min(rank, len(sorted_values) - 1)]


def usd(micro: int) -> str:
    return f"${micro / 1_000_000:.4f}"


class Command(BaseCommand):
    help = "Print each engine turn's cost and time from the trace, with totals."

    def add_arguments(self, parser):
        parser.add_argument("--since", default="24h", help="how far back: 90m, 24h, 7d")

    def handle(self, *args, **options):
        since = timezone.now() - parse_since(options["since"])
        # An operator's read across households (a command has no request); it prints no words.
        turns = (
            AgentTurn.objects.filter(created_at__gte=since)
            .annotate(total=Sum("model_calls__cost_micro_usd"))
            .order_by("created_at")
        )
        totals: list[int] = []
        for turn in turns:
            total = turn.total or 0
            totals.append(total)
            self.stdout.write(
                f"{turn.created_at:%m-%d %H:%M:%S} turn={turn.pk} status={turn.status} "
                f"cost={usd(total)} rounds_cost={usd(turn.cost_micro_usd)} "
                f"latency_ms={_n(turn.latency_ms)} first_sentence_ms={_n(turn.first_sentence_ms)}"
            )
        if not totals:
            self.stdout.write(f"No engine turns in the last {options['since']}.")
            return
        ordered = sorted(totals)
        self.stdout.write(
            f"{len(totals)} turns: total {usd(sum(totals))}, average "
            f"{usd(sum(totals) // len(totals))}, p50 {usd(percentile(ordered, 0.5))}"
        )


def _n(value: int | None) -> str:
    return "-" if value is None else str(value)
