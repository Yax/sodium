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
 * The {@code endurance} suite: the benchmark's fly path, looped for a long time, watching frame times and heap
 * (endurance.json).
 */
public class EnduranceTest implements FabricClientGameTest {
    /** Length of one loop of the fly path (3000 blocks at 20 blocks/s); then the camera jumps back to the start. */
    private static final double LOOP_SECONDS = 150;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!TestEnv.isSuiteEnabled("endurance") || !TestEnv.isSelected("endurance", "endurance")) {
            return;
        }

        TestEnv.writeEnvironmentOnce(context);
        int minutes = TestEnv.ENDURANCE_MINUTES;
        List<long[]> heapSamples = new ArrayList<>();
        FrameRecorder recorder = null;
        boolean completed = false;

        try (TestWorld world = TestWorld.create(context)) {
            TestEnv.resizeWindow(context, TestEnv.WINDOW != null ? TestEnv.WINDOW : BenchmarkTest.SMALL_WINDOW);
            world.setRenderDistance(BenchmarkTest.RENDER_DISTANCE);
            world.teleport(Level.OVERWORLD, BenchmarkTest.FLY_START);
            world.waitForTerrain(TestWorld.TERRAIN_TIMEOUT_TICKS);
            world.removeEntities();

            CameraPath path = CameraPath.fly(BenchmarkTest.FLY_START, BenchmarkTest.FLY_SPEED, LOOP_SECONDS);
            heapSamples.add(new long[] {0, sampleHeap()});
            FrameRecorder started = context.computeOnClient(client -> FrameRecorder.start(minutes * 60.0, path));
            recorder = started;
            long startNanos = System.nanoTime();

            while (!started.isDone()) {
                context.waitTick();

                long elapsedSeconds = (System.nanoTime() - startNanos) / 1_000_000_000L;

                if (elapsedSeconds >= heapSamples.size() * 60L && heapSamples.size() <= minutes) {
                    heapSamples.add(new long[] {heapSamples.size() * 60L, sampleHeap()});
                }
            }

            if (heapSamples.size() <= minutes) {
                heapSamples.add(new long[] {minutes * 60L, sampleHeap()});
            }

            completed = true;
        } finally {
            context.runOnClient(client -> FrameRecorder.stop());
            writeResult(minutes, recorder, heapSamples, completed);
        }
    }

    /** Heap in use after a GC hint, in MB. */
    private static long sampleHeap() {
        System.gc();
        return TestEnv.heapUsedMb();
    }

    private static void writeResult(int minutes, FrameRecorder recorder, List<long[]> heapSamples,
                                     boolean completed) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("minutes", minutes);
        result.put("loops", (int) Math.ceil(minutes * 60 / LOOP_SECONDS));
        result.put("frames", recorder == null ? 0 : recorder.frames());

        Map<String, Object> frameTimes = new LinkedHashMap<>();

        if (recorder != null && recorder.isDone()) {
            Map<String, Object> stats = recorder.frameTimeStats();
            frameTimes.put("median", stats.get("median"));
            frameTimes.put("p99", stats.get("p99"));
            frameTimes.put("max", stats.get("max"));
        }

        result.put("frameTimeMs", frameTimes);
        result.put("heapUsedMb", Map.of("samples", heapSamples));
        result.put("completed", completed);
        TestEnv.writeJson("endurance.json", result);
    }
}
