package net.caffeinemc.mods.sodium.client.util;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainShaderFeatures;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.oit.OitStage;
import org.jspecify.annotations.Nullable;

/**
 * Hands the terrain draws that vanilla issues into its render passes (including the OIT stages) to Sodium's renderer.
 */
public class SodiumChunkSection extends ChunkSectionsToRender {
    private final SodiumWorldRenderer renderer;
    private final ChunkRenderMatrices matrices;
    private final double x, y, z;

    public SodiumChunkSection(SodiumWorldRenderer renderer, ChunkRenderMatrices matrices, double x, double y, double z) {
        // The terrain transform buffer and the index count are only read by ChunkSectionsToRender#renderLayers, which
        // is overridden here, as Sodium uses its own uniforms and index buffers.
        super(null, 0);

        this.renderer = renderer;
        this.matrices = matrices;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    @Override
    public void renderLayers(ChunkSectionLayer[] layers,
                             GpuSampler sampler,
                             RenderPass renderPass,
                             GpuTextureView atlas,
                             GpuTextureView lightmap,
                             ChunkSectionsToRender.@Nullable ImprovedFogTextures improvedFogTextures,
                             boolean wireframe,
                             @Nullable OitStage oitStage,
                             boolean hasWaterMask) {
        // Clouds are only blended into the fog when vanilla provides their textures, which requires improved fog.
        boolean improvedFog = improvedFogTextures != null;
        boolean cloudsInFog = improvedFog && improvedFogTextures.cloudsView() != null;

        this.renderer.bindTerrainTextures(renderPass, atlas, sampler, lightmap, improvedFogTextures);

        for (ChunkSectionLayer layer : layers) {
            renderPass.pushDebugGroup(() -> "Terrain layer (Sodium): " + layer.label());
            this.render(layer, renderPass, null, null, improvedFog, cloudsInFog, wireframe, oitStage, hasWaterMask);
            renderPass.popDebugGroup();
        }
    }

    @Override
    protected void render(ChunkSectionLayer layer,
                          RenderPass renderPass,
                          @Nullable GpuBuffer defaultIndexBuffer,
                          @Nullable IndexType defaultIndexType,
                          boolean improvedFog,
                          boolean cloudsInFog,
                          boolean wireframe,
                          @Nullable OitStage oitStage,
                          boolean hasWaterMask) {
        // Sodium's terrain pipelines have no wireframe variant, so the wireframe debug flag is not applied.
        var features = new TerrainShaderFeatures(oitStage, improvedFog, cloudsInFog, hasWaterMask);

        this.renderer.drawChunkLayer(renderPass, layer, this.matrices, this.x, this.y, this.z, features);
    }
}
