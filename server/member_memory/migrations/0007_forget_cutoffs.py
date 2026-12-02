"""`public.member_forget_cutoffs`: how far back a member's forgets have reached (#559).

One row per member holding a TIME, never words, so a conversation record that reaches the engine
long after a forget (a phone offline for hours) is still set aside by the consolidation job
instead of teaching the memory again. Born tenanted in `public` with the same temporary
search_path swap as `0006_conversation_marks`, private to its member (`owner_user = member`, a
check constraint) with the ADR 0052 owner guard attached. ADDITIVE: one new table.
"""

import django.db.models.deletion
import django.db.models.functions.datetime
import uuid
from django.conf import settings
from django.db import migrations, models

GUARDED = ("member_forget_cutoffs",)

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
        ("member_memory", "0006_conversation_marks"),
        migrations.swappable_dependency(settings.AUTH_USER_MODEL),
    ]

    operations = [
        _PUBLIC_FIRST,
        migrations.CreateModel(
            name="MemberForgetCutoff",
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
                ("cutoff", models.DateTimeField()),
                (
                    "updated_at",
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
                    models.OneToOneField(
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
                "db_table": "member_forget_cutoffs",
                "constraints": [
                    models.CheckConstraint(
                        condition=models.Q(("owner_user", models.F("member"))),
                        name="member_forget_cutoffs_private_to_its_member",
                    ),
                ],
            },
        ),
        migrations.RunPython(guard, unguard),
        _DJANGO_FIRST,
    ]
