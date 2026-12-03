"""Sprint 3b T7 census: the engine tools that replace the phone's `watch` voice tool
(`agents/legion/watch_twins.py`). They call the same `watches.service` the REST routes and the
Watches screen call; the registry stays the one rule for what a watch may be.

Every merchant, company and amount is made up.
"""

from __future__ import annotations

import pytest

from agents.evals.runner import member_request
from agents.legion import watch_twins as wt
from agents.legion.twins import TWINS
from watches import service
from watches.models import KINDS, SOURCE_VOICE, Watch
from watches.registry import REGISTRY

pytestmark = pytest.mark.django_db


@pytest.fixture
def req(household_user):
    return member_request(household_user)


def test_the_four_tools_are_twins_with_one_read_and_three_writes():
    assert [t.name for t in wt.WATCH_TOOLS] == [
        "list_watches",
        "set_watch",
        "pause_watch",
        "remove_watch",
    ]
    assert all(TWINS[t.name] is t for t in wt.WATCH_TOOLS)
    assert {t.name for t in wt.WATCH_TOOLS if not t.writes} == {"list_watches"}


def test_set_watch_takes_the_registrys_kinds_and_every_param_once_by_name():
    props = wt.SET_WATCH.input_schema["properties"]
    assert props["kind"]["enum"] == list(KINDS)
    every = {p.name for kind in REGISTRY.values() for p in kind.params}
    assert every <= set(props)
    assert props["companies"]["type"] == "array" and props["amount_cents"]["type"] == "integer"
    # Every kind's own words reach the model, so a new kind needs no edit to the description.
    assert all(kind in wt.SET_WATCH.description for kind in KINDS)


def test_a_charge_watch_is_set_as_a_voice_watch_and_says_where_it_lives(req):
    out = wt.SET_WATCH.handler(
        req, {"kind": "charge_over", "amount_cents": 25000, "merchant": "Test Hardware"}
    )
    assert not out.is_error and out.text.startswith("Watch set on the engine:")
    row = Watch.objects.get(pk=out.structured["id"])
    assert row.kind == "charge_over" and row.source == SOURCE_VOICE
    assert row.params["amount_cents"] == 25000 and row.params["merchant"] == "Test Hardware"


def test_a_money_watch_with_no_amount_is_refused_in_words_and_writes_nothing(req):
    before = Watch.objects.count()
    out = wt.SET_WATCH.handler(req, {"kind": "charge_over", "merchant": "Test Hardware"})
    assert out.is_error and "amount_cents" in out.text
    assert Watch.objects.count() == before


def test_a_param_the_kind_does_not_take_is_refused_naming_what_it_does_take(req):
    out = wt.SET_WATCH.handler(req, {"kind": "canvas_due", "amount_cents": 100})
    assert out.is_error and "takes" in out.text and "amount_cents" in out.text


def test_a_missing_kind_and_an_unknown_kind_write_nothing(req):
    before = Watch.objects.count()
    assert wt.SET_WATCH.handler(req, {}).is_error
    unknown = wt.SET_WATCH.handler(req, {"kind": "paycheck_soon"})
    assert unknown.is_error and "not a kind of watch" in unknown.text
    assert Watch.objects.count() == before


def test_a_reply_watch_is_stored_and_says_the_phone_checks_it(req):
    out = wt.SET_WATCH.handler(req, {"kind": "mail_reply", "companies": ["Acme Test", "Globex"]})
    assert not out.is_error
    assert "phone checks" in out.text and "do not promise it will fire" in out.text
    assert Watch.objects.get(pk=out.structured["id"]).params["companies"] == ["Acme Test", "Globex"]


def test_a_one_shot_watch_says_it_fires_once(req):
    out = wt.SET_WATCH.handler(
        req, {"kind": "deposit_over", "amount_cents": 100000, "repeat": False}
    )
    assert "fires once" in out.text


def test_list_watches_seeds_the_built_ins_and_names_each_id_and_status(req):
    out = wt.LIST_WATCHES.handler(req, {})
    items = out.structured["watches"]
    assert items and all({"id", "watch", "status"} <= set(i) for i in items)
    assert any(i.get("built_in") for i in items)
    assert "pause_watch or remove_watch" in out.text


def test_pause_then_resume_by_id(req):
    made = wt.SET_WATCH.handler(req, {"kind": "grade_posted"}).structured["id"]
    paused = wt.PAUSE_WATCH.handler(req, {"id": made})
    assert paused.text.startswith("Paused:") and Watch.objects.get(pk=made).paused
    resumed = wt.PAUSE_WATCH.handler(req, {"id": made, "paused": False})
    assert resumed.text.startswith("Resumed:") and not Watch.objects.get(pk=made).paused


def test_remove_deletes_a_watch_he_set_and_only_pauses_a_built_in(req):
    made = wt.SET_WATCH.handler(req, {"kind": "grade_posted"}).structured["id"]
    gone = wt.REMOVE_WATCH.handler(req, {"id": made})
    assert gone.text.startswith("Stopped watching:") and not service.mine(req).filter(pk=made)
    builtin = service.listing(req)[0]
    assert builtin.builtin
    kept = wt.REMOVE_WATCH.handler(req, {"id": str(builtin.id)})
    assert kept.structured["paused_not_removed"] is True and "built in" in kept.text
    assert service.mine(req).filter(pk=builtin.id).first().paused


def test_a_missing_id_and_an_unknown_id_change_nothing(req):
    assert wt.PAUSE_WATCH.handler(req, {}).is_error
    assert wt.REMOVE_WATCH.handler(req, {"id": "my balance watch"}).text == wt.NEED_ID
    gone = wt.REMOVE_WATCH.handler(req, {"id": "00000000-0000-0000-0000-000000000001"})
    assert gone.is_error and "No such watch" in gone.text


def test_a_caller_the_service_refuses_gets_the_refusal_and_nothing_is_read_or_written(
    req, monkeypatch
):
    monkeypatch.setattr(service, "refusal", lambda request: service.DEMO_REFUSAL)
    before = Watch.objects.count()
    for tool, args in (
        (wt.LIST_WATCHES, {}),
        (wt.SET_WATCH, {"kind": "grade_posted"}),
        (wt.PAUSE_WATCH, {"id": "x"}),
        (wt.REMOVE_WATCH, {"id": "x"}),
    ):
        out = tool.handler(req, args)
        assert out.is_error and out.text == service.DEMO_REFUSAL
    assert Watch.objects.count() == before
