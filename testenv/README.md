# Test environment: running the client on this machine

These scripts run the Minecraft client on the machine's real GPU without anyone at the keyboard, for automated
performance, stability and regression testing. The X server is started and stopped by hand (or by a test run); it is
not a permanent service.

## The machine

| | |
|---|---|
| OS | Ubuntu 26.04, GNOME desktop (Wayland) on console 2 |
| CPU / RAM | Intel i5-10600KF (no integrated GPU), 30 GB |
| GPU | NVIDIA GeForce GT 730 (GK208B, Kepler), open-source `nouveau` kernel driver |
| OpenGL | 4.3 core, Mesa nouveau. Sodium officially asks for 4.5, but the client starts. |
| Vulkan | 1.2, Mesa NVK, with `VK_EXT_multi_draw`, so Sodium uses its `VK_MULTIDRAW` path |
| Monitor | 2560×1440 on HDMI-1, used unrotated |

NVIDIA's proprietary driver for this card (470 series) is not available on Ubuntu 26.04.

### Required packages

```
sudo apt install openjdk-25-jdk xserver-xorg-core xinit x11-xserver-utils mesa-utils vulkan-tools
```

`python3-pil` is also used for screenshots; it is already installed.

The scripts use `sudo` to start Xorg and to switch consoles. The account currently has passwordless sudo. If that
changes, `x.sh start` asks for the password before starting anything.

## How it works

`x.sh start` runs a bare Xorg server (no desktop, no window manager) on display `:5`, on console 3:

- **Display `:5`** is used because GNOME's Xwayland already uses `:0` and `:1`.
- **Console 3**: only one console drives the monitor at a time. The script switches the monitor to console 3 with
  `chvt`, because Xorg does not do it by itself here. Your GNOME session stays logged in on console 2 and comes back
  when X stops.
- **No blanking**: screen saver and monitor power saving are turned off, so long test runs aren't interrupted.
- **Blue background**: a blue screen means X is running with no game window open. A black screen means something is
  wrong.
- **Safety timeout**: the server stops by itself after 2 hours (`X_TIMEOUT`, in seconds; `0` disables it).
- **Files**: the access cookie, the Xorg log and screenshots are kept in `$XDG_RUNTIME_DIR/sodium-x/`
  (`/run/user/1000/sodium-x/`).

## Commands

```
testenv/x.sh start                  # start X and switch the monitor to it
testenv/x.sh status                 # running? which console? resolution, blanking state
testenv/x.sh screenshot [FILE.png]  # capture the whole X screen
testenv/x.sh stop                   # stop X (this also ends any game running on it) and switch back

eval "$(testenv/x.sh env)"          # set DISPLAY/XAUTHORITY to run your own X programs on it

testenv/run-client.sh opengl        # launch the Fabric dev client on the X server
testenv/run-client.sh vulkan
testenv/run-client.sh default       # let the game pick
```

`run-client.sh` sets `preferredGraphicsBackend` in `fabric/run/options.txt` (values `"opengl"`, `"vulkan"`,
`"default"`), turns off the first-launch accessibility screen and pause-on-focus-loss, and runs
`./gradlew :fabric:runClient`. Extra arguments are passed to Gradle. Stop the game by stopping X, or by killing its
Java process.

## Running the tests

`run-tests.sh` builds the Fabric test mod (`fabric/src/gametest/`, without FRAPI), starts X if needed, runs the client
game tests, stops X again and writes a report. It takes several minutes per launch; nothing else may use the GPU
meanwhile.

```
testenv/run-tests.sh                              # quick: screenshots + 3 benchmark runs, Vulkan, auto draw path
testenv/run-tests.sh --baseline dev               # also run 'dev' (alternating) and compare performance
testenv/run-tests.sh --full --baseline HEAD~1     # + 30 min endurance, 60 s benchmarks, 5 runs
testenv/run-tests.sh --api vulkan,opengl --draw-backend auto,vk_indirect
testenv/run-tests.sh --update-references          # accept the current screenshots as references
testenv/run-tests.sh --only fluids                # one regression scene
testenv/run-tests.sh --only static --benchmark-seconds 10   # one benchmark scenario, one launch: about 1 minute
testenv/run-tests.sh --only static --window 1920x1080       # benchmark at a larger window (render size)
testenv/run-tests.sh --only static_rd32,fly_rd24 --window 2560x1400   # GPU-heavy scenarios (opt-in)
testenv/report.py testenv/results/<dir>           # re-judge an existing results directory
```

