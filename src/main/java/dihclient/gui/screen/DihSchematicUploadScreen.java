package dihclient.gui.screen;

import baritone.utils.schematic.LoadedSchematic;
import com.mojang.blaze3d.platform.InputConstants;
import dihclient.gui.vanillaui.UiBounds;
import dihclient.gui.vanillaui.UiRenderer;
import dihclient.gui.vanillaui.components.CompactOverlayButton;
import dihclient.gui.vanillaui.components.CompactTheme;
import dihclient.gui.vanillaui.components.UiText;
import dihclient.gui.vanillaui.components.UiTone;
import dihclient.schematic.SchematicFiles;
import dihclient.schematic.Schematics;
import dihclient.schematic.library.LibraryApi;
import dihclient.schematic.library.LibraryFiles;
import dihclient.schematic.library.LibraryFormat;
import dihclient.schematic.library.LibraryMaterials;
import dihclient.schematic.library.SchematicPreview;
import dihclient.util.DihFileDialogs;
import dihclient.util.DihUiScale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static dihclient.gui.screen.DihScreenPalette.*;

/**
 * Publishing a schematic to the library: local files on the left (the schematics folder, the newest downloads and
 * anything picked with Browse; too big or unshareable ones are marked and cannot be picked), the form on the right with
 * live character counts, 1 to 3 categories, a 3D preview of the chosen file and the uploads left this hour. The file
 * is checked here with the same limits the server applies, so a bad file is caught before it is sent.
 */
public final class DihSchematicUploadScreen extends DihScreen {
    private static final CompactTheme THEME = new CompactTheme();
    private static final int MAX_WIDTH = 860;
    private static final int TOP = 10;
    private static final int ROW = 16;
    private static final int NAME_MIN = 3;
    private static final int NAME_MAX = 32;
    private static final int DESC_MIN = 20;
    private static final int DESC_MAX = 500;

    private record FileItem(String label, Path path, long size, String ext) {
        boolean tooBig() {
            return size > LibraryApi.MAX_FILE_BYTES;
        }

        boolean shareable() {
            return LibraryFiles.SHAREABLE.contains(ext);
        }
    }

    private final Screen parent;
    private final LibraryApi.Me me;
    private final Consumer<LibraryApi.Entry> onPublished;
    private final SchematicPreview preview = new SchematicPreview();
    private final List<CompactOverlayButton> buttons = new ArrayList<>();
    private final Set<String> categories = new LinkedHashSet<>();
    private List<FileItem> files = List.of();
    private Path picked;
    private FileItem selected;
    private LoadedSchematic schematic;
    private byte[] bytes;
    private LibraryMaterials.Totals totals;
    private String fileStatus = "Pick a schematic on the left.";
    private boolean fileOk;
    private int loadSeq;
    private int listScroll;
    private boolean publishing;
    private boolean previewDragging;
    private String error = "";

    private EditBox nameField;
    private MultiLineEditBox descField;
    private String name = "";
    private String description = "";

    public DihSchematicUploadScreen(Screen parent, LibraryApi.Me me, Consumer<LibraryApi.Entry> onPublished) {
        super(Component.literal("Upload a schematic"));
        this.parent = parent;
        this.me = me;
        this.onPublished = onPublished;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        clearWidgets();
        files = listFiles();
        int fx = formX();
        int fw = formW();
        nameField = new EditBox(this.font, fx, TOP + 46, fw, 16, Component.literal("Name"));
        nameField.setMaxLength(NAME_MAX);
        nameField.setHint(Component.literal("e.g. Grand Citadel (17x17 chunks)"));
        nameField.setValue(name);
        nameField.setResponder(v -> {
            name = v;
            rebuild();
        });
        addRenderableWidget(nameField);
        descField = MultiLineEditBox.builder().setX(fx).setY(TOP + 80)
            .setPlaceholder(Component.literal("What is it, how big, what does it need? (20-500 characters)"))
            .build(this.font, fw, 52, Component.literal("Description"));
        descField.setCharacterLimit(DESC_MAX);
        descField.setValue(description);
        descField.setValueListener(v -> {
            description = v;
            rebuild();
        });
        addRenderableWidget(descField);
        rebuild();
    }

