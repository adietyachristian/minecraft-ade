package dev.mcade.core;

/**
 * A client-side 3D anchor placed in a singleplayer world or multiplayer server.
 * Never touches server blocks or entities, so it is 100% safe on vanilla servers.
 */
public record WorldAnchor(
        String id,
        Kind kind,
        String terminalAddress,
        String worldKey,
        double x,
        double y,
        double z,
        float yawDeg,
        float width,
        float height
) {
    public enum Kind {
        MONITOR,
        NPC
    }

    public double centerY() {
        return kind == Kind.NPC ? y + height * 0.5 : y;
    }

    public double distSq(double px, double py, double pz) {
        double dx = x - px;
        double dy = centerY() - py;
        double dz = z - pz;
        return dx * dx + dy * dy + dz * dz;
    }
}
