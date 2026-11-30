package net.caffeinemc.mods.sodium.testenv;

import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Records the time between successive frame starts on the render thread and moves the camera along a time-driven
 * path. All recording happens on the render thread ({@link #onFrameStart}, called from a mixin at the start of
 * {@code Minecraft.runTick}); the test thread starts a recording and waits until {@link #isDone()}.
 */
public final class FrameRecorder {
    /** Completed chunk mesh builds since the game started; incremented on the render thread. */
    public static long chunkBuildsCompleted;

    private static volatile FrameRecorder current;

    private static final int VISIBLE_SECTIONS_SAMPLE_INTERVAL = 16;

    private final long durationNanos;
    private final CameraPath path;

    private float[] frameTimesMs = new float[4096];
    private int frames;
    private long startNanos;
    private long lastFrameNanos;
    private long heapStartMb;
    private long heapEndMb;
    private long heapMaxMb;
    private long chunkBuildsAtStart;
    private long chunkBuildsAtEnd;
    private long visibleSectionsSum;
    private int visibleSectionsSamples;
    private volatile boolean done;

    private FrameRecorder(double durationSeconds, CameraPath path) {
        this.durationNanos = (long) (durationSeconds * 1e9);
        this.path = path;
    }

    /**
     * Starts recording at the next frame. Must be called on the render thread (use {@code context.runOnClient}).
     */
    public static FrameRecorder start(double durationSeconds, CameraPath path) {
        FrameRecorder recorder = new FrameRecorder(durationSeconds, path);
        current = recorder;
        return recorder;
    }

    /** Ends any recording in progress. Must be called on the render thread. */
    public static void stop() {
        current = null;
    }

    public static void onFrameStart(Minecraft client) {
        FrameRecorder recorder = current;

        if (recorder != null) {
            recorder.onFrame(client);
        }
    }

    private void onFrame(Minecraft client) {
        long now = System.nanoTime();

        if (this.startNanos == 0) {
            this.startNanos = now;
            this.heapStartMb = TestEnv.heapUsedMb();
            this.chunkBuildsAtStart = chunkBuildsCompleted;
        } else {
            this.addFrameTime((now - this.lastFrameNanos) / 1e6f);
        }

        this.lastFrameNanos = now;
        this.heapMaxMb = Math.max(this.heapMaxMb, TestEnv.heapUsedMb());

        if (now - this.startNanos >= this.durationNanos) {
            this.heapEndMb = TestEnv.heapUsedMb();
            this.chunkBuildsAtEnd = chunkBuildsCompleted;
            current = null;
            this.done = true;
            return;
        }

        if (this.frames % VISIBLE_SECTIONS_SAMPLE_INTERVAL == 0 && SodiumWorldRenderer.instanceNullable() != null) {
            this.visibleSectionsSum += SodiumWorldRenderer.instance().getVisibleChunkCount();
            this.visibleSectionsSamples++;
        }

        if (client.player != null) {
            this.path.apply(client.player, (now - this.startNanos) / 1e9);
        }
    }

    private void addFrameTime(float ms) {
        if (this.frames == this.frameTimesMs.length) {
            this.frameTimesMs = Arrays.copyOf(this.frameTimesMs, this.frames * 2);
        }

        this.frameTimesMs[this.frames++] = ms;
    }

    public boolean isDone() {
        return this.done;
    }

    public int frames() {
        return this.frames;
    }

    public long heapStartMb() {
        return this.heapStartMb;
    }

    public long heapEndMb() {
        return this.heapEndMb;
    }

    public long heapMaxMb() {
        return this.heapMaxMb;
    }

    public long chunkBuilds() {
        return this.chunkBuildsAtEnd - this.chunkBuildsAtStart;
    }

    public long meanVisibleSections() {
        return this.visibleSectionsSamples == 0 ? 0 : this.visibleSectionsSum / this.visibleSectionsSamples;
    }

    /**
     * Adds the benchmark.json fields of this recording to {@code result}: frames, frameTimeMs, fps, chunkBuilds,
     * visibleSections and heapUsedMb. Only valid once done.
     */
    public void addResults(Map<String, Object> result) {
        result.put("frames", this.frames());
        result.put("frameTimeMs", this.frameTimeStats());
        result.put("fps", Map.of("mean", TestEnv.round(1000.0 / this.meanFrameTimeMs())));
        result.put("chunkBuilds", Map.of("completed", this.chunkBuilds()));
        result.put("visibleSections", Map.of("mean", this.meanVisibleSections()));

        Map<String, Object> heap = new LinkedHashMap<>();
        heap.put("start", this.heapStartMb);
        heap.put("end", this.heapEndMb);
        heap.put("max", this.heapMaxMb);
        result.put("heapUsedMb", heap);
    }

    /**
     * Frame time statistics in milliseconds: mean, median, p95, p99, p999 and max. Only valid once done.
     */
    public Map<String, Object> frameTimeStats() {
        float[] sorted = Arrays.copyOf(this.frameTimesMs, this.frames);
        Arrays.sort(sorted);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("mean", TestEnv.round(this.meanFrameTimeMs()));
        stats.put("median", TestEnv.round(percentile(sorted, 0.5)));
        stats.put("p95", TestEnv.round(percentile(sorted, 0.95)));
        stats.put("p99", TestEnv.round(percentile(sorted, 0.99)));
        stats.put("p999", TestEnv.round(percentile(sorted, 0.999)));
        stats.put("max", TestEnv.round(sorted.length == 0 ? 0 : sorted[sorted.length - 1]));
        return stats;
    }

    public double meanFrameTimeMs() {
        double sum = 0;

        for (int i = 0; i < this.frames; i++) {
            sum += this.frameTimesMs[i];
        }

        return this.frames == 0 ? 0 : sum / this.frames;
    }

    /** Nearest-rank percentile of sorted values. */
    private static double percentile(float[] sorted, double p) {
        if (sorted.length == 0) {
            return 0;
        }

        int index = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.clamp(index, 0, sorted.length - 1)];
    }

    /**
     * Places the camera for a point in time. Called on the render thread at the start of every recorded frame.
     */
    @FunctionalInterface
    public interface CameraPath {
        void apply(LocalPlayer player, double seconds);

        static CameraPath fixed(Pose pose) {
            return (player, seconds) -> pose.applyTo(player);
        }

        /** One full turn (360 degrees) over {@code durationSeconds}, at a fixed position. */
        static CameraPath rotate(Pose pose, double durationSeconds) {
            return (player, seconds) -> pose.withYaw(pose.yaw() + (float) (360.0 * seconds / durationSeconds))
                    .applyTo(player);
        }

        /**
         * Straight line in the direction of the pose's yaw (horizontally) at constant speed. With {@code loopSeconds}
         * greater than zero, the camera jumps back to the start every {@code loopSeconds}.
         */
        static CameraPath fly(Pose pose, double blocksPerSecond, double loopSeconds) {
            double yawRadians = Math.toRadians(pose.yaw());
            double dirX = -Math.sin(yawRadians);
            double dirZ = Math.cos(yawRadians);

            return (player, seconds) -> {
                double t = loopSeconds > 0 ? seconds % loopSeconds : seconds;
                double distance = t * blocksPerSecond;
                pose.withPosition(pose.x() + dirX * distance, pose.y(), pose.z() + dirZ * distance)
                        .applyTo(player);
            };
        }
    }
}
