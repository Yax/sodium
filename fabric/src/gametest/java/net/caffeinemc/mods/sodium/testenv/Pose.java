package net.caffeinemc.mods.sodium.testenv;

import net.minecraft.client.player.LocalPlayer;

import java.util.Locale;

/**
 * A camera position (the player's feet) and rotation, in degrees as in {@code /tp}.
 */
public record Pose(double x, double y, double z, float yaw, float pitch) {
    public Pose withYaw(float yaw) {
        return new Pose(this.x, this.y, this.z, yaw, this.pitch);
    }

    public Pose withPosition(double x, double y, double z) {
        return new Pose(x, y, z, this.yaw, this.pitch);
    }

    /** Arguments for {@code /tp}: {@code x y z yaw pitch}. */
    public String toCommandArgs() {
        return String.format(Locale.ROOT, "%.2f %.2f %.2f %.1f %.1f", this.x, this.y, this.z, this.yaw, this.pitch);
    }

    /** Moves the client player here without interpolation from its previous position. */
    public void applyTo(LocalPlayer player) {
        player.snapTo(this.x, this.y, this.z, this.yaw, this.pitch);
    }
}
