package net.caffeinemc.mods.sodium.test;

import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.util.FogStorage;
import net.minecraft.client.Minecraft;

/**
 * Kept apart from the test class so that the test also runs when Sodium is disabled.
 */
final class SodiumDiagnostics {
    static String describe() {
        var renderer = SodiumWorldRenderer.instance();
        var fog = ((FogStorage) Minecraft.getInstance().gameRenderer).sodium$getFogParameters();

        return "visibleChunks=" + renderer.getVisibleChunkCount() + " fog=" + fog + " debug="
                + renderer.getDebugStrings(true);
    }
}
