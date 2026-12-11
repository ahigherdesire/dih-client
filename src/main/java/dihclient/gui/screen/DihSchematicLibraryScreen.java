package dihclient.gui.screen;

import baritone.utils.schematic.LoadedSchematic;
import com.mojang.blaze3d.platform.InputConstants;
import dihclient.gui.vanillaui.UiBounds;
import dihclient.gui.vanillaui.UiRenderer;
import dihclient.gui.vanillaui.components.CompactOverlayButton;
import dihclient.gui.vanillaui.components.CompactTheme;
import dihclient.gui.vanillaui.components.UiText;
import dihclient.gui.vanillaui.components.UiTone;
import dihclient.schematic.SchematicActions;
import dihclient.schematic.SchematicPlacement;
import dihclient.schematic.Schematics;
import dihclient.schematic.library.LibraryApi;
import dihclient.schematic.library.LibraryApi.Entry;
import dihclient.schematic.library.LibraryApi.Page;
import dihclient.schematic.library.LibraryApi.Query;
import dihclient.schematic.library.LibraryApi.Scope;
import dihclient.schematic.library.LibraryApi.Sort;
import dihclient.schematic.library.LibraryFiles;
import dihclient.schematic.library.LibraryFormat;
import dihclient.schematic.library.LibraryMaterials;
import dihclient.schematic.library.LibraryThumbs;
import dihclient.schematic.library.SchematicPreview;
import dihclient.util.DihColors;
import dihclient.util.DihDiscordLogin;
import dihclient.util.DihUiScale;
import dihclient.util.mm.MmRoleColors;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dihclient.gui.screen.DihScreenPalette.*;

/**
 * The Public Schematic Library: browse what other players shared (Explore, Starred, Profile), with a card grid,
 * categories with counts, sorting, search and pages; open one for a 3D preview with Y-slice and layer view, its full
 * material list (exportable as a shopping list), Download, Star, Load into placement, Report and Delete. Uploads go
 * through {@link DihSchematicUploadScreen}. Back and forward walk the views like a browser.
 */
public final class DihSchematicLibraryScreen extends DihScreen {
    private static final CompactTheme THEME = new CompactTheme();
    private static final int CARD_BG = 0xFF17171B;
    private static final int CARD_BG_HOVER = 0xFF1E1E24;
    private static final int CARD_BORDER = 0x22FFFFFF;
    private static final int SOFT_TEXT = 0xFFC8C8CC;
    private static final int STAR = 0xFFFFC857;
    private static final int[] CATEGORY_COLORS = {0xFF67E8F9, 0xFF4ADE80, 0xFFEF4444, 0xFFF472B6, 0xFFFBBF24, 0xFFA855F7, 0xFF8BA6FF, 0xFF9A9A9A};
    private static final int MAX_WIDTH = 980;
    private static final int MARGIN = 10;
    private static final int TOP_Y = 8;
    private static final int BAR_H = 26;
    private static final int SIDEBAR_W = 134;
    private static final int GAP = 8;
    private static final int CARD_MIN_W = 150;
    private static final int CARD_TEXT_H = 42;
    private static final int ROW = 15;
    private static final int MAT_ROW = 20;
    private static final int FOOTER_H = 24;
    private static final int CONTROLS_H = 22;

    private enum Kind { LIST, DETAIL }

    private record Nav(Kind kind, Query query, String id, Entry seed) {
        static Nav list(Query q) {
            return new Nav(Kind.LIST, q, "", null);
        }

        static Nav detail(Entry e) {
            return new Nav(Kind.DETAIL, null, e.id(), e);
        }
    }

    private record Hit(int x, int y, int w, int h, Runnable action) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final Screen parent;
    private final List<CompactOverlayButton> buttons = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private final Deque<Nav> back = new ArrayDeque<>();
    private final Deque<Nav> forward = new ArrayDeque<>();
    private final SchematicPreview preview = new SchematicPreview();
    private final Map<String, String> names = new HashMap<>();
    private Nav nav = Nav.list(new Query(Scope.EXPLORE, "", "", Sort.STARS, 1));
    private EditBox searchField;
    private long searchAt;

    private LibraryApi.Me me;
    private Page page;
    private String listError = "";
    private boolean listLoading;
    private int listSeq;
    private int gridScroll;

    private Entry detail;
    private String detailError = "";
    private String fileState = "";
    private LoadedSchematic schematic;
    private LibraryMaterials.Totals totals;
    private LibraryMaterials.Totals layerTotals;
    private int layerTotalsY = -1;
    private int detailSeq;
    private int matScroll;
    private boolean sliderDragging;
    private boolean previewDragging;
    private boolean busy;
    private long confirmDeleteUntil;
    private boolean reporting;

    public DihSchematicLibraryScreen(Screen parent) {
        super(Component.literal("Public Schematic Library"));
        this.parent = parent;
    }

    /** Opens on one entry, as after publishing it. */
    public DihSchematicLibraryScreen showing(Entry entry) {
        if (entry != null) {
            back.push(nav);
            nav = Nav.detail(entry);
        }
        return this;
    }

    /** Dev screenshots only: opens the first card on the page. */
    public void openFirstForScreenshot() {
        if (page != null && !page.items().isEmpty()) go(Nav.detail(page.items().getFirst()));
    }

    /** Dev screenshots only: layer view, a third of the way up. */
    public void layerViewForScreenshot() {
        if (!preview.ready()) return;
        preview.setLayer(true);
        preview.setSlice(preview.height() / 3);
        refreshLayerTotals();
        rebuild();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        searchField = new EditBox(this.font, 0, 0, 100, 16, Component.literal("Search"));
        searchField.setHint(Component.literal("Search name or author..."));
        searchField.setMaxLength(64);
        searchField.setValue(nav.kind() == Kind.LIST ? nav.query().text() : "");
        searchField.setResponder(v -> searchAt = Util.getMillis() + 300);
        addRenderableWidget(searchField);
        if (me == null) loadMe();
        if (nav.kind() == Kind.LIST && page == null && !listLoading) loadList();
        if (nav.kind() == Kind.DETAIL && detail == null) loadDetail(nav.seed());
        rebuild();
    }

    // ---- navigation ----

    private void go(Nav next) {
        back.push(nav);
        forward.clear();
        enter(next);
    }

    private void enter(Nav next) {
        Kind was = nav.kind();
        nav = next;
        if (next.kind() == Kind.LIST) {
            if (searchField != null && !searchField.getValue().equals(next.query().text())) searchField.setValue(next.query().text());
            searchAt = 0;
            if (was != Kind.LIST) gridScroll = 0;
            loadList();
        } else {
            loadDetail(next.seed());
        }
        rebuild();
    }

    private void goBack() {
        if (back.isEmpty()) {
            onClose();
            return;
        }
        forward.push(nav);
        enter(back.pop());
    }

    private void goForward() {
        if (forward.isEmpty()) return;
        back.push(nav);
        enter(forward.pop());
    }

    private Query query() {
        return nav.kind() == Kind.LIST ? nav.query() : new Query(Scope.EXPLORE, "", "", Sort.STARS, 1);
    }

    private void setQuery(Query q, boolean history) {
        if (history) go(Nav.list(q));
        else {
            nav = Nav.list(q);
            gridScroll = 0;
            loadList();
            rebuild();
        }
    }

    private void tab(Scope scope) {
        if ((scope == Scope.STARRED || scope == Scope.MINE) && !LibraryApi.signedIn()) {
            toast("Sign in with Discord to see " + (scope == Scope.STARRED ? "your stars." : "your uploads."), WARN);
            return;
        }
        Query q = query();
        go(Nav.list(new Query(scope, scope == Scope.EXPLORE ? q.text() : "", scope == Scope.EXPLORE ? q.category() : "",
            scope == Scope.MINE ? Sort.NEW : q.sort(), 1)));
    }

