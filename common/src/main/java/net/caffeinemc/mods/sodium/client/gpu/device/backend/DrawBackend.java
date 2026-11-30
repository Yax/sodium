package net.caffeinemc.mods.sodium.client.gpu.device.backend;

import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import net.caffeinemc.mods.sodium.mixin.core.GpuDeviceAccessor;

import java.util.Locale;

public enum DrawBackend {
    OPENGL,
    VK_MULTIDRAW,
    VK_INDIRECT;

    public static final DrawBackend BACKEND = chooseBackend();

    private static DrawBackend chooseBackend() {
        GpuDevice device = RenderSystem.getDevice();
        boolean vulkan = ((GpuDeviceAccessor) device).sodium$getBackend() instanceof VulkanDevice;
        boolean multiDraw = vulkan && device.getDeviceInfo().features().multiDrawDirectInterleaved();
        boolean indirect = vulkan && device.getDeviceInfo().features().multiDrawIndirect();

        // Debug switch for testing a specific draw path; "auto" (or unset) keeps the automatic choice.
        String forced = System.getProperty("sodium.debug.drawBackend", "auto");

        return switch (forced.toLowerCase(Locale.ROOT)) {
            case "auto" -> {
                if (!vulkan) {
                    yield DrawBackend.OPENGL;
                } else if (multiDraw) {
                    yield DrawBackend.VK_MULTIDRAW;
                } else if (indirect) {
                    yield DrawBackend.VK_INDIRECT;
                } else {
                    throw new IllegalStateException(
                            "Somehow, none of the multidraw backends are supported by this device.");
                }
            }
            case "opengl" -> requireSupported(DrawBackend.OPENGL, !vulkan, "the OpenGL graphics backend");
            case "vk_multidraw" -> requireSupported(DrawBackend.VK_MULTIDRAW, multiDraw,
                    "the Vulkan graphics backend and VK_EXT_multi_draw");
            case "vk_indirect" -> requireSupported(DrawBackend.VK_INDIRECT, indirect,
                    "the Vulkan graphics backend and multiDrawIndirect");
            default -> throw new IllegalStateException("Unknown value for sodium.debug.drawBackend: " + forced +
                    " (expected auto, opengl, vk_multidraw or vk_indirect)");
        };
    }

    private static DrawBackend requireSupported(DrawBackend backend, boolean supported, String requirement) {
        if (!supported) {
            throw new IllegalStateException("sodium.debug.drawBackend forces " + backend + ", which requires " +
                    requirement + ", but the current device does not support it");
        }

        return backend;
    }

    public String getName() {
        return switch (this) {
            case OPENGL -> "gl_multidraw (sodium)";
            case VK_MULTIDRAW -> "ext_multidraw (sodium)";
            case VK_INDIRECT -> "indirect (sodium)";
        };
    }
}
