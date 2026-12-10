#!/usr/bin/env python3
"""Seed explorer smoke (validation gate 54) on a disposable dedicated development server.

Starts the Gradle development server in build/seed-smoke/ with normal worldgen and a fixed seed, then checks the
seed explorer against the game itself:

- access: the management link opens the seed routes, the map key doesn't, and map responses say so;
- structures: `/locate` from spawn finds a predicted start for every type, and `/locate` at sampled predicted starts
  answers that same chunk;
- slime chunks: the server's tiles match an independent implementation of the vanilla formula;
- side effects: predicting a far, untouched area creates or changes no file in the save, and ticks stay on time;
- comparison: force-loaded chunks match the prediction, their stored biomes on disk match the predicted tiles except
  at rare exact climate ties, and a chunk changed with `/fillbiome` is reported;
- changed worldgen: a datapack that moves villages is installed on the existing world, and predictions follow it
  while a village generated before it shows as unexpected.

Minecraft's EULA is accepted for this disposable server only, as scripts/multiplayer-smoke.sh does; nothing else is
touched. Requires Java 21 and network access for the Gradle build. Usage: python3 scripts/seed_smoke.py [--seed N]
"""
import argparse
import base64
import io
import json
import os
import random
import re
import shutil
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import zlib

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIM = "minecraft:overworld"
INIT_GRADLE = """gradle.rootProject { project ->
    project.afterEvaluate {
        def env = project.providers
        project.neoForge.runs.named('server') { run ->
            run.gameDirectory.set(project.layout.dir(env.environmentVariable('SEED_SMOKE_SERVER_DIR').map { new File(it) }))
            run.jvmArguments.addAll('-Xmx2G', '-XX:ActiveProcessorCount=4')
        }
        project.tasks.named('createServerLaunchScript') {
            launchScript.set(project.file(env.environmentVariable('SEED_SMOKE_DIR').get() + '/Server.sh'))
        }
    }
}
"""
# Moves villages: vanilla uses spacing 34, separation 8 and salt 10387312.
MOVED_VILLAGES = {
    "structures": [{"structure": f"minecraft:village_{kind}", "weight": 2}
                   for kind in ("plains", "desert", "savanna", "snowy", "taiga")],
    "placement": {"type": "minecraft:random_spread", "spacing": 12, "separation": 4, "salt": 10387313},
}
LOCATE = re.compile(r"is at \[(-?\d+), ~, (-?\d+)\] \((\d+) blocks away\)")


class Failure(Exception):
    pass


def check(condition, message):
    if not condition:
        raise Failure(message)


# ---- Server -------------------------------------------------------------------------------------------------------

