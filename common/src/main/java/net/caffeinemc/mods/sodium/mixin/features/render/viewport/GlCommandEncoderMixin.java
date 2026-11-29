package net.caffeinemc.mods.sodium.mixin.features.render.viewport;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.caffeinemc.mods.sodium.client.gpu.device.context.GlViewportCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlCommandEncoder")
public class GlCommandEncoderMixin {
    @WrapWithCondition(
            method = { "createRenderPass", "presentTexture" },
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL33C;glViewport(IIII)V")
    )
    private boolean skipRedundantViewport(int x, int y, int width, int height) {
        return GlViewportCache.shouldSetViewport(x, y, width, height);
    }
}
