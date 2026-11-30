#!/usr/bin/env bash
# Generate the fixed test world once and write testenv/world.manifest. Never called by run-tests.sh.
#
# This runs the plain Minecraft dedicated server (no mods, no GPU, no X) and types commands on its console:
# /forceload makes the game generate the terrain, the functions in testenv/world-datapack/ set the game rules and build
# the test scenes. See testenv/DESIGN.md, "Fixed test world".
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(dirname "$SCRIPT_DIR")"

# Bump when anything that ends up in the save changes (the areas below, world-datapack/, server.properties).
WORLD_VERSION=1
SEED="sodium-testenv"

WORLD_ROOT="${TESTENV_WORLD_ROOT:-$HOME/sodium-testenv-worlds}"
MANIFEST="$SCRIPT_DIR/world.manifest"
RUN_DIR="$SCRIPT_DIR/.work/make-world"

die() {
    echo "Error: $*" >&2
    exit 2
}

FORCE=0
while (( $# )); do
    case "$1" in
        --force) FORCE=1 ;;
        -h|--help)
            echo "Usage: $(basename "$0") [--force]"
            echo "Generates the test world for the Minecraft version in BuildConfig.kt, stores it in"
            echo "\$TESTENV_WORLD_ROOT/<mcVersion>-v<N>/ (default $WORLD_ROOT) and writes testenv/world.manifest."
            echo "  --force   Replace an existing master world of the same version"
            exit 0 ;;
        *) die "Unknown argument '$1'." ;;
    esac
    shift
done

