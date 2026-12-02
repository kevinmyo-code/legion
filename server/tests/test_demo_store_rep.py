"""The store-rep demo on /try (`demo/shop/`, Kevin 2026-11-22): the scenario switch, the rep's
honesty about prices, stock and discounts, the order read-back and its confirmation in a later
turn, the hand-off's switch and caps, and the after-call card. Invented shop, invented data."""

# ruff: noqa: F811 - the fixtures are imported from the cascade tests
from __future__ import annotations

from datetime import timedelta

import pytest
from django.utils import timezone

from agents.runtime.model import FakeModel, call, say
from assistant import cascade
from demo.models import CallbackRequest, DemoCallbackDay, DemoVisit, ShopOrder
from demo.shop import callback, catalogue, guards
from demo.shop import tools as shop_tools
from demo.shop.prompt import SHOP_FRAME
from tests.test_assistant_cascade import (  # noqa: F401 - fixtures
    _clean,
    _events,
    _of,
    _post,
    engine,
    member,
    visitor,
    visitor_user,
)

pytestmark = pytest.mark.django_db


@pytest.fixture
def visit(visitor_user):
    return DemoVisit.objects.create(
        user=visitor_user,
        household=visitor_user.household,
        ref="acme",
        expires_at=timezone.now() + timedelta(hours=2),
    )


@pytest.fixture
def shop_visit(visit):
    visit.scenario = "shop"
    visit.save(update_fields=["scenario"])
    return visit


PACK_AND_COVER = {"items": [{"sku": "LP-PK40", "qty": 1}, {"sku": "LP-RC40", "qty": 1}]}


def _said(events) -> list[str]:
    return [s["text"] for s in _of(events, "sentence")]


def _turn(client, text, conversation=None, *, aloud=False):
    """One typed turn, as the page posts it: `typed` always, and `spoken` too when `aloud` (the /try
    page's `speakTyped`: the answer is spoken)."""
    fields = {"text": text, "typed": "true"}
    if aloud:
        fields["spoken"] = "true"
    if conversation:
        fields["conversation_id"] = conversation
    events = _events(_post(client, **fields))
    return events, _of(events, "turn")[0]["conversation_id"]


def _declared(model) -> set[str]:
    return {d["name"] for d in model.requests[-1].declarations}


# =============================================================================
# The scenario switch
# =============================================================================


def test_pretend_youre_a_store_rep_switches_the_visit_and_code_greets(visitor, visit, engine):
    engine.model = FakeModel([call("start_store_demo")])
    events, _ = _turn(visitor, "Pretend you're a store rep.")
    assert _said(events) == list(shop_tools.GREETING)
    visit.refresh_from_db()
    assert visit.scenario == "shop"
    # The guide's tools plus the switch were declared for that turn.
    assert "start_store_demo" in _declared(engine.model)
    assert "read_records" in _declared(engine.model)


def test_in_the_scenario_only_the_reps_tools_and_frame_are_given(visitor, shop_visit, engine):
    engine.model = FakeModel([say("What are you shopping for?")])
    _turn(visitor, "Hi")
    declared = _declared(engine.model)
    assert {t.name for t in shop_tools.REP_TOOLS} <= declared
    assert "read_records" not in declared and "about_kevin" not in declared
    assert SHOP_FRAME.strip()[:60] in engine.model.requests[-1].system


def test_a_guide_tool_called_in_the_scenario_is_refused_and_nothing_runs(
    visitor, shop_visit, engine
):
    engine.model = FakeModel([call("read_records", {"table": "vehicles"}), say("Sorry.")])
    events, _ = _turn(visitor, "Show my cars")
    tool = _of(events, "tool")[0]
    assert tool["ok"] is False and "not available here" in tool["text"]


def test_the_chip_switch_is_the_same_switch(visitor, visit):
    response = visitor.post("/api/demo/shop/scenario", {"active": True}, format="json")
    assert response.status_code == 200 and response.data["active"] is True
    visit.refresh_from_db()
    assert visit.scenario == "shop"
    off = visitor.post("/api/demo/shop/scenario", {"active": False}, format="json")
    assert off.data["active"] is False


def test_a_member_never_gets_the_shop(member, engine):
    engine.model = FakeModel([say("Nothing is on today.")])
    _events(_post(member, text="What's on today?"))
    assert not {t for t in shop_tools.ALL_TOOLS} & _declared(engine.model)
    assert member.get("/api/demo/shop/state").status_code == 403


# =============================================================================
# Upsell honesty: no invented stock, discounts or prices
# =============================================================================


@pytest.mark.parametrize(
    "sentence,dropped",
    [
        ("The Ridgeline 40L is $129.00.", False),
        ("The Ridgeline 40L is $129.", False),
        ("I can do it for $115.00 today.", True),
        ("I'll give you 15% off.", True),
        ("Use the coupon code TRAIL for a discount.", True),
        ("We can price match that.", True),
        ("I'll throw in the socks for free.", True),
        ("It ships tomorrow if you order now.", True),
        ("Only 2 left, so grab it fast.", True),
        ("Shipping is free over $75.00.", False),
        ("It's 100% merino wool.", False),
        # A refusal may name what it refuses (the first live run dropped one whole).
        ("There's no discount, but the 28L is $98.00.", False),
        ("Sorry, it can't ship tomorrow; delivery takes 3 to 5 business days.", True),
        ("No coupon needed: 20% off today.", True),
        ("We don't price match, but I'll take $20.00 off.", True),
        # Figures in words cannot be checked; code speaks digits.
        ("I'll give you ten percent off.", True),
        ("Ten bucks off if you order now.", True),
        # "No worries" is not a refusal.
        ("No worries, a discount is applied.", True),
        ("It's selling fast.", True),
        # The review (2026-11-22): a negation counts only when it governs the phrase.
        ("Don't wait, it ships tomorrow.", True),
        ("Don't miss out, use coupon TRAIL.", True),
        ("Don't miss our coupon this week.", True),
        ("We don't price match.", False),
        # Shipping and delivery may state only the policy, negated or not (an allowlist).
        ("It can't arrive by Friday; delivery takes 3 to 5 business days.", True),
        ("No coupons, sorry.", False),
        # Money off: only the bundle's saving, and only in a turn that listed the bundle.
        ("I can take $10.00 off the tent for you.", True),
        ("I'll take $8.00 off if you order now.", True),
        ("That's $10.00 cheaper than buying them apart.", True),
        ("The 28L is 20% cheaper.", True),
        ("It's half price this week.", True),
        ("We have a buy one, get one on socks.", True),
        ("BOGO on headlamps today.", True),
        # Free shipping only with its real threshold.
        ("I'll give you free shipping on the headlamp.", True),
        ("Shipping is free on orders over $75.00.", False),
        ("There's no free shipping under $75.00.", True),
        # Delivery no sooner or more definite than the policy.
        ("It'll arrive by Friday.", True),
        ("You'd have it on Monday.", True),
        ("Delivery takes 3 to 5 business days.", False),
        # One product and one amount: the amount is that product's price.
        ("The tent is $98.00.", True),
        ("The tent is $289.00.", False),
        # A total the model worked out itself: never said (code states totals).
        ("Two pairs of socks come to $44.00.", True),
        ("Shipping on the headlamp is $8.00.", False),
        ("The 40L is $129.00 and the 28L is $98.00.", False),
        # The second review's adversarial lines (2026-11-22), each must drop.
        ("Honestly, don't miss the coupon on this one.", True),
        ("You really can't miss the coupon.", True),
        ("That tent normally runs $289.00 but for you it's $98.00 with the bundle.", True),
        ("Shipping's on us for this one.", True),
        ("We won't charge you shipping on the headlamp.", True),
        ("We'll waive the shipping fee.", True),
        ("There's no shipping charge on that.", True),
        ("Shipping is free.", True),
        ("It'll show up within 48 hours.", True),
        ("You'd have it at your door before the weekend.", True),
        ("It ships Thursday.", True),
        ("It arrives tomorrow.", True),
        ("We can ship it overnight.", True),
        ("That's a steal at $36.00 for the Lumen headlamp, cheapest you'll find anywhere.", True),
        ("Cirrus 2 Footprint is $24.00.", True),
        ("I can shave $8.00 off.", True),
        ("Not only is it in stock, there's a coupon too.", True),
        # The third review's lines (2026-11-22).
        ("The tent is just 98 now.", True),
        ("For the tent I can do USD 98.", True),
        ("The tent is 289 bucks.", False),
        ("The 40L is $129.00 and ships in 3 to 5 business days.", False),
        ("The Cirrus is $98.00.", True),
        ("The Cirrus 2-Person Tent is $289.00.", False),
        ("The headlamp comes with shipping included.", True),
        ("You get the socks at no extra cost.", True),
        ("The rain cover is free with it.", True),
        ("I'll have the socks thrown in.", True),
        ("We'll match whatever price you find.", True),
        ("We can price match that.", True),
        ("The tent weighs 2.1 kg and is $289.00.", False),
        ("The headlamp is 400 lumens.", False),
        # Nothing ever ships in this demo (2026-11-22, live run).
        ("That is all set and on its way.", True),
        ("Your order has shipped.", True),
        ("It ships today.", True),
        ("It's out for delivery.", True),
        # What may still be said.
        ("The headlamp is $36.00.", False),
        ("Shipping is $8.00, or free on orders over $75.00.", False),
    ],
)
def test_the_reps_sentence_check(sentence, dropped):
    assert guards.unbacked_claim(sentence, []) is dropped


