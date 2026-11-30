package net.caffeinemc.mods.sodium.testenv;

import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.impl.client.gametest.world.TestWorldSaveImpl;
import net.caffeinemc.mods.sodium.testenv.mixin.ClientLevelAccessor;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * The fixed, pre-generated test world (testenv/DESIGN.md, "Fixed test world"), opened in singleplayer, with helpers to
 * run commands, move the camera and wait for terrain.
 */
public final class TestWorld implements AutoCloseable {
    /** Directory name of the test world under {@code saves/}, written by testenv/run-tests.sh. */
    public static final String SAVE_NAME = "testenv-world";
    /** How long to wait for terrain before giving up (2 minutes). */
    public static final int TERRAIN_TIMEOUT_TICKS = 20 * 120;
    private static final int TERRAIN_STABLE_TICKS = 10;
    /** Terrain timeout for a render distance: 2 minutes up to 12 chunks, growing with the area beyond. */
    public static int terrainTimeoutTicks(int renderDistance) {
        return (int) (TERRAIN_TIMEOUT_TICKS * Math.max(1.0, renderDistance * renderDistance / 144.0));
    }

    /** Extra wait after the terrain is ready, before a screenshot or measurement (5 seconds). */
    public static final int SETTLE_TICKS = 100;

    private final ClientGameTestContext context;
    private final TestSingleplayerContext singleplayer;

    private TestWorld(ClientGameTestContext context, TestSingleplayerContext singleplayer) {
        this.context = context;
        this.singleplayer = singleplayer;
    }

    /**
     * Opens the fixed test world that testenv/run-tests.sh copied to {@code saves/}{@value #SAVE_NAME} (a fresh copy of
     * the master world for every launch; see testenv/DESIGN.md, "Fixed test world"), and prepares the client
     * (run-tests.sh has checked the world against testenv/world.manifest). Nothing is generated or built here: terrain, structures, game rules, time and weather are
     * all in the save.
     */
    public static TestWorld open(ClientGameTestContext context) {
        Path save = context.computeOnClient(client -> client.getLevelSource().getLevelPath(SAVE_NAME));

        if (!Files.isRegularFile(save.resolve("level.dat"))) {
            throw new IllegalStateException("No test world at " + save + ": testenv/run-tests.sh copies it there " +
                    "before each launch (the master world is made by testenv/make-world.sh)");
        }

        // Fabric's gametest API has no public way to open an existing save; this is what TestWorldBuilder.create()
        // uses after creating a world.
        TestSingleplayerContext singleplayer = new TestWorldSaveImpl(context, save).open();
        TestWorld world = new TestWorld(context, singleplayer);
        world.prepare();
        return world;
    }

