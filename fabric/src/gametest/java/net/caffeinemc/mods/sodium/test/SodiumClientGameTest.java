package net.caffeinemc.mods.sodium.test;

import net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;

/**
 * Smoke test which walks through the rendering features that a Minecraft port is most likely to break, and takes a
 * screenshot of each one. The screenshots are meant to be reviewed by a person; the test itself only fails when the
 * game crashes or a step times out.
 */
public class SodiumClientGameTest implements FabricClientGameTest {
    private static final int BENCHMARK_RENDER_DISTANCE = 12;
    private static final int BENCHMARK_REBUILDS = 8;
    private static final int BENCHMARK_FPS_SAMPLES = 15;

    @Override
    public void runTest(ClientGameTestContext context) {
        // Sodium can be disabled (-Psodium.test.vanilla) to get reference screenshots from the vanilla renderer
        if (FabricLoader.getInstance().isModLoaded("sodium")) {
            context.setScreen(() -> VideoSettingsScreen.createScreen(null));
            context.waitTicks(5);
            context.takeScreenshot("settings-screen");
            context.setScreen(() -> null);
        }

        try (TestSingleplayerContext world = context.worldBuilder()
                .setUseConsistentSettings(false)
                .adjustSettings(state -> {
                    state.setSeed("sodium");
                    state.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
                })
                .create()) {
            this.testWorld(context, world);
        }
    }

    private void testWorld(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();

        if (Boolean.getBoolean("sodium.test.bench")) {
            this.benchmark(context, world);
            return;
        }

        context.runOnClient(minecraft -> {
            minecraft.options.renderDistance().set(8);
            // The server only learns about the new render distance when the options are sent to it
            minecraft.options.broadcastOptions();
        });

        server.runCommand("gamerule send_command_feedback false");
        server.runCommand("gamemode spectator @a");
        server.runCommand("time set noon");
        server.runCommand("weather clear");
        server.runCommand("gamerule advance_time false");

        // Terrain and fog towards the horizon
        server.runCommand("tp @a 0 110 0 0 20");
        this.settle(context, world);
        context.takeScreenshot("terrain");

        // Natural terrain from close up, where fog cannot hide wrong lighting or colors
        server.runCommand("tp @a 0 85 40 0 50");
        this.settle(context, world);
        context.takeScreenshot("terrain-near");

        server.runCommand("tp @a 0 72 95 0 25");
        this.settle(context, world);
        context.takeScreenshot("terrain-ground");
        context.runOnClient(minecraft -> minecraft.debugEntries.setOverlayVisible(true));
        context.waitTicks(20);
        context.takeScreenshot("terrain-ground-f3");
        context.runOnClient(minecraft -> minecraft.debugEntries.setOverlayVisible(false));
        if (Boolean.getBoolean("sodium.test.quick")) return;
        System.out.println("[sodium-test] hasRenderedAllSections="
                + context.computeOnClient(minecraft -> minecraft.levelRenderer.hasRenderedAllSections()));
        server.runCommand("tp @a 0 110 0 0 20");
        this.settle(context, world);

        context.runOnClient(minecraft -> minecraft.debugEntries.setOverlayVisible(true));
        context.waitTicks(20);
        context.takeScreenshot("f3");
        context.runOnClient(minecraft -> minecraft.debugEntries.setOverlayVisible(false));

        for (boolean improvedFog : new boolean[] { true, false }) {
            context.runOnClient(minecraft -> minecraft.options.improvedFog().set(improvedFog));
            this.settle(context, world);
            context.takeScreenshot("fog-improved-" + improvedFog);
            System.out.println("[sodium-test] loadedChunks=" + context.computeOnClient(
                    minecraft -> minecraft.level.getChunkSource().getLoadedChunksCount()));
            if (FabricLoader.getInstance().isModLoaded("sodium")) {
                System.out.println("[sodium-test] " + context.computeOnClient(minecraft -> SodiumDiagnostics.describe()));
            }
        }

        context.runOnClient(minecraft -> minecraft.options.improvedFog().set(true));

        // Fluids and translucent blocks on a platform
        server.runCommand("fill 0 150 0 24 150 24 stone");
        server.runCommand("fill 2 151 2 10 151 10 stone");
        server.runCommand("fill 3 151 3 9 151 9 water");
        server.runCommand("fill 14 151 2 22 151 10 stone");
        server.runCommand("fill 15 151 3 21 151 9 lava");
        server.runCommand("fill 12 151 14 12 155 20 red_stained_glass");
        server.runCommand("fill 16 151 14 16 155 20 blue_stained_glass");
        server.runCommand("fill 19 151 14 22 153 17 ice");
        server.runCommand("fill 4 151 14 8 151 18 slime_block");
        server.runCommand("setblock 6 155 22 water");
        server.runCommand("setblock 20 155 22 lava");
        server.runCommand("tp @a 12 160 -7 0 30");
        context.waitTicks(200);

        for (boolean improvedTransparency : new boolean[] { false, true }) {
            context.runOnClient(minecraft -> minecraft.options.improvedTransparency().set(improvedTransparency));
            this.settle(context, world);
            context.takeScreenshot("fluids-oit-" + improvedTransparency);

            server.runCommand("tp @a 12 153 30 180 0");
            this.settle(context, world);
            context.takeScreenshot("translucent-oit-" + improvedTransparency);
            server.runCommand("tp @a 12 160 -7 0 30");
        }

        context.runOnClient(minecraft -> minecraft.options.improvedTransparency().set(false));

        // Two biomes with very different grass and water colors, seen from above
        server.runCommand("fill 40 150 0 70 150 60 grass_block");
        server.runCommand("fill 52 150 0 58 150 60 water");
        server.runCommand("fillbiome 40 140 0 70 160 30 minecraft:badlands");
        server.runCommand("fillbiome 40 140 31 70 160 60 minecraft:swamp");
        server.runCommand("tp @a 55 185 30 0 90");
        this.settle(context, world);
        context.takeScreenshot("biome-border");

        // Nausea changes the projection matrix, which the cull frustum must follow
        server.runCommand("tp @a 0 110 0 0 20");
        server.runCommand("effect give @a minecraft:nausea 60 0");
        context.waitTicks(160);
        context.takeScreenshot("nausea");
        server.runCommand("effect clear @a");
    }