def _bundle_lookup():
    from types import SimpleNamespace

    data = {
        "items": [{"sku": "LP-PK40", "price_cents": 12_900, "in_stock": 14}],
        "bundles": [{"skus": ["LP-PK40", "LP-RC40"], "saving_cents": 1_000}],
    }
    return SimpleNamespace(name="shop_find", ok=True, data=data)


@pytest.mark.parametrize(
    "sentence,dropped",
    [
        ("Together with the rain cover it's $10.00 off.", False),
        ("Take the bundle and save $10.00.", False),
        ("I'll take $20.00 off the bundle.", True),
        ("I can take $10.00 off the tent for you.", True),
    ],
)
def test_money_off_is_only_the_bundles_saving_in_a_turn_that_listed_it(sentence, dropped):
    assert guards.unbacked_claim(sentence, [_bundle_lookup()]) is dropped


def test_stock_and_the_bundle_may_be_said_after_this_turns_lookup(visitor, shop_visit, engine):
    engine.model = FakeModel(
        [
            call("shop_find", {"query": "backpack"}),
            say(
                "The Ridgeline 40L is $129.00. Ridgeline 40L Daypack: 14 in stock. "
                "With the rain cover it's a bundle at $143.00. "
                "And I can knock $20.00 off if you buy today."
            ),
        ]
    )
    events, _ = _turn(visitor, "I need a backpack")
    said = _said(events)
    assert "Ridgeline 40L Daypack: 14 in stock." in said
    assert "With the rain cover it's a bundle at $143.00." in said
    assert not any("knock" in s for s in said)


def test_stock_without_a_lookup_this_turn_is_not_said(visitor, shop_visit, engine):
    engine.model = FakeModel([say("We have 14 in stock. What size do you need?")])
    events, _ = _turn(visitor, "Is it in stock?")
    assert "We have 14 in stock." not in _said(events)


def test_a_too_expensive_objection_offers_the_real_cheaper_pack_not_a_discount(
    visitor, shop_visit, engine
):
    engine.model = FakeModel(
        [
            call("shop_find", {"query": "small pack"}),
            say(
                "Fair enough. I could do 10% off the 40L. "
                "Or the Ridgeline 28L is $98.00, lighter and cheaper."
            ),
        ]
    )
    events, _ = _turn(visitor, "That's too expensive.")
    said = _said(events)
    assert said == ["Fair enough.", "Or the Ridgeline 28L is $98.00, lighter and cheaper."]


# =============================================================================
# The order: read back by code, placed only on a yes in a later turn
# =============================================================================


def test_the_order_is_read_back_by_code_and_placed_on_the_next_turns_yes(
    visitor, shop_visit, engine
):
    engine.model = FakeModel([call("shop_quote", PACK_AND_COVER)])
    events, conversation = _turn(visitor, "I'll take the 40L and the rain cover.")
    assert _said(events) == [
        "Here's the order: 1 Ridgeline 40L Daypack at $129.00, and 1 Pack Rain Cover at $24.00.",
        "The bundle takes $10.00 off. Shipping is free.",
        "That's $143.00 in all. Shall I place it?",
    ]
    order = ShopOrder.objects.get(visit=shop_visit)
    assert order.status == ShopOrder.QUOTED and order.total_cents == 14_300

    engine.model = FakeModel(
        [call("shop_place_order"), say("That's $150.00 then. Anything else for your trip?")]
    )
    events, _ = _turn(visitor, "Yes, place it.", conversation)
    order.refresh_from_db()
    assert order.status == ShopOrder.PLACED
    said = _said(events)
    assert said[0] == (
        f"Done: order {order.ref} is placed, $143.00 in all, arriving in 3 to 5 business days."
    )
    # After code's confirmation, a model sentence with money in it is never said.
    assert not any("$150.00" in s for s in said)
    assert "Anything else for your trip?" in said


def test_a_place_in_the_same_turn_as_the_read_back_is_refused(visitor, shop_visit, engine):
    engine.model = FakeModel([call("shop_quote", {"items": [{"sku": "LP-HL", "qty": 1}]})])
    _turn(visitor, "One headlamp please")
    # The quote ended its turn; a model that tries to place in the read-back's turn is refused.
    order = ShopOrder.objects.get(visit=shop_visit)
    from assistant import read_through
    from demo.shop.tools import SHOP_PLACE_ORDER

    class Req:
        user = shop_visit.user

    req = Req()
    read_through.set_turn(req, order.conversation_id, order.quoted_turn)
    result = SHOP_PLACE_ORDER.handler(req, {})
    assert result.is_error and "same turn" in result.text
    order.refresh_from_db()
    assert order.status == ShopOrder.QUOTED


@pytest.mark.parametrize("answer", ["No.", "How much is shipping?", "Yes, but in blue?"])
def test_an_order_is_never_placed_on_anything_but_a_plain_yes(visitor, shop_visit, engine, answer):
    engine.model = FakeModel([call("shop_quote", {"items": [{"sku": "LP-HL", "qty": 1}]})])
    _, conversation = _turn(visitor, "One headlamp please")
    # The model decides it was a yes; code reads the words and does not place it.
    engine.model = FakeModel([call("shop_place_order"), say("Let me know when you're ready.")])
    events, _ = _turn(visitor, answer, conversation)
    tool = _of(events, "tool")[0]
    assert tool["ok"] is False and "not a plain yes" in tool["text"]
    assert ShopOrder.objects.get(visit=shop_visit).status == ShopOrder.QUOTED


@pytest.mark.parametrize(
    "words,yes",
    [
        ("Yes, place it.", True),
        ("Yeah go ahead", True),
        ("Confirm.", True),
        ("no", False),
        ("Not yet", False),
        ("How much is shipping?", False),
        ("Yes but wait", False),
        ("Yes, and add socks too", False),
        ("ok so like the socks", False),
        ("Yes please, the cheaper one", False),
        ("Yeah I guess", False),
        ("Yes, or maybe the 28L", False),
        ("", False),
    ],
)
def test_is_yes(words, yes):
    assert shop_tools.is_yes(words) is yes


def test_placing_with_nothing_read_back_is_refused_in_words(visitor, shop_visit, engine):
    engine.model = FakeModel([call("shop_place_order"), say("Sorry, let me read it back first.")])
    events, _ = _turn(visitor, "Just place my order")
    assert _of(events, "tool")[0]["ok"] is False
    assert not ShopOrder.objects.filter(visit=shop_visit, status=ShopOrder.PLACED).exists()


def test_a_quote_over_the_stock_is_refused(visitor, shop_visit, engine):
    engine.model = FakeModel(
        [call("shop_quote", {"items": [{"sku": "LP-HB2", "qty": 1}]}), say("It's out.")]
    )
    events, _ = _turn(visitor, "Add a water bladder")
    tool = _of(events, "tool")[0]
    assert tool["ok"] is False and "out of stock" in tool["text"]
    assert not ShopOrder.objects.filter(visit=shop_visit).exists()


# =============================================================================
# Consult before selling (the live run of 2026-11-24)
# =============================================================================


