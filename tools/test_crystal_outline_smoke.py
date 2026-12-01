#!/usr/bin/env python3
"""Static, geometric and rotation-contract tests for crystal outline client smoke."""
import json
import math
from pathlib import Path

from client_crystal_outline_smoke import (
    FACE_CASES,
    MESH_CAMERA_FEET,
    MESH_AIM,
    SUPPORT_BLOCK_FOR_FACE,
    MULTI_FACE_AIM,
    MULTI_FACE_PLAYER,
    PLAYER_EYE_HEIGHT,
    ray_probe_point,
    ray_probe_distance,
    ray_endpoint_at_reach,
    CLIENT_BLOCK_PICK_REACH,
    build_body,
    rotation_for_ray,
    parse_block_interaction_range,
)
from verify_crystal_mesh_screenshots import run_synthetic_tests

run_synthetic_tests()

assert tuple(case[0] for case in FACE_CASES) == (
    "up", "down", "east", "west", "south", "north"
)
assert SUPPORT_BLOCK_FOR_FACE["north"] == "minecraft:sandstone"
assert SUPPORT_BLOCK_FOR_FACE["south"] == "minecraft:nether_bricks"
assert all(SUPPORT_BLOCK_FOR_FACE[f] == "minecraft:stone" for f in ("up", "down", "east", "west"))
assert set(MESH_CAMERA_FEET) == {case[0] for case in FACE_CASES}
for face, feet in MESH_CAMERA_FEET.items():
    eye = (feet[0], feet[1] + PLAYER_EYE_HEIGHT, feet[2])
    assert 3.5 <= math.dist(eye, MESH_AIM) <= 5.0, (face, eye)


# Minecraft 1.21.1's Brigadier output is "Value of attribute ... for entity Dev is 5.0",
# not the older "Dev has a value of 5.0" wording assumed by the original smoke parser.
assert parse_block_interaction_range(
    "[System] [CHAT] Value of attribute Block Interaction Range for entity Dev is 5.0"
) == 5.0
assert parse_block_interaction_range("Dev has a value of 5.0") == 5.0
assert parse_block_interaction_range(
    "Value of attribute Entity Interaction Range for entity Dev is 5.0"
) is None
assert parse_block_interaction_range(
    "Value of attribute Block Interaction Range for entity Dev is 4.5"
) == 4.5


def in_selected_half(face, point):
    x, y, z = point
    if face == "up":
        return y >= 151.5
    if face == "down":
        return y <= 151.5
    if face == "east":
        return x >= 250.5
    if face == "west":
        return x <= 250.5
    if face == "south":
        return z >= 251.5
    if face == "north":
        return z <= 251.5
    raise AssertionError(face)


def in_crystal(point):
    x, y, z = point
    return 250 <= x <= 251 and 151 <= y <= 152 and 251 <= z <= 252


def bounds_for_face(face):
    return {
        "up": ((250, 151.5, 251), (251, 152, 252)),
        "down": ((250, 151, 251), (251, 151.5, 252)),
        "east": ((250.5, 151, 251), (251, 152, 252)),
        "west": ((250, 151, 251), (250.5, 152, 252)),
        "south": ((250, 151, 251.5), (251, 152, 252)),
        "north": ((250, 151, 251), (251, 152, 251.5)),
    }[face]


def segment_intersects_bounds(player_feet, aim, bounds):
    """Slab-test the entire eye-to-aim segment against a world-space AABB."""
    origin = (player_feet[0], player_feet[1] + PLAYER_EYE_HEIGHT, player_feet[2])
    low, high = bounds
    t_min, t_max = 0.0, 1.0
    for axis in range(3):
        delta = aim[axis] - origin[axis]
        if abs(delta) < 1.0e-12:
            if origin[axis] < low[axis] or origin[axis] > high[axis]:
                return False
            continue
        first = (low[axis] - origin[axis]) / delta
        last = (high[axis] - origin[axis]) / delta
        if first > last:
            first, last = last, first
        t_min = max(t_min, first)
        t_max = min(t_max, last)
        if t_min > t_max:
            return False
    return t_max >= 0.0 and t_min <= 1.0


