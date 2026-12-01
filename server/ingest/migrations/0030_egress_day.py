"""`egress_day` (#505): the engine's estimate of its own database egress, per UTC day and per
source (an HTTP route or a job). Counts only. Engine-wide, so it is named in
`household.tenancy.ENGINE_WIDE_TABLES` and carries no household column.

A plain CreateModel: like `agents_late_heartbeat` it lands in the `django` schema, which the
backup dumps.
"""

from django.db import migrations, models


class Migration(migrations.Migration):

    dependencies = [
        ("ingest", "0029_places_label_length"),
    ]

    operations = [
        migrations.CreateModel(
            name="EgressDay",
            fields=[
                (
                    "id",
                    models.BigAutoField(
                        auto_created=True, primary_key=True, serialize=False, verbose_name="ID"
                    ),
                ),
                ("day", models.DateField()),
                ("label", models.TextField()),
                ("bytes", models.BigIntegerField(default=0)),
                ("queries", models.BigIntegerField(default=0)),
            ],
            options={
                "db_table": "egress_day",
            },
        ),
        migrations.AddConstraint(
            model_name="egressday",
            constraint=models.UniqueConstraint(
                fields=("day", "label"), name="egress_day_day_label_unique"
            ),
        ),
    ]
