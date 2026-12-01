"""What a store rep's sentence may not claim unless a tool backed it (the money check, for prices).

The engine's money check (`agents.legion.speech_rules.backed_cents`) compares two-place decimals
only, and only in a turn where a money tool ran. A rep talks prices in every turn, so while the
store-rep scenario is on, each model sentence is also read here, and dropped (counted as money)
unless every claim in it matches a fact the shop states. Where it can, this is an ALLOWLIST (two
blind reviews, 2026-11-22: every blocklist of sales phrases had a paraphrase that got through):

- **Prices.** Every amount must be a shop figure, and tied to what the sentence names: with
  products named, each amount is one of THEIR prices (or a shipping rule, an order total code
  computed, or, with the bundle listed and only bundle products named, the bundle's price or
  saving); with none named, a figure this turn's tools returned. "The tent is $98.00" and "It
  runs $289.00 but for you it's $98.00" are dropped.
- **Shipping and delivery.** A sentence on either topic may state only the policy, in its own
  words: "3 to 5 business days", "$8.00", "free on orders over $75.00". Any other timing word
  (a weekday, "tomorrow", "within 48 hours", "before the weekend") or any other free or waived
  shipping ("on us", "won't charge you shipping", "no shipping charge") is dropped, negated or
  not: an honest "it can't ship tomorrow" is lost too, and the turn's fallback line says the
  policy instead (`tools.ONLY_REAL_OFFERS`).
- **Deals.** No discount, coupon, sale, price match, free item, money off, superlative price
  ("cheapest anywhere"), unless a negation governs it in its own clause ("we don't price match",
  "no coupons"). A clause that opens with "don't" or "never" is an imperative, not a refusal
  ("Honestly, don't miss the coupon"), and so is a negation of miss/forget/wait/skip. Money off
  passes only as the bundle's real saving, about the bundle's products, in a turn that listed it.
- **Stock.** Said only as the exact line this turn's lookup gave ("Ridgeline 40L Daypack: 14 in
  stock"); any other number in a sentence about what the shop has is dropped, glued ("14pcs"),
  hedged ("ten-plus", "dozens") or plain. In other sentences a number must be a price, the
  catalogue's own, the quote's quantity, or the visitor's own number, and the visitor's is said
  back only up to what the shop has of the product in play. Urgency, a rush and a faster delivery
  are never said (`_URGENCY`, a vocabulary: a paraphrase it does not list can pass).
- **Words for figures** ("ten bucks off") never: code speaks digits.

Membership checks only, nothing computed.
"""

from __future__ import annotations

import re

from agents.legion.speech_rules import _cents_in
from demo.shop import catalogue

LOOKUP_TOOL = "shop_find"

_NUM = r"(?:\d{1,3}(?:,\d{3})+|\d+)"
_AMOUNT = re.compile(
    rf"(?:\$|\busd\s?)\s?(?P<a>{_NUM})(?:\.(?P<ac>\d{{2}}))?"
    rf"|(?P<b>{_NUM})(?:\.(?P<bc>\d{{2}}))?\s*(?:dollars?|bucks?|usd)\b",
    re.I,
)
_AMOUNT_TEXT = rf"(?:\$\s?{_NUM}(?:\.\d{{2}})?|{_NUM}(?:\.\d{{2}})?\s*(?:dollars?|bucks?|usd)\b)"
# Money off: an amount before off/cheaper/less/saving, or after save/saving/knock/take/shave.
_AMOUNT_OFF = re.compile(
    rf"(?P<x>{_AMOUNT_TEXT})\s*(?:off|cheaper|less|lower|saving|savings|discount)\b"
    rf"|\b(?:save|saves|saving|savings of|knock\w*|take|shave)\s+(?:you\s+)?"
    rf"(?:an?\s+extra\s+)?(?P<y>{_AMOUNT_TEXT})",
    re.I,
)
_PERCENT_OFF = re.compile(
    r"\b\d+\s*(%|percent)\s*(off|discount|cheaper|less|lower|savings?)\b", re.I
)
_DEAL = re.compile(
    r"\b(discount\w*|coupon\w*|promo\w*|voucher\w*|price[- ]match\w*|on sale|sale price|"
    r"clearance|markdown\w*|for free|free gift|complimentary|throw (it|that|one) in|"
    r"knock\w* (it )?(off|down)|half[- ](price|off)|bogo|buy one,? get one|steal|bargain|"
    r"cheapest|best price|lowest price|beat (any|that|their) price|free|no extra (cost|charge)|"
    r"at no (extra )?cost|on the house|thrown in|throw\w* (it |that |one |them )?in|"
    r"match (whatever|any|their|that|the|other|it)\w*|matches? (any|their|other)\w*)\b",
    re.I,
)
_BUNDLE = re.compile(r"\bbundle\w*\b", re.I)

