"""`manage.py egress_report` - what the engine's egress meter has counted this billing cycle
(#505), in words. Read only. The brief says the same thing at 70 and 90 percent
(`brief/engine_section.py`); this is for looking on purpose."""

from __future__ import annotations

from django.core.management.base import BaseCommand

from ingest import egress


class Command(BaseCommand):
    help = "Print this billing cycle's estimated database egress and the biggest sources."

    def handle(self, *args, **options):
        report = egress.build_report()
        percent = report.used * 100 // report.cap
        self.stdout.write(
            f"Since {report.cycle_start}: about {egress.size_words(report.used)} of "
            f"{egress.size_words(report.cap)} ({percent} percent). An estimate of database "
            f"egress only; the Supabase usage page has the exact figure."
        )
        for label, size in report.top:
            self.stdout.write(f"  {label}: {egress.size_words(size)}")
        self.stdout.write(
            f"Database: {egress.size_words(report.db_bytes)} of {egress.size_words(report.db_cap)}."
        )
        if not egress.enabled():
            self.stdout.write(f"The meter is off ({egress.METER_ENV}=off), so nothing is counted.")
