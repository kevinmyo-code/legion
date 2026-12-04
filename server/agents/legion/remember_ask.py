"""The phone's `RememberAsk` (`app/.../memory/RememberAsk.kt`, issue #454), ported: the facts a
person's own words ask to be kept ("remember that X", "keep in mind X", "don't forget X", "X,
remember that"). The router sends a turn holding one to the concierge, the one specialist with
`remember`, so every ask the phone keeps from his words is also one the engine saves and confirms
(voice-natural review r2). The same rules in the same order as the Kotlin; the regexes and the
Kotlin test's cases are pinned against it by `tests/test_agents_remember_ask.py`.

Never a question ("do you remember...", "remember when..."), never "remember to..." (a reminder,
the day tools' job), and never a fact of a single word.
"""

from __future__ import annotations

import re

MAX_CHARS = 300

_I = re.IGNORECASE
_SENTENCE_END = re.compile(r"(?<=[.!?])\s+")
_LEAD = re.compile(
    r"^(?:(?:hey|hi|ok|okay|so|and|also|oh|alright|right|um|uh|well|actually|please|just|"
    r"can you|could you|will you|would you|i want you to|i need you to|i'?d like you to)"
    r"\b[,]?\s+)+",
    _I,
)
# Kotlin's `[\p{L}][\p{L}'-]{1,20}`: Python's `re` has no \p{L}, and `[^\W\d_]` is a letter.
_NAME_COMMA = re.compile(r"^[^\W\d_](?:[^\W\d_]|['-]){1,20},\s+")
_ASK = re.compile(
    r"^(?:remember|keep in mind|don'?t forget|do not forget)\b(?:\s+(?:that|this)\b)?[\s,:-]*", _I
)
# Only after a comma, a semicolon, a dash or on its own: "I'll try to remember that" is not an ask.
_TRAILING_ASK = re.compile(
    r"(?:^|\s*[,;-]\s*)(?:(?:please|so)\s+)?(?:remember (?:that|this|it)|"
    r"keep (?:that|this|it) in mind|"
    r"don'?t forget (?:that|this|it))(?:\s+for me)?(?:,?\s+(?:please|okay|ok))?[.!]*$",
    _I,
)
_NOT_A_FACT = re.compile(
    r"^(?:to|when|what|where|who|whom|whose|why|how|which|if|whether|me|you|us|time|the time|"
    r"the day|the night)\b",
    _I,
)
_TAIL = re.compile(r"(?:[,\s]+(?:please|for me|okay|ok|thanks|thank you))+[.!]*$", _I)
_WHITESPACE = re.compile(r"\s+")


def facts(words: str) -> list[str]:
    """The facts `words` asks to be kept, in his words and in the order he said them; [] when
    none."""
    calm = _WHITESPACE.sub(" ", (words or "").strip())
    sentences = [s for s in _SENTENCE_END.split(calm) if s.strip()]
    out: list[str] = []
    for i, sentence in enumerate(sentences):
        fact = _leading(sentence)
        if fact is None:
            fact = _trailing(sentence, sentences[i - 1] if i > 0 else None)
        if fact is not None:
            out.append(fact)
    return list(dict.fromkeys(out))


def asks_to_save(words: str) -> bool:
    """True when `words` ask for a fact to be kept. A curly apostrophe ("don’t forget") reads as a
    straight one, as the router reads every turn."""
    return bool(facts((words or "").replace("\N{RIGHT SINGLE QUOTATION MARK}", "'")))


def _leading(sentence: str) -> str | None:
    rest = _LEAD.sub("", sentence.strip(), count=1)
    # A name and a comma ("Alfred, remember..."), never the ask's own word ("Remember, ...").
    if not _ASK.search(rest):
        rest = _LEAD.sub("", _NAME_COMMA.sub("", rest, count=1), count=1)
    ask = _ASK.search(rest)
    return _fact(rest[ask.end() :]) if ask else None


def _trailing(sentence: str, before: str | None) -> str | None:
    ask = _TRAILING_ASK.search(sentence)
    if ask is None:
        return None
    head = sentence[: ask.start()].strip()
    if _word_count(head) > 1:
        return _fact(_LEAD.sub("", head, count=1))
    # "Hey, remember that." stands alone as much as "Remember that." does.
    return _fact(before) if before is not None else None


def _fact(raw: str) -> str | None:
    text = _TAIL.sub("", raw.strip()).strip().rstrip(".!,; ").strip()
    keep = (
        not text.endswith("?")
        and not _NOT_A_FACT.search(text)
        and _word_count(text) >= 2
        and len(text) <= MAX_CHARS
    )
    return text[0].upper() + text[1:] if keep else None


def _word_count(text: str) -> int:
    return len(text.split())
