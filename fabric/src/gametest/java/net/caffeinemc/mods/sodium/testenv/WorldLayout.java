package net.caffeinemc.mods.sodium.testenv;

/**
 * Where the tests look in the fixed test world. The world itself is made by testenv/make-world.sh (plain Minecraft
 * server): the areas it generates and the scenes it builds (testenv/world-datapack/) must contain these positions.
 * See testenv/DESIGN.md, "Fixed test world".
 */
public final class WorldLayout {
    // Spawn point: grass and flowers in front, a river, a beach and the ocean under the fog in the distance.
    public static final Pose PLAINS = new Pose(-47.5, 71, -143.5, 0, 15);

    // Above the highest point of the snowy peaks west of spawn (surface y 178), looking north-west over the slopes and
    // down into a green valley, up to the edge of the fog.
    public static final Pose MOUNTAINS = new Pose(-1191.5, 195, -999.5, 30, 25);

    // Above the lava sea of a nether wastes cave, looking west at a bastion under the netherrack ceiling.
    public static final Pose NETHER = new Pose(64.5, 45, 32.5, 90, 5);

    // Flight: from above spawn due east (+X) at y = 160, looking down at the terrain ahead: plains, forests, then
    // mountains, where the camera passes through the terrain (spectator mode) after about 2400 blocks.
    public static final Pose FLY_START = new Pose(-47.5, 160, -143.5, 270, 20);
    /** Length of the pre-generated fly corridor: one endurance loop (150 s at 20 blocks/s). */
    public static final int FLY_LENGTH = 3000;

    // The built scenes (world-datapack build function) float at y = 100 north of spawn, each seen from its north side
    // looking south. These are the x coordinates of their origins.
    public static final int BUILD_Y = 100;
    public static final int BUILD_Z = -220;
    public static final int WATER_AND_GLASS_X = -40;
    public static final int BLOCK_ENTITIES_X = -100;
    public static final int FLUIDS_X = -160;

    private WorldLayout() {
    }
}
