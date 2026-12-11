package dihclient.schematic.library;

import baritone.utils.schematic.LoadedSchematic;
import com.mojang.blaze3d.platform.NativeImage;
import dihclient.DihClientAddon;
import dihclient.util.DihUiScale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A live 3D preview of a schematic for a screen: drag to orbit, right-drag (or shift-drag) to pan, scroll to zoom, with
 * a Y-slice and a single-layer view. The cubes are drawn by {@link IsoRenderer} on a background thread at the screen's
 * real pixel size and shown as a texture; while a new frame renders the last one stays up, so dragging never stalls the
 * game. Coordinates are the screen's virtual ones.
 */
public final class SchematicPreview implements AutoCloseable {

    private static final AtomicInteger IDS = new AtomicInteger();
    private static final int MAX_VISIBLE = 6_000_000;
    private static final int MAX_TEX_W = 1400;
    private static final int MAX_TEX_H = 1000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dih-schematic-preview");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private final Identifier textureId = Identifier.fromNamespaceAndPath("dihclient", "library/preview_" + IDS.incrementAndGet());
    private final AtomicReference<Request> pending = new AtomicReference<>();
    private volatile VoxelModel model;
    private volatile int generation;
    private DynamicTexture texture;
    private int texW;
    private int texH;
    private boolean closed;
    private String status = "";

    private IsoRenderer.View view = new IsoRenderer.View(0, 0, 1, 0, 0, 0, false);
    private Request lastRequested;
    private float shownScale;
    private boolean dragging;
    private boolean panning;
    private double lastX;
    private double lastY;

    private record Request(int generation, IsoRenderer.View view, int w, int h) {}

    // ---- model ----

    /** Prepares the preview of a schematic in the background; {@code onReady} runs on the client thread after. */
    public void show(LoadedSchematic schematic, Runnable onReady) {
        int gen = ++generation;
        model = null;
        status = "Preparing preview...";
        view = IsoRenderer.View.initial(Math.max(1, schematic.heightY()));
        lastRequested = null;
        worker.execute(() -> {
            VoxelModel built;
            try {
                built = model(schematic);
            } catch (RuntimeException | OutOfMemoryError e) {
                DihClientAddon.LOG.warn("Schematic preview failed", e);
                Minecraft.getInstance().execute(() -> {
                    if (gen == generation) status = "No preview: " + e.getMessage();
                });
                return;
            }
            Minecraft.getInstance().execute(() -> {
                if (gen != generation || closed) return;
                model = built;
                status = built.truncated ? "Preview shows part of this huge build" : "";
                if (onReady != null) onReady.run();
            });
        });
    }

    public void clear(String message) {
        generation++;
        model = null;
        status = message == null ? "" : message;
    }

    public boolean ready() {
        return model != null;
    }

    public int height() {
        VoxelModel m = model;
        return m == null ? 0 : m.h;
    }

    public String status() {
        return status;
    }

    /** Builds the voxel model of a schematic, colouring blocks by their map colour. Call off the client thread. */
    public static VoxelModel model(LoadedSchematic s) {
        Map<BlockState, Integer> colors = new IdentityHashMap<>();
        return VoxelModel.build(s.widthX(), s.heightY(), s.lengthZ(), (x, y, z) -> {
            BlockState state = s.getDirect(x, y, z);
            if (state == null || state.isAir() || !s.contains(x, y, z)) return 0;
            Integer c = colors.get(state);
            if (c == null) {
                c = color(state);
                colors.put(state, c);
            }
            return c;
        }, MAX_VISIBLE);
    }

    private static int color(BlockState state) {
        if (state.is(Blocks.STRUCTURE_VOID) || state.is(Blocks.BARRIER) || state.is(Blocks.LIGHT)) return 0;
        try {
            MapColor mc = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (mc != null && mc != MapColor.NONE && mc.col != 0) return 0xFF000000 | mc.col;
        } catch (RuntimeException ignored) {
            // some blocks want a real world for their colour
        }
        return 0xFFB9D3DE; // glass and the like
    }

    // ---- view ----

    public IsoRenderer.View view() {
        return view;
    }

    public void reset() {
        VoxelModel m = model;
        if (m != null) view = IsoRenderer.View.initial(m.h);
    }

    public void setSlice(int y) {
        VoxelModel m = model;
        if (m == null) return;
        view = view.withSlice(Math.max(0, Math.min(m.h - 1, y)));
    }

    public void setLayer(boolean layer) {
        VoxelModel m = model;
        if (m == null) return;
        int slice = layer && view.slice() >= m.h - 1 ? 0 : view.slice();
        view = new IsoRenderer.View(view.yaw(), view.pitch(), view.zoom(), 0, 0, slice, layer);
    }

    public float zoom() {
        return view.zoom();
    }

    // ---- drawing ----