MC_VERSION="$(sed -n 's/.*val MINECRAFT_VERSION: String = "\([^"]*\)".*/\1/p' "$REPO_DIR/buildSrc/src/main/kotlin/BuildConfig.kt")"
[[ -n "$MC_VERSION" ]] || die "Cannot read MINECRAFT_VERSION from BuildConfig.kt."
# The official server jar, as downloaded by Loom for the build.
SERVER_JAR="${TESTENV_SERVER_JAR:-$HOME/.gradle/caches/fabric-loom/$MC_VERSION/minecraft-server.jar}"
[[ -f "$SERVER_JAR" ]] || die "No server jar at $SERVER_JAR. Build the project once (./gradlew :fabric:classes)."
WORLD_NAME="$MC_VERSION-v$WORLD_VERSION"
TARGET="$WORLD_ROOT/$WORLD_NAME"
[[ ! -e "$TARGET" || "$FORCE" == 1 ]] || die "$TARGET already exists. Use --force to replace it."

echo "Generating the test world $WORLD_NAME with $SERVER_JAR"
rm -rf "$RUN_DIR"
mkdir -p "$RUN_DIR/world/datapacks"
cp -r "$SCRIPT_DIR/world-datapack" "$RUN_DIR/world/datapacks/testenv"
echo "eula=true" > "$RUN_DIR/eula.txt"
cat > "$RUN_DIR/server.properties" <<EOF
level-name=world
level-seed=$SEED
level-type=minecraft\:normal
generate-structures=true
gamemode=creative
difficulty=peaceful
online-mode=false
server-ip=127.0.0.1
server-port=25599
enable-status=false
max-tick-time=-1
pause-when-empty-seconds=-1
spawn-protection=0
sync-chunk-writes=false
EOF

python3 -I - "$RUN_DIR" "$SERVER_JAR" <<'EOF'
import json, os, queue, re, subprocess, sys, threading, time

run_dir, server_jar = sys.argv[1:]

# Chunks generated around every point: render distance 32 plus 2 chunks of margin.
RADIUS = 34
OVERWORLD, NETHER = "minecraft:overworld", "minecraft:the_nether"
# name, dimension, block x, block z, what it is. Camera positions of the tests are in WorldLayout.java; keep in sync.
PLACES = [
    ("plains", OVERWORLD, -47, -143, "spawn; scenes overworld_plains and the built scenes, start of the fly path"),
    ("mountains", OVERWORLD, -1191, -999, "scene overworld_mountains, benchmarks static and rotate"),
    ("nether", NETHER, 64, 32, "scene nether"),
    ("jungle", OVERWORLD, 1328, 304, "reserved: dense jungle view"),
    ("dark_forest", OVERWORLD, 16, -1168, "reserved: dense forest view"),
    ("ocean", OVERWORLD, -1600, 700, "reserved: deep ocean view"),
    ("biome_border", OVERWORLD, 1824, 768, "reserved: badlands / savanna border"),
]
# The fly benchmark and endurance go due east (+X) from 'plains' for this many blocks.
FLY_LENGTH = 3000
# The built scenes (world-datapack/.../build.mcfunction) are inside these blocks; force-loaded while fluids settle.
BUILD_AREA = (-176, -240, -16, -192)
TILE = 16  # chunks; /forceload accepts at most 256 chunks per command
PARALLEL = 6

points = [(dim, x, z) for _, dim, x, z, _ in PLACES]
points += [(OVERWORLD, -47 + dx, -143) for dx in range(0, FLY_LENGTH + 1, 16)]
tiles = sorted({(dim, cx // TILE, cz // TILE)
                for dim, x, z in points
                for cx in range((x >> 4) - RADIUS, (x >> 4) + RADIUS + 1)
                for cz in range((z >> 4) - RADIUS, (z >> 4) + RADIUS + 1)})

# One function per tile that says "TILE <n> OK" only when every chunk of the tile is fully loaded (so generated).
tile_dir = os.path.join(run_dir, "world/datapacks/testenv/data/testenv/function/tiles")
os.makedirs(tile_dir)
for n, (dim, tx, tz) in enumerate(tiles):
    with open(os.path.join(tile_dir, f"t{n}.mcfunction"), "w") as f:
        for cx in range(tx * TILE, (tx + 1) * TILE):
            for cz in range(tz * TILE, (tz + 1) * TILE):
                f.write(f"execute unless loaded {cx * 16} 0 {cz * 16} run return fail\n")
        f.write(f"say TILE {n} OK\n")

server = subprocess.Popen(["java", "-Xmx8G", "-jar", server_jar, "nogui"], cwd=run_dir, text=True,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
output = queue.Queue()

def read_output():
    with open(os.path.join(run_dir, "server.log"), "w") as log:
        for line in server.stdout:
            log.write(line)
            log.flush()
            output.put(line.rstrip("\n"))
    output.put(None)

threading.Thread(target=read_output, daemon=True).start()

def fail(message):
    print(f"Error: {message} (server output: {run_dir}/server.log)", file=sys.stderr)
    server.kill()
    sys.exit(2)

def send(command):
    server.stdin.write(command + "\n")
    server.stdin.flush()

def lines(timeout):
    """Server output lines until the timeout; stops the script if the server ends or reports a broken command."""
    end = time.monotonic() + timeout
    while True:
        try:
            line = output.get(timeout=max(0.0, end - time.monotonic()))
        except queue.Empty:
            return
        if line is None:
            fail("the server stopped unexpectedly")
        if re.search(r"Unknown or incomplete command|Unknown function|Incorrect argument|Failed to load function"
                     r"|Couldn't load|That position is not loaded", line):
            fail(f"the server rejected a command: {line}")
        yield line

def wait_for(text, timeout, what):
    for line in lines(timeout):
        if text in line:
            return
    fail(f"timed out waiting for {what}")

def area(dim, tx, tz):
    return (f"execute in {dim} run forceload", f"{tx * TILE * 16} {tz * TILE * 16} "
            f"{(tx + 1) * TILE * 16 - 1} {(tz + 1) * TILE * 16 - 1}")

start = time.monotonic()
wait_for("Done (", 300, "the server to start")
send("function testenv:setup")

# Terrain: keep PARALLEL tiles force-loaded, ask each one whether it is complete, and replace the complete ones.
waiting = list(enumerate(tiles))
active, done, last_progress = {}, 0, time.monotonic()
while waiting or active:
    while waiting and len(active) < PARALLEL:
        n, tile = waiting.pop(0)
        active[n] = tile
        command, box = area(*tile)
        send(f"{command} add {box}")
    for n, (dim, _, _) in active.items():
        send(f"execute in {dim} run function testenv:tiles/t{n}")
    for line in lines(0.5):
        match = re.search(r"TILE (\d+) OK", line)
        if match and int(match.group(1)) in active:
            command, box = area(*active.pop(int(match.group(1))))
            send(f"{command} remove {box}")
            done += 1
            last_progress = time.monotonic()
            if done % 20 == 0 or done == len(tiles):
                print(f"  terrain: {done}/{len(tiles)} tiles ({done * TILE * TILE} chunks), "
                      f"{time.monotonic() - start:.0f} s", flush=True)
    if time.monotonic() - last_progress > 600:
        fail(f"no tile finished for 10 minutes (active: {sorted(active)})")

# Built scenes: build them in loaded chunks and let the water and lava flow out (600 game ticks).
x1, z1, x2, z2 = BUILD_AREA
send(f"execute in {OVERWORLD} run forceload add {x1} {z1} {x2} {z2}")
for _ in range(120):
    send(f"execute in {OVERWORLD} if loaded {x1} 0 {z1} if loaded {x2} 0 {z2} run say BUILD AREA LOADED")
    if any("BUILD AREA LOADED" in line for line in lines(1)):
        break
else:
    fail("the build area did not load")
send("function testenv:build")
wait_for("BUILD OK", 60, "the scenes to be built")
time.sleep(40)
send(f"execute in {OVERWORLD} run forceload remove all")
send("save-all flush")
wait_for("Saved the game", 600, "the world to be saved")
send("stop")
try:
    server.wait(timeout=300)
except subprocess.TimeoutExpired:
    fail("the server did not stop")
if server.returncode != 0:
    fail(f"the server exited with code {server.returncode}")

with open(os.path.join(run_dir, "done.json"), "w") as f:
    json.dump({"radius": RADIUS, "tiles": len(tiles), "flyLength": FLY_LENGTH,
               "places": [{"name": n, "dimension": d, "x": x, "z": z, "what": w} for n, d, x, z, w in PLACES]}, f)
print(f"Server finished in {time.monotonic() - start:.0f} s")
EOF

# The master: the save without mobs (entities are stored in their own region files), the per-tile helper functions,
# and the files that belong to the server session.
STAGING="$WORLD_ROOT/.$WORLD_NAME.tmp"
mkdir -p "$WORLD_ROOT"
if [[ -e "$STAGING" ]]; then chmod -R u+w "$STAGING"; rm -rf "$STAGING"; fi
cp -a "$RUN_DIR/world" "$STAGING"
find "$STAGING" -type d \( -name entities -o -name tiles -o -name players -o -name playerdata -o -name stats \
    -o -name advancements \) -prune -exec rm -rf {} +
rm -f "$STAGING/session.lock" "$STAGING/level.dat_old"

python3 -I - "$RUN_DIR/done.json" "$STAGING" "$MANIFEST" "$WORLD_NAME" "$MC_VERSION" "$WORLD_VERSION" "$SEED" <<'EOF'
import datetime, hashlib, json, os, sys
done_path, world, manifest, name, mc, version, seed = sys.argv[1:]
with open(done_path) as f:
    done = json.load(f)
files = sorted(os.path.relpath(os.path.join(d, f), world) for d, _, fs in os.walk(world) for f in fs)
size = sum(os.path.getsize(os.path.join(world, p)) for p in files)
lines = [
    "# Fixed test world of testenv (see testenv/DESIGN.md, \"Fixed test world\").",
    "# Written by testenv/make-world.sh; run-tests.sh checks the master world against it before every run.",
    f"world: {name}",
    f"minecraftVersion: {mc}",
    f"worldVersion: {version}",
    f"seed: {seed}",
    f"generated: {datetime.datetime.now().astimezone().isoformat(timespec='seconds')}",
    f"pregenRadiusChunks: {done['radius']}",
    f"pregenTiles: {done['tiles']} (16x16 chunks each)",
    f"flyLengthBlocks: {done['flyLength']}",
    f"sizeBytes: {size}",
]
for p in done["places"]:
    lines.append(f"place: {p['name']} {p['dimension']} {p['x']} {p['z']}  # {p['what']}")
lines.append("# sha256  path (every file of the master world)")
for p in files:
    h = hashlib.sha256()
    with open(os.path.join(world, p), "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    lines.append(f"{h.hexdigest()}  {p}")
with open(manifest + ".tmp", "w") as f:
    f.write("\n".join(lines) + "\n")
os.replace(manifest + ".tmp", manifest)
print(f"{len(files)} files, {size / 1e6:.0f} MB")
EOF

# Read-only, so that nothing (a game opening it by mistake) can change it.
if [[ -e "$TARGET" ]]; then
    chmod -R u+w "$TARGET"
    rm -rf "$TARGET"
fi
mv "$STAGING" "$TARGET"
chmod -R a-w "$TARGET"
echo "Master world: $TARGET"
echo "Manifest: $MANIFEST (commit it)"
