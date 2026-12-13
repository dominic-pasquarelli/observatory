#!/usr/bin/env bash
# Run on a disposable X11 display. Both offline-mode servers bind to loopback only.
set -euo pipefail

repo=$(cd "$(dirname "$0")/.." && pwd)
cd "$repo"
: "${DISPLAY:?Run the multiplayer smoke inside Xvfb or another disposable X11 display}"
export LIBGL_ALWAYS_SOFTWARE=1

mkdir -p build/multiplayer-smoke
output=$(mktemp -d "$repo/build/multiplayer-smoke/session.XXXXXX")
player=ObservatoryBot
version=$(sed -n 's/^minecraft_version=//p' gradle.properties)
mod_version=$(sed -n 's/^mod_version=//p' gradle.properties)
port=$(python3 - <<'PY'
import socket
with socket.socket() as sock:
    sock.bind(("127.0.0.1", 0))
    print(sock.getsockname()[1])
PY
)
export OBSERVATORY_SMOKE_ADDRESS="127.0.0.1:$port"
export OBSERVATORY_SMOKE_PLAYER="$player"
init="$output/multiplayer-smoke.init.gradle"
cat > "$init" <<'GRADLE'
gradle.rootProject { project ->
    project.afterEvaluate {
        def env = project.providers
        project.neoForge.runs.named('client') { run ->
            run.gameDirectory.set(project.layout.dir(env.environmentVariable('OBSERVATORY_SMOKE_CLIENT_DIR').map { new File(it) }))
            run.systemProperty 'observatory.multiplayerSmoke', env.environmentVariable('OBSERVATORY_SMOKE_SESSION').get()
            run.jvmArguments.addAll('-Xmx2G', '-XX:ActiveProcessorCount=4')
            run.programArguments.addAll('--width', '1100', '--height', '760',
                    '--username', env.environmentVariable('OBSERVATORY_SMOKE_PLAYER').get(),
                    '--quickPlayMultiplayer', env.environmentVariable('OBSERVATORY_SMOKE_ADDRESS').get())
        }
        project.neoForge.runs.named('server') { run ->
            run.gameDirectory.set(project.layout.dir(env.environmentVariable('OBSERVATORY_SMOKE_SERVER_DIR').map { new File(it) }))
            run.systemProperty 'observatory.serverApiSmoke', env.environmentVariable('OBSERVATORY_SMOKE_PLAYER').get()
            run.jvmArguments.addAll('-Xmx1G', '-XX:ActiveProcessorCount=3')
        }
        ['Client', 'Server'].each { name ->
            project.tasks.named("create${name}LaunchScript") {
                launchScript.set(project.file(env.environmentVariable('OBSERVATORY_SMOKE_SESSION_DIR').get() + "/${name}.sh"))
            }
        }
    }
}
GRADLE

stop_process_group() {
    local pid=${1:-}
    if [[ -n "$pid" ]]; then
        kill -TERM -- "-$pid" 2>/dev/null || true
        wait "$pid" 2>/dev/null || true
    fi
}

cleanup() {
    local result=$?
    trap - EXIT
    if (( result != 0 )); then
        for log in "${setup_log:-}" "${server_log:-}" "${client_log:-}"; do
            if [[ -f "$log" ]]; then
                echo "Last lines of $log:"
                tail -n 70 "$log" >&2
            fi
        done
        if [[ -n ${window:-} ]]; then
            import -window "$window" "$session_dir/failure.png" || true
        fi
    fi
    stop_process_group "${client_pid:-}"
    stop_process_group "${server_pid:-}"
    exit "$result"
}
trap cleanup EXIT

