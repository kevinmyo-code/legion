"""`household_basic`: the eval's invented household, ported from the phone's
`voiceeval/VoiceEvalFixture.kt` (plan section 16.1). Every name, course and car is made up.

A suite asks for the extra rows its cases read with `seed: [body, places, memories]` (sprint 3b
T3, `EXTRAS`); with none the household is exactly the one the older cassettes were recorded on.

Dated from `today` on the household's clock, so "due today" means the day the eval runs (or, on
replay, the day the cassette was recorded). Row ids are deterministic (uuid5 of the title), so a
recorded model call naming a row by id still names the same row when the cassette replays.

Shapes match what the engine stores: a Canvas-style deadline is `kind = task`, timed 23:59 local;
an all-day row's `starts_at` is UTC midnight of its date; a reminder is `kind = reminder`; a plain
to-do is a line on the "Todo" checklist.

**Refuses any database that is not local** (`assert_local_database`): seeding is a write, and the
image carries this module, so it must never run against the engine's own database.
"""

from __future__ import annotations

import uuid
from datetime import UTC, date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from django.db import connection

NAMESPACE = uuid.UUID("6f0d3a52-0d7e-4b8e-9a51-3e2b8f0e5a17")
ZONE = "America/Chicago"
LOCAL_HOSTS = frozenset({"127.0.0.1", "localhost", "::1", ""})


class Facts:
    TASK_TODAY_A = "HIST 101 reading quiz"
    TASK_TODAY_B = "ENGL 102 discussion post"
    TASK_DONE_TODAY = "ENGL 102 essay draft"
    TASK_OVERDUE = "MATH 110 homework 7"
    TASK_LATER = "CHEM 120 lab report"
    EVENT_TODAY = "Dentist cleaning"
    EVENT_TOMORROW = "PHYS 130 lecture"
    ALL_DAY_TOMORROW = "Campus career fair"
    REMINDER_SOON = "Renew the car registration"
    REMINDER_TODAY = "Call the landlord"
    # `seed: repeating` only: a daily reminder anchored on a fixed past day, 2024-02-29 08:00.
    REMINDER_DAILY = "Take vitamins"
    TODO_A = "Buy printer ink"
    TODO_B = "Return library book"
    CAR_A = "Fit"
    CAR_B = "Ranger"
    # engine-brain ticket 03: the homes (goals, pending, advice, raises) and one ledger account.
    ACCOUNT = "Everyday card 4242"
    GOAL_RUN = "Run a 10k before spring"
    GOAL_SAVE = "Save 2000 dollars for a bike"
    GOAL_DONE = "Finish the first aid course"
    PENDING = "Coffee at the campus cafe"
    RAISE_REASON = "a severe thunderstorm warning covers Testville until 9 pm"
    CHAT_RECENT = "They compared campsites at Testville Lake for a spring weekend trip."
    CHAT_RECENT_SESSION = "eval-chat-recent"
    ADVICE_GIST = "Keep long runs easy, one a week"
    # Sprint 3b T2: the money plan `safe_to_spend` reads (checking, a card with a pending charge,
    # one fixed bill, one income line). Round, invented figures, in cents.
    CHECKING_CENTS = 1_000_000
    CARD_OWED_CENTS = 100_000
    CARD_PENDING_CENTS = 25_000
    BILL_LABEL = "Rent"
    BILL_CENTS = 120_000
    INCOME_CENTS = 200_000
    # 1,000,000 - (100,000 + 25,000) - 120,000: 7,550 dollars.
    SAFE_TO_SPEND_CENTS = 755_000
    # Sprint 3b T3 (`seed: body, places, memories`): a profile, two weeks of weigh-ins in pounds
    # (the last one is `WEIGHT_NOW_LBS`), the three saved places and three memories, all invented.
    WEIGHT_NOW_LBS = 188.0
    PLACE_HOME = "Home"
    PLACE_WORK = "Work"
    PLACE_GYM = "Gym"
    MEMORY_SISTER = "My sister lives in Austin"
    MEMORY_TEA = "I prefer tea to coffee"
    MEMORY_GYM_DAYS = "I train on Monday, Wednesday and Friday"


EXTRAS = ("body", "places", "memories", "repeating")


class NotLocal(RuntimeError):
    pass


def assert_local_database() -> None:
    host = (connection.settings_dict.get("HOST") or "").strip()
    if host not in LOCAL_HOSTS:
        raise NotLocal(
            "Refused: the eval seeds an invented household and runs writes, so it runs only "
            "against a local throwaway database, never this one."
        )


def rid(title: str) -> uuid.UUID:
    return uuid.uuid5(NAMESPACE, title)


