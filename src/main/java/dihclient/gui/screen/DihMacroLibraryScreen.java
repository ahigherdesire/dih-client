package dihclient.gui.screen;

import com.mojang.blaze3d.platform.InputConstants;
import dihclient.gui.vanillaui.UiBounds;
import dihclient.gui.vanillaui.UiRenderer;
import dihclient.gui.vanillaui.components.CompactOverlayButton;
import dihclient.gui.vanillaui.components.CompactTheme;
import dihclient.gui.vanillaui.components.UiText;
import dihclient.gui.vanillaui.components.UiTone;
import dihclient.macrolib.MacroLibrary;
import dihclient.macrolib.MacroLibrary.Entry;
import dihclient.macrolib.MacroLibrary.Tab;
import dihclient.macrolib.MacroSafetyScan;
import dihclient.macrolib.MacroSafetyScan.Level;
import dihclient.macrolib.MacroSafetyScan.Verdict;
import dihclient.util.DihMacro;
import dihclient.util.DihMacroManager;
import dihclient.util.DihUiScale;
import dihclient.util.mm.MmRoleColors;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static dihclient.gui.screen.DihScreenPalette.*;

/**
 * The Public Macro Library: browse, inspect, star and install macros other players shared, and share your own.
 *
 * <p>Layout: a header with tabs (Explore, Starred, My Uploads), your signed-in name and Share; a toolbar with search and
 * sort; a category sidebar with live counts; a card grid; and, for the selected macro, an inspector with its safety
 * report and every step (click a step to see all of its stored fields). Nothing is installed before the player has
 * seen the inspector, and blocked macros cannot be installed at all.
 */
public final class DihMacroLibraryScreen extends DihScreen {
    private static final CompactTheme THEME = new CompactTheme();

    private static final int WINDOW_BG = 0xF00F1013;
    private static final int WINDOW_BORDER = 0x30FFFFFF;
    private static final int SURFACE = 0xFF16171C;
    private static final int SURFACE_HOVER = 0xFF1C1E25;
    private static final int SURFACE_SELECTED = 0xFF20232C;
    private static final int HAIRLINE = 0x1FFFFFFF;
    private static final int SOFT_TEXT = 0xFFC9CBD2;
    private static final int FAINT = 0xFF6B6F7A;
    private static final int ACCENT = 0xFF60A5FA;
    private static final int STAR = 0xFFFACC15;
    private static final int SAFE = 0xFF34D399;
    private static final int REVIEW = 0xFFFBBF24;
    private static final int BLOCKED = 0xFFF87171;

    private static final int MAX_W = 940;
    private static final int LINE = 11;
    private static final int HEADER_H = 30;
    private static final int TOOLBAR_H = 20;
    private static final int FOOTER_H = 24;
    private static final int SIDEBAR_W = 122;
    private static final int CARD_H = 74;
    private static final int GAP = 6;
    private static final int STEP_H = 15;

    private final Screen parent;
    private final List<CompactOverlayButton> buttons = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();

    private EditBox searchField;
    private String search = "";
    private long searchChangedAt;
    private boolean searchPending;
    private Tab tab = Tab.EXPLORE;
    private MacroLibrary.Tag category = MacroLibrary.Tag.ALL;
    private MacroLibrary.Sort sort = MacroLibrary.Sort.STARS;
    private int page = 1;
    private int cardScroll;
    private String selectedId = "";
    private int stepScroll;
    private final Set<Integer> expandedSteps = new HashSet<>();
    private boolean confirmInstall;
    private boolean confirmDelete;
    private int seenGeneration = -1;

    private enum Modal { NONE, SHARE, REPORT }

    private Modal modal = Modal.NONE;
    private EditBox shareName;
    private EditBox shareDescription;
    private String shareMacroName = "";
    private final LinkedHashSet<MacroLibrary.Tag> shareTags = new LinkedHashSet<>();
    private MacroLibrary.Prepared prepared;
    private int shareListScroll;
    private boolean publishing;
    private String shareMessage = "";

    public DihMacroLibraryScreen(Screen parent) {
        super(Component.literal("Macro Library"));
        this.parent = parent;
    }

    // ---- lifecycle ----

    @Override
    protected void init() {
        searchField = new EditBox(this.font, 0, 0, 100, 16, Component.literal("Search"));
        searchField.setHint(Component.literal("Search macros, authors, descriptions...  ( / )"));
        searchField.setMaxLength(64);
        searchField.setBordered(false);
        searchField.setValue(search);
        searchField.setResponder(value -> {
            if (safeTrim(value).equals(search)) return;
            search = safeTrim(value);
            searchChangedAt = Util.getMillis();
            searchPending = true;
        });
        addRenderableWidget(searchField);

        shareName = new EditBox(this.font, 0, 0, 100, 16, Component.literal("Name"));
        shareName.setHint(Component.literal("Name (3-40 chars)"));
        shareName.setMaxLength(40);
        shareName.setBordered(false);
        addRenderableWidget(shareName);
        shareDescription = new EditBox(this.font, 0, 0, 100, 16, Component.literal("Description"));
        shareDescription.setHint(Component.literal("What it does and how to set it up (10-400 chars)"));
        shareDescription.setMaxLength(400);
        shareDescription.setBordered(false);
        addRenderableWidget(shareDescription);

        layoutWidgets();
        if (seenGeneration < 0) reload();
    }

    @Override
    public void tick() {
        super.tick();
        if (searchPending && Util.getMillis() - searchChangedAt > 300) {
            searchPending = false;
            page = 1;
            reload();
        }
    }

    private void reload() {
        cardScroll = 0;
        MacroLibrary.query(tab, search, category, sort, page);
    }

    private void layoutWidgets() {
        boolean share = modal == Modal.SHARE;
        searchField.setX(toolbarX() + 16);
        searchField.setY(toolbarY() + 5);
        searchField.setWidth(Math.max(40, searchWidth() - 22));
        searchField.visible = modal == Modal.NONE;
        searchField.setHint(Component.literal(searchWidth() < 300 ? "Search...  ( / )" : "Search macros, authors, descriptions...  ( / )"));

        int fx = shareFormX();
        int fw = shareFormW();
        shareName.setX(fx + 6);
        shareName.setY(modalY() + 50);
        shareName.setWidth(fw - 12);
        shareDescription.setX(fx + 6);
        shareDescription.setY(modalY() + 86);
        shareDescription.setWidth(fw - 12);
        shareName.visible = share;
        shareDescription.visible = share;
    }

    // ---- layout ----

    private int winW() { return Math.min(MAX_W, screenWidth() - 16); }
    private int winX() { return (screenWidth() - winW()) / 2; }
    private int winY() { return 8; }
    private int winH() { return screenHeight() - 16; }
    private int toolbarX() { return winX() + 10; }
    private int toolbarY() { return winY() + HEADER_H + 6; }
    private int bodyTop() { return toolbarY() + TOOLBAR_H + 8; }
    private int bodyBottom() { return winY() + winH() - FOOTER_H - 6; }
    private boolean showSidebar() { return winW() >= 560; }
    private int sidebarX() { return winX() + 10; }
    private int gridX() { return showSidebar() ? sidebarX() + SIDEBAR_W + 8 : winX() + 10; }
    private boolean dockedPane() { return winW() >= 760; }
    private boolean paneOpen() { return selected() != null; }
    private int paneW() { return Math.max(270, Math.min(360, winW() * 38 / 100)); }
    private int paneX() { return winX() + winW() - 10 - paneW(); }
    private int gridRight() { return paneOpen() && dockedPane() ? paneX() - 8 : winX() + winW() - 10; }
    private int gridW() { return gridRight() - gridX(); }
    private int columns() { return gridW() >= 470 ? 2 : 1; }
    private int cardW() { return (gridW() - 6 - GAP * (columns() - 1)) / columns(); }

    /** Sort buttons, refresh: everything right of the search box. */
    private boolean compactToolbar() { return winW() < 640; }

    private String sortLabel(MacroLibrary.Sort s) {
        if (!compactToolbar()) return s.label;
        return switch (s) {
            case STARS -> "Top";
            case DOWNLOADS -> "Installs";
            case TRENDING -> "Trending";
            case NEWEST -> "New";
        };
    }

    private int sortStripW() {
        int w = 0;
        for (MacroLibrary.Sort s : MacroLibrary.Sort.values()) w += width(sortLabel(s)) + 14 + 4;
        return w + width("Refresh") + 14;
    }