def expected_direction(player_feet, aim):
    dx = aim[0] - player_feet[0]
    dy = aim[1] - (player_feet[1] + PLAYER_EYE_HEIGHT)
    dz = aim[2] - player_feet[2]
    length = math.sqrt(dx * dx + dy * dy + dz * dz)
    assert length > 0
    return dx / length, dy / length, dz / length


def direction_from_rotation(yaw, pitch):
    yaw_r = math.radians(yaw)
    pitch_r = math.radians(pitch)
    return (
        -math.sin(yaw_r) * math.cos(pitch_r),
        -math.sin(pitch_r),
        math.cos(yaw_r) * math.cos(pitch_r),
    )


def assert_ray_rotation(player_feet, aim):
    yaw, pitch = rotation_for_ray(player_feet, aim)
    assert -180.0 <= yaw <= 180.0, (yaw, pitch)
    assert -90.0 <= pitch <= 90.0, (yaw, pitch)
    actual = direction_from_rotation(yaw, pitch)
    expected = expected_direction(player_feet, aim)
    assert max(abs(a - b) for a, b in zip(actual, expected)) < 1.0e-9, (
        player_feet, aim, yaw, pitch, actual, expected
    )


def assert_ray_probe_inside_cell(player_feet, aim):
    distance = ray_probe_distance(player_feet, aim)
    origin = (player_feet[0], player_feet[1] + PLAYER_EYE_HEIGHT, player_feet[2])
    full_length = math.dist(origin, aim)
    assert 0.0 < distance < full_length, (player_feet, aim, distance, full_length)
    point = ray_probe_point(player_feet, aim)
    assert in_crystal(point), (player_feet, aim, distance, point)


for face, support, miss, miss_aim, hit, hit_aim in FACE_CASES:
    assert len(support) == len(miss) == len(miss_aim) == len(hit) == len(hit_aim) == 3
    assert in_crystal(miss_aim) and in_crystal(hit_aim), face
    assert not in_selected_half(face, miss_aim), (face, "miss target entered selected half")
    assert in_selected_half(face, hit_aim), (face, "hit target missed selected half")
    assert miss == hit, (face, "miss and hit must share a grounded origin")
    assert miss_aim != hit_aim, face
    selected_bounds = bounds_for_face(face)
    assert not segment_intersects_bounds(miss, miss_aim, selected_bounds), (
        face, "miss target segment crosses the selected half", miss, miss_aim
    )
    assert segment_intersects_bounds(hit, hit_aim, selected_bounds), (
        face, "hit target segment never enters the selected half", hit, hit_aim
    )
    # Minecraft's actual client continues the ray to its full block-interaction
    # reach, even when the diagnostic sample/aim point is already inside the cell.
    miss_pick_endpoint = ray_endpoint_at_reach(miss, miss_aim, CLIENT_BLOCK_PICK_REACH)
    hit_pick_endpoint = ray_endpoint_at_reach(hit, hit_aim, CLIENT_BLOCK_PICK_REACH)
    assert not segment_intersects_bounds(miss, miss_pick_endpoint, selected_bounds), (
        face, "full client miss ray enters the selected half", miss, miss_pick_endpoint
    )
    assert segment_intersects_bounds(hit, hit_pick_endpoint, selected_bounds), (
        face, "full client hit ray never enters the selected half", hit, hit_pick_endpoint
    )
    assert_ray_rotation(miss, miss_aim)
    assert_ray_rotation(hit, hit_aim)
    assert_ray_probe_inside_cell(miss, miss_aim)
    assert_ray_probe_inside_cell(hit, hit_aim)

# The UP miss ray starts from the grounded floor (eyes Y=150.62) and
# remains below the UP half-cube boundary at Y=151.5.
up_case = FACE_CASES[0]
up_miss_yaw, up_miss_pitch = rotation_for_ray(up_case[2], up_case[3])
assert up_miss_yaw == 0.0
assert abs(up_miss_pitch - (-17.484427323220704)) < 1.0e-9

# A perfectly vertical upward ray has no meaningful yaw; pin it to zero
# and retain the exact upward pitch rather than emitting NaN or an unstable angle.
vertical_case = FACE_CASES[2]
vertical_yaw, vertical_pitch = rotation_for_ray(vertical_case[2], vertical_case[3])
assert vertical_yaw == 0.0
assert abs(vertical_pitch + 90.0) < 1.0e-9