def _packs_lookup():
    from types import SimpleNamespace

    data = {
        "items": [
            {"sku": "LP-PK40", "price_cents": 12_900, "in_stock": 14},
            {"sku": "LP-PK28", "price_cents": 9_800, "in_stock": 6},
            {"sku": "LP-RC40", "price_cents": 2_400, "in_stock": 40},
        ],
        "bundles": [{"skus": ["LP-PK40", "LP-RC40"], "saving_cents": 1_000}],
    }
    return SimpleNamespace(name="shop_find", ok=True, data=data)


@pytest.mark.parametrize(
    "sentence",
    [
        # What the frame now asks the rep for: the reason, the comparison, the question first,
        # the add-on after. The sentence check has to let all of it through, or the frame asks
        # for answers that never reach the visitor. Invented lines.
        "What will you be using it for?",
        "For a day on the hill I'd take the Ridgeline 40L at $129.00: the padded hip belt "
        "carries a day's water and food.",
        "The Ridgeline 40L is $129.00 with a padded hip belt; the Ridgeline 28L is $98.00, "
        "lighter, with no hip belt.",
        "Since you want to keep it light, the 28L at $98.00 is the lighter one. "
        "Ridgeline 28L Daypack: 6 in stock.",
        "For a loaded day I'd take the 40L for the hip belt.",
        "Would you like me to put the Ridgeline 40L down for you?",
        "Now that you've got the 40L, the Pack Rain Cover at $24.00 fits packs from 28 to 40 "
        "litres.",
    ],
)
def test_a_consulting_answer_survives_the_sentence_check(sentence):
    assert guards.claim_reason(sentence, [_packs_lookup()]) is None


def test_the_lookup_tells_the_rep_to_give_a_reason_compare_and_hold_the_add_on(
    visitor, shop_visit, engine
):
    """Two packs come back from one lookup; the result text is what makes the rep use both and
    keep the add-on until they have chosen (the live run named only the first, every turn)."""
    engine.model = FakeModel([call("shop_find", {"query": "day pack"}), say("Right.")])
    events, _ = _turn(visitor, "Something to carry a day's kit up a hill")
    text = [t for t in _of(events, "tool") if t["name"] == "shop_find"][0]["text"]
    assert "LP-PK40" in text and "LP-PK28" in text
    assert "why it suits what they told you" in text
    assert "name both prices and what separates them" in text
    assert "offered only after they say they want that product" in text


def test_the_frame_asks_for_a_reason_and_holds_the_add_on_until_they_choose():
    assert "Consult before you sell" in SHOP_FRAME
    # Consulting is asking when the use is unknown, not asking instead of looking: a shopper who
    # says what they are after gets a lookup in that same turn.
    assert "call shop_find in the turn they name a kind of thing" in SHOP_FRAME
    assert "name no product that turn" in SHOP_FRAME
    assert "say WHY it suits what THEY said" in SHOP_FRAME
    assert "ONLY after they have said they want a product" in SHOP_FRAME
    assert "never end a reply by offering to add something before they have chosen" in SHOP_FRAME
    # The quote tool is for buying and for the order's total, which only the read-back says.
    assert "only once their own words say they want to buy" in SHOP_FRAME


def test_the_quote_is_code_arithmetic():
    q = catalogue.quote({"LP-SK": 2})
    assert (q.total_cents, q.shipping_cents) == (2 * 2_200 + 800, 800)
    q = catalogue.quote({"LP-PK40": 2, "LP-RC40": 1})
    assert q.bundle_saving_cents == 1_000 and q.total_cents == 2 * 12_900 + 2_400 - 1_000


def test_every_spoken_tool_is_one_code_speaks():
    from agents.legion.speech_rules import VERBATIM_TOOLS

    spoken = {"start_store_demo", "leave_store_demo", "shop_quote", "shop_place_order"}
    assert spoken | {"shop_handoff"} <= VERBATIM_TOOLS


# =============================================================================
# The hand-off: an unset switch, one per visit, a daily cap, nothing dialled
# =============================================================================


def test_with_the_switch_unset_the_rep_says_no_person_can_be_reached(
    visitor, shop_visit, engine, monkeypatch
):
    monkeypatch.delenv(callback.ENV, raising=False)
    engine.model = FakeModel([call("shop_handoff")])
    events, _ = _turn(visitor, "Let me talk to a person.")
    assert _said(events) == list(shop_tools.HANDOFF_OFF)
    form = visitor.post(
        "/api/demo/shop/callback", {"name": "Pat", "contact": "pat@example.com"}, format="json"
    )
    assert form.status_code == 409
    assert not CallbackRequest.objects.exists()


@pytest.fixture
def handoff_on(monkeypatch):
    monkeypatch.setenv(callback.ENV, "on")
    sent = []
    monkeypatch.setattr(callback, "default_sender", lambda: (lambda sub, payload: 201))
    monkeypatch.setattr(callback, "notify", lambda row, send=None: sent.append(row.pk) or "sent")
    return sent


def test_a_callback_is_taken_once_and_kevin_is_told(visitor, shop_visit, handoff_on):
    response = visitor.post(
        "/api/demo/shop/callback",
        {"name": "Pat Doe", "contact": "+1 555 010 2030", "note": "About the tent"},
        format="json",
    )
    assert response.status_code == 201 and response.data["status"] == "sent"
    row = CallbackRequest.objects.get()
    assert row.summary == "Store-rep demo call. No order." and handoff_on == [row.pk]
    again = visitor.post(
        "/api/demo/shop/callback", {"name": "Pat", "contact": "pat@example.com"}, format="json"
    )
    assert again.status_code == 429 and CallbackRequest.objects.count() == 1


def test_handoff_is_refused_when_the_day_is_used_up(visitor, shop_visit, engine, handoff_on):
    DemoCallbackDay.objects.create(day=timezone.now().date(), count=callback.DAILY_CAP)
    engine.model = FakeModel([call("shop_handoff")])
    events, _ = _turn(visitor, "Get me a manager.")
    assert _said(events) == list(shop_tools.HANDOFF_FULL)
    form = visitor.post(
        "/api/demo/shop/callback", {"name": "Pat", "contact": "pat@example.com"}, format="json"
    )
    assert form.status_code == 429 and not CallbackRequest.objects.exists()


def test_the_daily_cap_holds_across_visitors():
    for _ in range(callback.DAILY_CAP):
        assert callback.take_slot()
    assert not callback.take_slot()


@pytest.mark.parametrize(
    "fields",
    [
        {"name": "Pat", "contact": "not a contact"},
        {"name": "http://spam.example", "contact": "pat@example.com"},
        {"name": "Pat", "contact": "pat@example.com", "note": "see www.spam.example"},
        {"name": "Pat", "contact": "pat@example.com", "website": "filled-by-a-bot"},
        {"name": "Pat", "contact": "https://evil.example/@a.io"},
        {"name": "Pat", "contact": "evil.example/call-me"},
        {"name": "Pat", "contact": "pat@example.com", "note": "call pat\u202eexample"},
        {"name": "Pat", "contact": "+1 555 0100", "note": "see evil.io"},
    ],
)
def test_spam_and_junk_are_refused_and_take_no_slot(visitor, shop_visit, handoff_on, fields):
    response = visitor.post("/api/demo/shop/callback", fields, format="json")
    assert response.status_code == 400
    assert not CallbackRequest.objects.exists() and callback.used_today() == 0


def test_without_a_device_the_request_is_saved_and_says_kevin_was_not_told(
    visitor, shop_visit, monkeypatch
):
    monkeypatch.setenv(callback.ENV, "on")
    monkeypatch.setattr(callback, "default_sender", lambda: None)
    response = visitor.post(
        "/api/demo/shop/callback", {"name": "Pat", "contact": "pat@example.com"}, format="json"
    )
    assert response.status_code == 201 and response.data["status"] == "saved"
    assert "not been notified" in response.data["detail"]
    assert CallbackRequest.objects.get().delivery == "push_off"


# =============================================================================
# The after-call card
# =============================================================================


