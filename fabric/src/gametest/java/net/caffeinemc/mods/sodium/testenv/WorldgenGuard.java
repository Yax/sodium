package net.caffeinemc.mods.sodium.testenv;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts chunk generation steps that run in this JVM (fed by {@code ChunkStepMixin}). Tests must never generate
 * terrain: they run on the pre-generated world, and {@code worldgenChunks} in worldgen.json must stay 0.
 */
public final class WorldgenGuard {
    /** Steps that only light or promote an already generated chunk; they don't change terrain. */
    private static final Set<String> NON_TERRAIN_STEPS = Set.of("empty", "initialize_light", "light", "full");

    private static final Map<String, AtomicLong> STEPS = new ConcurrentHashMap<>();
    private static final Set<String> GENERATED_CHUNKS = ConcurrentHashMap.newKeySet();

    private WorldgenGuard() {
    }

    /** Called when a chunk step actually runs, i.e. the chunk's saved status is before the step's target status. */
    public static void onStep(ResourceKey<Level> dimension, ChunkPos pos, ChunkStatus target) {
        String step = target.getName();
        STEPS.computeIfAbsent(step, k -> new AtomicLong()).incrementAndGet();

        if (!NON_TERRAIN_STEPS.contains(step)) {
            GENERATED_CHUNKS.add(dimension.identifier() + " " + pos.x() + " " + pos.z());
        }
    }

    /** Number of distinct chunks that ran a terrain generation step (structures, biomes, terrain, features, spawn). */
    public static int generatedChunks() {
        return GENERATED_CHUNKS.size();
    }

    /** How often each step ran, by step name. */
    public static Map<String, Long> stepCounts() {
        Map<String, Long> counts = new TreeMap<>();
        STEPS.forEach((step, count) -> counts.put(step, count.get()));
        return counts;
    }
}
