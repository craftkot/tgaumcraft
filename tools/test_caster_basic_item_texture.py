#!/usr/bin/env python3
"""Regression for the BETA26 basic-caster item texture's 1.21 block-atlas path."""
from __future__ import annotations

import hashlib
import json
import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "src/main/resources/assets/thaumcraft"
ARMOR_TEXTURE = ASSETS / "textures/entity/armor/caster_basic.png"
ITEM_TEXTURE = ASSETS / "textures/item/caster_basic.png"
ITEM_MODEL = ASSETS / "models/item/caster_basic.json"
PARENT_MODEL = ASSETS / "models/item/caster_gauntlet.json"

armor_bytes = ARMOR_TEXTURE.read_bytes()
item_bytes = ITEM_TEXTURE.read_bytes()
assert armor_bytes.startswith(b"\x89PNG\r\n\x1a\n"), "BETA26 armor texture is not PNG"
assert item_bytes == armor_bytes, "item-atlas copy must remain byte-identical to BETA26 source"
width, height = struct.unpack(">II", armor_bytes[16:24])
assert (width, height) == (32, 32), f"unexpected BETA26 caster texture dimensions: {width}x{height}"

item_model = json.loads(ITEM_MODEL.read_text(encoding="utf-8"))
parent_model = json.loads(PARENT_MODEL.read_text(encoding="utf-8"))
assert item_model.get("parent") == "thaumcraft:item/caster_gauntlet"
assert item_model.get("textures", {}).get("skin") == "thaumcraft:item/caster_basic", (
    "inventory model must resolve its skin through the item atlas, not textures/entity/armor"
)
faces = [
    face
    for element in parent_model.get("elements", [])
    for face in element.get("faces", {}).values()
]
assert faces, "caster gauntlet parent model has no textured faces"
assert all(face.get("texture") == "#skin" for face in faces), (
    "parent model no longer consumes the child skin texture override"
)

for model_path in (ASSETS / "models/item").glob("*.json"):
    source = model_path.read_text(encoding="utf-8")
    assert "thaumcraft:entity/armor/caster_basic" not in source, (
        f"{model_path.relative_to(ROOT)} still points an item model at the armor-only atlas path"
    )

print(
    "CASTER_BASIC_ITEM_ATLAS_TEXTURE=PASS "
    f"dimensions={width}x{height} sha1={hashlib.sha1(item_bytes).hexdigest()}"
)

# BETA26 ItemsTC.filter used its own 16x16 sprite, not the tube-filter block icon.
FILTER_TEXTURE = ASSETS / "textures/item/filter.png"
FILTER_MODEL = ASSETS / "models/item/filter.json"
filter_bytes = FILTER_TEXTURE.read_bytes()
assert filter_bytes.startswith(b"\x89PNG\r\n\x1a\n"), "BETA26 filter texture is not PNG"
filter_width, filter_height = struct.unpack(">II", filter_bytes[16:24])
assert (filter_width, filter_height) == (16, 16), (
    f"unexpected BETA26 filter dimensions: {filter_width}x{filter_height}"
)
filter_blob_sha1 = hashlib.sha1(
    b"blob " + str(len(filter_bytes)).encode("ascii") + b"\0" + filter_bytes
).hexdigest()
assert filter_blob_sha1 == "8560fd67fcf857acb32b5805300a4503ec69e64d", (
    "filter item texture must remain byte-identical to the pinned BETA26 asset"
)
filter_model = json.loads(FILTER_MODEL.read_text(encoding="utf-8"))
assert filter_model.get("parent") == "minecraft:item/generated"
assert filter_model.get("textures", {}).get("layer0") == "thaumcraft:item/filter", (
    "ItemsTC.filter must use its own original filter sprite, not tube_filter"
)
assert (ASSETS / "textures/item/tube_filter.png").read_bytes() != filter_bytes, (
    "filter item sprite must not alias the tube-filter block texture"
)
print(
    "FILTER_ITEM_TEXTURE=PASS "
    f"dimensions={filter_width}x{filter_height} git_blob_sha1={filter_blob_sha1}"
)
