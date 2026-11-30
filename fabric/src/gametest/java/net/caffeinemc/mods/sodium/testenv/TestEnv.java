package net.caffeinemc.mods.sodium.testenv;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import net.caffeinemc.mods.sodium.client.gpu.device.backend.DrawBackend;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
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

    public static final List<String> SUITES = Arrays.stream(System.getProperty("sodium.testenv.suites", "regression")
                    .split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .toList();
    public static final int BENCHMARK_SECONDS = Integer.getInteger("sodium.testenv.benchmarkSeconds", 30);
    public static final int ENDURANCE_MINUTES = Integer.getInteger("sodium.testenv.enduranceMinutes", 30);
    public static final String DRAW_BACKEND = System.getProperty("sodium.testenv.drawBackend", "auto")
            .toLowerCase(Locale.ROOT);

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
            return map;
        });

        writeJson("environment.json", environment);
    }

    public static boolean isSuiteEnabled(String suite) {
        return SUITES.contains(suite);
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
