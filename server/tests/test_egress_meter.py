"""#505: the engine's egress meter and the words it warns in."""

from __future__ import annotations

import datetime as dt

import pytest

from ingest import egress


@pytest.fixture(autouse=True)
def _no_counts_left_for_the_exit_flush():
    """Tests that switch the meter on leave counts in memory; the exit flush would try to write
    them after the test database is gone."""
    yield
    egress._pending.clear()


class FakeResult:
    def __init__(self, rows):
        self.rows = rows
        self.ntuples = len(rows)
        self.nfields = len(rows[0]) if rows else 0

    def get_value(self, row, col):
        value = self.rows[row][col]
        return None if value is None else value.encode()


def test_cycle_start_is_the_latest_cycle_day_on_or_before_today():
    assert egress.cycle_start(dt.date(2026, 12, 20), 15) == dt.date(2026, 12, 15)
    assert egress.cycle_start(dt.date(2026, 12, 10), 15) == dt.date(2026, 11, 15)
    assert egress.cycle_start(dt.date(2026, 1, 3), 15) == dt.date(2025, 12, 15)
    assert egress.cycle_start(dt.date(2026, 12, 1), 1) == dt.date(2026, 12, 1)


def test_a_cycle_day_past_a_short_months_end_starts_on_its_last_day():
    assert egress.cycle_start(dt.date(2026, 3, 5), 31) == dt.date(2026, 2, 28)
    assert egress.cycle_start(dt.date(2026, 3, 31), 31) == dt.date(2026, 3, 31)


def test_the_warning_lines_are_70_and_90_percent():
    cap = 100
    assert [egress.level(used, cap) for used in (0, 69, 70, 89, 90, 120)] == [0, 0, 70, 70, 90, 90]
    assert egress.level(5, 0) == 0


def test_a_result_is_sized_from_its_text_and_framing():
    # one row, two columns: 7 + 4*2 framing, plus 3 bytes of text (NULL counts none)
    assert egress.estimate_result_bytes(FakeResult([("abc", None)])) == 7 + 8 + 3
    assert egress.estimate_result_bytes(FakeResult([])) == 0


def test_a_large_result_is_sampled_and_scaled_not_walked_cell_by_cell():
    result = FakeResult([("x" * 10,)] * 1000)
    seen = []
    original = result.get_value
    result.get_value = lambda r, c: seen.append(r) or original(r, c)

    estimate = egress.estimate_result_bytes(result)

    assert len(seen) <= egress.SAMPLE_ROWS + 1
    assert estimate == 1000 * (7 + 4 + 10)


def _report(used_gb, db_mb=100, top=()):
    return egress.Report(
        cycle_start=dt.date(2026, 12, 1),
        used=round(used_gb * egress.GIB),
        cap=5 * egress.GIB,
        top=tuple(top),
        db_bytes=db_mb * egress.MIB,
    )


def test_under_70_percent_says_nothing():
    assert egress.warning_lines(_report(3.4, db_mb=300)) == []


def test_70_percent_warns_in_words_with_the_top_sources_and_the_estimate_caveat():
    top = [
        ("http:api/ledger/transactions/", int(1.5 * egress.GIB)),
        ("job:plaid", 900 * egress.MIB),
    ]
    (text,) = egress.warning_lines(_report(3.75, top=top))
    assert "75 percent" in text and "since Dec 1" in text
    assert "past the 70 percent warning line" in text
    assert "api/ledger/transactions/ 1.50 GB" in text and "job:plaid 900 MB" in text
    assert "estimate" in text and "Supabase usage page" in text


def test_90_percent_says_the_allowance_is_almost_gone():
    (text,) = egress.warning_lines(_report(4.5))
    assert "90 percent" in text and "almost gone" in text


def test_the_database_size_warns_against_its_own_500_mb_cap():
    (text,) = egress.warning_lines(_report(0.1, db_mb=380))
    assert "380 MB of the 500 MB" in text and "76 percent" in text


def test_the_meter_is_off_under_pytest_unless_asked(monkeypatch):
    monkeypatch.delenv(egress.METER_ENV, raising=False)
    assert egress.enabled() is False
    monkeypatch.setenv(egress.METER_ENV, "on")
    assert egress.enabled() is True
    monkeypatch.setenv(egress.METER_ENV, "off")
    assert egress.enabled() is False


