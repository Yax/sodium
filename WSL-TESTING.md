# Running the 26.4-pre-2 client in WSL for automated testing

> The game test described here (`sodium-test`, `SodiumClientGameTest`, `tools/gametest-compare/`) was replaced by the
> `sodium-testenv` harness (`testenv/README.md`). This file is kept as a record of the WSL investigation.

Investigation date: 2026-11-29. Machine: WSL2, Ubuntu 24.04.5, kernel 6.18.58.1-microsoft-standard-WSL2.

Labels used below:

- **[verified]**: checked on this machine with read-only commands, or read in the decompiled 26.4-pre-2 sources or
  in jars in the Gradle cache.
- **[docs]**: taken from documentation or public reports. Not checked here.
- **[unverified]**: my inference. Nobody has run it yet.

Minecraft was not started and `./gradlew` was not run during this investigation.

## What the first runs showed (added later, same day)

The client and the game tests were run after this report was written. The commands are in `CLAUDE.md`. Results:

- The game test setup from this report works. The `gametest` source set needs the common and API configurations on its
  compile and runtime classpaths.
- With the default environment, the game runs on llvmpipe (OpenGL 4.5, software). All scenes of the test complete and
  the game exits with code 0. Use this for screenshots: `LIBGL_ALWAYS_SOFTWARE=1`.
- With `GALLIUM_DRIVER=d3d12`, the game runs on the RTX 3090 (OpenGL 4.6). SDL uses the x11 video driver. Two faults
  occur, with and without Sodium:
  - The driver often stops with `D3D12: Removing Device` in larger scenes or when resources are created again.
  - The JVM crashes with SIGSEGV in `libc` after `Stopping!`, when the game has already finished.
- Each of these crashes made the WSL crash handler write a core dump. The game test run now sets
  `-XX:-CreateCoredumpOnCrash`. Also run `ulimit -c 0` in the shell.
- Xvfb does not work: the game fails with "Couldn't find matching GLX visual".
- Vulkan fails with "No Vulkan capable devices" and the game falls back to OpenGL, as predicted.
- Sodium for 26.3 with improved transparency on always stops the d3d12 driver. The port to 26.4 does not.

## Verdict

- **The client should start here on OpenGL, with GPU acceleration.** This machine has WSLg running, `/dev/dxg`, and
  the Mesa 25.2.8 `d3d12` Gallium driver on an RTX 3090. The game needs OpenGL 3.3 core. Public reports say Mesa d3d12
  exposes GL 4.6 on NVIDIA under WSLg. I could not confirm the GL version here because `glxinfo` is not installed.
- **The Vulkan backend will not get a GPU here.** The Dozen (`dzn`) Mesa Vulkan driver is not installed. Ubuntu's
  `mesa-vulkan-drivers` package has no `dzn_icd.json`. The only usable Vulkan device is lavapipe (CPU), and the game
  skips CPU devices unless `-Drenderpearl.vulkan.allowcpudevice` is set. With the default settings, the game tries
  Vulkan, fails, and falls back to OpenGL automatically.
- **Automation can go far, but only from inside the game.** Fabric's client game test API
  (`fabric-client-gametest-api-v1` 6.0.21) exists for 26.4 and is already in the Gradle cache. It creates worlds, runs
  commands, injects input without the OS, takes framebuffer screenshots, compares them, and exits with a status code.
  An agent can then read the PNGs and the logs. OS-level synthetic input and screen capture under WSLg are weak and
  should not be the main path.
- **What automation cannot replace.** A human still has to judge whether things look right, for example biome blend
  quality, fog smoothness, or water shading. The agent can catch crashes, mixin and shader errors, GL errors, black or
  garbage frames, and missing UI. It can also do screenshot diffs against a baseline that a human approved once.
  Results from Mesa d3d12 (GL on D3D12) are not proof for native NVIDIA, AMD, or Intel GL drivers. The Sodium Vulkan
  path (`VKDrawContext` and related classes) can only be tested here on lavapipe, which is very slow.