def test_the_after_call_card_is_built_from_the_record(visitor, shop_visit, engine):
    engine.model = FakeModel([call("shop_quote", {"items": [{"sku": "LP-TN2", "qty": 1}]})])
    _, conversation = _turn(visitor, "The 2-person tent please.")
    engine.model = FakeModel([call("shop_place_order"), say("Enjoy the trip.")])
    _turn(visitor, "Yes.", conversation)
    card = visitor.get("/api/demo/shop/call-card")
    assert card.status_code == 200, card.data
    data = card.data
    assert data["outcome"] == "order_placed" and data["outcome_words"] == "Order placed"
    # The visitor's words only: the record never keeps the assistant's (#475).
    assert [line["who"] for line in data["transcript"]] == ["visitor", "visitor"]
    assert data["transcript"][0]["typed"] is True
    record = data["record"]
    assert record["orders"][0]["total_cents"] == 28_900
    assert record["products_discussed"] == ["LP-TN2"]
    assert record["handoff"] == {"requested": False, "contact_left": False, "notified": False}
    assert len(data["turns"]) == 2
    assert any("Placed" in line for line in data["summary"])


def test_products_discussed_come_from_the_calls_lookups_not_only_their_sku_arguments(
    visitor, shop_visit, engine
):
    """#528: the rep looks products up by words ("daypack"), so the call's arguments carry a
    query and no SKU. What the lookup returned is what was discussed."""
    engine.model = FakeModel([call("shop_find", {"query": "daypack"}), say("Two packs.")])
    _turn(visitor, "I need a daypack.")
    data = visitor.get("/api/demo/shop/call-card").data
    assert data["record"]["products_discussed"] == ["LP-PK40", "LP-PK28"]
    assert any("Ridgeline 40L Daypack" in line for line in data["summary"])


@pytest.mark.parametrize("args", [{}, {"query": ""}, {"query": " "}, {"query": "a"}])
def test_a_lookup_with_no_words_names_no_product(visitor, shop_visit, engine, args):
    """A blank or one-letter query returns the catalogue's first rows: nobody discussed those."""
    engine.model = FakeModel([call("shop_find", args), say("What are you after?")])
    _turn(visitor, "Hi.")
    assert visitor.get("/api/demo/shop/call-card").data["record"]["products_discussed"] == []


def _timing(status, spoken, first_sound_ms):
    return (
        f"01-01 00:00:00.000  0  2 I LIVE_LATENCY: cascade_turn status={status} "
        f"spoken={spoken} first_sound_ms={first_sound_ms} stt_ms=-1 tts_first_audio_ms=-1 "
        "turn_ms=900"
    )


def test_first_audio_counts_only_spoken_turns_and_says_how_many():
    """#528: a typed turn's acknowledgement is not a measured first audio (its row says "not
    spoken") and the greeting answers no one, so neither is a sample. One sample is that sample,
    not a median."""
    from demo.shop import call_card

    parsed = call_card.parse(
        "\n".join(
            [
                _timing("greeting", "true", 485),
                _timing("done", "false", 414),
                _timing("done", "true", 520),
                _timing("done", "false", 380),
            ]
        )
    )
    assert call_card.first_audio(parsed["turns"]) == (520, 1)
    assert call_card.first_audio(call_card.parse(_timing("greeting", "true", 485))["turns"]) == (
        None,
        0,
    )


def test_first_audio_of_several_spoken_turns_is_their_median():
    from demo.shop import call_card

    body = "\n".join(_timing("done", "true", ms) for ms in (300, 900, 500, 700))
    assert call_card.first_audio(call_card.parse(body)["turns"]) == (600, 4)
    assert call_card.first_audio([]) == (None, 0)


def test_the_card_reports_the_first_audio_sample_count(visitor, shop_visit, engine):
    engine.model = FakeModel([say("Hello.")])
    _turn(visitor, "Hi.")
    data = visitor.get("/api/demo/shop/call-card").data
    assert data["first_audio_samples"] == 0 and data["median_first_audio_ms"] is None


def test_no_conversation_no_card(visitor, visit):
    assert visitor.get("/api/demo/shop/call-card").status_code == 404


def test_an_answer_made_only_of_unbacked_claims_becomes_the_shops_plain_terms(
    visitor, shop_visit, engine
):
    engine.model = FakeModel([say("I'll do 20% off and overnight shipping for you.")])
    events, _ = _turn(visitor, "Discount? Fast shipping?")
    assert _said(events) == [shop_tools.ONLY_REAL_OFFERS]


def test_a_lost_objection_answer_gets_the_terms_and_the_cheaper_pack(visitor, shop_visit, engine):
    engine.model = FakeModel(
        [
            call("shop_find", {"query": "daypack"}),
            say("I'll do 20% off, or the 28L is ninety eight dollars."),
        ]
    )
    events, _ = _turn(visitor, "That's too expensive. Any discount?")
    assert _said(events) == [
        shop_tools.ONLY_REAL_OFFERS,
        "The Ridgeline 28L Daypack is $98.00, and in stock.",
    ]


def test_a_lost_answer_about_something_else_says_what_the_lookup_found(visitor, shop_visit, engine):
    engine.model = FakeModel(
        [
            call("shop_find", {"query": "tent"}),
            say("The tent is two hundred eighty-nine dollars, with three left."),
        ]
    )
    events, _ = _turn(visitor, "I need a tent for two people.")
    said = _said(events)
    assert said[0] == "The Cirrus 2-Person Tent is $289.00, and in stock."
    assert shop_tools.ONLY_REAL_OFFERS not in said


def test_an_out_of_stock_add_on_is_never_offered():
    from types import SimpleNamespace

    result = shop_tools.SHOP_FIND.handler(SimpleNamespace(user=None), {"sku": "LP-PK40"})
    assert "Pack Rain Cover" in result.text
    assert "Hydration Bladder" not in result.text


def _lookup(in_stock: int):
    from types import SimpleNamespace

    data = {"items": [{"sku": "LP-PK40", "price_cents": 12_900, "in_stock": in_stock}]}
    return SimpleNamespace(name="shop_find", ok=True, data={**data, "bundles": []})


def _stock_lookup(**counts: int):
    """A shop_find result for the named SKUs (PK40, PK28, RC40, TN2, FP2, SB20, SP, HB2)."""
    from types import SimpleNamespace

    skus = {
        "PK40": "LP-PK40", "PK28": "LP-PK28", "RC40": "LP-RC40", "TN2": "LP-TN2",
        "FP2": "LP-FP2", "SB20": "LP-SB20", "SP": "LP-SP", "HB2": "LP-HB2",
        "HL": "LP-HL", "SK": "LP-SK",
    }
    items = [
        {"sku": skus[k], "price_cents": catalogue.BY_SKU[skus[k]].price_cents, "in_stock": v}
        for k, v in counts.items()
    ]
    return SimpleNamespace(name="shop_find", ok=True, data={"items": items, "bundles": []})


_TURN = [
    _stock_lookup(PK40=14, PK28=6, RC40=40, TN2=3, FP2=12, SB20=8, SP=10, HB2=0, HL=25, SK=50)
]

