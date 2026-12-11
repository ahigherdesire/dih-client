package dihclient.schematic.library;

import com.mojang.blaze3d.platform.NativeImage;
import dihclient.util.DihImageCodec;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Card thumbnails: fetched once per entry in the background, decoded off-thread, registered as textures on the client
 * thread, and the least recently drawn dropped past {@link #MAX}. Client thread only, except the fetch.
 */
public final class LibraryThumbs {

    public record Thumb(Identifier id, int width, int height) {}

    private static final int MAX = 96;
    private static final int MAX_SIDE = 512;
    private static final Map<String, Thumb> READY = new LinkedHashMap<>(16, 0.75f, true);
    private static final Set<String> LOADING = new HashSet<>();
    private static final Set<String> FAILED = new HashSet<>();

    private LibraryThumbs() {}

    /** @return the entry's thumbnail if it is loaded; otherwise starts loading it and returns null */
    public static Thumb get(LibraryApi.Entry entry) {
        if (!entry.thumb()) return null;
        Thumb t = READY.get(entry.id());
        if (t != null || FAILED.contains(entry.id()) || !LOADING.add(entry.id())) return t;
        String id = entry.id();
        LibraryApi.async("thumb", () -> {
            byte[] png = LibraryApi.thumb(id);
            NativeImage img = DihImageCodec.decode(png);
            if (img != null && (img.getWidth() > MAX_SIDE || img.getHeight() > MAX_SIDE)) {
                img.close();
                return null;
            }
            return img;
        }).whenComplete((img, err) -> Minecraft.getInstance().execute(() -> {
            LOADING.remove(id);
            if (img == null) {
                FAILED.add(id);
                return;
            }
            Identifier tex = Identifier.fromNamespaceAndPath("dihclient", "library/thumb_" + id);
            Minecraft.getInstance().getTextureManager().register(tex, new DynamicTexture(() -> "DIH library " + id, img));
            READY.put(id, new Thumb(tex, img.getWidth(), img.getHeight()));
            while (READY.size() > MAX) {
                String eldest = READY.keySet().iterator().next();
                Minecraft.getInstance().getTextureManager().release(READY.remove(eldest).id());
            }
        }));
        return null;
    }

    /** Forgets failures, so a refresh tries them again. */
    public static void retryFailed() {
        FAILED.clear();
    }
}
