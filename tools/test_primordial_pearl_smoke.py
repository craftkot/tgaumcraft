#!/usr/bin/env python3
"""Offline contract tests for the generated primordial-pearl real-client smoke."""
from __future__ import annotations

from pathlib import Path

from client_primordial_pearl_smoke import ANCHOR, generate

ROOT = Path(__file__).resolve().parents[1]
source = (ROOT / "tools/client_smoke.sh").read_text(encoding="utf-8")
generated = generate(source)

assert source.count(ANCHOR) == 1
for marker in (
    "hotbar.0 with thaumcraft:primordial_pearl[minecraft:damage=0]",
    "hotbar.1 with thaumcraft:primordial_pearl[minecraft:damage=3]",
    "hotbar.2 with thaumcraft:primordial_pearl[minecraft:damage=6]",
    "TC_PRIMORDIAL_PEARL_SLOT0=PASS",
    "TC_PRIMORDIAL_PEARL_SLOT1=PASS",
    "TC_PRIMORDIAL_PEARL_SLOT2=PASS",
    "PRIMORDIAL_PEARL_REAL_CLIENT_MODEL_VARIANTS=PASS",
):
    assert marker in generated, f"generated client smoke is missing {marker}"
assert generated.index("TC_PRIMORDIAL_PEARL_SLOT0=PASS") < generated.index("PRIMORDIAL_PEARL_SCREENSHOT")
assert "compare -metric AE" in generated
assert "rectangle 0,26 31,31" in generated, "durability-bar pixels must be excluded from model comparison"
assert "hotbar.8" in generated, "selected-slot outline must be kept away from the measured icons"

print("PRIMORDIAL_PEARL_CLIENT_SMOKE_CONTRACT=PASS")