    private List<FileItem> listFiles() {
        List<FileItem> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (picked != null) add(out, seen, picked.getFileName().toString() + "  (picked)", picked);
        Path root = Schematics.folder().toPath();
        for (String rel : Schematics.files()) add(out, seen, rel, root.resolve(rel));
        for (Path p : Schematics.downloads()) add(out, seen, "Downloads/" + p.getFileName(), p);
        return out;
    }

    private static void add(List<FileItem> out, Set<String> seen, String label, Path p) {
        try {
            Path real = p.toAbsolutePath().normalize();
            if (!seen.add(real.toString())) return;
            out.add(new FileItem(label, real, Files.size(real), LibraryFiles.extension(real.getFileName().toString())));
        } catch (IOException | RuntimeException ignored) {
            // vanished
        }
    }

    // ---- layout ----

    private int contentW() { return Math.min(MAX_WIDTH, screenWidth() - 20); }
    private int contentX() { return (screenWidth() - contentW()) / 2; }
    private int listW() { return Math.max(150, contentW() * 40 / 100); }
    private int formX() { return contentX() + listW() + 14; }
    private int formW() { return contentX() + contentW() - formX() - 8; }
    private int listTop() { return TOP + 46; }
    private int bottomY() { return screenHeight() - 30; }
    private int chipsY() { return TOP + 146; }
    private int previewY() { return chipsY() + 46; }
    private int previewH() { return bottomY() - previewY() - 22; }

    private void rebuild() {
        buttons.clear();
        buttons.add(CompactOverlayButton.create(contentX() + listW() - 62, TOP + 26, 56, 16, Component.literal("Browse..."),
            b -> browse()).setVariant(CompactOverlayButton.Variant.SECONDARY));
        int cx = formX();
        int cy = chipsY() + 12;
        int chipW = (formW() - 3 * 4) / 4;
        for (int i = 0; i < LibraryApi.CATEGORIES.size(); i++) {
            String c = LibraryApi.CATEGORIES.get(i);
            boolean on = categories.contains(c);
            CompactOverlayButton chip = CompactOverlayButton.create(cx + (i % 4) * (chipW + 4), cy + (i / 4) * 17, chipW, 15,
                Component.literal(c), b -> toggle(c)).setVariant(on ? CompactOverlayButton.Variant.FILTER_ON : CompactOverlayButton.Variant.SECONDARY);
            chip.active = on || categories.size() < 3;
            buttons.add(chip);
        }
        int by = bottomY();
        int right = contentX() + contentW() - 8;
        CompactOverlayButton publish = CompactOverlayButton.create(right - 80, by, 80, 18,
            Component.literal(publishing ? "Publishing..." : "Publish"), b -> publish()).setVariant(CompactOverlayButton.Variant.SUCCESS);
        publish.active = !publishing && problem().isEmpty();
        buttons.add(publish);
        buttons.add(CompactOverlayButton.create(right - 150, by, 66, 18, Component.literal("Cancel"), b -> onClose())
            .setVariant(CompactOverlayButton.Variant.SECONDARY));
    }

    private void toggle(String c) {
        if (!categories.remove(c) && categories.size() < 3) categories.add(c);
        rebuild();
    }

    /** @return why Publish is off, or empty when the form is ready */
    private String problem() {
        if (me != null && me.uploadsLeft() <= 0) {
            long mins = Math.max(1, (me.nextUploadAt() - System.currentTimeMillis() + 59_999) / 60_000);
            return "No uploads left this hour; next in " + mins + " min.";
        }
        if (selected == null) return "Pick a schematic.";
        if (!fileOk) return schematic == null && error.isEmpty() ? "Checking the file..." : "This file can't be shared.";
        int n = name.strip().length();
        if (n < NAME_MIN || n > NAME_MAX) return "Name: " + NAME_MIN + "-" + NAME_MAX + " characters.";
        int d = description.strip().length();
        if (d < DESC_MIN) return "Description: at least " + DESC_MIN + " characters (" + d + " so far).";
        if (categories.isEmpty()) return "Pick 1 to 3 categories.";
        return "";
    }

    // ---- files ----

