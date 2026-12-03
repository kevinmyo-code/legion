"""`agents_conversation.test_mode` and `test_scrubbed_at` (sprint 3b T5 PR3, fix round 1).

A voice test conversation (`client_facts.test_mode`) keeps its words on the engine while it runs, so
a multi-turn case (a confirm, a follow-up) works, and has them scrubbed when the phone closes it or
it sits idle (`agents/legion/test_scrub.py`). The conversation, not a flag on one turn, says it is a
test, so every path that stores words (the first stream, a relay resume, a turn that dies mid-way)
is covered by one scrub.

ADDITIVE and never reversed in production: one NOT NULL column with a database default (the
previous revision's inserts never name it), one nullable column, one partial index.
"""

from django.db import migrations, models

_PUBLIC_FIRST = migrations.RunSQL(
    sql="SET search_path TO public, django;",
    reverse_sql="SET search_path TO django, public;",
)

# Give up after 5 s rather than queue every turn behind this migration (as `0002`, `0004`).
_LOCK_TIMEOUT = migrations.RunSQL(
    sql="SET LOCAL lock_timeout = '5s';",
    reverse_sql="SET LOCAL lock_timeout = '5s';",
)

_DJANGO_FIRST = migrations.RunSQL(
    sql="SET search_path TO django, public;",
    reverse_sql="SET search_path TO public, django;",
)


class Migration(migrations.Migration):

    dependencies = [
        ("agents", "0005_mail_grant"),
    ]

    operations = [
        _LOCK_TIMEOUT,
        _PUBLIC_FIRST,
        migrations.AddField(
            model_name="agentconversation",
            name="test_mode",
            field=models.BooleanField(db_default=False),
        ),
        migrations.AddField(
            model_name="agentconversation",
            name="test_scrubbed_at",
            field=models.DateTimeField(blank=True, null=True),
        ),
        migrations.AddIndex(
            model_name="agentconversation",
            index=models.Index(
                condition=models.Q(("test_mode", True), ("test_scrubbed_at__isnull", True)),
                fields=["last_turn_at"],
                name="agents_conv_test_live_idx",
            ),
        ),
        _DJANGO_FIRST,
    ]
