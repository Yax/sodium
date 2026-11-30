#!/usr/bin/env bash
# Build Sodium, run the client game tests on the bare X server (testenv/x.sh) and write a report.
# How to use it: testenv/README.md. What is measured and how it is judged: testenv/DESIGN.md.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT_PATH="$SCRIPT_DIR/$(basename "${BASH_SOURCE[0]}")"
REPO_DIR="$(dirname "$SCRIPT_DIR")"

# Hidden test mode: TESTENV_FAKE_LAUNCH=1 replaces X, Gradle and the game with a stub that writes fake output, so the
# control flow can be tested without the GPU. See fake_game() for the knobs.
FAKE="${TESTENV_FAKE_LAUNCH:-0}"

RESULTS_ROOT="${TESTENV_RESULTS_ROOT:-$SCRIPT_DIR/results}"
WORK_DIR="${TESTENV_WORK_DIR:-$SCRIPT_DIR/.work}"
BASELINE_DIR="$WORK_DIR/baseline"
SNAPSHOT_DIR="$WORK_DIR/current"
DRAW_BACKEND_FILE="common/src/main/java/net/caffeinemc/mods/sodium/client/gpu/device/backend/DrawBackend.java"
LOCK_FILE="${XDG_RUNTIME_DIR:-/tmp}/sodium-testenv.lock"
# The fixed test world: master copies live outside the worktrees (shared by them, safe from 'git clean'); the committed
# manifest names the master and lists the SHA-256 of every file. See DESIGN.md, "Fixed test world".
MANIFEST="$SCRIPT_DIR/world.manifest"
WORLD_ROOT="${TESTENV_WORLD_ROOT:-$HOME/sodium-testenv-worlds}"
SAVE_NAME="testenv-world"   # TestWorld.SAVE_NAME

# Names accepted by --only. Keep in sync with RegressionTest.SCENES and BenchmarkTest.SCENARIOS (the test mod also
# rejects unknown names). Opt-in scenarios only run when named.
REGRESSION_SCENES=(overworld_plains overworld_mountains water_and_glass block_entities fluids render_distance_change
                   nether jungle ocean biome_border fog_classic water_and_glass_oit fluids_oit)
BENCHMARK_SCENARIOS=(static rotate fly)
BENCHMARK_OPT_IN=(static_rd16 static_rd24 static_rd32 fly_rd24 jungle_rd16 ocean_rd16)
MAX_WINDOW_WIDTH=2560    # the X screen (testenv/x.sh); the window must fit on it
# Not the full 1440: a window that covers the whole screen hangs the GPU (nouveau: INVALID_STATE in the display
# channel, the game blocks in vkAcquireNextImageKHR), probably because the X server page-flips it instead of copying.
MAX_WINDOW_HEIGHT=1400