# ---- shipping and delivery: an allowlist ----------------------------------------------------
_SHIPPING_TOPIC = re.compile(
    r"\b(ship\w*|deliver\w*|arriv\w*|postage|courier|door|on us|charg\w*|fees?|waiv\w*|"
    r"get it|have it|show up|be there|dispatch\w*)\b",
    re.I,
)
# The policy, the only shipping and delivery facts there are (`catalogue`), removed before the
# rest of the sentence is read.
_POLICY_FACTS = re.compile(
    r"3 to 5 business days|free ((on|for) orders )?(over|above) \$75(\.00)?|"
    r"orders (over|above) \$75(\.00)?|\$75(\.00)?|\$8(\.00)?",
    re.I,
)
_DAY = r"(mon|tues|wednes|thurs|fri|satur|sun)days?"
_TIMING = re.compile(
    rf"\b(today|tonight|tomorrow|overnight|next[- ]day|same[- ]day|express|expedit\w*|rush\w*|"
    rf"priority|asap|soon|quick\w*|fast\w*|hours?|days?|weeks?|weekend|{_DAY}|before|within|"
    rf"by|in time|morning|evening)\b",
    re.I,
)
_FREE = re.compile(
    r"\b(free|on us|waiv\w*|no (shipping )?charge|won't charge|not charge|includ\w*|"
    r"no extra|at no cost|on the house)\b",
    re.I,
)

