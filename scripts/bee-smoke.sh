#!/usr/bin/env bash
# Drives the Bees tab of a real client: click a hive in Inspect mode, read the check, see the
# overlay, model full hives, hide a layer and clear the check.
# Run inside a disposable X11 display, for example with xvfb-run.
set -euo pipefail

repo=$(cd "$(dirname "$0")/.." && pwd)
cd "$repo"
: "${DISPLAY:?Run the graphical smoke inside Xvfb or another disposable X11 display}"
export LIBGL_ALWAYS_SOFTWARE=1

mkdir -p build/bee-smoke
output=$(mktemp -d "$repo/build/bee-smoke/session.XXXXXX")
game_dir="$output/game"
log="$output/client.log"
mkdir -p "$game_dir/mods"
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
OPTIONS

export OBSERVATORY_BEE_SMOKE_GAME_DIR="$game_dir"
cat > "$output/bee-smoke.init.gradle" <<'GRADLE'
gradle.rootProject { project ->
    project.afterEvaluate {
        project.neoForge.runs.named('client') { run ->
            run.gameDirectory.set(project.layout.dir(project.providers.environmentVariable('OBSERVATORY_BEE_SMOKE_GAME_DIR').map { new File(it) }))
            run.systemProperty 'observatory.beeSmoke', 'true'
            run.programArguments.addAll('--width', '1100', '--height', '760')
        }
    }
}
GRADLE

setsid ./gradlew --no-daemon --console=plain -I "$output/bee-smoke.init.gradle" runClient > "$log" 2>&1 &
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
        if grep -q "Observatory smoke BEE_FAILED" "$log"; then
            grep "Observatory smoke BEE_FAILED" "$log" >&2
            return 1
        fi
        if ! kill -0 "$client_pid" 2>/dev/null || (( SECONDS >= deadline )); then
            echo "Bee smoke did not reach $marker." >&2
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

shot() {
    import -window "$window" "$output/$1.png"
}

wait_for_marker BEE_HIVE_AIMED 600
window=$(xdotool search --onlyvisible --name '^Minecraft.*1\.21\.1' | sed -n '1p')
xdotool windowfocus --sync "$window"
xdotool click 1
wait_for_marker BEE_CHECK 120
grep -E "Observatory smoke BEE_CHECK|Bee smoke finding" "$log" | sed -E 's/.*(Observatory smoke |Bee smoke )//'
wait_for_marker BEE_PANEL_RENDERED 45
shot bees-panel
xdotool key --clearmodifiers Escape
wait_for_marker BEE_OVERLAY_RENDERED 45
shot bees-overlay
xdotool key --clearmodifiers o
wait_for_marker BEE_FULL_BUTTON 45
click_marker BEE_FULL_BUTTON
wait_for_marker BEE_FULL_READY 120
shot bees-full
wait_for_marker BEE_HEAT_TOGGLE 45
click_marker BEE_HEAT_TOGGLE
wait_for_marker BEE_HEAT_HIDDEN 45
wait_for_marker BEE_CLEAR_BUTTON 45
click_marker BEE_CLEAR_BUTTON
wait_for_marker BEE_SMOKE_COMPLETE 60
shot bees-cleared
echo "Bees tab, overlay, full hives, layer toggle and clear verified. Evidence: $output"
