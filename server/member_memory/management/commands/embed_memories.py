"""`manage.py embed_memories`: give every live memory its embedding (#272, the backfill).

Embeds the live memories that have no vector under the current model tag
(`member_memory.embeddings.MODEL_TAG`), newest first, at most `--limit` of them. The hourly
`consolidate_memories` run does the same for each household, so this is for the first fill after
the deploy and after a model change. Prints counts only, never a memory.
"""

from __future__ import annotations

from django.core.management.base import BaseCommand

from member_memory import embeddings


class Command(BaseCommand):
    help = "Embed live memories that have no embedding yet, for hybrid recall."

    def add_arguments(self, parser):
        parser.add_argument(
            "--limit",
            type=int,
            default=embeddings.SWEEP_LIMIT * 5,
            help="At most this many memories this run.",
        )

    def handle(self, *args, limit, **options):
        try:
            report = embeddings.sweep(limit=max(1, limit))
        except Exception as exc:  # noqa: BLE001 - counts only, never a traceback quoting a row
            self.stdout.write(
                f"Memory embeddings: the backfill stopped ({type(exc).__name__}); "
                "run it again, or the hourly run carries on."
            )
            return
        self.stdout.write(report.sentence())