# Urgency, a faster delivery and a rush are never backed by anything the shop states: always
# dropped, in any sentence (#547 r8). A vocabulary, so a paraphrase can still pass: the cases the
# tests pin are the ones covered, and plain logistics ("3 to 5 business days") is not in it.
_URGENCY = re.compile(
    r"\b(only \d+( \w+)? left|\d+ left|(?:few|couple|handful) left|low (?:on )?stock|"
    r"stock (?:is|are|'s) (?:low|running)|(?:running|getting|gets) (?:low|short)|"
    r"(?:run|runs|running) out|(?:almost|nearly) (?:gone|out|sold)|"
    r"sell(?:s|ing)? (?:out|fast|quick\w*|through)|(?:go|goes|going) (?:fast|quick\w*)|"
    r"fl(?:y|ies|ying) off|selling fast|last (?:one|few|chance)|final (?:chance|call|hours)|"
    r"almost gone|while (?:it|they|supplies|stocks?) lasts?|limited[- ](?:time|stock|supply|"
    r"supplies|quantit\w+|availability|number|run|edition|offer|deal)|won't last|"
    r"won't be (?:here|around|available)|hurry|"
    r"(?:(?:^|[,.;:!?])\s*|should |better |must |need to |ought to )"
    r"(?:buy|order|grab|get|book)(?: \w+)? now|"
    r"act (?:fast|now|quick\w*|soon|today)|snap \w+ up|(?:don't|do not|dont|never) "
    r"(?:miss|wait|delay)|miss(?:ing)? out|(?:today|tonight|this week|this weekend|now) only|"
    r"only (?:today|tonight|this week|this weekend)|(?:ends|ending|expires?|expiring) "
    r"(?:soon|today|tonight|tomorrow|friday|sunday)|before (?:it's|they're|it is|they are|"
    r"we're|we are|it|they) (?:gone|sold|out)|get it before|in high demand|high demand|urgent\w*|"
    r"deadline|expedit\w*|(?<!no )(?<!not )(?<!n't )rush\w*|fast[- ]track\w*|"
    r"priority (?:shipping|delivery)|"
    r"(?:faster|quicker|sooner|speedier) (?:delivery|shipping|than)|"
    r"(?:get|have|ship|deliver|send|arrive|reach)\w*\b[^.!?]{0,30}\b(?:faster|sooner|quicker)|"
    r"sooner than)\b",
    re.I,
)
# Stock is said only as the exact phrase shop_find gave (`catalogue.stock_phrase`), and every number
# in a sentence must be explained (#547). Outside the exact phrases:
#   * a stock word drops the sentence: in stock, out of stock, sold out, restock, on hand, in
#     supply, in the warehouse, and "available" on its own ("available in/with/at/from/as" and
#     "what's available" are not stock claims by themselves);
#   * TIER 1, a claim sentence (any stock or "available" wording, or possession wording: have, has,
#     got, there is/are, can do, supply, left, remain, holds, ready, carry): its numbers may come
#     only from a product's name, size or blurb figure ("40L", "Cirrus 2", "two doors", "40
#     litres"), a policy figure ("3 to 5 business days", "30 days") or a price. A quote quantity
#     or a number the visitor said explains nothing here, and "one" or "single" is a count;
#   * TIER 2, every other sentence: numbers are also explained by a quantity in this turn's quote
#     or order call and by a number in the visitor's own words this turn, but only a bare number
#     that the shop actually has that many of (`_stock_cap`), so the visitor's "20" is never
#     echoed back for a product with 3, or one that is no count of days or people, or one the
#     sentence refuses ("I can't quote 5");
#   * a number written as anything but a bare number ("14pcs", "14x", "14-ish", "ten-plus",
#     "dozens", "hundreds", "a couple") is never explained by the quote or the visitor, in either
#     tier: it is not the number they gave.
# Not caught: a claim with no number and no stock word ("none of the 28L", "gone", "plenty",
# "lots"), and a stock claim in wording `_POSSESSION` does not list that echoes a number the
# visitor gave and the shop has (a true-or-not "2 on the shelf" is only caught where it says so).
_WORDS = {
    "zero": 0, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8,
    "nine": 9, "ten": 10, "eleven": 11, "twelve": 12, "thirteen": 13, "fourteen": 14,
    "fifteen": 15, "sixteen": 16, "seventeen": 17, "eighteen": 18, "nineteen": 19, "twenty": 20,
    "thirty": 30, "forty": 40, "fifty": 50, "sixty": 60, "seventy": 70, "eighty": 80,
    "ninety": 90, "hundred": 100, "dozen": 12, "thousand": 1000, "million": 1_000_000,
}
_VAGUE = ("couple", "few", "several", "handful", "numerous")
_WORD_ALT = "|".join((*_WORDS, *_VAGUE))
# A number as the shop's reader sees it: digits with anything glued on ("14pcs", "14x", "14-ish",
# "10+"; an ordinal like "2nd" is no count), or a number word, plural ("dozens", "hundreds") or
# with a hedge suffix ("ten-plus", "four-ish", "twenty-odd") or a compound ("thirty-two", read as
# one token with no value, so nothing explains it). "two-person" is not a number.
_NUMBER = re.compile(
    r"(?<![\w.])(?:"
    r"\d[\d,]*(?:\.\d+)?(?:\+|(?!(?:st|nd|rd|th)\b)-?[A-Za-z][\w-]*)?(?!\w)"
    r"|(?:" + _WORD_ALT + r")s?(?:-(?:plus|ish|odd|something|one|" + _WORD_ALT + r"))?"
    r"(?!\w|-[A-Za-z])"
    r")",
    re.I,
)
_BARE = re.compile(r"\d+|" + "|".join(_WORDS), re.I)
# A count of days or people is no count of stock: it may be echoed whatever the stock is.
_UNIT_AFTER = re.compile(
    r"\s*(?:days?|nights?|hours?|weeks?|people|persons?|adults?|kids?|friends?|miles?|km|minutes?)\b",
    re.I,
)
# "one" is a number only where it states how many there are.
_ONE_COUNT = re.compile(
    r"\b(?:only|just)\s+one\b"
    r"|\b(?:got|have|has|there's|there is|are|is)\s+one\s*(?:[.,;!?]|$|of\b|left\b|in\b|more\b)"
    r"|\bone\s+(?:of\s+(?:them|those|these)|left|more|unit|units)\b",
    re.I,
)
_ANY_DIGIT = re.compile(r"\d")
_PERCENT = re.compile(r"\d+(?:\.\d+)?\s*(?:%|percent)", re.I)
# Wording that makes a sentence a claim about what the shop has (tier 1). "Your order has 2 of
# the 40L" is the order, not the shop's stock.
_POSSESSION = re.compile(
    r"\b(?:have|has|had|got|gotten|there(?:'s| is| are)|can (?:only )?(?:do|give|offer|get)|"
    r"suppl\w*|left|remain\w*|holds?|holding|ready|carr(?:y|ies)|stock|inventory|available|"
    r"shel(?:f|ves)|in the back(?:room)?|back ?room|stock ?room|store ?room|warehouse|"
    r"(?:is|are) around|around here|in hand|on order|incoming|waiting|pieces?|pcs|spare)\b",
    re.I,
)
# A claim sentence with a quantity word and no digit ("plenty of the 40L", "lots in the back").
_VAGUE_QUANTITY = re.compile(
    r"\b(?:lots?|plenty|loads?|tons?|heaps?|masses|a lot|a bunch|enough|none|nothing left)\b", re.I
)
# A refusal that makes a number the visitor or the order gave safe to say back ("I can't do 20");
# a bare "no" or "without" is not one ("No issue with 20").
_DECLINE = re.compile(
    r"\b(?:can't|cannot|can not|cant|couldn't|won't|unable to|not able to|fewer than|less than|"
    r"short of|not enough for)\b(?:\s+[\w']+){0,2}\s*$",
    re.I,
)
_OF_THE_ORDER = re.compile(
    r"\b(?:your|the|this)\s+(?:order|cart|basket|quote)\s+(?:has|have|holds?)\b", re.I
)
_ONE_ANY = re.compile(
    r"\b(?:one|single)\b(?!\s+(?:\w+\s+)?(?:colou?r|suggestion|question|thing|option|reason)\b)",
    re.I,
)
# The size tokens the catalogue itself writes ("40L", "20F", "2-Person", "15-inch"): the only
# digits a claim sentence may keep, and glued numbers a reader must not take for a count.
_SIZE_TOKENS = sorted(
    {
        t
        for p in catalogue.PRODUCTS
        for t in re.findall(r"\b\d+(?:L|F|-Person|-inch)\b", f"{p.name} {p.blurb}", re.I)
    },
    key=len,
    reverse=True,
)
_SIZE_TOKEN = re.compile(
    r"(?<![\w$.])(?:" + "|".join(map(re.escape, _SIZE_TOKENS)) + r")(?!\w)", re.I
)
_STOCK_CLAIM = re.compile(
    r"\b(?:in stock|out of stock|sold out|restock\w*|on hand|in supply|in the warehouse)\b"
    r"|(?<!what's )(?<!what is )(?<!what are )\bavailable\b"
    r"(?!\s+(?:in|with|at|from|as)\b)",
    re.I,
)
_FIGURE_IN_TEXT = re.compile(
    r"\d[\d.]*(?:\s+to\s+\d[\d.]*)?[\s-]*[A-Za-z]+"
    r"|\b(?:" + "|".join(_WORDS) + r")[\s-]+[A-Za-z]+",
    re.I,
)


