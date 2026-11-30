package net.caffeinemc.mods.sodium.testenv;

import net.caffeinemc.mods.sodium.testenv.FrameRecorder.CameraPath;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@code benchmark} suite: frame times for a static view, a full turn and a straight flight (benchmark.json).
 */
public class BenchmarkTest implements FabricClientGameTest {
    public static final int RENDER_DISTANCE = 12;
    public static final double FLY_SPEED = 20.0; // blocks per second

    // Static view and turn: the overworld_mountains view, above the jagged peaks.
    public static final Pose STATIC_POSE = RegressionTest.MOUNTAINS;
    // Flight: from above spawn due east (+X) at y = 160, looking down at the terrain ahead: plains, forests, then
    // mountains, where the camera passes through the terrain (spectator mode) after about 2400 blocks.
    public static final Pose FLY_START = new Pose(-47.5, 160, -143.5, 270, 20);

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!TestEnv.isSuiteEnabled("benchmark")) {
            return;
        }

        TestEnv.writeEnvironmentOnce(context);
        int seconds = TestEnv.BENCHMARK_SECONDS;
        List<Map<String, Object>> scenarios = new ArrayList<>();

        try (TestWorld world = TestWorld.create(context)) {
            world.setRenderDistance(RENDER_DISTANCE);

            scenarios.add(measure(context, world, "static", STATIC_POSE, CameraPath.fixed(STATIC_POSE), seconds));
            TestEnv.writeJson("benchmark.json", Map.of("scenarios", scenarios));
            scenarios.add(measure(context, world, "rotate", STATIC_POSE, CameraPath.rotate(STATIC_POSE, seconds),
                    seconds));
            TestEnv.writeJson("benchmark.json", Map.of("scenarios", scenarios));
            scenarios.add(measure(context, world, "fly", FLY_START, CameraPath.fly(FLY_START, FLY_SPEED, 0),
                    seconds));
            TestEnv.writeJson("benchmark.json", Map.of("scenarios", scenarios));
        }
    }

    private static Map<String, Object> measure(ClientGameTestContext context, TestWorld world, String name,
                                               Pose start, CameraPath path, int seconds) {
        world.teleport(Level.OVERWORLD, start);

        if (world.waitForTerrain(TestWorld.TERRAIN_TIMEOUT_TICKS) < 0) {
            TestEnv.LOGGER.warn("Benchmark {}: terrain not ready, measuring anyway", name);
        }

        // Let late work settle (chunks at the edge, lighting, rebuilds of neighbours), then check again.
        world.waitTicks(TestWorld.SETTLE_TICKS);
        world.waitForTerrain(TestWorld.TERRAIN_TIMEOUT_TICKS);
        world.removeEntities();
        System.gc();

        TestEnv.LOGGER.info("Benchmark {}: recording {} s", name, seconds);
        FrameRecorder recorder = record(context, seconds, path);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", name);
        result.put("durationSeconds", seconds);
        result.put("frames", recorder.frames());
        result.put("frameTimeMs", recorder.frameTimeStats());
        result.put("fps", Map.of("mean", TestEnv.round(1000.0 / recorder.meanFrameTimeMs())));
        result.put("chunkBuilds", Map.of("completed", recorder.chunkBuilds()));
        result.put("visibleSections", Map.of("mean", recorder.meanVisibleSections()));
        result.put("heapUsedMb", heap(recorder));
        TestEnv.LOGGER.info("Benchmark {}: {}", name, result);
        return result;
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

    private static Map<String, Object> heap(FrameRecorder recorder) {
        Map<String, Object> heap = new LinkedHashMap<>();
        heap.put("start", recorder.heapStartMb());
        heap.put("end", recorder.heapEndMb());
        heap.put("max", recorder.heapMaxMb());
        return heap;
    }
}