# With UP + EAST supports, BETA26 returns the full cube. This point is inside
# the block but outside both one-face half-cubes.
assert in_crystal(MULTI_FACE_AIM)
assert not in_selected_half("up", MULTI_FACE_AIM)
assert not in_selected_half("east", MULTI_FACE_AIM)
assert_ray_rotation(MULTI_FACE_PLAYER, MULTI_FACE_AIM)
assert_ray_probe_inside_cell(MULTI_FACE_PLAYER, MULTI_FACE_AIM)
full_cube = ((250, 151, 251), (251, 152, 252))
assert segment_intersects_bounds(MULTI_FACE_PLAYER, MULTI_FACE_AIM, full_cube)
assert not segment_intersects_bounds(
    MULTI_FACE_PLAYER, MULTI_FACE_AIM, bounds_for_face("up")
)
assert not segment_intersects_bounds(
    MULTI_FACE_PLAYER, MULTI_FACE_AIM, bounds_for_face("east")
)

# The only elevated origin stands on a real platform outside the eye-ray path;
# all other player feet positions are exactly on the y=148 stone floor.
assert all(case[2][1] == case[4][1] == 149 for case in FACE_CASES if case[0] != "down")
down_case = next(case for case in FACE_CASES if case[0] == "down")
assert down_case[2] == down_case[4] == (249.5, 154, 249.5)
down_platform = ((249, 153, 249), (250, 154, 250))
assert not segment_intersects_bounds(down_case[2], down_case[3], down_platform)
assert not segment_intersects_bounds(down_case[4], down_case[5], down_platform)
down_miss_pick_endpoint = ray_endpoint_at_reach(
    down_case[2], down_case[3], CLIENT_BLOCK_PICK_REACH
)
assert not segment_intersects_bounds(
    down_case[2], down_miss_pick_endpoint, down_platform
)
# Regression proof: the previous DOWN "miss" target was 4.47 blocks away;
# creative reach continued to 5 blocks and crossed the lower half at ~4.76.
previous_down_aim = (250.5, 151.75, 251.5)
previous_down_endpoint = ray_endpoint_at_reach(
    down_case[2], previous_down_aim, CLIENT_BLOCK_PICK_REACH
)
assert segment_intersects_bounds(
    down_case[2], previous_down_endpoint, bounds_for_face("down")
)
assert MULTI_FACE_PLAYER[1] == 149

# getShape is world-dependent: support faces are read from the live level.
# Every CrystalClusterBlock instance must opt out of the static BlockState shape cache.
crystal_source = (
    Path(__file__).resolve().parents[1]
    / "src/neoforge/java/dev/ehtid/thaumcraft/block/CrystalClusterBlock.java"
).read_text(encoding="utf-8")
assert crystal_source.count("props.dynamicShape()") == 1
assert "super(props.dynamicShape().sound(ORIGINAL_CRYSTAL_SOUND));" in crystal_source
assert "thaumcraft.crystalOutlineDebug" not in crystal_source
assert "CRYSTAL_OUTLINE_SHAPE_DEBUG" not in crystal_source
assert "support.is(CRYSTAL_SUPPORTS)" in crystal_source
assert "support.is(BlockTags.BASE_STONE_OVERWORLD)" not in crystal_source
seeded_model_source = (
    Path(__file__).resolve().parents[1]
    / "src/neoforge/java/dev/ehtid/thaumcraft/client/SeededCrystalBakedModel.java"
).read_text(encoding="utf-8")
assert "ModelProperty<List<Face>> SUPPORT_FACES" in seeded_model_source
assert "for (Face face : LegacyCrystalMeshSelection.sourceFaceOrder())" in seeded_model_source
assert "List<Face> supports = data.get(SUPPORT_FACES)" in seeded_model_source
assert "for (Face face : supports)" in seeded_model_source
assert "LegacyCrystalMeshSelection.shouldRenderForSupports(supports)" in seeded_model_source

