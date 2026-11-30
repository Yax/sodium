package net.caffeinemc.mods.sodium.testenv;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@code regression} suite: screenshots of fixed scenes (regression.json + screenshots/). Comparing them with the
 * references is done by testenv/report.py.
 */
public class RegressionTest implements FabricClientGameTest {
    // Positions and the built structures are in WorldLayout; the structures are part of the pre-generated world.
    private static final Pose PLAINS = WorldLayout.PLAINS;
    static final Pose MOUNTAINS = WorldLayout.MOUNTAINS;
    private static final int BUILD_Y = WorldLayout.BUILD_Y;
    private static final int BUILD_Z = WorldLayout.BUILD_Z;

    private static final List<Scene> SCENES = List.of(
            new Scene("overworld_plains", Level.OVERWORLD, PLAINS, Scene.NONE),
            new Scene("overworld_mountains", Level.OVERWORLD, MOUNTAINS, Scene.NONE),
            new Scene("water_and_glass", Level.OVERWORLD,
                    new Pose(WorldLayout.WATER_AND_GLASS_X + 5.5, BUILD_Y + 8, BUILD_Z - 8, 0, 30), Scene.NONE),
            new Scene("block_entities", Level.OVERWORLD,
                    new Pose(WorldLayout.BLOCK_ENTITIES_X + 5.5, BUILD_Y + 4, BUILD_Z - 5, 0, 25), Scene.NONE),
            new Scene("fluids", Level.OVERWORLD,
                    new Pose(WorldLayout.FLUIDS_X + 7.5, BUILD_Y + 9, BUILD_Z - 6, 0, 40), Scene.NONE),
            new Scene("render_distance_change", Level.OVERWORLD, PLAINS, RegressionTest::changeRenderDistance),
            new Scene("nether", Level.NETHER, WorldLayout.NETHER, Scene.NONE),
            new Scene("jungle", Level.OVERWORLD, WorldLayout.JUNGLE, Scene.NONE),
            new Scene("ocean", Level.OVERWORLD, WorldLayout.OCEAN, Scene.NONE),
            new Scene("biome_border", Level.OVERWORLD, WorldLayout.BIOME_BORDER, Scene.NONE),
            // The same views with the non-default value of a video option that changes how Sodium draws.
            new Scene("fog_classic", Level.OVERWORLD, PLAINS, RegressionTest::classicFog),
            new Scene("water_and_glass_oit", Level.OVERWORLD,
                    new Pose(WorldLayout.WATER_AND_GLASS_X + 5.5, BUILD_Y + 8, BUILD_Z - 8, 0, 30),
                    RegressionTest::improvedTransparency),
            new Scene("fluids_oit", Level.OVERWORLD,
                    new Pose(WorldLayout.FLUIDS_X + 7.5, BUILD_Y + 9, BUILD_Z - 6, 0, 40),
                    RegressionTest::improvedTransparency));

    public static final List<String> SCENE_NAMES = SCENES.stream().map(Scene::name).toList();

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!TestEnv.isSuiteEnabled("regression")) {
            return;
        }

        TestEnv.writeEnvironmentOnce(context);
        Path screenshotDir = TestEnv.outputDir().resolve("screenshots");
        List<Map<String, Object>> results = new ArrayList<>();
        List<Scene> scenes = SCENES.stream().filter(scene -> TestEnv.isSelected("regression", scene.name())).toList();
        TestEnv.WindowSize window = TestEnv.REGRESSION_WINDOW;
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("windowWidth", window.width());
        output.put("windowHeight", window.height());
        output.put("scenes", results);

        if (scenes.isEmpty()) {
            TestEnv.writeJson("regression.json", output);
            TestEnv.freezeAnimations = false;
            return;
        }

        try (TestWorld world = TestWorld.open(context)) {
            TestEnv.resizeWindow(context, window);

            for (Scene scene : scenes) {
                results.add(this.runScene(context, world, scene, screenshotDir));
                TestEnv.writeJson("regression.json", output);
            }
        } finally {
            TestEnv.freezeAnimations = false;
        }
    }

    private Map<String, Object> runScene(ClientGameTestContext context, TestWorld world, Scene scene,
                                         Path screenshotDir) {
        TestEnv.LOGGER.info("Regression scene {}", scene.name());
        world.setRenderDistance(TestEnv.RENDER_DISTANCE);
        world.setGraphics(true, false);
        world.teleport(scene.dimension(), scene.pose());

        TerrainWait wait = new TerrainWait(world);
        wait.run();
        scene.setup().run(world, wait);

        int ticksToTerrainReady = wait.ticks;

        // Let late work settle (chunks at the edge of the render distance, lighting, neighbour rebuilds). The world has
        // no entities, but remove any anyway (e.g. one that a change to make-world.sh left in the save).
        world.waitTicks(TestWorld.SETTLE_TICKS);
        world.removeEntities();
        wait.run();

        context.takeScreenshot(TestScreenshotOptions.of(scene.name())
                .withSize(TestEnv.REGRESSION_WINDOW.width(), TestEnv.REGRESSION_WINDOW.height())
                .disableCounterPrefix()
                .withDestinationDir(screenshotDir));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", scene.name());
        result.put("screenshot", "screenshots/" + scene.name() + ".png");
        result.put("ticksToTerrainReady", ticksToTerrainReady);
        result.put("visibleSections", world.visibleSections());
        result.put("status", wait.timedOut ? "timeout" : "ok");
        return result;
    }

    private static void classicFog(TestWorld world, TerrainWait wait) {
        world.setGraphics(false, false);
        wait.run();
    }

    private static void improvedTransparency(TestWorld world, TerrainWait wait) {
        world.setGraphics(true, true);
        wait.run();
    }

    /** Same view as overworld_plains, after switching the render distance 8 -> 12 -> 8. */
    private static void changeRenderDistance(TestWorld world, TerrainWait wait) {
        world.setRenderDistance(12);
        wait.run();
        world.setRenderDistance(TestEnv.RENDER_DISTANCE);
        wait.run();
    }

    /**
     * Waits for terrain and adds up the ticks of every wait in a scene.
     */
    static final class TerrainWait {
        private final TestWorld world;
        int ticks;
        boolean timedOut;

        TerrainWait(TestWorld world) {
            this.world = world;
        }

        void run() {
            int waited = this.world.waitForTerrain(TestWorld.TERRAIN_TIMEOUT_TICKS);

            if (waited < 0) {
                this.timedOut = true;
                this.ticks += TestWorld.TERRAIN_TIMEOUT_TICKS;
            } else {
                this.ticks += waited;
            }
        }
    }

    /**
     * A screenshot scene: a fixed camera pose, plus optional setup (changing the render distance, ...) once terrain is
     * ready.
     */
    record Scene(String name, ResourceKey<Level> dimension, Pose pose, Setup setup) {
        static final Setup NONE = (world, wait) -> {
        };

        @FunctionalInterface
        interface Setup {
            void run(TestWorld world, TerrainWait wait);
        }
    }
}
