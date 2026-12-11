package dihclient.schematic.library;

import java.util.Arrays;
import java.util.BitSet;

/**
 * A schematic reduced to what a preview needs: which cells are solid, and for every solid cell with at least one open
 * side, its colour and which sides are open. Cells buried on all six sides cannot be seen, so they are left out; the
 * Y-slice uncovers the layer it cuts through, and {@link IsoRenderer} reads that layer from {@link #solid} and
 * {@link #colorAt}. No game types, so it is unit tested and renders in tests.
 */
public final class VoxelModel {

    /** Bits of {@link #mask}: the open sides. */
    public static final int PX = 1, NX = 2, PY = 4, NY = 8, PZ = 16, NZ = 32;

    /** The colour of a cell, opaque RGB with alpha 0xFF, or 0 for an empty cell. */
    @FunctionalInterface
    public interface Cells {
        int color(int x, int y, int z);
    }

    public final int w;
    public final int h;
    public final int d;
    final BitSet solid;
    private final Cells cells;
    int[] index = new int[1024];
    int[] color = new int[1024];
    byte[] mask = new byte[1024];
    int count;
    /** Whether more cells were visible than the preview keeps; the rest are left out. */
    public final boolean truncated;
    public final long solidCount;

    private VoxelModel(int w, int h, int d, Cells cells, int maxVisible) {
        this.w = w;
        this.h = h;
        this.d = d;
        this.cells = cells;
        long volume = (long) w * h * d;
        if (volume > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("too large to preview");
        this.solid = new BitSet((int) volume);
        long solids = 0;
        for (int y = 0; y < h; y++) {
            for (int z = 0; z < d; z++) {
                int row = w * (z + d * y);
                for (int x = 0; x < w; x++) {
                    if (cells.color(x, y, z) != 0) {
                        solid.set(row + x);
                        solids++;
                    }
                }
            }
        }
        this.solidCount = solids;
        boolean cut = false;
        for (int i = solid.nextSetBit(0); i >= 0; i = solid.nextSetBit(i + 1)) {
            int x = i % w;
            int z = (i / w) % d;
            int y = i / (w * d);
            int m = openSides(x, y, z);
            if (m == 0) continue;
            if (count >= maxVisible) {
                cut = true;
                break;
            }
            if (count == index.length) {
                int n = Math.min(maxVisible, index.length * 2);
                index = Arrays.copyOf(index, n);
                color = Arrays.copyOf(color, n);
                mask = Arrays.copyOf(mask, n);
            }
            index[count] = i;
            color[count] = cells.color(x, y, z);
            mask[count] = (byte) m;
            count++;
        }
        this.truncated = cut;
    }

    /**
     * @param maxVisible how many visible cells to keep at most (each costs 9 bytes)
     */
    public static VoxelModel build(int w, int h, int d, Cells cells, int maxVisible) {
        return new VoxelModel(Math.max(0, w), Math.max(0, h), Math.max(0, d), cells, Math.max(1, maxVisible));
    }

    public boolean solid(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < w && y < h && z < d && solid.get(x + w * (z + d * y));
    }

    public int colorAt(int x, int y, int z) {
        return cells.color(x, y, z);
    }

    /** @return the sides of a cell with no solid neighbour, as {@link #PX} and friends */
    public int openSides(int x, int y, int z) {
        int m = 0;
        if (!solid(x + 1, y, z)) m |= PX;
        if (!solid(x - 1, y, z)) m |= NX;
        if (!solid(x, y + 1, z)) m |= PY;
        if (!solid(x, y - 1, z)) m |= NY;
        if (!solid(x, y, z + 1)) m |= PZ;
        if (!solid(x, y, z - 1)) m |= NZ;
        return m;
    }

    public int visibleCount() {
        return count;
    }
}
