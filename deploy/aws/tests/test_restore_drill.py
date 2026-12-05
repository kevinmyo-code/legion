"""The restore drill's verdict pieces: no AWS, no Postgres, no age."""

from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import restore_drill  # noqa: E402

TOC = """;
; Archive created at 2026-12-01
;     dbname: postgres
; Selected TOC Entries:
;
5; 2615 16390 SCHEMA - django postgres
4021; 2606 17001 CONSTRAINT public households households_pkey postgres
4102; 2606 17410 FK CONSTRAINT public events events_household_id_fk postgres
4103; 2606 17411 FK CONSTRAINT public records records_household_id_fk postgres
;4104; 2606 17412 FK CONSTRAINT public commented commented_fk postgres
"""


def test_toc_counts_only_live_foreign_key_entries():
    assert restore_drill.toc_foreign_keys(TOC) == 2


def test_the_public_schema_line_is_the_only_benign_error():
    stderr = (
        "pg_restore: while PROCESSING TOC:\n"
        'pg_restore: error: could not execute query: ERROR:  schema "public" already exists\n'
        'pg_restore: error: could not execute query: ERROR:  relation "households" does not exist\n'
        "pg_restore: warning: errors ignored on restore: 2\n"
    )
    assert restore_drill.real_errors(stderr) == [
        'pg_restore: error: could not execute query: ERROR:  relation "households" does not exist'
    ]


def test_a_clean_restore_has_no_real_errors():
    stderr = 'pg_restore: error: could not execute query: ERROR:  schema "public" already exists\n'
    assert restore_drill.real_errors(stderr) == []


def test_row_counts_parse_from_psql_unaligned_output():
    out = "django.django_migrations|412\npublic.events|1830\npublic.empty|0\n"
    assert restore_drill.parse_counts(out) == {
        "django.django_migrations": 412,
        "public.events": 1830,
        "public.empty": 0,
    }