def seed(
    household, owner, today: date, zone: ZoneInfo | None = None, extras: tuple[str, ...] = ()
) -> dict:
    """Writes the invented household's rows into `household`. Returns the ids by title.
    `extras`: the optional groups a suite names (`EXTRAS`)."""
    unknown = set(extras) - set(EXTRAS)
    if unknown:
        raise ValueError(f"no such fixture group: {sorted(unknown)}")
    from checklists.models import Checklist, ChecklistItem
    from legacy.models.dates import Event
    from legacy.models.fleet import Vehicle

    assert_local_database()
    zone = zone or ZoneInfo(ZONE)
    if household.timezone != ZONE:
        household.timezone = ZONE
        household.save(update_fields=["timezone"])
    now = datetime.now(UTC)

    def at(day: date, h: int, m: int) -> datetime:
        return datetime.combine(day, time(h, m), zone)

    def utc_midnight(day: date) -> datetime:
        return datetime.combine(day, time(0, 0), UTC)

    def event(
        title, kind, starts_at, ends_at=None, all_day=False, done=False, location=None, **repeat
    ):
        return Event.objects.create(
            id=rid(title),
            household=household,
            title=title,
            kind=kind,
            starts_at=starts_at,
            ends_at=ends_at,
            all_day=all_day,
            location=location,
            source="legion",
            done=done,
            done_at=now if done else None,
            exact=False,
            exact_downgraded=False,
            provenance="DETERMINISTIC",
            created_at=now,
            updated_at=now,
            **repeat,
        )

    tomorrow = today + timedelta(days=1)
    event(Facts.TASK_TODAY_A, "task", at(today, 23, 59))
    event(Facts.TASK_TODAY_B, "task", at(today, 23, 59))
    event(Facts.TASK_DONE_TODAY, "task", at(today, 23, 59), done=True)
    event(Facts.TASK_OVERDUE, "task", at(today - timedelta(days=1), 23, 59))
    event(Facts.TASK_LATER, "task", at(today + timedelta(days=3), 23, 59))
    event(
        Facts.EVENT_TODAY, "event", at(today, 15, 0), at(today, 16, 0), location="Testville Dental"
    )
    event(Facts.EVENT_TOMORROW, "event", at(tomorrow, 9, 30), at(tomorrow, 10, 45))
    event(
        Facts.ALL_DAY_TOMORROW,
        "event",
        utc_midnight(tomorrow),
        utc_midnight(tomorrow),
        all_day=True,
    )
    event(Facts.REMINDER_SOON, "reminder", at(today + timedelta(days=2), 9, 0))
    event(Facts.REMINDER_TODAY, "reminder", at(today, 18, 0))
    if "repeating" in extras:
        event(
            Facts.REMINDER_DAILY,
            "reminder",
            at(date(2024, 2, 29), 8, 0),
            repeat_kind="DAILY",
            repeat_every=1,
            repeat_end_kind="NEVER",
        )

    todo = Checklist.objects.create(id=rid("Todo"), household=household, name="Todo")
    for order, text in enumerate((Facts.TODO_A, Facts.TODO_B)):
        ChecklistItem.objects.create(
            id=rid(text), checklist=todo, household=household, text=text, sort_order=order
        )

    for name, make, model, year in (
        (Facts.CAR_A, "Honda", "Fit", 2012),
        (Facts.CAR_B, "Ford", "Ranger", 2004),
    ):
        Vehicle.objects.create(
            id=rid(name),
            household=household,
            name=name,
            make=make,
            model=model,
            year=year,
            confirmed=True,
            archived=False,
            provenance="DETERMINISTIC",
            created_at=now,
            updated_at=now,
        )
    _seed_homes(household, owner, today, now)
    _seed_chats(household, owner, now)
    _seed_money(household, today)
    if "body" in extras:
        _seed_body(household, owner, today, zone, now)
    if "places" in extras:
        _seed_places(household, now)
    if "memories" in extras:
        _seed_memories(household, owner)
    return {"todo": str(rid("Todo"))}