prepare() {
    local session=$1
    shift
    session_dir="$output/$session"
    setup_log="$session_dir/setup.log"
    server_log="$session_dir/server.log"
    client_log="$session_dir/client.log"
    server_dir="$session_dir/server"
    client_dir="$session_dir/client"
    mkdir -p "$server_dir" "$client_dir"
    export OBSERVATORY_SMOKE_SESSION="$session" OBSERVATORY_SMOKE_SESSION_DIR="$session_dir"
    export OBSERVATORY_SMOKE_SERVER_DIR="$server_dir" OBSERVATORY_SMOKE_CLIENT_DIR="$client_dir"
    cat > "$client_dir/options.txt" <<'OPTIONS'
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
    printf 'eula=true\n' > "$server_dir/eula.txt"
    cat > "$server_dir/server.properties" <<OPTIONS
server-ip=127.0.0.1
server-port=$port
online-mode=false
enforce-secure-profile=false
level-type=minecraft:flat
generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}]}
level-seed=0
generate-structures=false
gamemode=survival
view-distance=6
simulation-distance=5
OPTIONS
    ./gradlew --no-daemon --console=plain -I "$init" testClasses createClientLaunchScript "$@" > "$setup_log" 2>&1
    mkfifo "$session_dir/console"
    exec {console_fd}<>"$session_dir/console"
}

wait_for_log() {
    local log=$1 pattern=$2 timeout=$3 pid=$4
    local deadline=$((SECONDS + timeout))
    until grep -qE "$pattern" "$log"; do
        if ! kill -0 "$pid" 2>/dev/null || (( SECONDS >= deadline )); then
            echo "Multiplayer smoke did not reach $pattern." >&2
            return 1
        fi
        sleep 1
    done
}

wait_for_marker() {
    wait_for_log "$client_log" "Observatory smoke $1( |$)" "$2" "$client_pid"
    echo "Reached $1 in $OBSERVATORY_SMOKE_SESSION."
}

click_marker() {
    local x y
    read -r x y < <(sed -nE "s/.*Observatory smoke $1 ([0-9]+) ([0-9]+).*/\1 \2/p" "$client_log" | tail -n 1)
    xdotool mousemove --sync --window "$window" "$x" "$y" click 1
}

start_client() {
    wait_for_log "$server_log" 'Done \(.*\)! For help' 150 "$server_pid"
    printf '%s\n' 'gamerule doMobSpawning false' >&"$console_fd"
    setsid bash "$session_dir/Client.sh" > "$client_log" 2>&1 &
    client_pid=$!
    wait_for_marker REMOTE_CONNECTED 240
    wait_for_log "$server_log" "$player joined the game" 30 "$server_pid"
    printf '%s\n' "execute at $player run summon minecraft:horse ~ ~ ~4 {CustomName:'\"NetworkStable\"',NoAI:1b,Tame:1b}" >&"$console_fd"
    wait_for_log "$server_log" 'Summoned new NetworkStable' 30 "$server_pid"
    if [[ "$OBSERVATORY_SMOKE_SESSION" == companion ]]; then
        wait_for_log "$server_log" 'Observatory smoke SERVER_API_DENIED' 30 "$server_pid"
        printf '%s\n' "execute as $player at @s run observatory_sdk_block ~6 ~ ~" >&"$console_fd"
        wait_for_log "$server_log" 'Observatory block inspection DENIED' 30 "$server_pid"
        printf '%s\n' "op $player" >&"$console_fd"
        wait_for_log "$server_log" 'Observatory smoke SERVER_API_DIRECT' 30 "$server_pid"
        printf '%s\n' "deop $player" >&"$console_fd"
        wait_for_log "$server_log" 'Observatory smoke SERVER_API_RESTORED_DENIAL' 30 "$server_pid"
    fi
    window=$(xdotool search --onlyvisible --name '^Minecraft.*1\.21\.1' | sed -n '1p')
    xdotool windowfocus --sync "$window"
    xdotool key --clearmodifiers o
    wait_for_marker REMOTE_WORLD_TAB 45
    import -window "$window" "$session_dir/nearby.png"
    click_marker REMOTE_WORLD_TAB
    wait_for_marker REMOTE_WORLD_LOCKED 45
    import -window "$window" "$session_dir/world-locked.png"
}

stop_session() {
    stop_process_group "$client_pid"
    unset client_pid window
    printf '%s\n' stop >&"$console_fd"
    wait_for_log "$server_log" 'All dimensions are saved' 45 "$server_pid"
    stop_process_group "$server_pid"
    unset server_pid
    exec {console_fd}>&-
}