    private void prepare() {
        // The player is not part of the master world (it was made by a dedicated server), so set its game mode here.
        this.command("gamemode spectator @a");
        this.context.runOnClient(client -> {
            client.options.fov().set(70);
            // Unlimited frame rate, also when no input arrives for a while (the default limits AFK players to 30 FPS).
            client.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF);
            client.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);

            if (!client.gui.hud.isHidden()) {
                client.gui.hud.toggle();
            }
        });
        this.setRenderDistance(TestEnv.RENDER_DISTANCE);
    }

    /**
     * Runs a command as the server and fails if it does not succeed.
     */
    public void command(String command) {
        this.singleplayer.getServer().runOnServer(server -> {
            boolean[] success = {false};
            CommandSourceStack source = server.createCommandSourceStack()
                    .withCallback((ok, result) -> success[0] |= ok);
            server.getCommands().performPrefixedCommand(source, command);

            if (!success[0]) {
                throw new AssertionError("Command failed: /" + command);
            }
        });
    }

    /**
     * Teleports the player into {@code dimension} at {@code pose} and waits until the client is there.
     */
    public void teleport(ResourceKey<Level> dimension, Pose pose) {
        this.command("execute in " + dimension.identifier() + " run tp @a " + pose.toCommandArgs());
        this.singleplayer.getConnection().waitForClientboundPackets();
        this.context.waitFor(client -> client.level != null && client.level.dimension() == dimension &&
                client.gui.screen() == null && client.player != null &&
                client.player.position().distanceToSqr(pose.x(), pose.y(), pose.z()) < 0.01, 20 * 60);
    }

    public void waitTicks(int ticks) {
        this.context.waitTicks(ticks);
    }

    /** Sets the "improved fog" and "improved transparency" video options (game defaults: on, off). */
    public void setGraphics(boolean improvedFog, boolean improvedTransparency) {
        this.context.runOnClient(client -> {
            client.options.improvedFog().set(improvedFog);
            client.options.improvedTransparency().set(improvedTransparency);
        });
    }

    public void setRenderDistance(int chunks) {
        this.context.runOnClient(client -> {
            client.options.renderDistance().set(chunks);
            // Tell the server, which otherwise keeps sending chunks for the old view distance.
            client.options.broadcastOptions();
        });
        this.singleplayer.getConnection().waitForServerboundPackets();
    }

    /**
     * Waits until terrain is ready: every chunk the server sends for the current render distance has arrived, lighting
     * is done, and Sodium reports all terrain as built for {@value #TERRAIN_STABLE_TICKS} consecutive ticks.
     *
     * <p>The framework's {@code waitForChunksRender()} can't be used: it waits for a square of chunks, but the server
     * only sends a circle, so it never returns for render distances above 5.</p>
     *
     * @return the ticks waited, or -1 if the terrain was not ready within {@code timeoutTicks}
     */
    public int waitForTerrain(int timeoutTicks) {
        int stableTicks = 0;

        for (int ticks = 0; ticks < timeoutTicks; ticks++) {
            stableTicks = this.context.computeOnClient(TestWorld::isTerrainReady) ? stableTicks + 1 : 0;

            if (stableTicks >= TERRAIN_STABLE_TICKS) {
                return ticks;
            }

            this.context.waitTick();
        }

        TestEnv.LOGGER.warn("Terrain not ready within {} ticks", timeoutTicks);
        return -1;
    }

    private static boolean isTerrainReady(Minecraft client) {
        ClientLevel level = Objects.requireNonNull(client.level);
        ChunkPos center = Objects.requireNonNull(client.player).chunkPosition();
        int renderDistance = client.options.getEffectiveRenderDistance();

        for (int x = center.x() - renderDistance; x <= center.x() + renderDistance; x++) {
            for (int z = center.z() - renderDistance; z <= center.z() + renderDistance; z++) {
                if (ChunkTrackingView.isInViewDistance(center.x(), center.z(), renderDistance, x, z) &&
                        level.getChunk(x, z, ChunkStatus.FULL, false) == null) {
                    return false;
                }
            }
        }

        return ((ClientLevelAccessor) level).testenv$getLightUpdateQueue().isEmpty() &&
                SodiumWorldRenderer.instance().isTerrainRenderComplete();
    }

    /**
     * Removes every entity except players (animals generated with the terrain, villagers, item frames, ...) without a
     * death animation, so screenshots don't depend on where entities wandered.
     */
    public void removeEntities() {
        this.singleplayer.getServer().runOnServer(server -> {
            for (ServerLevel level : server.getAllLevels()) {
                List<Entity> entities = new ArrayList<>();
                level.getAllEntities().forEach(entities::add);
                entities.stream().filter(entity -> !(entity instanceof Player)).forEach(Entity::discard);
            }
        });
        this.singleplayer.getConnection().waitForClientboundPackets();
        this.context.waitTicks(2);
    }

    public <T> T computeOnServerLevel(ResourceKey<Level> dimension, Function<ServerLevel, T> function) {
        return this.singleplayer.getServer().computeOnServer(server -> function.apply(server.getLevel(dimension)));
    }

    public int visibleSections() {
        return this.context.computeOnClient(client -> SodiumWorldRenderer.instance().getVisibleChunkCount());
    }

    /**
     * Closes the world (the game saves it, but only into the run directory's copy) and writes worldgen.json with the
     * number of chunks generated in this launch so far, which must be 0.
     */
    @Override
    public void close() {
        try {
            this.singleplayer.close();
        } finally {
            TestEnv.writeWorldgen();
        }
    }
}