probe_source = (
    Path(__file__).resolve().parents[1]
    / "src/neoforge/java/dev/ehtid/thaumcraft/client/CrystalMeshSmokeProbe.java"
).read_text(encoding="utf-8")
assert "Boolean.getBoolean(\"thaumcraft.crystalOutlineDebug\")" in probe_source
assert "RenderLevelStageEvent.Stage.AFTER_LEVEL" in probe_source
assert "supportCount == 6" in probe_source
assert "supportCount != 1" in probe_source
assert "model instanceof SeededCrystalBakedModel" in probe_source
assert "model.getBlockModel(state)" not in probe_source
assert "minecraft.getBlockRenderer().getBlockModel(state)" in probe_source
assert "model.getModelData(level, TARGET, state, ModelData.EMPTY)" in probe_source
assert "RandomSource.create(0L)" in probe_source
assert "quads.isEmpty()" in probe_source
assert "TC_SMOKE_CRYSTAL_MESH_ALL_SIX_SUPPORTS=PASS" in probe_source
assert "TC_SMOKE_CRYSTAL_MESH_ALL_SIX_SUPPORTS=FAIL" in probe_source

mesh_selection_source = (
    Path(__file__).resolve().parents[1]
    / "src/main/java/dev/ehtid/thaumcraft/port/core/LegacyCrystalMeshSelection.java"
).read_text(encoding="utf-8")
assert "!supports.containsAll(SOURCE_FACE_ORDER)" in mesh_selection_source
assert "Direction.values()" not in seeded_model_source, (
    "modern direction enum order must not replace the original BETA26 face emission order"
)
support_tag_path = (
    Path(__file__).resolve().parents[1]
    / "src/main/resources/data/thaumcraft/tags/block/crystal_supports.json"
)
support_tag = json.loads(support_tag_path.read_text(encoding="utf-8"))
support_values = set(support_tag["values"])
assert "#minecraft:base_stone_overworld" in support_values
for required in (
    "minecraft:sandstone", "minecraft:nether_bricks", "minecraft:obsidian",
    "minecraft:end_stone", "minecraft:prismarine", "minecraft:quartz_block",
    "minecraft:terracotta", "minecraft:white_terracotta",
    "minecraft:white_glazed_terracotta", "minecraft:stone_bricks",
):
    assert required in support_values, required

body = build_body()
for face, *_ in FACE_CASES:
    assert body.count(f"run_outline_case {face} ") == 1, face
assert "CRYSTAL_OUTLINE_SETUP_$face" in body
assert "CRYSTAL_OUTLINE_MISS_RETAINED_$face" in body
assert "CRYSTAL_OUTLINE_HIT_REMOVED_$face" in body
assert "CRYSTAL_OUTLINE_MULTIFACE_FULL_CUBE_HIT" in body
assert body.count("assert_player_position()") == 1
assert body.count("assert_player_rotation()") == 1
assert body.count("assert_ray_cell()") == 1
assert body.count('assert_ray_cell "$face" miss "$miss_yaw" "$miss_pitch" "$miss_x" "$miss_y" "$miss_z" "$miss_probe_distance"') == 1
assert body.count('assert_ray_cell "$face" hit "$hit_yaw" "$hit_pitch" "$hit_x" "$hit_y" "$hit_z" "$hit_probe_distance"') == 1
assert "assert_ray_cell multiface hit" in body
assert "data get entity @p Pos" in body
assert "data get entity @p Rotation" in body
assert body.count("minecraft:player.block_interaction_range get") == 1
assert "CRYSTAL_OUTLINE_BLOCK_REACH_CONFIRMED" in body
assert body.count("anchored eyes positioned ^ ^ ^$probe_distance") == 2
assert "CRYSTAL_OUTLINE_RAY_PROBE_EXECUTED_${phase}_$face" in body
assert "CRYSTAL_OUTLINE_RAY_CELL_${phase}_$face" in body
assert body.count("xdotool click 1") == 3
assert body.count(" facing ") == 0
assert body.count('send_chat "/tp @p') == 3
# One original multi-face teleport plus one per-variant screenshot teleport.
assert body.count("send_chat '/tp @p") == 2

