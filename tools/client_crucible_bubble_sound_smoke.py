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
window_ready_anchor = """if [ -z "$WIN" ]; then
  echo 'CLIENT_WINDOW=NO' | tee -a client-smoke-status.txt
  tail -100 client-smoke/client.log
  exit 1
fi
xdotool windowactivate --sync "$WIN" || true"""
openal_ready_check = """for i in $(seq 1 240); do
  if grep -Fq 'OpenAL initialized on device' client-smoke/client.log 2>/dev/null \\
      && grep -Fq '[ALSOFT] (II) Initialized backend "pulse"' client-smoke/openal.log 2>/dev/null \\
      && grep -Fq '[ALSOFT] (II) Connecting to "tc_crucible_sink"' client-smoke/openal.log 2>/dev/null; then break; fi
  sleep 0.25
done
openal_device_line="$(grep -F 'OpenAL initialized on device' client-smoke/client.log 2>/dev/null | tail -n 1 || true)"
if [ -z "$openal_device_line" ] \\
    || ! grep -Fq '[ALSOFT] (II) Initialized backend "pulse"' client-smoke/openal.log 2>/dev/null \\
    || ! grep -Fq '[ALSOFT] (II) Connecting to "tc_crucible_sink"' client-smoke/openal.log 2>/dev/null; then
  echo 'CRUCIBLE_OPENAL_PULSE_ROUTE=FAIL' | tee -a client-smoke-status.txt
  cat client-smoke/openal.log >&2 || true
  exit 1
fi
echo "CRUCIBLE_OPENAL_PULSE_ROUTE=PASS sink=tc_crucible_sink client_device=$openal_device_line" \\
  | tee -a client-smoke-status.txt
"""

if source.count(anchor) != 1 or source.count(gradle_anchor) != 1:
    raise SystemExit("Shared client launch anchor changed; refuse unsafe smoke generation")
if source.count(options_anchor) != 1 or source.count("export ALSOFT_DRIVERS=null") != 1:
    raise SystemExit("Shared Minecraft options/OpenAL hooks changed; refuse unsafe generation")
if source.count(old_xvfb) != 1 or source.count(window_ready_anchor) != 1:
    raise SystemExit("Shared Xvfb/window readiness block changed; refuse unsafe generation")

head = source.split(anchor, 1)[0]
head = head.replace(
    options_anchor,
    "printf 'guiScale:2\\nsoundCategory_master:1.0\\nsoundCategory_music:0.0\\nsoundCategory_record:0.0\\nsoundCategory_weather:0.0\\nsoundCategory_blocks:1.0\\nsoundCategory_hostile:0.0\\nsoundCategory_neutral:0.0\\nsoundCategory_players:0.0\\nsoundCategory_ambient:0.0\\nsoundCategory_voice:0.0\\n' > run/options.txt",
)
head = head.replace(
    "export ALSOFT_DRIVERS=null",
    """export ALSOFT_DRIVERS=pulse
export ALSOFT_LOGLEVEL=3
export ALSOFT_LOGFILE="$PWD/client-smoke/openal.log"
printf '%s\\n' '[general]' 'drivers=pulse' > "$HOME/.alsoftrc\"""",
)
head = head.replace(
    gradle_anchor,
    "gradle --init-script tools/gradle-plugin-portal-fallback.init.gradle runClient --no-daemon --console=plain",
)
head = head.replace(old_xvfb, new_xvfb)
head = head.replace(
    window_ready_anchor,
    window_ready_anchor.replace(
        'fi\\nxdotool windowactivate --sync "$WIN" || true',
        'fi\\n' + openal_ready_check + '\\nxdotool windowactivate --sync "$WIN" || true',
    ),
)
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
  send_chat '/fill 249 151 248 251 151 250 minecraft:stone'
  send_chat '/execute if block 250 151 251 thaumcraft:crucible run say CRUCIBLE_BUBBLE_BLOCK_READY'
  assert_log_marker 'CRUCIBLE_BUBBLE_BLOCK_READY'

  # Fill through the real water-bucket interaction; do not write BlockEntity NBT.
  send_chat '/item replace entity @p hotbar.0 with minecraft:water_bucket 1'
  send_chat '/tp @p 250.5 152 249.5 0 39'
  xdotool key --clearmodifiers 1
  sleep 0.5
  xdotool click 3
  sleep 2
  send_chat '/execute if data block 250 151 251 {Water:1000} run say CRUCIBLE_WATER_FILLED'
  assert_log_marker 'CRUCIBLE_WATER_FILLED'

  # Magma below raises Heat by one per server tick. The original BETA26
  # boiling gate is Heat > 150, so inspect the actual saved short, not elapsed time alone.
  sleep 12
  send_chat '/data get block 250 151 251 Heat'
  if ! grep -E 'Heat: (15[1-9]|1[6-9][0-9]|200)s' run/logs/latest.log client-smoke/client.log 2>/dev/null; then
    echo 'CRUCIBLE_REAL_HEAT_NOT_BOILING=YES' | tee -a client-smoke-status.txt
    tail -100 run/logs/latest.log >&2 || true
    exit 1
  fi
  echo 'CRUCIBLE_REAL_HEAT_BOILING=PASS' | tee -a client-smoke-status.txt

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
  send_chat '/summon minecraft:item 250.5 151.5 251.5 {Item:{id:"minecraft:iron_ingot",count:1}}'
  wait "$event_capture_pid" || test "$?" -eq 124
  test -s client-smoke/bubble-baseline.pcm
  test -s client-smoke/bubble-event.pcm

  send_chat '/data get block 250 151 251 Aspects'
  if ! grep -E 'Aspects: \[\{key:' run/logs/latest.log client-smoke/client.log 2>/dev/null; then
    echo 'CRUCIBLE_IRON_DID_NOT_ADD_ASPECTS=YES' | tee -a client-smoke-status.txt
    tail -100 run/logs/latest.log >&2 || true
    exit 1
  fi
  send_chat '/execute unless entity @e[type=minecraft:item,x=250,y=151,z=251,distance=..2] run say CRUCIBLE_IRON_ITEM_DISSOLVED'
  assert_log_marker 'CRUCIBLE_IRON_ITEM_DISSOLVED'
  echo 'CRUCIBLE_REAL_IRON_DISSOLUTION=PASS' | tee -a client-smoke-status.txt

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
fi
'''
sys.stdout.write(head + body)
