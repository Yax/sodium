package net.caffeinemc.mods.sodium.testenv;

import net.fabricmc.api.ClientModInitializer;

/**
 * Forwards {@code sodium.testenv.drawBackend} to Sodium's {@code sodium.debug.drawBackend} switch. This runs while the
 * client starts, long before Sodium chooses its draw path (when the first world is rendered).
 */
public class TestEnvClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        System.setProperty("sodium.debug.drawBackend", TestEnv.DRAW_BACKEND);
        TestEnv.LOGGER.info("Suites {}, draw backend {}, output {}", TestEnv.SUITES, TestEnv.DRAW_BACKEND,
                System.getProperty("sodium.testenv.outputDir"));
    }
}
