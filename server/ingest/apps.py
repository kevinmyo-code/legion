from django.apps import AppConfig


class IngestConfig(AppConfig):
    default_auto_field = "django.db.models.BigAutoField"
    name = "ingest"

    def ready(self):
        # #505: count the bytes each query returns, per route and per job.
        from django.db.backends.signals import connection_created

        from ingest import egress

        connection_created.connect(egress.install, dispatch_uid="legion_egress_meter")
        # backend-etl ticket 10: the BofA PDF parsers join the registry, so a
        # BofA statement is read deterministically and never reaches Gemini.
        from ingest.parsers import bofa, bofa_activity

        bofa.register()
        # Ticket 09: BofA's activity CSVs (card provisional, checking gated),
        # and the section 4 rule 7 writer the card rows go to.
        bofa_activity.register()