def _value(token: str) -> int | None:
    """The number a token IS, or None when it is anything else ("14pcs", "10+", "dozens",
    "2.5", "a couple"): such a token is never what the quote or the visitor gave."""
    low = token.lower().rstrip(",").replace(",", "")
    if low in _WORDS:
        return _WORDS[low]
    return int(low) if low.isdigit() else None


def _figure_variants(phrase: str) -> set[str]:
    """`phrase` with its number as digits and as a word ("Two doors" and "2 doors")."""
    out = {phrase}
    words = {v: k for k, v in _WORDS.items() if k != "dozen"}
    first = phrase.split()[0].lower() if phrase.split() else ""
    if first in _WORDS:
        out.add(re.sub(r"^\w+", str(_WORDS[first]), phrase))
    elif first.isdigit() and int(first) in words:
        out.add(re.sub(r"^\d+", words[int(first)], phrase))
    return out


def _explained_text() -> list[re.Pattern]:
    """Text that explains its own numbers: a product's name (and the name up to its number), the
    figures its blurb states, and the shop's policy figures."""
    phrases: set[str] = {
        catalogue.DELIVERY_WORDS, f"{catalogue.RETURN_DAYS} days", f"{catalogue.RETURN_DAYS}-day"
    }  # policy
    for p in catalogue.PRODUCTS:
        tokens = p.name.split()
        phrases.add(p.name)
        # the spoken forms that carry a figure ("40 litre", "40-litre")
        phrases |= {a for a in catalogue.ALIASES[p.sku] if re.search(r"\d", a)}
        for i, tok in enumerate(tokens):
            if re.search(r"\d", tok):
                phrases.add(" ".join(tokens[: i + 1]).rstrip(","))
        for m in _FIGURE_IN_TEXT.finditer(p.blurb):
            phrases |= _figure_variants(m.group(0).rstrip(" -"))
    return [
        re.compile(rf"(?<![\w$.]){re.escape(x)}(?:s)?(?![\w])", re.I)
        for x in sorted(phrases, key=len, reverse=True)
    ]