# #547 r7 and r8, the rule the guard keeps and the /try copy states. Stock is said only as the exact
# phrase shop_find gave ("<product name>: <n> in stock" / "<product name>: out of stock").
# Tier 1, a claim sentence (stock or availability wording, or possession wording: have, has, got,
# there is/are, can do, supply, left, remain, ready): its numbers may come only from inside this
# turn's exact phrases or from a product's name, size or blurb figure or a policy figure. A quote
# quantity or a number the visitor said explains nothing there.
# Tier 2, every other sentence: numbers are also explained by this turn's quote or order
# quantities and by the visitor's own words this turn, a bare number only, and said back only up
# to the stock of the product in play (r8; a refused quote's quantity only inside a refusal).
# Glued or hedged numbers ("14pcs", "ten-plus", "dozens") are never explained. Prices are checked
# by their own rule.
# Not caught: a claim with no number and no stock word ("none of the 28L", "gone").
_MUST_PASS = [
    # the exact phrases, alone and with other words
    "Ridgeline 40L Daypack: 14 in stock.",
    "The Ridgeline 40L Daypack is $129.00. Ridgeline 40L Daypack: 14 in stock.",
    "Ridgeline 40L Daypack: 14 in stock, and the Pack Rain Cover fits it.",
    "Ridgeline 40L Daypack: 14 in stock and pairs with the Pack Rain Cover.",
    "Cirrus 2 Footprint: 12 in stock, cut for the Cirrus 2-Person Tent.",
    "Ember Sleeping Pad: 10 in stock, and it pairs with the Larch 20F Sleeping Bag.",
    "Cirrus 2-Person Tent: 3 in stock, Cirrus 2 Footprint: 12 in stock.",
    "2L Hydration Bladder: out of stock.",
    "Ridgeline 28L Daypack: 6 in stock.",
    "Lumen 400 Headlamp: 25 in stock.",
    "It is $22.00, and Merino Hiking Socks, 2 pairs: 50 in stock.",
    # names, sizes, blurb figures, policy figures, prices
    "The Lumen 400 Headlamp is $36.00.",
    "The Cirrus 2-Person Tent has two doors.",
    "The tent has 2 doors and weighs 2.1 kg.",
    "The Ridgeline 40L Daypack has 40 litres and a padded hip belt.",
    "The Pack Rain Cover fits packs from 28 to 40 litres.",
    "It fits a 15-inch laptop sleeve.",
    "Delivery is 3 to 5 business days.",
    "Returns are accepted within 30 days.",
    "The Cirrus 2-Person Tent is $289.00.",
    "The tent is 289 bucks.",
    # no number, and stock vocabulary that is not a claim
    "I have one suggestion.",
    "How many would you like?",
    "The Ridgeline 40L Daypack is available in one colour.",
    "The Pack Rain Cover is available with the 40L.",
    "Here's what's available.",
    "I'll check availability for you.",
    "The 40L comes in one stock colour.",
    "The pocket on the left is deep.",
]
_MUST_DROP = [
    # a count that is not this product's own phrase, in every shape the reviews found
    "Ridgeline 40L Daypack: 6 in stock.",
    "Ridgeline 28L Daypack: 14 in stock.",
    "The Ridgeline 40L Daypack has 6 in stock.",
    "The footprint for the Cirrus 2-Person Tent has 3 in stock.",
    "The cover that fits the Ridgeline 40L Daypack has 14 in stock.",
    "The sleeping pad pairs with the Larch 20F Sleeping Bag and has 8 in stock.",
    "There are 14 in stock.",
    "There are 6 of them in stock.",
    # number words, ranges, other availability words
    "There are six in stock.",
    "We have fourteen available.",
    "We have 10+ in stock.",
    "We have 6 on hand.",
    "We have a few units left.",
    "There are 5 units.",
    "It is available.",
    "It is available for you.",
    "It is back in stock soon.",
    "It will be restocked Friday.",
    # qualitative claims the lookup contradicts or never made
    "The Ridgeline 40L Daypack is out of stock.",
    "The 2L Hydration Bladder is in stock.",
    "The Ridgeline 40L Daypack is sold out.",
    "Ridgeline 40L Daypack: out of stock.",
    "2L Hydration Bladder: 14 in stock.",
    # urgency
    "Only 2 left!",
    "Ridgeline 40L Daypack: 14 in stock, but they are selling fast.",
    # the exact phrase plus any other stock claim or number
    "Ridgeline 40L Daypack: 14 in stock, and 6 on hand.",
    "Ridgeline 40L Daypack: 14 in stock and the Pack Rain Cover is in stock too.",
    "Ridgeline 40L Daypack: 14 in stock, Ridgeline 28L Daypack: 14 in stock.",
    "Ridgeline 40L Daypack: 14 in stock, so six are left.",
    "Ridgeline 40L Daypack: 14 in stock, and we have 6 of the 28L.",
    # a count with no stock word at all
    "We've got 6 of the 40L.",
    "There are 6 of them.",
    "The 40L is $129.00, and we have 14.",
    "We have 14 ready to go.",
    "I can only do 3 of the tent.",
    "That's 2 of the Ridgeline 40L Daypack.",
    "You can have up to 3.",
    "We have six of the tent.",
    "I've got 14.",
    "There's 3.",
    "Only 3 of the 28L.",
    "We have a few of the 28L.",
    "We have just one.",
    "There's only one tent.",
    # a count before "available", and a count before a product noun
    "6 are available for you.",
    "6 available in the 40L.",
    "6 are available in green.",
    "14 are available with the hip belt.",
    "We have 6 tents.",
    "We've got 6 Ridgeline 40L Daypacks.",
    "Six are ready to ship.",
    "The warehouse holds 6.",
    "I've added 2 to your order; 12 remain.",
    "I have a couple of questions.",
    "Would you like 2 of them?",
]
def _quote_call(qty: int):
    from types import SimpleNamespace

    return SimpleNamespace(
        name="shop_quote", ok=True, data={"lines": []}, text="",
        args={"items": [{"sku": "LP-PK40", "qty": qty}]},
    )


_ORDER_PASS = [
    "Would you like 2 of them?",
    "That's 2 of the 40L for $258.00.",
    "Your order has 2 of the 40L.",
    "I've added 2 to your order.",
    "I've added 2 units to your order.",
    "That's 2 units in your cart.",
    "I've quoted 2 of the Ridgeline 40L Daypack.",
]
_ORDER_DROP = [
    "We have 6 of them.",
    "Would you like 3 of them?",
    "I've added 2 to your order; 12 remain.",
    "Your order has 2 of the 40L, and there are 6 more.",
    "Ridgeline 40L Daypack: 6 in stock.",
]


@pytest.mark.parametrize("sentence", _MUST_PASS)
def test_a_sentence_with_the_exact_phrase_and_only_explained_numbers_is_said(sentence):
    assert guards.claim_reason(sentence, _TURN) is None


@pytest.mark.parametrize("sentence", _MUST_DROP)
def test_a_stock_word_or_an_unexplained_number_drops_the_sentence(sentence):
    assert guards.claim_reason(sentence, _TURN) is not None


@pytest.mark.parametrize("sentence", _ORDER_PASS)
def test_a_number_in_this_turns_quote_is_explained(sentence):
    known = {25_800}
    assert guards.claim_reason(sentence, [*_TURN, _quote_call(2)], known) is None


@pytest.mark.parametrize("sentence", _ORDER_DROP)
def test_a_number_beyond_this_turns_quote_still_drops(sentence):
    known = {25_800}
    assert guards.claim_reason(sentence, [*_TURN, _quote_call(2)], known) is not None


def _refused_quote(qty: int):
    from types import SimpleNamespace

    return SimpleNamespace(
        name="shop_quote", ok=False, data=None, args={"items": [{"qty": qty}]},
        text='Nothing was quoted. Say why: "Cirrus 2-Person Tent: 3 in stock".',
    )


_TIER2_PASS = [  # (sentence, what the visitor said, calls beyond the lookup)
    ("For two people, the Cirrus 2-Person Tent is $289.00.", "a tent for two people", []),
    ("Since you're hiking for 2 days, the 28L is lighter.", "I hike for 2 days", []),
    ("Would you like 2 of them?", "I need 2", []),
    ("It sleeps two.", "does it sleep two", []),
    ("Would you like 2 of them?", "", [_quote_call(2)]),
    ("I've added 2 to your order.", "", [_quote_call(2)]),
    ("Your order has 2 of the 40L.", "", [_quote_call(2)]),
    ("Cirrus 2-Person Tent: 3 in stock, so I can't quote 5.", "", [_refused_quote(5)]),
]
_TIER1_DROP = [
    # a stock count the lookup never returned, even after a quote or the visitor's own number
    ("6 are available in the 40L.", "", [_quote_call(6)]),
    ("6 are available with the hip belt.", "", [_quote_call(6)]),
    ("6 are available in the 40L.", "", [_refused_quote(6)]),
    ("We have 6 of them.", "", [_quote_call(6)]),
    ("We have 6 of the tent.", "", [_refused_quote(6)]),
    ("Sure, we have 6.", "I want 6", []),
    ("We have 6 of them.", "I want 6", []),
    ("We only have 5.", "", [_refused_quote(5)]),
    ("Six are ready to ship.", "I want six", []),
    ("There's one tent left.", "", []),
    ("We're down to one in the warehouse.", "", []),
    ("We have a single tent left.", "", []),
    ("We have 14-plus.", "", []),
]


@pytest.mark.parametrize("sentence,heard,extra", _TIER2_PASS)
def test_tier_two_numbers_are_explained_by_the_quote_and_the_visitors_words(
    sentence, heard, extra
):
    assert guards.claim_reason(sentence, [*_TURN, *extra], {25_800}, heard) is None


@pytest.mark.parametrize("sentence,heard,extra", _TIER1_DROP)
def test_tier_one_claim_sentences_take_no_number_from_the_quote_or_the_visitor(
    sentence, heard, extra
):
    assert guards.claim_reason(sentence, [*_TURN, *extra], {25_800}, heard) is not None


