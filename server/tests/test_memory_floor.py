"""The recall floor (#539): the cosines of made-up related and unrelated pairs, measured once
(2026-12-01, gemini-embedding-2 at 768, the code's prefixes), run through `scoring.semantic`.

The sets overlap (a related 0.662 under an unrelated 0.714), so no floor separates them. The floor
sits above every unrelated pair because a missed meaning match falls back to words while a false
one is spoken as a memory. The head unit's `HybridRecallFloorTest` holds the same table.
"""

from __future__ import annotations

from member_memory import scoring

# Question vs. a memory that answers it ("what car do I drive" / "a grey hatchback").
RELATED = [
    0.829, 0.731, 0.813, 0.811, 0.803, 0.800, 0.780, 0.751,
    0.725, 0.830, 0.827, 0.724, 0.820, 0.789, 0.743, 0.753,
    0.817, 0.782, 0.769, 0.809, 0.796, 0.662, 0.783, 0.723,
    0.759, 0.812, 0.783, 0.756, 0.791, 0.822, 0.800, 0.766,
    0.714, 0.753, 0.728, 0.779, 0.785,
]
# Same-topic-word distractors and plain mismatches ("what car do I drive" / "the car park is full").
UNRELATED = [
    0.567, 0.602, 0.607, 0.574, 0.631, 0.609, 0.605, 0.601,
    0.640, 0.549, 0.602, 0.647, 0.687, 0.676, 0.666, 0.607,
    0.661, 0.649, 0.699, 0.672, 0.617, 0.697, 0.649, 0.676,
    0.609, 0.673, 0.714, 0.708, 0.697, 0.672, 0.672, 0.665,
    0.698, 0.665, 0.621, 0.681, 0.674, 0.654, 0.706, 0.651,
]


def test_floor_and_full_are_the_measured_bounds():
    assert (scoring.SEMANTIC_FLOOR, scoring.SEMANTIC_FULL) == (0.72, 0.82)


def test_no_unrelated_pair_passes_the_gate():
    assert max(UNRELATED) < scoring.SEMANTIC_FLOOR
    assert [c for c in UNRELATED if scoring.semantic(c) > 0.0] == []


def test_related_pairs_above_the_floor_pass_and_two_fall_back_to_words():
    passing = [c for c in RELATED if c > scoring.SEMANTIC_FLOOR]
    assert all(scoring.semantic(c) > 0.0 for c in passing)
    # By design: these two score 0 on meaning and are left to the lexical share.
    assert sorted(c for c in RELATED if scoring.semantic(c) == 0.0) == [0.662, 0.714]
    assert len(passing) == len(RELATED) - 2
