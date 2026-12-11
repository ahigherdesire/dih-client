package dihclient.schematic.library;

import java.util.Arrays;

/**
 * Draws a {@link VoxelModel} as solid shaded cubes into an ARGB pixel buffer: an orthographic camera turned by yaw and
 * tilted by pitch, a depth buffer, Minecraft-style face shading (top full, east/west 80%, north/south 64%), a faint
 * block grid when cubes are big enough to see it, and dark outlines where depth jumps, so shapes read at any size.
 * Far out, each cube is a dot. A Y-slice hides everything above it and shows the layer it cuts; layer view looks
 * straight down at that one layer. Runs off the render thread; no game types.
 */
public final class IsoRenderer {

    /**
     * @param yaw   turn around the vertical axis, radians
     * @param pitch tilt down from level, radians (0 to just under pi/2)
     * @param zoom  1 fits the schematic in the view
     * @param slice the highest y shown; at or above the top shows everything
     * @param layer show only {@code slice}, from straight above
     */
    public record View(float yaw, float pitch, float zoom, float panX, float panY, int slice, boolean layer) {
        public static View initial(int height) {
            return new View((float) Math.toRadians(225), (float) Math.toRadians(32), 1f, 0f, 0f, height - 1, false);
        }

        public View withSlice(int s) {
            return new View(yaw, pitch, zoom, panX, panY, s, layer);
        }
    }

    public record Image(int width, int height, int[] argb, float scale) {}

    private IsoRenderer() {}

    /** @return the pixel scale (screen pixels per block) the view gives in an image of this size */
    public static float scale(VoxelModel m, View v, int width, int height) {
        double diag = Math.sqrt((double) m.w * m.w + (double) m.d * m.d);
        double pitch = v.layer() ? Math.PI / 2 - 1e-3 : v.pitch();
        int shownH = v.layer() ? 1 : Math.max(1, Math.min(m.h, v.slice() + 1));
        double spanY = shownH * Math.cos(pitch) + diag * Math.sin(pitch);
        double fit = Math.min(width / Math.max(1, v.layer() ? Math.max(m.w, m.d) * 1.0 : diag),
            height / Math.max(1, v.layer() ? Math.max(m.w, m.d) * 1.0 : spanY)) * 0.92;
        return (float) (fit * v.zoom());
    }

    public static Image render(VoxelModel m, View v, int width, int height) {
        int[] pix = new int[width * height];
        float[] depth = new float[width * height];
        Arrays.fill(depth, Float.POSITIVE_INFINITY);
        if (m.w == 0 || m.h == 0 || m.d == 0) return new Image(width, height, pix, 0);

        float yaw = v.layer() ? 0f : v.yaw();
        float pitch = v.layer() ? (float) (Math.PI / 2 - 1e-3) : Math.max(0.02f, Math.min((float) (Math.PI / 2 - 0.02), v.pitch()));
        float s = scale(m, v, width, height);
        float cos = (float) Math.cos(yaw), sin = (float) Math.sin(yaw);
        float cp = (float) Math.cos(pitch), sp = (float) Math.sin(pitch);
        int slice = Math.max(0, Math.min(m.h - 1, v.slice()));
        int minY = v.layer() ? slice : 0;
        float cx = m.w / 2f, cz = m.d / 2f;
        float cy = v.layer() ? slice + 0.5f : (slice + 1) / 2f;
        float ox = width / 2f + v.panX(), oy = height / 2f + v.panY();

        Raster r = new Raster(width, height, pix, depth, s);
        // per unit step along x, y and z: screen x, screen y, depth
        r.ex = new float[]{cos * s, -sin * sp * s, sin * cp};
        r.ey = new float[]{0, -cp * s, -sp};
        r.ez = new float[]{-sin * s, -cos * sp * s, cos * cp};
        boolean showPX = sin < 0, showNX = sin > 0, showPZ = cos < 0, showNZ = cos > 0;

        for (int k = 0; k < m.count; k++) {
            int i = m.index[k];
            int y = i / (m.w * m.d);
            if (y > slice || y < minY) continue;
            int x = i % m.w;
            int z = (i / m.w) % m.d;
            int mask = m.mask[k];
            if (y == slice) mask |= VoxelModel.PY;
            if (v.layer()) mask = VoxelModel.PY;
            drawCube(r, x - cx, y - cy, z - cz, ox, oy, m.color[k], mask, showPX, showNX, showPZ, showNZ, x, y, z);
        }
        // cells the slice cuts open that were buried before
        if (slice < m.h - 1 || v.layer()) {
            for (int z = 0; z < m.d; z++) {
                for (int x = 0; x < m.w; x++) {
                    if (!m.solid(x, slice, z) || m.openSides(x, slice, z) != 0) continue;
                    drawCube(r, x - cx, slice - cy, z - cz, ox, oy, m.colorAt(x, slice, z), VoxelModel.PY,
                        false, false, false, false, x, slice, z);
                }
            }
        }
        outline(pix, depth, width, height, s);
        return new Image(width, height, pix, s);
    }