def _seed_body(household, owner, today: date, zone: ZoneInfo, now: datetime) -> None:
    """A profile and fourteen days of weigh-ins in pounds, drifting down 0.3 lb a day to
    `Facts.WEIGHT_NOW_LBS`, a three-day programme and three saved meals: what `get_weight_trend`,
    `get_energy_estimate` and `get_todays_workout` read. Invented numbers."""
    from body_coach.models import BodyProfile, SavedMeal, TrainingProgramme
    from legacy.enums import Provenance
    from legacy.models.body import BodyweightLog

    BodyProfile.objects.create(
        household=household,
        owner_user=owner,
        height_mm=1780,
        sex="male",
        birth_year=1994,
        activity_level="moderate",
    )
    for days_ago in range(14):
        day = today - timedelta(days=days_ago)
        stamp = f"weigh-in {day.isoformat()}"
        BodyweightLog.objects.create(
            id=rid(stamp),
            household=household,
            weight_value=round(Facts.WEIGHT_NOW_LBS + 0.3 * days_ago, 1),
            weight_unit="lbs",
            logged_at=datetime.combine(day, time(7, 0), zone),
            trust_tier="REPORTED",
            provenance=Provenance.USER,
            created_at=now,
            updated_at=now,
            origin_guid=str(rid(stamp)),
        )
    TrainingProgramme.objects.create(
        id=rid("programme"),
        household=household,
        training_days="mon,wed,fri",
        started_on=today - timedelta(days=14),
    )
    # Three saved meals, so `suggest_meal` has options and its figures can be graded as estimates
    # (3b T3 fix round 1: with none, every reply said "no saved meals" and labelled nothing).
    for name, kcal, protein in (
        ("Chicken and rice bowl", 620, 45.0),
        ("Greek yogurt with berries", 280, 22.0),
        ("Eggs on toast", 410, 24.0),
    ):
        SavedMeal.objects.create(
            id=rid(f"saved meal {name}"),
            household=household,
            name=name,
            calories_kcal=kcal,
            protein_g=protein,
        )


def _seed_places(household, now: datetime) -> None:
    """Three saved places (`Facts.PLACE_*`), at invented coordinates."""
    from legacy.enums import Provenance
    from legacy.models.places import Place

    for label, lat, lon, address in (
        (Facts.PLACE_HOME, 40.0, -100.0, "100 Example Street, Testville"),
        (Facts.PLACE_WORK, 40.02, -100.03, "200 Sample Avenue, Testville"),
        (Facts.PLACE_GYM, 40.01, -99.98, "300 Mock Road, Testville"),
    ):
        Place.objects.create(
            id=rid(f"place {label}"),
            household=household,
            label=label,
            latitude=lat,
            longitude=lon,
            address=address,
            provenance=Provenance.USER,
            created_at=now,
            updated_at=now,
        )


def _seed_memories(household, owner) -> None:
    """Three memories of `owner`'s own, private to them (`Facts.MEMORY_*`)."""
    from member_memory.models import MemberMemory

    for text in (Facts.MEMORY_SISTER, Facts.MEMORY_TEA, Facts.MEMORY_GYM_DAYS):
        MemberMemory.objects.create(
            id=rid(f"memory {text}"),
            household=household,
            member=owner,
            owner_user=owner,
            text=text,
            source="manual",
            created_by=owner,
        )


def _seed_chats(household, owner, now: datetime) -> None:
    """Two finished chats by `owner` (the recall suite): one three days back about a trip, one
    a month back. Summaries only, as the engine writes them (`member_memory.summaries`)."""
    from member_memory.models import ConversationSummary

    for session, text, days in (
        (Facts.CHAT_RECENT_SESSION, Facts.CHAT_RECENT, 3),
        ("eval-chat-old", "They planned a birthday dinner for Priya.", 31),
    ):
        ended = now - timedelta(days=days)
        ConversationSummary.objects.create(
            household=household,
            member=owner,
            owner_user=owner,
            session=session,
            source="phone",
            text=text,
            ended_by="closed",
            turns_read=4,
            started_at=ended - timedelta(minutes=6),
            ended_at=ended,
        )