    private void browse() {
        Path downloads = SchematicFiles.downloadsFolder();
        String start = Files.isDirectory(downloads) ? downloads + java.io.File.separator : null;
        DihFileDialogs.openFile("Choose a schematic to share", start, LibraryFiles.SHAREABLE,
            "Schematics (.litematic, .schem, .nbt)", path -> this.minecraft.execute(() -> {
                try {
                    picked = Path.of(path);
                } catch (RuntimeException e) {
                    return;
                }
                files = listFiles();
                listScroll = 0;
                if (!files.isEmpty()) select(files.getFirst());
            }));
    }

    private void select(FileItem item) {
        if (item.tooBig() || !item.shareable()) return;
        selected = item;
        schematic = null;
        bytes = null;
        totals = null;
        fileOk = false;
        error = "";
        fileStatus = "Checking " + item.path().getFileName() + "...";
        preview.clear("");
        if (name.isBlank()) {
            String base = item.path().getFileName().toString().replaceAll("\\.[A-Za-z]+$", "").replace('_', ' ').strip();
            name = base.length() > NAME_MAX ? base.substring(0, NAME_MAX).strip() : base;
            if (nameField != null) nameField.setValue(name);
        }
        int seq = ++loadSeq;
        Path path = item.path();
        LibraryApi.async("upload-check", () -> {
            try {
                if (Files.size(path) > LibraryApi.MAX_FILE_BYTES) throw new IllegalArgumentException("Over 5 MB.");
                byte[] data = Files.readAllBytes(path);
                LoadedSchematic s = LibraryFiles.parse(data, path.getFileName().toString());
                return new Object[]{data, s, LibraryMaterials.count(s, -1)};
            } catch (IOException e) {
                throw new IllegalArgumentException("Could not read the file: " + e.getMessage());
            }
        }).whenComplete((r, err) -> this.minecraft.execute(() -> {
            if (seq != loadSeq) return;
            if (err != null) {
                error = LibraryApi.message(err);
                fileStatus = error;
                rebuild();
                return;
            }
            bytes = (byte[]) r[0];
            schematic = (LoadedSchematic) r[1];
            totals = (LibraryMaterials.Totals) r[2];
            fileOk = true;
            fileStatus = schematic.widthX() + "x" + schematic.heightY() + "x" + schematic.lengthZ() + "  |  "
                + LibraryFormat.compact(totals.blocks()) + " blocks  |  " + totals.types() + " types  |  " + LibraryFormat.bytes(bytes.length);
            preview.show(schematic, this::rebuild);
            rebuild();
        }));
        rebuild();
    }

    private void publish() {
        if (!problem().isEmpty() || publishing) return;
        publishing = true;
        error = "";
        rebuild();
        String n = name.strip();
        String d = description.strip();
        List<String> cats = List.copyOf(categories);
        String fileName = selected.path().getFileName().toString();
        byte[] data = bytes;
        LoadedSchematic s = schematic;
        LibraryMaterials.Totals t = totals;
        LibraryApi.async("publish", () -> {
            byte[] thumb = null;
            try {
                var model = SchematicPreview.model(s);
                thumb = SchematicPreview.thumbnailPng(model, 320, 180);
                if (thumb.length > LibraryApi.MAX_THUMB_BYTES) thumb = SchematicPreview.thumbnailPng(model, 192, 108);
                if (thumb.length > LibraryApi.MAX_THUMB_BYTES) thumb = null;
            } catch (IOException | RuntimeException e) {
                thumb = null; // publish without a picture rather than not at all
            }
            return LibraryApi.upload(n, d, cats, fileName, data, thumb, t.blocks(), t.types());
        }).whenComplete((entry, err) -> this.minecraft.execute(() -> {
            publishing = false;
            if (err != null) {
                error = LibraryApi.message(err);
                rebuild();
                return;
            }
            toast("Published " + entry.name() + ".", SUCCESS);
            preview.close();
            this.minecraft.gui.setScreen(parent);
            onPublished.accept(entry);
        }));
    }

