package net.caffeinemc.mods.sodium.testenv.mixin;

import net.caffeinemc.mods.sodium.testenv.WorldgenGuard;
import net.minecraft.util.StaticCache2D;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/**
 * Feeds {@link WorldgenGuard}. {@code ChunkStep.apply} runs the step's task only if the chunk's saved status is before
 * the step's target status (checked here the same way); loading an already generated chunk runs no task.
 */
@Mixin(ChunkStep.class)
public class ChunkStepMixin {
    @Shadow
    @Final
    private ChunkStatus targetStatus;

    @Inject(method = "apply", at = @At("HEAD"))
    private void testenv$countGeneration(WorldGenContext context, StaticCache2D<GenerationChunkHolder> cache,
                                         ChunkAccess chunk, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (chunk.getPersistedStatus().isBefore(this.targetStatus)) {
            WorldgenGuard.onStep(context.level().dimension(), chunk.getPos(), this.targetStatus);
        }
    }
}
