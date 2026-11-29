package net.caffeinemc.mods.sodium.client.render.chunk;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.caffeinemc.mods.sodium.client.SodiumClientMod;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainShaderFeatures;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Map;

public abstract class ShaderChunkRenderer implements ChunkRenderer {
    private static final Map<PipelineKey, RenderPipeline> programs = new Object2ObjectOpenHashMap<>();

    public static final BindGroupLayout BIND_GROUP = BindGroupLayout.builder()
            .withUniform("u_BlockTex", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("u_Globals", UniformType.UNIFORM_BUFFER)
            .withUniform("u_SectionTimeInfo", UniformType.TEXEL_BUFFER, GpuFormat.R32_SINT).build();
    public static final BindGroupLayout LIGHT_GROUP = BindGroupLayout.builder()
            .withUniform("u_LightTex", UniformType.COMBINED_IMAGE_SAMPLER)
            .build();

    protected final ChunkVertexType vertexType;
    protected final VertexFormat vertexFormat;

    protected RenderPipeline activeProgram;

    public ShaderChunkRenderer(ChunkVertexType vertexType) {
        this.vertexType = vertexType;
        this.vertexFormat = vertexType.getVertexFormat();
    }

    private record PipelineKey(TerrainRenderPass pass, TerrainShaderFeatures features, boolean useSphericalFog) {
    }

    protected RenderPipeline compileProgram(TerrainRenderPass pass, TerrainShaderFeatures features,
                                            boolean useSphericalFog) {
        // The water mask is only checked by translucent geometry, so other passes share one pipeline for both states.
        if (features.checkWaterMask() && !pass.isTranslucent()) {
            features = new TerrainShaderFeatures(features.oitStage(), features.improvedFog(), features.cloudsInFog(),
                    false);
        }

        var key = new PipelineKey(pass, features, useSphericalFog);
        RenderPipeline program = programs.get(key);

        if (program == null) {
            programs.put(key, program = this.createShader(key));
        }

        return program;
    }

    private RenderPipeline createShader(PipelineKey key) {
        TerrainRenderPass pass = key.pass();
        TerrainShaderFeatures features = key.features();
        OitStage stage = features.oitStage();

        var builder = RenderPipeline.builder()
                .withBindGroupLayout(BIND_GROUP)
                .withPushConstantSize(DefaultChunkRenderer.PUSH_CONSTANT_RANGE)
                .withCull(true)
                .withVertexShader(Identifier.fromNamespaceAndPath("sodium", "blocks/block_layer_opaque"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("sodium", "blocks/block_layer_opaque"))
                .withDepthStencilState(DepthStencilState.DEFAULT)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withVertexBinding(0, this.vertexFormat);

        if (key.useSphericalFog()) {
            builder.withShaderDefine("USE_SPHERICAL_FOG");
        }

        if (pass.isTranslucent()) {
            builder.withShaderDefine("ALPHA_CUTOUT", 0.01f);
        } else if (pass.supportsFragmentDiscard()) {
            builder.withShaderDefine("ALPHA_CUTOUT", 0.5f);
        }

        if (features.checkWaterMask()) {
            builder.withShaderDefine("CHECK_WATER_MASK")
                    .withBindGroupLayout(BindGroupLayouts.WATER_MASK_SAMPLER);
        }

        if (stage == null) {
            builder.withBindGroupLayout(LIGHT_GROUP);
            addFogFeatures(builder, features);

            if (pass.isTranslucent()) {
                builder.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT));
            } else {
                builder.withColorTargetState(ColorTargetState.DEFAULT);
            }
        } else {
            // The OIT snippets provide the color targets and depth state of each stage. Only the accumulate stage
            // outputs a color, so it is the only one that needs the lightmap and the fog textures.
            switch (stage) {
                case DEPTH_BOUNDS -> builder.withSnippet(RenderPipelines.OIT_DEPTH_BOUNDS_SNIPPET);
                case TRANSMITTANCE -> builder.withSnippet(RenderPipelines.OIT_TRANSMITTANCE_SNIPPET);
                case ACCUMULATE -> {
                    builder.withSnippet(RenderPipelines.OIT_ACCUMULATE_SNIPPET);
                    builder.withBindGroupLayout(LIGHT_GROUP);
                    addFogFeatures(builder, features);
                }
            }
        }

        String location = getLocation(pass, features, key.useSphericalFog());
        builder.withLocation(Identifier.fromNamespaceAndPath("sodium", location));

        return builder.build();
    }

    private static void addFogFeatures(RenderPipeline.Builder builder, TerrainShaderFeatures features) {
        if (!features.improvedFog()) {
            return;
        }

        builder.withShaderDefine("IMPROVED_FOG")
                .withBindGroupLayout(BindGroupLayouts.SKY_SAMPLER);

        if (features.cloudsInFog()) {
            builder.withShaderDefine("CLOUDS_IN_FOG")
                    .withBindGroupLayout(BindGroupLayouts.CLOUDS_SAMPLER);
        }
    }

    private static String getLocation(TerrainRenderPass pass, TerrainShaderFeatures features, boolean useSphericalFog) {
        OitStage stage = features.oitStage();

        return "pipeline/"
                + (stage != null ? "oit_" + stage.name().toLowerCase(Locale.ROOT) + "_" : "")
                + "terrain_" + pass.getName()
                + (features.improvedFog() ? "_improved_fog" : "")
                + (features.cloudsInFog() ? "_with_clouds" : "")
                + (features.checkWaterMask() ? "_water_mask" : "")
                + (useSphericalFog ? "_spherical_fog" : "");
    }

    @Override
    public void bindTextures(RenderPass pass, GpuTextureView atlas, GpuSampler atlasSampler, GpuTextureView lightmap,
                             ChunkSectionsToRender.@Nullable ImprovedFogTextures improvedFogTextures) {
        pass.setUniform("u_BlockTex", atlas, atlasSampler);
        pass.setUniform("u_LightTex", lightmap, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));

        if (improvedFogTextures != null) {
            GpuSampler nearestSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.setUniform("SkySampler", improvedFogTextures.skyView(), nearestSampler);

            if (improvedFogTextures.cloudsView() != null) {
                pass.setUniform("CloudsSampler", improvedFogTextures.cloudsView(), nearestSampler);
                pass.setUniform("CloudsDepthSampler", improvedFogTextures.cloudsDepthView(), nearestSampler);
            }
        }
    }

    protected void begin(TerrainRenderPass pass, TerrainShaderFeatures features) {
        this.activeProgram = this.compileProgram(pass, features,
                SodiumClientMod.options().performance.useSphericalRenderFog);
    }

    protected void end() {
        this.activeProgram = null;
    }

    @Override
    public void delete() {
    }

}
