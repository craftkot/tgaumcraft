#!/usr/bin/env python3
"""Generate a focused real Minecraft client PCM smoke for BETA26 Crucible bubble playback."""
from pathlib import Path
import sys

source = Path("tools/client_smoke.sh").read_text(encoding="utf-8")
anchor = "  # The initial world is already creative + peaceful, as established"
gradle_anchor = "gradle runClient --no-daemon --console=plain"
options_anchor = "printf 'guiScale:2\\n' > run/options.txt"
old_xvfb = """Xvfb :99 -screen 0 1280x800x24 +extension GLX +render -noreset > client-smoke/xvfb.log 2>&1 &
XVFB_PID=$!
sleep 3
xdpyinfo -display :99 > client-smoke/display.txt
openbox > client-smoke/wm.log 2>&1 &
WM_PID=$!
sleep 2
glxinfo -B | tee client-smoke/renderer.txt"""
new_xvfb = """Xvfb :99 -screen 0 1280x800x24 +extension GLX +render -noreset > client-smoke/xvfb.log 2>&1 &
XVFB_PID=$!
source tools/m16/wait_for_xvfb.sh
wait_for_xvfb "$XVFB_PID" "$DISPLAY" \\
  client-smoke/display.txt client-smoke/xdpyinfo.log \\
  client-smoke/xvfb.log client-smoke-status.txt 120
openbox > client-smoke/wm.log 2>&1 &
WM_PID=$!
sleep 2
glxinfo -B | tee client-smoke/renderer.txt"""

if source.count(anchor) != 1 or source.count(gradle_anchor) != 1:
    raise SystemExit("Shared client launch anchor changed; refuse unsafe smoke generation")
if source.count(options_anchor) != 1 or source.count("export ALSOFT_DRIVERS=null") != 1:
    raise SystemExit("Shared Minecraft options/OpenAL hooks changed; refuse unsafe generation")
if source.count(old_xvfb) != 1:
    raise SystemExit("Shared Xvfb startup block changed; refuse unsafe generation")

head = source.split(anchor, 1)[0]
head = head.replace(
    options_anchor,
    "printf 'guiScale:2\\nsoundCategory_master:1.0\\nsoundCategory_music:0.0\\nsoundCategory_record:0.0\\nsoundCategory_weather:0.0\\nsoundCategory_blocks:1.0\\nsoundCategory_hostile:0.0\\nsoundCategory_neutral:0.0\\nsoundCategory_players:0.0\\nsoundCategory_ambient:0.0\\nsoundCategory_voice:0.0\\n' > run/options.txt",
)
audio_setup = """export ALSOFT_DRIVERS=pulse
export ALSOFT_LOGLEVEL=3
export ALSOFT_LOGFILE="$PWD/client-smoke/openal.log"
printf '%s\\n' '[general]' 'drivers=pulse' > "$HOME/.alsoftrc"
"""
head = head.replace("export ALSOFT_DRIVERS=null", audio_setup)
head = head.replace(
    gradle_anchor,
    "gradle --init-script tools/gradle-plugin-portal-fallback.init.gradle runClient --no-daemon --console=plain",
)
head = head.replace(old_xvfb, new_xvfb)
if "soundCategory_blocks:1.0" not in head or "ALSOFT_DRIVERS=pulse" not in head:
    raise SystemExit("Generated client did not isolate BLOCKS audio through PulseAudio")

