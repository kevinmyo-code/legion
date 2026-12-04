"""One transcript scored against the line that was spoken.

`normalise()` forgives what is formatting, not hearing: number words and digits ("twelve" and
"12"), clock times ("4:00", "four o'clock" and "4"), and money ("$15" and "fifteen dollars").
`score()` says whether the words match once normalised, the word error rate, and what kind of
difference there is:

- `ok`: the same words as written;
- `number_format`: different only in how numbers were written;
- `missing`: words left out, nothing else wrong;
- `word`: any other difference;
- `empty`: no words came back;
- `gated`: the engine's own noise gate kept the clip back.
"""

from __future__ import annotations

import re
from dataclasses import dataclass

_UNITS = (
    "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen "
    "fifteen sixteen seventeen eighteen nineteen"
).split()
_TENS = "twenty thirty forty fifty sixty seventy eighty ninety".split()
NUMBER_WORDS = {w: n for n, w in enumerate(_UNITS)} | {w: 20 + 10 * i for i, w in enumerate(_TENS)}


def _raw(text: str) -> list[str]:
    return re.findall(r"[a-z0-9]+", text.lower().replace("’", "'").replace("'", ""))


def normalise(text: str) -> list[str]:
    text = text.lower().replace("’", "'")
    text = re.sub(r"\$(\d+)(?:\.00)?\b", r"\1 dollars", text)
    text = re.sub(r"\b(\d{1,2}):00\b", r"\1", text)
    text = re.sub(r"\bo'?\s?clock\b", " ", text)
    out: list[str] = []
    tens = False  # the last word was a tens word ("twenty"), so a unit after it adds to it
    for word in _raw(text):
        value = NUMBER_WORDS.get(word)
        if value is not None and tens and 0 < value < 10:
            out[-1] = str(int(out[-1]) + value)
            tens = False
        elif value is not None:
            out.append(str(value))
            tens = value >= 20
        else:
            out.append(word)
            tens = False
    return out


def _distance(a: list[str], b: list[str]) -> int:
    row = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        prev, row[0] = row[0], i
        for j, y in enumerate(b, 1):
            prev, row[j] = row[j], min(row[j] + 1, row[j - 1] + 1, prev + (x != y))
    return row[-1]


def _subsequence(short: list[str], long: list[str]) -> bool:
    it = iter(long)
    return all(word in it for word in short)


@dataclass(frozen=True)
class ClipScore:
    exact: bool
    wer: float
    diff_class: str


def score(expected: str, heard: str, *, gated: bool = False) -> ClipScore:
    want, got = normalise(expected), normalise(heard)
    wer = _distance(want, got) / max(len(want), 1)
    if gated:
        return ClipScore(False, 1.0, "gated")
    if not got:
        return ClipScore(False, 1.0, "empty")
    if _raw(expected) == _raw(heard):
        return ClipScore(True, 0.0, "ok")
    if want == got:
        return ClipScore(True, 0.0, "number_format")
    if len(got) < len(want) and _subsequence(got, want):
        return ClipScore(False, wer, "missing")
    return ClipScore(False, wer, "word")
