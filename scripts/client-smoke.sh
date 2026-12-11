#!/usr/bin/env bash
# Run inside a disposable X11 display, for example with xvfb-run.
set -euo pipefail

repo=$(cd "$(dirname "$0")/.." && pwd)
cd "$repo"
: "${DISPLAY:?Run the graphical smoke inside Xvfb or another disposable X11 display}"
export LIBGL_ALWAYS_SOFTWARE=1

mkdir -p build/client-smoke
output=$(mktemp -d "$repo/build/client-smoke/session.XXXXXX")
game_dir="$output/game"
log="$output/client.log"
mkdir -p "$game_dir/config"
mkdir -p "$game_dir/mods"
mod_version=$(sed -n 's/^mod_version=//p' gradle.properties)
if ! ./gradlew --no-daemon --console=plain apiExampleMod > "$output/example-build.log" 2>&1; then
    cat "$output/example-build.log" >&2
    exit 1
fi
cp "build/examples/observatory-api-example-$mod_version.jar" "$game_dir/mods/"
printf 'attackTargets=true\n' > "$game_dir/config/observatory-client.properties"
cat > "$game_dir/options.txt" <<'OPTIONS'
fullscreen:false
guiScale:2
lang:en_us
tutorialStep:none
maxFps:30
renderDistance:4
simulationDistance:5
pauseOnLostFocus:false
enableVsync:false
soundCategory_master:0.0
OPTIONS

export OBSERVATORY_CLIENT_SMOKE_GAME_DIR="$game_dir"
cat > "$output/client-smoke.init.gradle" <<'GRADLE'
gradle.rootProject { project ->
    project.afterEvaluate {
        project.neoForge.runs.named('client') { run ->
            run.gameDirectory.set(project.layout.dir(project.providers.environmentVariable('OBSERVATORY_CLIENT_SMOKE_GAME_DIR').map { new File(it) }))
            run.systemProperty 'observatory.clientSmoke', 'true'
            run.programArguments.addAll('--width', '1100', '--height', '760')
        }
    }
}
GRADLE

setsid ./gradlew --no-daemon --console=plain -I "$output/client-smoke.init.gradle" runClient > "$log" 2>&1 &
client_pid=$!

cleanup() {
    local result=$?
    trap - EXIT
    if (( result != 0 )); then
        tail -n 100 "$log" >&2
        if [[ -n ${window:-} ]]; then
            import -window "$window" "$output/failure.png" || true
        fi
    fi
    kill -TERM -- "-$client_pid" 2>/dev/null || true
    wait "$client_pid" 2>/dev/null || true
    exit "$result"
}
trap cleanup EXIT

wait_for_marker() {
    local marker=$1 timeout=$2
    local deadline=$((SECONDS + timeout))
    until grep -qE "Observatory smoke ($marker)( |$)" "$log"; do
        if ! kill -0 "$client_pid" 2>/dev/null || (( SECONDS >= deadline )); then
            echo "Graphical smoke did not reach $marker." >&2
            return 1
        fi
        sleep 1
    done
    echo "Reached $marker."
}

move_to_marker() {
    local marker=$1 x y
    read -r x y < <(sed -nE "s/.*Observatory smoke $marker ([0-9]+) ([0-9]+).*/\1 \2/p" "$log" | tail -n 1)
    xdotool mousemove --sync --window "$window" "$x" "$y"
}

click_marker() {
    move_to_marker "$1"
    xdotool click 1
}

choose_world_layer() {
    local prefix=$1
    wait_for_marker "${prefix}_WORLD_TAB|${prefix}_LAYER_SELECTOR" 45
    if grep -qF "Observatory smoke ${prefix}_WORLD_TAB " "$log"; then
        click_marker "${prefix}_WORLD_TAB"
    fi
    wait_for_marker "${prefix}_LAYER_SELECTOR" 45
    click_marker "${prefix}_LAYER_SELECTOR"
    wait_for_marker "${prefix}_LAYER_CHOICE" 45
    click_marker "${prefix}_LAYER_CHOICE"
}

