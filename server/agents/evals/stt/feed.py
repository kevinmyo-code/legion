"""A clip fed to a streaming session the way the phone sends it (`EngineUtterance.kt`).

The phone holds the audio it captures while its stream opens and sends that first, in one burst;
then 100 ms pieces as he speaks; then the silence its end-of-turn rule waits for before it sends
the end frame. `phone_feed` does the same, paced by the clock, and leaves the end signal
(`session.finish()`) to the caller.
"""

from __future__ import annotations

import time
from collections.abc import Callable

BYTES_PER_MS = 32  # 16 kHz, 16-bit mono
PIECE_MS = 100
HELD_MS = 500
TAIL_MS = 700


def phone_feed(
    session,
    pcm: bytes,
    *,
    held_ms: int = HELD_MS,
    tail_ms: int = TAIL_MS,
    sleep: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> None:
    held = min(held_ms * BYTES_PER_MS, len(pcm))
    if held:
        session.feed(pcm[:held])
    rest = pcm[held:] + b"\x00\x00" * (tail_ms * BYTES_PER_MS // 2)
    piece = PIECE_MS * BYTES_PER_MS
    start = clock()
    for n, offset in enumerate(range(0, len(rest), piece), 1):
        due = start + n * PIECE_MS / 1000
        sleep(max(due - clock(), 0))
        session.feed(rest[offset : offset + piece])
