#!/usr/bin/env python3
"""Makes app/src/main/res/raw/beep.wav, the alarm sound for when no other can be played."""
import math
import pathlib
import struct
import wave

RATE = 22_050
OUT = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/res/raw/beep.wav"


def sample(t):
    """Two beeps of 0.12 s at 0 and 0.25 s, then silence up to 1 s."""
    for start in (0.0, 0.25):
        x = t - start
        if 0 <= x < 0.12:
            edge = min(1.0, x / 0.008, (0.12 - x) / 0.008)
            return edge * (0.6 * math.sin(2 * math.pi * 880 * x) + 0.25 * math.sin(2 * math.pi * 1760 * x))
    return 0.0


OUT.parent.mkdir(parents=True, exist_ok=True)
with wave.open(str(OUT), "wb") as out:
    out.setparams((1, 2, RATE, 0, "NONE", ""))
    out.writeframes(b"".join(struct.pack("<h", int(32_000 * sample(i / RATE))) for i in range(RATE)))