    // ---- loading ----

    private void loadMe() {
        if (!LibraryApi.signedIn()) {
            me = null;
            return;
        }
        LibraryApi.async("me", LibraryApi::me).whenComplete((m, err) -> this.minecraft.execute(() -> {
            if (m != null) me = m;
            rebuild();
        }));
    }

    private void loadList() {
        int seq = ++listSeq;
        listLoading = true;
        listError = "";
        Query q = nav.query();
        LibraryApi.async("list", () -> LibraryApi.list(q)).whenComplete((p, err) -> this.minecraft.execute(() -> {
            if (seq != listSeq) return;
            listLoading = false;
            if (err != null) listError = LibraryApi.message(err);
            else page = p;
            rebuild();
        }));
    }

    private void loadDetail(Entry seed) {
        int seq = ++detailSeq;
        detail = seed;
        detailError = "";
        schematic = null;
        totals = null;
        layerTotals = null;
        layerTotalsY = -1;
        matScroll = 0;
        confirmDeleteUntil = 0;
        reporting = false;
        fileState = "Downloading for the preview...";
        preview.clear("");
        String id = nav.id();
        LibraryApi.async("detail", () -> LibraryApi.detail(id)).whenComplete((e, err) -> this.minecraft.execute(() -> {
            if (seq != detailSeq) return;
            if (err != null) {
                detailError = LibraryApi.message(err);
                fileState = "";
                rebuild();
                return;
            }
            detail = e;
            rebuild();
            loadFile(seq, e);
        }));
    }

    private void loadFile(int seq, Entry e) {
        LibraryApi.async("file", () -> {
            byte[] bytes = LibraryFiles.cached(e);
            if (bytes == null || !cacheMatches(bytes, e)) {
                bytes = LibraryApi.download(e, true);
                LibraryFiles.cache(e, bytes);
            }
            LoadedSchematic s = LibraryFiles.parse(bytes, LibraryFiles.fileName(e));
            return new Object[]{s, LibraryMaterials.count(s, -1)};
        }).whenComplete((r, err) -> this.minecraft.execute(() -> {
            if (seq != detailSeq) return;
            if (err != null) {
                fileState = LibraryApi.message(err);
                preview.clear(fileState);
                rebuild();
                return;
            }
            schematic = (LoadedSchematic) r[0];
            totals = (LibraryMaterials.Totals) r[1];
            fileState = "";
            preview.show(schematic, this::rebuild);
            rebuild();
        }));
    }

    /** Re-counts the materials of the layer shown, when layer view moves to another one. */
    private void refreshLayerTotals() {
        if (schematic == null || !preview.view().layer()) return;
        int y = preview.view().slice();
        if (y == layerTotalsY) return;
        layerTotalsY = y;
        int seq = detailSeq;
        LoadedSchematic s = schematic;
        LibraryApi.async("layer", () -> LibraryMaterials.count(s, y)).whenComplete((t, err) -> this.minecraft.execute(() -> {
            if (seq == detailSeq && t != null && y == layerTotalsY) layerTotals = t;
        }));
    }

    // ---- actions ----

    private void download(boolean place) {
        Entry e = detail;
        if (e == null || busy) return;
        if (place && (this.minecraft.player == null || this.minecraft.level == null)) {
            toast("Join a world first, then load it into a placement.", WARN);
            return;
        }
        busy = true;
        rebuild();
        LibraryApi.async("download", () -> {
            byte[] bytes = LibraryApi.download(e, false);
            LibraryFiles.parse(bytes, LibraryFiles.fileName(e)); // refuse anything the loader would choke on
            LibraryFiles.cache(e, bytes);
            return LibraryFiles.saveToSchematics(e, bytes);
        }).whenComplete((rel, err) -> this.minecraft.execute(() -> {
            busy = false;
            if (err != null) {
                toast(LibraryApi.message(err), ERROR);
            } else if (!place) {
                toast("Saved to schematics/" + rel, SUCCESS);
            } else {
                try {
                    SchematicPlacement placement = SchematicActions.place(this.minecraft, rel, null);
                    this.minecraft.gui.setScreen(new DihSchematicPlacementScreen(placement, this));
                    return;
                } catch (IllegalArgumentException ex) {
                    toast(ex.getMessage(), ERROR);
                }
            }
            rebuild();
        }));
    }

    private void toggleStar() {
        Entry e = detail;
        if (e == null) return;
        if (!LibraryApi.signedIn()) {
            toast("Sign in with Discord to star schematics.", WARN);
            return;
        }
        boolean on = !e.starred();
        detail = e.withStar(on, Math.max(0, e.stars() + (on ? 1 : -1)));
        rebuild();
        LibraryApi.async("star", () -> LibraryApi.star(e.id(), on)).whenComplete((count, err) -> this.minecraft.execute(() -> {
            if (detail == null || !detail.id().equals(e.id())) return;
            if (err != null) {
                detail = e;
                toast(LibraryApi.message(err), ERROR);
            } else {
                detail = detail.withStar(on, count);
                if (me != null) loadMe();
            }
            rebuild();
        }));
    }

    private void report(String reason) {
        Entry e = detail;
        reporting = false;
        if (e == null) return;
        LibraryApi.async("report", () -> {
            LibraryApi.report(e.id(), reason, "");
            return true;
        }).whenComplete((ok, err) -> this.minecraft.execute(() -> {
            toast(err != null ? LibraryApi.message(err) : "Reported. Thanks; moderators will look at it.", err != null ? ERROR : SUCCESS);
            rebuild();
        }));
        rebuild();
    }

    private void delete() {
        Entry e = detail;
        if (e == null) return;
        if (Util.getMillis() > confirmDeleteUntil) {
            confirmDeleteUntil = Util.getMillis() + 4000;
            rebuild();
            return;
        }
        confirmDeleteUntil = 0;
        LibraryApi.async("delete", () -> {
            LibraryApi.delete(e.id());
            return true;
        }).whenComplete((ok, err) -> this.minecraft.execute(() -> {
            if (err != null) {
                toast(LibraryApi.message(err), ERROR);
                rebuild();
                return;
            }
            toast("Deleted " + e.name() + ".", SUCCESS);
            loadMe();
            page = null;
            if (back.isEmpty()) enter(Nav.list(new Query(Scope.MINE, "", "", Sort.NEW, 1)));
            else goBack();
            forward.clear();
        }));
    }

    private LibraryMaterials.Totals shownTotals() {
        return preview.view().layer() && layerTotals != null ? layerTotals : totals;
    }

    private void copyList() {
        LibraryMaterials.Totals t = shownTotals();
        if (t == null || detail == null) return;
        this.minecraft.keyboardHandler.setClipboard(LibraryMaterials.shoppingList(listTitle(), t, this::name, held()));
        toast("Copied the shopping list (" + t.types() + " items).", SUCCESS);
    }

    private void exportList() {
        LibraryMaterials.Totals t = shownTotals();
        if (t == null || detail == null) return;
        try {
            Path dir = Schematics.folder().toPath().resolve("materials");
            Files.createDirectories(dir);
            String base = LibraryFiles.fileName(detail).replaceAll("\\.[a-z]+$", "")
                + (preview.view().layer() ? "-layer" + preview.view().slice() : "");
            Files.writeString(dir.resolve(base + "-shopping.txt"), LibraryMaterials.shoppingList(listTitle(), t, this::name, held()),
                StandardCharsets.UTF_8);
            Files.writeString(dir.resolve(base + "-materials.csv"), LibraryMaterials.csv(t, this::name, held()), StandardCharsets.UTF_8);
            toast("Saved schematics/materials/" + base + "-shopping.txt and .csv", SUCCESS);
        } catch (Exception ex) {
            toast("Could not save the list: " + ex.getMessage(), ERROR);
        }
    }

