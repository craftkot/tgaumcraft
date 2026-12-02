#!/usr/bin/env python3
"""Attribute real Minecraft PCM to one of the four exact BETA26 Crucible bubble clips."""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path

import numpy as np

from match_page_audio_pcm import RATE, active_clip, best_match, decode

ORIGINAL_GIT_BLOBS = {
    "bubble1.ogg": "5595383da9cc2cc12d3cb550906bf4be66177cdd",
    "bubble2.ogg": "fb0655ffea8f6749129d764f4a377e496c6ba3bd",
    "bubble3.ogg": "4e58c841532c7fb8ec43b065df0f6e598e6803c1",
    "bubble4.ogg": "947434f254232da9d7b489a2cf16b4d6677ccb6e",
}
PITCHES = np.linspace(1.0, 1.4, 81)
MIN_CORRELATION = 0.20
MIN_MARGIN = 0.08


def stretch(source: np.ndarray, pitch: float) -> np.ndarray:
    """Match Minecraft's pitch multiplier by resampling the source waveform."""
    indices = np.arange(int(len(source) / pitch), dtype=np.float64) * pitch
    return np.interp(indices, np.arange(len(source)), source)


def check_samples(
    quiet: np.ndarray,
    event: np.ndarray,
    sources: dict[str, np.ndarray],
) -> tuple[str, float, float]:
    if len(quiet) < RATE * 1.2:
        raise AssertionError("Baseline PCM is too short to establish ambient correlation")
    if len(event) < RATE * 3:
        raise AssertionError("Event PCM is too short for the original bubble waveform")

    candidates = []
    for name, source in sources.items():
        clip = active_clip(source)
        for pitch in PITCHES:
            template = stretch(clip, float(pitch))
            found = best_match(event, template)
            if found is None:
                continue
            background = best_match(quiet, template)
            baseline = background[0] if background else 0.0
            correlation, offset = found
            candidates.append((
                correlation - baseline,
                correlation,
                baseline,
                offset,
                float(pitch),
                name,
            ))

    if not candidates:
        raise AssertionError("PCM capture is shorter than every original bubble clip")

    ranked = sorted(candidates, key=lambda row: (row[0], row[1]), reverse=True)
    margin, correlation, baseline, offset, pitch, name = ranked[0]
    print(
        f"CRUCIBLE_BUBBLE_SOURCE_CANDIDATE={name} correlation={correlation:.4f} "
        f"baseline={baseline:.4f} margin={margin:.4f} offset={offset:.3f}s "
        f"pitch={pitch:.4f}"
    )
    if correlation < MIN_CORRELATION or margin < MIN_MARGIN:
        for rank, row in enumerate(ranked[:5], 1):
            print(
                f"CRUCIBLE_BUBBLE_TOP_{rank} clip={row[5]} correlation={row[1]:.4f} "
                f"baseline={row[2]:.4f} offset={row[3]:.3f}s pitch={row[4]:.4f}"
            )
        print(
            f"CRUCIBLE_BUBBLE_PCM_DIAGNOSTICS event_rms={np.sqrt(np.mean(event * event)):.6f} "
            f"quiet_rms={np.sqrt(np.mean(quiet * quiet)):.6f}"
        )
        raise AssertionError(
            "Real Minecraft PCM is not attributable to an original BETA26 bubble clip"
        )
    if not np.any(np.abs(event) > 0.001):
        raise AssertionError("Captured bubble event PCM is silent")
    if not 1.0 <= pitch <= 1.4:
        raise AssertionError(f"Matched pitch is outside the BETA26 range: {pitch:.4f}")

    print(
        f"CRUCIBLE_BUBBLE_ORIGINAL_PCM=PASS clip={name} "
        f"correlation={correlation:.4f} pitch={pitch:.4f}"
    )
    return name, correlation, pitch


def check_files(
    baseline: Path,
    event: Path,
    source_dir: Path,
) -> tuple[str, float, float]:
    sources = {}
    for name, expected_blob in ORIGINAL_GIT_BLOBS.items():
        path = source_dir / name
        data = path.read_bytes()
        actual_blob = hashlib.sha1(
            b"blob " + str(len(data)).encode() + b"\0" + data
        ).hexdigest()
        if actual_blob != expected_blob:
            raise AssertionError(
                f"{name} is not the byte-identical BETA26 original: {actual_blob}"
            )
        sources[name] = decode(path)

    return check_samples(
        decode(baseline, raw=True),
        decode(event, raw=True),
        sources,
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("event", type=Path)
    parser.add_argument("source_dir", type=Path)
    args = parser.parse_args()
    check_files(args.baseline, args.event, args.source_dir)