# The real-client matrix must exercise every BETA26 variant against every
# independent support face, and must fail closed if any case is absent.
assert "for variant in aer ignis aqua terra ordo perditio vitium; do" in body
assert "for face in up down east west north south; do" in body
assert 'setup_marker="CRYSTAL_VARIANT_FACE_SETUP_${variant}_${face}"' in body
assert 'pass_marker="TC_SMOKE_CRYSTAL_VARIANT_FACE=PASS variant=${variant} face=${face}"' in body
assert 'fail_marker="TC_SMOKE_CRYSTAL_VARIANT_FACE=FAIL variant=${variant} face=${face}"' in body
assert 'test "$(grep -c \'^TC_SMOKE_CRYSTAL_VARIANT_FACE=PASS \' client-smoke/client.log)" -eq 42' in body
assert 'test "$(find client-smoke/screenshots -maxdepth 1 -name \'crystal-variant-*-down.png\' | wc -l)" -eq 7' in body

for variant in ("aer", "ignis", "aqua", "terra", "ordo", "perditio", "vitium"):
    assert f'"{variant}"' in probe_source, variant
assert "String caseKey = variant + \"/\" + faceName;" in probe_source
assert "REPORTED_CASES.add(caseKey)" in probe_source
assert "LegacyCrystalMeshSelection.selectForFace(size, positionSeed, face)" in probe_source
assert "expectedQuadSignatures(" in probe_source
assert "quadSignatures(actual, null, false)" in probe_source
assert "boundsMatchFace(bounds, face)" in probe_source
assert "quad.getTintIndex() != 0" in probe_source
assert "TC_SMOKE_CRYSTAL_VARIANT_FACE=PASS" in probe_source
assert "TC_SMOKE_CRYSTAL_VARIANT_FACE=FAIL" in probe_source
assert "TC_SMOKE_CRYSTAL_VARIANT_FACE_MATRIX=PASS" in probe_source
assert "REPORTED_CASES.size() != expected" in probe_source
assert "miss_aim_x" not in body and "hit_aim_x" not in body
assert "capture_outline" in body
assert "setblock 249 153 249 minecraft:stone" in body
assert 'north) support_block=minecraft:sandstone ;;' in body
assert 'south) support_block=minecraft:nether_bricks ;;' in body
assert "CRYSTAL_OUTLINE_SUPPORT_$face=$support_block" in body
assert "CRYSTAL_MESH_SETUP_$face" in body
assert "CRYSTAL_MESH_TARGET_EMPTY_$face" in body
assert "CRYSTAL_OUTLINE_BAD_VIEWPORT=$WIDTH x $HEIGHT" in body
assert "CRYSTAL_OUTLINE_VIEWPORT=$X,$Y,$WIDTH,$HEIGHT" in body
assert body.count('xdotool getwindowgeometry --shell "$WIN"') == 4
assert body.count('--viewport "$X" "$Y" "$WIDTH" "$HEIGHT"') == 1
assert "python3 tools/verify_crystal_mesh_screenshots.py" in body
assert "crystal-mesh-$face-before.png" in body
assert "crystal-mesh-$face-after.png" in body
assert "size=3,gen=4" in body
assert "CRYSTAL_MESH_SIX_FACE_VISUAL=PASS" in body
assert "CRYSTAL_MESH_SETUP_ALL_SIX" in body
assert "CRYSTAL_MESH_ALL_SIX_SUPPORTS=PASS" in body
assert "reason=probe-timeout" in body
for support in (
    "setblock 250 152 251 minecraft:stone",
    "setblock 250 150 251 minecraft:stone",
    "setblock 251 151 251 minecraft:stone",
    "setblock 249 151 251 minecraft:stone",
    "setblock 250 151 250 minecraft:stone",
    "setblock 250 151 252 minecraft:stone",
):
    assert support in body, support
assert "CRYSTAL_OUTLINE_LEGACY_ROCK_SUPPORTS=PASS" in body
assert 'if [ "$face" = "down" ]' in body
assert "xdotool key --clearmodifiers space" not in body
assert 'test "$(find client-smoke/screenshots' in body
assert body.rstrip().endswith("fi")

