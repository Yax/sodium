package net.caffeinemc.mods.sodium.testenv;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalLong;

/**
 * Records the time between successive frame starts on the render thread and moves the camera along a time-driven
 * path. All recording happens on the render thread ({@link #onFrameStart}, called from a mixin at the start of
 * {@code Minecraft.runTick}); the test thread starts a recording and waits until {@link #isDone()}.
 * <p>
 * Each frame is also split into the time the render thread spends in the blocking calls of {@code renderFrame}
 * (swapchain acquire, submit, present) and in the gametest tick synchronisation, reported by the mixins through
 * {@link #addWait}; GPU time comes from two timestamp queries per frame (after acquire, before the swapchain blit),
 * read back a few frames later without blocking. Nothing is timed or written to the GPU outside a recording.
 */
public final class FrameRecorder {
    /** Completed chunk mesh builds since the game started; incremented on the render thread. */
    public static long chunkBuildsCompleted;

    private static volatile FrameRecorder current;

    private static final int VISIBLE_SECTIONS_SAMPLE_INTERVAL = 16;

    /** Indices for {@link #addWait}. */
    public static final int ACQUIRE = 0, SUBMIT = 1, PRESENT = 2, TICK_SYNC = 3;
    private static final String[] WAIT_NAMES = {"acquireMs", "submitMs", "presentMs", "tickSyncMs"};

    /** Frames whose GPU timestamps can be in flight at once; each uses two queries of {@link #gpuQueries}. */
    private static final int GPU_SLOTS = 4;
    private static GpuQueryPool gpuQueries;
    private static final FrameRecorder[] gpuSlotOwners = new FrameRecorder[GPU_SLOTS];
    private static long gpuWritten; // frames whose two timestamps were written
    private static long gpuRead; // of those, frames whose timestamps were read back
    private static boolean gpuStarted; // start timestamp written in the current frame

    private static final int HISTOGRAM_BUCKETS = 50; // 1 ms each, plus one overflow bucket

    private final long durationNanos;
    private final CameraPath path;

    private float[] frameTimesMs = new float[4096];
    private long[][] waitNanos = new long[WAIT_NAMES.length][4096];
    private final long[] frameWaitNanos = new long[WAIT_NAMES.length]; // of the frame in progress
    private long[] gpuNanos = new long[4096];
    private int gpuSamples;
    private final Thread renderThread = Thread.currentThread();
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

        Arrays.fill(this.frameWaitNanos, 0);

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

