# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Sodium is a client-side rendering engine and optimization mod for Minecraft, shipped for both Fabric and NeoForge from one
codebase. Target versions (Minecraft, NeoForge, Fabric Loader/API) and the mod version are set in
`buildSrc/src/main/kotlin/BuildConfig.kt`, not in `gradle.properties`.

**This is a personal fork, not intended for upstream contribution.** Its purpose is to run Sodium on the newest
Minecraft pre-releases (currently targeting **26.4-pre-2**), ahead of official upstream support. Porting work means
updating `BuildConfig.kt` versions and fixing mixins, access wideners, and code broken by Minecraft changes.

The port to 26.4-pre-2 is done. `PORT-26.4-pre-2.md` records what changed in Minecraft, what is still open, and how to
install the jar on Windows. `WSL-TESTING.md` records how the client behaves in WSL. FRAPI is switched off
(`SUPPORT_FRAPI = false`) because Fabric has not ported `fabric-renderer-api-v1` to 26.4.

**Only the Fabric loader is maintained in this fork.** Build and test with `:fabric:` tasks. Don't port the `neoforge`
module unless asked; it is expected to stay broken on new Minecraft versions.

## Decompiled Minecraft sources

To read decompiled Minecraft code, use Vineflower. Loom's `./gradlew :fabric:genSources` decompiles with Vineflower by
default and puts the sources jar in the Gradle/Loom cache. If a standalone Vineflower is needed, ask the user to
install it (see "Missing tools").

## Missing tools

If a tool or dependency you need is not installed (JDK, Gradle distribution, CLI tools, etc.), **stop and ask the user**
to install it, suggesting the command. Do not work around it: no uvx/pipx/pip/npx/docker, no downloaded binaries, no
alternative tools picked to dodge the gap. Note that running `./gradlew` can itself download things (Gradle
distribution, Minecraft, mappings, dependencies). Ask before running it when that is likely, e.g. after a version bump.

If Python is needed (helper scripts, analysis), use `uv` with a `pyproject.toml` to declare dependencies. Don't use
bare `pip`, `pipx`, or ad-hoc virtualenvs.

## Commands

