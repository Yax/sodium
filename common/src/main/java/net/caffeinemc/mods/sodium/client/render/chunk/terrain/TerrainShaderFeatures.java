package net.caffeinemc.mods.sodium.client.render.chunk.terrain;

import net.minecraft.client.renderer.oit.OitStage;
import org.jspecify.annotations.Nullable;

/**
 * The terrain shader features which vanilla selects for a terrain draw.
 *
 * @param oitStage       The OIT stage being rendered, or null when not rendering with order-independent transparency
 * @param improvedFog    Whether fog blends towards the sky texture rendered behind the terrain
 * @param cloudsInFog    Whether the clouds texture is blended into the fog as well, only set with improved fog
 * @param checkWaterMask Whether translucent fragments covered by the water mask must be discarded
 */
public record TerrainShaderFeatures(@Nullable OitStage oitStage,
                                    boolean improvedFog,
                                    boolean cloudsInFog,
                                    boolean checkWaterMask) {
}