_EXPLAINED = _explained_text()


def _ordered_items(calls) -> list[dict]:
    """The lines of this turn's quote and order calls (a refused one too), as sent."""
    return [
        item
        for c in calls
        if getattr(c, "name", "") in ("shop_quote", "shop_place_order")
        for item in (getattr(c, "args", None) or {}).get("items") or []
        if isinstance(item, dict)
    ]


def _ordered_numbers(calls, heard: str = "") -> tuple[set[int], set[int], set[int]]:
    """(the numbers a tier 2 sentence may use, the quantities code quoted or placed, the
    quantities of a REFUSED quote). The first holds the quantities of this turn's quote or order
    calls and the numbers in the visitor's own words; a refused quantity is in it too but may be
    said only inside a refusal ("so I can't quote 5"): "Your order has 6." after a refused 6 is
    an outcome nobody observed. A tier 1 claim sentence takes none of them."""
    done = {
        i["qty"] for c in calls if getattr(c, "ok", True)
        for i in _ordered_items([c]) if isinstance(i.get("qty"), int)
    }
    refused = {
        i["qty"] for c in calls if not getattr(c, "ok", True)
        for i in _ordered_items([c]) if isinstance(i.get("qty"), int)
    }
    heard_numbers = {
        v for m in _NUMBER.finditer(heard or "") if (v := _value(m.group(0))) is not None
    }
    return done | refused | heard_numbers, done, refused - done - heard_numbers


def _stock_cap(text: str, calls, heard: str) -> int:
    """The most of what is in play the shop has, so a number the visitor or the order gave is
    never echoed back as something the shop can do when it cannot ("I want 20 tents" then "Yes,
    20."). The smallest stock among the products the sentence, the visitor's words or the quote
    name; with none, the smallest stock the shop has above zero."""
    skus = products_named(text) | products_named(heard)
    skus |= {i["sku"] for i in _ordered_items(calls) if i.get("sku") in catalogue.BY_SKU}
    left: dict[str, int] = {}  # this turn's lookups know what is left after orders already placed
    for c in calls:
        if getattr(c, "name", "") == LOOKUP_TOOL and getattr(c, "ok", False):
            for i in (c.data or {}).get("items") or []:
                left[i["sku"]] = min(left.get(i["sku"], 99), i.get("in_stock") or 0)
    if skus:
        return min(min(catalogue.BY_SKU[s].stock, left.get(s, 99)) for s in skus)
    return min(p.stock for p in catalogue.PRODUCTS if p.stock > 0)


