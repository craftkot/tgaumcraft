#!/usr/bin/env python3
"""Verify the BETA26 Crucible bubble event, original OGG clips and server wiring."""
from pathlib import Path
import hashlib
import json

ROOT = Path("src/main/resources/assets/thaumcraft")
EXPECTED_BLOBS = {
    "bubble1.ogg": "5595383da9cc2cc12d3cb550906bf4be66177cdd",
    "bubble2.ogg": "fb0655ffea8f6749129d764f4a377e496c6ba3bd",
    "bubble3.ogg": "4e58c841532c7fb8ec43b065df0f6e598e6803c1",
    "bubble4.ogg": "947434f254232da9d7b489a2cf16b4d6677ccb6e",
}

for name, expected in EXPECTED_BLOBS.items():
    data = (ROOT / "sounds" / name).read_bytes()
    actual = hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest()
    assert actual == expected, (name, actual, expected)
    assert data.startswith(b"OggS"), f"{name} is not an OGG stream"

manifest = json.loads((ROOT / "sounds.json").read_text(encoding="utf-8"))
assert manifest["bubble"] == {
    "category": "block",
    "sounds": [
        "thaumcraft:bubble1",
        "thaumcraft:bubble2",
        "thaumcraft:bubble3",
        "thaumcraft:bubble4",
    ],
}

registration = Path(
    "src/neoforge/java/dev/ehtid/thaumcraft/registry/CrucibleBubbleSoundRegistration.java"
).read_text(encoding="utf-8")
assert 'ResourceLocation.fromNamespaceAndPath(ThaumcraftPort.MOD_ID, "bubble")' in registration
assert "SoundEvent.createVariableRangeEvent(ID)" in registration

block = Path(
    "src/neoforge/java/dev/ehtid/thaumcraft/block/CrucibleBlock.java"
).read_text(encoding="utf-8")
call = "if (gainedAspects(before, crucible.getAspects())) playBubbleSound(level, pos);"
assert block.count(call) == 2, "Both player insertion and dropped-item dissolution must emit the sound"
assert "SoundSource.BLOCKS" in block
assert "0.2F, 1.0F + level.getRandom().nextFloat() * 0.4F" in block

game_tests = Path(
    "src/neoforge/java/dev/ehtid/thaumcraft/gametest/CrucibleBubbleSoundGameTests.java"
).read_text(encoding="utf-8")
assert "TC_GAMETEST_CRUCIBLE_BUBBLE_SOUND=PASS" in game_tests
assert "TC_GAMETEST_CRUCIBLE_BUBBLE_SOUND_COLD_REJECT=PASS" in game_tests

print("BETA26 Crucible bubble: four exact original OGG blobs, random sound manifest, BLOCKS/0.2/pitch 1.0..1.4 and both server insertion paths: PASS")
