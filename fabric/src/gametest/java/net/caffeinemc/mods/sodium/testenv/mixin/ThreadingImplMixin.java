package net.caffeinemc.mods.sodium.testenv.mixin;

import net.caffeinemc.mods.sodium.testenv.FrameRecorder;
import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Times the gametest tick synchronisation on the render thread for benchmark recordings (FrameRecorder): from the
 * start of {@code enterPhase(PHASE_TEST)} to the end of {@code enterPhase(PHASE_TICK)}, i.e. waiting for the test
 * thread, running its tasks and waiting for the integrated server's tick.
 */
@Mixin(value = ThreadingImpl.class, remap = false)
public class ThreadingImplMixin {
    @Unique
    private static long testenv$syncStart;

    @Inject(method = "enterPhase", at = @At("HEAD"))
    private static void testenv$onEnterPhase(int phase, CallbackInfo ci) {
        if (phase == ThreadingImpl.PHASE_TEST && FrameRecorder.isTiming()) {
            testenv$syncStart = System.nanoTime();
        }
    }

    @Inject(method = "enterPhase", at = @At("RETURN"))
    private static void testenv$onPhaseEntered(int phase, CallbackInfo ci) {
        if (phase == ThreadingImpl.PHASE_TICK && testenv$syncStart != 0 && FrameRecorder.isTiming()) {
            FrameRecorder.addWait(FrameRecorder.TICK_SYNC, System.nanoTime() - testenv$syncStart);
            testenv$syncStart = 0;
        }
    }
}