### The test world

Tests never generate terrain. They run on one pre-generated world, kept outside git in
`~/sodium-testenv-worlds/<mcVersion>-v<N>/` (about 610 MB; `TESTENV_WORLD_ROOT` changes the location). The committed
`testenv/world.manifest` lists the SHA-256 of every file of it. `run-tests.sh` checks the world before every run and
refuses to start if it is missing or different; each launch gets its own copy, and the report fails a launch that
generated a chunk.

```
testenv/make-world.sh           # generate the world (about 6 minutes, no GPU); refuses if it already exists
testenv/make-world.sh --force   # replace it: commit the new manifest, then run --update-references
```

`make-world.sh` runs the plain Minecraft server and types `/forceload` and two data pack functions
(`testenv/world-datapack/`) on its console. Keep a backup of the world: a regenerated one may differ in details, and
then the reference screenshots must be accepted again.

Results are in `testenv/results/<time>-<sha>/` (git-ignored). Start with `summary.md`: the verdict is on top, then
failures, then tables for launches, screenshots (with links to diff images in `diffs/`), performance and endurance.
Each launch's files (game output, `gradle.log`, `latest.log`, crash reports) are in
`current|baseline/<api>-<draw>/run-<n>/`. Exit code: 0 passed, 1 a failure or regression, 2 the harness itself failed.

- A screenshot fails if more than 0.5% of its pixels differ from `testenv/references/` by more than 16 in a channel.
  New scenes are reported as `new`; accept them with `--update-references` and commit the PNGs.
  The references were made on Minecraft 26.4-pre-2 from the fixed world `26.4-pre-2-v1`.
- Performance is only judged against `--baseline`, with at least 3 runs per side: a frame time change must be larger
  than both the baseline's own run-to-run spread and 3% (median) or 5% (p99).
- The baseline is built in `testenv/.work/baseline/` (kept between runs). If it has no test mod, the current one is
  copied in; `summary.md` says so.
- The working tree is copied to `testenv/.work/current/` at the start and built and launched from there, so you can keep
  editing while a run is in progress; the edits are not part of that run.
- `--only` takes scene names, scenario names, `endurance`, `regression` or `benchmark` (`--help` lists them). Only
  what ran is judged; repeats default to 1.
- By default the frames are not shown on the monitor (Mesa's headless swapchain): on nouveau the X server's copy of
  the window stalls the game in steps of about 5 ms, which made the frame times noisy. `--present-x11` shows them.
- `--window WxH` sets the render size of the benchmarks and endurance (at most 2560×1400; the full 2560×1440 hangs the GPU). Regression screenshots
  always use 854×480, so the references stay valid.

Rules, file formats and thresholds: [DESIGN.md](DESIGN.md).

## Things to know

- **The game window is centered.** With no window manager, the client opens its default 854×480 window in the middle
  of the screen; the test mod resizes it (see `--window`). Windows cannot be moved: `xdotool` and `python3-xlib` are
  not installed.
- **No rotation.** Rotating with `xrandr --rotate` makes Xorg's `modesetting` driver copy every frame into a rotated
  buffer, which costs GPU time on this slow card and makes benchmark numbers less comparable. If you want it
  temporarily for watching: `eval "$(testenv/x.sh env)"; xrandr --output HDMI-1 --rotate right` (`normal` to undo).
  Don't benchmark while rotated.
- **Sodium's NVIDIA workarounds.** Sodium applies its NVIDIA workarounds (`NVIDIA_THREADED_OPTIMIZATIONS_BROKEN`,
  `NO_ERROR_CONTEXT_UNSUPPORTED`) even though this is nouveau, not NVIDIA's driver. Harmless so far, but it changes the
  GL context setup.
- **GPU clock speeds.** nouveau normally keeps this card at low clock speeds. Numbers from it are only meaningful for
  before/after comparisons on this machine.
- **Driver hangs.** nouveau can occasionally hang on Kepler under heavy load. If the screen freezes, run
  `testenv/x.sh stop` over SSH. If that doesn't help, reboot.

## Recovery without a keyboard

From any shell on the machine (SSH or Claude Code):

```
testenv/x.sh stop        # normal way back to the GNOME session
sudo chvt 2              # switch the monitor to GNOME manually
sudo pkill -x Xorg       # if the lock file is gone but Xorg is still running
```