    // ---- rendering ----

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        int mx = DihUiScale.toVirtualInt(mouseX);
        int my = DihUiScale.toVirtualInt(mouseY);
        DihUiScale.pushOverlayScale(graphics);
        try {
            UiRenderer.rect(graphics, UiBounds.of(0, 0, screenWidth(), screenHeight()), BG);
            int x = contentX();
            drawPanel(graphics, x, TOP, contentW(), screenHeight() - TOP - 6, PANEL_BG);
            UiRenderer.rect(graphics, UiBounds.of(x + 8, TOP + 8, 3, 18), BORDER_ACTIVE);
            text(graphics, "Upload a schematic", x + 16, TOP + 8, TEXT, contentW() - 30);
            text(graphics, "Shared publicly as " + LibraryApi.signedInName() + ". Up to 5 MB, .litematic / .schem / .nbt.",
                x + 16, TOP + 19, MUTED, contentW() - 30);
            renderFiles(graphics, mx, my);
            renderForm(graphics, mx, my);
            for (CompactOverlayButton b : buttons) CompactOverlayButton.renderStyled(graphics, this.font, b, mx, my);
            super.extractRenderState(graphics, mx, my, delta);
        } finally {
            DihUiScale.popOverlayScale(graphics);
        }
    }

    private void renderFiles(GuiGraphicsExtractor g, int mx, int my) {
        int x = contentX() + 8;
        int w = listW() - 8;
        text(g, "Your schematics", x, TOP + 30, TEXT, w - 70);
        int top = listTop();
        int bottom = screenHeight() - 14;
        UiRenderer.rect(g, UiBounds.of(x, top, w, bottom - top), 0x40000000);
        if (files.isEmpty()) {
            text(g, "Nothing found. Press Browse.", x + 6, top + 6, MUTED, w - 12);
            return;
        }
        int visible = (bottom - top) / ROW;
        listScroll = Math.max(0, Math.min(listScroll, Math.max(0, files.size() - visible)));
        for (int i = listScroll, y = top; i < files.size() && y + ROW <= bottom; i++, y += ROW) {
            FileItem f = files.get(i);
            boolean bad = f.tooBig() || !f.shareable();
            boolean sel = f == selected;
            boolean hover = !bad && mx >= x && mx < x + w && my >= y && my < y + ROW;
            if (sel) UiRenderer.rect(g, UiBounds.of(x, y, w, ROW - 1), 0x2A3FE87E);
            else if (hover) UiRenderer.rect(g, UiBounds.of(x, y, w, ROW - 1), 0x18FFFFFF);
            if (sel) UiRenderer.rect(g, UiBounds.of(x, y, 2, ROW - 1), BORDER_ACTIVE);
            String size = f.tooBig() ? LibraryFormat.bytes(f.size()) + " (max 5 MB)" : !f.shareable() ? "." + f.ext() + " not shared" : LibraryFormat.bytes(f.size());
            int sw = width(size);
            int color = f.tooBig() ? ERROR : !f.shareable() ? 0xFF6A6A70 : sel ? TEXT : 0xFFC8C8CC;
            text(g, f.label(), x + 6, y + 4, color, w - sw - 18);
            text(g, size, x + w - sw - 6, y + 4, f.tooBig() ? ERROR : MUTED, sw + 2);
        }
    }

    private void renderForm(GuiGraphicsExtractor g, int mx, int my) {
        int x = formX();
        int w = formW();
        label(g, "Name", name.strip().length() + "/" + NAME_MAX, name.strip().length() < NAME_MIN, x, TOP + 35, w);
        int d = description.strip().length();
        // the text box counts characters itself; this says how far from the minimum it is
        label(g, "Description", d < DESC_MIN ? (DESC_MIN - d) + " more needed" : "", d < DESC_MIN, x, TOP + 69, w);
        label(g, "Categories", categories.size() + "/3", categories.isEmpty(), x, chipsY(), w);

        int py = previewY();
        int ph = previewH();
        if (ph < 50) {
            // too short a window for a preview: just the file line
            text(g, fileStatus, x, py, error.isEmpty() ? MUTED : ERROR, w);
            renderStatus(g);
            return;
        }
        UiRenderer.rect(g, UiBounds.of(x, py, w, ph), 0xFF101013);
        DihUiScale.enableOverlayScissor(g, x, py, x + w, py + ph);
        try {
            preview.render(g, x, py, w, ph);
        } finally {
            g.disableScissor();
        }
        UiRenderer.outline(g, UiBounds.of(x, py, w, ph), 0x22FFFFFF);
        if (!preview.ready()) {
            String msg = selected == null ? "Preview" : error.isEmpty() ? "Preparing preview..." : "";
            text(g, msg, x + (w - width(msg)) / 2, py + ph / 2 - 4, MUTED, w);
        }
        text(g, fileStatus, x, py + ph + 4, error.isEmpty() ? MUTED : ERROR, w);
        renderStatus(g);
    }

    private void renderStatus(GuiGraphicsExtractor g) {
        int by = bottomY() + 5;
        String status;
        int color;
        if (!error.isEmpty() && selected != null && fileOk) {
            status = error;
            color = ERROR;
        } else if (!problem().isEmpty()) {
            status = problem();
            color = me != null && me.uploadsLeft() <= 0 ? ERROR : WARN;
        } else {
            status = me == null ? "Ready to publish." : me.uploadsLeft() + "/" + me.uploadsPerHour() + " uploads left this hour.";
            color = SUCCESS;
        }
        text(g, status, contentX() + listW() + 14, by, color, contentW() - listW() - 14 - 160);
    }

    private void label(GuiGraphicsExtractor g, String label, String count, boolean warn, int x, int y, int w) {
        text(g, label, x, y, TEXT, w - 50);
        int cw = width(count);
        text(g, count, x + w - cw, y, warn ? WARN : MUTED, cw + 2);
    }

    // ---- input ----

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        MouseButtonEvent ve = virtualEvent(event);
        double mx = ve.x();
        double my = ve.y();
        for (CompactOverlayButton b : buttons) {
            if (CompactOverlayButton.fireIfHit(b, mx, my, ve.button())) return true;
        }
        int x = contentX() + 8;
        int w = listW() - 8;
        int top = listTop();
        if (ve.button() == 0 && mx >= x && mx < x + w && my >= top && my < screenHeight() - 14) {
            int i = listScroll + (int) ((my - top) / ROW);
            if (i >= 0 && i < files.size()) {
                FileItem f = files.get(i);
                if (f.tooBig()) toast(f.label() + " is " + LibraryFormat.bytes(f.size()) + "; the limit is 5 MB.", ERROR);
                else if (!f.shareable()) toast("Only .litematic, .schem and .nbt files can be shared.", WARN);
                else select(f);
            }
            return true;
        }
        if (preview.ready() && previewH() >= 50 && mx >= formX() && mx < formX() + formW() && my >= previewY() && my < previewY() + previewH()) {
            previewDragging = true;
            preview.press(mx, my, ve.button(), ve.hasShiftDown());
            return true;
        }
        return super.mouseClicked(ve, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        MouseButtonEvent ve = virtualEvent(event);
        if (previewDragging && preview.drag(ve.x(), ve.y())) return true;
        return super.mouseDragged(ve, DihUiScale.toVirtual(dx), DihUiScale.toVirtual(dy));
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (previewDragging) {
            previewDragging = false;
            preview.release();
            return true;
        }
        return super.mouseReleased(virtualEvent(event));
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        double mx = DihUiScale.toVirtual(mouseX);
        double my = DihUiScale.toVirtual(mouseY);
        if (preview.ready() && mx >= formX() && my >= previewY() && my < previewY() + previewH()) {
            preview.scroll(scrollY);
            return true;
        }
        if (mx < contentX() + listW()) {
            listScroll = Math.max(0, listScroll - (int) Math.signum(scrollY) * 3);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent input) {
        if (input.key() == InputConstants.KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(input);
    }

    @Override
    public void onClose() {
        preview.close();
        this.minecraft.gui.setScreen(parent);
    }

    private int width(String s) {
        return UiText.width(this.font, s, font(), TEXT);
    }

    private void text(GuiGraphicsExtractor g, String s, int x, int y, int color, int maxW) {
        UiText.drawFitted(g, this.font, s, font(), color, x, y, Math.max(1, maxW), false);
    }

    private static Identifier font() {
        return THEME.fontFor(UiTone.BODY);
    }
}