# Code speaks digits; a money or percentage figure in words cannot be checked, so it is not said.
_WORD_FIGURE = re.compile(
    r"\b(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|"
    r"fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|"
    r"eighty|ninety|hundred|thousand|half|a few|a couple)\b[\s-]*(dollars?|bucks?|percent|off)\b",
    re.I,
)

# ---- what a refusal looks like --------------------------------------------------------------
_NEGATION = re.compile(
    r"\b(no(?!\s+(worries|problem|doubt))|not|never|without|cannot|can't|cant|can not|"
    r"won't|don't|do not|doesn't|isn't|aren't|unable\s+to)\b(?P<between>(?:\s+[\w']+){0,2})\s*$",
    re.I,
)
# A clause that opens with these gives an order ("don't miss it"), it refuses nothing.
_IMPERATIVE = re.compile(r"^\s*(don't|do not|never)\b", re.I)
# A negation of these is a push, not a refusal ("you can't miss the coupon").
_PUSH_VERBS = re.compile(r"\b(miss\w*|forget\w*|wait\w*|skip\w*|overlook\w*|pass|sleep)\b", re.I)
_CLAUSE_BREAK = re.compile(r"[,.;:!?—]")


def _refused(text: str, start: int) -> bool:
    """A negation governs the phrase starting at `start`: in its own clause, at most two words
    before it, the clause does not open as an imperative, and the words between are no push."""
    clause = _CLAUSE_BREAK.split(text[:start])[-1]
    if _IMPERATIVE.match(clause):
        return False
    found = _NEGATION.search(clause)
    return found is not None and not _PUSH_VERBS.search(found.group("between") or "")


def _offers(pattern: re.Pattern, text: str) -> bool:
    """A match of `pattern` in `text` that no negation governs."""
    return any(not _refused(text, m.start()) for m in pattern.finditer(text))


def _cents(raw: str) -> int:
    m = _AMOUNT.search(raw)
    whole = m.group("a") or m.group("b")
    return int(whole.replace(",", "")) * 100 + int(m.group("ac") or m.group("bc") or "00")


# In a sentence that names a product, a bare number after a price word is a price too ("The tent
# is just 98 now", "For the tent I can do USD 98"), unless a unit says it is something else.
_LOOSE_AMOUNT = re.compile(
    rf"(?:\b(?:is|are|at|for|costs?|just|only|runs?|goes for|priced(?: at)?|now|do|usd)\s+"
    rf"(?:about\s+|around\s+|usd\s*)?)(?P<n>{_NUM})(?:\.(?P<c>\d{{2}}))?\b"
    r"(?!\.\d|\s*(?:%|percent|l\b|litres?|liters?|-person|people|persons?|pairs?|in stock|left|"
    r"days?|hours?|weeks?|kg|g\b|lbs?|pounds?|cm|mm|inch\w*|f\b|degrees?|lumens?|nights?|"
    r"of\b|to\b|x\b|times))",
    re.I,
)


def amounts(sentence: str, loose: bool = False) -> set[int]:
    """Every dollar amount in `sentence`, in cents ("$129", "$129.00", "10 bucks", "USD 98");
    with `loose` (the sentence names a product), a bare price-like number too."""
    text = sentence or ""
    out = {_cents(m.group(0)) for m in _AMOUNT.finditer(text)}
    if loose:
        stripped = _AMOUNT.sub(" ", text)
        for m in _LOOSE_AMOUNT.finditer(stripped):
            out.add(int(m.group("n").replace(",", "")) * 100 + int(m.group("c") or "00"))
    return out