body = r'''
  echo 'CRUCIBLE_BUBBLE_REAL_WORLD=YES' | tee -a client-smoke-status.txt
  mkdir -p client-smoke/screenshots

  assert_log_marker() {
    local marker="$1"
    if ! grep -Fq "$marker" run/logs/latest.log 2>/dev/null \
        && ! grep -Fq "$marker" client-smoke/client.log 2>/dev/null; then
      echo "CRUCIBLE_SERVER_MARKER_MISSING=$marker" | tee -a client-smoke-status.txt
      tail -100 run/logs/latest.log >&2 || true
      tail -100 client-smoke/client.log >&2 || true
      exit 1
    fi
    echo "CRUCIBLE_SERVER_MARKER_CONFIRMED=$marker" | tee -a client-smoke-status.txt
  }

  send_chat_fast() {
    local command="$1"
    xdotool key --clearmodifiers t
    sleep 0.12
    xdotool type --clearmodifiers --delay 1 "$command"
    xdotool key --clearmodifiers Return
    sleep 0.12
  }

  capture_bubble_burst() {
    local frame
    for frame in 01 02 03 04 05 06 07 08; do
      import -display :99 -window root -silent \
        "client-smoke/screenshots/10-crucible-bubble-after-${frame}.png"
      test -s "client-smoke/screenshots/10-crucible-bubble-after-${frame}.png"
      sleep 0.05
    done
    echo 'CRUCIBLE_BUBBLE_CAPTURE_BURST=8' | tee -a client-smoke-status.txt
  }

  send_chat '/time set noon'
  send_chat '/weather clear'
  send_chat '/gamerule doDaylightCycle false'
  send_chat '/gamerule doWeatherCycle false'
  send_chat '/kill @e[type=minecraft:item]'
  send_chat '/forceload add 250 250'
  send_chat '/fill 248 149 248 252 149 253 minecraft:stone'
  send_chat '/fill 248 150 248 252 154 253 minecraft:air'
  send_chat '/setblock 250 150 251 minecraft:magma_block'
  send_chat '/setblock 250 151 251 thaumcraft:crucible'
  send_chat '/execute if block 250 151 251 thaumcraft:crucible run say CRUCIBLE_BUBBLE_BLOCK_READY'
  assert_log_marker 'CRUCIBLE_BUBBLE_BLOCK_READY'

  # Fill through a real main-hand water-bucket interaction; do not write BlockEntity NBT.
  # Verify the held item before the click and the returned empty bucket after it,
  # so a missed ray-trace cannot masquerade as a failed Crucible implementation.
  # Use Survival for the real container handoff. In Creative the production block
  # correctly preserves the water bucket because instabuild is enabled.
  send_chat '/gamemode survival'
  send_chat '/item replace entity @p weapon.mainhand with minecraft:water_bucket 1'
  send_chat '/data get entity @p SelectedItem'
  send_chat '/execute if items entity @p weapon.mainhand minecraft:water_bucket run say CRUCIBLE_WATER_BUCKET_READY'
  assert_log_marker 'CRUCIBLE_WATER_BUCKET_READY'
  # Stand on the original lower stone floor, with the approach block directly
  # north of the player left AIR. This gives an unobstructed horizontal ray to
  # the Crucible's north wall; the bowl centre itself is hollow.
  send_chat_aimed() {
    local command="$1" window_geometry bucket_click_x bucket_click_y pointer_state
    local X Y WIDTH HEIGHT WINDOW SCREEN
    xdotool key --clearmodifiers t
    sleep 1
    xdotool type --clearmodifiers --delay 24 "$command"
    window_geometry="$(xdotool getwindowgeometry --shell "$WIN")"
    eval "$window_geometry"
    bucket_click_x=$((X + WIDTH / 2))
    bucket_click_y=$((Y + HEIGHT / 2))
    echo "CRUCIBLE_WATER_BUCKET_CLICK=${bucket_click_x},${bucket_click_y} WINDOW=${WIDTH}x${HEIGHT}" \
      | tee -a client-smoke-status.txt
    xdotool mousemove --sync "$bucket_click_x" "$bucket_click_y"
    pointer_state="$(xdotool getmouselocation --shell | tr '\n' ' ')"
    echo "CRUCIBLE_WATER_BUCKET_POINTER=$pointer_state" | tee -a client-smoke-status.txt
    xdotool key --clearmodifiers Return
    sleep 4
  }
  send_chat '/execute if block 250 151 250 minecraft:air run say CRUCIBLE_WATER_APPROACH_CLEAR'
  assert_log_marker 'CRUCIBLE_WATER_APPROACH_CLEAR'
  send_chat_aimed '/tp @p 250.5 150 248.5 0 0'
  focused_window="$(xdotool getwindowfocus)"
  if [ "$focused_window" != "$WIN" ]; then
    echo "CRUCIBLE_MINECRAFT_WINDOW_NOT_FOCUSED expected=$WIN actual=$focused_window" \
      | tee -a client-smoke-status.txt
    exit 1
  fi
  capture 09-crucible-water-bucket-target
  xdotool click --clearmodifiers 3
  sleep 2
  send_chat '/execute if items entity @p weapon.mainhand minecraft:bucket run say CRUCIBLE_WATER_BUCKET_CONSUMED'
  assert_log_marker 'CRUCIBLE_WATER_BUCKET_CONSUMED'
  send_chat '/data get block 250 151 251'
  send_chat '/execute if data block 250 151 251 {Water:1000} run say CRUCIBLE_WATER_FILLED'
  assert_log_marker 'CRUCIBLE_WATER_FILLED'
  # Restore Creative only after the real bucket has been consumed and Water:1000
  # has been read from the live Crucible block entity.
  send_chat '/gamemode creative'

  # Magma below raises Heat by one per server tick. The original BETA26
  # boiling gate is Heat > 150, so inspect the actual saved short, not elapsed time alone.
  sleep 12
  send_chat '/data get block 250 151 251'
  if ! grep -E 'Heat: (15[1-9]|1[6-9][0-9]|200)s' run/logs/latest.log client-smoke/client.log 2>/dev/null; then
    echo 'CRUCIBLE_REAL_HEAT_NOT_BOILING=YES' | tee -a client-smoke-status.txt
    tail -100 run/logs/latest.log >&2 || true
    exit 1
  fi
  echo 'CRUCIBLE_REAL_HEAT_BOILING=PASS' | tee -a client-smoke-status.txt

  # Bubble particles spawn just above the water surface INSIDE the hollow
  # Crucible. A horizontal side view is occluded by the near bowl wall, so
  # aim down through the open top for both pixel-comparison frames.
  send_chat '/tp @p 250.5 154.5 251.5 0 90'
  echo 'CRUCIBLE_BUBBLE_CAMERA=TOP_DOWN' | tee -a client-smoke-status.txt
  xdotool key --clearmodifiers F1
  sleep 1

  # Baseline is captured with real water and heat, before any aspect is dissolved.
  # Surface froth may be present; the verifier distinguishes it from the logged aspect tint.
  capture 09a-crucible-water-baseline

  # Diagnostic positive control validates PulseAudio capture and the random
  # four-clip event. It is recorded separately and never used as gameplay proof.
  send_chat '/stopsound @p'
  sleep 0.5
  pactl list short sinks | grep -Fq 'tc_crucible_sink'
  timeout --signal=TERM 2s parec --device=tc_crucible_sink.monitor \
    --format=s16le --rate=48000 --channels=2 --raw \
    > client-smoke/bubble-control-baseline.pcm || test "$?" -eq 124
  timeout --signal=TERM 5s parec --device=tc_crucible_sink.monitor \
    --format=s16le --rate=48000 --channels=2 --raw \
    > client-smoke/bubble-control-event.pcm &
  control_capture_pid=$!
  sleep 0.6
  send_chat '/playsound thaumcraft:bubble block @p 250.5 151.5 251.5 1 1 0'
  wait "$control_capture_pid" || test "$?" -eq 124
  python3 tools/match_crucible_bubble_audio_pcm.py \
    client-smoke/bubble-control-baseline.pcm \
    client-smoke/bubble-control-event.pcm \
    src/main/resources/assets/thaumcraft/sounds \
    | tee client-smoke/bubble-control-source-match.txt
  echo 'CRUCIBLE_BUBBLE_AUDIO_ROUTE_CONTROL=PASS' | tee -a client-smoke-status.txt

  # Stop the control sound, record a fresh baseline, then create a genuine
  # minecraft:item entity inside the boiling Crucible. Its entityInside path
  # must dissolve the real iron ingot, add aspects and play the server sound.
  send_chat '/stopsound @p'
  sleep 0.5
  timeout --signal=TERM 2s parec --device=tc_crucible_sink.monitor \
    --format=s16le --rate=48000 --channels=2 --raw \
    > client-smoke/bubble-baseline.pcm || test "$?" -eq 124
  timeout --signal=TERM 5s parec --device=tc_crucible_sink.monitor \
    --format=s16le --rate=48000 --channels=2 --raw \
    > client-smoke/bubble-event.pcm &
  event_capture_pid=$!
  sleep 0.6
  send_chat_fast '/summon minecraft:item 250.5 151.5 251.5 {Item:{id:"minecraft:iron_ingot",count:1}}'
  # The source bubble lifetime is only 15..24 client ticks. Capture immediately
  # while the five-second PCM recorder is still running; the shared send_chat()
  # helper's four-second tail would miss every real bubble frame.
  capture_bubble_burst
  wait "$event_capture_pid" || test "$?" -eq 124
  test -s client-smoke/bubble-baseline.pcm
  test -s client-smoke/bubble-event.pcm

  send_chat '/data get block 250 151 251'
  if ! grep -E 'Aspects: \[\{key:|Aspects: \[\{[^]]*key:' run/logs/latest.log client-smoke/client.log 2>/dev/null; then
    echo 'CRUCIBLE_IRON_DID_NOT_ADD_ASPECTS=YES' | tee -a client-smoke-status.txt
    tail -100 run/logs/latest.log >&2 || true
    exit 1
  fi
  send_chat '/execute unless entity @e[type=minecraft:item,x=250,y=151,z=251,distance=..2] run say CRUCIBLE_IRON_ITEM_DISSOLVED'
  assert_log_marker 'CRUCIBLE_IRON_ITEM_DISSOLVED'
  echo 'CRUCIBLE_REAL_IRON_DISSOLUTION=PASS' | tee -a client-smoke-status.txt

  # Capture the actual in-world aspect-colored bubble after the iron item dissolved.
  # The baseline above has the same camera, filled Crucible and heat, but no aspects.
  capture 10-crucible-bubble-after
  python3 tools/verify_crucible_bubble_screenshots.py \
    client-smoke/screenshots/09a-crucible-water-baseline.png \
    client-smoke/screenshots/10-crucible-bubble-after-*.png \
    client-smoke/client.log | tee client-smoke/bubble-visual-match.txt
  echo 'CRUCIBLE_BUBBLE_VISIBLE_PIXELS=PASS' | tee -a client-smoke-status.txt

  # This is the acceptance capture: unlike the positive control above, it
  # contains no /playsound command. It must match one original OGG clip.
  python3 tools/match_crucible_bubble_audio_pcm.py \
    client-smoke/bubble-baseline.pcm \
    client-smoke/bubble-event.pcm \
    src/main/resources/assets/thaumcraft/sounds \
    | tee client-smoke/bubble-source-match.txt
  if grep -Eiq 'Unknown sound event.*thaumcraft:bubble|Unable to load sound.*thaumcraft:bubble|Missing sound.*thaumcraft:bubble|Exception in thread "Render thread"|Mod loading has failed' client-smoke/client.log; then
    echo 'CRUCIBLE_BUBBLE_CLIENT_SOUND_ERROR=YES' | tee -a client-smoke-status.txt
    exit 1
  fi
  echo 'CRUCIBLE_BUBBLE_REAL_CLIENT_ORIGINAL_PCM=PASS' | tee -a client-smoke-status.txt
  echo 'CRUCIBLE_BUBBLE_REAL_CLIENT=PASS' | tee -a client-smoke-status.txt

  # BETA26 FXDispatcher.crucibleFrothDown calls setNoClip(false): unlike
  # surface froth, overflow froth must not collide with crucible/block faces.
  # A real 64-stack of nether stars adds >500 Vis through entityInside/dissolve;
  # no block-entity NBT is injected by this fixture.
  send_chat '/summon minecraft:item 250.5 151.5 251.5 {Item:{id:"minecraft:nether_star",count:64}}'
  sleep 3
  send_chat '/data get block 250 151 251'
  assert_log_marker 'TC_SMOKE_CRUCIBLE_FROTH_CREATED=YES'
  assert_log_marker 'TC_SMOKE_CRUCIBLE_FROTH_RENDERED=YES'
  assert_log_marker 'TC_SMOKE_CRUCIBLE_FROTH_DOWN_CREATED=YES'
  assert_log_marker 'TC_SMOKE_CRUCIBLE_FROTH_DOWN_RENDERED=YES'
  if ! grep -F 'TC_SMOKE_CRUCIBLE_FROTH_CREATED=YES' run/logs/latest.log client-smoke/client.log 2>/dev/null | grep -Fq 'physics=true'; then
    echo 'CRUCIBLE_SURFACE_FROTH_COLLISION_MISMATCH=YES' | tee -a client-smoke-status.txt
    exit 1
  fi
  if ! grep -F 'TC_SMOKE_CRUCIBLE_FROTH_DOWN_CREATED=YES' run/logs/latest.log client-smoke/client.log 2>/dev/null | grep -Fq 'physics=false'; then
    echo 'CRUCIBLE_OVERFLOW_FROTH_COLLISION_MISMATCH=YES' | tee -a client-smoke-status.txt
    exit 1
  fi
  echo 'CRUCIBLE_BETA26_FROTH_COLLISION_CLIENT=PASS' | tee -a client-smoke-status.txt
  capture 11-crucible-froth-after
fi
'''
sys.stdout.write(head + body)