## Recommended setup

### Works today, with nothing to install

1. Build: `./gradlew :fabric:build`.
2. For manual play, run `./gradlew :fabric:runClient`. The window opens on the Windows desktop through WSLg.
3. Force the backend so that the result is deterministic and the logs stay clean. Add
   `--graphicsBackend opengl` to the program arguments (Main accepts `default`, `opengl`, `vulkan`). In the log, look
   for this line: `Using graphics backend ..., using drivers: ...`. The driver string must mention `D3D12` and
   NVIDIA. If it says `llvmpipe`, the run is in software.
4. For automation, add a client game test source set to the `fabric` module (see the Gradle snippet below). An agent
   runs `./gradlew :fabric:runClientGameTest`, waits for the exit code, and then reads these files:
   - `fabric/build/run/clientGameTest/screenshots/*.png` (the agent can view these images directly)
   - `fabric/build/run/clientGameTest/logs/latest.log`
   - `fabric/build/run/clientGameTest/crash-reports/`

   The game window opens on the Windows desktop during the run. It does not need focus, because test input is
   injected through mixins and not through the OS.

### Needs installing

Diagnostics. Strongly recommended before the first run:

```sh
sudo apt install mesa-utils vulkan-tools
```

This gives `glxinfo`, `eglinfo` (part of `mesa-utils` on 24.04), and `vulkaninfo`. Use these commands to confirm the
GL version and renderer:

```sh
glxinfo -B
eglinfo -B
vulkaninfo --summary
```

Off-screen runs (no window on the Windows desktop), and the CI-style Loom task:

```sh
sudo apt install xvfb
```

Optional OS-level tools, only if you want option (a) below:

```sh
sudo apt install xdotool x11-utils imagemagick ffmpeg
```

`x11-utils` provides `xwd` and `xprop`, and `imagemagick` provides `import`.

## Gradle wiring for client game tests (not applied)

These are Loom 1.18.2 API facts **[verified in the Loom jar]**:

- `fabricApi.configureTests { ... }` exists.
- `GameTestSettings` has these properties: `createSourceSet`, `modId`, `enableGameTests`,
  `enableClientGameTests`, `eula`, `clearRunDirectory`, `username`.
- The setting creates a `clientGameTest` run with `-Dfabric.client.gametest` and
  `-Dfabric.client.gametest.testModResourcesPath`, in the run directory `build/run/clientGameTest`.
- `ClientProductionRunTask` has a `useXVFB` property, which wraps the game in `xvfb-run -a`.

Sketch for `fabric/build.gradle.kts` **[unverified, not tried]**:

```kotlin
fabricApi {
    configureTests {
        createSourceSet = true
        modId = "sodium-test"
        enableGameTests = false        // server-side game tests are not needed
        enableClientGameTests = true
        eula = true
    }
}

dependencies {
    // Sodium embeds only selected Fabric API modules, so the test API must be added explicitly.
    "gametestImplementation"(fabricApi.module("fabric-client-gametest-api-v1", BuildConfig.FABRIC_API_VERSION))
    // Its fabric.mod.json depends on fabric-resource-loader-v1 (already embedded) and fabric-networking-api-v1.
    "gametestImplementation"(fabricApi.module("fabric-networking-api-v1", BuildConfig.FABRIC_API_VERSION))
}

loom {
    runs {
        named("clientGameTest") {
            programArgs("--graphicsBackend", "opengl", "--width", "1280", "--height", "720")
        }
    }
}
```

Then add these files:

- `fabric/src/gametest/resources/fabric.mod.json`, with the id `sodium-test` and a `fabric-client-gametest`
  entrypoint.
- `fabric/src/gametest/java/.../SodiumClientGameTest.java`, which implements
  `net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest`.

The source set classpath may need the same `commonJava` and `apiJava` configurations that `main` gets.
**[unverified]**

## How the client game test API maps to the checklist

API surface **[verified with javap on 6.0.21+fae1020b44]**:

- `ClientGameTestContext` provides `waitTick(s)`, `waitFor`, `waitForScreen`, `setScreen`, `clickScreenButton`,
  `takeScreenshot`, `assertScreenshotEquals`, `assertScreenshotContains`, `getInput`, `worldBuilder`,
  `restoreDefaultGameOptions`, `runOnClient`, and `computeOnClient`.
- `TestInput` provides keys, mouse, `lookAt(BlockPos)`, `typeChars`, and `resizeWindow`.
- `TestWorldBuilder.adjustSettings(WorldCreationUiState)` and `create()` return a singleplayer context, which has
  `getServer().runCommand(...)`.
- The mixin list targets the new SDL3 and renderpearl code (`SDLEventHandlerMixin`, `VulkanGpuSurfaceMixin`,
  `GlCommandEncoderMixin`, `NativeImageMixin`), so the API has been ported to this version.
- The runner fails if a test does not end on the title screen. Failures make the process exit non-zero. **[docs]**

| Checklist item | Can automate | How | What still needs a human |
|---|---|---|---|
| Startup, mixins, shaders | Yes, fully | Exit code; grep the log for `Mixin apply failed`, `InvalidInjectionException`, shader compile/link errors, `Failed to create backend`; check `crash-reports/` | Nothing |
| Settings screen | Mostly | `setScreen(() -> new VideoSettingsScreen(...))`, screenshot each page, `clickScreenButton` | Layout and look |
| F3 screen | Mostly | Toggle the debug overlay through options or `runOnClient`, screenshot, check the Sodium lines in the debug entry | Text correctness |
| Translucency, OIT on and off | Partly | Place water and stained glass with `/fill`, toggle the Sodium option through `runOnClient`, screenshot both, diff | Whether sorting artifacts are acceptable |
| Water and lava | Partly | `/fill` pools and flows, screenshot | Shading, flow direction, waterlogging look |
| Fog near render distance | Partly | Set the render distance option, fixed camera with `lookAt`, screenshot with improved fog on and off | Smoothness of the fog edge |
| Biome blending at borders | Partly | Fixed seed, or `/fillbiome` to build a border, `/tp`, screenshot, diff against a baseline | Blend quality |
| Nausea culling | Partly | `/effect give @s minecraft:nausea`, wait, screenshot; check that no chunks are missing | Visual judgment |
| Debug world | Yes for crash and no-crash, partly for visuals | `worldBuilder().adjustSettings(...)` with the debug preset, `/tp` along the grid, screenshots | Per-block model correctness |
| Performance | No (meaningless) | Mesa d3d12 FPS does not represent native drivers | Do it on Windows or native Linux |

## Options compared

### (a) WSLg window with OS screenshots and synthetic input

- **What it is.** Run `runClient` normally. Use `xdotool` to send keys, and `import -window` or `xwd` to grab the
  window.
- **Works only if SDL3 uses X11.** That means XWayland under WSLg. SDL3 prefers Wayland only when the compositor
  supports `wp_fifo_v1` **[docs]**. The WSLg Weston build here probably does not **[unverified]**. Force the driver
  with `SDL_VIDEO_DRIVER=x11`. The log prints `Created window using SDL video driver: ...` **[verified in source]**.
- **On Wayland, there is no path.** No screenshot tool works with WSLg Weston (`grim` needs wlr-screencopy). There is
  no input injection either. `ydotool` needs `/dev/uinput`, which here is root-only. Also, the WSLg compositor runs in
  its own system distro and reads input from RDP, not from this distro's evdev **[unverified, but very likely]**.
- **Known WSLg pitfalls [docs and community reports]:**
  - Relative mouse and pointer lock are unreliable, so camera control by mouse is flaky.
  - Fullscreen and focus behave oddly through RDP.
  - The XWayland log here shows `Failed to initialize glamor, falling back to sw`, so X11 presentation goes through
    CPU copies **[verified in /mnt/wslg/stderr.log]**. This lowers FPS but does not change the rendered image.
