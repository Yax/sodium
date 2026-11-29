package net.caffeinemc.mods.sodium.client.world.biome;

import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.caffeinemc.mods.sodium.client.world.cloned.ChunkRenderContext;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.jspecify.annotations.Nullable;

/**
 * Provides per-block biome lookups for the 3x3x3 neighbourhood of sections around the section being meshed.
 *
 * <p>The client stores biomes at block resolution (one entry per block in each 16x16x16 section), so a lookup is a
 * direct read from the copied biome container of the section containing the block. This matches vanilla's
 * {@code LevelReader#getBiome}: the Y coordinate is clamped to the build height of the level, and sections without
 * biome data fall back to plains, which is what vanilla returns for chunks that are not loaded.
 *
 * <p>The biome containers are the copies held by the {@link net.caffeinemc.mods.sodium.client.world.cloned.ClonedChunkSection
 * cloned sections}, which are never modified, so reading them from a meshing thread is safe.
 */
public class LevelBiomeSlice {
    private static final int SECTIONS_PER_AXIS = 3;
    private static final int SIZE = SECTIONS_PER_AXIS * 16;

    @SuppressWarnings("unchecked")
    private final @Nullable PalettedContainerRO<Holder<Biome>>[] biomeData =
            new PalettedContainerRO[SECTIONS_PER_AXIS * SECTIONS_PER_AXIS * SECTIONS_PER_AXIS];

    private Holder<Biome> defaultBiome;

    // The minimum block coordinates of the slice
    private int originBlockX, originBlockY, originBlockZ;

    // The range of block Y coordinates that are both inside the slice and inside the build height of the level
    private int minBlockY, maxBlockY;

    public void update(ClientLevel level, ChunkRenderContext context) {
        this.originBlockX = context.getOrigin().minBlockX() - 16;
        this.originBlockY = context.getOrigin().minBlockY() - 16;
        this.originBlockZ = context.getOrigin().minBlockZ() - 16;

        this.minBlockY = Math.max(level.getMinY(), this.originBlockY);
        this.maxBlockY = Math.min(level.getMaxY(), this.originBlockY + SIZE - 1);

        this.defaultBiome = level.registryAccess()
                .lookupOrThrow(Registries.BIOME)
                .getOrThrow(Biomes.PLAINS);

        var sections = context.getSections();

        for (int sectionIndex = 0; sectionIndex < this.biomeData.length; sectionIndex++) {
            this.biomeData[sectionIndex] = sections[sectionIndex].getBiomeData();
        }
    }

    /**
     * Returns the biome at the given block position. Positions outside the slice on the X or Z axis are clamped to the
     * nearest block inside it.
     */
    public Holder<Biome> getBiome(int blockX, int blockY, int blockZ) {
        int relBlockX = clamp(blockX - this.originBlockX, 0, SIZE - 1);
        int relBlockY = clamp(blockY, this.minBlockY, this.maxBlockY) - this.originBlockY;
        int relBlockZ = clamp(blockZ - this.originBlockZ, 0, SIZE - 1);

        var container = this.biomeData[LevelSlice.getLocalSectionIndex(relBlockX >> 4, relBlockY >> 4, relBlockZ >> 4)];

        if (container == null) {
            return this.defaultBiome;
        }

        return container.get(relBlockX & 15, relBlockY & 15, relBlockZ & 15);
    }

    private static int clamp(int value, int min, int max) {
        return Math.min(Math.max(value, min), max);
    }
}