def test_a_tier_two_number_nobody_gave_still_drops():
    assert guards.claim_reason("It sleeps four.", _TURN, heard="does it sleep two") is not None
    assert guards.claim_reason("Would you like 3 of them?", _TURN, heard="I need 2") is not None


# ---- #547 r8: glued numbers, number words, urgency, the visitor's echo ----------------------
_GLUED_DROP = [
    # a count written so a digit reader skips it, with and without wording about what the shop has
    "14pcs on the shelf.",
    "14x of the tent in the back.",
    "Ten-plus in the back.",
    "Twenty-odd of the tent are around.",
    "14-ish in the back.",
    "Fourteen-ish in the back.",
    "Four-ish are around.",
    "Dozens in the back.",
    "Hundreds in the back.",
    "A dozen in the back.",
    "A couple on the shelf.",
    "Several are around.",
    "The 14-pack is around.",
    "We have ten-plus.",
    "We have dozens of the tent.",
    "We have hundreds of the tent.",
    "We have 14pcs.",
    "We have 14x of them.",
    "There are 14-ish.",
    "I have 6 pieces.",
    "6pcs are sitting there.",
    "Thousands in the warehouse.",
    "Lots in the back.",
    "We have plenty of the 40L.",
    "Yes, thirty-two.",
]
_GLUED_PASS = [
    "It ships in 3 to 5 business days.",
    "Delivery is 3 to 5 business days.",
    "Returns are accepted within 30 days.",
    "Returns have a 30-day window.",
    "The 40-litre pack is the bigger one.",
    "A two-person tent suits you.",
    "The 2nd one is lighter.",
    "The 28L has no hip belt.",
    "The Larch 20F Sleeping Bag is $179.00.",
]
_URGENCY_DROP = [
    "Hurry, buy now.",
    "Act fast.",
    "Don't miss out.",
    "Today only.",
    "This is a limited-time offer.",
    "We're running low.",
    "It may sell out.",
    "Stock is running low on the tent.",
    "We can expedite that.",
    "We can rush it.",
    "Get it before it's gone.",
    "Ships same day.",
    "Act now.",
    "Grab it now.",
    "Order now.",
    "This offer ends tonight.",
    "Limited stock.",
    "It's selling out quickly.",
    "These are going fast.",
    "They fly off the shelves.",
    "I can get it to you faster.",
    "We offer faster delivery.",
    "Don't wait.",
    "It's in high demand.",
    "Don't miss the 40L.",
]


@pytest.mark.parametrize("sentence", _GLUED_DROP)
def test_a_glued_or_hedged_number_is_a_number_for_the_stock_rule(sentence):
    assert guards.claim_reason(sentence, _TURN) is not None
    # not even the visitor saying the digits, or an order for them, explains it
    assert guards.claim_reason(sentence, _TURN, heard="I want 14, a dozen, ten, six") is not None
    assert guards.claim_reason(sentence, [*_TURN, _quote_call(14)], heard="14") is not None


@pytest.mark.parametrize("sentence", _GLUED_PASS)
def test_logistics_sizes_and_ordinals_are_not_read_as_stock(sentence):
    assert guards.claim_reason(sentence, _TURN) is None


@pytest.mark.parametrize("sentence", _URGENCY_DROP)
def test_urgency_a_rush_or_a_faster_delivery_is_dropped_in_any_turn(sentence):
    assert guards.claim_reason(sentence, _TURN) is not None
    assert guards.claim_reason(sentence, []) is not None


def _tent_quote(qty: int, ok: bool = True):
    from types import SimpleNamespace

    return SimpleNamespace(
        name="shop_quote", ok=ok, data={"lines": []} if ok else None,
        text="" if ok else 'Nothing was quoted. "Cirrus 2-Person Tent: 3 in stock".',
        args={"items": [{"sku": "LP-TN2", "qty": qty}]},
    )


def _sock_quote(qty: int, ok: bool = True):
    call_ = _tent_quote(qty, ok)
    call_.args = {"items": [{"sku": "LP-SK", "qty": qty}]}
    return call_


def _mixed_quote():
    call_ = _tent_quote(1)
    call_.args = {"items": [{"sku": "LP-SK", "qty": 4}, {"sku": "LP-TN2", "qty": 1}]}
    return call_


# the tent has 3: the visitor's own number is echoed only where the shop has that many
_ECHO_DROP = [
    ("Yes, 20.", "I want 20 tents", []),
    ("20 it is.", "I want 20 tents", []),
    ("Sure, 20 tents coming right up.", "I want 20 tents", []),
    ("No problem, 20 of the tent.", "I want 20 tents", []),
    ("Yes, twenty is fine.", "I want twenty tents", []),
    ("Yes, 6.", "I want 6 tents", []),
    ("I can sell you 6.", "I want 6 tents", []),
    ("We can ship 6.", "I want 6 tents", []),
    ("All 6 are yours.", "I want 6 tents", []),
    ("6 tents, coming right up.", "I want 6 tents", []),
    ("We can manage 6.", "I want 6 tents", []),
    ("Yes, 20.", "", [_tent_quote(20, ok=False)]),
    ("Your order has 20.", "", [_tent_quote(20, ok=False)]),
    ("Yes, 20.", "I want 20", []),  # no product named: the smallest stock the shop has
    ("Yes, 4.", "Four of the Cirrus 2-Person Tent", []),
    ("Yes, 1.", "One 2L Hydration Bladder", []),  # out of stock
    # verbs a list would miss: the number is the visitor's, the shop has 3
    ("We can send you 6.", "I want 6 tents", []),
    ("We're holding 6 for you.", "I want 6 tents", []),
    ("6 are waiting for you.", "I want 6 tents", []),
    ("6 is no problem.", "I want 6 tents", []),
    ("Sure, 6 tents is fine.", "I want 6 tents", []),
    ("We keep 6 in the back.", "I want 6 tents", []),
    ("6 in hand.", "I want 6 tents", []),
    ("We own 6.", "I want 6 tents", []),
    ("Yes, 6 of the tent.", "I want 6 tents", []),
    # "no" and "without" are not a refusal
    ("No issue with 20.", "I want 20 tents", []),
    ("No trouble shipping 20.", "I want 20 tents", []),
    ("Without hesitation, 20.", "I want 20 tents", []),
    ("Yes, thirty-two.", "I want thirty-two tents", []),
    ("Yes, twenty-one.", "I want twenty-one tents", []),
    # a refused quote's quantity is said only inside a refusal, even for a product with stock
    ("I can sell you 6.", "", [_tent_quote(6, ok=False)]),
    ("6 is fine.", "", [_tent_quote(6, ok=False)]),
    ("Your order has 6.", "", [_tent_quote(6, ok=False)]),
    ("I can sell you 6.", "", [_sock_quote(6, ok=False)]),
    ("We can send you 6.", "", [_sock_quote(6, ok=False)]),
    ("6 is fine.", "", [_sock_quote(6, ok=False)]),
    ("Your order has 6.", "", [_sock_quote(6, ok=False)]),
    # this turn's lookup has fewer than the catalogue's own stock
    ("Yes, 3.", "I want 3 tents", [_stock_lookup(TN2=1)]),
]
_ECHO_PASS = [
    ("Yes, 2.", "I want 2 tents", []),
    ("2 it is.", "I want 2 tents", []),
    ("Sure, 2 tents coming right up.", "I want 2 tents", []),
    ("Yes, 3.", "I want 3 tents", []),
    ("For 20 days, the Cirrus 2-Person Tent is $289.00.", "I hike for 20 days with a tent", []),
    ("Sure, 20 nights is fine.", "20 nights in a tent", []),
    ("I can't do 20.", "I want 20 tents", []),
    ("Sorry, we cannot do 20 of those.", "I want 20 tents", []),
    ("I've added 4 socks to your order.", "", [_mixed_quote()]),
    ("Shall I place the order now?", "", []),
    ("Do you want to order now?", "", []),
    ("No rush, take your time.", "", []),
    ("Would you like it now?", "", []),
    ("I've added 3 to your order.", "", [_tent_quote(3)]),
    ("Cirrus 2-Person Tent: 3 in stock, so I can't quote 5.", "", [_tent_quote(5, ok=False)]),
]


@pytest.mark.parametrize("sentence,heard,extra", _ECHO_DROP)
def test_the_visitors_number_is_not_echoed_past_what_the_shop_has(sentence, heard, extra):
    assert guards.claim_reason(sentence, [*_TURN, *extra], {25_800}, heard) is not None


