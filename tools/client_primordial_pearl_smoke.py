#!/usr/bin/env python3
"""Generate a focused real-client smoke for all three BETA26 pearl forms."""
from __future__ import annotations

from pathlib import Path
import sys

ANCHOR = "  # The initial world is already creative + peaceful, as established"


def generate(source: str) -> str:
    if source.count(ANCHOR) != 1:
        raise SystemExit("Client smoke world/command hook changed; refusing unsafe injection")

    head = source.split(ANCHOR, 1)[0]
    body = r'''
  echo 'PRIMORDIAL_PEARL_REAL_CLIENT_WORLD=YES' | tee -a client-smoke-status.txt

  pearl_send_chat() {
    local command="$1"
    printf 'PRIMORDIAL_PEARL_COMMAND=%s\n' "$command" | tee -a client-smoke-status.txt
    xdotool windowactivate --sync "$WIN"
    xdotool windowraise "$WIN"
    xdotool windowfocus --sync "$WIN"
    xdotool mousemove --window "$WIN" 512 384
    sleep 0.5
    xdotool key --clearmodifiers t
    sleep 0.5
    xdotool type --clearmodifiers --delay 24 "$command"
    xdotool key --clearmodifiers Return
    sleep 0.75
  }

  pearl_require_marker() {
    local marker="$1"
    for _ in $(seq 1 40); do
      if grep -Fq "$marker" run/logs/latest.log; then
        echo "PRIMORDIAL_PEARL_SERVER_MARKER=PASS $marker" | tee -a client-smoke-status.txt
        return 0
      fi
      sleep 0.25
    done
    echo "PRIMORDIAL_PEARL_SERVER_MARKER=FAIL $marker" | tee -a client-smoke-status.txt
    tail -n 100 run/logs/latest.log || true
    exit 1
  }

  pearl_send_chat '/item replace entity @p hotbar.0 with thaumcraft:primordial_pearl[minecraft:damage=0]'
  pearl_send_chat '/item replace entity @p hotbar.1 with thaumcraft:primordial_pearl[minecraft:damage=3]'
  pearl_send_chat '/item replace entity @p hotbar.2 with thaumcraft:primordial_pearl[minecraft:damage=6]'
  pearl_send_chat '/item replace entity @p hotbar.3 with air'
  pearl_send_chat '/item replace entity @p hotbar.8 with air'

  pearl_send_chat '/execute if items entity @p hotbar.0 thaumcraft:primordial_pearl[minecraft:damage=0] run say TC_PRIMORDIAL_PEARL_SLOT0=PASS'
  pearl_send_chat '/execute if items entity @p hotbar.1 thaumcraft:primordial_pearl[minecraft:damage=3] run say TC_PRIMORDIAL_PEARL_SLOT1=PASS'
  pearl_send_chat '/execute if items entity @p hotbar.2 thaumcraft:primordial_pearl[minecraft:damage=6] run say TC_PRIMORDIAL_PEARL_SLOT2=PASS'
  pearl_require_marker 'TC_PRIMORDIAL_PEARL_SLOT0=PASS'
  pearl_require_marker 'TC_PRIMORDIAL_PEARL_SLOT1=PASS'
  pearl_require_marker 'TC_PRIMORDIAL_PEARL_SLOT2=PASS'

  # Keep the selected-slot outline away from the three pearl icons and empty control slot.
  xdotool key --clearmodifiers 9
  sleep 0.5
  import -display :99 -window root -silent client-smoke/screenshots/20-primordial-pearl-variants.png
  test -s client-smoke/screenshots/20-primordial-pearl-variants.png
  echo 'PRIMORDIAL_PEARL_SCREENSHOT=20-primordial-pearl-variants' | tee -a client-smoke-status.txt

  geometry="$(xdotool getwindowgeometry --shell "$WIN")"
  eval "$geometry"
  hotbar_left=$((X + WIDTH / 2 - 162))
  hotbar_y=$((Y + HEIGHT - 42))
  read -r screen_width screen_height < <(
    identify -format '%w %h\n' client-smoke/screenshots/20-primordial-pearl-variants.png
  )
  for slot in 0 1 2 3; do
    slot_x=$((hotbar_left + slot * 36))
    crop_x=$((slot_x - 16))
    crop_y=$((hotbar_y - 16))
    if (( crop_x < 0 || crop_y < 0 || crop_x + 32 > screen_width || crop_y + 32 > screen_height )); then
      echo "PRIMORDIAL_PEARL_CROP_OUTSIDE_SCREEN=slot:$slot x:$crop_x y:$crop_y screen:$screen_width x $screen_height" \
        | tee -a client-smoke-status.txt
      exit 1
    fi
    convert client-smoke/screenshots/20-primordial-pearl-variants.png \
      -crop "32x32+$crop_x+$crop_y" +repage \
      -fill '#808080' -draw 'rectangle 0,26 31,31' \
      "client-smoke/screenshots/20-primordial-pearl-slot$slot.png"
  done

  pearl_compare() {
    local left="$1" right="$2" metric
    metric="$(compare -metric AE \
      "client-smoke/screenshots/20-primordial-pearl-slot$left.png" \
      "client-smoke/screenshots/20-primordial-pearl-slot$right.png" null: 2>&1 || true)"
    metric="$(printf '%s\n' "$metric" | awk '{print $1}')"
    if ! [[ "$metric" =~ ^[0-9]+$ ]] || (( metric < 24 )); then
      echo "PRIMORDIAL_PEARL_PIXEL_DIFFERENCE=FAIL slots:$left:$right pixels:$metric" \
        | tee -a client-smoke-status.txt
      exit 1
    fi
    echo "PRIMORDIAL_PEARL_PIXEL_DIFFERENCE=PASS slots:$left:$right pixels:$metric" \
      | tee -a client-smoke-status.txt
  }

  # Slot 3 is an empty control; the three item forms must each render and must
  # be mutually distinct in the same captured frame (so animation timing and
  # durability-bar colors cannot create a false positive).
  pearl_compare 0 3
  pearl_compare 1 3
  pearl_compare 2 3
  pearl_compare 0 1
  pearl_compare 1 2
  pearl_compare 0 2

  if grep -Eiq 'Unable to load model.*primordial_pearl|Unable to load texture.*primordial_pearl|Missing texture.*primordial_pearl' \
      client-smoke/client.log run/logs/latest.log 2>/dev/null; then
    echo 'PRIMORDIAL_PEARL_MODEL_LOAD_ERROR=YES' | tee -a client-smoke-status.txt
    exit 1
  fi
  if grep -Eiq 'Minecraft has crashed|Mod loading has failed|Exception in thread "Render thread"' \
      client-smoke/client.log; then
    echo 'PRIMORDIAL_PEARL_CLIENT_CRASH=YES' | tee -a client-smoke-status.txt
    exit 1
  fi
  echo 'PRIMORDIAL_PEARL_REAL_CLIENT_MODEL_VARIANTS=PASS' | tee -a client-smoke-status.txt
fi
'''
    return head + body


def main() -> int:
    source = Path("tools/client_smoke.sh").read_text(encoding="utf-8")
    sys.stdout.write(generate(source))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
