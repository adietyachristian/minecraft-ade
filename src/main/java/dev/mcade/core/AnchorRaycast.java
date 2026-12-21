package dev.mcade.core;

import java.util.List;

/**
 * Pure Java raycast math for targeting client-side 3D terminal monitors and voxel agent NPCs.
 */
public final class AnchorRaycast {
    private AnchorRaycast() {}

    public record Hit(WorldAnchor anchor, double distance) {}

    public static Hit pick(
            List<WorldAnchor> anchors,
            double ox, double oy, double oz,
            double dx, double dy, double dz,
            double maxDistance
    ) {
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return null;
        double rx = dx / len;
        double ry = dy / len;
        double rz = dz / len;

        Hit best = null;
        double bestT = maxDistance;

        for (WorldAnchor a : anchors) {
            double t = switch (a.kind()) {
                case MONITOR -> intersectMonitor(a, ox, oy, oz, rx, ry, rz, bestT);
                case NPC -> intersectNpc(a, ox, oy, oz, rx, ry, rz, bestT);
            };
            if (t >= 0.0 && t < bestT) {
                bestT = t;
                best = new Hit(a, t);
            }
        }
        return best;
    }

    /**
     * Intersects ray with a vertical oriented rectangle centered at (x, y, z)
     * whose front normal points toward {@code yawDeg} (Minecraft convention: 0 = +Z, 90 = -X, 180 = -Z, -90 = +X).
     */
    static double intersectMonitor(WorldAnchor a, double ox, double oy, double oz,
                                   double rx, double ry, double rz, double maxDist) {
        double rad = Math.toRadians(a.yawDeg());
        // Local +Z (front normal) in world space: (-sin(yaw), 0, cos(yaw))
        double nx = -Math.sin(rad);
        double nz = Math.cos(rad);
        // Local +X (right axis when looking at front) in world space: (cos(yaw), 0, sin(yaw))
        double tx = Math.cos(rad);
        double tz = Math.sin(rad);

        double denom = rx * nx + rz * nz;
        if (Math.abs(denom) < 1e-5) return -1.0;

        double px = a.x() - ox;
        double py = a.y() - oy;
        double pz = a.z() - oz;
        double t = (px * nx + pz * nz) / denom;
        if (t < 0.0 || t > maxDist) return -1.0;

        double hx = ox + rx * t - a.x();
        double hy = oy + ry * t - a.y();
        double hz = oz + rz * t - a.z();

        double localU = hx * tx + hz * tz;
        double halfW = a.width() * 0.5 + 0.1;
        double halfH = a.height() * 0.5 + 0.1;
        if (Math.abs(localU) <= halfW && Math.abs(hy) <= halfH) {
            return t;
        }
        return -1.0;
    }

    /**
     * Intersects ray with a vertical slab/box covering the voxel agent NPC (standing from y to y+height).
     */
    static double intersectNpc(WorldAnchor a, double ox, double oy, double oz,
                               double rx, double ry, double rz, double maxDist) {
        double halfW = Math.max(0.45, a.width() * 0.55);
        double minX = a.x() - halfW;
        double maxX = a.x() + halfW;
        double minY = a.y();
        double maxY = a.y() + a.height();
        double minZ = a.z() - halfW;
        double maxZ = a.z() + halfW;

        double tmin = 0.0;
        double tmax = maxDist;

        double[] o = {ox, oy, oz};
        double[] d = {rx, ry, rz};
        double[] mn = {minX, minY, minZ};
        double[] mx = {maxX, maxY, maxZ};

        for (int i = 0; i < 3; i++) {
            if (Math.abs(d[i]) < 1e-7) {
                if (o[i] < mn[i] || o[i] > mx[i]) return -1.0;
            } else {
                double inv = 1.0 / d[i];
                double t1 = (mn[i] - o[i]) * inv;
                double t2 = (mx[i] - o[i]) * inv;
                if (t1 > t2) {
                    double tmp = t1;
                    t1 = t2;
                    t2 = tmp;
                }
                tmin = Math.max(tmin, t1);
                tmax = Math.min(tmax, t2);
                if (tmin > tmax) return -1.0;
            }
        }
        return tmin >= 0.0 && tmin <= maxDist ? tmin : -1.0;
    }
}