    public void render(GuiGraphicsExtractor graphics, int x, int y, int w, int h) {
        VoxelModel m = model;
        if (m != null && w > 4 && h > 4) {
            int pw = Math.min(MAX_TEX_W, Math.max(8, DihUiScale.virtualToFramebufferSize(w)));
            int ph = Math.min(MAX_TEX_H, Math.max(8, DihUiScale.virtualToFramebufferSize(h)));
            Request want = new Request(generation, view, pw, ph);
            if (!want.equals(lastRequested)) {
                lastRequested = want;
                if (pending.getAndSet(want) == null) worker.execute(this::drain);
            }
        }
        if (texture != null && m != null) {
            graphics.blit(RenderPipelines.GUI_TEXTURED, textureId, x, y, 0f, 0f, w, h, texW, texH, texW, texH);
        }
    }

    private void drain() {
        Request r;
        while ((r = pending.getAndSet(null)) != null) {
            VoxelModel m = model;
            if (m == null || r.generation != generation || closed) continue;
            IsoRenderer.Image image;
            try {
                image = IsoRenderer.render(m, r.view, r.w, r.h);
            } catch (RuntimeException | OutOfMemoryError e) {
                DihClientAddon.LOG.warn("Schematic preview render failed", e);
                continue;
            }
            Request done = r;
            Minecraft.getInstance().execute(() -> upload(done, image));
        }
    }

    private void upload(Request r, IsoRenderer.Image image) {
        if (closed || r.generation != generation) return;
        if (texture == null || texW != image.width() || texH != image.height()) {
            NativeImage pixels = new NativeImage(image.width(), image.height(), false);
            copy(image, pixels);
            texture = new DynamicTexture(() -> "DIH schematic preview", pixels);
            Minecraft.getInstance().getTextureManager().register(textureId, texture);
            texW = image.width();
            texH = image.height();
        } else {
            copy(image, texture.getPixels());
            texture.upload();
        }
        shownScale = image.scale();
    }

    private static void copy(IsoRenderer.Image image, NativeImage pixels) {
        int[] argb = image.argb();
        int w = image.width();
        for (int y = 0; y < image.height(); y++) {
            for (int x = 0; x < w; x++) pixels.setPixel(x, y, argb[y * w + x]);
        }
    }

    /** @return how many screen pixels one block is drawn at now */
    public float blockPixels() {
        return shownScale;
    }

    // ---- input (virtual coordinates; the caller checks the mouse is over the preview) ----

    public void press(double mx, double my, int button, boolean shift) {
        dragging = true;
        panning = button == 1 || shift;
        lastX = mx;
        lastY = my;
    }

    public boolean drag(double mx, double my) {
        if (!dragging) return false;
        double dx = mx - lastX, dy = my - lastY;
        lastX = mx;
        lastY = my;
        if (panning || view.layer()) {
            float k = (float) DihUiScale.virtualToFramebufferSize(100) / 100f;
            view = new IsoRenderer.View(view.yaw(), view.pitch(), view.zoom(), view.panX() + (float) dx * k,
                view.panY() + (float) dy * k, view.slice(), view.layer());
        } else {
            float pitch = (float) Math.max(0.05, Math.min(Math.PI / 2 - 0.05, view.pitch() + dy * 0.012));
            view = new IsoRenderer.View((float) (view.yaw() - dx * 0.012), pitch, view.zoom(), view.panX(), view.panY(),
                view.slice(), view.layer());
        }
        return true;
    }

    public boolean release() {
        boolean was = dragging;
        dragging = false;
        return was;
    }

    public void scroll(double amount) {
        float zoom = (float) Math.max(0.25, Math.min(64, view.zoom() * Math.pow(1.18, amount)));
        float k = zoom / view.zoom();
        view = new IsoRenderer.View(view.yaw(), view.pitch(), zoom, view.panX() * k, view.panY() * k, view.slice(), view.layer());
    }

    // ---- thumbnails ----

    /**
     * Renders the default view of a model and encodes it as PNG, for an upload's card. Call off the client thread.
     */
    public static byte[] thumbnailPng(VoxelModel m, int w, int h) throws IOException {
        IsoRenderer.Image image = IsoRenderer.render(m, IsoRenderer.View.initial(m.h), w, h);
        Path tmp = Files.createTempFile("dih-thumb", ".png");
        try (NativeImage pixels = new NativeImage(w, h, false)) {
            int[] argb = image.argb();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int c = argb[y * w + x];
                    pixels.setPixel(x, y, c == 0 ? 0xFF141418 : c);
                }
            }
            pixels.writeToFile(tmp);
            return Files.readAllBytes(tmp);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Override
    public void close() {
        closed = true;
        generation++;
        worker.shutdownNow();
        if (texture != null) {
            Minecraft.getInstance().getTextureManager().release(textureId);
            texture = null;
        }
    }
}
