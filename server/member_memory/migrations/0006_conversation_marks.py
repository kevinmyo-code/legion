"""`public.member_conversation_marks`: a conversation the engine must keep nothing more of.

A `forgotten` mark (a crisis forget) or a `read_through` mark (the conversation read third-party
text) per `(member, session)`, so a turn of that session that arrives later is refused rather than
stored and summarized. Born tenanted in `public` with the same temporary search_path swap as
`0003_conversation_turns`, private to its member (`owner_user = member`, a check constraint) with
the ADR 0052 owner guard attached. ADDITIVE: one new table.
"""

import django.db.models.deletion
import django.db.models.functions.datetime
import uuid
from django.conf import settings
from django.db import migrations, models


GUARDED = ("member_conversation_marks",)

_PUBLIC_FIRST = migrations.RunSQL(
    sql="SET search_path TO public, django;",
    reverse_sql="SET search_path TO django, public;",
)

_DJANGO_FIRST = migrations.RunSQL(
    sql="SET search_path TO django, public;",
    reverse_sql="SET search_path TO public, django;",
)


def guard(apps, schema_editor):
    from household.visibility_sql import attach_guard, create_guard_function

    with schema_editor.connection.cursor() as cursor:
        create_guard_function(cursor)
        for table in GUARDED:
            attach_guard(cursor, table)


def unguard(apps, schema_editor):
    from household.visibility_sql import GUARD_TRIGGER

    with schema_editor.connection.cursor() as cursor:
        for table in GUARDED:
            cursor.execute(f"drop trigger if exists {GUARD_TRIGGER} on public.{table}")


class Migration(migrations.Migration):
    dependencies = [
        ("household", "0009_devicetoken_claude_worker_scope"),
        ("member_memory", "0005_memory_embeddings"),
        migrations.swappable_dependency(settings.AUTH_USER_MODEL),
    ]

    operations = [
        _PUBLIC_FIRST,
        migrations.CreateModel(
            name="ConversationMark",
            fields=[
                (
                    "id",
                    models.UUIDField(
                        default=uuid.uuid4,
                        editable=False,
                        primary_key=True,
                        serialize=False,
                    ),
                ),
                ("session", models.TextField()),
                ("kind", models.TextField()),
                ("turn", models.IntegerField(blank=True, null=True)),
                (
                    "created_at",
                    models.DateTimeField(db_default=django.db.models.functions.datetime.Now()),
                ),
                (
                    "household",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.PROTECT,
                        related_name="+",
                        to="household.household",
                    ),
                ),
                (
                    "member",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="+",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
                (
                    "owner_user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="+",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
            options={
                "db_table": "member_conversation_marks",
                "constraints": [
                    models.UniqueConstraint(
                        fields=("member", "session", "kind"),
                        name="member_marks_once_per_kind",
                    ),
                    models.CheckConstraint(
                        condition=models.Q(("kind__in", ("forgotten", "read_through"))),
                        name="member_marks_kind_valid",
                    ),
                    models.CheckConstraint(
                        condition=models.Q(("owner_user", models.F("member"))),
                        name="member_marks_private_to_its_member",
                    ),
                ],
            },
        ),
        migrations.RunPython(guard, unguard),
        _DJANGO_FIRST,
    ]
