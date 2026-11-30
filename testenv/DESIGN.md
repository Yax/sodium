# Test harness design

How automated tests for Sodium are built and run on this machine. `README.md` covers the machine and the X server;
this file covers the tests themselves.

Scope: **Fabric only**, built **without FRAPI** (`-Psodium.noFrapi`), **Vulkan first** (`VK_MULTIDRAW` and
`VK_INDIRECT` draw paths), OpenGL as an optional extra.

## Pieces

| Piece | Location | Job |
|---|---|---|
| Test mod | `fabric/src/gametest/` (Loom `gametest` source set, mod id `sodium-testenv`) | Runs inside the game. Produces screenshots and metrics, never judges them. |
| Runner | `testenv/run-tests.sh` | Builds, prepares run directories, starts/stops X, runs the game for each variant/API/repeat, enforces timeouts. |
| Report | `testenv/report.py` | Compares screenshots with references and metrics with a baseline, scans logs, writes `summary.md`/`summary.json`, sets the exit code. |
| References | `testenv/references/<api>-<drawBackend>/<scene>.png` | Accepted screenshots, versioned in git. |
| Results | `testenv/results/<timestamp>-<shortsha>/` | Git-ignored output of one run. |

## How the game is launched

```
./gradlew :fabric:runClientGameTest -Psodium.noFrapi \
    -Psodium.testenv.graphicsBackend=vulkan \
    -Psodium.testenv.suites=regression,benchmark \
    -Psodium.testenv.outputDir=/abs/path/to/output \
    [-Psodium.testenv.<other>=<value> ...]
```

- Run directory: `fabric/build/run/clientGameTest/`. It is **not** wiped by Loom (`clearRunDirectory = false`). The
  runner deletes it before every launch and writes a fresh `options.txt` (see below).
- `-Psodium.testenv.graphicsBackend` becomes the launch argument `--graphicsBackend <api>`. This overrides
  `options.txt` and the game's own fallback to OpenGL after a crashed startup.
- `-Psodium.testenv.vulkanValidation` (no value) adds `--vulkanValidation`. It needs the `vulkan-validationlayers`
  package, which is currently **not installed**.
- Every `-Psodium.testenv.<name>=<value>` is also passed to the game as the Java system property
  `sodium.testenv.<name>`.
- The Fabric client gametest framework runs every registered test in order, then closes the game. A test that throws
  ends that test. After a crash during startup the game JVM can **hang instead of exiting**: the runner must kill it,
  matching processes with `fabric.client.gametest` in their command line.

### options.txt written by the runner

```
pauseOnLostFocus:false
enableVsync:false
maxFps:260
```

`maxFps:260` means unlimited. The gametest framework also forces: no tutorial, clouds off, anisotropic filtering off,
chunk fade-in 0, render distance 5, music off. Tests set anything else they need explicitly.

## System properties read by the test mod

| Property | Values | Default | Meaning |
|---|---|---|---|
| `sodium.testenv.outputDir` | absolute path | **required** | Where all output files go. Created if missing. |
| `sodium.testenv.suites` | comma list of `regression`, `benchmark`, `endurance` | `regression` | Which suites run. A disabled suite's tests return immediately. |
| `sodium.testenv.benchmarkSeconds` | integer | `30` | Length of each benchmark camera path. |
| `sodium.testenv.enduranceMinutes` | integer | `30` | Length of the endurance loop. |
| `sodium.testenv.drawBackend` | `auto`, `vk_multidraw`, `vk_indirect`, `opengl` | `auto` | Forwarded to Sodium as `sodium.debug.drawBackend` (see below). |
| `sodium.testenv.only` | comma list of scene names, scenario names, `endurance`, `regression`, `benchmark` | empty = all | Runs only these scenes/scenarios (a suite name selects the whole suite). Unknown names fail the launch. A suite that is enabled but has nothing selected writes its JSON with an empty list and creates no world. |
| `sodium.testenv.window` | `WxH` | empty | Window (render) size for every benchmark scenario and endurance. Empty: each scenario's own size (all 854×480 today). |

### Window size

The client gametest framework fakes the window size (its `WindowMixin`): the game renders into a main render target of
the *fake* size (default 854×480 from the launch arguments) and the framework blits it to the real window, scaled if
the sizes differ. `TestEnv.resizeWindow` sets both: the fake size (`WindowHooks.fabric_resize`, like
`TestInput.resizeWindow`, which also resizes the real X window), the main render target in the same frame, and then
waits until the swapchain has the real window's size. Because the framework cancels the window's framebuffer resize
events, Minecraft would never reconfigure its swapchain, and the blit would overrun the old, smaller swapchain images
(on nouveau this kills the GPU channel: `VK_ERROR_DEVICE_LOST`, kernel `RT_WIDTH_OVERRUN`); the test mod's
`MinecraftMixin` therefore requests a swapchain reconfiguration whenever its size differs from the real framebuffer.

