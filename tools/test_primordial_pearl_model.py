#!/usr/bin/env python3
"""Verify the three BETA26 primordial-pearl models and byte-identical animated sprites."""
from __future__ import annotations

import hashlib
import json
import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "src/main/resources/assets/thaumcraft"
MODELS = ASSETS / "models/item"
TEXTURES = ASSETS / "textures/item"

EXPECTED = {
    "primordial_pearl.png": "24383233fd953b96b144054457a8b514b7682a91",
    "primordial_pearl.png.mcmeta": "4f0718ac967ab3f0285a8d13a57f8fa96bfba55a",
    "primordial_pearl_nodule.png": "4c39f959a20168be9985a602039d6911a71b10a1",
    "primordial_pearl_nodule.png.mcmeta": "0d80b6b07f7bfdba69618679c4acaf6d3e29e0db",
    "primordial_pearl_mote.png": "7368f093ec9489449d0c39f59527e310cf7f62b6",
    "primordial_pearl_mote.png.mcmeta": "f6e326dbb042e02401f593fb16409b75704e6553",
}


def git_blob_sha1(data: bytes) -> str:
    header = b"blob " + str(len(data)).encode("ascii") + b"\0"
    return hashlib.sha1(header + data).hexdigest()


dimensions: dict[str, tuple[int, int]] = {}
for filename, expected_sha in EXPECTED.items():
    data = (TEXTURES / filename).read_bytes()
    actual_sha = git_blob_sha1(data)
    assert actual_sha == expected_sha, (
        f"{filename} is not the pinned BETA26 source asset: {actual_sha}"
    )
    if filename.endswith(".png"):
        assert data.startswith(b"\x89PNG\r\n\x1a\n"), f"{filename} is not PNG"
        width, height = struct.unpack(">II", data[16:24])
        assert width == 16 and height >= width and height % width == 0, (
            f"{filename} is not a valid vertical 16px BETA26 animation strip: {width}x{height}"
        )
        dimensions[filename] = (width, height)
    else:
        metadata = json.loads(data.decode("utf-8"))
        assert set(metadata) == {"animation"}
        assert isinstance(metadata["animation"], dict)

assert len({EXPECTED[name] for name in (
    "primordial_pearl.png",
    "primordial_pearl_nodule.png",
    "primordial_pearl_mote.png",
)}) == 3, "the three BETA26 forms must use distinct sprites"

expected_animation = {
    "primordial_pearl.png.mcmeta": {},
    "primordial_pearl_nodule.png.mcmeta": {"frametime": 2},
    "primordial_pearl_mote.png.mcmeta": {},
}
for filename, animation in expected_animation.items():
    metadata = json.loads((TEXTURES / filename).read_text(encoding="utf-8"))
    assert metadata == {"animation": animation}, f"{filename} changed its BETA26 frame timing"

root_model = json.loads((MODELS / "primordial_pearl.json").read_text(encoding="utf-8"))
assert root_model.get("parent") == "minecraft:item/generated"
assert root_model.get("textures", {}).get("layer0") == "thaumcraft:item/primordial_pearl"
overrides = root_model.get("overrides", [])
expected_overrides = [
    (0.0, "thaumcraft:item/primordial_pearl_0"),
    (1.0, "thaumcraft:item/primordial_pearl_1"),
    (2.0, "thaumcraft:item/primordial_pearl_2"),
]
assert len(overrides) == len(expected_overrides), "primordial pearl must expose exactly three model overrides"
for override, (value, model_name) in zip(overrides, expected_overrides, strict=True):
    assert override.get("predicate") == {"thaumcraft:type": value}
    assert override.get("model") == model_name

expected_layers = {
    "primordial_pearl_0.json": "thaumcraft:item/primordial_pearl",
    "primordial_pearl_1.json": "thaumcraft:item/primordial_pearl_nodule",
    "primordial_pearl_2.json": "thaumcraft:item/primordial_pearl_mote",
}
for filename, texture in expected_layers.items():
    model = json.loads((MODELS / filename).read_text(encoding="utf-8"))
    assert model.get("parent") == "minecraft:item/generated"
    assert model.get("textures", {}).get("layer0") == texture
    assert "thaumcraft:items/" not in json.dumps(model)

property_source = (
    ROOT / "src/neoforge/java/dev/ehtid/thaumcraft/client/PrimordialPearlModelProperties.java"
).read_text(encoding="utf-8")
assert "@EventBusSubscriber(" in property_source and "value = Dist.CLIENT" in property_source
assert "FMLClientSetupEvent" in property_source and "event.enqueueWork" in property_source
assert "ItemProperties.register(" in property_source
assert 'ResourceLocation.fromNamespaceAndPath(ThaumcraftPort.MOD_ID, "type")' in property_source
assert "ThaumcraftItems.PRIMORDIAL_PEARL.get()" in property_source
assert "PrimordialPearlLogic.formForDamage(stack.getDamageValue()).ordinal()" in property_source

registry = (
    ROOT / "src/neoforge/java/dev/ehtid/thaumcraft/registry/ThaumcraftItems.java"
).read_text(encoding="utf-8")
assert 'registerSimpleItem(\n            "primordial_pearl"' in registry
assert ".durability(8)" in registry

logic = (
    ROOT / "src/main/java/dev/ehtid/thaumcraft/port/core/PrimordialPearlLogic.java"
).read_text(encoding="utf-8")
assert "public static final int MAX_DAMAGE = 8;" in logic
assert "if (damage < 3) return Form.PEARL;" in logic
assert "if (damage < 6) return Form.NODULE;" in logic

core_test = (
    ROOT / "src/test/java/dev/ehtid/thaumcraft/port/core/CoreParityTest.java"
).read_text(encoding="utf-8")
for damage in (0, 2, 3, 5, 6, 7):
    assert f"formForDamage({damage})" in core_test, (
        f"CoreParityTest no longer covers primordial pearl damage boundary {damage}"
    )

print(
    "PRIMORDIAL_PEARL_MODEL_PARITY=PASS variants=3 "
    f"animation_strips={dimensions}"
)
