# Porting Sodium (Fabric) from 26.3 to 26.4-pre-2: findings

## Status (2026-11-29): port done

The port described below is finished and is on the branch `port/26.4-pre-2`. Sections 1 to 6 are the plan as it was
written before the work started. They are kept as the record of what changed in Minecraft and why.

What was checked:

- `./gradlew :fabric:build` passes.
- The client game test (see `CLAUDE.md`) ran on the port, on vanilla 26.4-pre-2, and on Sodium for 26.3. The port
  matches vanilla 26.4-pre-2 in every scene. It matches Sodium for 26.3 in every scene except the biome border, which
  Mojang changed (section 3.3).
- The benchmark of the same test shows no slowdown against Sodium for 26.3: about 770 ms against about 880 ms of
  meshing CPU time for a full rebuild of 621 visible chunks, and about 143 fps for both. The spread between runs is
  about 15%. This is one ocean scene on the WSL GPU driver, so it only rules out a large regression.
- The jar was installed on Windows with the Mojang launcher and the game works.

What differs from the plan:

- `GlStateManagerMixin` was replaced by `GlCommandEncoderMixin` and `GlRenderPassMixin` with `GlViewportCache`, not
  dropped (section 3.6).
- `QuadInstance` now keeps the tint and the per-vertex brightness apart. `BakedModelEncoder` combines them the way
  vanilla does. Upstream PR #3995 drops the brightness.
- The debug world container was removed. The server now sends the real blocks.

What is still open:

- FRAPI is off (`SUPPORT_FRAPI = false`) until Fabric ports `fabric-renderer-api-v1` to 26.4. To turn it on again, set
  the flag, restore `sodium-frapi.mixins.json`, the `contains_renderer` flag and `"provides": ["indium"]` in
  `fabric.mod.json`, and port the `frapi` module, which this port did not touch.
- Not tested: a mod with its own `FluidRenderHandler`, the debug world, the Vulkan backend (WSL has no usable Vulkan
  device), and native GPU drivers under load.
- Leftovers: `GameRendererAccessor` is empty but still registered, `MappedStagingBuffer` has an unused import, and the
  side faces of generated item models keep Sodium's offsets, which differ from vanilla 26.4.
- Older than the port and not fixed: the `resetToProfile` hook in `DebugScreenEntryListMixin` has no effect, and the
  "Misc MiB" value in F3 is in bytes.

## Installing the build on Windows (Mojang launcher)

1. Build with `./gradlew :fabric:build`. The jar is `build/mods/sodium-fabric-<version>+mc26.4p2-local.jar`. From
   Windows, the folder is `\\wsl$\<distro>\home\<user>\sodium\build\mods`.
