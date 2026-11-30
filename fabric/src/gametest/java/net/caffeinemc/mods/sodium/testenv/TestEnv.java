package net.caffeinemc.mods.sodium.testenv;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import net.caffeinemc.mods.sodium.client.gpu.device.backend.DrawBackend;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.impl.client.gametest.util.WindowHooks;
import net.minecraft.SharedConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings of the test run (from {@code sodium.testenv.*} system properties, see testenv/DESIGN.md) and output helpers.
 */
public final class TestEnv {
    public static final Logger LOGGER = LoggerFactory.getLogger("Sodium-TestEnv");

    public static final List<String> SUITES = list(System.getProperty("sodium.testenv.suites", "regression"));
    public static final int BENCHMARK_SECONDS = Integer.getInteger("sodium.testenv.benchmarkSeconds", 30);
    public static final int ENDURANCE_MINUTES = Integer.getInteger("sodium.testenv.enduranceMinutes", 30);
    public static final String DRAW_BACKEND = System.getProperty("sodium.testenv.drawBackend", "auto")
            .toLowerCase(Locale.ROOT);
    /**
     * Names of the scenes, scenarios and suites to run (empty: everything in {@link #SUITES}). A suite name selects
     * the whole suite.
     */
    public static final List<String> ONLY = list(System.getProperty("sodium.testenv.only", ""));
    /** Window size for benchmarks and endurance ({@code WxH}), or null for each scenario's own default. */
    public static final WindowSize WINDOW = WindowSize.parse(System.getProperty("sodium.testenv.window", ""));

    /** Window size of the regression scenes. Fixed, so that the reference screenshots stay valid. */
    public static final WindowSize REGRESSION_WINDOW = new WindowSize(854, 480);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /**
     * While true, texture animations, particles and banner movement are frozen so that screenshots are reproducible.
     * Set from the start of the game when the regression suite runs, and cleared when it ends.
     */
    public static volatile boolean freezeAnimations = isSuiteEnabled("regression");

    /** Render distance of the regression scenes, also reported in environment.json. */
    public static final int RENDER_DISTANCE = 8;

    private static boolean environmentWritten;

    private TestEnv() {
    }

    /**
     * Writes environment.json, once per game launch. Also checks that a forced draw backend is the one Sodium uses.
     */
    public static void writeEnvironmentOnce(ClientGameTestContext context) {
        if (environmentWritten) {
            return;
        }

        environmentWritten = true;

        Map<String, Object> environment = context.computeOnClient(client -> {
            DeviceInfo device = RenderSystem.getDevice().getDeviceInfo();
            DrawBackend backend = DrawBackend.BACKEND;

            checkOnlyNames();

            if (!DRAW_BACKEND.equals("auto") && !backend.name().toLowerCase(Locale.ROOT).equals(DRAW_BACKEND)) {
                throw new IllegalStateException("Requested draw backend " + DRAW_BACKEND + " but Sodium uses " +
                        backend);
            }

            Map<String, Object> map = new LinkedHashMap<>();
            map.put("graphicsBackend", device.backendName().toLowerCase(Locale.ROOT).contains("vulkan") ?
                    "vulkan" : "opengl");
            map.put("drawBackend", backend.name());
            map.put("driver", device.driverInfo());
            map.put("device", device.name() + " (" + device.vendorName() + ")");
            map.put("windowWidth", client.getWindow().getWidth());
            map.put("windowHeight", client.getWindow().getHeight());
            map.put("renderDistance", RENDER_DISTANCE);
            map.put("minecraftVersion", SharedConstants.getCurrentVersion().name());
            map.put("javaVersion", System.getProperty("java.version"));
            map.put("suites", SUITES);
            map.put("only", ONLY);
            map.put("regressionWindow", REGRESSION_WINDOW.toString());
            map.put("benchmarkWindow", WINDOW == null ? "default" : WINDOW.toString());
            map.put("presentMode", client.windowSurface().currentConfiguration()
                    .map(configuration -> configuration.presentMode().name()).orElse("none"));
            map.put("supportedPresentModes", client.windowSurface().supportedPresentModes().stream()
                    .map(Enum::name).toList());
            return map;
        });

        writeJson("environment.json", environment);
    }

    /**
     * Writes worldgen.json: chunks generated in this launch so far (must be 0, see {@link WorldgenGuard}) and how often
     * each generation step ran.
     */
    public static void writeWorldgen() {
        Map<String, Object> worldgen = new LinkedHashMap<>();
        worldgen.put("worldgenChunks", WorldgenGuard.generatedChunks());
        worldgen.put("steps", WorldgenGuard.stepCounts());
        writeJson("worldgen.json", worldgen);

        if (WorldgenGuard.generatedChunks() > 0) {
            LOGGER.error("{} chunks were generated during this launch; tests must only use the pre-generated world",
                    WorldgenGuard.generatedChunks());
        }
    }

