package net.caffeinemc.mods.sodium.testenv.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuSurface;
import net.caffeinemc.mods.sodium.testenv.FrameRecorder;
import net.fabricmc.fabric.impl.client.gametest.util.WindowHooks;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class MinecraftMixin {
    @Shadow
    @Final
    private GpuSurface windowSurface;

    @Shadow
    private boolean windowSurfaceNeedsReconfiguring;

    /** {@code runTick} is one iteration of the render loop, i.e. one frame. */
    @Inject(method = "runTick", at = @At("HEAD"))
    private void testenv$onFrameStart(boolean advanceGameTime, CallbackInfo ci) {
        FrameRecorder.onFrameStart((Minecraft) (Object) this);
    }

    /**
     * Reconfigures the swapchain when the real window size changed. The client gametest framework cancels the
     * window's framebuffer resize events (it fakes the window size) but blits the frame to the real framebuffer size,
     * so after a window resize (TestEnv.resizeWindow) the blit would overrun the old, smaller swapchain images, which
     * kills the GPU channel on nouveau.
     */
    @Inject(method = "renderFrame", at = @At("HEAD"))
    private void testenv$reconfigureSurfaceOnResize(boolean advanceGameTime, CallbackInfo ci) {
        WindowHooks window = (WindowHooks) (Object) ((Minecraft) (Object) this).getWindow();
        this.windowSurface.currentConfiguration().ifPresent(configuration -> {
            if (configuration.width() != window.fabric_getRealFramebufferWidth() ||
                    configuration.height() != window.fabric_getRealFramebufferHeight()) {
                this.windowSurfaceNeedsReconfiguring = true;
            }
        });
    }

    // Per-frame breakdown of benchmark recordings (FrameRecorder): time in the blocking calls of renderFrame, and GPU
    // timestamps around the frame's rendering. Outside a recording these only call through.

    @WrapOperation(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuSurface;acquireNextTexture()V"))
    private void testenv$timeAcquire(GpuSurface surface, Operation<Void> original) {
        if (!FrameRecorder.isTiming()) {
            original.call(surface);
            return;
        }

        long start = System.nanoTime();
        original.call(surface);
        FrameRecorder.addWait(FrameRecorder.ACQUIRE, System.nanoTime() - start);
        FrameRecorder.onSwapchainAcquired();
    }

    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuSurface;blitFromTexture(" +
                    "Lcom/mojang/renderpearl/api/commands/CommandEncoder;" +
                    "Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"))
    private void testenv$beforeBlit(boolean advanceGameTime, CallbackInfo ci) {
        FrameRecorder.beforeSwapchainBlit();
    }

    @WrapOperation(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;submit()V"))
    private void testenv$timeSubmit(CommandEncoder encoder, Operation<Void> original) {
        if (!FrameRecorder.isTiming()) {
            original.call(encoder);
            return;
        }

        long start = System.nanoTime();
        original.call(encoder);
        FrameRecorder.addWait(FrameRecorder.SUBMIT, System.nanoTime() - start);
    }

    @WrapOperation(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuSurface;present()V"))
    private void testenv$timePresent(GpuSurface surface, Operation<Void> original) {
        if (!FrameRecorder.isTiming()) {
            original.call(surface);
            return;
        }

        long start = System.nanoTime();
        original.call(surface);
        FrameRecorder.addWait(FrameRecorder.PRESENT, System.nanoTime() - start);
    }
}