usage() {
    cat <<EOF
Usage: $(basename "$0") [--quick | --full] [--only NAME[,NAME...]] [--window WxH] [--api vulkan[,opengl]]
                    [--draw-backend auto[,vk_indirect]] [--baseline <git-ref>] [--repeats N]
                    [--benchmark-seconds N] [--present-x11] [--keep-x] [--update-references]

  --quick               Suites regression,benchmark; 20 s benchmarks; 3 repeats (default)
  --full                Suites regression,benchmark,endurance; 60 s benchmarks; 30 min endurance; 5 repeats
  --only LIST           Run only these regression scenes, benchmark scenarios, 'endurance', or whole suites
                        ('regression', 'benchmark'); the suites follow from the names. Repeats default to 1.
                        Scenes: ${REGRESSION_SCENES[*]}
                        Scenarios: ${BENCHMARK_SCENARIOS[*]} ${BENCHMARK_OPT_IN[*]}
  --window WxH          Window (render) size of every benchmark scenario and endurance, at most
                        ${MAX_WINDOW_WIDTH}x${MAX_WINDOW_HEIGHT} (default: each scenario's own, currently 854x480).
                        Regression screenshots always use 854x480.
  --benchmark-seconds N Length of each benchmark scenario (overrides the mode's default)
  --api LIST            Graphics APIs: vulkan, opengl (default: vulkan)
  --draw-backend LIST   Sodium draw paths: auto, vk_multidraw, vk_indirect, opengl (default: auto)
  --baseline REF        Also build REF in $BASELINE_DIR and run it alternately with the working tree
  --repeats N           Number of benchmark runs per variant (overrides the mode's default)
  --present-x11         Show the frames on the X screen. Default: frames are rendered but not handed to the X
                        server (Mesa's headless swapchain), because on nouveau the X server's copy of the window
                        stalls the game in steps of about 5 ms. See DESIGN.md, "Frame pacing".
  --keep-x              Leave the X server running at the end
  --update-references   Accept the current screenshots as the new references

Results go to testenv/results/<time>-<sha>/; summary.md is the report. Exit code: 0 passed, 1 regression or
failure, 2 the harness itself failed.
EOF
}

die() {
    echo "Error: $*" >&2
    exit 2
}

die_usage() {
    echo "Error: $*" >&2
    echo "Run '$(basename "$0") --help' for usage." >&2
    exit 2
}

# ---------------------------------------------------------------------------------------------------------------------
# Fake game (TESTENV_FAKE_LAUNCH=1). Runs in place of './gradlew :fabric:runClientGameTest'.
#   TESTENV_FAKE_HANG / _CRASH / _FAIL   glob matched against "<side>/<api>-<draw>/run-<n>": that launch hangs (a
#                                        detached process that only the runner's cleanup kills), crashes (crash report
#                                        + "Game crashed" in the log, exit 1) or fails at startup (exit 1, no output).
#   TESTENV_FAKE_SLOWDOWN                factor applied to the current tree's frame times (default 1.0)
#   TESTENV_FAKE_SCREENSHOT_CHANGE=1     the current tree draws a white box into every screenshot
#   TESTENV_FAKE_WORLDGEN                glob as above: that launch reports 7 generated chunks in worldgen.json
#   TESTENV_FAKE_WORLDGEN_MISSING        glob as above: that launch writes worldgen.json without worldgenChunks
#   TESTENV_FAKE_OLD_BENCHMARK           glob as above: that launch writes benchmark.json without the per-frame
#                                        breakdown and histogram (results from before they existed)
# ---------------------------------------------------------------------------------------------------------------------
fake_game() {
    local side="$1" api="$2" draw="$3" n="$4" suites="$5" out="$6" run_dir="$7" bench_seconds="$8" only="${9:-}"
    local id="$side/$api-$draw/run-$n"
    mkdir -p "$run_dir/logs"
    echo "> Task :fabric:runClientGameTest (fake: $id, suites $suites)"

    # shellcheck disable=SC2053  # glob match on purpose
    if [[ -n "${TESTENV_FAKE_FAIL:-}" && "$id" == ${TESTENV_FAKE_FAIL} ]]; then
        echo "FAILURE: Build failed with an exception (fake)."
        return 1
    fi
    # shellcheck disable=SC2053
    if [[ -n "${TESTENV_FAKE_HANG:-}" && "$id" == ${TESTENV_FAKE_HANG} ]]; then
        echo "[12:00:00] [Render thread/INFO]: fake game hanging" > "$run_dir/logs/latest.log"
        # Like the real game, the hung process is not a child of what the runner started.
        setsid -w bash -c 'exec -a "$0" sleep 100000' "testenv-fake-game-$TESTENV_FAKE_TAG" &
        wait $!
        return 0
    fi
    # shellcheck disable=SC2053
    if [[ -n "${TESTENV_FAKE_CRASH:-}" && "$id" == ${TESTENV_FAKE_CRASH} ]]; then
        mkdir -p "$run_dir/crash-reports"
        printf '%s\n' '---- Minecraft Crash Report ----' 'Description: fake crash' > "$run_dir/crash-reports/crash-fake-client.txt"
        printf '%s\n' '[12:00:00] [Render thread/INFO]: Loading' '[12:00:01] [Render thread/ERROR]: Game crashed! fake' \
            > "$run_dir/logs/latest.log"
        return 1
    fi

    python3 -I - "$side" "$api" "$draw" "$n" "$suites" "$out" "$run_dir" "$bench_seconds" "$only" <<'EOF'
import fnmatch, json, os, random, sys
from PIL import Image, ImageDraw
side, api, draw, n, suites, out, run_dir, bench_seconds, only = sys.argv[1:]
suites = suites.split(",")
only = [x for x in only.split(",") if x]
selected = lambda suite, name: not only or suite in only or name in only
rng = random.Random(f"{side}-{api}-{draw}-{n}")
os.makedirs(out, exist_ok=True)

def dump(name, data):
    with open(os.path.join(out, name + ".tmp"), "w") as f:
        json.dump(data, f, indent=2)
    os.replace(os.path.join(out, name + ".tmp"), os.path.join(out, name))

resolved = {"auto": "VK_MULTIDRAW" if api == "vulkan" else "OPENGL"}.get(draw, draw.upper())
dump("environment.json", {"graphicsBackend": api, "drawBackend": resolved, "driver": "fake", "device": "fake",
                          "windowWidth": 64, "windowHeight": 36, "renderDistance": 8, "minecraftVersion": "26.4-pre-2",
                          "javaVersion": "25", "suites": suites, "presentMode": "IMMEDIATE",
                          "supportedPresentModes": ["IMMEDIATE", "MAILBOX", "FIFO", "FIFO_RELAXED"]})
if "regression" in suites:
    os.makedirs(os.path.join(out, "screenshots"), exist_ok=True)
    scenes = []
    for i, name in enumerate(["overworld_plains", "water_and_glass", "nether"]):
        if not selected("regression", name):
            continue
        img = Image.new("RGB", (64, 36), (30 * i, 100, 200))
        d = ImageDraw.Draw(img)
        d.rectangle([4, 20, 60, 34], fill=(60, 140, 40))
        if side == "current" and os.environ.get("TESTENV_FAKE_SCREENSHOT_CHANGE") == "1":
            d.rectangle([10, 5, 30, 15], fill=(255, 255, 255))
        img.save(os.path.join(out, "screenshots", name + ".png"))
        scenes.append({"name": name, "screenshot": f"screenshots/{name}.png", "ticksToTerrainReady": 80,
                       "visibleSections": 400, "status": "ok"})
    dump("regression.json", {"scenes": scenes})
if "benchmark" in suites:
    slow = float(os.environ.get("TESTENV_FAKE_SLOWDOWN", "1.0")) if side == "current" else 1.0
    scenarios = []
    for name, base in [("static", 12.0), ("rotate", 15.0), ("fly", 18.0)]:
        if not selected("benchmark", name):
            continue
        med = base * slow * (1 + rng.uniform(-0.01, 0.01))
        p99 = med * 1.6 * (1 + rng.uniform(-0.01, 0.01))
        scenarios.append({"name": name, "durationSeconds": int(bench_seconds), "frames": int(int(bench_seconds) * 1000 / med),
                          "frameTimeMs": {"mean": med * 1.02, "median": med, "p95": med * 1.3, "p99": p99,
                                          "p999": p99 * 1.5, "max": p99 * 2},
                          "fps": {"mean": 1000 / (med * 1.02)}, "chunkBuilds": {"completed": 100},
                          "heapUsedMb": {"start": 800, "end": 820, "max": 900}})
        if not any(fnmatch.fnmatchcase(f"{side}/{api}-{draw}/run-{n}", g)
                   for g in [os.environ.get("TESTENV_FAKE_OLD_BENCHMARK", "")] if g):
            def part(m):
                return {"mean": m * 1.02, "median": m, "p95": m * 1.3, "p99": m * 1.6, "max": m * 2}
            parts = {"acquireMs": 0.05, "submitMs": med * 0.5, "presentMs": 0.2, "tickSyncMs": 0.3}
            for field, m in parts.items():
                scenarios[-1][field] = part(m)
            scenarios[-1]["cpuMs"] = part(med - sum(parts.values()))
            scenarios[-1]["gpuMs"] = dict(part(med * 0.8), samples=scenarios[-1]["frames"] - 3)
            histogram = [0] * 51
            histogram[min(int(med), 50)] = scenarios[-1]["frames"]
            scenarios[-1]["frameTimeHistogramMs"] = histogram
    dump("benchmark.json", {"scenarios": scenarios})
if any(fnmatch.fnmatchcase(f"{side}/{api}-{draw}/run-{n}", g) for g in [os.environ.get("TESTENV_FAKE_WORLDGEN_MISSING", "")] if g):
    dump("worldgen.json", {"steps": {}})
else:
    generated = 7 if any(fnmatch.fnmatchcase(f"{side}/{api}-{draw}/run-{n}", g)
                         for g in [os.environ.get("TESTENV_FAKE_WORLDGEN", "")] if g) else 0
    dump("worldgen.json", {"worldgenChunks": generated, "steps": {"terrain": generated} if generated else {}})
if "endurance" in suites:
    dump("endurance.json", {"minutes": 1, "loops": 2, "frames": 5000,
                            "frameTimeMs": {"median": 16.0, "p99": 26.0, "max": 100.0},
                            "heapUsedMb": {"samples": [[0, 800], [60, 840]]}, "completed": True})
with open(os.path.join(run_dir, "logs", "latest.log"), "w") as f:
    f.write("[12:00:00] [Render thread/INFO]: fake game ran " + ",".join(suites) + "\n")
EOF
    echo "BUILD SUCCESSFUL (fake)"
}

# ---------------------------------------------------------------------------------------------------------------------
# State used by cleanup
# ---------------------------------------------------------------------------------------------------------------------
X_STARTED=0
KEEP_X=0
PRESENT=headless
LAUNCH_PID=""
RESULTS=""
STATUS="starting"
GAME_PATTERN=""

game_pids() {
    pgrep -f "$GAME_PATTERN" || true
}

# The game is a child of the Gradle daemon, not of gradlew, so it survives killing gradlew. Kill it by its command line.
kill_game() {
    [[ -n "$GAME_PATTERN" ]] || return 0
    [[ -n "$(game_pids)" ]] || return 0
    pkill -TERM -f "$GAME_PATTERN" || true
    local i
    for i in $(seq 1 20); do
        [[ -n "$(game_pids)" ]] || return 0
        sleep 0.5
    done
    echo "Game process did not exit after 10 seconds, killing it." >&2
    pkill -KILL -f "$GAME_PATTERN" || true
}

stop_launch() {
    [[ -n "$LAUNCH_PID" ]] || return 0
    if kill -0 "$LAUNCH_PID" 2> /dev/null; then
        kill -TERM "$LAUNCH_PID" 2> /dev/null || true
        local i
        for i in $(seq 1 20); do
            kill -0 "$LAUNCH_PID" 2> /dev/null || break
            sleep 0.5
        done
        kill -KILL "$LAUNCH_PID" 2> /dev/null || true
    fi
    LAUNCH_PID=""
}

stop_x() {
    if (( X_STARTED )) && (( ! KEEP_X )); then
        "$SCRIPT_DIR/x.sh" stop || echo "Warning: could not stop the X server; run 'testenv/x.sh stop'." >&2
    elif (( X_STARTED )); then
        echo "X server left running (--keep-x). Stop it with: testenv/x.sh stop"
    fi
    X_STARTED=0
}

cleanup() {
    local rc=$?
    trap - EXIT INT TERM
    stop_launch
    kill_game
    stop_x
    if [[ -n "$RESULTS" && -f "$RESULTS/run.json" && "$STATUS" != "finished" ]]; then
        [[ "$STATUS" == "running" ]] && STATUS="aborted"
        update_run_json "$STATUS" || true
        echo "Run $STATUS. Partial results: $RESULTS" >&2
    fi
    exit "$rc"
}

on_signal() {
    echo >&2
    echo "Interrupted ($1), cleaning up..." >&2
    STATUS="interrupted"
    exit 130
}

# ---------------------------------------------------------------------------------------------------------------------
# run.json / launch.json
# ---------------------------------------------------------------------------------------------------------------------
write_run_json() {
    RJ_ARGS="$(printf '%s\n' "${ORIG_ARGS[@]+"${ORIG_ARGS[@]}"}")" \
    RJ_MODE="$MODE" RJ_SUITES="$SUITES_FIRST" RJ_BENCH="$BENCH_SECONDS" RJ_ENDURANCE="$ENDURANCE_MINUTES" \
    RJ_REPEATS="$REPEATS" RJ_ONLY="$ONLY" RJ_WINDOW="$WINDOW" RJ_SNAPSHOT="$CURRENT_TREE" RJ_APIS="$(IFS=,; echo "${APIS[*]}")" RJ_DRAWS="$(IFS=,; echo "${DRAWS[*]}")" \
    RJ_VARIANTS="$(IFS=,; echo "${VARIANTS[*]}")" RJ_UPDATE="$UPDATE_REFS" RJ_KEEPX="$KEEP_X" RJ_PRESENT="$PRESENT" RJ_FAKE="$FAKE" \
    RJ_REPO="$REPO_DIR" RJ_SHA="$CURRENT_SHA" RJ_BRANCH="$CURRENT_BRANCH" RJ_DIRTY="$CURRENT_DIRTY" \
    RJ_BREF="$BASELINE_REF" RJ_BSHA="$BASELINE_SHA" RJ_BDIR="$BASELINE_DIR" \
    RJ_BPATCHED="$(printf '%s\n' "${BASELINE_PATCHED[@]+"${BASELINE_PATCHED[@]}"}")" \
    RJ_WORLD="$WORLD_NAME" RJ_MASTER="$MASTER_WORLD" RJ_VERIFY="$WORLD_VERIFY_SECONDS" \
    python3 -I - "$RESULTS/run.json" <<'EOF'
import datetime, json, os, sys
e = os.environ
lst = lambda s: [x for x in s.split(",") if x]
lines = lambda s: [x for x in s.split("\n") if x]
data = {
    "arguments": lines(e["RJ_ARGS"]),
    "mode": e["RJ_MODE"],
    "suites": lst(e["RJ_SUITES"]),
    "benchmarkSeconds": int(e["RJ_BENCH"]),
    "enduranceMinutes": int(e["RJ_ENDURANCE"]) if e["RJ_ENDURANCE"] else None,
    "repeats": int(e["RJ_REPEATS"]),
    "only": lst(e["RJ_ONLY"]),
    "window": e["RJ_WINDOW"] or None,
    "apis": lst(e["RJ_APIS"]),
    "drawBackends": lst(e["RJ_DRAWS"]),
    "variants": lst(e["RJ_VARIANTS"]),
    "updateReferences": e["RJ_UPDATE"] == "1",
    "keepX": e["RJ_KEEPX"] == "1",
    "present": e["RJ_PRESENT"],
    "fake": e["RJ_FAKE"] == "1",
    "current": {"path": e["RJ_REPO"], "sha": e["RJ_SHA"], "branch": e["RJ_BRANCH"], "dirty": e["RJ_DIRTY"] == "1",
                "builtFrom": e["RJ_SNAPSHOT"]},
    "baseline": None if not e["RJ_BREF"] else {
        "ref": e["RJ_BREF"], "sha": e["RJ_BSHA"], "worktree": e["RJ_BDIR"],
        "patchedFromCurrent": lines(e["RJ_BPATCHED"])},
    "world": None if not e["RJ_WORLD"] else {
        "name": e["RJ_WORLD"], "master": e["RJ_MASTER"], "verifySeconds": float(e["RJ_VERIFY"])},
    "startTime": datetime.datetime.now().astimezone().isoformat(timespec="seconds"),
    "endTime": None,
    "status": "running",
}
with open(sys.argv[1] + ".tmp", "w") as f:
    json.dump(data, f, indent=2)
os.replace(sys.argv[1] + ".tmp", sys.argv[1])
EOF
}

update_run_json() {
    python3 -I - "$RESULTS/run.json" "$1" <<'EOF'
import datetime, json, os, sys
path, status = sys.argv[1:]
with open(path) as f:
    data = json.load(f)
data["status"] = status
data["endTime"] = datetime.datetime.now().astimezone().isoformat(timespec="seconds")
with open(path + ".tmp", "w") as f:
    json.dump(data, f, indent=2)
os.replace(path + ".tmp", path)
EOF
}

# ---------------------------------------------------------------------------------------------------------------------
# Building and launching
# ---------------------------------------------------------------------------------------------------------------------
prepare_baseline() {
    echo "Preparing baseline $BASELINE_REF ($BASELINE_SHORT) in $BASELINE_DIR..."
    mkdir -p "$WORK_DIR"
    if git -C "$REPO_DIR" worktree list --porcelain | grep -qxF "worktree $BASELINE_DIR"; then
        # Reuse the worktree so Gradle's build outputs stay; throw away anything copied in by an earlier run.
        git -C "$BASELINE_DIR" reset -q --hard
        git -C "$BASELINE_DIR" clean -q -fd
        git -C "$BASELINE_DIR" checkout -q --detach "$BASELINE_SHA"
    else
        if [[ -e "$BASELINE_DIR" ]]; then
            echo "Removing stale directory $BASELINE_DIR (not a registered worktree)."
            rm -rf "$BASELINE_DIR"
        fi
        git -C "$REPO_DIR" worktree prune
        git -C "$REPO_DIR" worktree add -q --detach "$BASELINE_DIR" "$BASELINE_SHA"
    fi

    # The baseline may predate the test mod: give it the current one.
    if [[ ! -d "$BASELINE_DIR/fabric/src/gametest" ]]; then
        cp -r "$REPO_DIR/fabric/src/gametest" "$BASELINE_DIR/fabric/src/gametest"
        cp "$REPO_DIR/fabric/build.gradle.kts" "$BASELINE_DIR/fabric/build.gradle.kts"
        BASELINE_PATCHED+=("fabric/src/gametest" "fabric/build.gradle.kts")
        echo "  Baseline has no test mod: copied fabric/src/gametest and fabric/build.gradle.kts from the working tree."
    fi

    # A test mod from before the fixed world creates (and generates) its own world: give it the current one.
    if ! grep -q 'TestWorldSaveImpl' "$BASELINE_DIR/fabric/src/gametest/java/net/caffeinemc/mods/sodium/testenv/TestWorld.java" \
            2> /dev/null; then
        rm -rf "$BASELINE_DIR/fabric/src/gametest"
        cp -r "$REPO_DIR/fabric/src/gametest" "$BASELINE_DIR/fabric/src/gametest"
        cp "$REPO_DIR/fabric/build.gradle.kts" "$BASELINE_DIR/fabric/build.gradle.kts"
        BASELINE_PATCHED+=("fabric/src/gametest" "fabric/build.gradle.kts")
        echo "  Baseline's test mod does not use the fixed world: copied fabric/src/gametest and fabric/build.gradle.kts."
    fi

    # A forced draw path needs the sodium.debug.drawBackend switch; without it the baseline would silently use 'auto'.
    local need_switch=0 d
    for d in "${DRAWS[@]}"; do
        if [[ "$d" != auto ]]; then need_switch=1; fi
    done
    if (( need_switch )) && ! grep -q 'sodium.debug.drawBackend' "$BASELINE_DIR/$DRAW_BACKEND_FILE" 2> /dev/null; then
        if grep -q 'sodium.debug.drawBackend' "$REPO_DIR/$DRAW_BACKEND_FILE"; then
            cp "$REPO_DIR/$DRAW_BACKEND_FILE" "$BASELINE_DIR/$DRAW_BACKEND_FILE"
            BASELINE_PATCHED+=("$DRAW_BACKEND_FILE")
            echo "  Baseline has no draw backend switch: copied DrawBackend.java from the working tree."
        else
            echo "  Warning: neither tree supports sodium.debug.drawBackend; forced draw backends will not apply." >&2
        fi
    fi
}

# The working tree is copied into a git worktree at $SNAPSHOT_DIR, and that copy is built and launched. Edits made to the
# working tree while a run is in progress therefore never reach its later launches (Gradle would recompile them).
prepare_snapshot() {
    echo "Copying the working tree to $SNAPSHOT_DIR..."
    mkdir -p "$WORK_DIR"
    if git -C "$REPO_DIR" worktree list --porcelain | grep -qxF "worktree $SNAPSHOT_DIR"; then
        git -C "$SNAPSHOT_DIR" reset -q --hard
        git -C "$SNAPSHOT_DIR" clean -q -fd
        git -C "$SNAPSHOT_DIR" checkout -q --detach "$CURRENT_SHA"
    else
        if [[ -e "$SNAPSHOT_DIR" ]]; then
            echo "Removing stale directory $SNAPSHOT_DIR (not a registered worktree)."
            rm -rf "$SNAPSHOT_DIR"
        fi
        git -C "$REPO_DIR" worktree prune
        git -C "$REPO_DIR" worktree add -q --detach "$SNAPSHOT_DIR" "$CURRENT_SHA"
    fi
    # Uncommitted and untracked (not ignored) files, then files deleted in the working tree.
    git -C "$REPO_DIR" ls-files -z --cached --others --exclude-standard \
        | rsync -a --from0 --files-from=- --ignore-missing-args "$REPO_DIR/" "$SNAPSHOT_DIR/"
    git -C "$REPO_DIR" ls-files -z --deleted | (cd "$SNAPSHOT_DIR" && xargs -0 -r rm -f --)
}

# Checks the master world against testenv/world.manifest (every file's SHA-256, no extra files) and sets MASTER_WORLD.
# Exits 2 if the manifest or the master is missing or differs: tests never run on any other world.
verify_world() {
    local start_ns hashes listed actual bad mc_tree mc_world
    start_ns=$(date +%s%N)
    [[ -f "$MANIFEST" ]] || die "No $MANIFEST: there is no test world for this tree. Generate it with testenv/make-world.sh."
    WORLD_NAME="$(sed -n 's/^world: //p' "$MANIFEST")"
    mc_world="$(sed -n 's/^minecraftVersion: //p' "$MANIFEST")"
    [[ -n "$WORLD_NAME" && -n "$mc_world" ]] || die "$MANIFEST is broken (no 'world:' or 'minecraftVersion:' line)."
    mc_tree="$(sed -n 's/.*val MINECRAFT_VERSION: String = "\([^"]*\)".*/\1/p' \
        "$REPO_DIR/buildSrc/src/main/kotlin/BuildConfig.kt")"
    [[ "$mc_world" == "$mc_tree" ]] \
        || die "The test world is for Minecraft $mc_world, this tree builds $mc_tree. Run testenv/make-world.sh."
    MASTER_WORLD="$WORLD_ROOT/$WORLD_NAME"
    [[ -d "$MASTER_WORLD" ]] || die "The master test world $MASTER_WORLD is missing. Restore it from a backup, or \
generate it with testenv/make-world.sh (a new world needs new reference screenshots unless its files match the manifest)."

    hashes="$(mktemp)"
    grep -E '^[0-9a-f]{64}  ' "$MANIFEST" > "$hashes" || true
    [[ -s "$hashes" ]] || { rm -f "$hashes"; die "$MANIFEST lists no files."; }
    listed="$(cut -c67- "$hashes" | LC_ALL=C sort)"
    actual="$(cd "$MASTER_WORLD" && find . -type f -printf '%P\n' | LC_ALL=C sort)"
    if [[ "$listed" != "$actual" ]]; then
        rm -f "$hashes"
        echo "Files of $MASTER_WORLD that differ from the manifest (< manifest only, > master only):" >&2
        diff <(echo "$listed") <(echo "$actual") | grep '^[<>]' | head -n 20 >&2
        die "The master test world does not match $MANIFEST. Restore it, or regenerate with testenv/make-world.sh."
    fi
    if ! bad="$(cd "$MASTER_WORLD" && sha256sum --quiet --strict -c "$hashes" 2>&1)"; then
        rm -f "$hashes"
        echo "$bad" | head -n 20 >&2
        die "The master test world $MASTER_WORLD differs from $MANIFEST (see above). Restore it, or regenerate with testenv/make-world.sh."
    fi
    rm -f "$hashes"
    WORLD_VERIFY_SECONDS="$(( ($(date +%s%N) - start_ns) / 1000000 ))"
    WORLD_VERIFY_SECONDS="$(printf '%d.%03d' $((WORLD_VERIFY_SECONDS / 1000)) $((WORLD_VERIFY_SECONDS % 1000)))"
    echo "Test world: $MASTER_WORLD ($(wc -l < <(echo "$actual")) files verified in $WORLD_VERIFY_SECONDS s)"
}

build_tree() {
    local side="$1" tree="$2" log="$RESULTS/$1/build.log" start=$SECONDS
    mkdir -p "$RESULTS/$side"
    printf 'Building %-8s ... ' "$side"
    if [[ "$FAKE" == 1 ]]; then
        echo "fake mode: build skipped" > "$log"
        echo "skipped (fake mode)"
        return 0
    fi
    if env -C "$tree" ./gradlew :fabric:classes :fabric:gametestClasses -Psodium.noFrapi --console=plain \
        < /dev/null > "$log" 2>&1; then
        echo "done ($((SECONDS - start)) s)"
    else
        echo "FAILED"
        tail -n 25 "$log" >&2
        echo "Full build log: $log" >&2
        return 1
    fi
}

game_run_dir() {
    local side="$1" tree="$2"
    if [[ "$FAKE" == 1 ]]; then
        echo "$RESULTS/.fake-run/$side/clientGameTest"   # never touch a real run directory in fake mode
    else
        echo "$tree/fabric/build/run/clientGameTest"
    fi
}

LAUNCH_INDEX=0

launch() {
    local side="$1" api="$2" draw="$3" n="$4" suites="$5" timeout_s="$6"
    local tree="$CURRENT_TREE"
    [[ "$side" == baseline ]] && tree="$BASELINE_DIR"
    local variant="$api-$draw"
    local out="$RESULTS/$side/$variant/run-$n"
    local run_dir
    run_dir="$(game_run_dir "$side" "$tree")"

    mkdir -p "$out"
    if [[ -d "$run_dir" ]]; then chmod -R u+w "$run_dir"; fi
    rm -rf "$run_dir"
    mkdir -p "$run_dir"
    printf '%s\n' 'pauseOnLostFocus:false' 'enableVsync:false' 'maxFps:260' > "$run_dir/options.txt"

    # A fresh copy of the master world for every launch; the game never opens the master (it is read-only, too).
    local copy_ms=0 copy_start
    if [[ -n "$MASTER_WORLD" ]]; then
        copy_start=$(date +%s%N)
        mkdir -p "$run_dir/saves"
        cp -r --reflink=auto "$MASTER_WORLD" "$run_dir/saves/$SAVE_NAME"
        chmod -R u+w "$run_dir/saves/$SAVE_NAME"
        copy_ms=$(( ($(date +%s%N) - copy_start) / 1000000 ))
    fi

    LAUNCH_INDEX=$((LAUNCH_INDEX + 1))
    printf '[%2d/%d] %-8s %-20s %-36s run %d/%d ... ' "$LAUNCH_INDEX" "$LAUNCH_TOTAL" "$side" "$variant" \
        "$suites" "$n" "$REPEATS"

    local -a props=(
        -Psodium.noFrapi
        "-Psodium.testenv.graphicsBackend=$api"
        "-Psodium.testenv.drawBackend=$draw"
        "-Psodium.testenv.outputDir=$out"
        "-Psodium.testenv.suites=$suites"
        "-Psodium.testenv.benchmarkSeconds=$BENCH_SECONDS"
    )
    [[ -n "$ENDURANCE_MINUTES" ]] && props+=("-Psodium.testenv.enduranceMinutes=$ENDURANCE_MINUTES")
    [[ -n "$ONLY" ]] && props+=("-Psodium.testenv.only=$ONLY")
    [[ -n "$WINDOW" ]] && props+=("-Psodium.testenv.window=$WINDOW")

    local start=$SECONDS rc=0
    if [[ "$FAKE" == 1 ]]; then
        timeout -k 10 "$timeout_s" "$SCRIPT_PATH" __fake-game "$side" "$api" "$draw" "$n" "$suites" "$out" \
            "$run_dir" "$BENCH_SECONDS" "$ONLY" < /dev/null > "$out/gradle.log" 2>&1 &
    else
        local present_env=()
        if [[ "$PRESENT" == headless ]]; then present_env=(MESA_VK_WSI_HEADLESS_SWAPCHAIN=1); fi
        timeout -k 30 "$timeout_s" env -C "$tree" "${present_env[@]}" ./gradlew :fabric:runClientGameTest "${props[@]}" --console=plain \
            < /dev/null > "$out/gradle.log" 2>&1 &
    fi
    LAUNCH_PID=$!
    wait "$LAUNCH_PID" || rc=$?
    LAUNCH_PID=""
    local duration=$((SECONDS - start))

    local timed_out=false
    if (( rc == 124 )) || (( rc == 137 && duration >= timeout_s )); then
        timed_out=true
    fi

    # Always: a crashed game can hang instead of exiting, and a timed-out one is still running.
    kill_game

    [[ -f "$run_dir/logs/latest.log" ]] && cp "$run_dir/logs/latest.log" "$out/latest.log"
    local crashes=0
    if [[ -d "$run_dir/crash-reports" ]] && [[ -n "$(ls -A "$run_dir/crash-reports")" ]]; then
        cp -r "$run_dir/crash-reports" "$out/crash-reports"
        crashes=$(find "$out/crash-reports" -type f | wc -l)
    fi

    local suites_json
    suites_json="$(printf '"%s",' ${suites//,/ })"
    cat > "$out/launch.json" <<EOF
{
  "side": "$side",
  "graphicsBackend": "$api",
  "drawBackend": "$draw",
  "run": $n,
  "suites": [${suites_json%,}],
  "exitCode": $rc,
  "timedOut": $timed_out,
  "timeoutSeconds": $timeout_s,
  "durationSeconds": $duration,
  "worldCopySeconds": $(printf '%d.%03d' $((copy_ms / 1000)) $((copy_ms % 1000)))
}
EOF

    local result="ok"
    if [[ "$timed_out" == true ]]; then
        result="TIMEOUT after ${timeout_s} s (game killed)"
    elif (( rc != 0 )); then
        result="FAILED (exit $rc)"
    fi
    (( crashes > 0 )) && result="$result, $crashes crash report(s)"
    echo "${duration} s  $result"
}

# ---------------------------------------------------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------------------------------------------------
split_list() {
    # split_list <name of array> <comma list>: unique, non-empty items in order
    local -n arr="$1"
    local item
    local -a items
    arr=()
    IFS=',' read -r -a items <<< "$2"
    for item in "${items[@]}"; do
        [[ -z "$item" ]] && continue
        [[ " ${arr[*]-} " == *" $item "* ]] && continue
        arr+=("$item")
    done
}

# --only: check the names, normalise the list and set SUITES_FIRST to the suites they belong to.
resolve_only() {
    local -a names
    local name has_regression=0 has_benchmark=0 has_endurance=0
    split_list names "$ONLY"
    (( ${#names[@]} )) || die_usage "--only is empty."
    for name in "${names[@]}"; do
        if [[ "$name" == regression || " ${REGRESSION_SCENES[*]} " == *" $name "* ]]; then
            has_regression=1
        elif [[ "$name" == benchmark || " ${BENCHMARK_SCENARIOS[*]} ${BENCHMARK_OPT_IN[*]} " == *" $name "* ]]; then
            has_benchmark=1
        elif [[ "$name" == endurance ]]; then
            has_endurance=1
        else
            die_usage "--only: unknown name '$name'. Scenes: ${REGRESSION_SCENES[*]}; scenarios: ${BENCHMARK_SCENARIOS[*]} ${BENCHMARK_OPT_IN[*]}; or regression, benchmark, endurance."
        fi
    done
    ONLY="$(IFS=,; echo "${names[*]}")"
    SUITES_FIRST=""
    (( has_regression )) && SUITES_FIRST+="regression,"
    (( has_benchmark )) && SUITES_FIRST+="benchmark,"
    (( has_endurance )) && SUITES_FIRST+="endurance,"
    SUITES_FIRST="${SUITES_FIRST%,}"
    if (( has_endurance )) && [[ -z "$ENDURANCE_MINUTES" ]]; then
        ENDURANCE_MINUTES=30
    fi
}

main() {
    ORIG_ARGS=("$@")
    MODE=quick
    local api_list=vulkan draw_list=auto repeats_arg="" seconds_arg=""
    ONLY=""
    WINDOW=""
    BASELINE_REF=""
    UPDATE_REFS=0

    while (( $# )); do
        case "$1" in
            --quick) MODE=quick ;;
            --full) MODE=full ;;
            --api|--draw-backend|--baseline|--repeats|--only|--window|--benchmark-seconds)
                [[ $# -ge 2 && -n "$2" ]] || die_usage "$1 needs a value."
                case "$1" in
                    --api) api_list="$2" ;;
                    --draw-backend) draw_list="$2" ;;
                    --baseline) BASELINE_REF="$2" ;;
                    --repeats) repeats_arg="$2" ;;
                    --only) ONLY="$2" ;;
                    --window) WINDOW="$2" ;;
                    --benchmark-seconds) seconds_arg="$2" ;;
                esac
                shift
                ;;
            --api=*) api_list="${1#*=}" ;;
            --draw-backend=*) draw_list="${1#*=}" ;;
            --baseline=*) BASELINE_REF="${1#*=}" ;;
            --repeats=*) repeats_arg="${1#*=}" ;;
            --only=*) ONLY="${1#*=}" ;;
            --window=*) WINDOW="${1#*=}" ;;
            --benchmark-seconds=*) seconds_arg="${1#*=}" ;;
            --keep-x) KEEP_X=1 ;;
            --present-x11) PRESENT=x11 ;;
            --update-references) UPDATE_REFS=1 ;;
            -h|--help) usage; exit 0 ;;
            *) die_usage "Unknown argument '$1'." ;;
        esac
        shift
    done

    case "$MODE" in
        quick) SUITES_FIRST="regression,benchmark"; BENCH_SECONDS=20; ENDURANCE_MINUTES=""; REPEATS=3 ;;
        full) SUITES_FIRST="regression,benchmark,endurance"; BENCH_SECONDS=60; ENDURANCE_MINUTES=30; REPEATS=5 ;;
    esac
    if [[ -n "$seconds_arg" ]]; then
        [[ "$seconds_arg" =~ ^[1-9][0-9]*$ ]] \
            || die_usage "--benchmark-seconds must be a positive integer, got '$seconds_arg'."
        BENCH_SECONDS="$seconds_arg"
    fi
    if [[ -n "$WINDOW" ]]; then
        [[ "$WINDOW" =~ ^([1-9][0-9]*)x([1-9][0-9]*)$ ]] || die_usage "--window must be WxH, got '$WINDOW'."
        (( BASH_REMATCH[1] <= MAX_WINDOW_WIDTH && BASH_REMATCH[2] <= MAX_WINDOW_HEIGHT )) \
            || die_usage "--window $WINDOW does not fit on the ${MAX_WINDOW_WIDTH}x${MAX_WINDOW_HEIGHT} X screen."
        (( BASH_REMATCH[1] >= 320 && BASH_REMATCH[2] >= 240 )) || die_usage "--window $WINDOW is too small."
    fi
    if [[ -n "$ONLY" ]]; then
        resolve_only
        [[ -n "$repeats_arg" ]] || REPEATS=1
    fi
    if [[ -n "$repeats_arg" ]]; then
        [[ "$repeats_arg" =~ ^[1-9][0-9]*$ ]] || die_usage "--repeats must be a positive integer, got '$repeats_arg'."
        REPEATS="$repeats_arg"
    fi
    if [[ ",$SUITES_FIRST," != *,benchmark,* ]] && (( REPEATS > 1 )); then
        echo "No benchmark selected: running once instead of $REPEATS times."
        REPEATS=1
    fi

    split_list APIS "$api_list"
    split_list DRAWS "$draw_list"
    (( ${#APIS[@]} )) || die_usage "--api is empty."
    (( ${#DRAWS[@]} )) || die_usage "--draw-backend is empty."
    local a d
    for a in "${APIS[@]}"; do
        [[ "$a" == vulkan || "$a" == opengl ]] || die_usage "Unknown API '$a' (expected vulkan or opengl)."
    done
    for d in "${DRAWS[@]}"; do
        case "$d" in auto|vk_multidraw|vk_indirect|opengl) ;;
            *) die_usage "Unknown draw backend '$d' (expected auto, vk_multidraw, vk_indirect or opengl)." ;;
        esac
    done

    # Variants: every valid API x draw backend pair. A Vulkan draw path needs Vulkan and vice versa.
    VARIANTS=()
    for a in "${APIS[@]}"; do
        for d in "${DRAWS[@]}"; do
            if [[ "$d" == auto || ( "$a" == vulkan && "$d" == vk_* ) || ( "$a" == opengl && "$d" == opengl ) ]]; then
                VARIANTS+=("$a-$d")
            else
                echo "Skipping $a-$d: draw backend $d does not exist on $a."
            fi
        done
    done
    (( ${#VARIANTS[@]} )) || die_usage "No valid API/draw backend combination."

    command -v git > /dev/null || die "git is not installed."
    python3 -I -c 'import PIL' 2> /dev/null || die "Pillow is missing (sudo apt install python3-pil)."

    CURRENT_SHA="$(git -C "$REPO_DIR" rev-parse HEAD)"
    local current_short
    current_short="$(git -C "$REPO_DIR" rev-parse --short HEAD)"
    CURRENT_BRANCH="$(git -C "$REPO_DIR" rev-parse --abbrev-ref HEAD)"
    CURRENT_DIRTY=0
    [[ -n "$(git -C "$REPO_DIR" status --porcelain --untracked-files=no)" ]] && CURRENT_DIRTY=1

    BASELINE_SHA=""
    BASELINE_SHORT=""
    BASELINE_PATCHED=()
    if [[ -n "$BASELINE_REF" ]]; then
        BASELINE_SHA="$(git -C "$REPO_DIR" rev-parse --verify --quiet "$BASELINE_REF^{commit}")" \
            || die_usage "--baseline: '$BASELINE_REF' is not a commit in this repository."
        BASELINE_SHORT="$(git -C "$REPO_DIR" rev-parse --short "$BASELINE_SHA")"
    fi

    # One test run at a time, and never next to a game someone else started.
    if [[ "$FAKE" == 1 ]]; then
        export TESTENV_FAKE_TAG="$$"
        GAME_PATTERN="[t]estenv-fake-game-$TESTENV_FAKE_TAG"
    else
        exec 9> "$LOCK_FILE"
        flock -n 9 || die "Another run-tests.sh is running (lock $LOCK_FILE)."
        GAME_PATTERN='[f]abric.client.gametest'
        if [[ -n "$(game_pids)" ]]; then
            die "A client game test is already running (PID $(game_pids | tr '\n' ' ')). Stop it first."
        fi
    fi

    WORLD_NAME=""
    MASTER_WORLD=""
    WORLD_VERIFY_SECONDS=0
    if [[ "$FAKE" == 1 ]]; then
        echo "Fake mode: the test world is not checked or copied."
    else
        verify_world
    fi

    local results_base suffix=2
    results_base="$RESULTS_ROOT/$(date +%Y%m%d-%H%M%S)-$current_short"
    RESULTS="$results_base"
    while [[ -e "$RESULTS" ]]; do RESULTS="$results_base-$suffix"; suffix=$((suffix + 1)); done
    mkdir -p "$RESULTS"

    trap cleanup EXIT
    trap 'on_signal INT' INT
    trap 'on_signal TERM' TERM

    echo "Results: $RESULTS"
    echo "Mode: $MODE (suites $SUITES_FIRST, ${BENCH_SECONDS} s benchmarks, $REPEATS repeats), variants: ${VARIANTS[*]}"
    [[ -n "$ONLY" ]] && echo "Only: $ONLY"
    [[ -n "$WINDOW" ]] && echo "Benchmark window: $WINDOW"
    [[ "$FAKE" == 1 ]] && echo "FAKE MODE: no X, no Gradle, no game."

    CURRENT_TREE="$REPO_DIR"
    if [[ "$FAKE" != 1 ]]; then
        prepare_snapshot
        CURRENT_TREE="$SNAPSHOT_DIR"
    fi
    [[ -n "$BASELINE_REF" ]] && prepare_baseline
    write_run_json
    STATUS="running"

    if ! build_tree current "$CURRENT_TREE"; then STATUS="build-failed"; die "The working tree does not build."; fi
    if [[ -n "$BASELINE_REF" ]] && ! build_tree baseline "$BASELINE_DIR"; then
        STATUS="build-failed"; die "The baseline ($BASELINE_REF) does not build."
    fi

    if [[ "$FAKE" != 1 ]]; then
        if "$SCRIPT_DIR/x.sh" status > /dev/null 2>&1; then
            echo "Using the X server that is already running."
        else
            "$SCRIPT_DIR/x.sh" start
            X_STARTED=1
        fi
        eval "$("$SCRIPT_DIR/x.sh" env)"
    fi

    local base_timeout="${TESTENV_TIMEOUT_SECONDS:-900}" first_timeout
    first_timeout="$base_timeout"
    if [[ -n "$ENDURANCE_MINUTES" ]]; then
        first_timeout=$((base_timeout + ${TESTENV_ENDURANCE_TIMEOUT_SECONDS:-$(((ENDURANCE_MINUTES + 10) * 60))}))
    fi

    local sides=(current)
    [[ -n "$BASELINE_REF" ]] && sides=(baseline current)   # alternate B, A, B, A, ...
    LAUNCH_TOTAL=$(( ${#VARIANTS[@]} * REPEATS * ${#sides[@]} ))

    local variant n side suites timeout_s
    for variant in "${VARIANTS[@]}"; do
        for n in $(seq 1 "$REPEATS"); do
            # Regression (and endurance) run once, in the first launch; later launches only benchmark.
            suites="benchmark"; timeout_s="$base_timeout"
            if (( n == 1 )); then suites="$SUITES_FIRST"; timeout_s="$first_timeout"; fi
            for side in "${sides[@]}"; do
                launch "$side" "${variant%%-*}" "${variant#*-}" "$n" "$suites" "$timeout_s"
            done
        done
    done

    STATUS="finished"
    if [[ "$FAKE" == 1 ]]; then rm -rf "$RESULTS/.fake-run"; fi
    stop_x
    update_run_json finished

    echo "Writing report..."
    local report_args=("$RESULTS")
    (( UPDATE_REFS )) && report_args+=(--update-references)
    [[ -n "${TESTENV_REFERENCES_DIR:-}" ]] && report_args+=(--references "$TESTENV_REFERENCES_DIR")
    local rc=0
    python3 -I "$SCRIPT_DIR/report.py" "${report_args[@]}" || rc=$?
    echo "Report: $RESULTS/summary.md (exit code $rc)"
    exit "$rc"
}

if [[ "${1:-}" == "__fake-game" ]]; then
    [[ "$FAKE" == 1 ]] || die "__fake-game is only for TESTENV_FAKE_LAUNCH=1."
    shift
    fake_game "$@"
    exit $?
fi
main "$@"