    private String listTitle() {
        return detail.name() + (preview.view().layer() ? " (layer " + preview.view().slice() + ")" : "") + " by " + detail.author().name();
    }

    private java.util.function.ToIntFunction<String> held() {
        if (this.minecraft.player == null) return id -> 0;
        Map<String, Integer> h = SchematicActions.held(this.minecraft.player);
        return id -> h.getOrDefault(id, 0);
    }

    private String name(String id) {
        return names.computeIfAbsent(id, LibraryMaterials::displayName);
    }

    private void signIn() {
        toast("Opening Discord sign-in in your browser...", SUCCESS);
        DihDiscordLogin.signIn(err -> this.minecraft.execute(() -> {
            if (err.isEmpty()) {
                loadMe();
                if (nav.kind() == Kind.LIST) loadList();
            } else if (!DihDiscordLogin.isGateCode(err)) {
                toast(DihDiscordLogin.errorMessage(err), ERROR);
            }
            rebuild();
        }));
    }

    private void openUpload() {
        if (!LibraryApi.signedIn()) {
            signIn();
            return;
        }
        this.minecraft.gui.setScreen(new DihSchematicUploadScreen(this, me, published -> {
            page = null;
            loadMe();
            go(Nav.detail(published));
        }));
    }

    // ---- layout ----

    private int contentW() { return Math.min(MAX_WIDTH, screenWidth() - MARGIN * 2); }
    private int contentX() { return (screenWidth() - contentW()) / 2; }
    private int right() { return contentX() + contentW(); }
    private int bodyTop() { return TOP_Y + BAR_H + 8; }
    private int bottom() { return screenHeight() - 8; }
    private boolean narrow() { return contentW() < 460; }
    private int sidebarW() { return narrow() ? 0 : SIDEBAR_W; }
    private int gridX() { return contentX() + (narrow() ? 0 : SIDEBAR_W + 10); }
    private int gridW() { return right() - gridX(); }
    private int gridTop() { return bodyTop() + (narrow() ? 22 : 0) + 16; }
    private int gridBottom() { return bottom() - FOOTER_H; }
    private int columns() { return Math.max(1, (gridW() + GAP) / (CARD_MIN_W + GAP)); }
    private int cardW() { return (gridW() - GAP * (columns() - 1)) / columns(); }
    private int imageH() { return cardW() * 9 / 16; }
    private int cardH() { return imageH() + CARD_TEXT_H; }

    private int headerH() { return 40; }
    private int detailBodyTop() { return bodyTop() + headerH() + 6; }
    private int leftW() { return narrow() ? contentW() : contentW() * 57 / 100; }
    private int previewH() {
        int h = bottom() - detailBodyTop() - CONTROLS_H - 4;
        return narrow() ? Math.min(h, 180) : h;
    }
    private int sideX() { return narrow() ? contentX() : contentX() + leftW() + 10; }
    private int sideW() { return narrow() ? contentW() : right() - sideX(); }
    private int sideTop() { return narrow() ? detailBodyTop() + previewH() + CONTROLS_H + 10 : detailBodyTop(); }
    private int aboutH() { return 74; }
    private int matTop() { return sideTop() + aboutH() + 8; }
    private int matRowsTop() { return matTop() + 36; }
    private int matCols() { return Math.max(1, Math.min(3, (sideW() - 12) / 118)); }

    private int sliderX() { return contentX() + 160; }
    private int sliderW() { return Math.max(30, leftW() - 160 - 86); }
    private int controlsY() { return detailBodyTop() + previewH() + 4; }

    // ---- buttons ----

    private void rebuild() {
        buttons.clear();
        hits.clear();
        int x = contentX();
        int y = TOP_Y + 4;
        buttons.add(button(x + 6, y, 18, "<", this::goBack).setVariant(CompactOverlayButton.Variant.GHOST));
        CompactOverlayButton fwd = button(x + 26, y, 18, ">", this::goForward).setVariant(CompactOverlayButton.Variant.GHOST);
        fwd.active = !forward.isEmpty();
        buttons.add(fwd);
        Scope scope = nav.kind() == Kind.LIST ? nav.query().scope() : null;
        int tx = x + 52;
        tx = tabButton(tx, y, "Explore", Scope.EXPLORE, scope);
        tx = tabButton(tx, y, "Starred" + (me != null ? " (" + me.starred() + ")" : ""), Scope.STARRED, scope);
        tabButton(tx, y, "Profile" + (me != null ? " (" + me.uploads() + ")" : ""), Scope.MINE, scope);
        int r = right() - 6;
        if (LibraryApi.signedIn()) {
            buttons.add(button(r - 60, y, 60, "Upload", this::openUpload).setVariant(CompactOverlayButton.Variant.SUCCESS));
        } else {
            buttons.add(button(r - 122, y, 122, "Sign in with Discord", this::signIn).setVariant(CompactOverlayButton.Variant.PRIMARY));
        }

        boolean list = nav.kind() == Kind.LIST;
        if (searchField != null) {
            searchField.visible = list;
            if (narrow()) {
                searchField.setX(contentX());
                searchField.setY(bodyTop() + 1);
                searchField.setWidth(contentW() - 118);
            } else {
                searchField.setX(contentX() + 6);
                searchField.setY(bodyTop() + 6);
                searchField.setWidth(SIDEBAR_W - 12);
            }
        }
        if (list) rebuildList();
        else rebuildDetail();
    }

    private int tabButton(int x, int y, String label, Scope tab, Scope active) {
        int w = width(label) + 16;
        buttons.add(button(x, y, w, label, () -> tab(tab))
            .setVariant(tab == active ? CompactOverlayButton.Variant.SUCCESS : CompactOverlayButton.Variant.SECONDARY));
        return x + w + 4;
    }

    private CompactOverlayButton button(int x, int y, int w, String label, Runnable action) {
        return CompactOverlayButton.create(x, y, w, 18, Component.literal(label), b -> action.run());
    }

    private void rebuildList() {
        Query q = nav.query();
        if (!narrow()) {
            int sx = contentX() + 6;
            int sy = bodyTop() + 44;
            for (Sort s : Sort.values()) {
                Sort target = s;
                hits.add(new Hit(sx, sy, SIDEBAR_W - 12, ROW, () -> setQuery(new Query(q.scope(), q.text(), q.category(), target, 1), true)));
                sy += ROW;
            }
            sy += 22;
            hits.add(new Hit(sx, sy, SIDEBAR_W - 12, ROW, () -> setQuery(new Query(q.scope(), q.text(), "", q.sort(), 1), true)));
            sy += ROW;
            for (String c : LibraryApi.CATEGORIES) {
                String cat = c;
                hits.add(new Hit(sx, sy, SIDEBAR_W - 12, ROW,
                    () -> setQuery(new Query(q.scope(), q.text(), cat.equals(q.category()) ? "" : cat, q.sort(), 1), true)));
                sy += ROW;
            }
        } else {
            // narrow: sort cycles from a button under the search
            Sort next = Sort.values()[(q.sort().ordinal() + 1) % Sort.values().length];
            buttons.add(button(right() - 110, bodyTop(), 110, q.sort().label, () -> setQuery(new Query(q.scope(), q.text(), q.category(), next, 1), true)));
        }
        if (page != null) {
            int fy = bottom() - FOOTER_H + 4;
            CompactOverlayButton prev = button(gridX(), fy, 56, "< Prev", () -> setQuery(q.withPage(q.page() - 1), true));
            prev.active = q.page() > 1;
            CompactOverlayButton next = button(right() - 56, fy, 56, "Next >", () -> setQuery(q.withPage(q.page() + 1), true));
            next.active = q.page() < page.pages();
            buttons.add(prev);
            buttons.add(next);
            List<Entry> items = page.items();
            for (int i = 0; i < items.size(); i++) {
                Entry e = items.get(i);
                int cx = gridX() + (i % columns()) * (cardW() + GAP);
                int cy = gridTop() + (i / columns()) * (cardH() + GAP) - gridScroll;
                int top = Math.max(cy, gridTop());
                int bot = Math.min(cy + cardH(), gridBottom());
                if (bot > top) hits.add(new Hit(cx, top, cardW(), bot - top, () -> go(Nav.detail(e))));
            }
        } else if (!listError.isEmpty()) {
            buttons.add(button(gridX() + gridW() / 2 - 40, gridTop() + 60, 80, "Retry", this::loadList));
        }
    }

