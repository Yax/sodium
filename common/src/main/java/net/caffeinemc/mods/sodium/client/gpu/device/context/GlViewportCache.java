package net.caffeinemc.mods.sodium.client.gpu.device.context;

/**
 * Tracks the viewport last set on the OpenGL context, so that the OpenGL backend can skip calls to
 * {@code glViewport} which would not change it. Every {@code glViewport} call made by the OpenGL backend must be
 * routed through {@link #shouldSetViewport(int, int, int, int)}, otherwise the tracked state becomes stale.
 */
public final class GlViewportCache {
    private static int lastX;
    private static int lastY;
    private static int lastWidth;
    private static int lastHeight;

    private GlViewportCache() {
    }

    /**
     * Records the viewport that is about to be set.
     *
     * @return False if the given viewport is already set, and the call to {@code glViewport} can be skipped
     */
    public static boolean shouldSetViewport(int x, int y, int width, int height) {
        if (x == lastX && y == lastY && width == lastWidth && height == lastHeight) {
            return false;
        }

        lastX = x;
        lastY = y;
        lastWidth = width;
        lastHeight = height;

        return true;
    }
}