Regression scenes always run at 854×480 (`TestEnv.REGRESSION_WINDOW`) and their screenshots are taken with that size,
so `--window` never invalidates the references. Each benchmark scenario has a default size (`BenchmarkTest.SMALL_WINDOW`
854×480 for static/rotate/fly, unchanged so that results stay comparable; `LARGE_WINDOW` 1920×1080 is meant for the
GPU-heavy scenarios). The window must fit on the 2560×1440 X screen (no window manager, so it cannot be larger).

### Sodium switch for the draw path

`DrawBackend.chooseBackend()` (common, `client/gpu/device/backend/DrawBackend.java`) reads the system property
`sodium.debug.drawBackend`. `auto` or unset keeps today's choice. A forced value that the device cannot support
(e.g. `vk_multidraw` without `VK_EXT_multi_draw`, or a Vulkan path on OpenGL) throws an `IllegalStateException` with a
clear message, instead of silently falling back. The test mod sets the property from `sodium.testenv.drawBackend` before
the renderer is created.

## Worlds

### Fixed test world

All tests run on **one pre-generated world: the same region files on every run**. No test generates terrain.

- **Generation** is a separate, explicit step, `testenv/make-world.sh`, never called by `run-tests.sh`. It runs the
  plain Minecraft dedicated server (the official server jar from Loom's cache; no mods, no GPU, no X) and types
  commands on its console. Nothing in it replaces what the game does:
  - `server.properties`: seed `sodium-testenv`, default world type, structures on, creative, peaceful.
  - `/forceload add` makes the game generate the terrain, in tiles of 16×16 chunks (the command's limit), six tiles
    at a time. A tile is complete when a function with one `execute unless loaded … run return fail` line per chunk
    reaches its last line; then the tile is released with `/forceload remove`.
  - The data pack `testenv/world-datapack/` (copied into the world) has two functions. `testenv:setup` sets the game
    rules (`advance_time false`, `advance_weather false`, `spawn_mobs false`, `spawn_patrols false`,
    `spawn_wandering_traders false`, `random_tick_speed 0`, `fire_spread_radius_around_player 0`, `mob_drops false`,
    `respawn_radius 0`), `time set 6000` and `weather clear`. `testenv:build` builds the scenes `water_and_glass`,
    `block_entities` and `fluids` with `/fill` and `/setblock`; the server then runs 40 s so that water and lava
    flow out.
  - After `save-all flush` and `stop`, the script deletes the `entities` region folders (so the world has no mobs),
    the per-tile functions and the player files.
- **What is generated:** every chunk within 34 chunks (render distance 32 + 2) of each place listed in
  `world.manifest` (`place:` lines: the scene and benchmark positions, plus reserved places for a jungle, a dark
  forest, an ocean and a biome border view) and of the 3000-block `fly` corridor. 207 tiles, 52,992 chunks, about
  6 minutes, about 610 MB. The camera positions of the tests are in `WorldLayout.java`; a new position outside these
  areas needs a new world (bump `WORLD_VERSION` in `make-world.sh`).
- **Storage:** the master world is not in git. It is in `${TESTENV_WORLD_ROOT:-~/sodium-testenv-worlds}/<mcVersion>-v<N>/`,
  read-only, outside the worktrees (so they share it and `git clean` cannot delete it). The committed
  `testenv/world.manifest` names it and lists the SHA-256 of every file. `run-tests.sh` checks the master against the
  manifest before every run (about 3 s) and exits 2 if the world is missing, has extra or missing files, differs, or
  is for another Minecraft version than the tree builds. Keep a backup of the master: a regenerated world is not
  guaranteed to be identical (world generation runs on several threads), and a different world needs new references.
- **Per launch:** the runner copies the master into the run directory (`saves/testenv-world/`, well under a second)
  for current and baseline. The game never opens the master. `TestWorld.open` opens the copy with
  `new TestWorldSaveImpl(context, path).open()`; this is a Fabric gametest internal class, because the public API
  can only open worlds it created itself. Then, once per world: `/gamemode spectator @a`, HUD hidden
  (`gui.hud.toggle()`; 26.3 and 26.4-pre-2 have no `options.hideGui`), fixed FOV 70.
- **Guard:** `ChunkStepMixin` counts chunks that run a terrain generation step in the game's JVM, and the test mod
  writes `worldgen.json` (`worldgenChunks`, `steps`). `report.py` fails any launch where the count is above 0 or the
  file is missing (failure category `worldgen`).
- **A baseline from before the fixed world** gets the current test mod copied in (listed in `summary.md`).
- **Minecraft version change:** generate a new world with `make-world.sh` on the new version and accept new
  references. Converting a master world to a newer version is not implemented.

Changing the render distance is followed by `options.broadcastOptions()`, otherwise the server keeps sending chunks
for the old distance. Every command must succeed, or the test fails.

"Terrain ready" means: for 10 consecutive ticks, every chunk the server sends for the current render distance (the
circle of `ChunkTrackingView.isInViewDistance`) is loaded on the client, the client's light update queue is empty and
`SodiumWorldRenderer.instance().isTerrainRenderComplete()` is true. The framework's `waitForChunksRender()` is **not**
used: it waits for a full square of chunks, but the server only sends a circle, so it never returns for render
distances above 5. After terrain is ready, every screenshot and every benchmark/endurance measurement waits another 100
ticks (5 s) and then for terrain ready again, to let late chunks at the edge, lighting and neighbour rebuilds settle.

### Reproducible screenshots

While the regression suite runs (from game start until the suite ends, only if it is enabled), the test mod freezes
things that would otherwise differ between runs: texture animations stay on their first frame (water, lava, fire, ...),
no particles are added, and banners don't sway (fixed game time). Before each screenshot all non-player entities are
removed (animals generated with the terrain, villagers, item frames, ...). Benchmarks and endurance run with all of
this enabled again.

Because the world is fixed, two runs of the same build give the same pictures: on 2026-11-30 a second run of all
seven scenes on both Vulkan draw paths had 0.000% differing pixels in every scene (largest channel difference 7, in
`nether`). Every scene uses the 0.5% limit.

### Known log noise

The gametest framework sets anisotropic filtering to 0, which makes the game log
`[Render thread/ERROR] (Minecraft) Illegal option value 0 for Anisotropic Filtering` at every launch. `report.py`
ignores it (`IGNORED_LOG_LINES`); add further known-harmless lines there.

## Output files

All files go to `sodium.testenv.outputDir`. JSON is UTF-8, written atomically (write to `.tmp`, then rename).

### `environment.json` (always, written at the start of the first test)

```json
{
  "graphicsBackend": "vulkan",
  "drawBackend": "VK_MULTIDRAW",
  "driver": "1.2.335 NVK Mesa 26.0.8-1ubuntu0.3",
  "device": "GeForce GT 730 (NVK GK208B) (NVIDIA)",
  "windowWidth": 854, "windowHeight": 480,
  "renderDistance": 8,
  "minecraftVersion": "26.4 Pre-Release 2",
  "javaVersion": "25.0.5.1",
  "suites": ["regression", "benchmark"],
  "only": [],
  "regressionWindow": "854x480",
  "benchmarkWindow": "default",
  "presentMode": "IMMEDIATE",
  "supportedPresentModes": ["IMMEDIATE", "MAILBOX", "FIFO", "FIFO_RELAXED"]
}
```

`windowWidth`/`windowHeight` are the window at the start of the first test; `benchmarkWindow` is
`sodium.testenv.window` or `default`. `presentMode` is the swapchain present mode the game configured (`none` if the
surface is not configured yet), `supportedPresentModes` what the surface offers.

### `regression.json` + `screenshots/<scene>.png`

```json
{
  "windowWidth": 854, "windowHeight": 480,
  "scenes": [
    {"name": "overworld_plains", "screenshot": "screenshots/overworld_plains.png",
     "ticksToTerrainReady": 87, "visibleSections": 412, "status": "ok"}
  ]
}
```

`status` is `ok`, or `timeout` if terrain was not ready within 2 minutes (the screenshot is still taken). The test mod
does **not** compare images; `report.py` does. `ticksToTerrainReady` adds up the terrain waits of the scene (after the
teleport, after building, after each render distance switch), not the final short wait before the screenshot.
`visibleSections` is Sodium's `getVisibleChunkCount()` at the screenshot. Screenshots have the window size (854×480).

Scenes (all at a fixed position and rotation, render distance 8 unless stated; positions and the built structures are
in `RegressionTest.java`):

| Scene | What it covers |
|---|---|
| `overworld_plains` | Ordinary terrain, sky, fog |
| `overworld_mountains` | Long view distance, occlusion culling |
| `water_and_glass` | Translucent sorting (a built structure of stained glass and water at a fixed spot) |
| `block_entities` | Chests, signs, banners, beds near the camera |
| `fluids` | Flowing water and lava |
| `render_distance_change` | Same view after switching render distance 8 → 12 → 8 |
| `nether` | Nether terrain and lighting |
| `jungle` | Dense leaves and vines seen from above the canopy |
| `ocean` | A large water surface up to the fog |
| `biome_border` | Badlands next to water and savanna: biome colour changes |
| `fog_classic` | The `overworld_plains` view with the video option "improved fog" off (default on) |
| `water_and_glass_oit`, `fluids_oit` | Those views with "improved transparency" on (default off) |

Every scene starts from the default video options (improved fog on, improved transparency off). The three option
scenes run Sodium's other shader variants, so a crash or a broken picture in them is caught. Their pictures are
almost the same as the default ones on this world (`fog_classic`: no pixel differs by more than 1 at noon under a
clear sky; the two transparency scenes: under 0.01% of pixels), so they do not prove that the option changes the
picture.

Not covered: the nausea effect (its wobble is animated, so the picture does not repeat) and a comparison with the
vanilla renderer (the test mod needs Sodium).

### `benchmark.json`

```json
{
  "scenarios": [
    {
      "name": "static",
      "durationSeconds": 30,
      "renderDistance": 12,
      "windowWidth": 854, "windowHeight": 480,
      "realWindow": "854x480",
      "ticksToTerrainReady": 120,
      "frames": 1834,
      "frameTimeMs": {"mean": 16.3, "median": 15.9, "p95": 19.2, "p99": 24.1, "p999": 40.0, "max": 55.2},
      "acquireMs": {"mean": 1.85, "median": 0.04, "p95": 8.93, "p99": 10.58, "max": 11.78},
      "submitMs": {"mean": 4.28, "median": 2.33, "p95": 10.62, "p99": 11.25, "max": 13.63},
      "presentMs": {"mean": 3.77, "median": 2.98, "p95": 9.41, "p99": 9.56, "max": 10.06},
      "tickSyncMs": {"mean": 0.05, "median": 0.0, "p95": 0.28, "p99": 0.36, "max": 0.42},
      "cpuMs": {"mean": 2.13, "median": 1.68, "p95": 5.5, "p99": 6.68, "max": 12.87},
      "gpuMs": {"mean": 10.81, "median": 10.77, "p95": 11.11, "p99": 11.31, "max": 11.91, "samples": 826},
      "frameTimeHistogramMs": [0, 0, 14, 10, 59, 63, "... 51 counts ..."],
      "fps": {"mean": 61.3},
      "chunkBuilds": {"completed": 0},
      "visibleSections": {"mean": 1520},
      "heapUsedMb": {"start": 812, "end": 830, "max": 905},
      "mesherCpuMs": 0
    }
  ]
}
```

`windowWidth`/`windowHeight` is the render size, `realWindow` the size of the window on screen (smaller only if the
window could not grow). `ticksToTerrainReady` is the first terrain wait of the scenario (-1: timed out). Scenarios, each
measured only after terrain is ready, render distance 12, window 854×480 unless `--window` is given:

| Scenario | Camera |
|---|---|
| `static` | Fixed position and view |
| `rotate` | One full 360° turn over the duration, fixed position |
| `fly` | Straight line at constant speed (about 20 blocks/s), so new chunks are built during the run |

Frame time is the wall-clock time between successive frame starts on the render thread, recorded with
`System.nanoTime()` for every frame in the measurement window. Camera movement is driven by time, not by frame count,
so every run follows the same path: the camera is placed at the start of every frame from the time since the first
frame of the window. `mesherCpuMs` is the CPU time Sodium's chunk meshing threads used during the window. `chunkBuilds.completed` counts mesh builds (not sort-only results) handed back to the render thread
in the window; `visibleSections.mean` averages Sodium's `getVisibleChunkCount()` over every 16th frame. `static` and
`rotate` use the `overworld_mountains` view; `fly` goes due east from above spawn at y = 160. The game ticks normally
during the window; frames that run a tick also wait for the integrated server's tick (framework behaviour).

Per-frame breakdown (see "Frame pacing" below for what it showed), all `{mean, median, p95, p99, max}` in ms over the
frames of the window, recorded in preallocated arrays by `FrameRecorder` and the test mod's mixins, only inside a
measurement window (outside it the hooks call straight through and write nothing to the GPU):
- `acquireMs`, `submitMs`, `presentMs`: time the render thread spends in `GpuSurface.acquireNextTexture()`,
  `CommandEncoder.submit()` and `GpuSurface.present()` in `Minecraft.renderFrame` (`@WrapOperation`). `submit` includes
  the queue submission and the wait for the GPU to finish the *previous* frame (on Vulkan,
  `awaitSubmitCompletion(currentSubmitIndex - 2)` after the index was incremented, so one frame in flight).
- `tickSyncMs`: the gametest tick synchronisation on the render thread, from the start of
  `ThreadingImpl.enterPhase(PHASE_TEST)` to the end of `enterPhase(PHASE_TICK)`: waiting for the test thread, running its
  tasks and waiting for the integrated server's tick.
- `cpuMs`: frame time minus those four. The frame limiter is not timed: the runner sets `maxFps:260`, which disables it.
- `gpuMs` (+ `samples`): GPU time from two timestamp queries per frame (`createTimestampQueryPool`, written after
  acquire and just before `blitFromTexture`, i.e. the same span as the game's own `TimerQuery`), read back up to 4
  frames later without blocking; frames whose queries were not free or not read back are missing from `samples`. It
  covers the game's rendering only, not the swapchain blit nor the X server's copy of the window.
- `frameTimeHistogramMs`: 51 counts; index i counts frames with i ≤ frame time < i + 1 ms, the last one ≥ 50 ms.

Results from before these fields existed have none of them; `report.py` shows "–" for them.

### `endurance.json`

```json
{
  "minutes": 30,
  "loops": 12,
  "frames": 98211,
  "frameTimeMs": {"median": 16.1, "p99": 26.0, "max": 120.0},
  "heapUsedMb": {"samples": [[0, 812], [60, 840]]},
  "completed": true
}
```

The `fly` path, looped: each loop is 150 s (3000 blocks), then the camera jumps back to the start. `loops` is the number
of loops started (`ceil(minutes * 60 / 150)`). Heap is sampled after a GC hint at 0 s and then once a minute, the last
sample at `minutes * 60`. `frameTimeMs` is empty and `completed` false if the run failed.

## Runner (`testenv/run-tests.sh`)

```
testenv/run-tests.sh [--quick | --full] [--only NAME[,NAME...]] [--window WxH] [--api vulkan[,opengl]]
                     [--draw-backend auto[,vk_indirect]] [--baseline <git-ref>] [--repeats N]
                     [--benchmark-seconds N] [--present-x11] [--keep-x] [--update-references]
```

- `--quick` (default): suites `regression,benchmark`, `benchmarkSeconds=20`, repeats 3.
- `--full`: suites `regression,benchmark,endurance`, `benchmarkSeconds=60`, `enduranceMinutes=30`, repeats 5.
- Default `--api vulkan`, default `--draw-backend auto`.
- `--only <names>`: passed as `sodium.testenv.only`. Names are checked against the runner's lists
  (`REGRESSION_SCENES`, `BENCHMARK_SCENARIOS`, kept in sync with the test mod, which also rejects unknown names). The
  suites of run-1 follow from the names (replacing the mode's suites); repeats default to 1 unless `--repeats` is
  given; without a benchmark selected there is only one launch. `--only endurance` in quick mode uses 30 minutes.
- `--window WxH`: passed as `sodium.testenv.window`; at most 2560×1400, at least 320×240.
- `--benchmark-seconds N`: overrides the mode's benchmark length.
- `--baseline <ref>`: builds `<ref>` in a git worktree at `testenv/.work/baseline/` with the same flags and runs it
  alternately with the working tree (B, A, B, A, …) for the benchmark repeats. Regression and endurance run once per
  variant.
  - The worktree is kept between runs (so Gradle's outputs stay) and reset with `git reset --hard`, `git clean -fd`
    (ignored files such as `build/` survive) and `git checkout --detach <sha>`.
  - If `<ref>` has no `fabric/src/gametest/`, the working tree's `fabric/src/gametest/` and `fabric/build.gradle.kts`
    are copied in. If a draw backend other than `auto` is requested and `<ref>`'s `DrawBackend.java` does not read
    `sodium.debug.drawBackend`, the working tree's `DrawBackend.java` is copied in (otherwise the baseline would
    silently use `auto`). `auto` never patches Sodium code. Copied paths are listed in `run.json`
    (`baseline.patchedFromCurrent`) and at the top of `summary.md`.
- Variants are every valid `<api>-<draw>` pair: Vulkan with `auto`/`vk_multidraw`/`vk_indirect`, OpenGL with
  `auto`/`opengl`. Other pairs are skipped with a message.
- Launches per variant and side: `run-1` runs all of the mode's suites (`regression,benchmark[,endurance]`),
  `run-2` … `run-N` run `benchmark` only. Order: for each variant, for n = 1…N: baseline run-n, then current run-n.
- **Build once per run.** The working tree is copied into a git worktree at `testenv/.work/current/` (checked out at
  HEAD, reset and cleaned, then every tracked and untracked non-ignored file of the working tree is copied over with
  `rsync`, and files deleted in the working tree are deleted). That copy is built and launched, so edits made while a
  run is in progress never reach its later launches (each launch's Gradle call finds everything up to date). Gradle's
  build cache makes the copy's builds as fast as the working tree's (1–4 s when nothing changed). Fake mode uses the
  working tree directly.
- Before launching, each tree is compiled with `./gradlew :fabric:classes :fabric:gametestClasses -Psodium.noFrapi`
  (log in `<side>/build.log`). A build failure ends the run with exit code 2 and no report.
- Refuses to start (exit 2) if another `run-tests.sh` holds the lock `$XDG_RUNTIME_DIR/sodium-testenv.lock` or a
  `fabric.client.gametest` JVM is already running.
- Starts X with `testenv/x.sh start` unless it is already running, and stops it at the end (also on failure or Ctrl+C)
  unless it was already running or `--keep-x` is given.
- Hard timeout per launch (regression/benchmark: 15 minutes; endurance: its length + 10 minutes, added to the 15
  minutes of the `run-1` launch that contains it). On timeout, kill the Gradle client and any `fabric.client.gametest`
  JVM. Leftover game JVMs are also killed after every launch and on exit (TERM, then KILL after 10 s).
- Keeps, per launch: the Gradle output, the game's `logs/latest.log`, any `crash-reports/*`, and the output directory.
  The run directory is the output directory itself (`-Psodium.testenv.outputDir=<results>/<side>/<api>-<draw>/run-<n>`).
- Writes `launch.json` per launch (below). On Ctrl+C or a kill, `run.json` gets `"status": "interrupted"`.
- Exit code: that of `report.py`; 2 for bad arguments, a build failure or a refused start; 130 when interrupted.
- Hidden test mode, for working on the runner without a GPU: `TESTENV_FAKE_LAUNCH=1` skips X and Gradle and replaces
  the game with a stub that writes fake output (knobs `TESTENV_FAKE_HANG`, `_CRASH`, `_FAIL`, `_SLOWDOWN`, `_OLD_BENCHMARK`,
  `_SCREENSHOT_CHANGE`, documented in `fake_game()`). Also overridable: `TESTENV_RESULTS_ROOT`, `TESTENV_WORK_DIR`,
  `TESTENV_REFERENCES_DIR`, `TESTENV_TIMEOUT_SECONDS`, `TESTENV_ENDURANCE_TIMEOUT_SECONDS`.
- Ends by running `report.py` and exits with its exit code.

Results layout:

```
testenv/results/<YYYYmmdd-HHMMSS>-<shortsha>/
  run.json                      # arguments, git SHAs, start/end time
  current/build.log
  current/<api>-<draw>/run-1/   # output dir + launch.json + gradle.log + latest.log + crash-reports/
  baseline/...                  # same, only with --baseline
  summary.md
  summary.json
  diffs/<api>-<draw>/<scene>.png
```

`run.json`: `arguments`, `mode`, `suites` (of run-1), `benchmarkSeconds`, `enduranceMinutes`, `repeats`, `only`
(list, empty = all), `window` (`WxH` or null), `apis`, `drawBackends`, `variants` (list of `<api>-<draw>`),
`updateReferences`, `keepX`, `fake`, `current: {path, sha, branch, dirty, builtFrom}` (`builtFrom`: the snapshot
worktree), `baseline: null | {ref, sha, worktree, patchedFromCurrent: [paths]}`,
`startTime`, `endTime`, `status` (`running`, `finished`, `interrupted`, `aborted`, `build-failed`).

`launch.json` (one per run directory):

```json
{"side": "current", "graphicsBackend": "vulkan", "drawBackend": "auto", "run": 1,
 "suites": ["regression", "benchmark"], "exitCode": 0, "timedOut": false, "timeoutSeconds": 900, "durationSeconds": 312}
```

## Report (`testenv/report.py`)

Python 3 standard library plus Pillow (installed). Never runs the game.

- **Stability** (fail): a launch (current *or* baseline) that exited non-zero, timed out, left a crash report, has no
  `latest.log`, is missing an output file for one of its suites (`environment.json` always), or whose `latest.log` or
  `gradle.log` (the game's stderr) contains `Game crashed`, `Exception in thread`, `[Render thread/ERROR]`, or a
  Vulkan validation error (`validation error`, any case).
- **Draw backend** (fail): a forced draw backend (not `auto`) whose `environment.json` reports a different one.
- **Screenshots** (fail): compares each scene with `testenv/references/<api>-<draw>/<scene>.png`. Metric: per-pixel
  max channel difference; a pixel "differs" if it is above 16 (of 255). Fail if more than 0.5% of pixels differ.
  Writes a diff image (differing pixels red over a dimmed copy of the screenshot) for every scene with at least one
  differing pixel. A scene with no reference is reported as `new` (not a failure). A scene whose `status` is not `ok`
  fails. Only the current tree's screenshots are judged. `--update-references` copies current screenshots over the
  references (not from a failed launch or a timed-out scene) and the replaced scenes no longer fail.
- **Performance** (only with a baseline): per scenario, compare the median of run medians and the median of run p99s
  between current and baseline. Noise = the spread (max − min) of the baseline's own runs. A change counts as a
  regression if it is worse by more than both `max(noise, 3%)` for the median or `max(noise, 5%)` for p99; an
  improvement the same way in the other direction. With fewer than 3 runs per side, report numbers but never fail.
  Precisely, per metric: `change = (cur − base) / base`, `noise = (max − min of baseline runs) / base`, regression if
  `change > max(noise, 3% | 5%)`, improvement if `change < −max(…)`. Frame time up = worse. A scenario is a
  regression if either metric is. Every run that has the scenario in `benchmark.json` counts (also run-1).
  Without a baseline the report lists the current numbers and their spread, without a verdict.
- **Endurance** (fail, current tree only; baseline is informational): not `completed`, fewer than 2 heap samples, or
  heap at the end (last sample) more than 25% above heap after the first minute (second sample).
- **Only what ran is judged.** Scenes and scenarios come from the output files, so with `--only` the scenes and
  scenarios that were not selected are simply absent (a reference without a screenshot is not an error). `summary.md`
  names the selection (`Only: ...`) and the benchmark window; the performance tables have a `Setup` column (window and
  render distance of the current side's runs).
- Writes `summary.md` (human-readable tables, verdict on top) and `summary.json` (same data, machine-readable).
- Exit code: 0 all passed, 1 a regression or failure, 2 the harness itself failed (missing files, bad arguments).
  Harness files are `run.json`, every `run-N/launch.json`, and a directory for each side and listed variant; missing
  game output files are stability failures (exit 1), not harness errors.
- Standalone: `testenv/report.py <results-dir> [--update-references] [--references DIR]`.

`summary.json` top level: `verdict` (`pass`, `fail`, `error`), `exitCode`, `error`, `generated`, `resultsDir`, `run`
(subset of `run.json`, including `only` and `window`), `thresholds`, `failures` (`[{category, message}]`, category `stability`, `screenshot`,
`performance`, `endurance` or `environment`), `warnings` (strings), `launches`, `screenshots` (verdict `pass`, `fail`,
`new`, `updated`, `missing`, `size-mismatch`, `timeout`), `referencesUpdated`, `performance` (`setup` `"WxH, rd N"`; verdict `regression`,
`improvement`, `within-noise`, `too-few-runs`, `missing-data`, `no-baseline`; per metric `median`/`p99`: `current`,
`baseline`, `changePercent`, `noisePercent`, `thresholdPercent`, run values), `endurance`, `environment`.

## Frame pacing on the test machine (measured 2026-11-30)

Question: frame times of `static` looked quantised in ~10 ms steps. The game uses present mode `IMMEDIATE`
(`environment.json`; NVK on X11 offers IMMEDIATE, MAILBOX, FIFO, FIFO_RELAXED), forcing it through
`MESA_VK_WSI_PRESENT_MODE` gives the same numbers, and ignoring suboptimal swapchains changes nothing. With the per-frame
breakdown above (Vulkan, render distance 12, 10 s each; medians in ms):

| Window | Frames | Frame mean / median / p99 | Acquire | Submit | Present | Tick sync | CPU | GPU |
|---|---|---|---|---|---|---|---|---|
| 854×480 | 824 | 12.1 / 10.8 / 20.4 | 0.05 | 2.2 | 3.2 | 0.0 | 1.7 | 10.8 |
| 1920×1080 | 470 | 21.3 / 20.3 / 26.8 | 0.05 | 11.4 | 1.9 | 0.0 | 2.6 | 17.5 |
| 2560×1400 | 332 | 30.2 / 30.2 / 36.4 | 0.06 | 17.6 | 2.4 | 0.1 | 3.3 | 24.2 |

Findings:
- **The benchmark is GPU-bound.** GPU time per frame is very stable (p99 within 0.6 ms of the median) and the mean frame
  time is GPU time plus a gap that grows with the window's pixel count: 1.3 ms at 854×480, 3.8 ms at 1920×1080, 6 ms at
  2560×1400. A debug build with GPU timestamps converted to host time showed the GPU idle between two frames for a
  median 0.7 / 2.9 / 4.8 ms, about 1.3 ms per megapixel: the swapchain blit and the X server's copy of the window run
  there, outside the measured span (inference: the two copies, not measured separately). CPU work is 2-4 ms.
- **The histogram is quantised in ~5 ms steps, not 10**: peaks at 4-5, 9-10, 15 and 20 ms (854×480), 14, 19-20 and
  25 ms (1920×1080), 24, 30 and 35 ms (2560×1400). Individual frames alternate between these values; their mean is the
  GPU-bound value above, so the steps cost little throughput. The median just lands on one of the peaks.
- **Which call sets the steps:** `submit` wakes 0.4-1.3 ms after the GPU finished the previous frame (no quantisation
  there). The ~5 ms values come from `present` and `acquire`: long presents (> 2 ms) return at about 3-4 or 8-9 ms into
  the GPU frame that is running (854×480), at 4-5 or 10 ms (1920×1080); long acquires return 1 ms (854×480), 3 ms or
  5 ms (larger windows) after a GPU frame ends. There is no fixed wall-clock grid (no period between 2 and 12 ms fits the
  wait ends). The game's own code adds nothing here: `VulkanGpuSurface.present` is one `vkQueuePresentKHR`,
  `acquireNextTexture` one `vkAcquireNextImageKHR` (timeout 5 s), `submit` one `vkQueueSubmit2` plus `vkWaitSemaphores`
  on the timeline semaphore of the previous frame. Inference, not verified (tracing the X server and the render thread
  needs root): Mesa's X11 WSI `present` and `acquire` wait for the X server, whose copy of the window needs the GPU
  while the game's frame occupies it, so the X server gets its turn only at GPU time-slice boundaries (~4-5 ms apart)
  or at the end of the game's frame.
- **Verified with `strace` and kernel stacks (2026-11-30, `static` at 1920×1080):** the stall is lock contention in
  the nouveau kernel driver between the X server and the game.
  - Xorg spent 7.1 s of 8 s in the `DRM_IOCTL_NOUVEAU_GEM_PUSHBUF` ioctl, about 4.2 ms per call and about 7 calls per
    game frame. Its kernel stack there: `nouveau_gem_ioctl_pushbuf → validate_list → nouveau_fence_sync →
    dma_fence_wait_timeout`. It waits for a GPU fence while it validates the buffers of its copy of the window.
  - The game's render thread was in `nouveau_exec_ioctl_exec → nouveau_exec_job_submit → drm_gpuvm_exec_lock →
    drm_exec_lock_contended` in 27% of the samples, and its `DRM_IOCTL_NOUVEAU_EXEC` calls took up to 4.88 ms.
  - Reading of the two stacks (not traced lock by lock): Xorg sleeps on the fence with the lock of the shared window
    image held, and the game's next job submission needs that lock.
- **Remedy: the headless swapchain.** With `MESA_VK_WSI_HEADLESS_SWAPCHAIN=1` Mesa renders the swapchain images
  but does not hand them to the X server. Same benchmark: 548 frames instead of 477, mean 18.3 ms instead of 21.0,
  p99 19.1 ms instead of 25.1, every frame between 17 and 19 ms; frame time equals GPU time (17.5 ms). The regression
  screenshots are unchanged (all 13 scenes on both draw paths: 0.000% differing pixels), because they are read from
  the game's render target. `run-tests.sh` therefore sets this variable for every launch; `--present-x11` turns it
  off (`run.json`: `present` is `headless` or `x11`). With the default nothing is visible on the monitor, and the X
  presentation path is not part of the measurement.
- **2560×1440 (the full X screen) hangs on nouveau:** the window then covers the whole screen, and the run hung in
  `vkAcquireNextImageKHR` while the kernel logged `disp: chid 1 ... reason 5 [INVALID_STATE]` and `drm: base-0: timeout`
  (display base channel, i.e. a page flip; inference: Xorg flips full-screen windows instead of copying them). Use at
  most 2560×1400 until this is understood.

## Planned work (not implemented yet)

### GPU-heavy scenarios

Opt-in benchmark scenarios (`--only <name>`; they never run by default, because loading render distance 32 alone
takes about 80 s on this GPU). Default window 1920×1080; `--window 2560x1400` is the largest that works (a window
of the full 2560×1440 hangs the GPU, see `MAX_WINDOW_HEIGHT` in `run-tests.sh`).

| Scenario | Camera | Render distance |
|---|---|---|
| `static_rd16`, `static_rd24`, `static_rd32` | The `static` view | 16, 24, 32 |
| `fly_rd24` | The `fly` path | 24 |
| `jungle_rd16` | One full turn above the jungle canopy | 16 |
| `ocean_rd16` | Fixed view over the deep ocean | 16 |

First numbers (2026-11-30, Vulkan, `VK_MULTIDRAW`, 20 s each, one run, so no spread yet), mean frame time / FPS /
median GPU time:

| Scenario | 1920×1080 | 2560×1400 |
|---|---|---|
| `static_rd32` | 161.5 ms / 6.2 / 157.5 ms | 184.4 ms / 5.4 / 178.5 ms |
| `fly_rd24` | 38.4 ms / 26.1 / 34.3 ms | 55.1 ms / 18.2 / 51.7 ms |
| `jungle_rd16` | 40.6 ms / 24.6 / 37.3 ms | 68.3 ms / 14.6 / 62.7 ms |
| `ocean_rd16` | 33.3 ms / 30.0 / 29.8 ms | 32.6 ms / 30.7 / 26.8 ms |

All are GPU-bound (CPU 3–8 ms per frame). `ocean_rd16` does not get slower with the larger window; why is not
known.
