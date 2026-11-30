package net.caffeinemc.mods.sodium.testenv.mixin;

import net.caffeinemc.mods.sodium.testenv.FrameRecorder;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class MinecraftMixin {
    /** {@code runTick} is one iteration of the render loop, i.e. one frame. */
    @Inject(method = "runTick", at = @At("HEAD"))
    private void testenv$onFrameStart(boolean advanceGameTime, CallbackInfo ci) {
        FrameRecorder.onFrameStart((Minecraft) (Object) this);
    }
}
