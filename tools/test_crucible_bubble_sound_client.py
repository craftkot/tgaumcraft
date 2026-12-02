#!/usr/bin/env python3
"""Contract test for the generated Crucible bubble real-client smoke."""
import re
import subprocess
import sys
import tempfile
from pathlib import Path

generated = subprocess.run(
    [sys.executable, "tools/client_crucible_bubble_sound_smoke.py"],
    check=True,
    capture_output=True,
    text=True,
).stdout
assert "soundCategory_blocks:1.0" in generated
assert "ALSOFT_DRIVERS=pulse" in generated
assert 'ALSOFT_LOGFILE="$PWD/client-smoke/openal.log"' in generated

body = generated.split("CRUCIBLE_BUBBLE_REAL_WORLD=YES", 1)[1]
aspect_key_pattern = re.compile(r"Aspects: \[\{[^]]*key:")
assert aspect_key_pattern.search('Aspects: [{amount: 15, key: "metallum"}]')
assert aspect_key_pattern.search('Aspects: [{key: "metallum", amount: 15}]')
assert not aspect_key_pattern.search("Aspects: []")
required = (
    "thaumcraft:crucible",
    "minecraft:magma_block",
    "/tp @p 250.5 150 248.5 0 0",
    "weapon.mainhand with minecraft:water_bucket",
    "CRUCIBLE_WATER_BUCKET_READY",
    "CRUCIBLE_WATER_APPROACH_CLEAR",
    "/gamemode survival",
    "CRUCIBLE_WATER_BUCKET_CONSUMED",
    "Water:1000",
    "CRUCIBLE_REAL_HEAT_BOILING=PASS",
    "CRUCIBLE_BUBBLE_CAMERA=TOP_DOWN",
    "CRUCIBLE_BUBBLE_CAPTURE_BURST=8",
    "send_chat_fast",
    "capture_bubble_burst",
    "10-crucible-bubble-after-*.png",
    "/tp @p 250.5 154.5 251.5 0 90",
    "xdotool key --clearmodifiers F1",
    "tc_crucible_sink.monitor",
    "/playsound thaumcraft:bubble block",
    '/summon minecraft:item 250.5 151.5 251.5 {Item:{id:"minecraft:iron_ingot",count:1}}',
    "Aspects: \\[\\{[^]]*key:",
    "CRUCIBLE_IRON_ITEM_DISSOLVED",
    "CRUCIBLE_BUBBLE_REAL_CLIENT_ORIGINAL_PCM=PASS",
    '/summon minecraft:item 250.5 151.5 251.5 {Item:{id:"minecraft:nether_star",count:64}}',
    "TC_SMOKE_CRUCIBLE_FROTH_CREATED=YES",
    "TC_SMOKE_CRUCIBLE_FROTH_RENDERED=YES",
    "TC_SMOKE_CRUCIBLE_FROTH_DOWN_CREATED=YES",
    "TC_SMOKE_CRUCIBLE_FROTH_DOWN_RENDERED=YES",
    "physics=true",
    "physics=false",
    "CRUCIBLE_BETA26_FROTH_COLLISION_CLIENT=PASS",
    "capture 09a-crucible-water-baseline",
    "capture 10-crucible-bubble-after",
    "verify_crucible_bubble_screenshots.py",
    "CRUCIBLE_BUBBLE_VISIBLE_PIXELS=PASS",
    "capture 11-crucible-froth-after",
)
missing = [fragment for fragment in required if fragment not in body]
assert not missing, f"generated client scenario is missing: {missing}"
control = body.index("/playsound thaumcraft:bubble block")
summon = body.index("/summon minecraft:item")
actual_match = body.rindex("match_crucible_bubble_audio_pcm.py")
assert control < summon < actual_match
teleport_line = "send_chat_aimed '/tp @p 250.5 150 248.5 0 0'"
approach_line = "send_chat '/execute if block 250 151 250 minecraft:air run say CRUCIBLE_WATER_APPROACH_CLEAR'"
assert approach_line in [line.strip() for line in body.splitlines()], (
    "The block directly in front of the Crucible must remain air for the bucket ray"
)
assert body.index(approach_line) < body.index(teleport_line)
assert "send_chat '/fill 249 151 248 251 151 250 minecraft:stone'" not in body
assert teleport_line in [line.strip() for line in body.splitlines()], (
    "Crucible must be approached from the lower floor and aimed horizontally at the north wall"
)
aimed_call = teleport_line
move_line = 'xdotool mousemove --sync "$bucket_click_x" "$bucket_click_y"'
click_line = 'xdotool click --clearmodifiers 3'
assert "send_chat_aimed() {" in body
assert aimed_call in body
assert move_line in body
assert click_line in body
assert "CRUCIBLE_WATER_BUCKET_CLICK=" in body
assert "CRUCIBLE_WATER_BUCKET_POINTER=" in body
assert "windowactivate --sync" not in body
assert "windowfocus --sync" not in body
aimed_function = body.split("send_chat_aimed() {", 1)[1].split("\n  }\n", 1)[0]
assert aimed_function.index("xdotool type") < aimed_function.index(move_line)
assert aimed_function.index(move_line) < aimed_function.index("xdotool key --clearmodifiers Return")
assert body.index(aimed_call) < body.index(click_line)
assert move_line not in body[body.index(aimed_call):], "Do not move a captured cursor after teleport"
survival_line = "send_chat '/gamemode survival'"
creative_after_fill_line = "send_chat '/gamemode creative'"
assert survival_line in body
assert creative_after_fill_line in body
assert body.index(survival_line) < body.index("CRUCIBLE_WATER_BUCKET_READY")
assert body.index("CRUCIBLE_WATER_BUCKET_READY") < body.index(click_line)
assert body.index(click_line) < body.index("CRUCIBLE_WATER_BUCKET_CONSUMED")
assert body.index("CRUCIBLE_WATER_BUCKET_CONSUMED") < body.index("CRUCIBLE_WATER_FILLED")
assert body.index("CRUCIBLE_WATER_FILLED") < body.rindex(creative_after_fill_line)
assert body.count("match_crucible_bubble_audio_pcm.py") == 2
froth_fixture = '/summon minecraft:item 250.5 151.5 251.5 {Item:{id:"minecraft:nether_star",count:64}}'
assert body.index("CRUCIBLE_BUBBLE_REAL_CLIENT=PASS") < body.index(froth_fixture)
overhead_line = "send_chat '/tp @p 250.5 154.5 251.5 0 90'"
assert overhead_line in [line.strip() for line in body.splitlines()]
assert body.index("CRUCIBLE_REAL_HEAT_BOILING=PASS") < body.index(overhead_line)
assert body.index(overhead_line) < body.index("xdotool key --clearmodifiers F1")
assert body.index("xdotool key --clearmodifiers F1") < body.index("capture 09a-crucible-water-baseline")
verifier_source = Path("tools/verify_crucible_bubble_screenshots.py").read_text(encoding="utf-8")
assert "CRUCIBLE_ROI_FRACTIONS = (0.29, 0.71, 0.23, 0.77)" in verifier_source
assert "ASPECT_CHROMA_TOLERANCE = 0.045" in verifier_source
assert "LOCAL_BACKGROUND_FILTER_SIZE = 9" in verifier_source
assert "ImageFilter.MedianFilter" in verifier_source
assert "is_usable_burst_frame" in verifier_source
assert "water-composited bubble was not detected" in verifier_source
assert "edge-of-aperture bubble was not detected" in verifier_source
assert "for frame in 01 02 03 04 05 06 07 08" in body
assert "for frame in 00 01 02 03 04 05 06 07" not in body
assert body.index("capture 09a-crucible-water-baseline") < control
fast_summon = """send_chat_fast '/summon minecraft:item 250.5 151.5 251.5 {Item:{id:"minecraft:iron_ingot",count:1}}'"""
assert fast_summon in body
burst_call = body.index("capture_bubble_burst", body.index(fast_summon))
pcm_wait = body.index('wait "$event_capture_pid"', body.index(fast_summon))
assert body.index(fast_summon) < burst_call < pcm_wait, (
    "transient bubble screenshots must be captured before the PCM recorder wait"
)
fast_helper = body.split("send_chat_fast() {", 1)[1].split("\n  }", 1)[0]
assert "--delay 1" in fast_helper and "sleep 4" not in fast_helper
assert body.index("CRUCIBLE_REAL_IRON_DISSOLUTION=PASS") < body.index("CRUCIBLE_BUBBLE_VISIBLE_PIXELS=PASS")
assert body.index("CRUCIBLE_BUBBLE_VISIBLE_PIXELS=PASS") < body.index("CRUCIBLE_BUBBLE_REAL_CLIENT_ORIGINAL_PCM=PASS")
assert body.index("capture 11-crucible-froth-after") > body.index("CRUCIBLE_BETA26_FROTH_COLLISION_CLIENT=PASS")
assert body.index(froth_fixture) < body.index("CRUCIBLE_BETA26_FROTH_COLLISION_CLIENT=PASS")
assert "/data merge block" not in body, "the smoke must use the real bucket and heat lifecycle"
root = Path(__file__).resolve().parents[1]
with tempfile.TemporaryDirectory(prefix="tc-crucible-froth-") as output:
    java_sources = [
        root / "src/main/java/dev/ehtid/thaumcraft/port/core/visual/LegacyCrucibleBubbleRules.java",
        root / "src/main/java/dev/ehtid/thaumcraft/port/core/visual/LegacyCrucibleFrothRules.java",
        root / "src/test/java/dev/ehtid/thaumcraft/port/core/LegacyCrucibleFrothRulesTest.java",
    ]
    subprocess.run(
        ["javac", "--release", "21", "-d", output, *map(str, java_sources)],
        check=True,
    )
    subprocess.run(
        ["java", "-cp", output, "dev.ehtid.thaumcraft.port.core.LegacyCrucibleFrothRulesTest"],
        check=True,
    )

subprocess.run([sys.executable, "tools/verify_crucible_bubble_screenshots.py", "--self-test"], check=True)

print("Crucible real-client driver contract: PASS (real bucket, real heat, dropped item, original PCM, visible aspect-colored bubble pixels, froth collision parity and no synthetic NBT)")
