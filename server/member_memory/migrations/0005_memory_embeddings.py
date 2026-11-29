"""Hybrid recall (#272): each memory's embedding and the model tag that made it.

ADDITIVE: two nullable columns on `public.member_memories`, nothing else. The table lives in
`public`, so the same temporary search_path swap as `0002_review_ledger` runs around it. No
pgvector: the CI cluster has none, and one member's store is small enough to compare in Python
(`member_memory/embeddings.py`).
"""

from django.db import migrations, models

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
            field=models.BinaryField(blank=True, editable=False, null=True),
        ),
        migrations.AddField(
            model_name="membermemory",
            name="embedding_model",
            field=models.TextField(blank=True, null=True),
        ),
        _DJANGO_FIRST,
    ]
