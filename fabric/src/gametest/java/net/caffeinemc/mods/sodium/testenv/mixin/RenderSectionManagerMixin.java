package net.caffeinemc.mods.sodium.testenv.mixin;

import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.BuilderTaskOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.testenv.FrameRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;

@Mixin(value = RenderSectionManager.class, remap = false)
public class RenderSectionManagerMixin {
    /** Counts finished mesh builds (sort-only results are not counted) as they are handed to the render thread. */
    @Inject(method = "collectChunkBuildResults", at = @At("RETURN"))
    private void testenv$countBuilds(CallbackInfoReturnable<ArrayList<BuilderTaskOutput>> cir) {
        for (BuilderTaskOutput output : cir.getReturnValue()) {
            if (output instanceof ChunkBuildOutput) {
                FrameRecorder.chunkBuildsCompleted++;
            }
        }
    }
}
