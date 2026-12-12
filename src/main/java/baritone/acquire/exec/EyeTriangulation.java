package baritone.acquire.exec;

import java.util.ArrayList;
import java.util.List;

/**
 * Where the stronghold is from thrown eyes of ender: each throw gives a ray on the ground, from where it was thrown
 * the way the eye flew, and the stronghold is where the rays meet. More than two rays: the point nearest all of them
 * (least squares). An eye that lands within 12 blocks of where it was thrown went straight for the stronghold, which
 * is then right there.
 */
final class EyeTriangulation {

    /** A throw: from (x, z) toward (dx, dz), a unit vector. */
    record Ray(double x, double z, double dx, double dz) {
        static Ray of(double x, double z, double towardX, double towardZ) {
            double ax = towardX - x;
            double az = towardZ - z;
            double length = Math.hypot(ax, az);
            if (length < 1e-6) throw new IllegalArgumentException("no direction");
            return new Ray(x, z, ax / length, az / length);
        }

        /** Degrees between this ray's direction and another's (0 to 90: a line, either way along it). */
        double angleTo(Ray other) {
            double cos = Math.abs(dx * other.dx + dz * other.dz);
            return Math.toDegrees(Math.acos(Math.min(1, cos)));
        }

        /** How far along the ray the point nearest (px, pz) is: negative behind where it was thrown. */
        double along(double px, double pz) {
            return (px - x) * dx + (pz - z) * dz;
        }
    }

    /** Rays this close to parallel say next to nothing of how far: a second throw must be from further aside. */
    static final double MIN_ANGLE = 2.5;

    private final List<Ray> rays = new ArrayList<>();

    void add(Ray ray) {
        rays.add(ray);
    }

    int size() {
        return rays.size();
    }

    List<Ray> rays() {
        return List.copyOf(rays);
    }

    Ray last() {
        return rays.isEmpty() ? null : rays.get(rays.size() - 1);
    }

    /** The widest angle between any two rays. */
    double spread() {
        double best = 0;
        for (int i = 0; i < rays.size(); i++) {
            for (int j = i + 1; j < rays.size(); j++) best = Math.max(best, rays.get(i).angleTo(rays.get(j)));
        }
        return best;
    }

    /**
     * The point nearest every ray, as {x, z}; null with fewer than two rays, rays too near parallel, or a point
     * behind a ray's thrower (the eyes can't have flown away from it).
     */
    double[] estimate() {
        if (rays.size() < 2 || spread() < MIN_ANGLE) return null;
        // Sum over rays of (I - d d^T) p = (I - d d^T) a: a 2x2 system.
        double a11 = 0, a12 = 0, a22 = 0, b1 = 0, b2 = 0;
        for (Ray r : rays) {
            double m11 = 1 - r.dx * r.dx;
            double m12 = -r.dx * r.dz;
            double m22 = 1 - r.dz * r.dz;
            a11 += m11;
            a12 += m12;
            a22 += m22;
            b1 += m11 * r.x + m12 * r.z;
            b2 += m12 * r.x + m22 * r.z;
        }
        double det = a11 * a22 - a12 * a12;
        if (Math.abs(det) < 1e-9) return null;
        double px = (b1 * a22 - a12 * b2) / det;
        double pz = (a11 * b2 - a12 * b1) / det;
        for (Ray r : rays) {
            if (r.along(px, pz) < -16) return null;
        }
        return new double[] {px, pz};
    }

    /**
     * Where to throw the second eye from: off to the side of the first ray, a little along it, so the two rays cross
     * at a good angle without walking away from the stronghold.
     */
    static double[] secondThrowSpot(Ray first, double aside, double ahead, boolean left) {
        double nx = left ? -first.dz : first.dz;
        double nz = left ? first.dx : -first.dx;
        return new double[] {first.x + first.dx * ahead + nx * aside, first.z + first.dz * ahead + nz * aside};
    }
}