def test_the_cycle_day_defaults_to_the_25th(monkeypatch):
    monkeypatch.delenv(egress.CYCLE_ENV, raising=False)
    assert egress.cycle_day() == 25


def test_cap_and_cycle_day_are_read_from_plain_numbers(monkeypatch):
    monkeypatch.setenv(egress.CAP_ENV, "8")
    monkeypatch.setenv(egress.CYCLE_ENV, "17")
    assert egress.cap_bytes() == 8 * egress.GIB and egress.cycle_day() == 17
    monkeypatch.setenv(egress.CAP_ENV, "nonsense")
    monkeypatch.setenv(egress.CYCLE_ENV, "99")
    assert egress.cap_bytes() == egress.DEFAULT_CAP_BYTES and egress.cycle_day() == 31


@pytest.mark.django_db
def test_the_report_sums_this_cycle_only_and_names_the_top_sources(monkeypatch):
    from ingest.models import EgressDay

    monkeypatch.setenv(egress.CYCLE_ENV, "1")
    EgressDay.objects.create(day=dt.date(2026, 11, 30), label="http:old", bytes=9 * egress.GIB)
    EgressDay.objects.create(day=dt.date(2026, 12, 2), label="http:a", bytes=300)
    EgressDay.objects.create(day=dt.date(2026, 12, 3), label="http:a", bytes=200)
    EgressDay.objects.create(day=dt.date(2026, 12, 3), label="job:b", bytes=700)

    report = egress.build_report(dt.date(2026, 12, 9))

    assert report.used == 1200
    assert report.top == (("job:b", 700), ("http:a", 500))
    assert report.db_bytes > 0


@pytest.mark.django_db(transaction=True)
def test_a_flush_adds_to_the_days_row_and_stores_nothing_but_counts(monkeypatch):
    from ingest.models import EgressDay

    monkeypatch.setenv(egress.METER_ENV, "on")
    egress._pending.clear()
    egress.add("http:x", 100)
    egress.add("http:x", 50)
    assert egress.flush(force=True) == 1
    egress.add("http:x", 10)
    egress.flush(force=True)

    row = EgressDay.objects.get(label="http:x")
    assert (row.bytes, row.queries) == (160, 3)
    names = {f.name for f in EgressDay._meta.get_fields()}
    assert names == {"id", "day", "label", "bytes", "queries"}


@pytest.mark.django_db
def test_flush_is_a_no_op_inside_a_transaction_so_a_rollback_cannot_lose_counts(monkeypatch):
    monkeypatch.setenv(egress.METER_ENV, "on")
    egress._pending.clear()
    egress.add("http:y", 5)

    assert egress.flush(force=True) == 0
    assert egress._pending  # still held for the next flush
    egress._pending.clear()


@pytest.mark.django_db
def test_a_real_query_through_the_connection_is_counted_by_the_wrapper(monkeypatch):
    """The wrapper must be installed on the live connection and size a real PGresult: a break
    there would leave the meter silently counting zero and never warning (review of #505)."""
    from django.db import connection

    monkeypatch.setenv(egress.METER_ENV, "on")
    egress._pending.clear()
    egress.install(connection=connection)
    token = egress.set_label("job:probe")
    try:
        with connection.cursor() as cursor:
            cursor.execute("select repeat('x', 1000) from generate_series(1, 200)")
            cursor.fetchall()
    finally:
        egress._label.reset(token)
    pending = {label: entry for (_, label), entry in egress._pending.items()}
    egress._pending.clear()
    nbytes, queries = pending["job:probe"]
    assert 200_000 <= nbytes < 260_000
    assert queries == 1


@pytest.mark.django_db(transaction=True)
def test_what_is_still_in_memory_is_written_when_the_process_exits(monkeypatch):
    """A scheduled command that bypasses run_job, or an instance told to stop, would otherwise
    take its unflushed counts with it (review of #505, finding 3)."""
    from ingest.models import EgressDay

    monkeypatch.setenv(egress.METER_ENV, "on")
    egress._pending.clear()
    egress.add("job:prune_demo_visitors", 77)
    egress.flush_at_exit()
    assert EgressDay.objects.get(label="job:prune_demo_visitors").bytes == 77