- **Verdict.** High flakiness and medium setup. It adds nothing that the game test API does not do better. Use it only
  to watch the window, not to drive it.

### (b) Virtual display (Xvfb or headless Weston)

- **Xvfb with llvmpipe.** This is the documented Fabric CI path (`useXVFB`, `xvfb-run -a`) **[docs, verified in
  Loom]**. It is deterministic and needs no window on the desktop, but rendering is on the CPU.
  - It is fine for crash and mixin checks, and for "renders something" checks.
  - It is slow on 16 threads but usable at a small resolution.
  - It does not represent GPU driver behavior.
- **Xvfb with the d3d12 driver.** Mesa can render on the GPU with d3d12 through the software winsys and copy to
  Xvfb. Try it with `GALLIUM_DRIVER=d3d12 xvfb-run -a glxinfo -B`. **[unverified]** If it works, this is the best
  headless option.
- **Headless Weston.** `weston --backend=headless` is not installed and is not needed. Xvfb is simpler.
- **Verdict.** Low setup (`sudo apt install xvfb`) and low flakiness. Same coverage as (c), because (c) runs inside
  it.

### (c) In-game automation (recommended)

- **Fabric client game tests.** See the table above. They are available for 26.4: fabric-api `0.167.1+26.4` is in
  the cache with `fabric-client-gametest-api-v1` 6.0.21 **[verified]**. The module is marked `experimental` in its
  `fabric.mod.json`.
- **Vanilla quick play is the cheap alternative.** `--quickPlaySingleplayer <worldId>` opens an existing save
  directly. The world must already exist in the run directory's `saves/`. A blank ID shows an error screen
  **[verified in QuickPlay.java]**. Combine it with `--quickPlayPath <file>`, `--width` and `--height`, and
  `--graphicsBackend opengl`. Without a test mod, nothing takes screenshots or quits the game, so the agent has to kill
  the process after a timeout and only gets the logs.
- **A custom test-only mod or mixin.** This is possible, but it duplicates what the Fabric API already provides. Use
  it only if the game test API breaks on a later pre-release.
- **No vanilla client game-test or headless facility.** The vanilla `gametest` framework is server-side only. The
  client has only `TestInstanceBlockEditScreen` and `GameTestBlockHighlightRenderer` **[verified in source]**. No
  headless or offscreen client mode exists.
- **Note on a system property.** The Fabric docs mention `-Dfabric.client.gametest.disableNetworkSynchronizer=true`
  for CI. The 6.0.21 jar only reads these properties: `fabric.client.gametest`, `.modid`, `.testModResourcesPath`,
  and `.disableJoinAsyncStackTraces` **[verified]**. The documented property may not apply to this version.
- **Verdict.** Medium setup (a Gradle block, a source set, and one test class). Low flakiness, because ticks are
  deterministic and input does not go through the OS. Best coverage.

### (d) Run the client on Windows

- Native NVIDIA GL and Vulkan drivers are the only way to test real driver behavior, the Vulkan path, and
  performance.
- **Hard to drive from this shell.**
  - `automount` is disabled in `/etc/wsl.conf`, so `/mnt/c` holds only two read-only bind mounts.
  - `appendWindowsPath=false`, so `cmd.exe` and `powershell.exe` are not on PATH.
  - Interop itself is enabled (`/proc/sys/fs/binfmt_misc/WSLInterop`).
- To use it, someone would need a Windows JDK 25, a launcher (Prism, or the vanilla launcher with Fabric), and a copy
  of `build/mods/sodium-fabric-*.jar` in its `mods` folder. Results come back through `\\wsl$`.
- **Verdict.** High setup for an agent. Best fidelity. Keep it as the final manual check before you trust a port.

## Evidence: what this machine has