    private void rebuildDetail() {
        Entry e = detail;
        if (e == null) return;
        int r = right();
        int y = bodyTop() + 2;
        List<CompactOverlayButton> row = new ArrayList<>();
        boolean canDelete = e.canDelete() || e.mine();
        if (canDelete) {
            boolean confirm = Util.getMillis() < confirmDeleteUntil;
            row.add(button(0, y, confirm ? 92 : 50, confirm ? "Confirm delete" : "Delete", this::delete).setVariant(CompactOverlayButton.Variant.DANGER));
        }
        if (!e.mine()) {
            row.add(button(0, y, 50, "Report", () -> {
                if (!LibraryApi.signedIn()) toast("Sign in with Discord to report.", WARN);
                else {
                    reporting = !reporting;
                    rebuild();
                }
            }).setVariant(CompactOverlayButton.Variant.SECONDARY));
        }
        row.add(button(0, y, 66, "Place", () -> download(true)).setVariant(CompactOverlayButton.Variant.SECONDARY));
        String star = (e.starred() ? "Starred " : "Star ") + LibraryFormat.compact(e.stars());
        row.add(button(0, y, width(star) + 18, star, this::toggleStar)
            .setVariant(e.starred() ? CompactOverlayButton.Variant.FILTER_ON : CompactOverlayButton.Variant.SECONDARY));
        row.add(button(0, y, 70, busy ? "Working..." : "Download", () -> download(false)).setVariant(CompactOverlayButton.Variant.SUCCESS));
        int bx = r;
        for (CompactOverlayButton b : row) {
            bx -= b.getWidth();
            b.setX(bx);
            bx -= 4;
            if (busy && b.getMessage().getString().equals("Working...")) b.active = false;
            buttons.add(b);
        }
        if (reporting) {
            int dy = y + 22;
            int dx = r - 130;
            for (String reason : LibraryApi.REPORT_REASONS) {
                buttons.add(button(dx, dy, 130, reason, () -> report(reason)).setVariant(CompactOverlayButton.Variant.SECONDARY));
                dy += 20;
            }
        }

        if (preview.ready()) {
            int cy = controlsY();
            int cx = contentX();
            buttons.add(button(cx, cy, 44, "Reset", () -> {
                preview.reset();
                layerTotals = null;
                layerTotalsY = -1;
                rebuild();
            }).setVariant(CompactOverlayButton.Variant.SECONDARY));
            boolean layer = preview.view().layer();
            buttons.add(button(cx + 48, cy, 56, "Layers", () -> {
                preview.setLayer(!preview.view().layer());
                layerTotals = null;
                layerTotalsY = -1;
                matScroll = 0;
                refreshLayerTotals();
                rebuild();
            }).setVariant(layer ? CompactOverlayButton.Variant.FILTER_ON : CompactOverlayButton.Variant.SECONDARY));
            buttons.add(button(cx + 108, cy, 22, "-", () -> stepSlice(-1)).setVariant(CompactOverlayButton.Variant.SECONDARY));
            buttons.add(button(cx + 134, cy, 22, "+", () -> stepSlice(1)).setVariant(CompactOverlayButton.Variant.SECONDARY));
        }
        LibraryMaterials.Totals t = shownTotals();
        if (t != null) {
            int hy = matTop() + 4;
            buttons.add(button(sideX() + sideW() - 52, hy, 46, "Export", this::exportList).setVariant(CompactOverlayButton.Variant.SECONDARY));
            buttons.add(button(sideX() + sideW() - 104, hy, 48, "Copy", this::copyList).setVariant(CompactOverlayButton.Variant.SECONDARY));
        }
        if (!e.author().id().isEmpty()) {
            int nameEnd = contentX() + width("by ") + width(e.author().name());
            hits.add(new Hit(contentX(), bodyTop() + 18, nameEnd - contentX() + 4, 12,
                () -> go(Nav.list(new Query(Scope.EXPLORE, e.author().name(), "", Sort.NEW, 1)))));
        }
    }

    private void stepSlice(int delta) {
        preview.setSlice(preview.view().slice() + delta);
        refreshLayerTotals();
    }

