package net.caffeinemc.mods.sodium.testenv;

import net.caffeinemc.mods.sodium.testenv.FrameRecorder.CameraPath;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.level.Level;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleFunction;

/**
 * The {@code benchmark} suite: frame times along fixed camera paths (benchmark.json), each at its own render distance
 * and window size (overridden by sodium.testenv.window).
 */
public class BenchmarkTest implements FabricClientGameTest {
    public static final int RENDER_DISTANCE = 12;
    public static final double FLY_SPEED = 20.0; // blocks per second

    /** Window of the original scenarios (static, rotate, fly) and of endurance, unless --window is given. */
    public static final TestEnv.WindowSize SMALL_WINDOW = new TestEnv.WindowSize(854, 480);
    /** Window for GPU-heavy scenarios, unless --window is given. */
    public static final TestEnv.WindowSize LARGE_WINDOW = new TestEnv.WindowSize(1920, 1080);

    // Static view and turn: the overworld_mountains view, above the jagged peaks.
    public static final Pose STATIC_POSE = RegressionTest.MOUNTAINS;
    // Flight: from above spawn due east (+X), see WorldLayout. The fly corridor is pre-generated for 3000 blocks.
    public static final Pose FLY_START = WorldLayout.FLY_START;

    public static final List<Scenario> SCENARIOS = List.of(
            new Scenario("static", STATIC_POSE, RENDER_DISTANCE, SMALL_WINDOW, true,
                    seconds -> CameraPath.fixed(STATIC_POSE)),
            new Scenario("rotate", STATIC_POSE, RENDER_DISTANCE, SMALL_WINDOW, true,
                    seconds -> CameraPath.rotate(STATIC_POSE, seconds)),
            new Scenario("fly", FLY_START, RENDER_DISTANCE, SMALL_WINDOW, true,
                    seconds -> CameraPath.fly(FLY_START, FLY_SPEED, 0)),
            // GPU-heavy scenarios: large window, high render distance. Opt-in (--only), because each costs a long
            // terrain load on this GPU.
            new Scenario("static_rd16", STATIC_POSE, 16, LARGE_WINDOW, false,
                    seconds -> CameraPath.fixed(STATIC_POSE)),
            new Scenario("static_rd24", STATIC_POSE, 24, LARGE_WINDOW, false,
                    seconds -> CameraPath.fixed(STATIC_POSE)),
            new Scenario("static_rd32", STATIC_POSE, 32, LARGE_WINDOW, false,
                    seconds -> CameraPath.fixed(STATIC_POSE)),
            new Scenario("fly_rd24", FLY_START, 24, LARGE_WINDOW, false,
                    seconds -> CameraPath.fly(FLY_START, FLY_SPEED, 0)),
            new Scenario("jungle_rd16", WorldLayout.JUNGLE, 16, LARGE_WINDOW, false,
                    seconds -> CameraPath.rotate(WorldLayout.JUNGLE, seconds)),
            new Scenario("ocean_rd16", WorldLayout.OCEAN, 16, LARGE_WINDOW, false,
                    seconds -> CameraPath.fixed(WorldLayout.OCEAN)));

    public static final List<String> SCENARIO_NAMES = SCENARIOS.stream().map(Scenario::name).toList();

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!TestEnv.isSuiteEnabled("benchmark")) {
            return;
        }

        TestEnv.writeEnvironmentOnce(context);
        int seconds = TestEnv.BENCHMARK_SECONDS;
        List<Map<String, Object>> results = new ArrayList<>();
        List<Scenario> scenarios = SCENARIOS.stream()
                .filter(scenario -> scenario.isSelected())
                .toList();

        if (scenarios.isEmpty()) {
            TestEnv.writeJson("benchmark.json", Map.of("scenarios", results));
            return;
        }

        try (TestWorld world = TestWorld.open(context)) {
            for (Scenario scenario : scenarios) {
                results.add(measure(context, world, scenario, seconds));
                TestEnv.writeJson("benchmark.json", Map.of("scenarios", results));
            }
        }
    }

    private static Map<String, Object> measure(ClientGameTestContext context, TestWorld world, Scenario scenario,
                                               int seconds) {
        String name = scenario.name();
        TestEnv.WindowSize window = TestEnv.WINDOW != null ? TestEnv.WINDOW : scenario.window();
        TestEnv.resizeWindow(context, window);
        world.setRenderDistance(scenario.renderDistance());
        world.teleport(Level.OVERWORLD, scenario.start());

        int timeout = TestWorld.terrainTimeoutTicks(scenario.renderDistance());
        int ticksToTerrainReady = world.waitForTerrain(timeout);

        if (ticksToTerrainReady < 0) {
            TestEnv.LOGGER.warn("Benchmark {}: terrain not ready, measuring anyway", name);
        }

        // Let late work settle (chunks at the edge, lighting, rebuilds of neighbours), then check again.
        world.waitTicks(TestWorld.SETTLE_TICKS);
        world.waitForTerrain(timeout);
        world.removeEntities();
        System.gc();

        TestEnv.LOGGER.info("Benchmark {}: recording {} s at {}, render distance {}", name, seconds, window,
                scenario.renderDistance());
        long mesherCpuStart = mesherCpuNanos();
        FrameRecorder recorder = record(context, seconds, scenario.path().apply(seconds));
        long mesherCpuNanos = mesherCpuNanos() - mesherCpuStart;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", name);
        result.put("durationSeconds", seconds);
        result.put("renderDistance", scenario.renderDistance());
        result.put("windowWidth", window.width());
        result.put("windowHeight", window.height());
        TestEnv.WindowSize real = TestEnv.realWindowSize(context);
        result.put("realWindow", real.toString());
        result.put("ticksToTerrainReady", ticksToTerrainReady);
        recorder.addResults(result);
        result.put("mesherCpuMs", mesherCpuNanos / 1_000_000);
        TestEnv.LOGGER.info("Benchmark {}: {}", name, result);
        return result;
    }

    /** CPU time used so far by Sodium's chunk meshing threads ("Chunk Render Task Executor #n"). */
    private static long mesherCpuNanos() {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long total = 0;

        for (ThreadInfo info : threads.getThreadInfo(threads.getAllThreadIds())) {
            if (info != null && info.getThreadName().startsWith("Chunk Render Task Executor")) {
                total += Math.max(0, threads.getThreadCpuTime(info.getThreadId()));
            }
        }

        return total;
    }

    /**
     * Records frames for {@code seconds} while the game ticks normally, and returns the finished recording.
     */
    static FrameRecorder record(ClientGameTestContext context, double seconds, CameraPath path) {
        FrameRecorder recorder = context.computeOnClient(client -> FrameRecorder.start(seconds, path));

        try {
            // Generous timeout: ticks slow down if frames take longer than a tick.
            context.waitFor(client -> recorder.isDone(), (int) (seconds * 20 * 10) + 20 * 60);
        } finally {
            context.runOnClient(client -> FrameRecorder.stop());
        }

        return recorder;
    }

    /**
     * A benchmark scenario: a camera path (built from the measurement length in seconds) starting at {@code start},
     * at a render distance and default window size.
     */
    public record Scenario(String name, Pose start, int renderDistance, TestEnv.WindowSize window,
                           boolean runByDefault, DoubleFunction<CameraPath> path) {
        /** Default scenarios run unless excluded by sodium.testenv.only; opt-in ones only when named there. */
        boolean isSelected() {
            return this.runByDefault ? TestEnv.isSelected("benchmark", this.name) : TestEnv.ONLY.contains(this.name);
        }
    }
}
