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
    // Spawn point: grass and flowers in front, a river, a beach and the ocean under the fog in the distance.
    private static final Pose PLAINS = new Pose(-47.5, 71, -143.5, 0, 15);

    // Above the highest point of the snowy peaks west of spawn (surface y 178), looking north-west over the slopes and
    // down into a green valley, up to the edge of the fog.
    static final Pose MOUNTAINS = new Pose(-1191.5, 195, -999.5, 30, 25);

    // The built scenes float at y = 100 north of spawn, 60 blocks apart, each seen from its north side looking south.
    private static final int BUILD_Y = 100;
    private static final int GLASS_X = -40;
    private static final int BLOCK_ENTITIES_X = -100;
    private static final int FLUIDS_X = -160;
    private static final int BUILD_Z = -220;

    // An aquarium of light blue glass filled with water around a red glass column, behind a row of other translucent
    // blocks: several layers of translucent geometry in front of each other.
    private static final List<String> WATER_AND_GLASS = List.of(
            "fill ~ ~ ~ ~10 ~ ~10 smooth_stone",
            "fill ~1 ~1 ~3 ~9 ~5 ~10 light_blue_stained_glass hollow",
            "fill ~2 ~5 ~4 ~8 ~5 ~9 air",
            "fill ~2 ~1 ~4 ~8 ~4 ~9 water",
            "fill ~5 ~1 ~6 ~5 ~4 ~7 red_stained_glass",
            "fill ~2 ~1 ~1 ~2 ~2 ~1 yellow_stained_glass",
            "fill ~4 ~1 ~1 ~4 ~3 ~1 green_stained_glass",
            "fill ~6 ~1 ~1 ~6 ~2 ~1 ice",
            "fill ~8 ~1 ~1 ~8 ~3 ~1 magenta_stained_glass_pane",
            "setblock ~9 ~1 ~1 slime_block",
            "setblock ~1 ~1 ~1 honey_block");

    // Chests, signs, banners, a bed, a skull, a shulker box and a pot, facing the camera.
    private static final List<String> BLOCK_ENTITIES = List.of(
            "fill ~ ~ ~ ~10 ~ ~10 smooth_stone",
            "fill ~ ~1 ~6 ~10 ~4 ~6 stone_bricks",
            "setblock ~1 ~1 ~3 chest[facing=north]",
            "setblock ~3 ~1 ~3 chest[facing=north,type=right]",
            "setblock ~4 ~1 ~3 chest[facing=north,type=left]",
            "setblock ~6 ~1 ~3 ender_chest[facing=north]",
            "setblock ~8 ~1 ~3 purple_shulker_box",
            "setblock ~1 ~1 ~1 oak_sign[rotation=8]{front_text:{messages:[\"Sodium\",\"testenv\",\"\",\"\"]}}",
            "setblock ~3 ~1 ~1 white_banner[rotation=8]{patterns:[{color:\"red\",pattern:\"minecraft:cross\"}," +
                    "{color:\"blue\",pattern:\"minecraft:border\"}]}",
            "setblock ~6 ~1 ~1 red_bed[part=foot,facing=south]",
            "setblock ~6 ~1 ~2 red_bed[part=head,facing=south]",
            "setblock ~8 ~1 ~1 skeleton_skull[rotation=8]",
            "setblock ~9 ~1 ~1 decorated_pot",
            "setblock ~2 ~2 ~5 spruce_wall_sign[facing=north]{front_text:{messages:[\"\",\"Wall sign\",\"\",\"\"]}}",
            "setblock ~5 ~4 ~5 blue_wall_banner[facing=north]",
            "setblock ~8 ~3 ~5 oak_wall_hanging_sign[facing=north]");

    // A walled stone basin split in two: water poured from a pillar on the left, lava from a pillar on the right.
    private static final List<String> FLUIDS = List.of(
            "fill ~ ~ ~ ~14 ~1 ~14 stone",
            "fill ~1 ~1 ~1 ~13 ~1 ~13 air",
            "fill ~7 ~1 ~ ~7 ~1 ~14 stone",
            "fill ~3 ~1 ~10 ~3 ~3 ~10 stone",
            "setblock ~3 ~4 ~10 water",
            "fill ~11 ~1 ~10 ~11 ~2 ~10 stone",
            "setblock ~11 ~3 ~10 lava");

    private static final List<Scene> SCENES = List.of(
            new Scene("overworld_plains", Level.OVERWORLD, PLAINS, Scene.NONE),
            new Scene("overworld_mountains", Level.OVERWORLD, MOUNTAINS, Scene.NONE),
            new Scene("water_and_glass", Level.OVERWORLD,
                    new Pose(GLASS_X + 5.5, BUILD_Y + 8, BUILD_Z - 8, 0, 30),
                    (world, wait) -> build(world, wait, GLASS_X, 0, WATER_AND_GLASS)),
            new Scene("block_entities", Level.OVERWORLD,
                    new Pose(BLOCK_ENTITIES_X + 5.5, BUILD_Y + 4, BUILD_Z - 5, 0, 25),
                    (world, wait) -> build(world, wait, BLOCK_ENTITIES_X, 0, BLOCK_ENTITIES)),
            new Scene("fluids", Level.OVERWORLD,
                    new Pose(FLUIDS_X + 7.5, BUILD_Y + 9, BUILD_Z - 6, 0, 40),
                    // Lava spreads one block every 30 ticks; 600 ticks is plenty for everything to stop flowing.
                    (world, wait) -> build(world, wait, FLUIDS_X, 600, FLUIDS)),
            new Scene("render_distance_change", Level.OVERWORLD, PLAINS, RegressionTest::changeRenderDistance),
            // Above the lava sea of a nether wastes cave, looking west at a bastion under the netherrack ceiling. (The
            // other directions showed basalt and glowstone that generate differently from run to run.)
            new Scene("nether", Level.NETHER, new Pose(64.5, 45, 32.5, 90, 5), Scene.NONE));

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

        try (TestWorld world = TestWorld.create(context)) {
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
        world.teleport(scene.dimension(), scene.pose());

        TerrainWait wait = new TerrainWait(world);
        wait.run();
        scene.setup().run(world, wait);

        int ticksToTerrainReady = wait.ticks;

        // Let late work settle (chunks at the edge of the render distance, lighting, neighbour rebuilds). Entities are
        // removed last, so that those of freshly generated chunks are gone too.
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

    /**
     * Runs {@code commands} relative to the structure's origin ({@code x}, {@link #BUILD_Y}, {@link #BUILD_Z}), lets
     * fluids flow for {@code settleTicks}, then waits for the terrain again.
     */
    private static void build(TestWorld world, TerrainWait wait, int x, int settleTicks, List<String> commands) {
        for (String command : commands) {
            world.command("execute positioned " + x + " " + BUILD_Y + " " + BUILD_Z + " run " + command);
        }

        world.waitTicks(settleTicks);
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
     * A screenshot scene: a fixed camera pose, plus optional setup (building a structure, ...) once terrain is ready.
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