# The generator itself must remain valid Python and its final shell summary must
# count all six face cases. This catches accidental truncation/duplication of
# the embedded shell template before the Minecraft client is launched.
generator_path = Path(__file__).resolve().parent / "client_crystal_outline_smoke.py"
generator_source = generator_path.read_text(encoding="utf-8")
compile(generator_source, str(generator_path), "exec")
assert generator_source.count('if __name__ == "__main__":') == 1
assert generator_source.rstrip().endswith("sys.stdout.write(build_script())")
assert body.count("  test \"$(grep -c '^CRYSTAL_OUTLINE_FACE_.*=PASS' client-smoke-status.txt)\" -eq 6") == 1

# The BETA26 OBJ has eight independently selectable groups, each containing
# twelve source faces. The client matrix checks their selected geometry on all
# six source support directions for all seven crystal block variants.
obj_path = (
    Path(__file__).resolve().parents[1]
    / "src/main/resources/assets/thaumcraft/models/block/crystal_source.obj"
)
obj_groups = {}
current_group = None
for line in obj_path.read_text(encoding="utf-8").splitlines():
    if line.startswith("g "):
        current_group = line.split()[1]
        obj_groups[current_group] = 0
    elif line.startswith("f ") and current_group is not None:
        obj_groups[current_group] += 1
assert set(obj_groups) == {"s014", "s015", "s016", "s017", "s018", "s019", "s024", "s026"}
assert all(face_count == 12 for face_count in obj_groups.values()), obj_groups

events_source = (
    Path(__file__).resolve().parents[1]
    / "src/neoforge/java/dev/ehtid/thaumcraft/client/CrystalModelEvents.java"
).read_text(encoding="utf-8")
for block in (
    "CRYSTAL_AER", "CRYSTAL_IGNIS", "CRYSTAL_AQUA", "CRYSTAL_TERRA",
    "CRYSTAL_ORDO", "CRYSTAL_PERDITIO", "CRYSTAL_VITIUM",
):
    assert block in events_source, block
assert "for (int size = 0; size <= 3; size++)" in events_source
assert "for (int generation = 1; generation <= 4; generation++)" in events_source

probe_source = (
    Path(__file__).resolve().parents[1]
    / "src/neoforge/java/dev/ehtid/thaumcraft/client/CrystalMeshSmokeProbe.java"
).read_text(encoding="utf-8")
assert "TC_SMOKE_CRYSTAL_VARIANT_FACE=PASS" in probe_source
assert "TC_SMOKE_CRYSTAL_VARIANT_FACE=FAIL" in probe_source
assert "TC_SMOKE_CRYSTAL_VARIANT_FACE_MATRIX=PASS" in probe_source
assert "expectedQuadSignatures" in probe_source
assert "quadSignature(quad, face, true)" in probe_source
assert "boundsMatchFace(bounds, face)" in probe_source
assert "REPORTED_CASES.size() != expected" in probe_source
assert '"aer", "ignis", "aqua", "terra", "ordo", "perditio", "vitium"' in probe_source

assert "for variant in aer ignis aqua terra ordo perditio vitium; do" in body
assert "for face in up down east west north south; do" in body
assert 'setup_marker="CRYSTAL_VARIANT_FACE_SETUP_${variant}_${face}"' in body
assert 'pass_marker="TC_SMOKE_CRYSTAL_VARIANT_FACE=PASS variant=${variant} face=${face}"' in body
assert 'fail_marker="TC_SMOKE_CRYSTAL_VARIANT_FACE=FAIL variant=${variant} face=${face}"' in body
assert 'capture_outline "crystal-variant-$variant-down"' in body
assert "TC_SMOKE_CRYSTAL_VARIANT_FACE_MATRIX=PASS cases=42 variants=7 faces=6" in body
for support_setup in (
    "up)    sx=250; sy=152; sz=251 ;;",
    "down)  sx=250; sy=150; sz=251 ;;",
    "east)  sx=251; sy=151; sz=251 ;;",
    "west)  sx=249; sy=151; sz=251 ;;",
    "north) sx=250; sy=151; sz=250 ;;",
    "south) sx=250; sy=151; sz=252 ;;",
):
    assert support_setup in body, support_setup
assert "name 'crystal-variant-*-down.png'" in body
assert "grep -c '^TC_SMOKE_CRYSTAL_VARIANT_FACE=PASS '" in body

print("Crystal outline client-smoke contract: PASS (six-face picking, all-six suppression, 42 variant/face BakedModel cases)")
