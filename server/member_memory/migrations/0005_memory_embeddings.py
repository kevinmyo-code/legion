"""Hybrid recall (#272): each memory's embedding and the model tag that made it.

ADDITIVE: two nullable columns on `public.member_memories` (`embedding real[]`, the ticket's
column, and `embedding_model text`), nothing else. The table lives in `public`, so the same
temporary search_path swap as `0002_review_ledger` runs around it.

No pgvector column: the ticket adds one only where `pg_available_extensions` lists `vector`, and
neither the deploy's stock `postgres:16` image nor the CI cluster does. One member's store is
small enough to compare in Python (`member_memory/embeddings.py`), the ticket's other branch.
"""

import django.contrib.postgres.fields
from django.db import migrations, models

import member_memory.models

_PUBLIC_FIRST = migrations.RunSQL(
    sql="SET search_path TO public, django;",
    reverse_sql="SET search_path TO django, public;",
)

_DJANGO_FIRST = migrations.RunSQL(
    sql="SET search_path TO django, public;",
    reverse_sql="SET search_path TO public, django;",
)


class Migration(migrations.Migration):
    dependencies = [
        ("member_memory", "0004_conversation_summaries"),
    ]

    operations = [
        _PUBLIC_FIRST,
        migrations.AddField(
            model_name="membermemory",
            name="embedding",
            field=django.contrib.postgres.fields.ArrayField(
                base_field=member_memory.models.RealField(),
                blank=True,
                editable=False,
                null=True,
                size=None,
            ),
        ),
        migrations.AddField(
            model_name="membermemory",
            name="embedding_model",
            field=models.TextField(blank=True, null=True),
        ),
        _DJANGO_FIRST,
    ]