    // ---- rendering ----

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        int mx = DihUiScale.toVirtualInt(mouseX);
        int my = DihUiScale.toVirtualInt(mouseY);
        DihUiScale.pushOverlayScale(graphics);
        try {
            UiRenderer.rect(graphics, UiBounds.of(0, 0, screenWidth(), screenHeight()), BG);
            renderBar(graphics);
            if (nav.kind() == Kind.LIST) renderList(graphics, mx, my);
            else renderDetail(graphics, mx, my);
            for (CompactOverlayButton b : buttons) CompactOverlayButton.renderStyled(graphics, this.font, b, mx, my);
            super.extractRenderState(graphics, mx, my, delta);
            if (nav.kind() == Kind.DETAIL) renderMaterialTooltip(graphics, mx, my);
        } finally {
            DihUiScale.popOverlayScale(graphics);
        }
    }

    private void renderBar(GuiGraphicsExtractor g) {
        int x = contentX();
        drawPanel(g, x, TOP_Y, contentW(), BAR_H, PANEL_BG);
        if (!LibraryApi.signedIn()) return;
        String name = me != null ? me.name() : LibraryApi.signedInName();
        String role = me != null && !me.role().isEmpty() && !"user".equals(me.role()) ? me.role() : DihDiscordLogin.role();
        int nameW = width(name);
        String badge = badge(role);
        int badgeW = badge.isEmpty() ? 0 : width(badge) + 8;
        int nx = right() - 6 - 60 - 8 - nameW - (badgeW > 0 ? badgeW + 4 : 0);
        int left = x + 52 + 200;
        if (nx < left) return;
        int ny = TOP_Y + 9;
        drawName(g, name, role, nx, ny, nameW + 2);
        if (badgeW > 0) drawBadge(g, badge, role, nx + nameW + 4, ny - 2);
    }

    // list

    private void renderList(GuiGraphicsExtractor g, int mx, int my) {
        Query q = nav.query();
        if (!narrow()) renderSidebar(g, q, mx, my);
        String heading = switch (q.scope()) {
            case EXPLORE -> q.category().isEmpty() ? "All schematics" : q.category();
            case STARRED -> "Your stars";
            case MINE -> "Your uploads";
        };
        if (!q.text().isEmpty()) heading += "  matching \"" + q.text() + "\"";
        String count = page == null ? "" : LibraryFormat.grouped(page.total()) + (page.total() == 1 ? " schematic" : " schematics");
        if (q.scope() == Scope.MINE && me != null) {
            count += "  |  " + me.uploadsLeft() + "/" + me.uploadsPerHour() + " uploads left this hour";
        }
        int hy = gridTop() - 14;
        int countW = width(count);
        text(g, heading, gridX(), hy, TEXT, Math.max(20, gridW() - countW - 12));
        text(g, count, right() - countW, hy, MUTED, countW + 2);

        if (page == null || page.items().isEmpty()) {
            String msg;
            if (!listError.isEmpty()) msg = listError;
            else if (listLoading || page == null) msg = "Loading...";
            else if (q.scope() == Scope.STARRED) msg = "No stars yet. Open a schematic and press Star to keep it here.";
            else if (q.scope() == Scope.MINE) msg = "You haven't shared anything yet. Press Upload to publish a schematic.";
            else if (!q.text().isEmpty() || !q.category().isEmpty()) msg = "Nothing matches. Try another word or category.";
            else msg = "The library is empty. Be the first: press Upload.";
            if (listLoading && page == null) renderPlaceholders(g);
            else {
                int w = width(msg);
                text(g, msg, gridX() + Math.max(0, (gridW() - w) / 2), gridTop() + 40, listError.isEmpty() ? MUTED : ERROR, gridW());
            }
            return;
        }
        int maxScroll = Math.max(0, ((page.items().size() + columns() - 1) / columns()) * (cardH() + GAP) - GAP - (gridBottom() - gridTop()));
        gridScroll = Math.max(0, Math.min(gridScroll, maxScroll));
        DihUiScale.enableOverlayScissor(g, gridX() - 1, gridTop(), right() + 1, gridBottom());
        try {
            List<Entry> items = page.items();
            for (int i = 0; i < items.size(); i++) {
                int cx = gridX() + (i % columns()) * (cardW() + GAP);
                int cy = gridTop() + (i / columns()) * (cardH() + GAP) - gridScroll;
                if (cy + cardH() < gridTop() || cy > gridBottom()) continue;
                boolean hover = mx >= cx && mx < cx + cardW() && my >= Math.max(cy, gridTop()) && my < Math.min(cy + cardH(), gridBottom());
                renderCard(g, items.get(i), cx, cy, hover);
            }
        } finally {
            g.disableScissor();
        }
        if (listLoading) UiRenderer.rect(g, UiBounds.of(gridX(), gridTop(), gridW(), gridBottom() - gridTop()), 0x60000000);
        String label = "Page " + q.page() + " of " + page.pages();
        int lw = width(label);
        text(g, label, gridX() + (gridW() - lw) / 2, bottom() - FOOTER_H + 9, MUTED, lw + 2);
    }

    private void renderSidebar(GuiGraphicsExtractor g, Query q, int mx, int my) {
        int x = contentX();
        drawPanel(g, x, bodyTop(), SIDEBAR_W, bottom() - bodyTop(), PANEL_BG_SOFT);
        int sx = x + 6;
        int sy = bodyTop() + 31;
        text(g, "SORT", sx + 2, sy, MUTED, 60);
        sy += 13;
        for (Sort s : Sort.values()) {
            sideRow(g, sx, sy, s.label, "", s == q.sort(), mx, my);
            sy += ROW;
        }
        sy += 9;
        text(g, "CATEGORIES", sx + 2, sy, MUTED, 100);
        sy += 13;
        String all = page == null ? "" : LibraryFormat.compact(page.all());
        sideRow(g, sx, sy, "All", all, q.category().isEmpty(), mx, my);
        sy += ROW;
        for (int i = 0; i < LibraryApi.CATEGORIES.size(); i++) {
            String c = LibraryApi.CATEGORIES.get(i);
            Integer n = page == null ? null : page.categories().get(c);
            UiRenderer.rect(g, UiBounds.of(sx + 4, sy + 5, 4, 4), CATEGORY_COLORS[i]);
            sideRow(g, sx + 8, sy, c, n == null ? "" : LibraryFormat.compact(n), c.equals(q.category()), mx, my);
            sy += ROW;
        }
        if (q.scope() == Scope.EXPLORE && sy + 40 < bottom()) {
            text(g, "Drag a card's preview", sx + 2, bottom() - 30, 0xFF6A6A70, SIDEBAR_W - 12);
            text(g, "to orbit it once open.", sx + 2, bottom() - 19, 0xFF6A6A70, SIDEBAR_W - 12);
        }
    }

    private void sideRow(GuiGraphicsExtractor g, int x, int y, String label, String count, boolean selected, int mx, int my) {
        int w = contentX() + SIDEBAR_W - 6 - x;
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + ROW;
        if (selected) UiRenderer.rect(g, UiBounds.of(x, y, w, ROW - 1), 0x2A3FE87E);
        else if (hover) UiRenderer.rect(g, UiBounds.of(x, y, w, ROW - 1), 0x18FFFFFF);
        if (selected) UiRenderer.rect(g, UiBounds.of(x, y, 2, ROW - 1), BORDER_ACTIVE);
        text(g, label, x + 8, y + 4, selected ? TEXT : SOFT_TEXT, w - 40);
        if (!count.isEmpty()) {
            int cw = width(count);
            text(g, count, x + w - cw - 4, y + 4, MUTED, cw + 2);
        }
    }

    private void renderPlaceholders(GuiGraphicsExtractor g) {
        double phase = (Util.getMillis() % 1400L) / 1400.0;
        int alpha = 0x14 + (int) (0x14 * (0.5 + 0.5 * Math.sin(phase * Math.PI * 2)));
        int shade = (alpha << 24) | 0xFFFFFF;
        for (int i = 0; i < columns() * 2; i++) {
            int x = gridX() + (i % columns()) * (cardW() + GAP);
            int y = gridTop() + (i / columns()) * (cardH() + GAP);
            if (y + cardH() > gridBottom()) break;
            UiRenderer.rect(g, UiBounds.of(x, y, cardW(), cardH()), CARD_BG);
            UiRenderer.rect(g, UiBounds.of(x, y, cardW(), imageH()), shade);
            UiRenderer.rect(g, UiBounds.of(x + 8, y + imageH() + 8, cardW() * 3 / 5, 7), shade);
            UiRenderer.rect(g, UiBounds.of(x + 8, y + imageH() + 22, cardW() / 3, 6), shade);
        }
    }

    private void renderCard(GuiGraphicsExtractor g, Entry e, int x, int y, boolean hover) {
        int w = cardW();
        int ih = imageH();
        int accent = categoryColor(e.categories().isEmpty() ? "Other" : e.categories().getFirst());
        UiRenderer.rect(g, UiBounds.of(x, y, w, cardH()), hover ? CARD_BG_HOVER : CARD_BG);
        LibraryThumbs.Thumb thumb = LibraryThumbs.get(e);
        if (thumb != null) {
            drawCover(g, thumb.id(), thumb.width(), thumb.height(), x, y, w, ih);
        } else {
            UiRenderer.rect(g, UiBounds.of(x, y, w, ih), 0xFF101014);
            UiRenderer.rect(g, UiBounds.of(x, y, w, ih), (accent & 0x00FFFFFF) | 0x26000000);
            String dims = e.sizeLabel();
            text(g, dims, x + (w - width(dims)) / 2, y + ih / 2 - 4, (accent & 0x00FFFFFF) | 0xC0000000, w);
        }
        if (hover) UiRenderer.rect(g, UiBounds.of(x, y, w, ih), 0x14FFFFFF);
        UiRenderer.outline(g, UiBounds.of(x, y, w, cardH()), hover ? accent : CARD_BORDER);

        // chips over the image
        int chipX = x + 5;
        for (String c : e.categories()) {
            int cw = width(c) + 8;
            if (chipX + cw > x + w - 40) break;
            UiRenderer.rect(g, UiBounds.of(chipX, y + 5, cw, 12), 0xD00E0E10);
            UiRenderer.rect(g, UiBounds.of(chipX, y + 5, 2, 12), categoryColor(c));
            text(g, c, chipX + 5, y + 7, SOFT_TEXT, cw);
            chipX += cw + 3;
        }
        if (e.hidden()) {
            String h = "HIDDEN";
            int hw = width(h) + 8;
            UiRenderer.rect(g, UiBounds.of(x + w - hw - 5, y + 5, hw, 12), 0xE0401010);
            text(g, h, x + w - hw - 1, y + 7, ERROR, hw);
        }

        int tx = x + 7;
        int ty = y + ih + 6;
        int tw = w - 14;
        text(g, e.name(), tx, ty, TEXT, tw);
        int by = ty + 12;
        text(g, "by", tx, by, MUTED, 14);
        int nameX = tx + width("by ");
        int nameW = Math.min(width(e.author().name()), tw - (nameX - tx) - 30);
        drawName(g, e.author().name(), e.author().role(), nameX, by, nameW);
        String badge = badge(e.author().role());
        if (!badge.isEmpty() && nameX + nameW + width(badge) + 12 < x + w - 4) drawBadge(g, badge, e.author().role(), nameX + nameW + 4, by - 2);

        int sy = by + 13;
        int sx = tx;
        drawStarIcon(g, sx, sy, e.starred() ? STAR : MUTED, e.starred());
        String stars = LibraryFormat.compact(e.stars());
        text(g, stars, sx + 11, sy + 1, e.starred() ? STAR : SOFT_TEXT, 40);
        sx += 11 + width(stars) + 8;
        drawDownloadIcon(g, sx, sy, MUTED);
        String dls = LibraryFormat.compact(e.downloads());
        text(g, dls, sx + 10, sy + 1, SOFT_TEXT, 40);
        String meta = LibraryFormat.compact(e.blocks()) + " blocks";
        int mw = width(meta);
        if (sx + 10 + width(dls) + 10 + mw < x + w - 6) text(g, meta, x + w - 7 - mw, sy + 1, MUTED, mw + 2);
    }

    private void drawCover(GuiGraphicsExtractor g, Identifier id, int iw, int ih, int x, int y, int w, int h) {
        int regionW = iw;
        int regionH = ih;
        int u = 0;
        int v = 0;
        if ((long) regionW * h > (long) regionH * w) {
            int fit = (int) ((long) regionH * w / h);
            u = (regionW - fit) / 2;
            regionW = fit;
        } else {
            int fit = (int) ((long) regionW * h / w);
            v = (regionH - fit) / 2;
            regionH = fit;
        }
        g.blit(RenderPipelines.GUI_TEXTURED, id, x, y, u, v, w, h, regionW, regionH, iw, ih);
    }

    // detail

    private void renderDetail(GuiGraphicsExtractor g, int mx, int my) {
        Entry e = detail;
        if (e == null) {
            String msg = detailError.isEmpty() ? "Loading..." : detailError;
            text(g, msg, contentX() + 10, bodyTop() + 20, detailError.isEmpty() ? MUTED : ERROR, contentW() - 20);
            return;
        }
        int x = contentX();
        int titleMax = Math.max(60, buttonsLeft() - x - 12);
        g.pose().pushMatrix();
        g.pose().translate(x, bodyTop() + 2);
        g.pose().scale(1.5f, 1.5f);
        text(g, e.name(), 0, 0, TEXT, (int) (titleMax / 1.5f));
        g.pose().popMatrix();
        int by = bodyTop() + 20;
        text(g, "by", x, by, MUTED, 14);
        int nx = x + width("by ");
        int nw = width(e.author().name());
        drawName(g, e.author().name(), e.author().role(), nx, by, nw + 2);
        int cx = nx + nw + 6;
        String badge = badge(e.author().role());
        if (!badge.isEmpty()) {
            drawBadge(g, badge, e.author().role(), cx, by - 2);
            cx += width(badge) + 12;
        }
        for (String c : e.categories()) {
            int cw = width(c) + 10;
            UiRenderer.rect(g, UiBounds.of(cx, by - 2, cw, 12), (categoryColor(c) & 0x00FFFFFF) | 0x30000000);
            UiRenderer.outline(g, UiBounds.of(cx, by - 2, cw, 12), (categoryColor(c) & 0x00FFFFFF) | 0x90000000);
            text(g, c, cx + 5, by, TEXT, cw);
            cx += cw + 4;
        }
        if (e.hidden()) text(g, "Hidden after reports; only you and moderators see it.", cx + 4, by, ERROR, Math.max(20, right() - cx - 8));

        renderPreview(g, mx, my);
        renderAbout(g, e);
        renderMaterials(g, mx, my);
        if (reporting) {
            int rx = right() - 134;
            int ry = bodyTop() + 22;
            UiRenderer.rect(g, UiBounds.of(rx, ry - 14, 138, 20 * LibraryApi.REPORT_REASONS.size() + 18), 0xF0141417);
            UiRenderer.outline(g, UiBounds.of(rx, ry - 14, 138, 20 * LibraryApi.REPORT_REASONS.size() + 18), BORDER);
            text(g, "Why report it?", rx + 4, ry - 11, MUTED, 130);
        }
    }

    private int buttonsLeft() {
        int min = right();
        for (CompactOverlayButton b : buttons) {
            if (b.getY() <= bodyTop() + 4 && b.getY() >= bodyTop()) min = Math.min(min, b.getX());
        }
        return min;
    }

    private void renderPreview(GuiGraphicsExtractor g, int mx, int my) {
        int x = contentX();
        int y = detailBodyTop();
        int w = leftW();
        int h = previewH();
        UiRenderer.rect(g, UiBounds.of(x, y, w, h), 0xFF101013);
        // faint floor grid behind the build
        for (int gx = x + 12; gx < x + w; gx += 24) UiRenderer.rect(g, UiBounds.of(gx, y, 1, h), 0x0AFFFFFF);
        for (int gy = y + 12; gy < y + h; gy += 24) UiRenderer.rect(g, UiBounds.of(x, gy, w, 1), 0x0AFFFFFF);
        DihUiScale.enableOverlayScissor(g, x, y, x + w, y + h);
        try {
            preview.render(g, x, y, w, h);
        } finally {
            g.disableScissor();
        }
        UiRenderer.outline(g, UiBounds.of(x, y, w, h), CARD_BORDER);
        Entry e = detail;
        if (!preview.ready()) {
            String msg = !fileState.isEmpty() ? fileState : preview.status().isEmpty() ? "Preparing preview..." : preview.status();
            int mw = width(msg);
            boolean bad = !fileState.isEmpty() && !fileState.startsWith("Downloading");
            text(g, msg, x + Math.max(6, (w - mw) / 2), y + h / 2 - 4, bad ? ERROR : MUTED, w - 12);
        } else {
            String zoom = Math.round(preview.zoom() * 100) + "%";
            int zw = width(zoom);
            UiRenderer.rect(g, UiBounds.of(x + w - zw - 12, y + 5, zw + 8, 12), 0xB0000000);
            text(g, zoom, x + w - zw - 8, y + 7, SOFT_TEXT, zw + 2);
            if (!preview.status().isEmpty()) text(g, preview.status(), x + 6, y + 7, WARN, w - zw - 24);
            String hint = preview.view().layer() ? "Layer view: drag to pan, scroll to zoom" : "Drag to orbit, right-drag to pan, scroll to zoom";
            if (mx >= x && mx < x + w && my >= y && my < y + h) text(g, hint, x + 6, y + h - 26, 0xB0C8C8CC, w - 12);
        }
        if (e != null) {
            String info = e.sizeLabel() + "  |  " + LibraryFormat.compact(e.blocks()) + " blocks  |  " + LibraryFormat.bytes(e.fileSize())
                + "  |  ." + e.format();
            UiRenderer.rect(g, UiBounds.of(x + 1, y + h - 14, w - 2, 13), 0xA0000000);
            text(g, info, x + 6, y + h - 11, SOFT_TEXT, w - 12);
        }
        if (preview.ready()) renderSlider(g, mx, my);
    }

    private void renderSlider(GuiGraphicsExtractor g, int mx, int my) {
        int cy = controlsY();
        int sx = sliderX();
        int sw = sliderW();
        int max = Math.max(1, preview.height() - 1);
        int slice = preview.view().slice();
        UiRenderer.rect(g, UiBounds.of(sx, cy + 8, sw, 3), 0xFF2A2A30);
        int fill = (int) ((long) sw * slice / max);
        UiRenderer.rect(g, UiBounds.of(sx, cy + 8, fill, 3), DihColors.accent());
        boolean hover = mx >= sx - 4 && mx < sx + sw + 4 && my >= cy && my < cy + 18;
        UiRenderer.rect(g, UiBounds.of(sx + fill - 3, cy + 3, 6, 13), hover || sliderDragging ? TEXT : SOFT_TEXT);
        String label = (preview.view().layer() ? "Layer " : "Y-Slice ") + slice + "/" + max;
        text(g, label, sx + sw + 8, cy + 5, preview.view().layer() ? STAR : SOFT_TEXT, 82);
    }

    private void renderAbout(GuiGraphicsExtractor g, Entry e) {
        int x = sideX();
        int y = sideTop();
        int w = sideW();
        drawPanel(g, x, y, w, aboutH(), PANEL_BG_SOFT);
        text(g, "About", x + 8, y + 6, TEXT, 60);
        int line = 0;
        for (String s : wrap(e.description().isEmpty() ? "No description." : e.description(), w - 16, 4)) {
            text(g, s, x + 8, y + 19 + line * 11, SOFT_TEXT, w - 16);
            line++;
        }
        String stats = LibraryFormat.compact(e.downloads()) + " downloads  |  " + LibraryFormat.compact(e.stars()) + " stars  |  "
            + LibraryFormat.ago(e.createdAt(), System.currentTimeMillis());
        text(g, stats, x + 8, y + aboutH() - 13, MUTED, w - 16);
    }

    private void renderMaterials(GuiGraphicsExtractor g, int mx, int my) {
        int x = sideX();
        int y = matTop();
        int w = sideW();
        int h = bottom() - y;
        if (h < 50) return;
        drawPanel(g, x, y, w, h, PANEL_BG_SOFT);
        boolean layer = preview.view().layer();
        text(g, layer ? "Materials: layer " + preview.view().slice() : "Materials", x + 8, y + 9, TEXT, w - 120);
        LibraryMaterials.Totals t = shownTotals();
        if (t == null) {
            text(g, schematic == null ? (fileState.isEmpty() ? "Counting..." : "Available once the file loads.") : "Counting...", x + 8, y + 24, MUTED, w - 16);
            return;
        }
        String sub = t.types() + " types  |  " + LibraryFormat.compact(t.blocks()) + " blocks";
        if (layer && layerTotals == null) sub = "Counting this layer...";
        text(g, sub, x + 8, y + 22, MUTED, w - 16);
        int cols = matCols();
        int colW = (w - 12) / cols;
        int top = matRowsTop();
        int visibleH = y + h - 4 - top;
        int rows = (t.lines().size() + t.unplaceable().size() + cols - 1) / cols;
        matScroll = Math.max(0, Math.min(matScroll, Math.max(0, rows * MAT_ROW - visibleH)));
        DihUiScale.enableOverlayScissor(g, x + 4, top, x + w - 4, y + h - 4);
        try {
            int i = 0;
            for (LibraryMaterials.Line line : t.lines()) {
                matCell(g, i++, cols, colW, x, top, line.item(), line.count(), false, mx, my);
            }
            for (Map.Entry<String, Long> u : t.unplaceable().entrySet()) {
                matCell(g, i++, cols, colW, x, top, u.getKey(), u.getValue(), true, mx, my);
            }
        } finally {
            g.disableScissor();
        }
        if (rows * MAT_ROW > visibleH) {
            int trackH = visibleH;
            int barH = Math.max(12, trackH * visibleH / (rows * MAT_ROW));
            int barY = top + (trackH - barH) * matScroll / Math.max(1, rows * MAT_ROW - visibleH);
            UiRenderer.rect(g, UiBounds.of(x + w - 4, barY, 2, barH), MUTED);
        }
    }

    private void matCell(GuiGraphicsExtractor g, int i, int cols, int colW, int x, int top, String id, long count,
                         boolean unplaceable, int mx, int my) {
        int cx = x + 6 + (i % cols) * colW;
        int cy = top + (i / cols) * MAT_ROW - matScroll;
        if (cy + MAT_ROW < top - MAT_ROW || cy > bottom()) return;
        boolean hover = mx >= cx && mx < cx + colW - 2 && my >= cy && my < cy + MAT_ROW - 1 && my >= top;
        UiRenderer.rect(g, UiBounds.of(cx, cy, colW - 2, MAT_ROW - 1), hover ? 0x22FFFFFF : 0x0CFFFFFF);
        Item item = LibraryMaterials.item(id);
        if (item == Items.AIR || !drawItem(g, item, cx + 2, cy + 2)) {
            UiRenderer.rect(g, UiBounds.of(cx + 4, cy + 4, 12, 12), 0x40FFFFFF);
        }
        String n = LibraryFormat.compact(count);
        int nw = width(n);
        text(g, name(id), cx + 21, cy + 6, unplaceable ? MUTED : SOFT_TEXT, colW - 21 - nw - 8);
        text(g, n, cx + colW - 6 - nw, cy + 6, unplaceable ? MUTED : TEXT, nw + 2);
    }

    /** Item icons need bound item components, which exist only in a world; outside one the cell gets a plain square. */
    private boolean itemIconsBroken;

    private boolean drawItem(GuiGraphicsExtractor g, Item item, int x, int y) {
        if (itemIconsBroken) return false;
        try {
            g.item(new ItemStack(item), x, y);
            return true;
        } catch (RuntimeException e) {
            itemIconsBroken = true;
            return false;
        }
    }

    private void renderMaterialTooltip(GuiGraphicsExtractor g, int mx, int my) {
        LibraryMaterials.Totals t = shownTotals();
        if (t == null || reporting) return;
        int x = sideX();
        int top = matRowsTop();
        if (mx < x + 6 || mx >= x + sideW() - 6 || my < top || my >= bottom() - 4) return;
        int cols = matCols();
        int colW = (sideW() - 12) / cols;
        int col = (mx - x - 6) / colW;
        int row = (my - top + matScroll) / MAT_ROW;
        if (col >= cols) return;
        int i = row * cols + col;
        String line;
        if (i < t.lines().size()) {
            LibraryMaterials.Line l = t.lines().get(i);
            line = name(l.item()) + "  |  " + LibraryFormat.grouped(l.count()) + " (" + LibraryFormat.stacks(l.count(), l.stackSize()) + ")";
        } else if (i - t.lines().size() < t.unplaceable().size()) {
            Map.Entry<String, Long> u = new ArrayList<>(t.unplaceable().entrySet()).get(i - t.lines().size());
            line = name(u.getKey()) + "  |  " + LibraryFormat.grouped(u.getValue()) + " (no item places it)";
        } else {
            return;
        }
        int w = width(line) + 10;
        int tx = Math.min(mx + 10, screenWidth() - w - 4);
        int ty = Math.max(4, my - 16);
        UiRenderer.rect(g, UiBounds.of(tx, ty, w, 14), 0xF0101014);
        UiRenderer.outline(g, UiBounds.of(tx, ty, w, 14), BORDER);
        text(g, line, tx + 5, ty + 3, TEXT, w);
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
        if (reporting) {
            reporting = false;
            rebuild();
            return true;
        }
        if (nav.kind() == Kind.DETAIL && preview.ready()) {
            int cy = controlsY();
            if (ve.button() == 0 && mx >= sliderX() - 4 && mx < sliderX() + sliderW() + 4 && my >= cy && my < cy + 18) {
                sliderDragging = true;
                slideTo(mx);
                return true;
            }
            if (overPreview(mx, my)) {
                previewDragging = true;
                preview.press(mx, my, ve.button(), ve.hasShiftDown());
                if (doubleClick && ve.button() == 0) preview.reset();
                return true;
            }
        }
        if (ve.button() == 0) {
            for (Hit h : List.copyOf(hits)) {
                if (h.contains(mx, my)) {
                    h.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(ve, doubleClick);
    }

    private boolean overPreview(double mx, double my) {
        return mx >= contentX() && mx < contentX() + leftW() && my >= detailBodyTop() && my < detailBodyTop() + previewH();
    }

    private void slideTo(double mx) {
        int max = Math.max(1, preview.height() - 1);
        int y = (int) Math.round((mx - sliderX()) / Math.max(1.0, sliderW()) * max);
        preview.setSlice(y);
        refreshLayerTotals();
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        MouseButtonEvent ve = virtualEvent(event);
        if (sliderDragging) {
            slideTo(ve.x());
            return true;
        }
        if (previewDragging && preview.drag(ve.x(), ve.y())) return true;
        return super.mouseDragged(ve, DihUiScale.toVirtual(dx), DihUiScale.toVirtual(dy));
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (sliderDragging || previewDragging) {
            sliderDragging = false;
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
        if (nav.kind() == Kind.DETAIL) {
            if (preview.ready() && overPreview(mx, my)) {
                preview.scroll(scrollY);
                return true;
            }
            if (mx >= sideX() && my >= matRowsTop()) {
                matScroll = Math.max(0, matScroll - (int) Math.signum(scrollY) * MAT_ROW * 2);
                return true;
            }
            if (preview.ready() && my >= controlsY() && my < controlsY() + 18 && mx < contentX() + leftW()) {
                stepSlice(scrollY > 0 ? 1 : -1);
                return true;
            }
            return true;
        }
        if (mx >= gridX()) {
            gridScroll = Math.max(0, gridScroll - (int) Math.signum(scrollY) * (cardH() + GAP) / 2);
            rebuild();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent input) {
        if (input.key() == InputConstants.KEY_ESCAPE) {
            if (reporting) {
                reporting = false;
                rebuild();
                return true;
            }
            onClose();
            return true;
        }
        if (searchField != null && searchField.isFocused()) return super.keyPressed(input);
        if (nav.kind() == Kind.DETAIL && preview.ready()) {
            if (input.key() == InputConstants.KEY_UP || input.key() == InputConstants.KEY_PAGEUP) {
                stepSlice(1);
                return true;
            }
            if (input.key() == InputConstants.KEY_DOWN || input.key() == InputConstants.KEY_PAGEDOWN) {
                stepSlice(-1);
                return true;
            }
        }
        if (input.key() == InputConstants.KEY_BACKSPACE && !back.isEmpty()) {
            goBack();
            return true;
        }
        return super.keyPressed(input);
    }

    @Override
    public void tick() {
        super.tick();
        if (searchAt != 0 && Util.getMillis() >= searchAt && nav.kind() == Kind.LIST) {
            searchAt = 0;
            Query q = nav.query();
            String text = safeTrim(searchField.getValue());
            if (!text.equals(q.text())) {
                Scope scope = q.scope();
                setQuery(new Query(scope, text, q.category(), q.sort(), 1), false);
            }
        }
        if (confirmDeleteUntil != 0 && Util.getMillis() > confirmDeleteUntil) {
            confirmDeleteUntil = 0;
            rebuild();
        }
    }

    @Override
    public void onClose() {
        preview.close();
        this.minecraft.gui.setScreen(parent);
    }

    // ---- drawing helpers ----

    private static String badge(String role) {
        return switch (role == null ? "" : role) {
            case "god" -> "GOD";
            case "admin" -> "ADMIN";
            case "gold" -> "GOLD";
            case "aqua" -> "AQUA";
            case "notbroke" -> "DONATOR";
            case "blue" -> "BLUE";
            default -> "";
        };
    }

    private void drawName(GuiGraphicsExtractor g, String name, String role, int x, int y, int maxW) {
        if (!MmRoleColors.isGradient(role)) {
            text(g, name, x, y, MmRoleColors.roleColor(role), maxW);
            return;
        }
        String fitted = UiText.trimToWidthEllipsis(this.font, name, maxW, font(), TEXT);
        int cx = x;
        for (int i = 0; i < fitted.length(); i++) {
            String ch = String.valueOf(fitted.charAt(i));
            int color = MmRoleColors.gradientNameColor(role, i, Math.max(1, fitted.length()));
            UiText.draw(g, this.font, ch, font(), color, cx, y, false);
            cx += UiText.width(this.font, ch, font(), color);
        }
    }

    private void drawBadge(GuiGraphicsExtractor g, String badge, String role, int x, int y) {
        int color = MmRoleColors.roleColor(role);
        int w = width(badge) + 8;
        UiRenderer.rect(g, UiBounds.of(x, y, w, 12), (color & 0x00FFFFFF) | 0x38000000);
        UiRenderer.outline(g, UiBounds.of(x, y, w, 12), (color & 0x00FFFFFF) | 0xB0000000);
        text(g, badge, x + 4, y + 2, color, w);
    }

    private static final String[] STAR_SHAPE = {
        "...#...", "..###..", "#######", ".#####.", "..###..", ".##.##.", "##...##"};
    private static final String[] DOWNLOAD_SHAPE = {
        "..###..", "..###..", "#######", ".#####.", "..###..", "...#...", "#######"};

    private static void drawStarIcon(GuiGraphicsExtractor g, int x, int y, int color, boolean filled) {
        drawShape(g, STAR_SHAPE, x, y, filled ? color : (color & 0x00FFFFFF) | 0xC0000000);
    }

    private static void drawDownloadIcon(GuiGraphicsExtractor g, int x, int y, int color) {
        drawShape(g, DOWNLOAD_SHAPE, x, y, color);
    }

    private static void drawShape(GuiGraphicsExtractor g, String[] shape, int x, int y, int color) {
        for (int r = 0; r < shape.length; r++) {
            String row = shape[r];
            int start = -1;
            for (int c = 0; c <= row.length(); c++) {
                boolean on = c < row.length() && row.charAt(c) == '#';
                if (on && start < 0) start = c;
                if (!on && start >= 0) {
                    UiRenderer.rect(g, UiBounds.of(x + start, y + r, c - start, 1), color);
                    start = -1;
                }
            }
        }
    }

    private static int categoryColor(String c) {
        int i = LibraryApi.CATEGORIES.indexOf(c);
        return CATEGORY_COLORS[i < 0 ? CATEGORY_COLORS.length - 1 : i];
    }

    private List<String> wrap(String text, int maxW, int maxLines) {
        List<String> out = new ArrayList<>();
        for (String para : text.split("\n")) {
            StringBuilder line = new StringBuilder();
            for (String word : para.split(" ")) {
                String next = line.isEmpty() ? word : line + " " + word;
                if (width(next) > maxW && !line.isEmpty()) {
                    out.add(line.toString());
                    line = new StringBuilder(word);
                } else {
                    line = new StringBuilder(next);
                }
                if (out.size() >= maxLines) break;
            }
            if (out.size() >= maxLines) break;
            out.add(line.toString());
        }
        if (out.size() > maxLines) out = out.subList(0, maxLines);
        if (out.size() == maxLines && maxLines > 0) {
            String last = out.get(maxLines - 1);
            if (width(last + "...") > maxW || String.join(" ", out).length() < text.replace("\n", " ").length()) {
                out.set(maxLines - 1, UiText.trimToWidthEllipsis(this.font, last + " ...", maxW, font(), TEXT));
            }
        }
        return out;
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

    /** A cached file is used only when it is as long as the server's copy (a cut-off write is downloaded again). */
    private static boolean cacheMatches(byte[] bytes, Entry e) {
        return bytes.length == e.fileSize();
    }
}