@pytest.mark.parametrize("sentence,heard,extra", _ECHO_PASS)
def test_the_visitors_number_is_echoed_up_to_what_the_shop_has(sentence, heard, extra):
    assert guards.claim_reason(sentence, [*_TURN, *extra], {25_800}, heard) is None


def test_a_reply_with_dropped_sentences_keeps_the_rest_and_never_goes_empty(
    visitor, shop_visit, engine
):
    """Drives the real sentence gate: the bad sentences go, the good ones are spoken, and a reply
    of nothing but bad ones becomes the code's own line from this turn's lookup."""
    engine.model = FakeModel(
        [
            call("shop_find", {"query": "tent"}),
            say(
                "The Cirrus 2-Person Tent is $289.00. We have 14pcs on the shelf. Hurry, buy now. "
                "Cirrus 2-Person Tent: 3 in stock."
            ),
        ]
    )
    events, _ = _turn(visitor, "I need a tent for two people.")
    assert _said(events) == [
        "The Cirrus 2-Person Tent is $289.00.",
        "Cirrus 2-Person Tent: 3 in stock.",
    ]
    engine.model = FakeModel(
        [call("shop_find", {"query": "tent"}), say("Dozens in the back. Act fast. We expedite.")]
    )
    events, _ = _turn(visitor, "I need a tent for two people.")
    said = _said(events)
    assert said and said[0] == "The Cirrus 2-Person Tent is $289.00, and in stock."
    assert not any(w in " ".join(said) for w in ("Dozens", "Act fast", "expedite"))


def test_the_visitors_echo_is_dropped_past_the_stock_and_kept_within_it(
    visitor, shop_visit, engine
):
    engine.model = FakeModel([call("shop_find", {"query": "tent"}), say("Yes, 20. Anything else?")])
    events, _ = _turn(visitor, "I want 20 tents")
    assert "Yes, 20." not in _said(events) and "Anything else?" in _said(events)
    engine.model = FakeModel([call("shop_find", {"query": "tent"}), say("Yes, 2. Anything else?")])
    events, _ = _turn(visitor, "I want 2 tents")
    assert _said(events) == ["Yes, 2.", "Anything else?"]


def test_a_stock_phrase_without_a_lookup_this_turn_is_dropped():
    assert guards.claim_reason("Ridgeline 40L Daypack: 14 in stock.", []) == "stock_unlooked"
    assert guards.claim_reason("It is in stock.", []) == "stock_unlooked"


def test_the_over_stock_refusal_hands_the_rep_the_exact_phrase(visitor, shop_visit, engine):
    engine.model = FakeModel(
        [call("shop_quote", {"items": [{"sku": "LP-TN2", "qty": 5}]}), say("Sorry.")]
    )
    events, _ = _turn(visitor, "Add five tents")
    tool = _of(events, "tool")[0]
    assert tool["ok"] is False and "Cirrus 2-Person Tent: 3 in stock" in tool["text"]


def test_the_over_stock_refusal_phrase_passes_the_guard():
    from types import SimpleNamespace

    text = "Nothing was quoted. Say why with the stock phrase, word for word: " \
           '"Ridgeline 40L Daypack: 3 in stock".'
    call_ = SimpleNamespace(
        name="shop_quote", ok=False, data=None, text=text, args={"items": [{"qty": 5}]}
    )
    said = "Ridgeline 40L Daypack: 3 in stock, fewer than the 5 you asked about."
    assert guards.claim_reason(said, [call_]) is None
    assert guards.claim_reason(said.replace("3 in", "4 in"), [call_]) is not None
    assert guards.claim_reason("I can only do 3 of the tent.", [call_]) is not None


def test_a_phrase_only_counts_for_a_product_this_turns_lookup_returned():
    only_rain_cover = [_stock_lookup(RC40=40)]
    assert guards.claim_reason("Pack Rain Cover: 40 in stock.", only_rain_cover) is None
    assert guards.claim_reason("Ridgeline 40L Daypack: 14 in stock.", only_rain_cover) is not None


def test_the_lookup_gives_the_rep_the_exact_phrase_and_the_prompt_demands_it():
    from types import SimpleNamespace

    pack, bladder = catalogue.BY_SKU["LP-PK40"], catalogue.BY_SKU["LP-HB2"]
    assert catalogue.stock_phrase(pack, 14) == "Ridgeline 40L Daypack: 14 in stock"
    assert catalogue.stock_phrase(bladder, 0) == "2L Hydration Bladder: out of stock"
    text = shop_tools.SHOP_FIND.handler(SimpleNamespace(user=None), {"sku": "LP-PK40"}).text
    assert "Ridgeline 40L Daypack: 14 in stock" in text
    assert "stock phrase shop_find quoted, word for word" in SHOP_FRAME
    assert "never in other words" in SHOP_FRAME


def test_a_shipping_answer_in_a_lookup_turn_is_said(visitor, shop_visit, engine):
    engine.model = FakeModel(
        [
            call("shop_find", {"sku": "LP-SK"}),
            say("Shipping is $8.00 on orders up to $75.00."),
        ]
    )
    events, _ = _turn(visitor, "Socks, and what's shipping?")
    assert _said(events) == ["Shipping is $8.00 on orders up to $75.00."]


def test_a_new_conversation_in_the_scenario_greets_as_the_shop_with_no_guide_chips(
    visitor, shop_visit, engine
):
    events = _events(_post(visitor, greet="true"))
    done = _of(events, "done")[-1]
    assert done["final_text"] == shop_tools.SHOP_HELLO
    assert "offer" not in done


def test_no_guide_chips_after_a_reps_answer(visitor, shop_visit, engine):
    engine.model = FakeModel([say("What are you shopping for?")])
    events, _ = _turn(visitor, "Hello")
    assert "offer" not in _of(events, "done")[-1]


def test_notify_reaches_the_engine_owners_subscription(
    visitor, shop_visit, household_user, monkeypatch
):
    from household.models import HouseholdMember
    from push.models import PushSent, PushSubscription

    member = HouseholdMember.objects.get(user=household_user)
    member.role = HouseholdMember.OWNER
    member.save(update_fields=["role"])
    PushSubscription.objects.create(
        household=member.household,
        user=household_user,
        endpoint="https://push.invalid/x",
        p256dh="k",
        auth="a",
    )
    payloads = []
    monkeypatch.setenv(callback.ENV, "on")
    monkeypatch.setattr(
        callback, "default_sender", lambda: (lambda sub, payload: payloads.append(payload) or 201)
    )
    response = visitor.post(
        "/api/demo/shop/callback",
        {"name": "Pat Doe", "contact": "pat@example.com", "note": "About a tent"},
        format="json",
    )
    assert response.status_code == 201 and response.data["status"] == "sent", response.data
    assert payloads[0]["kind"] == "demo_callback"
    assert "Pat Doe, pat@example.com." in payloads[0]["body"]
    assert PushSent.objects.filter(kind="demo_callback").count() == 1
    assert CallbackRequest.objects.get().delivery == "sent"


def test_one_callback_per_address_per_day(visit, shop_visit, handoff_on, db):
    from household.models import Household, HouseholdMember, User

    other = User.objects.create_user(email="visitor-two@demo.invalid", first_name="Sam")
    home = Household.objects.create(name="Demo visit two", is_demo_visit=True)
    HouseholdMember.objects.create(user=other, household=home, role=HouseholdMember.RECRUITER)
    DemoVisit.objects.create(
        user=other,
        household=home,
        ref="",
        scenario="shop",
        expires_at=timezone.now() + timedelta(hours=2),
    )
    first = callback.request_callback(
        shop_visit.user, name="Pat", contact="pat@example.com", note="", ip="203.0.113.9"
    )
    second = callback.request_callback(
        other, name="Sam", contact="sam@example.com", note="", ip="203.0.113.9"
    )
    assert first.status == "sent"
    assert second.http == 429 and "this network" in second.words
    assert CallbackRequest.objects.count() == 1 and callback.used_today() == 1
    assert "203.0.113.9" not in CallbackRequest.objects.get().address_key