- Build (fork default): `./gradlew :fabric:build` → jar in `build/mods/`
- Build everything (upstream): `./gradlew build` → jars go to `build/mods/` (API jars to `build/api/` and `build/api-sources/`)
- Build NeoForge only: `./gradlew :neoforge:build`
- Run the client in dev: `./gradlew :fabric:runClient`
- Requires JDK 25 (toolchain and `--release 25` set in `buildSrc/src/main/kotlin/multiloader-base.gradle.kts`; CI uses
  Temurin 25 — the README's "OpenJDK 21" is out of date).

There is no test suite and no lint task; a successful build (compilation + mixin/access-widener validation) is the check
upstream CI runs on every push and PR. In this fork, `./gradlew :fabric:build` is the check.

## Running the client on this machine

This checkout is a private fork on a dedicated test machine with no keyboard. To run the client on its GPU, use the
scripts in `testenv/` (details in `testenv/README.md`):

- `testenv/x.sh start|stop|status|screenshot|env` — bare Xorg on display `:5`, console 3. Start it before a run and
  stop it afterwards; the user doesn't want X running permanently. The user's GNOME session stays logged in on
  console 2.
- `testenv/run-client.sh opengl|vulkan|default` — launches `:fabric:runClient` on that X server with the chosen API.
- GPU is a GT 730 on nouveau: OpenGL 4.3 and Vulkan 1.2 (NVK, `VK_EXT_multi_draw`). Don't rotate the screen during
  benchmarks.

## Client game tests (fork only)

`fabric/src/gametest` is the test mod `sodium-testenv` (package `net.caffeinemc.mods.sodium.testenv`): regression
scenes with reference screenshots, benchmarks and an endurance run. `testenv/run-tests.sh` builds it, runs it on the
GPU and writes a report; `testenv/README.md` and `testenv/DESIGN.md` describe it. Test builds pass `-Psodium.noFrapi`.

Tests run only on the fixed pre-generated world (`testenv/make-world.sh`, `testenv/world.manifest`); never add a test
that generates terrain. The older game test (`net.caffeinemc.mods.sodium.test`, `tools/gametest-compare/`) was removed
after its checks moved into testenv scenes; `WSL-TESTING.md` still describes it as it was. Notes that still apply:

- A render distance set from the test must be followed by `options.broadcastOptions()`, or the server keeps sending
  chunks for the old distance.
- In WSL, set `LIBGL_ALWAYS_SOFTWARE=1` for screenshot runs. The GPU driver (`GALLIUM_DRIVER=d3d12`) is faster, but
  with it the game often dies with `D3D12: Removing Device` in the larger scenes and crashes on exit (also without
  Sodium). See `WSL-TESTING.md`.

## Module layout

Gradle subprojects (`settings.gradle.kts`): `common`, `frapi`, `fabric`, `neoforge`. Shared build logic lives in
`buildSrc` (`multiloader-base`, `multiloader-platform` plugins).

- **common** — almost all code. Built with Fabric Loom against vanilla Minecraft; its own jar is disabled. It has four
  source sets that are exported as separate Gradle configurations (`commonMainJava`, `commonApiJava`, `commonBootJava`,
  `commonDesktopJava`, plus `*Resources`/`*Sources`) which the loader projects pull in and repackage:
  - `main` — the mod itself (`client/` and `mixin/`).
  - `api` — the public API (`net.caffeinemc.mods.sodium.api`), published as a separate `-api` artifact.
  - `boot` — pre-launch code (compatibility checks, driver workarounds, native message boxes, console). It must not
    touch Minecraft classes, because other mods have not applied their transformations yet; its classpath only contains
    LWJGL/JNA/slf4j for this reason.
  - `desktop` — `LaunchWarn`, the entry point shown when someone double-clicks the jar.
- **frapi** — Fabric Rendering API (FRAPI) implementation, included in both loaders when `BuildConfig.SUPPORT_FRAPI` is
  true.
- **fabric** — Fabric entry points, platform service implementations, and Fabric-only mixins. Embeds the required Fabric
  API modules via `include`.
- **neoforge** — two source sets: `main` is the early-loading `sodium-service` (FML `LIBRARY` jar containing `boot`
  code), and `mod` is the actual mod, which is built into `modJar` and jar-in-jar'd into the service jar.

## Platform abstraction

Common code reaches loader-specific behavior through interfaces in
`common/src/main/java/net/caffeinemc/mods/sodium/client/services/` (`PlatformRuntimeInformation`, `PlatformLevelAccess`,
`PlatformBlockAccess`, `PlatformModelAccess`, `PlatformLevelRenderHooks`, `PlatformMixinOverrides`,
`FluidRendererFactory`, ...). Each is loaded via `java.util.ServiceLoader` (`Services.load`) and implemented once per
loader, registered in `fabric/src/main/resources/META-INF/services/` and `neoforge/src/mod/resources/META-INF/services/`.
A new service interface needs an implementation and a services file in **both** loaders.

Access wideners: `common/src/main/resources/sodium-common.accesswidener`, `frapi/.../sodium-frapi.accesswidener`,
`fabric/.../sodium-fabric.accesswidener`; NeoForge uses `neoforge/src/mod/resources/META-INF/accesstransformer.cfg`
(validated at build time). Widening something in common usually requires the matching NeoForge AT entry.

## Mixins

Mixins live under `net.caffeinemc.mods.sodium.mixin` in `core` (always required), `features.*` (optional patch sets),
and `workarounds.*`, registered in `common/src/main/resources/sodium-common.mixins.json` (loaders have their own mixin
configs for platform-specific ones). Each package is a toggleable rule in
`client/data/config/MixinConfig.java`, which users and other mods can disable. When adding a mixin package not covered
by an existing rule, add a rule there. Mixins should be self-contained patch sets; if one can't be isolated, put it in
`core`.

## Rendering architecture (common/src/main/java/net/caffeinemc/mods/sodium/client)

- `render/SodiumWorldRenderer` replaces vanilla terrain rendering; `render/chunk/RenderSectionManager` owns section
  state, visibility (`occlusion/`), async meshing (`compile/`, `async/`), region-based GPU storage (`region/`), and
  translucency sorting (`translucent_sorting/`).
- `gpu/` is Sodium's own GPU abstraction (device/backend, arenas, staging buffers) on top of Minecraft's.
- `model/` handles quad, light, and color pipelines used during meshing; `world/cloned` holds thread-safe level snapshots
  that meshing tasks read from.
- `gui/` and `config/` implement the video settings screen and the config API.
- GLSL shaders are in `common/src/main/resources/assets/sodium/shaders/`.

## Code style (from CONTRIBUTING.md / .editorconfig)

- Google Java style with 4-space indentation, 120-column limit.
- Qualify field and method access with `this.`.
- Avoid more than ~3 levels of nesting; move rarely-taken branches into separate methods.
- Unsafe/native code: document the invariants of public unsafe methods, guard checks behind a
  `private static final boolean CHECKS` flag, and name raw pointers with type prefixes plus a comment
  (`long pValue; // int*`, `long ppStrings; // char**`).

## Releases

`CHANGELOG.md`: only the text below the `----------` line is published; `[ReleaseTag]()`, `[MCVersion]()`, and
`[SodiumVersion]()` are substituted at publish time. Publishing to Modrinth/CurseForge/GitHub happens only through CI
(`-Pbuild.release`); local builds get a `-SNAPSHOT...-local` version. Bump the version by editing `MOD_VERSION` in
`BuildConfig.kt`.
