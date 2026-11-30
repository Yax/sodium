package net.caffeinemc.mods.sodium.testenv.mixin;

import net.caffeinemc.mods.sodium.testenv.TestEnv;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureAtlas.class)
public class TextureAtlasMixin {
    /** Keeps animated textures (water, lava, fire, ...) on their first frame while screenshots are taken. */
    @Inject(method = "cycleAnimationFrames", at = @At("HEAD"), cancellable = true)
    private void testenv$freezeAnimations(CallbackInfo ci) {
        if (TestEnv.freezeAnimations) {
            ci.cancel();
        }
    }
}
