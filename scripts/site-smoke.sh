#!/usr/bin/env bash
# Drives the Site tab in a real client: marks a site, keeps a block, styles and paints it, then builds part of it.
# Run inside a disposable X11 display, for example with xvfb-run.
# The fixture (src/test/java/dev/observatory/client/SiteSmoke.java) aims the player and checks
# results on the integrated server; it asks for each click, drag or screenshot as a numbered
# "SITE_DO <n> <action>" line, and this script performs it with real input.
set -euo pipefail

repo=$(cd "$(dirname "$0")/.." && pwd)
cd "$repo"
: "${DISPLAY:?Run the graphical smoke inside Xvfb or another disposable X11 display}"
export LIBGL_ALWAYS_SOFTWARE=1

mkdir -p build/site-smoke
output=$(mktemp -d "$repo/build/site-smoke/session.XXXXXX")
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

export OBSERVATORY_SITE_SMOKE_GAME_DIR="$game_dir"
cat > "$output/site-smoke.init.gradle" <<'GRADLE'
gradle.rootProject { project ->
    project.afterEvaluate {
        project.neoForge.runs.named('client') { run ->
            run.gameDirectory.set(project.layout.dir(project.providers.environmentVariable('OBSERVATORY_SITE_SMOKE_GAME_DIR').map { new File(it) }))
            run.systemProperty 'observatory.siteSmoke', 'true'
            run.programArguments.addAll('--width', '1100', '--height', '760')
        }
    }
}
GRADLE

setsid ./gradlew --no-daemon --console=plain -I "$output/site-smoke.init.gradle" runClient > "$log" 2>&1 &
client_pid=$!
window=

cleanup() {
    local result=$?
    trap - EXIT
    if (( result != 0 )); then
        tail -n 100 "$log" >&2
        if [[ -n $window ]]; then import -window "$window" "$output/failure.png" || true; fi
    fi
    kill -TERM -- "-$client_pid" 2>/dev/null || true
    wait "$client_pid" 2>/dev/null || true
    exit "$result"
}
trap cleanup EXIT

deadline=$((SECONDS + 900))
next=0
until grep -q "Observatory smoke SITE_COMPLETE" "$log"; do
    if grep -q "Observatory smoke SITE_FAILED" "$log"; then
        grep "Observatory smoke SITE_FAILED" "$log" >&2
        exit 1
    fi
    if ! kill -0 "$client_pid" 2>/dev/null || (( SECONDS >= deadline )); then
        echo "Site smoke did not finish." >&2
        exit 1
    fi
    line=$(grep -E "Observatory smoke SITE_DO $next( |$)" "$log" | tail -n 1 || true)
    if [[ -z $line ]]; then
        sleep 0.5
        continue
    fi
    if [[ -z $window ]]; then
        window=$(xdotool search --onlyvisible --name '^Minecraft.*1\.21\.1' | sed -n '1p')
        xdotool windowfocus --sync "$window"
    fi
    read -r -a action <<<"$(sed -E "s/.*Observatory smoke SITE_DO $next //" <<<"$line")"
    echo "Step $next: ${action[*]}"
    case ${action[0]} in
        right) xdotool click 3 ;;
        left) xdotool click 1 ;;
        click)
            xdotool mousemove --sync --window "$window" "${action[1]}" "${action[2]}"
            xdotool click 1 ;;
        drag)
            xdotool mousemove --sync --window "$window" "${action[1]}" "${action[2]}"
            xdotool mousedown 1
            for i in 1 2 3 4 5 6 7 8; do
                x=$(( action[1] + (action[3] - action[1]) * i / 8 ))
                y=$(( action[2] + (action[4] - action[2]) * i / 8 ))
                xdotool mousemove --sync --window "$window" "$x" "$y"
                sleep 0.1
            done
            sleep 0.3
            xdotool mouseup 1 ;;
        shot)
            sleep 1
            import -window "$window" "$output/${action[1]}.png" ;;
        *) echo "Unknown action ${action[*]}" >&2; exit 1 ;;
    esac
    next=$((next + 1))
done
grep -E "Observatory smoke SITE_(MARKED|KEPT|LAYOUT|PAINTED|GHOSTS|PLACED|REFILLED|OUTSIDE|PROGRESS|COMPLETE)" "$log" | sed -E 's/.*Observatory smoke //'
echo "Site marking, keeping, styling, painting, ghosts and building verified. Evidence: $output"