    private int searchWidth() { return winW() - 20 - sortStripW() - 8; }

    private int modalW() { return Math.min(620, screenWidth() - 30); }
    private int modalH() { return Math.min(360, screenHeight() - 24); }
    private int modalX() { return (screenWidth() - modalW()) / 2; }
    private int modalY() { return (screenHeight() - modalH()) / 2; }
    private int shareListW() { return Math.max(150, modalW() * 36 / 100); }
    private int shareFormX() { return modalX() + 14 + shareListW() + 12; }
    private int shareFormW() { return modalX() + modalW() - 14 - shareFormX(); }

    // ---- render ----

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (seenGeneration != MacroLibrary.generation()) {
            seenGeneration = MacroLibrary.generation();
            Entry sel = selected();
            if (sel != null) MacroLibrary.loadDetail(sel);
        }
        int mx = DihUiScale.toVirtualInt(mouseX);
        int my = DihUiScale.toVirtualInt(mouseY);
        buttons.clear();
        hits.clear();
        layoutWidgets();
        boolean modalOpen = modal != Modal.NONE;
        int bx = modalOpen ? -1 : mx;
        int by = modalOpen ? -1 : my;
        DihUiScale.pushOverlayScale(graphics);
        try {
            UiRenderer.rect(graphics, UiBounds.of(0, 0, screenWidth(), screenHeight()), 0xB0000000);
            UiRenderer.roundedFrame(graphics, UiBounds.of(winX(), winY(), winW(), winH()), 6, WINDOW_BG, WINDOW_BORDER);
            renderHeader(graphics, bx, by);
            renderToolbar(graphics);
            if (showSidebar()) renderSidebar(graphics, bx, by);
            boolean overlayPane = paneOpen() && !dockedPane();
            renderGrid(graphics, overlayPane ? -1 : bx, overlayPane ? -1 : by);
            renderFooter(graphics);
            if (paneOpen()) renderPane(graphics, bx, by);

            if (!modalOpen) {
                for (CompactOverlayButton b : buttons) CompactOverlayButton.renderStyled(graphics, this.font, b, mx, my);
                super.extractRenderState(graphics, mx, my, delta);
            } else {
                buttons.clear();
                hits.clear();
                UiRenderer.rect(graphics, UiBounds.of(0, 0, screenWidth(), screenHeight()), 0xC0000000);
                if (modal == Modal.SHARE) renderShare(graphics, mx, my);
                else renderReport(graphics, mx, my);
                for (CompactOverlayButton b : buttons) CompactOverlayButton.renderStyled(graphics, this.font, b, mx, my);
                if (modal == Modal.SHARE) {
                    shareName.extractRenderState(graphics, mx, my, delta);
                    shareDescription.extractRenderState(graphics, mx, my, delta);
                }
            }
        } finally {
            DihUiScale.popOverlayScale(graphics);
        }
    }

    private void renderHeader(GuiGraphicsExtractor g, int mx, int my) {
        int x = winX() + 10;
        int y = winY() + 7;
        int right = winX() + winW() - 10;
        buttons.add(CompactOverlayButton.create(right - 18, y, 18, 18, Component.literal("x"), b -> onClose())
            .setVariant(CompactOverlayButton.Variant.GHOST));
        right -= 24;
        boolean narrow = winW() < 640;
        String shareLabel = narrow ? "+" : "+ Share";
        int shareW = narrow ? 18 : 66;
        buttons.add(CompactOverlayButton.create(right - shareW, y, shareW, 18, Component.literal(shareLabel), b -> openShare())
            .setVariant(CompactOverlayButton.Variant.SUCCESS));
        right -= shareW + 8;

        UiRenderer.rounded(g, UiBounds.of(x, y + 3, 3, 12), 1, ACCENT);
        String title = "Macro Library";
        text(g, title, x + 8, y + 5, TEXT, 120);
        int tx = x + 8 + width(title) + 12;

        String[] labels = {"Explore", "Starred" + (MacroLibrary.starredCount() > 0 ? " (" + MacroLibrary.starredCount() + ")" : ""), narrow ? "Mine" : "My Uploads"};
        int tabsW = 0;
        for (String l : labels) tabsW += width(l) + 16 + 4;
        int identityW = identityWidth();
        String sub = MacroLibrary.libraryTotal() > 0 ? MacroLibrary.libraryTotal() + " shared · every step scanned" : "every step scanned";
        boolean showSub = tx + width(sub) + 12 + tabsW + identityW + 8 < right;
        if (showSub) {
            text(g, sub, tx, y + 5, FAINT, width(sub) + 2);
            tx += width(sub) + 12;
        }
        tx = tab(g, tx, y, Tab.EXPLORE, labels[0]);
        tx = tab(g, tx, y, Tab.STARRED, labels[1]);
        tx = tab(g, tx, y, Tab.MINE, labels[2]);
        if (tx + identityW + 4 < right) identity(g, right, y + 5, mx, my);
        UiRenderer.rect(g, UiBounds.of(winX() + 1, winY() + HEADER_H, winW() - 2, 1), HAIRLINE);
    }

    private int identityWidth() {
        if (!MacroLibrary.signedIn()) return width("Not signed in");
        String badge = badge(MacroLibrary.myRole());
        return width(MacroLibrary.myName()) + (badge.isEmpty() ? 0 : width(badge) + 12);
    }

    private int tab(GuiGraphicsExtractor g, int x, int y, Tab which, String label) {
        int w = width(label) + 16;
        buttons.add(CompactOverlayButton.create(x, y, w, 18, Component.literal(label), b -> switchTab(which))
            .setVariant(tab == which ? CompactOverlayButton.Variant.FILTER_ON : CompactOverlayButton.Variant.FILTER_OFF));
        return x + w + 4;
    }

    /** Right-aligned "name [RANK]" in the rank's colours, or a sign-in hint. */
    private void identity(GuiGraphicsExtractor g, int right, int y, int mx, int my) {
        if (!MacroLibrary.signedIn()) {
            String s = "Not signed in";
            text(g, s, right - width(s), y, FAINT, width(s) + 2);
            return;
        }
        String role = MacroLibrary.myRole();
        String badge = badge(role);
        int badgeW = badge.isEmpty() ? 0 : width(badge) + 8;
        int x = right - badgeW - (badge.isEmpty() ? 0 : 4) - width(MacroLibrary.myName());
        x = nameWithBadge(g, MacroLibrary.myName(), role, x, y, 140);
    }

    private void renderToolbar(GuiGraphicsExtractor g) {
        boolean focused = searchField.isFocused();
        UiRenderer.roundedFrame(g, UiBounds.of(toolbarX(), toolbarY(), searchWidth(), 18), 4, 0xFF0B0C0F,
            focused ? (ACCENT & 0x00FFFFFF) | 0xCC000000 : 0x30FFFFFF);
        // magnifier
        UiRenderer.roundedFrame(g, UiBounds.of(toolbarX() + 5, toolbarY() + 5, 6, 6), 3, 0xFF0B0C0F, focused ? ACCENT : FAINT);
        UiRenderer.rect(g, UiBounds.of(toolbarX() + 10, toolbarY() + 10, 2, 2), focused ? ACCENT : FAINT);
        int x = toolbarX() + searchWidth() + 8;
        int y = toolbarY();
        for (MacroLibrary.Sort s : MacroLibrary.Sort.values()) {
            int w = width(sortLabel(s)) + 14;
            buttons.add(CompactOverlayButton.create(x, y, w, 18, Component.literal(sortLabel(s)), b -> setSort(s))
                .setVariant(sort == s ? CompactOverlayButton.Variant.FILTER_ON : CompactOverlayButton.Variant.FILTER_OFF));
            x += w + 4;
        }
        CompactOverlayButton refresh = CompactOverlayButton.create(x, y, width("Refresh") + 14, 18, Component.literal("Refresh"), b -> reload())
            .setVariant(CompactOverlayButton.Variant.SECONDARY);
        refresh.active = MacroLibrary.state() != MacroLibrary.State.LOADING;
        buttons.add(refresh);
    }

    private void renderSidebar(GuiGraphicsExtractor g, int mx, int my) {
        int x = sidebarX();
        int y = bodyTop();
        int h = bodyBottom() - y;
        UiRenderer.roundedFrame(g, UiBounds.of(x, y, SIDEBAR_W, h), 4, SURFACE, HAIRLINE);
        text(g, "CATEGORIES", x + 8, y + 7, FAINT, SIDEBAR_W - 16);
        int ry = y + 20;
        for (MacroLibrary.Tag t : MacroLibrary.Tag.values()) {
            boolean on = category == t;
            boolean hover = within(mx, my, x + 3, ry, SIDEBAR_W - 6, 15);
            if (on || hover) UiRenderer.rounded(g, UiBounds.of(x + 3, ry, SIDEBAR_W - 6, 15), 3, on ? 0x2A60A5FA : 0x14FFFFFF);
            if (on) UiRenderer.rect(g, UiBounds.of(x + 3, ry + 3, 2, 9), ACCENT);
            UiRenderer.disc(g, x + 13, ry + 7.5F, 2.5F, t.color);
            text(g, t.label, x + 21, ry + 4, on ? TEXT : SOFT_TEXT, SIDEBAR_W - 50);
            Integer n = t == MacroLibrary.Tag.ALL ? Integer.valueOf(MacroLibrary.libraryTotal()) : MacroLibrary.tagCounts().get(t.id);
            if (n != null && n > 0) {
                String c = compact(n);
                text(g, c, x + SIDEBAR_W - 9 - width(c), ry + 4, FAINT, 30);
            }
            MacroLibrary.Tag pick = t;
            hits.add(new Hit(x + 3, ry, SIDEBAR_W - 6, 15, () -> setCategory(pick)));
            ry += 16;
        }

        int ly = Math.max(ry + 10, y + h - 86);
        if (ly + 80 > y + h) return;
        UiRenderer.rect(g, UiBounds.of(x + 8, ly - 6, SIDEBAR_W - 16, 1), HAIRLINE);
        text(g, "SAFETY SCAN", x + 8, ly, FAINT, SIDEBAR_W - 16);
        ly += 13;
        ly = legend(g, x + 8, ly, SAFE, "Safe", "in-game steps only");
        ly = legend(g, x + 8, ly, REVIEW, "Review", "acts on the server");
        legend(g, x + 8, ly, BLOCKED, "Blocked", "can't be installed");
    }

    private int legend(GuiGraphicsExtractor g, int x, int y, int color, String label, String detail) {
        shield(g, x, y, color);
        text(g, label, x + 12, y, color, SIDEBAR_W - 28);
        text(g, detail, x + 12, y + 10, FAINT, SIDEBAR_W - 28);
        return y + 23;
    }

    private void renderGrid(GuiGraphicsExtractor g, int mx, int my) {
        int top = bodyTop();
        int bottom = bodyBottom();
        List<Entry> list = MacroLibrary.entries();
        MacroLibrary.State state = MacroLibrary.state();
        if (list.isEmpty()) {
            if (state == MacroLibrary.State.LOADING || state == MacroLibrary.State.IDLE) {
                placeholders(g);
                return;
            }
            String msg = state == MacroLibrary.State.FAILED ? MacroLibrary.lastError() : emptyText();
            int cx = gridX() + gridW() / 2;
            text(g, msg, cx - width(msg) / 2, top + 50, MUTED, gridW() - 20);
            if (state == MacroLibrary.State.READY && tab == Tab.EXPLORE && search.isEmpty()) {
                String hint = "Be the first: press + Share.";
                text(g, hint, cx - width(hint) / 2, top + 64, FAINT, gridW() - 20);
            }
            return;
        }
        clampCardScroll(list.size());
        DihUiScale.enableOverlayScissor(g, gridX(), top, gridRight(), bottom);
        try {
            for (int i = 0; i < list.size(); i++) {
                int col = i % columns();
                int row = i / columns();
                int x = gridX() + col * (cardW() + GAP);
                int y = top + row * (CARD_H + GAP) - cardScroll;
                if (y + CARD_H < top || y > bottom) continue;
                Entry e = list.get(i);
                boolean hover = mx >= x && mx < x + cardW() && my >= Math.max(y, top) && my < Math.min(y + CARD_H, bottom);
                renderCard(g, e, x, y, cardW(), hover);
                hits.add(new Hit(x, Math.max(y, top), cardW(), Math.min(y + CARD_H, bottom) - Math.max(y, top), () -> select(e)));
            }
        } finally {
            g.disableScissor();
        }
        if (state == MacroLibrary.State.LOADING) {
            int phase = (int) (Util.getMillis() / 4 % Math.max(1, gridW()));
            UiRenderer.rect(g, UiBounds.of(gridX() + phase, top - 3, Math.min(60, gridW() - phase), 1), ACCENT);
        }
        int rows = (list.size() + columns() - 1) / columns();
        int content = rows * (CARD_H + GAP) - GAP;
        int view = bottom - top;
        if (content > view) {
            int trackX = gridRight() - 3;
            int thumbH = Math.max(18, view * view / content);
            int thumbY = top + (view - thumbH) * cardScroll / Math.max(1, content - view);
            UiRenderer.rounded(g, UiBounds.of(trackX, thumbY, 3, thumbH), 1, 0x55FFFFFF);
        }
    }

    private void renderCard(GuiGraphicsExtractor g, Entry e, int x, int y, int w, boolean hover) {
        boolean sel = e.id().equals(selectedId);
        int accent = tagColor(e);
        UiRenderer.roundedFrame(g, UiBounds.of(x, y, w, CARD_H), 4, sel ? SURFACE_SELECTED : hover ? SURFACE_HOVER : SURFACE,
            sel ? (accent & 0x00FFFFFF) | 0xCC000000 : hover ? 0x33FFFFFF : HAIRLINE);
        UiRenderer.rounded(g, UiBounds.of(x, y + 6, 2, CARD_H - 12), 1, accent);

        int tx = x + 10;
        int inner = w - 20;
        String meta = size(e.size()) + " · " + ago(e.created());
        int metaW = width(meta);
        text(g, e.name(), tx, y + 7, TEXT, inner - metaW - 8);
        text(g, meta, x + w - 10 - metaW, y + 7, FAINT, metaW + 2);

        String stats = e.steps() + " steps   ★ " + compact(e.stars()) + "   ↓ " + compact(e.downloads());
        int statsW = width(stats);
        text(g, "by", tx, y + 19, FAINT, 14);
        nameWithBadge(g, e.author().name(), e.author().role(), tx + width("by ") + 1, y + 19, inner - statsW - 30);
        int sx = x + w - 10 - statsW;
        text(g, e.steps() + " steps", sx, y + 19, MUTED, statsW);
        int starX = sx + width(e.steps() + " steps   ");
        text(g, "★ " + compact(e.stars()), starX, y + 19, MacroLibrary.isStarred(e.id()) ? STAR : MUTED, 60);
        int dlX = starX + width("★ " + compact(e.stars()) + "   ");
        text(g, "↓ " + compact(e.downloads()), dlX, y + 19, MUTED, 60);

        int ly = y + 32;
        for (String line : wrap(e.description(), inner, 2)) {
            text(g, line, tx, ly, SOFT_TEXT, inner);
            ly += LINE;
        }

        int cy = y + CARD_H - 15;
        Verdict verdict = previewVerdict(e);
        String pill = MacroLibrary.installedThisSession(e.id()) ? "Installed" : verdict.label;
        int pillColor = MacroLibrary.installedThisSession(e.id()) ? ACCENT : verdictColor(verdict);
        int pillW = width(pill) + 18;
        int px = x + w - 10 - pillW;
        UiRenderer.rounded(g, UiBounds.of(px, cy, pillW, 11), 3, (pillColor & 0x00FFFFFF) | 0x22000000);
        shield(g, px + 3, cy + 1, pillColor);
        text(g, pill, px + 13, cy + 2, pillColor, pillW);
        chips(g, e.tags(), tx, cy, px - 6 - tx);
    }

    private void placeholders(GuiGraphicsExtractor g) {
        double phase = (Util.getMillis() % 1400L) / 1400.0;
        int alpha = 0x10 + (int) (0x10 * (0.5 + 0.5 * Math.sin(phase * Math.PI * 2)));
        int shade = (alpha << 24) | 0xFFFFFF;
        for (int i = 0; i < columns() * 4; i++) {
            int x = gridX() + (i % columns()) * (cardW() + GAP);
            int y = bodyTop() + (i / columns()) * (CARD_H + GAP);
            if (y + CARD_H > bodyBottom()) break;
            UiRenderer.roundedFrame(g, UiBounds.of(x, y, cardW(), CARD_H), 4, SURFACE, HAIRLINE);
            UiRenderer.rounded(g, UiBounds.of(x + 10, y + 8, cardW() / 2, 7), 2, shade);
            UiRenderer.rounded(g, UiBounds.of(x + 10, y + 21, cardW() / 3, 6), 2, shade);
            UiRenderer.rounded(g, UiBounds.of(x + 10, y + 35, cardW() - 20, 6), 2, shade);
            UiRenderer.rounded(g, UiBounds.of(x + 10, y + 46, cardW() * 2 / 3, 6), 2, shade);
            UiRenderer.rounded(g, UiBounds.of(x + 10, y + CARD_H - 15, 46, 10), 3, shade);
        }
    }

    private void renderFooter(GuiGraphicsExtractor g) {
        int y = winY() + winH() - FOOTER_H;
        UiRenderer.rect(g, UiBounds.of(winX() + 1, y - 2, winW() - 2, 1), HAIRLINE);
        int x = gridX();
        int pages = MacroLibrary.pages();
        CompactOverlayButton prev = CompactOverlayButton.create(x, y + 2, 48, 16, Component.literal("‹ Prev"), b -> goPage(page - 1))
            .setVariant(CompactOverlayButton.Variant.SECONDARY);
        prev.active = page > 1;
        buttons.add(prev);
        x += 52;
        int first = Math.max(1, Math.min(page - 2, pages - 4));
        for (int p = first; p <= Math.min(pages, first + 4); p++) {
            int target = p;
            String label = Integer.toString(p);
            int w = Math.max(18, width(label) + 10);
            buttons.add(CompactOverlayButton.create(x, y + 2, w, 16, Component.literal(label), b -> goPage(target))
                .setVariant(p == page ? CompactOverlayButton.Variant.FILTER_ON : CompactOverlayButton.Variant.FILTER_OFF));
            x += w + 3;
        }
        CompactOverlayButton next = CompactOverlayButton.create(x + 1, y + 2, 48, 16, Component.literal("Next ›"), b -> goPage(page + 1))
            .setVariant(CompactOverlayButton.Variant.SECONDARY);
        next.active = page < pages;
        buttons.add(next);
        String info = MacroLibrary.total() + (MacroLibrary.total() == 1 ? " macro" : " macros") + " · page " + page + " of " + pages;
        text(g, info, x + 58, y + 6, FAINT, 200);
        String keys = "/ search · ↑↓ browse · Enter inspect · Esc close";
        int kw = width(keys);
        if (x + 58 + width(info) + 20 < winX() + winW() - 10 - kw) text(g, keys, winX() + winW() - 10 - kw, y + 6, FAINT, kw + 2);
    }

    // ---- inspector ----

    private void renderPane(GuiGraphicsExtractor g, int mx, int my) {
        Entry e = selected();
        if (e == null) return;
        int x = dockedPane() ? paneX() : winX() + 30;
        int w = dockedPane() ? paneW() : winW() - 60;
        int y = bodyTop();
        int h = bodyBottom() - y;
        if (!dockedPane()) UiRenderer.rect(g, UiBounds.of(winX() + 1, y - 2, winW() - 2, h + 4), 0xA0000000);
        int accent = tagColor(e);
        UiRenderer.roundedFrame(g, UiBounds.of(x, y, w, h), 5, SURFACE, (accent & 0x00FFFFFF) | 0x66000000);
        UiRenderer.rounded(g, UiBounds.of(x + 1, y + 1, w - 2, 2), 1, accent);

        int ix = x + 10;
        int iw = w - 20;
        buttons.add(CompactOverlayButton.create(x + w - 22, y + 6, 16, 16, Component.literal("x"), b -> select(null))
            .setVariant(CompactOverlayButton.Variant.GHOST));

        g.pose().pushMatrix();
        g.pose().translate(ix, y + 9);
        g.pose().scale(1.25F, 1.25F);
        text(g, e.name(), 0, 0, TEXT, (int) ((iw - 24) / 1.25F));
        g.pose().popMatrix();
        int cy = y + 25;
        text(g, "by", ix, cy, FAINT, 14);
        nameWithBadge(g, e.author().name(), e.author().role(), ix + width("by ") + 1, cy, iw - 20);
        cy += 13;
        chips(g, e.tags(), ix, cy, iw);
        cy += 15;

        if (h >= 230) {
            int statW = (iw - 9) / 4;
            stat(g, ix, cy, statW, compact(e.stars()), "stars", MacroLibrary.isStarred(e.id()) ? STAR : TEXT);
            stat(g, ix + (statW + 3), cy, statW, compact(e.downloads()), "installs", TEXT);
            stat(g, ix + (statW + 3) * 2, cy, statW, Integer.toString(e.steps()), "steps", TEXT);
            stat(g, ix + (statW + 3) * 3, cy, statW, size(e.size()), ago(e.created()), TEXT);
            cy += 30;
        } else {
            text(g, compact(e.stars()) + " stars · " + compact(e.downloads()) + " installs · " + e.steps() + " steps · " + ago(e.created()), ix, cy, MUTED, iw);
            cy += 13;
        }

        MacroLibrary.Detail detail = MacroLibrary.detail(e.id());
        boolean scanned = detail != null && detail.scan() != null;
        boolean blocked = scanned && detail.scan().verdict() == Verdict.BLOCKED;
        boolean mine = !e.author().id().isEmpty() && e.author().id().equals(MacroLibrary.myId());
        boolean moderator = "god".equals(MacroLibrary.myRole()) || "admin".equals(MacroLibrary.myRole());

        int bw = iw;
        int starW = 52;
        int reportW = 52;
        int deleteW = (mine || moderator) ? 52 : 0;
        int installW = bw - starW - reportW - deleteW - 4 * (deleteW > 0 ? 3 : 2);
        String installLabel = !scanned ? (detail != null && !detail.error().isEmpty() ? "Unavailable" : "Scanning...")
            : blocked ? "Blocked by scan"
            : MacroLibrary.installedThisSession(e.id()) ? "Install again"
            : confirmInstall ? "Click again to install"
            : detail.scan().verdict() == Verdict.REVIEW ? "Review & install" : "Install";
        CompactOverlayButton install = CompactOverlayButton.create(ix, cy, installW, 18, Component.literal(installLabel), b -> onInstall())
            .setVariant(blocked ? CompactOverlayButton.Variant.DANGER : confirmInstall ? CompactOverlayButton.Variant.PRIMARY : CompactOverlayButton.Variant.SUCCESS);
        install.active = scanned && !blocked;
        buttons.add(install);
        int bx = ix + installW + 4;
        buttons.add(CompactOverlayButton.create(bx, cy, starW, 18,
                Component.literal(MacroLibrary.isStarred(e.id()) ? "Starred" : "Star"), b -> onStar(e))
            .setVariant(MacroLibrary.isStarred(e.id()) ? CompactOverlayButton.Variant.FILTER_ON : CompactOverlayButton.Variant.SECONDARY));
        bx += starW + 4;
        buttons.add(CompactOverlayButton.create(bx, cy, reportW, 18, Component.literal("Report"), b -> openReport())
            .setVariant(CompactOverlayButton.Variant.GHOST));
        bx += reportW + 4;
        if (deleteW > 0) {
            buttons.add(CompactOverlayButton.create(bx, cy, deleteW, 18, Component.literal(confirmDelete ? "Sure?" : "Delete"), b -> onDelete(e))
                .setVariant(CompactOverlayButton.Variant.DANGER));
        }
        cy += 26;

        // Everything below the buttons scrolls as one region, clipped to the pane.
        int top = cy;
        int bottom = y + h - 6;
        if (bottom - top < 20) return;
        DihUiScale.enableOverlayScissor(g, x + 1, top, x + w - 1, bottom);
        int content;
        try {
            int ry = top - stepScroll;
            for (String line : wrap(e.description(), iw, 6)) {
                text(g, line, ix, ry, SOFT_TEXT, iw);
                ry += LINE;
            }
            ry += 6;
            if (detail == null || MacroLibrary.detailLoading(e.id())) {
                text(g, "Downloading and scanning every step...", ix, ry, MUTED, iw);
                ry += LINE;
            } else if (!detail.error().isEmpty()) {
                ry = notice(g, ix, ry, iw, BLOCKED, List.of(detail.error()));
            } else {
                ry = renderScan(g, detail.scan(), ix, ry, iw) + 8;
                ry = renderSteps(g, detail.scan(), ix, ry, iw - 4, top, bottom, mx, my);
            }
            content = ry + stepScroll - top;
        } finally {
            g.disableScissor();
        }
        int view = bottom - top;
        int maxScroll = Math.max(0, content - view);
        if (stepScroll > maxScroll) stepScroll = maxScroll;
        if (content > view) {
            int thumbH = Math.max(14, view * view / content);
            int thumbY = top + (view - thumbH) * stepScroll / Math.max(1, maxScroll);
            UiRenderer.rect(g, UiBounds.of(x + w - 4, thumbY, 2, thumbH), 0x55FFFFFF);
        }
    }

    private void stat(GuiGraphicsExtractor g, int x, int y, int w, String value, String label, int color) {
        UiRenderer.rounded(g, UiBounds.of(x, y, w, 24), 3, 0x0FFFFFFF);
        text(g, value, x + 6, y + 4, color, w - 10);
        text(g, label, x + 6, y + 14, FAINT, w - 10);
    }

    private int renderScan(GuiGraphicsExtractor g, MacroSafetyScan scan, int x, int y, int w) {
        int color = verdictColor(scan.verdict());
        List<String> lines = new ArrayList<>(wrap(scan.verdict().blurb, w - 34, 2));
        int findings = 0;
        for (MacroSafetyScan.Finding f : scan.findings()) {
            if (findings++ >= 4) break;
            String where = f.step() >= 0 ? "#" + (f.step() + 1) + " " : "";
            lines.add("• " + where + f.title() + ": " + f.detail());
        }
        if (scan.findings().size() > 4) lines.add("• +" + (scan.findings().size() - 4) + " more, marked in the steps below");
        int h = 20 + lines.size() * LINE + 4;
        UiRenderer.rounded(g, UiBounds.of(x, y, w, h), 4, (color & 0x00FFFFFF) | 0x18000000);
        UiRenderer.rounded(g, UiBounds.of(x, y, 2, h), 1, color);
        shield(g, x + 8, y + 6, color);
        text(g, "Safety scan: " + scan.verdict().label, x + 20, y + 7, color, w - 30);
        String counts = scan.count(Level.REVIEW) + " review · " + scan.count(Level.BLOCK) + " blocked";
        text(g, counts, x + w - 8 - width(counts), y + 7, FAINT, 120);
        int ly = y + 20;
        for (String line : lines) {
            text(g, line, x + 10, ly, line.startsWith("•") ? SOFT_TEXT : MUTED, w - 18);
            ly += LINE;
        }
        return y + h;
    }

    /** Draws the step list from {@code y}; returns the y after it. Hit areas are clipped to {@code top..bottom}. */
    private int renderSteps(GuiGraphicsExtractor g, MacroSafetyScan scan, int x, int y, int w, int top, int bottom, int mx, int my) {
        text(g, "STEPS (" + scan.steps().size() + ")", x, y, FAINT, 80);
        String hint = "click a step to see every field";
        text(g, hint, x + w - width(hint), y, FAINT, w - 70);
        int ry = y + 13;
        for (StepRow r : stepRows(scan, w)) {
            if (ry + r.height >= top && ry <= bottom) {
                if (r.field == null) renderStepHeader(g, r.step, x, ry, w, mx, my, top, bottom);
                else text(g, r.field, x + 30, ry + 2, MUTED, w - 36);
            }
            ry += r.height;
        }
        return ry;
    }

    private void renderStepHeader(GuiGraphicsExtractor g, MacroSafetyScan.Step s, int x, int y, int w, int mx, int my, int top, int bottom) {
        int color = s.level() == Level.BLOCK ? BLOCKED : s.level() == Level.REVIEW ? REVIEW : 0x00000000;
        boolean hover = mx >= x && mx < x + w && my >= Math.max(y, top) && my < Math.min(y + STEP_H, bottom);
        boolean open = expandedSteps.contains(s.index());
        UiRenderer.rounded(g, UiBounds.of(x, y + 1, w - 4, STEP_H - 2), 2, hover ? 0x1CFFFFFF : open ? 0x14FFFFFF : 0x0AFFFFFF);
        if (color != 0) UiRenderer.rect(g, UiBounds.of(x, y + 1, 2, STEP_H - 2), color);
        String num = Integer.toString(s.index() + 1);
        text(g, num, x + 20 - width(num), y + 4, FAINT, 20);
        text(g, open ? "▾" : "▸", x + 23, y + 4, FAINT, 8);
        int nameMax = w - 44;
        String why = s.why();
        if (!why.isEmpty()) {
            int whyW = Math.min(width(why), (w - 44) / 2);
            text(g, why, x + w - 8 - whyW, y + 4, color == 0 ? FAINT : color, whyW);
            nameMax = w - 44 - whyW - 8;
        }
        text(g, s.name(), x + 32, y + 4, TEXT, nameMax);
        int index = s.index();
        hits.add(new Hit(x, Math.max(y, top), w, Math.max(0, Math.min(y + STEP_H, bottom) - Math.max(y, top)), () -> {
            if (!expandedSteps.remove(index)) expandedSteps.add(index);
        }));
    }

    private record StepRow(MacroSafetyScan.Step step, String field, int height) {}

    private List<StepRow> stepRows(MacroSafetyScan scan, int w) {
        List<StepRow> rows = new ArrayList<>();
        for (MacroSafetyScan.Step s : scan.steps()) {
            rows.add(new StepRow(s, null, STEP_H));
            if (!expandedSteps.contains(s.index())) continue;
            if (s.fields().isEmpty()) rows.add(new StepRow(s, "(no fields)", LINE));
            for (String f : s.fields()) for (String line : wrap(f, w - 36, 3)) rows.add(new StepRow(s, line, LINE));
            rows.add(new StepRow(s, "", 4));
        }
        return rows;
    }

    // ---- share dialog ----

    private void renderShare(GuiGraphicsExtractor g, int mx, int my) {
        int x = modalX();
        int y = modalY();
        int w = modalW();
        int h = modalH();
        UiRenderer.roundedFrame(g, UiBounds.of(x, y, w, h), 6, 0xFF131419, 0x40FFFFFF);
        UiRenderer.rounded(g, UiBounds.of(x + 1, y + 1, w - 2, 2), 1, SAFE);
        text(g, "Share a macro", x + 14, y + 10, TEXT, 200);
        String who = MacroLibrary.signedIn() ? "Posting as " : "Sign in with Discord to post";
        int whoW = width(who);
        if (MacroLibrary.signedIn()) {
            int nx = x + w - 14 - width(MacroLibrary.myName()) - (badge(MacroLibrary.myRole()).isEmpty() ? 0 : width(badge(MacroLibrary.myRole())) + 12);
            text(g, who, nx - whoW, y + 10, FAINT, whoW + 2);
            nameWithBadge(g, MacroLibrary.myName(), MacroLibrary.myRole(), nx, y + 10, 140);
        } else {
            text(g, who, x + w - 14 - whoW, y + 10, REVIEW, whoW + 2);
        }

        // left: your macros
        int lx = x + 14;
        int ly = y + 30;
        int lw = shareListW();
        int lh = h - 30 - 40;
        UiRenderer.roundedFrame(g, UiBounds.of(lx, ly, lw, lh), 4, SURFACE, HAIRLINE);
        text(g, "YOUR MACROS", lx + 8, ly + 6, FAINT, lw - 16);
        List<DihMacro> macros = DihMacroManager.get().getAll();
        int top = ly + 18;
        int bottom = ly + lh - 4;
        int rowH = 16;
        shareListScroll = Math.max(0, Math.min(shareListScroll, Math.max(0, macros.size() * rowH - (bottom - top))));
        DihUiScale.enableOverlayScissor(g, lx, top, lx + lw, bottom);
        try {
            int ry = top - shareListScroll;
            for (DihMacro m : macros) {
                if (ry + rowH >= top && ry <= bottom) {
                    boolean on = m.name.equals(shareMacroName);
                    boolean hover = within(mx, my, lx + 3, ry, lw - 6, rowH) && my >= top && my < bottom;
                    if (on || hover) UiRenderer.rounded(g, UiBounds.of(lx + 3, ry, lw - 6, rowH - 1), 3, on ? 0x2A34D399 : 0x14FFFFFF);
                    String n = m.actions == null ? "0" : Integer.toString(m.actions.size());
                    text(g, m.name, lx + 9, ry + 4, on ? TEXT : SOFT_TEXT, lw - 30 - width(n));
                    text(g, n, lx + lw - 9 - width(n), ry + 4, FAINT, 30);
                    hits.add(new Hit(lx + 3, Math.max(ry, top), lw - 6, Math.min(ry + rowH, bottom) - Math.max(ry, top), () -> pickShareMacro(m)));
                }
                ry += rowH;
            }
        } finally {
            g.disableScissor();
        }
        if (macros.isEmpty()) text(g, "You have no macros yet.", lx + 8, top + 4, MUTED, lw - 16);

        // right: form
        int fx = shareFormX();
        int fw = shareFormW();
        text(g, "Name", fx, y + 35, MUTED, fw);
        UiRenderer.roundedFrame(g, UiBounds.of(fx, y + 45, fw, 17), 4, 0xFF0B0C0F, shareName.isFocused() ? SAFE : 0x30FFFFFF);
        UiRenderer.roundedFrame(g, UiBounds.of(fx, y + 81, fw, 17), 4, 0xFF0B0C0F, shareDescription.isFocused() ? SAFE : 0x30FFFFFF);
        text(g, "Description", fx, y + 71, MUTED, fw);
        String descCount = shareDescription.getValue().length() + "/400";
        text(g, descCount, fx + fw - width(descCount), y + 71, FAINT, 60);
        text(g, "Categories (pick 1-3)", fx, y + 107, MUTED, fw);
        int cx = fx;
        int cy = y + 119;
        for (MacroLibrary.Tag t : MacroLibrary.Tag.values()) {
            if (t == MacroLibrary.Tag.ALL) continue;
            int cw = width(t.label) + 14;
            if (cx + cw > fx + fw) {
                cx = fx;
                cy += 18;
            }
            boolean on = shareTags.contains(t);
            if (on) pill(g, cx, cy, cw, 15, t.color, true);
            else UiRenderer.roundedFrame(g, UiBounds.of(cx, cy, cw, 15), 4, 0xFF1A1B21, 0x22FFFFFF);
            text(g, t.label, cx + 7, cy + 4, on ? brighten(t.color) : SOFT_TEXT, cw);
            MacroLibrary.Tag pick = t;
            hits.add(new Hit(cx, cy, cw, 15, () -> toggleShareTag(pick)));
            cx += cw + 4;
        }

        int sy = cy + 24;
        int boxBottom = y + h - 40;
        DihUiScale.enableOverlayScissor(g, fx, sy, fx + fw, boxBottom);
        if (prepared == null) {
            notice(g, fx, sy, fw, MUTED, List.of("Pick one of your macros on the left. Its steps are scanned here before anything is sent."));
        } else if (prepared.scan() != null) {
            int end = renderScan(g, prepared.scan(), fx, sy, fw);
            List<String> notes = new ArrayList<>();
            if (!prepared.error().isEmpty()) notes.add(prepared.error());
            notes.add("Shared without: key bind, Java sources, payload scripts, file paths, account ids.");
            if (end + 8 + notes.size() * LINE + 10 < boxBottom) notice(g, fx, end + 6, fw, prepared.payload() == null ? BLOCKED : MUTED, notes);
        } else {
            notice(g, fx, sy, fw, BLOCKED, List.of(prepared.error()));
        }
        g.disableScissor();

        String err = shareMessage;
        if (!err.isEmpty()) text(g, err, x + 14, y + h - 26, err.startsWith("Shared") ? SAFE : BLOCKED, w - 220);

        CompactOverlayButton cancel = CompactOverlayButton.create(x + w - 14 - 160, y + h - 30, 70, 18, Component.literal("Cancel"), b -> closeModal())
            .setVariant(CompactOverlayButton.Variant.SECONDARY);
        buttons.add(cancel);
        boolean ready = MacroLibrary.signedIn() && prepared != null && prepared.payload() != null
            && prepared.scan() != null && prepared.scan().verdict() != Verdict.BLOCKED
            && shareName.getValue().trim().length() >= 3 && shareDescription.getValue().trim().length() >= 10 && !shareTags.isEmpty() && !publishing;
        CompactOverlayButton publish = CompactOverlayButton.create(x + w - 14 - 86, y + h - 30, 86, 18,
                Component.literal(publishing ? "Publishing..." : "Publish"), b -> publish())
            .setVariant(CompactOverlayButton.Variant.SUCCESS);
        publish.active = ready;
        buttons.add(publish);
    }

    private void renderReport(GuiGraphicsExtractor g, int mx, int my) {
        Entry e = selected();
        int w = Math.min(300, screenWidth() - 30);
        int h = 150;
        int x = (screenWidth() - w) / 2;
        int y = (screenHeight() - h) / 2;
        UiRenderer.roundedFrame(g, UiBounds.of(x, y, w, h), 6, 0xFF131419, 0x40FFFFFF);
        UiRenderer.rounded(g, UiBounds.of(x + 1, y + 1, w - 2, 2), 1, BLOCKED);
        text(g, "Report " + (e == null ? "" : e.name()), x + 12, y + 10, TEXT, w - 24);
        text(g, "Hidden for everyone after 5 reports. Moderators review them.", x + 12, y + 24, FAINT, w - 24);
        String[] reasons = {"Harmful or malicious", "Doesn't work", "Spam or stolen", "Wrong category"};
        int by = y + 42;
        for (String reason : reasons) {
            buttons.add(CompactOverlayButton.create(x + 12, by, w - 24, 18, Component.literal(reason), b -> sendReport(reason))
                .setVariant(CompactOverlayButton.Variant.SECONDARY));
            by += 22;
        }
        buttons.add(CompactOverlayButton.create(x + w - 82, y + h - 0 - 22 + 0, 70, 16, Component.literal("Cancel"), b -> closeModal())
            .setVariant(CompactOverlayButton.Variant.GHOST));
    }

    // ---- actions ----

    private void switchTab(Tab next) {
        if (next != Tab.EXPLORE && !MacroLibrary.signedIn()) {
            toast("Sign in with Discord to see " + (next == Tab.STARRED ? "your stars" : "your uploads") + ".", REVIEW);
            return;
        }
        tab = next;
        page = 1;
        select(null);
        reload();
    }

    private void setSort(MacroLibrary.Sort next) {
        if (sort == next) return;
        sort = next;
        page = 1;
        reload();
    }

    private void setCategory(MacroLibrary.Tag next) {
        category = next;
        page = 1;
        reload();
    }

    private void goPage(int next) {
        int clamped = Math.max(1, Math.min(MacroLibrary.pages(), next));
        if (clamped == page) return;
        page = clamped;
        reload();
    }

    private void select(Entry e) {
        selectedId = e == null ? "" : e.id();
        stepScroll = 0;
        expandedSteps.clear();
        confirmInstall = false;
        confirmDelete = false;
        if (e != null) MacroLibrary.loadDetail(e);
    }

    private void onInstall() {
        Entry e = selected();
        MacroLibrary.Detail d = e == null ? null : MacroLibrary.detail(e.id());
        if (d == null || d.scan() == null || d.scan().verdict() == Verdict.BLOCKED) return;
        if (!confirmInstall) {
            confirmInstall = true;
            return;
        }
        confirmInstall = false;
        String name = MacroLibrary.install(d);
        if (name == null) toast("Could not install this macro.", BLOCKED);
        else toast("Installed \"" + name + "\" to your macros (folder Library). Bind a key to run it.", SAFE);
    }

    private void onStar(Entry e) {
        if (!MacroLibrary.signedIn()) {
            toast("Sign in with Discord to star macros.", REVIEW);
            return;
        }
        MacroLibrary.toggleStar(e, msg -> MacroLibrary.onClient(() -> toast(msg, BLOCKED)));
    }

    private void onDelete(Entry e) {
        if (!confirmDelete) {
            confirmDelete = true;
            return;
        }
        confirmDelete = false;
        MacroLibrary.delete(e, msg -> MacroLibrary.onClient(() -> {
            if (msg.isEmpty()) {
                toast("Deleted \"" + e.name() + "\".", SAFE);
                select(null);
            } else {
                toast(msg, BLOCKED);
            }
        }));
    }

    private void openReport() {
        if (!MacroLibrary.signedIn()) {
            toast("Sign in with Discord to report macros.", REVIEW);
            return;
        }
        modal = Modal.REPORT;
        searchField.setFocused(false);
        setFocused(null);
    }

    private void sendReport(String reason) {
        Entry e = selected();
        closeModal();
        if (e == null) return;
        MacroLibrary.report(e, reason, msg -> MacroLibrary.onClient(() ->
            toast(msg.isEmpty() ? "Reported. Thanks for keeping the library clean." : msg, msg.isEmpty() ? SAFE : BLOCKED)));
    }

    private void openShare() {
        modal = Modal.SHARE;
        shareMessage = "";
        publishing = false;
        searchField.setFocused(false);
        setFocused(null);
        if (prepared == null) {
            List<DihMacro> all = DihMacroManager.get().getAll();
            if (!all.isEmpty()) pickShareMacro(all.get(0));
        }
    }

    private void pickShareMacro(DihMacro m) {
        shareMacroName = m.name;
        prepared = MacroLibrary.prepare(m);
        shareName.setValue(m.name.length() > 40 ? m.name.substring(0, 40) : m.name);
        if (m.description != null && !m.description.isBlank()) shareDescription.setValue(m.description);
        shareMessage = "";
    }

    private void toggleShareTag(MacroLibrary.Tag t) {
        if (!shareTags.remove(t)) {
            if (shareTags.size() >= 3) return;
            shareTags.add(t);
        }
    }

    private void publish() {
        if (prepared == null || prepared.payload() == null || publishing) return;
        publishing = true;
        shareMessage = "";
        List<MacroLibrary.Tag> tags = new ArrayList<>(shareTags);
        MacroLibrary.upload(prepared, shareName.getValue().trim(), shareDescription.getValue().trim(), tags, msg -> MacroLibrary.onClient(() -> {
            publishing = false;
            if (msg.isEmpty()) {
                toast("Shared \"" + shareName.getValue().trim() + "\" to the library.", SAFE);
                closeModal();
                tab = Tab.MINE;
                sort = MacroLibrary.Sort.NEWEST;
                page = 1;
                reload();
            } else {
                shareMessage = msg;
            }
        }));
    }

    private void closeModal() {
        modal = Modal.NONE;
        shareName.setFocused(false);
        shareDescription.setFocused(false);
        setFocused(null);
    }

    // ---- input ----

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        MouseButtonEvent v = virtualEvent(event);
        if (v.button() == 0) {
            for (CompactOverlayButton b : new ArrayList<>(buttons)) {
                if (CompactOverlayButton.fireIfHit(b, v.x(), v.y(), v.button())) return true;
            }
        }
        if (modal == Modal.SHARE) {
            if (shareName.isMouseOver(v.x(), v.y()) || shareDescription.isMouseOver(v.x(), v.y())) return super.mouseClicked(v, doubleClick);
        }
        if (v.button() == 0) {
            for (Hit hit : new ArrayList<>(hits)) {
                if (hit.contains(v.x(), v.y())) {
                    hit.action.run();
                    return true;
                }
            }
        }
        if (modal != Modal.NONE) {
            boolean inside = modal == Modal.SHARE
                ? within(v.x(), v.y(), modalX(), modalY(), modalW(), modalH())
                : within(v.x(), v.y(), (screenWidth() - 300) / 2, (screenHeight() - 150) / 2, 300, 150);
            if (!inside) closeModal();
            return true;
        }
        if (paneOpen() && !dockedPane() && !within(v.x(), v.y(), winX() + 30, bodyTop(), winW() - 60, bodyBottom() - bodyTop())
            && v.y() > bodyTop()) {
            select(null);
            return true;
        }
        return super.mouseClicked(v, doubleClick);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        return super.mouseReleased(virtualEvent(event));
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        return super.mouseDragged(virtualEvent(event), DihUiScale.toVirtual(dx), DihUiScale.toVirtual(dy));
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        double x = DihUiScale.toVirtual(mouseX);
        double y = DihUiScale.toVirtual(mouseY);
        int dir = (int) Math.signum(scrollY);
        if (modal == Modal.SHARE) {
            shareListScroll -= dir * 16 * 2;
            return true;
        }
        if (modal != Modal.NONE) return true;
        boolean overPane = paneOpen() && (dockedPane() ? x >= paneX() : true) && y >= bodyTop();
        if (overPane) {
            stepScroll = Math.max(0, stepScroll - dir * STEP_H * 2);
            return true;
        }
        cardScroll -= dir * (CARD_H + GAP) / 2;
        clampCardScroll(MacroLibrary.entries().size());
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent input) {
        int key = input.key();
        if (key == InputConstants.KEY_ESCAPE) {
            if (modal != Modal.NONE) closeModal();
            else if (paneOpen()) select(null);
            else onClose();
            return true;
        }
        if (modal != Modal.NONE) return super.keyPressed(input);
        boolean typing = searchField.isFocused();
        if (!typing && key == InputConstants.KEY_SLASH) {
            setFocused(searchField);
            searchField.setFocused(true);
            return true;
        }
        if (!typing && (key == InputConstants.KEY_DOWN || key == InputConstants.KEY_UP || key == InputConstants.KEY_RIGHT || key == InputConstants.KEY_LEFT)) {
            moveSelection(key);
            return true;
        }
        if (typing && (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_DOWN)) {
            searchField.setFocused(false);
            setFocused(null);
            if (selected() == null && !MacroLibrary.entries().isEmpty()) select(MacroLibrary.entries().get(0));
            return true;
        }
        if (!typing && key == InputConstants.KEY_RETURN && selected() == null && !MacroLibrary.entries().isEmpty()) {
            select(MacroLibrary.entries().get(0));
            return true;
        }
        return super.keyPressed(input);
    }

    private void moveSelection(int key) {
        List<Entry> list = MacroLibrary.entries();
        if (list.isEmpty()) return;
        int index = -1;
        for (int i = 0; i < list.size(); i++) if (list.get(i).id().equals(selectedId)) index = i;
        int step = key == InputConstants.KEY_DOWN ? columns() : key == InputConstants.KEY_UP ? -columns() : key == InputConstants.KEY_RIGHT ? 1 : -1;
        int next = index < 0 ? 0 : Math.max(0, Math.min(list.size() - 1, index + step));
        select(list.get(next));
        int rowTop = (next / columns()) * (CARD_H + GAP);
        int view = bodyBottom() - bodyTop();
        if (rowTop < cardScroll) cardScroll = rowTop;
        else if (rowTop + CARD_H > cardScroll + view) cardScroll = rowTop + CARD_H - view;
    }

    /** Dev screenshots only: selects the n-th listing and expands its first steps. */
    public void selectForScreenshot(int index, boolean expand) {
        List<Entry> list = MacroLibrary.entries();
        if (index >= list.size()) return;
        select(list.get(index));
        if (expand) {
            expandedSteps.add(0);
            expandedSteps.add(3);
        }
    }

    /** Dev screenshots only: opens Share with the first macro and two categories picked. */
    public void openShareForScreenshot() {
        openShare();
        if (DihMacroManager.get().getAll().isEmpty()) {
            DihMacro m = new DihMacro("Sugarcane Bone Meal Loop");
            m.description = "Harvests mature sugarcane every 90 seconds, crafts paper and dumps overflow into barrels.";
            for (String type : List.of("BREAK", "DELAY", "CRAFT", "SEND_CHAT", "INVENTORY")) {
                net.minecraft.nbt.CompoundTag t = new net.minecraft.nbt.CompoundTag();
                t.putString("type", type);
                var a = DihMacro.createActionFromTag(t);
                if (a != null) m.actions.add(a);
            }
            pickShareMacro(m);
        }
        shareTags.add(MacroLibrary.Tag.FARMING);
        shareTags.add(MacroLibrary.Tag.AUTOMATION);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(parent);
    }

    // ---- helpers ----

    private Entry selected() {
        if (selectedId.isEmpty()) return null;
        for (Entry e : MacroLibrary.entries()) if (e.id().equals(selectedId)) return e;
        MacroLibrary.Detail d = MacroLibrary.detail(selectedId);
        return d == null ? null : d.entry();
    }

    private void clampCardScroll(int count) {
        int rows = (count + columns() - 1) / columns();
        int content = rows * (CARD_H + GAP) - GAP;
        cardScroll = Math.max(0, Math.min(cardScroll, Math.max(0, content - (bodyBottom() - bodyTop()))));
    }

    private String emptyText() {
        if (!search.isEmpty()) return "No macros match \"" + search + "\".";
        return switch (tab) {
            case STARRED -> "You haven't starred anything yet. Star a macro to keep it here.";
            case MINE -> "You haven't shared any macros yet.";
            case EXPLORE -> category == MacroLibrary.Tag.ALL ? "The library is empty." : "No " + category.label + " macros yet.";
        };
    }

    /** Verdict from the listing's step types, before the macro is downloaded; the inspector shows the full scan. */
    private static Verdict previewVerdict(Entry e) {
        MacroLibrary.Detail d = MacroLibrary.detail(e.id());
        if (d != null && d.scan() != null) return d.scan().verdict();
        return MacroSafetyScan.previewVerdict(e.stepTypes());
    }

    private static int verdictColor(Verdict v) {
        return switch (v) {
            case SAFE -> SAFE;
            case REVIEW -> REVIEW;
            case BLOCKED -> BLOCKED;
        };
    }

    private static int tagColor(Entry e) {
        for (String t : e.tags()) {
            MacroLibrary.Tag tag = MacroLibrary.Tag.of(t);
            if (tag != null && tag != MacroLibrary.Tag.ALL) return tag.color;
        }
        return ACCENT;
    }

    private void chips(GuiGraphicsExtractor g, List<String> tags, int x, int y, int maxW) {
        int cx = x;
        for (String id : tags) {
            MacroLibrary.Tag t = MacroLibrary.Tag.of(id);
            if (t == null || t == MacroLibrary.Tag.ALL) continue;
            int w = width(t.label) + 10;
            if (cx + w > x + maxW) break;
            pill(g, cx, y, w, 11, t.color, false);
            text(g, t.label, cx + 5, y + 2, brighten(t.color), w);
            cx += w + 4;
        }
    }

    /** A tag-style pill: soft tinted fill and a thin tinted edge, so its text stays readable. */
    private static void pill(GuiGraphicsExtractor g, int x, int y, int w, int h, int color, boolean strong) {
        UiRenderer.rounded(g, UiBounds.of(x, y, w, h), 3, (color & 0x00FFFFFF) | (strong ? 0x40000000 : 0x1C000000));
        int edge = (color & 0x00FFFFFF) | (strong ? 0xC0000000 : 0x55000000);
        UiRenderer.rect(g, UiBounds.of(x + 2, y, w - 4, 1), edge);
        UiRenderer.rect(g, UiBounds.of(x + 2, y + h - 1, w - 4, 1), edge);
        UiRenderer.rect(g, UiBounds.of(x, y + 2, 1, h - 4), edge);
        UiRenderer.rect(g, UiBounds.of(x + w - 1, y + 2, 1, h - 4), edge);
    }

    private static int brighten(int color) {
        int r = (color >> 16) & 0xFF, gr = (color >> 8) & 0xFF, b = color & 0xFF;
        r = r + (255 - r) * 2 / 5;
        gr = gr + (255 - gr) * 2 / 5;
        b = b + (255 - b) * 2 / 5;
        return 0xFF000000 | (r << 16) | (gr << 8) | b;
    }

    /** A small shield glyph built from rects, so it does not depend on the font having one. */
    private static void shield(GuiGraphicsExtractor g, int x, int y, int color) {
        UiRenderer.rect(g, UiBounds.of(x, y, 8, 5), color);
        UiRenderer.rect(g, UiBounds.of(x + 1, y + 5, 6, 2), color);
        UiRenderer.rect(g, UiBounds.of(x + 2, y + 7, 4, 1), color);
        UiRenderer.rect(g, UiBounds.of(x + 3, y + 8, 2, 1), color);
        UiRenderer.rect(g, UiBounds.of(x + 3, y + 2, 2, 4), 0xFF0F1013);
    }

    private int notice(GuiGraphicsExtractor g, int x, int y, int w, int color, List<String> messages) {
        List<String> lines = new ArrayList<>();
        for (String m : messages) lines.addAll(wrap(m, w - 16, 3));
        int h = lines.size() * LINE + 10;
        UiRenderer.rounded(g, UiBounds.of(x, y, w, h), 3, (color & 0x00FFFFFF) | 0x16000000);
        UiRenderer.rect(g, UiBounds.of(x, y, 2, h), color);
        int ly = y + 5;
        for (String l : lines) {
            text(g, l, x + 9, ly, color == MUTED ? SOFT_TEXT : color, w - 14);
            ly += LINE;
        }
        return y + h;
    }

    /** Draws a name in its rank gradient and, for ranks, a badge after it. Returns the x after both. */
    private int nameWithBadge(GuiGraphicsExtractor g, String name, String role, int x, int y, int maxW) {
        String shown = UiText.trimToWidthEllipsis(this.font, name == null ? "" : name, Math.max(10, maxW - 60), bodyFont(), TEXT);
        int cx = x;
        if (MmRoleColors.isGradient(role)) {
            for (int i = 0; i < shown.length(); i++) {
                String ch = String.valueOf(shown.charAt(i));
                UiText.draw(g, this.font, ch, bodyFont(), MmRoleColors.gradientNameColor(role, i, shown.length()), cx, y, false);
                cx += width(ch);
            }
        } else {
            UiText.draw(g, this.font, shown, bodyFont(), MmRoleColors.roleColor(role), cx, y, false);
            cx += width(shown);
        }
        String badge = badge(role);
        if (badge.isEmpty()) return cx;
        int bw = width(badge) + 8;
        int color = MmRoleColors.roleColor(role);
        cx += 4;
        pill(g, cx, y - 2, bw, 11, color, false);
        text(g, badge, cx + 4, y, brighten(color), bw);
        return cx + bw;
    }

    private static String badge(String role) {
        return switch (role == null ? "" : role) {
            case "god" -> "GOD";
            case "admin" -> "ADMIN";
            case "gold" -> "GOLD";
            case "aqua" -> "AQUA";
            case "notbroke" -> "NOT BROKE";
            case "blue" -> "BLUE";
            default -> "";
        };
    }

    private static String compact(int n) {
        if (n < 1000) return Integer.toString(n);
        if (n < 1_000_000) return trimZero(n / 1000.0) + "k";
        return trimZero(n / 1_000_000.0) + "M";
    }

    private static String trimZero(double v) {
        String s = String.format(Locale.ROOT, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }

    private static String size(int bytes) {
        return bytes < 1024 ? bytes + " B" : String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
    }

    private static String ago(long ms) {
        if (ms <= 0) return "";
        long d = System.currentTimeMillis() - ms;
        if (d < 60_000L) return "just now";
        long m = d / 60_000L;
        if (m < 60) return m + "m ago";
        long h = m / 60;
        if (h < 24) return h + "h ago";
        long days = h / 24;
        if (days < 30) return days + "d ago";
        if (days < 365) return (days / 30) + "mo ago";
        return (days / 365) + "y ago";
    }

    private List<String> wrap(String text, int width, int maxLines) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : (text == null ? "" : text).split("\\s+")) {
            if (word.isEmpty()) continue;
            String next = line.isEmpty() ? word : line + " " + word;
            if (!line.isEmpty() && width(next) > width) {
                lines.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(next);
            }
        }
        if (!line.isEmpty()) lines.add(line.toString());
        if (lines.size() > maxLines) {
            List<String> cut = new ArrayList<>(lines.subList(0, maxLines));
            cut.set(maxLines - 1, cut.get(maxLines - 1) + "...");
            return cut;
        }
        return lines;
    }

    private static boolean within(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private static Identifier bodyFont() {
        return THEME.fontFor(UiTone.BODY);
    }

    private int width(String value) {
        return UiText.width(this.font, value == null ? "" : value, bodyFont(), TEXT);
    }

    private void text(GuiGraphicsExtractor g, String value, int x, int y, int color, int maxWidth) {
        UiText.drawEllipsized(g, this.font, value == null ? "" : value, bodyFont(), color, x, y, Math.max(1, maxWidth), false);
    }

    private record Hit(int x, int y, int w, int h, Runnable action) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }
}
