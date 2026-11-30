#!/usr/bin/env python3
"""Positive/negative controls for four-clip BETA26 Crucible bubble PCM matching."""
from pathlib import Path

import numpy as np

from match_crucible_bubble_audio_pcm import check_samples, stretch
from match_page_audio_pcm import RATE, active_clip, decode

SOURCE_DIR = Path("src/main/resources/assets/thaumcraft/sounds")
sources = {
    f"bubble{i}.ogg": decode(SOURCE_DIR / f"bubble{i}.ogg")
    for i in range(1, 5)
}

rng = np.random.default_rng(20261130)
quiet = rng.normal(0.0, 0.0002, RATE * 2)
for name, source in sources.items():
    pitch = 1.237
    template = stretch(active_clip(source), pitch)
    event = rng.normal(0.0, 0.0002, max(RATE * 6, len(template) + RATE * 2))
    offset = RATE
    event[offset:offset + len(template)] += template * 0.45
    matched, correlation, actual_pitch = check_samples(quiet, event, sources)
    assert matched in sources, (name, matched)
    assert correlation > 0.95, (name, correlation)
    assert abs(actual_pitch - pitch) <= 0.015, (name, actual_pitch)

noise = rng.normal(0.0, 0.0002, RATE * 6)
try:
    check_samples(quiet, noise, sources)
except AssertionError:
    print("CRUCIBLE_BUBBLE_PCM_NOISE_NEGATIVE=PASS")
else:
    raise AssertionError("Noise-only PCM was incorrectly accepted as a BETA26 bubble")

print("Four BETA26 bubble clips: exact-source synthetic pitch positives and noise negative: PASS")