wait_for_marker SURVIVAL_READY 600
window=$(xdotool search --onlyvisible --name '^Minecraft.*1\.21\.1' | sed -n '1p')
xdotool windowfocus --sync "$window"
xdotool key --clearmodifiers o
wait_for_marker INSPECTOR_RENDERED 45
import -window "$window" "$output/inspector.png"
click_marker INSPECTOR_RENDERED
wait_for_marker WORLD_TAB_RENDERED 45
click_marker WORLD_TAB_RENDERED
wait_for_marker SCAN_RENDERED 45
import -window "$window" "$output/world-panel.png"
xdotool key --clearmodifiers Escape
wait_for_marker OVERLAY_RENDERED 45
import -window "$window" "$output/world-overlay.png"
xdotool key --clearmodifiers o
choose_world_layer STRUCTURE
wait_for_marker STRUCTURE_SCAN_BUTTON 45
click_marker STRUCTURE_SCAN_BUTTON
wait_for_marker STRUCTURE_SCAN_RENDERED 45
import -window "$window" "$output/structure-panel.png"
xdotool key --clearmodifiers Escape
wait_for_marker STRUCTURE_OVERLAY_RENDERED 45
import -window "$window" "$output/structure-overlay.png"
xdotool key --clearmodifiers o
choose_world_layer SPAWNER
wait_for_marker SPAWNER_SCAN_BUTTON 45
click_marker SPAWNER_SCAN_BUTTON
wait_for_marker SPAWNER_SCAN_RENDERED 45
import -window "$window" "$output/spawner-panel.png"
xdotool key --clearmodifiers Escape
wait_for_marker SPAWNER_OVERLAY_RENDERED 45
import -window "$window" "$output/spawner-overlay.png"
xdotool key --clearmodifiers i
wait_for_marker SPAWNER_AIMED 45
xdotool click 1
wait_for_marker SPAWNER_PICK_RENDERED 45
import -window "$window" "$output/spawner-pick-panel.png"
xdotool key --clearmodifiers Escape
wait_for_marker SPAWNER_PICK_OVERLAY_RENDERED 45
import -window "$window" "$output/spawner-pick-overlay.png"
wait_for_marker ENCLOSURE_FENCE_AIMED 45
xdotool click 1
wait_for_marker ENCLOSURE_PAIR_READY 45
import -window "$window" "$output/enclosure-panel.png"
click_marker ENCLOSURE_PAIR_READY
wait_for_marker ENCLOSURE_PAIR_HIGHLIGHTED 45
xdotool key --clearmodifiers Escape
wait_for_marker ENCLOSURE_OVERLAY_RENDERED 45
import -window "$window" "$output/enclosure-highlight.png"
xdotool key --clearmodifiers o
wait_for_marker ENCLOSURE_LOCATE_ROW 45
click_marker ENCLOSURE_LOCATE_ROW
wait_for_marker ENCLOSURE_LOCATE_BUTTON 45
click_marker ENCLOSURE_LOCATE_BUTTON
wait_for_marker ENCLOSURE_LOCATE_RENDERED 45
import -window "$window" "$output/enclosure-locate.png"
xdotool key --clearmodifiers o
wait_for_marker ENCLOSURE_HIDE_BUTTON 45
click_marker ENCLOSURE_HIDE_BUTTON
wait_for_marker ENCLOSURE_LOCATE_HIDDEN 45
xdotool key --clearmodifiers Escape
wait_for_marker WARDEN_TARGETS_RENDERED 45
import -window "$window" "$output/warden-targets.png"
convert "$output/warden-targets.png" -gravity center -crop '80%x70%+0+0' +repage -depth 8 rgb:- | python3 -c '
import sys

pixels = sys.stdin.buffer.read()
movement = combat = 0
for red, green, blue in zip(pixels[::3], pixels[1::3], pixels[2::3]):
    movement += red >= 150 and red - green >= 36 and blue - green >= 32
    combat += red >= 150 and red - green >= 45 and green - blue >= 15 and blue >= 30
if min(movement, combat) < 12:
    raise SystemExit(f"Expected visible movement and attack colors, saw {movement} and {combat} pixels.")
