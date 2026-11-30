# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Sodium is a client-side rendering engine / optimization mod for Minecraft, shipped for both Fabric and NeoForge from one
codebase. Versions (Minecraft, NeoForge, Fabric Loader/API, mod version) are defined in
`buildSrc/src/main/kotlin/BuildConfig.kt`, not in `gradle.properties`.

**Contribution policy:** `CONTRIBUTING.md` states the upstream project does not accept pull requests containing *any*
AI-generated code. Keep this in mind before preparing changes intended for an upstream PR.

## Build

- `./gradlew build` — builds everything; release jars land in `build/mods/` (API jars in `build/api/`, `build/api-sources/`).
- `./gradlew :fabric:build` / `./gradlew :neoforge:build` — build a single loader.
- `./gradlew :fabric:runClient` / `./gradlew :neoforge:runClient` — launch a dev client.
- Requires JDK 25 (toolchain and `--release 25` in `multiloader-base.gradle.kts`; CI uses Temurin 25). The README's "OpenJDK 21" note is outdated.
- There is no test suite and no lint task; CI (`.github/workflows/build-pull-request.yml`) only runs `./gradlew build`.

## Running the client on this machine

This checkout is a private fork on a dedicated test machine with no keyboard. To run the client on its GPU, use the
scripts in `testenv/` (details in `testenv/README.md`):

- `testenv/x.sh start|stop|status|screenshot|env` — bare Xorg on display `:5`, console 3. Start it before a run and
  stop it afterwards; the user doesn't want X running permanently. The user's GNOME session stays logged in on
  console 2.
- `testenv/run-client.sh opengl|vulkan|default` — launches `:fabric:runClient` on that X server with the chosen API.
- GPU is a GT 730 on nouveau: OpenGL 4.3 and Vulkan 1.2 (NVK, `VK_EXT_multi_draw`). Don't rotate the screen during
  benchmarks.

## Module layout

Gradle subprojects: `common`, `frapi`, `fabric`, `neoforge`. Shared convention plugins live in `buildSrc`
(`multiloader-base`, `multiloader-platform`).

- **`common`** — almost all mod logic, compiled against vanilla Minecraft (via Loom). Its jar task is disabled; instead
  each source set is exported as Gradle configurations (`commonMainJava`, `commonApiJava`, `commonBootJava`, …) that
  the platform projects pull in and repackage. Source sets:
  - `main` — renderer, config, GUI, and the mixins (`net.caffeinemc.mods.sodium.mixin`).
  - `api` — the public API (`net.caffeinemc.mods.sodium.api`) published as the separate `-api` artifact. Treat it as a
    stable contract for other mods.
  - `boot` — pre-launch code (driver/OS checks, GPU vendor workarounds, native message boxes). Compiled only against
    LWJGL/JNA/slf4j: **it must not touch Minecraft classes**, because it runs before other mods can transform them.
  - `desktop` — `LaunchWarn`, the `Main-Class` shown when someone double-clicks the jar.
- **`frapi`** — Fabric Renderer API implementation, bundled into both loaders when `BuildConfig.SUPPORT_FRAPI` is true.
- **`fabric`** — Fabric entrypoints, platform service impls, Fabric-specific mixins; jars in common + frapi.
- **`neoforge`** — two parts: `src/main` is the `sodium-service` FML library jar (loads `boot` early), and `src/mod` is
  the actual mod, built by `modJar` and nested into the outer jar via jarJar.

## Platform abstraction

Common code reaches loader-specific behavior through interfaces in
`common/.../client/services/` (`PlatformBlockAccess`, `PlatformLevelAccess`, `PlatformModelAccess`,
`PlatformRuntimeInformation`, `PlatformMixinOverrides`, `FluidRendererFactory`, …), loaded with `java.util.ServiceLoader`
via `Services.load(...)`. Each loader registers its implementation in `META-INF/services/<interface FQCN>`
(`fabric/src/main/resources/...`, `neoforge/src/mod/resources/...`). Adding a new service means adding the interface in
common **and** a services file + implementation in every platform.

## Mixins

- Common mixins are listed in `common/src/main/resources/sodium-common.mixins.json`; each loader has its own
  `sodium-<loader>.mixins.json`. Packages: `core` (required), `features.*` (optional patch sets), `workarounds.*`.
- `SodiumMixinPlugin` gates every mixin through `MixinConfig`, which users/mods can override via
  `config/sodium-mixins.properties`. **Every new mixin package must have a matching `addMixinRule(...)` entry in
  `client/data/config/MixinConfig.java`** (rules are per package, not per class). Mixins should be grouped into
  self-contained patch sets so they can be disabled independently; anything that can't be isolated goes in `core`.
- Access widening: `sodium-common.accesswidener`, `sodium-fabric.accesswidener`, `sodium-frapi.accesswidener`, and
  NeoForge's `src/mod/resources/META-INF/accesstransformer.cfg` — keep them in sync when widening something used from common.

## Renderer architecture (common/.../client/render)

- `SodiumWorldRenderer` replaces vanilla terrain rendering and owns the `RenderSectionManager`.
- `chunk/` — section (16³) management: `occlusion/` does async graph-based visibility culling, `compile/` builds meshes
  on worker threads (`executor`, `tasks`, `pipeline`), `region/` packs sections into shared GPU buffers,
  `translucent_sorting/` handles translucent geometry sorting, and `DefaultChunkRenderer` issues the draw calls.
- `gpu/` wraps OpenGL objects; terrain shaders are in `common/src/main/resources/assets/sodium/shaders/`
  (`blocks/` + `include/` GLSL).
- `immediate/`, `model/`, `vertex/` — optimized replacements for vanilla immediate-mode, model and vertex-format paths.

## Code style (from CONTRIBUTING.md)

- Google Java style with: 4-space indent, 120-column limit, always qualify fields/methods with `this.`.
- Avoid more than ~3 levels of nesting; move rarely-taken branches into separate methods.
- Unsafe/off-heap code: document invariants on public methods, guard checks behind a `private static final boolean CHECKS`,
  and name raw pointer variables with `p` prefixes plus a type comment, e.g. `long pValue; // int*`, `long ppStrings; // char**`.

## Releases

- `CHANGELOG.md`: only text below the `----------` line is published; `[ReleaseTag]()`, `[MCVersion]()`,
  `[SodiumVersion]()` are substituted at publish time.
- Bump the version by editing `MOD_VERSION` in `BuildConfig.kt`. Publishing (`-Pbuild.release`) is done only by the CI
  workflow.