    /**
     * Measures how long a full rebuild of the terrain takes and the frame rate at a fixed camera, and prints both.
     * The numbers only mean something when compared against another build on the same machine and graphics driver.
     */
    private void benchmark(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();

        context.runOnClient(minecraft -> {
            minecraft.options.renderDistance().set(BENCHMARK_RENDER_DISTANCE);
            minecraft.options.enableVsync().set(false);
            minecraft.options.framerateLimit().set(260);
            minecraft.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
            // The server only learns about the new render distance when the options are sent to it
            minecraft.options.broadcastOptions();
        });

        server.runCommand("gamemode spectator @a");
        server.runCommand("time set noon");
        server.runCommand("weather clear");
        server.runCommand("gamerule advance_time false");
        server.runCommand("tp @a 0 110 0 0 20");

        // The server needs a long time to generate the chunks; nothing may still arrive while measuring
        int loadedChunks = 0;

        for (int stableChecks = 0; stableChecks < 12; ) {
            context.waitTicks(100);
            int count = context.computeOnClient(minecraft -> minecraft.level.getChunkSource().getLoadedChunksCount());
            stableChecks = count == loadedChunks ? stableChecks + 1 : 0;
            System.out.println("[sodium-bench] loading " + count);
            loadedChunks = count;
        }

        System.out.println("[sodium-bench] loadedChunks=" + loadedChunks);

        boolean sodium = FabricLoader.getInstance().isModLoaded("sodium");

        for (int i = 0; sodium && i < BENCHMARK_REBUILDS; i++) {
            long cpuStart = SodiumDiagnostics.workerCpuTime();
            long start = System.nanoTime();

            context.runOnClient(minecraft -> SodiumDiagnostics.rebuildAll(BENCHMARK_RENDER_DISTANCE));

            // Tasks are scheduled over several frames, so an empty queue only counts when it stays empty
            for (int idleTicks = 0; idleTicks < 10; ) {
                context.waitTicks(1);
                idleTicks = context.computeOnClient(minecraft -> minecraft.levelRenderer.hasRenderedAllSections())
                        ? idleTicks + 1 : 0;
            }

            System.out.println("[sodium-bench] rebuild " + i
                    + " workerCpuMs=" + (SodiumDiagnostics.workerCpuTime() - cpuStart) / 1_000_000
                    + " wallMs=" + ((System.nanoTime() - start) / 1_000_000 - 500));
        }

        context.waitTicks(100);

        for (int i = 0; i < BENCHMARK_FPS_SAMPLES; i++) {
            context.waitTicks(20);
            System.out.println("[sodium-bench] fps " + i + " = " + context.computeOnClient(minecraft -> minecraft.getFps()));
        }

        if (sodium) {
            System.out.println("[sodium-bench] " + context.computeOnClient(minecraft -> SodiumDiagnostics.describe()));
        }
    }

    private void settle(ClientGameTestContext context, TestSingleplayerContext world) {
        // A fixed delay, long enough for chunks to load, be meshed, and finish fading in
        context.waitTicks(160);
    }
}