            for (int i = 0; i < this.waitNanos.length; i++) {
                this.waitNanos[i] = Arrays.copyOf(this.waitNanos[i], this.frames * 2);
            }
        }

        for (int i = 0; i < this.waitNanos.length; i++) {
            this.waitNanos[i][this.frames] = this.frameWaitNanos[i];
        }

        this.frameTimesMs[this.frames++] = ms;
    }

    /** The recording in progress if called on the render thread after its first frame started, else null. */
    private static FrameRecorder active() {
        FrameRecorder recorder = current;
        return recorder != null && recorder.startNanos != 0 && Thread.currentThread() == recorder.renderThread ?
                recorder : null;
    }

    /** Whether the blocking calls are being timed; when false, the mixins call through without timing. */
    public static boolean isTiming() {
        return active() != null;
    }

    /** Adds time spent in one of the blocking calls ({@link #ACQUIRE}, ...) to the frame in progress. */
    public static void addWait(int kind, long nanos) {
        FrameRecorder recorder = active();

        if (recorder != null) {
            recorder.frameWaitNanos[kind] += nanos;
        }
    }

    /**
     * Called after the swapchain image is acquired: reads back finished GPU timestamps and, if a query slot is free,
     * writes the start timestamp of this frame.
     */
    public static void onSwapchainAcquired() {
        FrameRecorder recorder = active();

        if (recorder == null) {
            return;
        }

        if (gpuQueries == null) {
            gpuQueries = RenderSystem.getDevice().createTimestampQueryPool(GPU_SLOTS * 2);
        }

        readGpuTimestamps();

        if (gpuWritten - gpuRead < GPU_SLOTS) {
            int slot = (int) (gpuWritten % GPU_SLOTS);
            RenderSystem.getDevice().createCommandEncoder().writeTimestamp(gpuQueries, slot * 2);
            gpuSlotOwners[slot] = recorder;
            gpuStarted = true;
        }
    }

    /** Called just before the frame is blitted to the swapchain: writes the end timestamp of this frame. */
    public static void beforeSwapchainBlit() {
        if (gpuStarted) {
            gpuStarted = false;
            int slot = (int) (gpuWritten % GPU_SLOTS);
            RenderSystem.getDevice().createCommandEncoder().writeTimestamp(gpuQueries, slot * 2 + 1);
            gpuWritten++;
        }
    }

    /** Reads the oldest written timestamp pairs that are available, in order, without waiting for the GPU. */
    private static void readGpuTimestamps() {
        float period = RenderSystem.getDevice().getDeviceInfo().timestampPeriod();

        while (gpuRead < gpuWritten) {
            int slot = (int) (gpuRead % GPU_SLOTS);
            OptionalLong[] values = gpuQueries.getValues(slot * 2, 2);

            if (values[0].isEmpty() || values[1].isEmpty()) {
                return;
            }

            long nanos = (long) ((values[1].getAsLong() - values[0].getAsLong()) * (double) period);
            FrameRecorder owner = gpuSlotOwners[slot];

            if (owner != null && owner == current) {
                owner.addGpuTime(nanos);
            }

            gpuSlotOwners[slot] = null;
            gpuRead++;
        }
    }

    private void addGpuTime(long nanos) {
        if (this.gpuSamples == this.gpuNanos.length) {
            this.gpuNanos = Arrays.copyOf(this.gpuNanos, this.gpuSamples * 2);
        }

        this.gpuNanos[this.gpuSamples++] = nanos;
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
     * Adds the benchmark.json fields of this recording to {@code result}: frames, frameTimeMs, the per-frame breakdown
     * (acquireMs, submitMs, presentMs, tickSyncMs, cpuMs, gpuMs), frameTimeHistogramMs, fps, chunkBuilds,
     * visibleSections and heapUsedMb. Only valid once done.
     */
    public void addResults(Map<String, Object> result) {
        result.put("frames", this.frames());
        result.put("frameTimeMs", this.frameTimeStats());

        long[] cpuNanos = new long[this.frames];

        for (int frame = 0; frame < this.frames; frame++) {
            cpuNanos[frame] = (long) (this.frameTimesMs[frame] * 1e6);
        }

        for (int i = 0; i < WAIT_NAMES.length; i++) {
            result.put(WAIT_NAMES[i], nanosStats(this.waitNanos[i], this.frames));

            for (int frame = 0; frame < this.frames; frame++) {
                cpuNanos[frame] -= this.waitNanos[i][frame];
            }
        }

        result.put("cpuMs", nanosStats(cpuNanos, this.frames));
        Map<String, Object> gpu = nanosStats(this.gpuNanos, this.gpuSamples);
        gpu.put("samples", this.gpuSamples);
        result.put("gpuMs", gpu);

        int[] histogram = new int[HISTOGRAM_BUCKETS + 1];

        for (int frame = 0; frame < this.frames; frame++) {
            histogram[Math.min((int) this.frameTimesMs[frame], HISTOGRAM_BUCKETS)]++;
        }

        result.put("frameTimeHistogramMs", histogram);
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

    /** Statistics in milliseconds of the first {@code count} values (nanoseconds): mean, median, p95, p99, max. */
    private static Map<String, Object> nanosStats(long[] nanos, int count) {
        float[] sorted = new float[count];
        double sum = 0;

        for (int i = 0; i < count; i++) {
            sorted[i] = nanos[i] / 1e6f;
            sum += sorted[i];
        }

        Arrays.sort(sorted);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("mean", TestEnv.round(count == 0 ? 0 : sum / count));
        stats.put("median", TestEnv.round(percentile(sorted, 0.5)));
        stats.put("p95", TestEnv.round(percentile(sorted, 0.95)));
        stats.put("p99", TestEnv.round(percentile(sorted, 0.99)));
        stats.put("max", TestEnv.round(count == 0 ? 0 : sorted[count - 1]));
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
