#!/usr/bin/env bash
# Drives the Palette tab of a real client with mouse clicks and typing.
# Run inside a disposable X11 display, for example with xvfb-run.
set -euo pipefail

repo=$(cd "$(dirname "$0")/.." && pwd)
cd "$repo"
: "${DISPLAY:?Run the graphical smoke inside Xvfb or another disposable X11 display}"
export LIBGL_ALWAYS_SOFTWARE=1

mkdir -p build/palette-smoke
output=$(mktemp -d "$repo/build/palette-smoke/session.XXXXXX")
game_dir="$output/game"
log="$output/client.log"
mkdir -p "$game_dir/mods"
# Optional: a folder of third-party mod jars to test with, such as one filled by
# scripts/fetch_test_mods.py. They are copied into this disposable profile only.
if [[ -n ${OBSERVATORY_TEST_MODS:-} ]]; then
    cp "$OBSERVATORY_TEST_MODS"/*.jar "$game_dir/mods/"
fi
cat > "$game_dir/options.txt" <<'OPTIONS'
version:3955
onboardAccessibility:false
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
key_key.observatory_debug.pick_color:key.keyboard.p
OPTIONS

export OBSERVATORY_PALETTE_SMOKE_GAME_DIR="$game_dir"
cat > "$output/palette-smoke.init.gradle" <<'GRADLE'
gradle.rootProject { project ->
    project.afterEvaluate {
        project.neoForge.runs.named('client') { run ->
            run.gameDirectory.set(project.layout.dir(project.providers.environmentVariable('OBSERVATORY_PALETTE_SMOKE_GAME_DIR').map { new File(it) }))
            run.systemProperty 'observatory.paletteSmoke', 'true'
            run.programArguments.addAll('--width', '1100', '--height', '760')
        }
    }
}
GRADLE

setsid ./gradlew --no-daemon --console=plain -I "$output/palette-smoke.init.gradle" runClient > "$log" 2>&1 &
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
        if grep -q "Observatory smoke PALETTE_FAILED" "$log"; then
            grep "Observatory smoke PALETTE_FAILED" "$log" >&2
            return 1
        fi
        if ! kill -0 "$client_pid" 2>/dev/null || (( SECONDS >= deadline )); then
            echo "Palette smoke did not reach $marker." >&2
            return 1
        fi
        sleep 1
    done
    echo "Reached $marker."
}

click_marker() {
    local marker=$1 x y
    read -r x y < <(sed -nE "s/.*Observatory smoke $marker ([0-9]+) ([0-9]+).*/\1 \2/p" "$log" | tail -n 1)
    xdotool mousemove --sync --window "$window" "$x" "$y"
    xdotool click 1
}

replace_text() {
    xdotool key --clearmodifiers ctrl+a
    xdotool type --delay 60 "$1"
}

shot() {
    import -window "$window" "$output/$1.png"
}

wait_for_marker PALETTE_READY 600
window=$(xdotool search --onlyvisible --name '^Minecraft.*1\.21\.1' | sed -n '1p')
xdotool windowfocus --sync "$window"
wait_for_marker PALETTE_COLORS_OK 120
grep -E "Observatory smoke PALETTE_(INDEXED|FLAGS)|Palette smoke (color|similar|pattern)" "$log" | sed -E 's/.*(Observatory smoke |Palette smoke )//'
wait_for_marker PALETTE_TAB 45
click_marker PALETTE_TAB
wait_for_marker PALETTE_FIELD 45
shot palette-open
click_marker PALETTE_FIELD
replace_text '#2E6B5A'
wait_for_marker PALETTE_HEX_SHOWN 45
shot match-hex
replace_text 'oak pl'
wait_for_marker PALETTE_NAME_ROW 45
shot name-search
click_marker PALETTE_NAME_ROW
wait_for_marker PALETTE_NAME_CHOSEN 45
wait_for_marker PALETTE_RESULT_ROW 45
click_marker PALETTE_RESULT_ROW
wait_for_marker PALETTE_ADD 45
shot match-block
click_marker PALETTE_ADD
wait_for_marker PALETTE_ADDED 45
wait_for_marker PALETTE_FLAG 45
click_marker PALETTE_FLAG
wait_for_marker PALETTE_FLAGGED 45
shot flagged
wait_for_marker PALETTE_FLAG_AVOID 45
click_marker PALETTE_FLAG_AVOID
wait_for_marker PALETTE_FLAG_HIDDEN 45
wait_for_marker PALETTE_FLAG_HIDE 45
click_marker PALETTE_FLAG_HIDE
wait_for_marker PALETTE_FLAG_CLEARED 45
wait_for_marker PALETTE_FLAGS_ON 45
click_marker PALETTE_FLAGS_ON
wait_for_marker PALETTE_FLAGS_OFF 45
wait_for_marker PALETTE_PICK 45
click_marker PALETTE_PICK
wait_for_marker PALETTE_PICK_WORLD 45
shot pick-hint
xdotool click 1
wait_for_marker PALETTE_PICKED 45
shot picked
wait_for_marker PALETTE_LIST_SHOWN 60
shot match-list
wait_for_marker PALETTE_GRADIENT_SHOWN 60
shot gradient
wait_for_marker PALETTE_GRADIENT_WALL_SHOWN 60
shot gradient-wall
wait_for_marker PALETTE_VARIATION_SHOWN 60
shot variation
wait_for_marker PALETTE_LOOK 60
click_marker PALETTE_LOOK
wait_for_marker PALETTE_LOOK_CHANGED 45
wait_for_marker PALETTE_VARIATION_SCATTER_SHOWN 60
shot variation-scatter
wait_for_marker PALETTE_VARIATION_FADE_SHOWN 60
shot variation-fade
wait_for_marker PALETTE_ROOM_SHOWN 60
shot room
wait_for_marker PALETTE_HARMONY_SHOWN 60
shot harmony
wait_for_marker PALETTE_HARMONY_WALL_SHOWN 60
shot harmony-wall
wait_for_marker PALETTE_PALETTES_SHOWN 60
shot palettes
wait_for_marker PALETTE_PALETTES_WALL_SHOWN 60
shot palettes-wall
wait_for_marker PALETTE_RELOADED 300
wait_for_marker PALETTE_KEY_PICK_READY 45
xdotool key --clearmodifiers p
wait_for_marker PALETTE_KEY_PICKED 45
wait_for_marker PALETTE_TAB_KEY_READY 45
xdotool key --clearmodifiers 9
wait_for_marker PALETTE_TAB_KEY_OPEN 45
wait_for_marker PALETTE_COMPLETE 45
grep -E "Observatory smoke PALETTE_(ADDED|FLAGGED|FLAG_HIDDEN|FLAG_CLEARED|PICKED|WALL|STEP_SWAPPED|SIMILAR_SWAP|SWAPPED|SHUFFLED|RELOADED)|Palette smoke (gradient|mix|room|clipboard|file)" "$log" \
    | sed -E 's/.*(Observatory smoke |Palette smoke )//'
echo "Palette searches, picking, gradients, harmonies, saved palettes and reload verified. Evidence: $output"
