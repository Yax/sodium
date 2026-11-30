package net.caffeinemc.mods.sodium.testenv.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.caffeinemc.mods.sodium.testenv.TestEnv;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BannerRenderer.class)
public class BannerRendererMixin {
    /** Banners sway with the game time, which differs between runs; use a fixed time while screenshots are taken. */
    @ModifyExpressionValue(
            method = "extractRenderState(Lnet/minecraft/world/level/block/entity/BannerBlockEntity;" +
                    "Lnet/minecraft/client/renderer/blockentity/state/BannerRenderState;F" +
                    "Lnet/minecraft/world/phys/Vec3;" +
                    "Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getGameTime()J"))
    private long testenv$fixedGameTime(long gameTime) {
        return TestEnv.freezeAnimations ? 0L : gameTime;
    }
}