| Item | State | Source |
|---|---|---|
| WSLg | 1.0.79 running. `DISPLAY=:0`, `WAYLAND_DISPLAY=wayland-0`, `XDG_RUNTIME_DIR=/run/user/1000` (`wayland-0` is a symlink into `/mnt/wslg/runtime-dir`), `/mnt/wslg/.X11-unix/X0` exists | verified |
| WSLg internals | Weston (RDP backend), XWayland with glamor failed so software presentation, WSLg's own Mesa 23.1 | verified (`versions.txt`, `stderr.log`) |
| GPU passthrough | `/dev/dxg` (mode 0666), `/dev/dri/card0`, `/dev/dri/renderD128`. `/usr/lib/wsl/lib` has `libd3d12.so`, `libdxcore.so`, NVIDIA user-mode libraries. `nvidia-smi`: RTX 3090, 24 GB, driver 617.42 | verified |
| Adapter selection | CPU is an i7-11700KF (no iGPU), so the 3090 is the only adapter and `MESA_D3D12_DEFAULT_ADAPTER_NAME` should not be needed | verified (CPU), inference (selection) |
| dmesg | `dxgkio_query_adapter_info: Ioctl failed: -2` at boot. This is common and usually harmless | verified (message), docs (harmless) |
| Distro Mesa | 25.2.8 (`libgl1-mesa-dri`, `libegl-mesa0`, `libglx-mesa0`, `mesa-libgallium`). `d3d12_dri.so` is present | verified |
| OpenGL version | Unknown. Expected 4.6 core through d3d12 | docs. `glxinfo` is missing |
| Vulkan | `libvulkan1` 1.3.275. ICDs in `/usr/share/vulkan/icd.d`: lvp, intel, radeon, nouveau, and others. **No dzn** | verified |
| User groups | yacine is not in `video` or `render`. `/dev/dri/*` is root:video/render 0660. The d3d12 driver uses `/dev/dxg` (0666), so this should not matter | verified (permissions), unverified (impact) |
| Audio | `PULSE_SERVER=unix:/mnt/wslg/PulseServer`, `libpulse0` and `libasound2t64` installed. OpenAL Soft should find Pulse. No `pactl` or `aplay` to test it | verified (sockets and libraries) |
| JDK | OpenJDK 25.0.5.1, **headless** package (`openjdk-25-jdk-headless`). LWJGL and SDL3 do not need AWT. | verified (package), unverified (impact) |
| LWJGL | 3.4.3 including `lwjgl-sdl`, `lwjgl-vulkan`, `lwjgl-opengl`, `lwjgl-vma` in the cache | verified |
| CPU, RAM, disk | 16 threads; 15 GiB RAM (about 10 GiB available) plus 4 GiB swap; 922 GB free | verified |
| Tools present | `java` only | verified |
| Tools missing | `glxinfo`, `eglinfo`, `vulkaninfo`, `xvfb-run`, `Xvfb`, `xdotool`, `ydotool`, `grim`, `scrot`, `import`/`convert`, `ffmpeg`, `weston`, `xwd`, `xprop`, `xrandr`, `wmctrl`, `pactl`, `aplay` | verified |
| uinput | `/dev/uinput` exists, root-only 0600 | verified |
| Windows drives | Not automounted (`[automount] enabled=false`) | verified |

The `fabric/run` directory does not exist yet, so the dev client has not been run in this checkout.

## Evidence: what 26.4-pre-2 requires (decompiled sources)

- **Backend choice.** This is in `PreferredGraphicsApi.getBackendsToTry()`:
  - `DEFAULT` and `VULKAN` try Vulkan, then GL.
  - `OPENGL` tries GL, then Vulkan.

  The `--graphicsBackend <default|opengl|vulkan>` launch argument overrides the in-game option. Failures are logged as
  `Failed to create backend ...`. If no backend works, the game shows a message box and throws `WindowInitFailed`.
  (`Minecraft.java` around line 470.)
- **OpenGL.** `GlBackend.createWindow` asks SDL for a GL **3.3 core, forward-compatible** context with an sRGB-capable
  framebuffer (SDL attributes 17/18/19/20/22).