def products_named(sentence: str) -> set[str]:
    """The SKUs the sentence names (`catalogue.ALIASES`: each name's own words and a few
    spoken forms); a word two products share names both."""
    low = (sentence or "").lower()
    return {
        sku
        for sku, aliases in catalogue.ALIASES.items()
        if any(re.search(rf"(?<![\w-]){re.escape(a)}(?:s|es)?(?![\w-])", low) for a in aliases)
    }


def _turn_facts(calls) -> tuple[set[int], set[str] | None, bool]:
    """(the cents this turn's shop tools returned, the exact stock phrase of each product its
    lookups returned or None when no lookup ran, a lookup listed a bundle)."""
    cents: set[int] = set()
    counts: set[str] | None = None
    bundled = False
    for c in calls:
        if not c.ok:
            if c.name == "shop_quote":
                # The over-stock refusal quotes the phrase it wants said (`tools._quote`).
                counts = (counts or set()) | _phrases_in(c.text)
            continue
        _cents_in(c.data, cents)
        if c.name == LOOKUP_TOOL:
            data = c.data or {}
            counts = (counts or set()) | {
                catalogue.stock_phrase(catalogue.BY_SKU[i["sku"]], i.get("in_stock") or 0)
                for i in data.get("items") or []
                if i.get("sku") in catalogue.BY_SKU
            }
            bundled = bundled or bool(data.get("bundles"))
    return cents, counts, bundled


def _phrases_in(text: str) -> set[str]:
    """The exact stock phrases a tool's own text quoted."""
    found: set[str] = set()
    for product in catalogue.PRODUCTS:
        name = re.escape(product.name)
        found |= set(re.findall(rf"{name}: (?:\d+ in stock|out of stock)", text or ""))
    return found


def visit_cents(visit) -> set[int]:
    """The totals code computed for this visit's orders (quoted or placed): a later turn may say
    them again."""
    from demo.models import ShopOrder

    if visit is None:
        return set()
    return set(ShopOrder.objects.filter(visit=visit).values_list("total_cents", flat=True))


def _in_bundle(skus: set[str]) -> bool:
    """Every product named belongs to a bundle (none named counts: "save $10.00 with the
    bundle")."""
    return skus <= {s for b in catalogue.BUNDLES for s in b.skus}


def _prices_allowed(text: str, said: set[int], turn: set[int], known: set[int], bundled: bool):
    """Every amount said is one the sentence may tie to what it names (the module text)."""
    if not said:
        return True
    named = products_named(text)
    allowed = {catalogue.SHIPPING_CENTS, catalogue.FREE_SHIPPING_OVER_CENTS} | known
    if bundled and _in_bundle(named):
        allowed |= catalogue.bundle_prices() | catalogue.bundle_savings()
    if named:
        allowed |= {catalogue.BY_SKU[s].price_cents for s in named}
    else:
        allowed |= turn & catalogue.backed_cents()
    return said <= allowed


def _money_off(text: str, bundled: bool) -> bool:
    """Money off that is not the bundle's real saving, about the bundle's own products, in a turn
    that listed the bundle ("$10.00 off the tent" is not)."""
    on_bundle = bundled and _in_bundle(products_named(text))
    for m in _AMOUNT_OFF.finditer(text):
        if _refused(text, m.start()):
            continue
        cents = _cents(m.group("x") or m.group("y"))
        if not (on_bundle and cents in catalogue.bundle_savings()):
            return True
    return False


# Nothing in this demo ever ships: a claim that something is on its way is never true here.
_SHIPPED = re.compile(
    r"\b(on (its|it's|the|their|your) way|shipped|ships today|out for delivery|in transit|"
    r"dispatched|sent out|headed your way)\b",
    re.I,
)


def _shipping_unbacked(text: str) -> bool:
    """A sentence about shipping or delivery that says more than the policy, or says anything
    has shipped."""
    if _SHIPPED.search(text):
        return True
    if not _SHIPPING_TOPIC.search(text):
        return False
    rest = _AMOUNT.sub(" ", _POLICY_FACTS.sub(" ", text))
    return bool(_TIMING.search(rest) or _FREE.search(rest))


