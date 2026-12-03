"""The `GoogleGrant` row: that a member connected Google mail to the engine, which scopes, and
whether it still works. Never the token (`secrets.py`)."""

from __future__ import annotations

from django.db import transaction
from django.utils import timezone

from agents.models import GRANT_CONNECTED, GRANT_LAPSED, GoogleGrant

SERVICE = "mail"
# What the engine asks Google for (ADR 0099): read, and compose (which sends a draft). Not
# `gmail.send`: `compose` is narrower. Both are restricted scopes, so an app in Testing status
# lapses every seven days (README "Mail").
SCOPES = (
    "https://www.googleapis.com/auth/gmail.readonly",
    "https://www.googleapis.com/auth/gmail.compose",
)


def get(user) -> GoogleGrant | None:
    return GoogleGrant.objects.filter(owner_user=user, service=SERVICE).first()


def mark_connected(user, household, scopes: str) -> GoogleGrant:
    """A consent just completed: connected, not lapsed, working now."""
    now = timezone.now()
    with transaction.atomic():
        grant, _ = GoogleGrant.objects.update_or_create(
            household=household,
            owner_user=user,
            service=SERVICE,
            defaults={
                "scopes": scopes,
                "status": GRANT_CONNECTED,
                "connected_at": now,
                "last_ok_at": now,
                "lapsed_at": None,
            },
        )
    return grant


def mark_ok(grant: GoogleGrant) -> None:
    GoogleGrant.objects.filter(pk=grant.pk).update(last_ok_at=timezone.now())


def mark_lapsed(grant: GoogleGrant) -> None:
    GoogleGrant.objects.filter(pk=grant.pk).update(
        status=GRANT_LAPSED, lapsed_at=timezone.now()
    )


def drop(user) -> None:
    GoogleGrant.objects.filter(owner_user=user, service=SERVICE).delete()


def has_scopes(grant: GoogleGrant) -> bool:
    return set(SCOPES) <= set((grant.scopes or "").split())