- **Vulkan.**
  - The instance targets API 1.2.
  - A device must support 1.1 to be checked and 1.2 to be accepted. It must also have the required feature sets and a
    combined graphics/compute/present queue.
  - CPU devices are skipped unless the system property `renderpearl.vulkan.allowcpudevice` is set (any value).
  - Discrete GPUs are preferred. (`VulkanBackend.findPhysicalDevice` and `checkDeviceSuitability`.)
  - `--vulkanValidation` enables validation layers. The validation layers are not installed here; the package is
    `vulkan-validationlayers`.
- **Windowing.** SDL3 is used, and the game logs `Created window using SDL video driver: {}`. Minecraft sets no
  video-driver hint, so `SDL_VIDEO_DRIVER=x11|wayland` from the environment decides.
- **Other useful launch arguments.**
  - `--width` and `--height` (default 854x480).
  - `--fullscreen`.
  - `--quickPlaySingleplayer`, `--quickPlayMultiplayer`, `--quickPlayPath`.
  - `--checkGlErrors`, `--renderDebugLabels`, `--vulkanValidation`.
  - `--tracy` and `--jfrProfile`.

## Software rendering and what it means for results

- **llvmpipe (GL) and lavapipe (Vulkan) are conformant** and should render the same scenes. Mostly the same pixels,
  not bit-exact.
- **They are fine for:** crashes, mixin and injection failures, shader compile/link errors, missing geometry, wrong
  layers, broken UI, and rough translucency order.
- **They are not valid for:**
  - performance;
  - driver-specific bugs (precision, sync, persistent mapping, multidraw indirect behavior);
  - anything Sodium enables or disables per vendor through its workaround code.
- **Mesa d3d12 also counts as "another driver".** It translates GL to D3D12, so it has its own bugs and extension
  set. A d3d12 glitch that does not happen on Windows-native GL is not necessarily a Sodium bug.
- **lavapipe is the only way to run Sodium's Vulkan path here.** Use `--graphicsBackend vulkan
  -Drenderpearl.vulkan.allowcpudevice=1`. Expect single-digit FPS **[unverified]**. Use it for smoke tests only.

## Main unknowns (check first, in this order)

1. Real GL version and renderer under WSLg: `glxinfo -B` after `sudo apt install mesa-utils`.
2. Which SDL3 video driver the game picks under WSLg, and whether the GL context works on it. Read the log lines
   `Created window using SDL video driver` and `Using graphics backend`.
3. Whether the d3d12 driver works under Xvfb (GPU headless). Check with
   `GALLIUM_DRIVER=d3d12 xvfb-run -a glxinfo -B`. If it does not, Xvfb means llvmpipe.
4. Whether the Loom `configureTests` source set wires cleanly into Sodium's multi-configuration build (common, api,
   and boot are pulled in through custom configurations).
5. Whether `fabric-client-gametest-api-v1` 6.0.21 works with Sodium loaded (it mixes into `GlCommandEncoder` and
   `NativeImage`). Expect no conflict, but run it once to see.
6. Whether audio through the WSLg Pulse server causes startup delays or errors. If it does, set the master volume to
   0 in `options.txt`, or ignore the errors. They are not fatal.

## Sources

- Fabric automatic testing docs: https://docs.fabricmc.net/develop/automatic-testing
- SDL3 Wayland vs X11 default: https://discourse.libsdl.org/t/is-wayland-really-default/61737,
  https://wiki.libsdl.org/SDL3/SDL_HINT_VIDEO_DRIVER
- WSLg GPU selection: https://github.com/microsoft/wslg/wiki/GPU-selection-in-WSLg
- Missing dzn on Ubuntu 24.04 WSL (community report):
  https://forums.developer.nvidia.com/t/vulkan-fails-to-detect-nvidia-gpu-on-wsl2-ubuntu-24-04-dzn-driver-files-missing-tested-on-multiple-systems/342142
- d3d12 GL 4.6 under WSLg (community report): https://scaryrawr.github.io/linux/wsl2/windows/mesa/vgpu/2024/10/16/vGPU-Surface.html
