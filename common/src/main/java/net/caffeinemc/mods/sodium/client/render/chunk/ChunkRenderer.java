package net.caffeinemc.mods.sodium.client.render.chunk;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainShaderFeatures;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.jspecify.annotations.Nullable;

/**
 * The chunk render backend takes care of managing the graphics resource state of chunk render containers. This includes
 * the handling of uploading their data to the graphics card and rendering responsibilities.
 */
public interface ChunkRenderer {
    /**
     * Prepares this frame's chunk lists for rendering.
     */
    void prepare(ChunkRenderListIterable renderLists, CameraTransform camera, boolean indexedRenderingEnabled);

    /**
     * Binds the textures shared by all terrain layers to the given render pass. Their bindings stay on the render pass
     * across pipeline changes, so this only needs to happen once before the layers are rendered.
     *
     * @param pass                The render pass the terrain will be rendered into
     * @param atlas               The block atlas texture
     * @param atlasSampler        The sampler to use for the block atlas
     * @param lightmap            The lightmap texture
     * @param improvedFogTextures The textures used by improved fog, or null if improved fog is disabled
     */
    void bindTextures(RenderPass pass, GpuTextureView atlas, GpuSampler atlasSampler, GpuTextureView lightmap,
                      ChunkSectionsToRender.@Nullable ImprovedFogTextures improvedFogTextures);

    /**
     * Renders the given chunk render list to the active framebuffer.
     *
     * @param matrices                The camera matrices to use for rendering
     * @param renderLists             The collection of render lists
     * @param camera                  The camera context containing chunk offsets for the current render
     * @param parameters              The current fog state
     * @param indexedRenderingEnabled Whether indexed rendering is enabled
     * @param pass                    The block render pass to execute
     * @param features                The shader features selected for this draw
     * @param uniformData             The buffer slice containing the uniform data for this frame
     * @param sectionTimeInfo         The storage buffer containing fade timings
     */
    void render(ChunkRenderMatrices matrices, ChunkRenderListIterable renderLists, TerrainRenderPass terrainRenderPass, CameraTransform camera, FogParameters parameters, boolean indexedRenderingEnabled, RenderPass pass, TerrainShaderFeatures features, GpuBufferSlice uniformData, GpuBuffer sectionTimeInfo);

    /**
     * Rotates the data for a new frame.
     */
    void rotate();

    /**
     * Deletes this render backend and any resources attached to it.
     */
    void delete();
}