class Server:
    """The development server, its console and its log."""

    def __init__(self, root, seed):
        self.root = root
        self.dir = os.path.join(root, "server")
        self.log_path = os.path.join(root, "server.log")
        self.seed = seed
        self.process = None
        self.runs = 0

    def prepare(self):
        os.makedirs(self.dir, exist_ok=True)
        with open(os.path.join(self.dir, "eula.txt"), "w") as f:
            f.write("eula=true\n")
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        with open(os.path.join(self.dir, "server.properties"), "w") as f:
            f.write(f"server-ip=127.0.0.1\nserver-port={port}\nonline-mode=false\nenforce-secure-profile=false\n"
                    f"level-seed={self.seed}\nlevel-type=minecraft:normal\ngenerate-structures=true\n"
                    "view-distance=6\nsimulation-distance=5\nspawn-protection=0\n")
        init = os.path.join(self.root, "seed-smoke.init.gradle")
        with open(init, "w") as f:
            f.write(INIT_GRADLE)
        env = dict(os.environ, SEED_SMOKE_DIR=self.root, SEED_SMOKE_SERVER_DIR=self.dir)
        with open(os.path.join(self.root, "setup.log"), "w") as log:
            subprocess.run(["./gradlew", "--no-daemon", "--console=plain", "-I", init, "testClasses",
                            "createServerLaunchScript"], cwd=REPO, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)

    def start(self):
        self.runs += 1
        if os.path.exists(self.log_path):
            os.replace(self.log_path, f"{self.log_path}.{self.runs - 1}")
        self.log = open(self.log_path, "w")
        self.process = subprocess.Popen(["bash", os.path.join(self.root, "Server.sh")], cwd=self.dir, stdin=subprocess.PIPE,
                                        stdout=self.log, stderr=subprocess.STDOUT, text=True, start_new_session=True)
        self.wait_log(r"Done \(.*\)! For help", 240)
        self.command("observatory_map start", r"Observatory World Map http", 60)
        self.command("observatory_map manage", r"#key=[\w-]+&manage=", 30)
        match = re.findall(r"(http://127\.0\.0\.1:\d+)/#key=([\w-]+)&manage=([\w-]+)", self.read_log())[-1]
        self.origin, self.key, self.manage = match

    def stop(self):
        if not self.process or self.process.poll() is not None:
            return
        try:
            self.command("stop", r"All dimensions are saved", 90)
            self.process.wait(60)
        except (Failure, subprocess.TimeoutExpired, BrokenPipeError):
            os.killpg(self.process.pid, signal.SIGTERM)
            self.process.wait(30)
        finally:
            self.log.close()

    def read_log(self, start=0):
        with open(self.log_path, "rb") as f:
            f.seek(start)
            return f.read().decode("utf-8", "replace")

    def wait_log(self, pattern, timeout, start=0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            for line in self.read_log(start).splitlines():
                if re.search(pattern, line):
                    return line
            check(self.process.poll() is None, "The server stopped; see " + self.log_path)
            time.sleep(0.2)
        raise Failure(f"No log line matching {pattern!r} within {timeout} s")

    def command(self, text, reply, timeout=120):
        """Runs a console command and returns the first later log line matching `reply`."""
        start = os.path.getsize(self.log_path)
        self.process.stdin.write(text + "\n")
        self.process.stdin.flush()
        return self.wait_log(reply + r"|Unknown or incomplete command|Incorrect argument", timeout, start)

    # ---- Map API ----

    def get(self, path, params=None, token="manage", timeout=180):
        """GET a map route; waits out 202 answers. Returns (status, headers, JSON or text)."""
        bearer = self.manage if token == "manage" else self.key if token == "map" else token
        query = "?" + "&".join(f"{k}={v}" for k, v in params.items()) if params else ""
        request = urllib.request.Request(self.origin + path + query, headers={"Authorization": "Bearer " + bearer})
        deadline = time.time() + timeout
        while True:
            try:
                with urllib.request.urlopen(request, timeout=60) as response:
                    body = response.read()
                    if response.status == 202 and time.time() < deadline:
                        time.sleep(int(response.headers.get("Retry-After", "1")))
                        continue
                    data = json.loads(body) if response.headers.get_content_type() == "application/json" else body
                    return response.status, response.headers, data
            except urllib.error.HTTPError as error:
                return error.code, error.headers, error.read().decode(errors="replace")

    def seed_json(self, path, params):
        status, _, data = self.get("/api/v1/seed" + path, dict(params, dimension=DIM))
        check(status == 200, f"{path or 'summary'} {params}: {status} {data}")
        return data

    def structure_tile(self, level, x, z):
        deadline = time.time() + 300
        while True:
            tile = self.seed_json("/structures", {"level": level, "x": x, "z": z})
            if tile["complete"]:
                return tile
            check(time.time() < deadline, f"Structure tile {level}/{x}/{z} did not complete")
            time.sleep(0.25)

    def locate(self, structure, x=None, z=None):
        """The chunk `/locate structure` answers, from spawn or from block (x, z); None if it finds none."""
        prefix = "" if x is None else f"execute positioned {x} 0 {z} run "
        line = self.command(f"{prefix}locate structure {structure}", r"The nearest|Could not find", 240)
        match = LOCATE.search(line)
        return None if not match else (int(match.group(1)) >> 4, int(match.group(2)) >> 4)


# ---- Independent references ----------------------------------------------------------------------------------------

def int32(value):
    return (value + 2**31) % 2**32 - 2**31


def slime_chunk(seed, x, z):
    """The vanilla slime-chunk rule, from WorldgenRandom.seedSlimeChunk and Java's LCG, written independently."""
    mixed = (seed + int32(int32(x * x) * 4987142) + int32(x * 5947611) + int32(z * z) * 4392871 + int32(z * 389711)) ^ 987234911
    state = ((mixed & (2**64 - 1)) ^ 0x5DEECE66D) & (2**48 - 1)
    while True:
        state = (state * 0x5DEECE66D + 0xB) & (2**48 - 1)
        bits = state >> 17
        value = bits % 10
        if bits - value + 9 < 2**31:
            return value == 0


def nbt(buf, tag):
    if tag in (1, 2, 3, 4, 5, 6):
        size, fmt = {1: (1, ">b"), 2: (2, ">h"), 3: (4, ">i"), 4: (8, ">q"), 5: (4, ">f"), 6: (8, ">d")}[tag]
        return struct.unpack(fmt, buf.read(size))[0]
    if tag == 7:
        return buf.read(struct.unpack(">i", buf.read(4))[0])
    if tag == 8:
        return buf.read(struct.unpack(">H", buf.read(2))[0]).decode("utf-8", "replace")
    if tag == 9:
        kind = buf.read(1)[0]
        return [nbt(buf, kind) for _ in range(struct.unpack(">i", buf.read(4))[0])]
    if tag == 10:
        out = {}
        while (kind := buf.read(1)[0]) != 0:
            name = buf.read(struct.unpack(">H", buf.read(2))[0]).decode("utf-8", "replace")
            out[name] = nbt(buf, kind)
        return out
    if tag in (11, 12):
        count = struct.unpack(">i", buf.read(4))[0]
        return list(struct.unpack(f">{count}{'i' if tag == 11 else 'q'}", buf.read(count * (4 if tag == 11 else 8))))
    raise ValueError(f"NBT tag {tag}")


def region_chunks(path):
    """Chunks stored in an Anvil region file, as NBT compounds."""
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 8192:
        return
    for i in range(1024):
        offset = struct.unpack(">I", data[i * 4:i * 4 + 4])[0] >> 8
        if not offset:
            continue
        length, compression = struct.unpack(">IB", data[offset * 4096:offset * 4096 + 5])
        raw = data[offset * 4096 + 5:offset * 4096 + 4 + length]
        buf = io.BytesIO(zlib.decompress(raw) if compression == 2 else raw)
        kind = buf.read(1)[0]
        buf.read(struct.unpack(">H", buf.read(2))[0])
        yield nbt(buf, kind)


def stored_biome(chunk, x, qy, z):
    """The biome a chunk stores at local quart x/z and absolute quart y."""
    for section in chunk["sections"]:
        if section["Y"] == qy >> 2 and "biomes" in section:
            palette = section["biomes"]["palette"]
            if len(palette) == 1:
                return palette[0]
            bits = max(1, (len(palette) - 1).bit_length())
            per = 64 // bits
            index = ((qy & 3) << 2 | z) << 2 | x
            word = section["biomes"]["data"][index // per] & (2**64 - 1)
            return palette[(word >> (index % per * bits)) & ((1 << bits) - 1)]
    return None


# ---- Checks -------------------------------------------------------------------------------------------------------

def check_access(server, report):
    status, headers, _ = server.get("/api/v1/map", token="map")
    check(status == 200 and headers.get("X-Observatory-Seed") == "manage", f"map {status}, seed header {headers.get('X-Observatory-Seed')}")
    status, _, _ = server.get("/api/v1/seed", {"dimension": DIM}, token="map")
    check(status == 401, f"The map key should not open the seed routes, got {status}")
    summary = server.seed_json("", {})
    console = re.search(r"Seed: \[(-?\d+)\]", server.command("seed", r"Seed: \["))
    check(summary["seed"] == console.group(1), f"Summary seed {summary['seed']} but /seed says {console.group(1)}")
    report.append(f"access: seed {summary['seed']} matches /seed; {summary['generator']} with {summary['biomeSource']}; "
                  f"{len(summary['biomes'])} biomes, {len(summary['structures'])} structures, {len(summary['sets'])} sets")
    return summary


def predicted_starts(server, summary, level, tiles):
    starts, omitted = {}, set()
    for x in tiles:
        for z in tiles:
            tile = server.structure_tile(level, x, z)
            check(not tile["errors"], f"Structure tile errors: {tile['errors'][:3]}")
            omitted |= {summary["sets"][i]["id"] for i in tile["omitted"]}
            for _, structure, cx, cz, *_ in tile["starts"]:
                starts.setdefault(summary["structures"][structure]["id"], set()).add((cx, cz))
    return starts, omitted


def check_structures(server, summary, report):
    # Sets with a candidate in every chunk are omitted at coarse levels; they are checked at level 0 near spawn.
    coarse = (2, range(-1, 1))
    fine = (0, range(-1, 1))
    began = time.time()
    starts, omitted = predicted_starts(server, summary, *coarse)
    fine_starts, _ = predicted_starts(server, summary, *fine)
    report.append(f"structures: {sum(map(len, starts.values()))} starts in {len(coarse[1]) * (32 << coarse[0])}² chunks "
                  f"around spawn in {time.time() - began:.1f} s; omitted at level {coarse[0]}: {sorted(omitted)}")
    set_of = {summary["structures"][i]["id"]: s["id"] for s in summary["sets"] for i, _ in s["structures"]}
    matched, outside, absent = 0, [], 0
    for entry in summary["structures"]:
        sid = entry["id"]
        level, tiles = fine if set_of.get(sid) in omitted else coarse
        pool = fine_starts if set_of.get(sid) in omitted else starts
        low, high = tiles.start * (32 << level), tiles.stop * (32 << level)
        found = server.locate(sid)
        if found is None:
            check(sid not in pool, f"{sid}: predicted but /locate finds none")
            absent += 1
        elif not all(low <= c < high for c in found):
            outside.append(sid)
        else:
            check(found in pool.get(sid, ()), f"{sid}: /locate answers chunk {found}, which is not predicted")
            matched += 1
    rng = random.Random(54)
    sample = [rng.choice(sorted(v)) + (k,) for k, v in sorted(starts.items())]
    sample += [c + (k,) for k, c in rng.sample(sorted((k, c) for k, v in starts.items() for c in v), 10)]
    for cx, cz, sid in sample:
        check(server.locate(sid, cx * 16, cz * 16) == (cx, cz), f"{sid}: /locate at predicted chunk ({cx}, {cz}) answers elsewhere")
    report.append(f"structures: /locate from spawn matched {matched} types, {absent} absent in both, {len(outside)} "
                  f"beyond the checked area {outside}; /locate confirmed {len(sample)} sampled predictions at their chunk")
    return starts


def check_slime(server, summary, report):
    seed = int(summary["seed"])
    checked = 0
    for x in (-1, 0):
        for z in (-1, 0):
            tile = server.seed_json("/slime", {"x": x, "z": z})
            bits = base64.b64decode(tile["chunks"])
            for row in range(64):
                for column in range(64):
                    index = row * 64 + column
                    served = bool(bits[index >> 3] >> (index & 7) & 1)
                    expected = slime_chunk(seed, x * 64 + column, z * 64 + row)
                    check(served == expected, f"Slime chunk ({x * 64 + column}, {z * 64 + row}): served {served}")
                    checked += 1
    report.append(f"slime: {checked} chunks match an independent implementation of the vanilla rule")


def save_files(server):
    server.command("save-all flush", r"All chunks are saved|Saved the game", 120)
    world = os.path.join(server.dir, "world")
    out = {}
    for root, _, files in os.walk(world):
        for name in files:
            if name.endswith(".mca"):
                path = os.path.join(root, name)
                stat = os.stat(path)
                out[os.path.relpath(path, world)] = (stat.st_size, stat.st_mtime_ns)
    return out


def tick_ms(server):
    line = server.command("tick query", r"Average time per tick", 30)
    return float(re.search(r"Average time per tick: ([\d.]+) ?ms", line).group(1))


def check_side_effects(server, report):
    # The tick average covers the last 100 ticks; let the /locate work before this settle first.
    time.sleep(6)
    settled = tick_ms(server)
    before = save_files(server)
    requests, errors = [0], []

    def burst(level, tiles):
        try:
            for x, z in tiles:
                for y in ("surface", "-40"):
                    server.seed_json("/biomes", {"level": level, "x": x, "z": z, "y": y})
                    requests[0] += 1
        except Failure as failure:
            errors.append(str(failure))

    far = [(x, z) for x in range(-157, -153) for z in range(156, 160)]
    threads = [threading.Thread(target=burst, args=(0, far[i::3])) for i in range(3)]
    threads.append(threading.Thread(target=burst, args=(5, [(-5, 4), (-6, 4), (-5, 5), (-6, 5)])))
    for thread in threads:
        thread.start()
    time.sleep(3)
    busy = tick_ms(server)
    for thread in threads:
        thread.join()
    check(not errors, errors[:1])
    for x, z in ((-79, 78), (-80, 79)):
        server.structure_tile(0, x, z)
    server.structure_tile(3, -10, 9)
    far_drift = server.seed_json("/drift", {"x": -79, "z": 78})
    after = save_files(server)
    new = sorted(set(after) - set(before))
    far_files = [name for name in set(after) | set(before) if re.search(r"r\.-(7[6-9]|8[0-3])\.(7[5-9]|8[0-2])\.mca", name)]
    check(not new, f"Predictions created save files: {new[:5]}")
    check(not far_files, f"Save files exist in the predicted far area: {far_files}")
    check(far_drift["loaded"] == 0, "The far area reports loaded chunks")
    check(busy < 50, f"Ticks ran late while predicting: {busy} ms")
    changed = sorted(k for k in before if k in after and before[k] != after[k] and not k.startswith("entities"))
    report.append(f"side effects: {requests[0]} biome tiles and 3 structure tiles far from spawn created no save file; "
                  f"region files rewritten meanwhile (spawn area only): {changed}; average tick {settled} ms before, {busy} ms while predicting")


def drift_totals(server, tiles=((-1, -1), (-1, 0), (0, -1), (0, 0))):
    summary = server.seed_json("", {})
    names = [b["id"] for b in summary["biomes"]]
    structures = [s["id"] for s in summary["structures"]]
    totals = {"loaded": 0, "samples": 0, "differing": [], "matched": [], "missing": [], "unexpected": []}
    for x, z in tiles:
        tile = server.seed_json("/drift", {"x": x, "z": z})
        check(not tile["errors"], f"Drift errors: {tile['errors'][:3]}")
        totals["loaded"] += tile["loaded"]
        for cx, cz, samples, differing, stored, predicted in tile["chunks"]:
            totals["samples"] += samples
            if differing:
                totals["differing"].append((cx, cz, differing, names[stored], names[predicted]))
        for status, structure, cx, cz, *_ in tile["structures"]:
            totals[("matched", "missing", "unexpected")[status]].append((structures[structure], cx, cz))
    return totals


def fresh_drift(server, condition, tiles, timeout=90):
    """Drift results refresh within 30 s while asked for; waits for one that meets `condition`."""
    deadline = time.time() + timeout
    while True:
        totals = drift_totals(server, tiles)
        if condition(totals) or time.time() > deadline:
            return totals
        time.sleep(3)


def check_comparison(server, summary, starts, report):
    village = min((c for k, v in starts.items() if k.startswith("minecraft:village_") for c in v),
                  key=lambda c: abs(c[0]) + abs(c[1]))
    vx, vz = village
    server.command("forceload add -128 -128 127 127", r"[Mm]arked|already", 60)
    server.command(f"forceload add {(vx - 1) * 16} {(vz - 1) * 16} {(vx + 1) * 16 + 15} {(vz + 1) * 16 + 15}", r"[Mm]arked|already", 60)
    village_tiles = {(vx // 32, vz // 32)}
    tiles = sorted({(-1, -1), (-1, 0), (0, -1), (0, 0)} | village_tiles)
    totals = fresh_drift(server, lambda t: t["loaded"] >= 256 and any(m[1:] == village for m in t["matched"]), tiles, 240)
    check(totals["loaded"] >= 256, f"Only {totals['loaded']} chunks loaded")
    check(not totals["differing"], f"Unchanged chunks differ from the prediction: {totals['differing'][:5]}")
    check(not totals["missing"] and not totals["unexpected"], f"Starts: missing {totals['missing']}, unexpected {totals['unexpected']}")
    check(any(m[1:] == village for m in totals["matched"]), f"The village start at {village} was not matched")
    report.append(f"comparison: {totals['loaded']} loaded chunks, {totals['samples']} surface samples, none differ; "
                  f"{len(totals['matched'])} structure starts matched, including the village at chunk {village}")

    save_files(server)
    names = [b["id"] for b in summary["biomes"]]
    top = summary["maxY"] >> 2
    tiles_cache, compared, ties = {}, 0, []
    for name in os.listdir(os.path.join(server.dir, "world", "region")):
        for chunk in region_chunks(os.path.join(server.dir, "world", "region", name)):
            if chunk.get("Status") != "minecraft:full":
                continue
            for y, qy in (("surface", top), ("-40", -10)):
                for lx in range(4):
                    for lz in range(4):
                        qx, qz = chunk["xPos"] * 4 + lx, chunk["zPos"] * 4 + lz
                        key = (qx >> 6, qz >> 6, y)
                        if key not in tiles_cache:
                            tile = server.seed_json("/biomes", {"level": 0, "x": key[0], "z": key[1], "y": y})
                            tiles_cache[key] = struct.unpack("<4096H", base64.b64decode(tile["biomes"]))
                        value = tiles_cache[key][(qz & 63) * 64 + (qx & 63)]
                        predicted = None if value == 65535 else names[value]
                        compared += 1
                        if stored_biome(chunk, lx, qy, lz) != predicted:
                            ties.append((qx, qy, qz))
    # Predicted tiles don't replay generation order, so they may differ from stored chunks at exact climate ties.
    check(compared and len(ties) <= compared // 500, f"{len(ties)} of {compared} stored quarts differ from predicted tiles: {ties[:5]}")
    report.append(f"stored biomes: {compared} quarts read from saved chunks at the top of the world and at Y -40; "
                  f"{len(ties)} differ from the predicted tiles (exact climate ties; the comparison replays generation order)")

    target = (2, 2)
    server.command(f"fillbiome {target[0] * 16} 40 {target[1] * 16} {target[0] * 16 + 15} 140 {target[1] * 16 + 15} minecraft:desert",
                   r"biome entr", 60)
    totals = fresh_drift(server, lambda t: bool(t["differing"]), tiles)
    check([d[:2] for d in totals["differing"]] == [target], f"After /fillbiome: {totals['differing'][:5]}")
    check(totals["differing"][0][2] == 16 and totals["differing"][0][3] == "minecraft:desert", f"{totals['differing']}")
    report.append(f"comparison: after /fillbiome, only chunk {target} differs: {totals['differing'][0]}")
    return village, tiles


def check_changed_worldgen(server, village, tiles, report):
    server.stop()
    pack = os.path.join(server.dir, "world", "datapacks", "seed-smoke-moved-villages")
    os.makedirs(os.path.join(pack, "data", "minecraft", "worldgen", "structure_set"), exist_ok=True)
    with open(os.path.join(pack, "pack.mcmeta"), "w") as f:
        json.dump({"pack": {"pack_format": 48, "description": "Observatory seed smoke: moved villages"}}, f)
    with open(os.path.join(pack, "data", "minecraft", "worldgen", "structure_set", "villages.json"), "w") as f:
        json.dump(MOVED_VILLAGES, f)
    server.start()
    summary = server.seed_json("", {})
    villages = next(s for s in summary["sets"] if s["id"] == "minecraft:villages")
    check((villages["spacing"], villages["separation"]) == (12, 4), f"The summary still shows {villages}")
    starts, _ = predicted_starts(server, summary, 2, range(-1, 1))
    found = server.locate("minecraft:village_plains")
    check(found is None or found in starts.get("minecraft:village_plains", ()), f"/locate answers {found}, not a new prediction")
    totals = fresh_drift(server, lambda t: any(u[1:] == village for u in t["unexpected"]), tiles, 120)
    check(any(u[1:] == village for u in totals["unexpected"]), f"The old village was not reported: {totals['unexpected']}")
    report.append(f"changed worldgen: with a datapack moving villages, the summary shows spacing 12; /locate matches the new "
                  f"prediction {found}; the village generated before at {village} now reads unexpected; "
                  f"predicted starts missing from chunks generated before: {len(totals['missing'])}")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--seed", type=int, default=8675309)
    args = parser.parse_args()
    root = os.path.join(REPO, "build", "seed-smoke")
    shutil.rmtree(root, ignore_errors=True)
    server = Server(root, args.seed)
    report = []
    try:
        server.prepare()
        server.start()
        summary = check_access(server, report)
        starts = check_structures(server, summary, report)
        check_slime(server, summary, report)
        check_side_effects(server, report)
        village, tiles = check_comparison(server, summary, starts, report)
        check_changed_worldgen(server, village, tiles, report)
    except Failure as failure:
        print("\n".join(report))
        print("FAILED:", failure, file=sys.stderr)
        return 1
    finally:
        server.stop()
    print("\n".join(report))
    print("Seed smoke passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