run_sdk_scan() {
    local id
    printf '%s\n' "execute as $player run observatory_sdk_scan start" >&"$console_fd"
    wait_for_log "$server_log" 'Observatory queued scan [0-9a-f-]{36}\.' 30 "$server_pid"
    id=$(sed -nE 's/.*Observatory queued scan ([0-9a-f-]{36})\./\1/p' "$server_log" | tail -n 1)
    local deadline=$((SECONDS + 30))
    until grep -qE "Observatory scan $id COMPLETED \([1-9][0-9]* world cells\)\." "$server_log"; do
        if ! kill -0 "$server_pid" 2>/dev/null || (( SECONDS >= deadline )); then
            echo "SDK example scan $id did not return a complete world result." >&2
            return 1
        fi
        printf '%s\n' "execute as $player run observatory_sdk_scan status $id" >&"$console_fd"
        sleep 1
    done
    echo "Separate SDK example started and read a world scan."
}

prepare companion createServerLaunchScript apiExampleMod
mkdir -p "$server_dir/mods"
cp "build/examples/observatory-api-example-$mod_version.jar" "$server_dir/mods/"
setsid bash "$session_dir/Server.sh" <&"$console_fd" > "$server_log" 2>&1 &
server_pid=$!
start_client
printf '%s\n' "op $player" >&"$console_fd"
wait_for_marker REMOTE_SCAN_BUTTON 45
click_marker REMOTE_SCAN_BUTTON
wait_for_marker REMOTE_SCAN_RENDERED 45
import -window "$window" "$session_dir/world-scan.png"
wait_for_marker REMOTE_SCAN_RETAINED 45
printf '%s\n' "execute at $player run summon minecraft:enderman ~3 ~ ~ {CustomName:'\"NetworkEnder\"',NoAI:1b,Silent:1b}" >&"$console_fd"
wait_for_log "$server_log" 'Summoned new NetworkEnder' 30 "$server_pid"
wait_for_marker REMOTE_TELEPORT_READY 60
import -window "$window" "$session_dir/teleport-odds.png"
wait_for_log "$server_log" 'Observatory smoke SERVER_API_CACHED_SCAN' 30 "$server_pid"
printf '%s\n' "execute as $player run observatory_sdk_count" >&"$console_fd"
wait_for_log "$server_log" 'Observatory observed [1-9][0-9]* nearby mobs?\.' 30 "$server_pid"
run_sdk_scan
printf '%s\n' "execute as $player at @s run setblock ~6 ~ ~ minecraft:oak_log[axis=x]" >&"$console_fd"
printf '%s\n' "execute as $player at @s run observatory_sdk_block ~6 ~ ~" >&"$console_fd"
wait_for_log "$server_log" 'Observatory block minecraft:oak_log.*observatory_sdk_example:block_state.*create=MISSING_MODS.*missing=MISSING_MODS' 30 "$server_pid"
printf '%s\n' "deop $player" >&"$console_fd"
wait_for_log "$server_log" 'Observatory smoke SERVER_API_REVOKED' 30 "$server_pid"
stop_session

prepare vanilla
# The mapped NeoForge run above resolves Mojang's original dedicated server artifact as an input.
neoform_artifacts="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/neoformruntime/artifacts"
vanilla_jar="$neoform_artifacts/minecraft_${version}_server.jar"
python3 - "$vanilla_jar" "$neoform_artifacts/minecraft_${version}_version_manifest.json" <<'PY'
import hashlib
import json
from pathlib import Path
import sys

server_jar, manifest = map(Path, sys.argv[1:])
with server_jar.open("rb") as jar:
    actual = hashlib.file_digest(jar, "sha1").hexdigest()
expected = json.loads(manifest.read_text(encoding="utf-8"))["downloads"]["server"]["sha1"]
if actual != expected:
    raise SystemExit("The cached vanilla server does not match Mojang's version manifest.")
PY
(
    cd "$server_dir"
    exec setsid "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Xmx1G -XX:ActiveProcessorCount=3 -jar "$vanilla_jar" nogui
) <&"$console_fd" > "$server_log" 2>&1 &
server_pid=$!
start_client
stop_session
echo "Dedicated permissions, scan lifecycle, enderman teleport check, optional-addon fallback, and vanilla connection verified over TCP. Evidence: $output"
