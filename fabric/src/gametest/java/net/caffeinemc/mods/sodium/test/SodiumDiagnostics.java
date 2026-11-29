package net.caffeinemc.mods.sodium.test;

import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.util.FogStorage;
import net.minecraft.client.Minecraft;

import java.lang.management.ManagementFactory;

/**
 * Kept apart from the test class so that the test also runs when Sodium is disabled.
 */
final class SodiumDiagnostics {
    /**
     * Schedules a rebuild of every section within the given distance of the camera, without restarting the renderer.
     */
    static void rebuildAll(int chunkDistance) {
        var minecraft = Minecraft.getInstance();
        var level = minecraft.level;
        var center = minecraft.player.blockPosition();
        int chunkX = center.getX() >> 4;
        int chunkZ = center.getZ() >> 4;

        SodiumWorldRenderer.instance().scheduleRebuildForChunks(
                chunkX - chunkDistance, level.getMinSectionY(), chunkZ - chunkDistance,
                chunkX + chunkDistance, level.getMaxSectionY(), chunkZ + chunkDistance, false);
    }

    /**
     * @return The CPU time in nanoseconds which the chunk meshing threads have used since they were started
     */
    static long workerCpuTime() {
        var threads = ManagementFactory.getThreadMXBean();
        long total = 0;

        for (long id : threads.getAllThreadIds()) {
            var info = threads.getThreadInfo(id);

            if (info != null && info.getThreadName().startsWith("Chunk Render Task Executor")) {
                total += Math.max(0, threads.getThreadCpuTime(id));
            }
        }

        return total;
    }

    static String describe() {
        var renderer = SodiumWorldRenderer.instance();
        var fog = ((FogStorage) Minecraft.getInstance().gameRenderer).sodium$getFogParameters();

        return "visibleChunks=" + renderer.getVisibleChunkCount() + " fog=" + fog + " debug="
                + renderer.getDebugStrings(true);
    }
}