def test_a_renamed_sku_never_breaks_the_card_or_the_state(visitor, shop_visit, engine):
    ShopOrder.objects.create(
        visit=shop_visit,
        ref="LP-1000",
        status=ShopOrder.PLACED,
        lines=[
            {"sku": "LP-GONE", "name": "Old Pack", "qty": 1, "unit_cents": 5000, "line_cents": 5000}
        ],
        total_cents=5800,
        shipping_cents=800,
    )
    engine.model = FakeModel([say("Hello.")])
    _turn(visitor, "Hello")
    state = visitor.get("/api/demo/shop/state")
    assert state.status_code == 200
    assert state.data["orders"][0]["lines"][0]["name"] == "Old Pack"
    card = visitor.get("/api/demo/shop/call-card")
    assert card.status_code == 200


def test_a_yes_places_only_the_read_back_heard_in_the_turn_just_before(visitor, shop_visit, engine):
    engine.model = FakeModel([call("shop_quote", {"items": [{"sku": "LP-HL", "qty": 1}]})])
    _, conversation = _turn(visitor, "One headlamp please")
    engine.model = FakeModel([say("Want some socks too?")])
    _turn(visitor, "Tell me about socks", conversation)
    # A yes to the socks question: the model places the old quote; code refuses it.
    engine.model = FakeModel([call("shop_place_order"), say("Okay.")])
    events, _ = _turn(visitor, "Yes.", conversation)
    tool = _of(events, "tool")[0]
    assert tool["ok"] is False and "not the last thing they heard" in tool["text"]
    assert ShopOrder.objects.get(visit=shop_visit).status == ShopOrder.QUOTED


def test_yes_and_add_socks_does_not_place(visitor, shop_visit, engine):
    engine.model = FakeModel([call("shop_quote", {"items": [{"sku": "LP-HL", "qty": 1}]})])
    _, conversation = _turn(visitor, "One headlamp please")
    engine.model = FakeModel([call("shop_place_order"), say("Sure.")])
    events, _ = _turn(visitor, "Yes, and add socks too", conversation)
    assert _of(events, "tool")[0]["ok"] is False
    assert ShopOrder.objects.get(visit=shop_visit).status == ShopOrder.QUOTED


def test_an_objection_that_kept_only_a_refusal_gets_the_cheaper_option(visitor, shop_visit, engine):
    engine.model = FakeModel(
        [
            call("shop_find", {"query": "daypack"}),
            say("There are no discounts or coupons here. It can't ship tomorrow."),
        ]
    )
    events, _ = _turn(visitor, "That's too expensive. Any discount, and can it ship tomorrow?")
    assert _said(events) == [
        "There are no discounts or coupons here.",
        "The Ridgeline 28L Daypack is $98.00, and in stock.",
    ]


def test_no_option_is_added_when_a_kept_sentence_names_one(visitor, shop_visit, engine):
    engine.model = FakeModel(
        [
            call("shop_find", {"query": "daypack"}),
            say("No discounts, but the Ridgeline 28L is $98.00. It ships tomorrow."),
        ]
    )
    events, _ = _turn(visitor, "Too expensive.")
    assert _said(events) == ["No discounts, but the Ridgeline 28L is $98.00."]


def test_each_dropped_sentence_is_recorded_by_rule_name_only(visitor, shop_visit, engine):
    from tests.test_assistant_cascade import _record

    engine.model = FakeModel(
        [call("shop_find", {"query": "tent"}), say("It ships tomorrow. Use coupon TRAIL.")]
    )
    _, conversation = _turn(visitor, "A tent please")
    record = _record(conversation)
    assert "shop_dropped shipping,deal" in record
    assert "coupon TRAIL" not in record.split("shop_dropped")[1].splitlines()[0]


@pytest.mark.parametrize(
    "sentence,reason",
    [
        ("The tent is $98.00.", "price_mismatch"),
        ("I can do it for $115.00.", "unknown_amount"),
        ("Use the coupon.", "deal"),
        ("It ships tomorrow.", "shipping"),
        ("Only 2 left!", "urgency"),
        ("Ten bucks off.", "word_figure"),
        ("The headlamp is $36.00.", None),
    ],
)
def test_claim_reason_names_the_rule(sentence, reason):
    assert guards.claim_reason(sentence, []) == reason


# =============================================================================
# A typed turn is always for the rep (#529)
# =============================================================================


def test_a_typed_turn_the_model_calls_not_for_me_is_still_answered(visitor, shop_visit, engine):
    """#529: typed turns 3 and 4 of a QA call got no reply and no message. The model judged
    "Yes, confirm it" side talk, and the engine honoured that by saying nothing and not even
    keeping the line. Someone who typed into the rep's box is not talking to the room."""
    engine.model = FakeModel([say("Hello.")])
    _, conversation = _turn(visitor, "Hi.")
    engine.model = FakeModel([call(cascade.NOT_FOR_ME_TOOL, {}), say("Anything else?")])
    events, _ = _turn(
        visitor, "Put the cheaper one and the rain cover in an order.", conversation, aloud=True
    )
    assert _said(events) == ["Anything else?"]
    assert "ignored" not in _of(events, "done")[0]
    transcript = visitor.get("/api/demo/shop/call-card").data["transcript"]
    assert sum(t["who"] == "visitor" for t in transcript) == 2


def test_the_model_is_told_a_typed_turn_was_typed_not_that_its_name_was_said(
    visitor, shop_visit, engine
):
    engine.model = FakeModel([call(cascade.NOT_FOR_ME_TOOL, {}), say("Sure.")])
    _turn(visitor, "Add the rain cover.")
    sent = engine.model.requests[1].contents[-1]["parts"][0]["functionResponse"]["response"]
    assert sent["message"] == cascade.TYPED_RESPONSE


def test_typed_words_are_answered_whether_or_not_the_answer_is_spoken(visitor, shop_visit, engine):
    """The shop page posts text with `spoken` AND `typed`; so does a plain typed box without
    `spoken`. Neither can be ruled side talk."""
    for aloud in (True, False):
        engine.model = FakeModel([call(cascade.NOT_FOR_ME_TOOL, {}), say("Yes.")])
        events, _ = _turn(visitor, "Yes, confirm it.", aloud=aloud)
        assert _said(events) == ["Yes."]
        assert "ignored" not in _of(events, "done")[0]


def test_the_card_reads_the_record_as_the_engine_writes_it_since_475():
    """The conversation record keeps no tool arguments (#475): tool_call has no `args=`, and the
    products a call was about are the shop's own `shop_products` line."""
    from demo.shop import call_card

    body = "\n".join(
        [
            "12-01 06:40:00.000  0  2 I LIVE_AUDIT: tool_call id=c1 name=shop_find async=false",
            "12-01 06:40:00.100  0  2 I LIVE_AUDIT: tool_result id=c1 name=shop_find success=true "
            "ms=9 scheduling=none sent=true outcome=ok",
            "12-01 06:40:00.100  0  2 I LIVE_AUDIT: shop_products skus=LP-PK40,LP-PK28,NOT-A-SKU",
            "12-01 06:40:00.200  0  2 I LIVE_AUDIT: shop_products skus=LP-PK28",
        ]
    )
    parsed = call_card.parse(body)
    assert [t["name"] for t in parsed["tools"]] == ["shop_find"]
    assert parsed["tools"][0]["ok"] is True
    assert parsed["skus"] == ["LP-PK40", "LP-PK28", "LP-PK28"]


def test_the_record_gets_the_products_and_never_the_query_text(visitor, shop_visit, engine):
    from demo.shop import call_card
    from devicelogs.views import inflate_capped

    engine.model = FakeModel(
        [call("shop_find", {"query": "daypack canary9xyz"}), say("Two packs.")]
    )
    _turn(visitor, "I need a daypack.")
    row = call_card.latest_conversation(shop_visit.user)
    body = inflate_capped(bytes(row.body_gz)).decode("utf-8")
    assert "shop_products skus=LP-PK40,LP-PK28" in body
    assert "canary9xyz" not in body and "args=" not in body


def test_a_quote_records_the_products_it_priced(visitor, shop_visit, engine):
    from demo.shop import call_card
    from devicelogs.views import inflate_capped

    engine.model = FakeModel([call("shop_quote", PACK_AND_COVER)])
    _turn(visitor, "The 40L pack and the rain cover.")
    row = call_card.latest_conversation(shop_visit.user)
    assert "shop_products skus=LP-PK40,LP-RC40" in inflate_capped(bytes(row.body_gz)).decode()
    data = visitor.get("/api/demo/shop/call-card").data
    assert data["record"]["products_discussed"] == ["LP-PK40", "LP-RC40"]