    private static final class Raster {
        final int w, h;
        final int[] pix;
        final float[] depth;
        final float s;
        float[] ex, ey, ez;

        Raster(int w, int h, int[] pix, float[] depth, float s) {
            this.w = w;
            this.h = h;
            this.pix = pix;
            this.depth = depth;
            this.s = s;
        }
    }

    private static void drawCube(Raster r, float x, float y, float z, float ox, float oy, int rgb, int mask,
                                 boolean px, boolean nx, boolean pz, boolean nz, int bx, int by, int bz) {
        int base = vary(rgb, bx, by, bz);
        float[] ex = r.ex, ey = r.ey, ez = r.ez;
        // the cube's (x, y, z) corner on screen
        float sx = ox + x * ex[0] + y * ey[0] + z * ez[0];
        float sy = oy + x * ex[1] + y * ey[1] + z * ez[1];
        float sd = x * ex[2] + y * ey[2] + z * ez[2];
        if (r.s < 1.75f) {
            // a dot at the cube's centre, shaded by its best visible side
            float cxp = sx + (ex[0] + ey[0] + ez[0]) / 2, cyp = sy + (ex[1] + ey[1] + ez[1]) / 2;
            float cd = sd + (ex[2] + ey[2] + ez[2]) / 2;
            int shade = (mask & VoxelModel.PY) != 0 ? 255 : ((mask & (VoxelModel.PX | VoxelModel.NX)) != 0 ? 204 : 163);
            int size = r.s < 1f ? 1 : 2;
            int x0 = (int) Math.floor(cxp - size / 2f), y0 = (int) Math.floor(cyp - size / 2f);
            for (int yy = y0; yy < y0 + size; yy++) {
                for (int xx = x0; xx < x0 + size; xx++) plot(r, xx, yy, cd, shadeRgb(base, shade));
            }
            return;
        }
        if ((mask & VoxelModel.PY) != 0) {
            face(r, sx + ey[0], sy + ey[1], sd + ey[2], ex, ez, shadeRgb(base, 255));
        }
        if (px && (mask & VoxelModel.PX) != 0) face(r, sx + ex[0], sy + ex[1], sd + ex[2], ey, ez, shadeRgb(base, 204));
        if (nx && (mask & VoxelModel.NX) != 0) face(r, sx, sy, sd, ey, ez, shadeRgb(base, 204));
        if (pz && (mask & VoxelModel.PZ) != 0) face(r, sx + ez[0], sy + ez[1], sd + ez[2], ex, ey, shadeRgb(base, 163));
        if (nz && (mask & VoxelModel.NZ) != 0) face(r, sx, sy, sd, ex, ey, shadeRgb(base, 163));
    }