2. Get the launcher profile for Fabric Loader. Either run the Fabric installer, or download
   `https://meta.fabricmc.net/v2/versions/loader/26.4-pre-2/0.20.1/profile/zip` and extract it into
   `%APPDATA%\.minecraft\versions\`. The 0-byte jar in the zip is correct.
3. In the launcher, make a new installation with the version `fabric-loader-0.20.1-26.4-pre-2`.
4. Copy the Sodium jar to `%APPDATA%\.minecraft\mods\`. Fabric API is not necessary. Mods for other Minecraft
   versions in the same folder stop the game from starting.

## The plan as written before the port

## How this was established

At the time of this investigation: no Gradle run, no version bump, no decompile. Everything below comes from the jars already in the Loom cache
(`26.3`, `26.4-pre-1`, `26.4-pre-2`) and the Fabric API 26.4 jars already in the Gradle cache:

| Check | Result |
|---|---|
| `javac` of `common` (main+api+boot) against the raw 26.4-pre-2 jar | 221 new errors in 69 files (26.3 baseline: 43, all access-widener noise) |
| Every Minecraft method/field reference in the compiled 26.3 Sodium classes, resolved against 26.4-pre-2 | 46 broken references across 32 Minecraft classes |
| Every mixin target class / method / `@At` target against 26.4-pre-2 bytecode | 12 mixin classes hard-broken, 4 more need a signature edit |
| All access-widener entries (common, fabric, frapi) | all still valid, no new entries needed |
| `javac` of `fabric` and `frapi` against 26.4-pre-2 + Fabric API 0.167.1+26.4 | fabric: 2 new errors; frapi: compiles, but its Fabric dependency does not exist for 26.4 |
| Class diff 26.4-pre-1 vs pre-2 | 95 classes changed, 2 relevant to Sodium |

Limits: `javac` stops reporting inside a class once its imports fail, so some second-layer errors are still hidden
(a second pass with the moved imports patched in a scratch copy still left 180). Signatures were read with `javap`,
not decompiled source. Two things in this document are flagged as unverified for that reason. The first real step
of the port should be the version bump plus `./gradlew :fabric:genSources` (downloads; needs your go-ahead).

## Verdict

Medium-sized port. Roughly 100 files touched, but about 70 of them are one-line mechanical edits. The real work is
five subsystems Mojang reworked: the terrain render pipeline, the texture manager, biome storage, fluids, and the
F3 debug screen. FRAPI has to be switched off because Fabric has not ported it.

## 1. Build and metadata

- `BuildConfig.kt`: `MINECRAFT_VERSION = "26.4-pre-2"`, `FABRIC_LOADER_VERSION = "0.20.1"` (every 26.4 Fabric API
  module requires `fabricloader >= 0.20.0`), `FABRIC_API_VERSION = "0.167.1+26.4"` (latest; Fabric's 26.4 branch is
  already on pre-2 at that version).
- `SUPPORT_FRAPI = false`. Fabric disabled `fabric-renderer-api-v1`, `fabric-renderer-indigo` and
  `fabric-model-loading-api-v1` on its 26.4 branch at snapshot 8 and has not re-enabled them. Consequences in
  `fabric.mod.json`: drop `sodium-frapi.mixins.json`; the `fabric-renderer-api-v1:contains_renderer` flag and
  `"provides": ["indium"]` become untrue while FRAPI is off.
- `fabric.mod.json`: `"minecraft": "26.3.x"` must change. `fabric-resource-loader-v0` is now only in the deprecated
  bundle and depends on `-v1`.
- Loom stays at 1.18.2 unless the build says otherwise (Fabric API itself uses 1.19.4; unverified whether 1.18.2
  is enough, though the 26.4-pre-2 jars in the Loom cache suggest some 1.18.x already handled it).
- Minecraft library versions: LWJGL unchanged (3.4.3), so the `boot` source set pins are fine.

## 2. Mechanical changes (large count, no thinking)

| Change in 26.4 | Sodium impact |
|---|---|
| `Mth.clamp` (all four overloads) removed | 36 call sites in 13 files. Replacement is `Math.clamp`, **which throws `IllegalArgumentException` when min > max** where `Mth.clamp` silently returned a value. Each call site needs a glance, not a blind sed. |
| `VertexFormat`, `VertexFormatElement` moved `com.mojang.renderpearl.api.vertex` → `com.mojang.blaze3d.vertex` | ~20 files incl. public API (`VertexBufferWriter`, `VertexFormatRegistry`, `VertexSerializerRegistry`, `EntityVertex`, `GlyphVertex`, `ParticleVertex`), `VertexFormatMixin` target, `StagedVertexBufferMixin` descriptor string |
| `RenderPipeline` moved `renderpearl.api.pipeline` → `com.mojang.blaze3d.pipeline`; `RenderPipelines` moved to `net.minecraft.client.renderer.pipeline` | `DrawContext`, `GLDrawContext`, `VKDrawContext`, `TerrainRenderPass`, `ShaderChunkRenderer`, GUI |
| `Renderable.extractRenderState(g, mouseX, mouseY, delta)` → `extractRenderState(g)`; mouse position now comes from the `GuiGraphicsExtractor` | every widget and screen in `client/gui` (~25 classes) |
| GUI `blit`/`blitSprite` take `GuiPipeline` instead of `RenderPipeline`; `RenderPipelines.GUI_TEXTURED` → `GuiPipeline.TEXTURED` | `VideoSettingsScreen`, `ResetButton`, `ScrollableTooltip`, `BufferArena`, `GuiGraphicsMixin` (two descriptor strings) |
| `Camera.getFluidInCamera()` → `getFogType()` | `features/render/world/sky/LevelRendererMixin` |
| `MouseHandler.xpos()/ypos()` removed | `ConsoleRenderer` |
| `SimpleSoundInstance.forUI(SoundEvent, float)` removed; takes `Holder<SoundEvent>` | `AbstractWidget` |
| `Tooltip.message` → `messages` (a `List<Component>`) plus a `title` | `TooltipAccessor`, `VanillaOption` |
| `CrashReportCategory.populateBlockDetails` moved off the class | `ChunkBuilderMeshingTask` |
| `SharedConstants.IS_RUNNING_IN_IDE` removed | `ChunkBuilder` (Tracy zone flag) |
| `QuadInstance.getColor(int)` signature changed | `BakedModelEncoder` |
| `GlBuffer` is now package-private | `MappedStagingBuffer` only imports it; if the import is unused, delete it, otherwise widen |

## 3. Subsystems that need real work

### 3.1 Terrain pipeline, OIT, fog (the core of the port)

- `ChunkSectionsToRender`: `renderOit` is gone, `renderGroup` gained `ImprovedFogTextures` and two booleans, and the
  abstract `render(...)` is now `render(layer, pass, indexBuffer, indexType, improvedFog, cloudsInFog, wireframe,
  OitStage, hasWaterMask)`. Vanilla now creates the render pass (including the OIT ones) itself and calls down.
  `SodiumChunkSection` has to be reshaped around that; it no longer opens its own OIT pass.
- `OitPipelineSet` and `OitRenderPassProvider` are deleted. Pipelines are built per OIT stage from snippets in
  `RenderPipelines`, and attachments are described by the new `RenderPassLayout` / subpass model:
  `ColorTargetState` lost its `GpuFormat`, `OitStage` gained `subpass()`, and
  `RenderSystem.getCompiledPipeline(pipeline)` now needs the active subpass.
- `ChunkSectionLayer.pipeline(boolean)` → `pipeline(6 args)`, backed by the new `TerrainRenderPipelineVariant`.
  `TerrainRenderPass.getPipeline()` uses it only for a name, which is a good candidate to stop depending on.
- New vanilla terrain features that Sodium's shader does not have: **improved fog** (samples sky, and optionally
  clouds, behind terrain), and a **water mask** discard for translucents. Vanilla's `terrain.fsh` is the reference.
  Skipping them is possible for a first boot but makes the vanilla option silently do nothing on terrain.
- `oit.glsl` (which Sodium's fragment shader includes) changed internally (`addTransmittance` takes depth). Sodium
  only calls the entry points, so this should be transparent. Needs a runtime look.
- `FogRenderer.setupFog` gained a boolean parameter (`FogRendererMixin` handler signature).
- `Camera.createProjectionMatrixForCulling` is gone; frustum setup is now `createCullFrustum()` /
  `prepareCullFrustum()` with no arguments. `CameraMixin` (the nausea-culling fix) needs a new injection point.
- `LevelExtractor.sectionStatistics()` changed from returning a `String` to taking a
  `BiConsumer` of debug facts. Sodium `@Overwrite`s it.

### 3.2 Texture manager

`AbstractTexture`, `DynamicTexture`, `ReloadableTexture`, `SimpleTexture`, `TickableTexture` are deleted.
`TextureManager.getTexture` returns a `TextureHandle` (`textureView()`, `sampler()`), registration goes through
`registerProvider(id, TextureProvider)`, and `TextureAtlas` is no longer a texture (it holds `TextureResources`).

Affected: `SodiumConfigBuilder.SodiumLogo` (icon), `BufferArena` debug map (dynamic texture), `TerrainRenderPass`,
`VideoSettingsScreen` icon sizing, `UniformBufferManager` + `TextureAtlasAccessor` (atlas size; the accessor's
targets `getWidth/getHeight` no longer exist).

### 3.3 Biomes (silent break: compiles almost unchanged, behaves wrong)

The client now receives biomes at block resolution. `LevelChunkSection.getNoiseBiome` → `getBiome`, the factory has
separate `noiseBiomeStrategy` (worldgen, 4×4×4) and `biomeStrategy`, `Level.getBiomeManager()` is gone, and the
`ClientLevel` constructor no longer receives a biome zoom seed.

`LevelBiomeSlice` copies a 4×4×4 grid per section and re-implements the Voronoi zoom with that seed. All of that
(`calculateBias`, `BiasMap`, `uniform`, `BiomeSeedProvider`, `ClientLevelMixin`) becomes dead and wrong: the class
turns into a plain per-block lookup over 3×3×3 sections. The container size was not read from bytecode (the
strategy is built at runtime); confirm from decompiled source.

### 3.4 Fluids

- Source and flowing variants are merged into one `Fluid`: `Fluids.FLOWING_WATER/FLOWING_LAVA` and `Fluid.isSame`
  are gone, flow state is on `FluidState` (`isFalling`, `SOURCE` property). `DefaultFluidRenderer` (7 sites),
  `ColorProviderRegistry`, `FabricBlockAccess`.
- Vanilla `FluidRenderer.Output` no longer hands out a `VertexConsumer`; it is
  `put(layer, x, y, z, BakedQuad, tint, brightnesses, lightCoords)`. `FluidRendererImpl` (Fabric path for mods
  with custom `FluidRenderHandler`s) must adapt quads back into Sodium's mesh builder. How `brightnesses` packs
  the four corners was not determined from bytecode; read the decompiled `FluidRenderer` before writing this.

### 3.5 F3 debug screen

Entries are now a registry (`ResourceKey<DebugScreenEntry>`, `DebugScreenEntries.bootstrap`), not a static map of
`Identifier`s, and output is structured: `DebugGroup` objects and `addFactToGroup(group, name, fact -> ...)`
instead of free-form `addLine` / `addToGroup(Identifier, String)`.

Affected: `SodiumClientMod` (entry registration), `SodiumDebugEntry`, `DebugScreenEntriesAccessor`,
`DebugScreenEntryListMixin`, `DebugScreenOverlayMixin`, `DebugScreenOverlayInsertMixin` (its `extractLines`
injection point no longer exists), `DebugEntryMemoryMixin`, `DebugEntrySimplePerformanceImpactorsMixin`, and the
debug-string producers `RenderSectionManager.getDebugStrings` and `SortTriggering.addDebugStrings`.

### 3.6 Smaller items

- `GlStateManager._viewport` is gone; `glViewport` is now called from three places in the GL backend
  (`GlRenderPass.setViewport`, `GlCommandEncoder.createRenderPass`, `presentTexture`). `GlStateManagerMixin`
  (skip redundant viewport calls) either gets retargeted or dropped.
- Debug world: vanilla no longer special-cases it in `LevelChunk.getBlockState` / section copying, and
  `Level.isDebug()` is gone. `ClonedChunkSection.constructDebugWorldContainer` is obsolete and should go.
- `ItemModelGenerator.bakeSideFaces` gained an `int` parameter (`ItemModelGeneratorMixin` in `fabric`).
- `Direction.getApproximateNearest`: vanilla changed its initial best-score constant from `Float.MIN_VALUE` to
  `-Infinity` (a bug fix). Sodium overwrites this method; check whether its version has the same bug.
- `ModelBlockRenderer.putQuadWithTint` body changed (`multiplyColor` → `setColor`); Sodium injects there for
  sprite tracking only, so likely fine.
- `TextureAtlas.upload` body changed (sampler creation moved out); `TextureAtlasMixin` injects there.

### 3.7 Fabric module

Two compile errors (`isSame`, the `FluidRenderer.Output` lambda) plus `ItemModelGeneratorMixin`. Jar-in-jar
closure for 26.4: `fabric-rendering-v1` 30.0.0 needs `fabric-api-base` + `fabric-lifecycle-events-v1` (both
already embedded); `fabric-resource-loader-v0` needs `-v1` (both already embedded). So the current embed list
should still resolve.

## 4. Comparison with upstream PR #3995 (IMS212, "Port to 26.4")

State: open, changes requested by douira, last updated for **pre-release 1**. 103 files, +650/−865.

**It independently confirms** every subsystem above, and its API mappings are a useful cross-check
(`GuiPipeline.TEXTURED`, `registerProvider` + `ExternalTextureProvider`, `ClientRegistries.DEBUG_SCREEN_ENTRY`,
`CrashReportUtil.populateBlockDetails`, OIT snippets, `BindGroupLayouts.SKY_SAMPLER/CLOUDS_SAMPLER/WATER_MASK_SAMPLER`,
`pass.activeSubpass()`, `createCullFrustum` + `Matrix4f.perspective` as the new `CameraMixin` hook).

**It caught one thing my static scans under-weighted:** biomes. The signatures barely changed, so the compiler
and reference checks only showed a renamed method; the PR description is what made the size of that change clear.

**pre-1 → pre-2 gap:** only `GlCommandEncoder` and `SharedConstants` changed among classes Sodium touches. The PR
should work on pre-2 nearly as-is.

**Where the PR takes shortcuts we do not have to take:**

1. F3 output is partly commented out (`Duration`, `Size`, most translucent-sorting stats, the reduced-mode `B:`
   line). Reviewer flagged it; unresolved.
2. `GlStateManagerMixin` is deleted with no replacement and no note.
3. `SodiumChunkSection` passes a dummy uniform buffer to `super(...)` with a "the game never checks this" comment,
   and ignores the `improvedFog` / `cloudsInFog` flags vanilla hands to `render(...)`, re-deriving them elsewhere.
4. `FluidRendererImpl`: allocates an anonymous `Output` and a fallback consumer per quad on the meshing hot path,
   applies `brightnesses & 0xFF` to all four vertices (looks like per-corner shading is lost; unverified), and
   imports a Fabric *impl* class.
5. Fabric packaging: `fabric-rendering-v1` demoted to `compileOnly`, both resource-loader modules commented out,
   without explanation. Per section 3.7 the embeds should resolve, so this looks like a workaround that stuck.
6. `Mth.clamp` → `Math.clamp` done wholesale; no sign the throw-on-inverted-range difference was considered.
7. Leftovers: a variable named `x`, an unrelated tooltip change and two new options (improved fog, DXGI surface)
   mixed into the port, `USE_FOG` define re-added (our `dev` removed it in `87ed8878`), FRAPI metadata left claiming
   a renderer.
8. It is based on an older `dev` (0.9.3-beta.5), so it would need a rebase onto ours regardless.

**Recommendation:** do our own port on `dev` and use the PR as an answer key for API mappings, not as a base.
The mechanical 70% is quicker to redo than to rebase, and the remaining 30% is exactly where the PR is weakest.

## 5. Suggested order

1. Bump versions, FRAPI off, metadata; `genSources`. (Needs downloads.)
2. Mechanical renames (section 2) until `common` compiles far enough to show the hidden second layer.
3. Textures (3.2), then GUI, since the settings screen depends on both.
4. Terrain pipeline + shader (3.1). First target: world renders with classic transparency; then OIT; then
   improved fog and water mask.
5. Biomes (3.3), fluids (3.4).
6. Debug screen (3.5), with full parity of the current F3 output.
7. Remaining mixins (3.6), Fabric module (3.7).
8. `./gradlew :fabric:build`, then `runClient` and look at: biome blending at borders, water/lava incl. a modded
   fluid handler if one exists for 26.4, translucency with OIT on and off, fog near render distance with improved
   fog on and off, nausea culling, F3, the settings screen, debug world.

## 6. Execution handoff (for a fresh session)

Goal: `./gradlew :fabric:build` green on 26.4-pre-2. Fabric only, no NeoForge, no drive-by fixes, no new options.
Reference for API mappings: `gh pr diff 3995 -R CaffeineMC/sodium` (answer key, not a base; see section 4 for
what not to copy).

**Phase 0, orchestrator alone (sequential):**
1. Section 1 changes (versions, `SUPPORT_FRAPI = false`, `fabric.mod.json`).
2. `./gradlew :fabric:genSources` (user has to approve the downloads). Agents read decompiled sources from the
   Loom cache sources jar; they do not run Gradle.
3. Section 2 mechanical renames across the tree, including the `Mth.clamp` audit.
4. The orchestrator owns `sodium-common.mixins.json`, `sodium-fabric.mixins.json` and `MixinConfig.java`; agents
   report mixins they add or delete instead of editing those files.

**Phase 1, four agents in parallel, same working tree, disjoint files:**

| Agent | Scope (report section) | Owns |
|---|---|---|
| A: terrain | 3.1 | `client/render/chunk/**` except debug-string methods, `client/util/SodiumChunkSection`, `client/render/SodiumWorldRenderer` except `getChunksDebugString`/`getDebugStrings`, `client/world/LevelRendererExtension`, `client/gpu/device/context/**`, `mixin/core/render/world/**` except `LevelExtractorMixin.sectionStatistics`, `mixin/core/render/frustum/**`, `features/render/viewport/**`, shaders |
| B: textures + GUI | 3.2 and the GUI rows of section 2 | `client/gui/**` except `SodiumDebugEntry` and `SodiumFpsPercentilesEntry`, `client/gpu/arena/**`, `client/config/vanilla/**`, `mixin/core/gui/TooltipAccessor`, `mixin/core/render/texture/**`, `mixin/core/render/TextureAtlasMixin`, `features/textures/**`. Coordinate with A only on `UniformBufferManager` atlas size (A owns the file). |
| C: debug screen | 3.5 | `SodiumClientMod`, `gui/SodiumDebugEntry`, `gui/SodiumFpsPercentilesEntry`, `mixin/features/gui/hooks/debug/**`, `mixin/core/gui/DebugEntry*`, and only the debug-string methods in `RenderSectionManager`, `SortTriggering`, `SodiumWorldRenderer`, `LevelExtractorMixin`. Full parity with current F3 output; nothing commented out. |
| D: world data | 3.3, 3.4, debug-world and `ItemModelGenerator` items of 3.6, 3.7 | `client/world/**` except `LevelRendererExtension`, `mixin/core/world/**`, `client/render/chunk/compile/pipeline/DefaultFluidRenderer`, `client/model/color/ColorProviderRegistry`, all of `fabric/src/main/java` |

**Phase 2, orchestrator:** `./gradlew :fabric:build`, route errors to the owning agent, repeat. Then one review
pass over the whole diff, then `runClient` with the checklist at the end of section 5.