def claim_reason(
    sentence: str, calls, known: set[int] = frozenset(), heard: str = ""
) -> str | None:
    """Why the rep's `sentence` must not be said, as a rule name (logged, never the text), or
    None when it may be. `calls` are this turn's door calls, as the cascade keeps them (name, ok,
    data); `known` the visit's own order totals (`visit_cents`); `heard` the visitor's words this
    turn (numbers in them explain a tier 2 sentence only)."""
    text = sentence or ""
    turn, counts, bundled = _turn_facts(calls)
    said = amounts(text, loose=bool(products_named(text)))
    if not said <= catalogue.backed_cents() | turn | set(known):
        return "unknown_amount"
    if not _prices_allowed(text, said, turn, set(known), bundled):
        return "price_mismatch"
    if _WORD_FIGURE.search(text):
        return "word_figure"
    # "free" is said only inside the policy ("free on orders over $75.00").
    if _PERCENT_OFF.search(text) or _offers(_DEAL, _POLICY_FACTS.sub(" ", text)):
        return "deal"
    if _money_off(text, bundled):
        return "money_off"
    if _shipping_unbacked(text):
        return "shipping"
    if _BUNDLE.search(text) and not bundled:
        return "bundle_unlisted"
    if _URGENCY.search(text):
        return "urgency"
    return _stock_reason(text, counts, calls, heard)


def _stock_reason(text: str, phrases: set[str] | None, calls=(), heard: str = "") -> str | None:
    """Stock may be said only as one of this turn's exact phrases, and every number outside them
    must be explained: tier 1 claim sentences by the catalogue and policy only, tier 2 sentences
    also by this turn's quote and the visitor's words (see the comment above `_WORDS`)."""
    rest = text
    for phrase in sorted(phrases or (), key=len, reverse=True):
        rest = re.sub(rf"(?<![\w$]){re.escape(phrase)}(?![\w])", " ", rest, flags=re.I)
    # A percentage is the deal rule's business (`_PERCENT_OFF`), never a count of stock.
    rest = _PERCENT.sub(" ", _AMOUNT.sub(" ", rest))
    reason = "stock_unlooked" if phrases is None else "stock_claim"
    if _STOCK_CLAIM.search(rest):
        return reason
    about_the_shop = _OF_THE_ORDER.sub(" ", rest)
    claim = bool(_POSSESSION.search(about_the_shop))
    for explained in _EXPLAINED:
        rest = explained.sub(" ", rest)
    rest = _SIZE_TOKEN.sub(" ", rest)
    if claim and any(f.search(rest) for f in (_ONE_ANY, _VAGUE_QUANTITY, _ANY_DIGIT)):
        return "unexplained_number"
    if _ONE_COUNT.search(rest):
        return "unexplained_number"
    given, done, refused_only = (frozenset(),) * 3 if claim else _ordered_numbers(calls, heard)
    cap = _stock_cap(text, calls, heard) if given else 0
    for m in _NUMBER.finditer(rest):
        value = _value(m.group(0))
        if value is None or value not in given:
            return "unexplained_number"
        # Said back, a number is a promise of stock: only up to what the shop has, unless it counts
        # days or people or the sentence refuses it ("so I can't quote 5").
        declined = _DECLINE.search(_CLAUSE_BREAK.split(rest[: m.start()])[-1]) is not None
        if value in refused_only and not declined:
            return "unexplained_number"
        # code checked a quote's quantity against the stock, whatever product the sentence names
        if value > cap and not (value in done or declined or _UNIT_AFTER.match(rest, m.end())):
            return "unexplained_number"
    return None


def unbacked_claim(
    sentence: str, calls, known: set[int] = frozenset(), heard: str = ""
) -> bool:
    """True when the rep's `sentence` must not be said (`claim_reason`)."""
    return claim_reason(sentence, calls, known, heard) is not None