    /** Fills the parallelogram {@code o + u*a + v*b}, u and v in [0, 1], where it is nearer than what is there. */
    private static void face(Raster r, float ox, float oy, float od, float[] a, float[] b, int argb) {
        float det = a[0] * b[1] - a[1] * b[0];
        if (Math.abs(det) < 1e-4f) return;
        float x1 = ox + a[0], x2 = ox + b[0], x3 = ox + a[0] + b[0];
        float y1 = oy + a[1], y2 = oy + b[1], y3 = oy + a[1] + b[1];
        int minX = Math.max(0, (int) Math.floor(Math.min(Math.min(ox, x1), Math.min(x2, x3))));
        int maxX = Math.min(r.w - 1, (int) Math.ceil(Math.max(Math.max(ox, x1), Math.max(x2, x3))));
        int minY = Math.max(0, (int) Math.floor(Math.min(Math.min(oy, y1), Math.min(y2, y3))));
        int maxY = Math.min(r.h - 1, (int) Math.ceil(Math.max(Math.max(oy, y1), Math.max(y2, y3))));
        if (minX > maxX || minY > maxY) return;
        float inv = 1f / det;
        float eps = 0.5f / Math.max(1f, r.s);
        float grid = r.s >= 6f ? 0.9f / r.s : -1f;
        int gridColor = darken(argb, 0.86f);
        for (int py = minY; py <= maxY; py++) {
            float fy = py + 0.5f - oy;
            int row = py * r.w;
            for (int px = minX; px <= maxX; px++) {
                float fx = px + 0.5f - ox;
                float u = (fx * b[1] - fy * b[0]) * inv;
                if (u < -eps || u > 1 + eps) continue;
                float v = (a[0] * fy - a[1] * fx) * inv;
                if (v < -eps || v > 1 + eps) continue;
                float d = od + u * a[2] + v * b[2];
                int i = row + px;
                if (d < r.depth[i]) {
                    r.depth[i] = d;
                    boolean edge = grid > 0 && (u < grid || u > 1 - grid || v < grid || v > 1 - grid);
                    r.pix[i] = edge ? gridColor : argb;
                }
            }
        }
    }

    private static void plot(Raster r, int x, int y, float d, int argb) {
        if (x < 0 || y < 0 || x >= r.w || y >= r.h) return;
        int i = y * r.w + x;
        if (d < r.depth[i]) {
            r.depth[i] = d;
            r.pix[i] = argb;
        }
    }

    /** Darkens pixels where the surface behind jumps away (silhouettes and ledges). */
    private static void outline(int[] pix, float[] depth, int w, int h, float s) {
        float jump = 1.25f;
        float strength = s < 1.75f ? 0.82f : 0.62f;
        int[] out = pix.clone();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                float d = depth[i];
                if (d == Float.POSITIVE_INFINITY) continue;
                boolean edge = (x + 1 < w && depth[i + 1] - d > jump) || (x > 0 && depth[i - 1] - d > jump)
                    || (y + 1 < h && depth[i + w] - d > jump) || (y > 0 && depth[i - w] - d > jump);
                if (edge) out[i] = darken(pix[i], strength);
            }
        }
        System.arraycopy(out, 0, pix, 0, pix.length);
    }

    private static int shadeRgb(int rgb, int shade) {
        int r = ((rgb >> 16) & 0xFF) * shade / 255;
        int g = ((rgb >> 8) & 0xFF) * shade / 255;
        int b = (rgb & 0xFF) * shade / 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int darken(int argb, float f) {
        int r = (int) (((argb >> 16) & 0xFF) * f);
        int g = (int) (((argb >> 8) & 0xFF) * f);
        int b = (int) ((argb & 0xFF) * f);
        return (argb & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    /** A little per-block brightness noise, so big flat walls do not look like one sheet. */
    private static int vary(int rgb, int x, int y, int z) {
        int hsh = x * 73856093 ^ y * 19349663 ^ z * 83492791;
        hsh ^= hsh >>> 13;
        float f = 0.95f + ((hsh & 0xFF) / 255f) * 0.08f;
        int r = Math.min(255, (int) (((rgb >> 16) & 0xFF) * f));
        int g = Math.min(255, (int) (((rgb >> 8) & 0xFF) * f));
        int b = Math.min(255, (int) ((rgb & 0xFF) * f));
        return (r << 16) | (g << 8) | b;
    }
}
