package net.caffeinemc.mods.sodium.testenv.mixin;

import net.caffeinemc.mods.sodium.testenv.TestEnv;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
public class ParticleEngineMixin {
    /** Random particles (falling leaves, lava pops, drips, ...) would make screenshots differ. */
    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void testenv$dropParticles(Particle particle, CallbackInfo ci) {
        if (TestEnv.freezeAnimations) {
            ci.cancel();
        }
    }
}