    public static boolean isSuiteEnabled(String suite) {
        return SUITES.contains(suite);
    }

    /** True if the scene or scenario {@code name} of {@code suite} should run (see {@link #ONLY}). */
    public static boolean isSelected(String suite, String name) {
        return ONLY.isEmpty() || ONLY.contains(suite) || ONLY.contains(name);
    }

    /** True if the suite is enabled and at least one of its scenes/scenarios is selected. */
    public static boolean isSuiteSelected(String suite, List<String> names) {
        return isSuiteEnabled(suite) && names.stream().anyMatch(name -> isSelected(suite, name));
    }

    /** Fails on a name in {@link #ONLY} that no suite knows, so that a typo doesn't silently run nothing. */
    private static void checkOnlyNames() {
        for (String name : ONLY) {
            boolean known = name.equals("regression") || name.equals("benchmark") || name.equals("endurance") ||
                    RegressionTest.SCENE_NAMES.contains(name) || BenchmarkTest.SCENARIO_NAMES.contains(name);

            if (!known) {
                throw new IllegalArgumentException("sodium.testenv.only: unknown scene or scenario '" + name +
                        "' (scenes: " + RegressionTest.SCENE_NAMES + ", scenarios: " + BenchmarkTest.SCENARIO_NAMES +
                        ", or a suite name)");
            }
        }
    }

    private static List<String> list(String value) {
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    /**
     * Sets the size the game renders at (the framework's fake window size) and the size of the real window, then
     * waits until the main render target has that size.
     */
    public static void resizeWindow(ClientGameTestContext context, WindowSize size) {
        context.runOnClient(client -> {
            // Like TestInput.resizeWindow, plus resizing the render target in the same frame (the game would only
            // do it later), so that no frame draws at the new size into the old target.
            ((WindowHooks) (Object) client.getWindow()).fabric_resize(size.width(), size.height());
            client.gameRenderer.resize(size.width(), size.height());
        });
        // The real window follows asynchronously; MinecraftMixin reconfigures the swapchain when it has.
        context.waitFor(client -> {
            WindowHooks hooks = (WindowHooks) (Object) client.getWindow();
            var target = client.gameRenderer.mainRenderTarget();
            var surface = client.windowSurface().currentConfiguration();
            return target.width == size.width() && target.height == size.height() && surface.isPresent() &&
                    surface.get().width() == hooks.fabric_getRealFramebufferWidth() &&
                    surface.get().height() == hooks.fabric_getRealFramebufferHeight();
        }, 20 * 10);
        context.waitTicks(2);
    }

    /** The real (on-screen) framebuffer size, which differs from the render size if the window could not grow. */
    public static WindowSize realWindowSize(ClientGameTestContext context) {
        return context.computeOnClient(client -> {
            WindowHooks hooks = (WindowHooks) (Object) client.getWindow();
            return new WindowSize(hooks.fabric_getRealFramebufferWidth(), hooks.fabric_getRealFramebufferHeight());
        });
    }

    public record WindowSize(int width, int height) {
        /** Parses {@code WxH}; an empty string gives null. */
        static WindowSize parse(String value) {
            if (value.isBlank()) {
                return null;
            }

            String[] parts = value.trim().toLowerCase(Locale.ROOT).split("x");

            if (parts.length != 2) {
                throw new IllegalArgumentException("Window size must be WxH, got '" + value + "'");
            }

            return new WindowSize(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        }

        @Override
        public String toString() {
            return this.width + "x" + this.height;
        }
    }

    public static Path outputDir() {
        String dir = System.getProperty("sodium.testenv.outputDir");

        if (dir == null || dir.isBlank()) {
            throw new IllegalStateException("The system property sodium.testenv.outputDir is required");
        }

        Path path = Path.of(dir).toAbsolutePath();

        try {
            Files.createDirectories(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        return path;
    }

    /**
     * Writes {@code value} as JSON to {@code fileName} in the output directory, atomically (via a .tmp file).
     */
    public static void writeJson(String fileName, Object value) {
        Path target = outputDir().resolve(fileName);
        Path temp = target.resolveSibling(fileName + ".tmp");

        try {
            Files.writeString(temp, GSON.toJson(value) + "\n", StandardCharsets.UTF_8);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        LOGGER.info("Wrote {}", target);
    }

    public static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    public static long heapUsedMb() {
        Runtime runtime = Runtime.getRuntime();
        return (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024);
    }
}