'
xdotool key --clearmodifiers i
wait_for_marker WARDEN_AIMED 45
xdotool click 1
xdotool key --clearmodifiers o
wait_for_marker WARDEN_INSPECTOR_RENDERED 45
import -window "$window" "$output/warden-inspector.png"
xdotool key --clearmodifiers 5
wait_for_marker KEYBOARD_TAB_SWITCHED 45
import -window "$window" "$output/keyboard-routes.png"
xdotool key --clearmodifiers o
wait_for_marker KEYBOARD_CLOSED 45

check_export() {
    local source=$1
    xdotool sleep 0.25
    xdotool key --clearmodifiers t
    xdotool sleep 0.25
    xdotool type --clearmodifiers '/observatory export'
    xdotool key --clearmodifiers Return
    local report
    report=$(python3 - "$game_dir/observatory/exports" "$source" <<'PY'
import json
from pathlib import Path
import sys
import time

directory, expected = Path(sys.argv[1]), sys.argv[2]
deadline = time.monotonic() + 20
while time.monotonic() < deadline:
    for report in directory.glob('observation-*.json'):
        document = json.loads(report.read_text(encoding='utf-8'))
        if document['source'] != expected:
            continue
        assert document['schemaVersion'] == 1 and document['ageMillis'] >= 0
        snapshot = document['snapshot']
        assert snapshot['status'] == 'ok' and snapshot['dimension'] == 'minecraft:overworld'
        warden = next(mob for mob in snapshot['mobs'] if mob['name'] == 'Smoke Warden')
        assert document['selectedMob'] == warden['id'] and warden['warden'] is not None
        if expected == 'AUTHORITATIVE':
            assert warden['warden']['anger'] == 100 and warden['warden']['disturbance'] is not None
            assert warden['attackTarget']['name'] == 'Smoke Target' and warden['targetBlock'] is not None
        else:
            assert snapshot['world'] is None and snapshot['enclosure'] is None and snapshot['scan'] is None
            assert warden['attackTarget'] is None and warden['targetBlock'] is None
            assert warden['warden']['suspect'] is None
        print(report)
        sys.exit(0)
    time.sleep(0.25)
raise SystemExit(f'Did not find the {expected} Observatory JSON export')
PY
)
    python3 examples/json/read_observation.py "$report"
    cp -- "$report" "$output/observation-${source,,}.json"
}

check_export AUTHORITATIVE
xdotool key --clearmodifiers F7
wait_for_marker SDK_CLIENT_WORLD_RENDERED 45
wait_for_marker SDK_CLIENT_DRAFT_RENDERED 45
import -window "$window" "$output/sdk-world.png"
xdotool key --clearmodifiers F6
wait_for_marker SDK_CLIENT_CLOSED 45
xdotool key --clearmodifiers t
xdotool sleep 0.25
xdotool type --clearmodifiers '/observatory_sdk_panel world'
xdotool key --clearmodifiers Return
wait_for_marker SDK_EXAMPLE_PANEL_VISIBLE 45
xdotool key --clearmodifiers Escape
xdotool sleep 0.25
xdotool key --clearmodifiers F8
wait_for_marker CLIENT_VIEW_READY 45
xdotool key --clearmodifiers o
wait_for_marker 'CLIENT_VIEW_RENDERED|CLIENT_VIEW_NEARBY_TAB' 45
if grep -qF 'Observatory smoke CLIENT_VIEW_NEARBY_TAB ' "$log"; then
    click_marker CLIENT_VIEW_NEARBY_TAB
fi
wait_for_marker CLIENT_VIEW_RENDERED 45
import -window "$window" "$output/client-view.png"
wait_for_marker CLIENT_VIEW_PIN_CHIP 45
click_marker CLIENT_VIEW_PIN_CHIP
wait_for_marker CLIENT_VIEW_PINNED 45
import -window "$window" "$output/client-view-pinned.png"

wait_for_marker CLIENT_VIEW_WORLD_TAB 45
click_marker CLIENT_VIEW_WORLD_TAB
wait_for_marker CLIENT_VIEW_WORLD_LOCKED 45
import -window "$window" "$output/client-view-locked.png"
xdotool key --clearmodifiers Escape
check_export CLIENT_TRACKED
echo "Survival overlays, SDK controls, and both JSON export sources verified. Evidence: $output"