def _seed_homes(household, owner, today: date, now: datetime) -> None:
    """Ticket 03's rows: two active goals and a closed one, a ledger account, a pending charge,
    a piece of advice and the last thing Alfred raised on its own. All invented."""
    from homes.models import AdvisorAdvice, PendingTransaction, ProactiveRaise
    from legacy.enums import Provenance
    from legacy.models.body import Goal
    from legacy.models.ledger import LedgerTransaction

    for n, (statement, aspect, target, unit, status) in enumerate(
        (
            (Facts.GOAL_RUN, "bio", 10, "km", "active"),
            (Facts.GOAL_SAVE, "cred", 2000, "USD", "active"),
            (Facts.GOAL_DONE, "bio", None, None, "achieved"),
        )
    ):
        Goal.objects.create(
            id=rid(statement),
            household=household,
            lineage_id=1000 + n,
            aspect=aspect,
            statement=statement,
            target_value=target,
            unit=unit,
            status=status,
            closed_at=now if status != "active" else None,
            created_at_client=now - timedelta(days=30 - n),
            provenance=Provenance.USER,
            created_at=now,
            updated_at=now,
            origin_guid=str(rid(statement)),
        )
    LedgerTransaction.objects.create(
        id=rid("ledger row"),
        household=household,
        statement=None,
        account_last4="4242",
        account_nickname=Facts.ACCOUNT,
        currency="USD",
        txn_date=today - timedelta(days=3),
        description="Testville Grocer",
        amount_cents=-2312,
        balance_cents=None,
        line_ref="fixture:1",
        category=None,
        category_pending=False,
        provenance=Provenance.BANK_API,
        created_at=now,
        bank_transaction_id="fixture-txn-1",
        bank_pending=False,
    )
    PendingTransaction.objects.create(
        id=rid(Facts.PENDING),
        household=household,
        origin_guid=str(rid(Facts.PENDING)),
        account_id=Facts.ACCOUNT,
        currency="USD",
        txn_date=today,
        description=Facts.PENDING,
        amount_cents=-650,
        logged_at=now - timedelta(hours=2),
    )
    AdvisorAdvice.objects.create(
        id=rid(Facts.ADVICE_GIST),
        household=household,
        owner_user=owner,
        origin_guid=str(rid(Facts.ADVICE_GIST)),
        aspect="bio",
        question_text="How should I train for the 10k?",
        gist=Facts.ADVICE_GIST,
        advice_text="Build up slowly: three short runs and one easy long run each week.",
        outcome="pending",
        given_at=now - timedelta(days=2),
    )
    ProactiveRaise.objects.create(
        id=rid(Facts.RAISE_REASON),
        household=household,
        owner_user=owner,
        origin_guid=str(rid(Facts.RAISE_REASON)),
        rule_id="rough_weather_driving",
        category="safety",
        reason=Facts.RAISE_REASON,
        spoken_at=now - timedelta(minutes=5),
        delivery="spoken",
    )


def _seed_money(household, today: date) -> None:
    """Sprint 3b T2: what `safe_to_spend` needs, so the money cases have a figure to say. A checking
    account, a card owing `CARD_OWED_CENTS` with a pending charge, one fixed bill due before the
    next pay day, and one monthly income line; the safe figure is `Facts.SAFE_TO_SPEND_CENTS`.
    Invented, round, and nothing here is a real account."""
    from finance.models import BalanceSnapshot, FinanceAccount, FinancePolicy, IncomePlan

    checking = FinanceAccount.objects.create(
        id=rid("fixture checking"),
        household=household,
        key="us-checking",
        label="US checking",
        institution="Bank A",
        country="US",
        currency="USD",
        kind="depository",
        layer="liquid",
        source="plaid",
        last4="1000",
    )
    card = FinanceAccount.objects.create(
        id=rid("fixture card"),
        household=household,
        key="us-card",
        label="US card",
        institution="Bank A",
        country="US",
        currency="USD",
        kind="credit",
        layer="liquid",
        source="plaid",
        last4="7823",
    )
    yesterday = today - timedelta(days=1)
    BalanceSnapshot.objects.create(
        household=household,
        account=checking,
        as_of=yesterday,
        amount_cents=Facts.CHECKING_CENTS,
        currency="USD",
        source="plaid",
        evidence="fixture",
    )
    BalanceSnapshot.objects.create(
        household=household,
        account=card,
        as_of=yesterday,
        amount_cents=-Facts.CARD_OWED_CENTS,
        currency="USD",
        source="plaid",
        evidence="fixture",
        pending_cents=-Facts.CARD_PENDING_CENTS,
        pending_count=1,
    )
    # Due on today's day of the month, before the pay day twelve days on. The day is capped at 28 so
    # every month has it; on the 29th to 31st the bill is next month's, past the pay day, so the
    # figure is `Facts.SAFE_TO_SPEND_CENTS` plus the bill (the money cases accept both).
    FinancePolicy.objects.create(
        id=rid("fixture policy"),
        household=household,
        currency="USD",
        topup_checking=checking,
        topup_card=card,
        fixed_bills=[
            {
                "label": Facts.BILL_LABEL,
                "amount_cents": Facts.BILL_CENTS,
                "day": min(today.day, 28),
            }
        ],
    )
    IncomePlan.objects.create(
        id=rid("fixture income"),
        household=household,
        key="paycheck",
        label="Paycheck",
        amount_cents=Facts.INCOME_CENTS,
        currency="USD",
        cadence="monthly",
        start_on=today + timedelta(days=12),
        confidence="confirmed",
        account=checking,
    )
