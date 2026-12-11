package dihclient.macrolib;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dihclient.DihClientAddon;
import dihclient.util.DihBackgroundTasks;
import dihclient.util.DihClipboardHelper;
import dihclient.util.DihDiscordLogin;
import dihclient.util.DihMacro;
import dihclient.util.DihMacroManager;
import dihclient.util.mm.MmPrefs;
import dihclient.util.mm.crypto.MmCrypto;
import dihclient.util.mm.crypto.MmIdentity;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Client for the Public Macro Library (the site Worker's {@code /api/macros}, see website/worker/macros.js).
 *
 * <p>Browsing is anonymous. Uploading, starring, reporting and deleting are signed with the player's DIH identity: the
 * Discord identity token plus a signature by the client key the token was issued to, so names and rank badges in the
 * library are real and cannot be typed in.
 *
 * <p>Every macro is scanned with {@link MacroSafetyScan} before upload and after download, and is imported the same way a
 * pasted macro is: only built-in steps, stripped of Java sources, scripts, file paths, account ids and key binds.
 */
public final class MacroLibrary {
    /** Override with {@code -Ddih.macroApi=<base url>} (dev runs, or a staging Worker). */
    public static final String API_BASE = System.getProperty("dih.macroApi", "https://dihclient.com/api/macros");
    public static final int MAX_PAYLOAD_BYTES = 64 * 1024;
    private static final int CLIPBOARD_VERSION = 1;
    private static final String MACRO_TYPE = "dih_macro";

    public enum Sort {
        STARS("stars", "Top rated"), DOWNLOADS("downloads", "Most downloaded"), TRENDING("trending", "Trending"), NEWEST("newest", "Newest");

        public final String id;
        public final String label;

        Sort(String id, String label) {
            this.id = id;
            this.label = label;
        }
    }

    public enum Tab { EXPLORE, STARRED, MINE }

    public enum Tag {
        ALL("", "All", 0xFFB8C0CC), FARMING("farming", "Farming", 0xFF4ADE80), AUTOMATION("automation", "Automation", 0xFF60A5FA),
        DUPING("duping", "Duping", 0xFFC084FC), BASEHUNTING("basehunting", "Base Hunting", 0xFFFBBF24),
        PVP("pvp", "PvP", 0xFFF87171), PVE("pve", "PvE", 0xFF2DD4BF), BUILDING("building", "Building", 0xFFFB923C),
        TRADING("trading", "Trading", 0xFFA3E635), UTILITY("utility", "Utility", 0xFF94A3B8);

        public final String id;
        public final String label;
        public final int color;

        Tag(String id, String label, int color) {
            this.id = id;
            this.label = label;
            this.color = color;
        }

        public static Tag of(String id) {
            for (Tag t : values()) if (t.id.equalsIgnoreCase(id)) return t;
            return null;
        }
    }

    public enum State { IDLE, LOADING, READY, FAILED }

    public record Author(String id, String name, String role) {}

    public record Entry(String id, String name, String description, List<String> tags, Author author, int steps,
                        List<String> stepTypes, int size, String sha256, String minecraft, int stars, int downloads,
                        long created) {
        public Entry withStars(int value) {
            return new Entry(id, name, description, tags, author, steps, stepTypes, size, sha256, minecraft, value, downloads, created);
        }
    }

    /** A downloaded macro, decoded and scanned; never executed here. */
    public record Detail(Entry entry, CompoundTag macroTag, MacroSafetyScan scan, String error) {}

    // ---- state (read on the render thread, written by background tasks; swaps are whole objects) ----

    private static volatile State state = State.IDLE;
    private static volatile List<Entry> entries = List.of();
    private static volatile int total;
    private static volatile int pages = 1;
    private static volatile int generation;
    private static volatile String lastError = "";
    private static volatile Map<String, Integer> tagCounts = Map.of();
    private static volatile int libraryTotal;
    private static final Set<String> STARRED = ConcurrentHashMap.newKeySet();
    private static volatile boolean starredLoaded;
    private static final Map<String, Detail> DETAILS = new ConcurrentHashMap<>();
    private static final Set<String> LOADING_DETAILS = ConcurrentHashMap.newKeySet();
    private static final Set<String> INSTALLED = ConcurrentHashMap.newKeySet();
    private static volatile long requestSeq;
    private static volatile boolean demo;

    private MacroLibrary() {}

    public static State state() { return state; }
    public static List<Entry> entries() { return entries; }
    public static int total() { return total; }
    public static int pages() { return pages; }
    public static int generation() { return generation; }
    public static String lastError() { return lastError; }
    public static Map<String, Integer> tagCounts() { return tagCounts; }
    public static int libraryTotal() { return libraryTotal; }
    public static boolean isStarred(String id) { return STARRED.contains(id); }
    public static int starredCount() { return STARRED.size(); }
    public static boolean installedThisSession(String id) { return INSTALLED.contains(id); }
    public static Detail detail(String id) { return DETAILS.get(id); }
    public static boolean detailLoading(String id) { return LOADING_DETAILS.contains(id); }

    // ---- identity ----

    public static boolean signedIn() {
        String token = MmPrefs.get().discordIdToken();
        return token != null && !token.isEmpty() && !myId().isEmpty();
    }

    public static String myName() {
        String name = DihDiscordLogin.displayName();
        return name == null || name.isBlank() ? "Signed out" : name;
    }

    public static String myRole() { return DihDiscordLogin.role(); }

    public static String myId() {
        JsonObject claims = tokenClaims(MmPrefs.get().discordIdToken());
        return claims != null && claims.has("did") ? claims.get("did").getAsString() : "";
    }

    private static JsonObject tokenClaims(String token) {
        try {
            if (token == null) return null;
            String[] parts = token.split("\\.");
            if (parts.length != 3) return null;
            return JsonParser.parseString(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    // ---- browsing ----

    /** Loads one page of the list for the given filters. Older requests that finish late are ignored. */
    public static void query(Tab tab, String search, Tag tag, Sort sort, int page) {
        if (demo) return;
        long seq = ++requestSeq;
        state = State.LOADING;
        generation++;
        DihBackgroundTasks.runTracked("DIH-MacroLibrary-List", () -> {
            if (!starredLoaded && signedIn()) loadStarred();
            StringBuilder url = new StringBuilder(API_BASE).append("?sort=").append(sort.id).append("&page=").append(page);
            if (search != null && !search.isBlank()) url.append("&q=").append(enc(search));
            if (tag != null && tag != Tag.ALL) url.append("&tag=").append(tag.id);
            if (tab == Tab.STARRED) url.append("&ids=").append(enc(String.join(",", STARRED)));
            if (tab == Tab.MINE) url.append("&author=").append(enc(myId()));
            Response response = request("GET", url.toString(), null, false);
            if (seq != requestSeq) return;
            if (!response.ok() || response.json() == null) {
                lastError = describe(response);
                state = State.FAILED;
                generation++;
                return;
            }
            List<Entry> parsed = new ArrayList<>();
            JsonArray items = response.json().getAsJsonArray("items");
            if (items != null) for (JsonElement item : items) {
                Entry entry = parseEntry(item.getAsJsonObject());
                if (entry != null) parsed.add(entry);
            }
            entries = List.copyOf(parsed);
            total = intOr(response.json(), "total", parsed.size());
            pages = Math.max(1, intOr(response.json(), "pages", 1));
            lastError = "";
            state = State.READY;
            generation++;
        });
        refreshTagCounts();
    }

    private static void refreshTagCounts() {
        DihBackgroundTasks.runTracked("DIH-MacroLibrary-Tags", () -> {
            Response response = request("GET", API_BASE + "/tags", null, false);
            if (!response.ok() || response.json() == null || !response.json().has("tags")) return;
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : response.json().getAsJsonObject("tags").entrySet()) {
                counts.put(e.getKey(), e.getValue().getAsInt());
            }
            tagCounts = Map.copyOf(counts);
            libraryTotal = intOr(response.json(), "total", 0);
            generation++;
        });
    }

    private static void loadStarred() {
        Response response = request("GET", API_BASE + "/starred", null, true);
        if (!response.ok() || response.json() == null) return;
        STARRED.clear();
        JsonArray ids = response.json().getAsJsonArray("ids");
        if (ids != null) for (JsonElement id : ids) STARRED.add(id.getAsString());
        starredLoaded = true;
    }

    /** Downloads and scans a macro for the inspector. Cached for the session. */
    public static void loadDetail(Entry entry) {
        if (demo || entry == null || DETAILS.containsKey(entry.id()) || !LOADING_DETAILS.add(entry.id())) return;
        generation++;
        DihBackgroundTasks.runTracked("DIH-MacroLibrary-Detail", () -> {
            try {
                Response response = request("GET", API_BASE + "/" + entry.id(), null, false);
                if (!response.ok() || response.json() == null) {
                    DETAILS.put(entry.id(), new Detail(entry, null, null, describe(response)));
                    return;
                }
                String payload = response.json().has("payload") ? response.json().get("payload").getAsString() : "";
                byte[] bytes = Base64.getDecoder().decode(payload);
                if (bytes.length > MAX_PAYLOAD_BYTES) {
                    DETAILS.put(entry.id(), new Detail(entry, null, null, "Macro is larger than the library allows."));
                    return;
                }
                String sha = HexFormat.of().formatHex(MmCrypto.sha256(bytes));
                if (!sha.equalsIgnoreCase(entry.sha256())) {
                    DETAILS.put(entry.id(), new Detail(entry, null, null, "Checksum mismatch: the download does not match the listing."));
                    return;
                }
                CompoundTag root = NbtIo.readCompressed(new ByteArrayInputStream(bytes), DihClipboardHelper.safeNbtAccounter());
                CompoundTag macro = root.getCompound("macro").orElse(null);
                DETAILS.put(entry.id(), new Detail(entry, macro, MacroSafetyScan.scan(macro), ""));
            } catch (Exception e) {
                DETAILS.put(entry.id(), new Detail(entry, null, null, "Could not read this macro."));
            } finally {
                LOADING_DETAILS.remove(entry.id());
                generation++;
            }
        });
    }

    /**
     * Adds a scanned macro to the player's macros, the same way a pasted macro is imported. Refuses a blocked scan.
     * Returns the new macro's name, or null.
     */
    public static String install(Detail detail) {
        if (detail == null || detail.macroTag() == null || detail.scan() == null) return null;
        if (detail.scan().verdict() == MacroSafetyScan.Verdict.BLOCKED) return null;
        CompoundTag copy = detail.macroTag().copy();
        DihMacro.stripToBuiltInActions(copy);
        DihMacro macro = new DihMacro().fromTag(copy).sanitizeForSharing();
        macro.keyCode = -1;
        macro.folder = "Library";
        DihMacro added = DihMacroManager.get().addImportedCopy(macro, detail.entry().name());
        if (added == null) return null;
        INSTALLED.add(detail.entry().id());
        generation++;
        String id = detail.entry().id();
        DihBackgroundTasks.runTracked("DIH-MacroLibrary-Count", () -> request("POST", API_BASE + "/" + id + "/download", "", false));
        return added.name;
    }

    // ---- signed actions ----

    public static void toggleStar(Entry entry, Consumer<String> onError) {
        if (entry == null) return;
        boolean on = !STARRED.contains(entry.id());
        if (on) STARRED.add(entry.id()); else STARRED.remove(entry.id());
        replaceEntry(entry.withStars(Math.max(0, entry.stars() + (on ? 1 : -1))));
        DihBackgroundTasks.runTracked("DIH-MacroLibrary-Star", () -> {
            Response response = request("POST", API_BASE + "/" + entry.id() + "/star", "{\"on\":" + on + "}", true);
            if (response.ok() && response.json() != null) {
                replaceEntry(entry.withStars(intOr(response.json(), "stars", entry.stars())));
                return;
            }
            if (on) STARRED.remove(entry.id()); else STARRED.add(entry.id());
            replaceEntry(entry);
            onError.accept(describe(response));
        });
    }

    public static void report(Entry entry, String reason, Consumer<String> done) {
        JsonObject body = new JsonObject();
        body.addProperty("reason", reason == null ? "" : reason);
        DihBackgroundTasks.runTracked("DIH-MacroLibrary-Report", () -> {
            Response response = request("POST", API_BASE + "/" + entry.id() + "/report", body.toString(), true);
            done.accept(response.ok() ? "" : describe(response));
        });
    }

    public static void delete(Entry entry, Consumer<String> done) {
        DihBackgroundTasks.runTracked("DIH-MacroLibrary-Delete", () -> {
            Response response = request("DELETE", API_BASE + "/" + entry.id(), "", true);
            if (response.ok()) {
                List<Entry> next = new ArrayList<>(entries);
                next.removeIf(e -> e.id().equals(entry.id()));
                entries = List.copyOf(next);
                DETAILS.remove(entry.id());
                generation++;
            }
            done.accept(response.ok() ? "" : describe(response));
        });
    }

    /** What would be uploaded for {@code macro}: the shareable payload and its scan. */
    public record Prepared(byte[] payload, MacroSafetyScan scan, String error) {}

    public static Prepared prepare(DihMacro macro) {
        if (macro == null) return new Prepared(null, null, "Pick a macro.");
        try {
            CompoundTag macroTag = macro.toShareableTag();
            int dropped = DihMacro.stripToBuiltInActions(macroTag);
            macroTag.remove("keyCode");
            macroTag.putInt("keyCode", -1);
            CompoundTag root = new CompoundTag();
            root.putInt("version", CLIPBOARD_VERSION);
            root.putString("type", MACRO_TYPE);
            root.put("macro", macroTag);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            NbtIo.writeCompressed(root, out);
            byte[] bytes = out.toByteArray();
            MacroSafetyScan scan = MacroSafetyScan.scan(macroTag);
            if (bytes.length > MAX_PAYLOAD_BYTES) return new Prepared(null, scan, "Too large to share (" + bytes.length / 1024 + " KB, max 64 KB).");
            if (macroTag.getList("actions").map(l -> l.isEmpty()).orElse(true)) {
                return new Prepared(null, scan, dropped > 0 ? "Only addon steps: nothing shareable is left." : "This macro has no steps.");
            }
            return new Prepared(bytes, scan, dropped > 0 ? dropped + " addon step(s) will be left out." : "");
        } catch (Exception e) {
            return new Prepared(null, null, "Could not package this macro.");
        }
    }

    public static void upload(Prepared prepared, String name, String description, List<Tag> tags, Consumer<String> done) {
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        body.addProperty("description", description);
        JsonArray tagArray = new JsonArray();
        for (Tag t : tags) tagArray.add(t.id);
        body.add("tags", tagArray);
        body.addProperty("minecraft", SharedConstants.getCurrentVersion().name());
        body.addProperty("payload", Base64.getEncoder().encodeToString(prepared.payload()));
        DihBackgroundTasks.runTracked("DIH-MacroLibrary-Upload", () -> {
            Response response = request("POST", API_BASE, body.toString(), true);
            done.accept(response.ok() ? "" : describe(response));
        });
    }

    // ---- http ----

    private record Response(int status, JsonObject json) {
        boolean ok() { return status >= 200 && status < 300; }
    }

    private static Response request(String method, String url, String body, boolean signed) {
        try {
            HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(15000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "DIH-Client/" + DihDiscordLogin.modVersionString());
            byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            if (signed) {
                String token = MmPrefs.get().discordIdToken();
                if (token == null || token.isEmpty()) return new Response(401, error("sign_in_required"));
                MmIdentity identity = MmIdentity.get();
                String ts = Long.toString(System.currentTimeMillis());
                String path = URI.create(url).getPath();
                String message = "dih-macros/1\n" + method + "\n" + path + "\n" + ts + "\n" + HexFormat.of().formatHex(MmCrypto.sha256(bytes));
                connection.setRequestProperty("X-Dih-Token", token);
                connection.setRequestProperty("X-Dih-Pub", Base64.getEncoder().encodeToString(identity.publicKeySpki()));
                connection.setRequestProperty("X-Dih-Ts", ts);
                connection.setRequestProperty("X-Dih-Sig", Base64.getEncoder().encodeToString(identity.sign(message.getBytes(StandardCharsets.UTF_8))));
            }
            if (body != null && "POST".equals(method)) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.getOutputStream().write(bytes);
            }
            int code = connection.getResponseCode();
            var stream = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
            JsonObject json = null;
            if (stream != null) try (stream) {
                byte[] raw = stream.readNBytes(4 * 1024 * 1024);
                String text = new String(raw, StandardCharsets.UTF_8);
                if (!text.isBlank()) json = JsonParser.parseString(text).getAsJsonObject();
            } catch (Exception ignored) {
            }
            return new Response(code, json);
        } catch (Exception e) {
            DihClientAddon.LOG.debug("[MacroLibrary] {} {} failed", method, url, e);
            return new Response(-1, null);
        }
    }

    private static JsonObject error(String code) {
        JsonObject json = new JsonObject();
        json.addProperty("error", code);
        return json;
    }

    private static String describe(Response response) {
        if (response.status() == -1) return "Can't reach the macro library. Check your connection.";
        String code = response.json() != null && response.json().has("error") ? response.json().get("error").getAsString() : "";
        return switch (code) {
            case "sign_in_required" -> "Sign in with Discord (Multiplayer > Lobbies) to do that.";
            case "token_expired", "bad_token", "key_mismatch", "bad_signature" -> "Your sign-in expired. Sign in with Discord again.";
            case "clock_skew" -> "Your computer clock is off by more than 5 minutes.";
            case "daily_upload_limit" -> "You've hit today's limit of 10 uploads.";
            case "already_uploaded" -> "You already shared this exact macro.";
            case "non_builtin_step" -> "Refused: has addon steps.";
            case "contains_code_or_path" -> "Refused: contains Java source, a script or a file path.";
            case "name_too_short" -> "Name needs at least 3 characters.";
            case "description_too_short" -> "Description needs at least 10 characters.";
            case "pick_1_to_3_tags" -> "Pick 1 to 3 categories.";
            case "not_yours" -> "You can only delete your own uploads.";
            case "not_found" -> "That macro was removed.";
            case "payload_too_large", "too_large" -> "Too large to share (max 64 KB).";
            default -> "Library error (" + response.status() + (code.isEmpty() ? "" : ", " + code) + ").";
        };
    }

    // ---- parsing ----

    private static Entry parseEntry(JsonObject o) {
        try {
            JsonObject a = o.getAsJsonObject("author");
            Author author = new Author(str(a, "id"), str(a, "name"), str(a, "role"));
            return new Entry(str(o, "id"), str(o, "name"), str(o, "description"), strings(o, "tags"), author,
                intOr(o, "steps", 0), strings(o, "stepTypes"), intOr(o, "size", 0), str(o, "sha256"), str(o, "minecraft"),
                intOr(o, "stars", 0), intOr(o, "downloads", 0), o.has("created") ? o.get("created").getAsLong() : 0L);
        } catch (Exception e) {
            return null;
        }
    }

    private static void replaceEntry(Entry updated) {
        List<Entry> next = new ArrayList<>(entries);
        for (int i = 0; i < next.size(); i++) if (next.get(i).id().equals(updated.id())) next.set(i, updated);
        entries = List.copyOf(next);
        Detail d = DETAILS.get(updated.id());
        if (d != null) DETAILS.put(updated.id(), new Detail(updated, d.macroTag(), d.scan(), d.error()));
        generation++;
    }

    private static List<String> strings(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        if (o != null && o.has(key) && o.get(key).isJsonArray()) for (JsonElement e : o.getAsJsonArray(key)) out.add(e.getAsString());
        return List.copyOf(out);
    }

    private static String str(JsonObject o, String key) {
        return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    private static int intOr(JsonObject o, String key, int fallback) {
        try { return o != null && o.has(key) ? o.get(key).getAsInt() : fallback; } catch (Exception e) { return fallback; }
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    // ---- dev screenshots only (-Ddih.dev.screenshots=macros); never called in normal play ----

    /** Fills the library with made-up listings so the screen can be screenshotted without the Worker. */
    public static void loadDemoForScreenshots() {
        long now = System.currentTimeMillis();
        demo = true;
        long h = 3_600_000L;
        List<Entry> demo = new ArrayList<>();
        demo.add(demoEntry("a2demo0001", "Auto Obsidian Chest Stack", "Mines obsidian, stops before the pickaxe breaks, walks to the nearest chest and deposits full stacks.",
            List.of("farming", "automation"), "Mr.Melon", "god", 7, List.of("MINE", "WAIT_DURABILITY", "GO_TO", "OPEN_CONTAINER", "INVENTORY"), 3890, 214, 1530, now - h / 2));
        demo.add(demoEntry("a2demo0002", "Crystal Anchor Combo", "Times respawn-anchor placement, glowstone charge and totem swap with zero tick drift.",
            List.of("pvp"), "Vexel", "aqua", 5, List.of("PLACE", "USE_ITEM", "SWAP_SLOTS", "TICK_SYNC"), 2150, 179, 965, now - 2 * h));
        demo.add(demoEntry("a2demo0003", "Villager Hall Restocker", "Cycles librarian lecterns, buys books under a target emerald price, stores them in labeled shulkers.",
            List.of("trading", "automation"), "Nyxen", "notbroke", 14, List.of("TRADE", "INTERACT_ENTITY", "WAIT_GUI", "CLOSE_GUI", "STORE_ITEM"), 4096, 118, 720, now - 12 * h));
        demo.add(demoEntry("a2demo0004", "Netherite Stash Scanner", "Scans loaded chunks for player-placed chests and shulkers while clearing a 2x1 highway.",
            List.of("basehunting"), "Kuroi", "gold", 9, List.of("MINE", "MOVE", "WAIT_BLOCK", "REPORT"), 5420, 142, 810, now - 6 * h));
        demo.add(demoEntry("a2demo0005", "Sugarcane Bone Meal Loop", "Harvests mature sugarcane every 90 seconds, crafts paper on the fly and dumps overflow into barrels.",
            List.of("farming"), "Mr.Melon", "god", 6, List.of("BREAK", "CRAFT", "DELAY", "INVENTORY"), 2660, 88, 530, now - 9 * h));
        demo.add(demoEntry("a2demo0006", "Shop Spammer", "Advertises your shop in chat every five minutes.",
            List.of("utility"), "anon_builder", "user", 3, List.of("SEND_CHAT", "DELAY", "REPEAT"), 610, 4, 37, now - 30 * h));
        demo.add(demoEntry("a2demo0007", "Wither Skeleton Grinder", "Patrols bridges, swaps to Looting III on lock-on and eats golden carrots below 14 HP.",
            List.of("pve", "farming"), "Daxen", "blue", 8, List.of("ROTATE", "SELECT_SLOT", "WAIT_HEALTH", "USE_ITEM"), 3380, 74, 412, now - 26 * h));
        demo.add(demoEntry("a2demo0008", "Elytra Escape", "Below 45% chestplate durability: swap, firework boost toward a saved waypoint, log out safely.",
            List.of("basehunting", "pve"), "Mr.Melon", "god", 11, List.of("WAIT_DURABILITY", "USE_ITEM", "GO_TO", "DISCONNECT"), 1940, 61, 315, now - 72 * h));
        entries = List.copyOf(demo);
        total = 64;
        pages = 6;
        libraryTotal = 64;
        tagCounts = Map.of("farming", 21, "automation", 17, "duping", 6, "basehunting", 9, "pvp", 8, "pve", 7, "building", 3, "trading", 5, "utility", 4);
        STARRED.add("a2demo0002");
        STARRED.add("a2demo0004");
        state = State.READY;

        CompoundTag macro = new CompoundTag();
        macro.putString("name", "Auto Obsidian Chest Stack");
        net.minecraft.nbt.ListTag actions = new net.minecraft.nbt.ListTag();
        for (String type : List.of("MINE", "WAIT_DURABILITY", "SELECT_SLOT", "GO_TO", "OPEN_CONTAINER", "INVENTORY", "CLOSE_GUI")) {
            CompoundTag a = new CompoundTag();
            a.putString("type", type);
            actions.add(a);
        }
        macro.put("actions", actions);
        DETAILS.put("a2demo0001", new Detail(demo.get(0), macro, MacroSafetyScan.scan(macro), ""));
        CompoundTag spam = new CompoundTag();
        net.minecraft.nbt.ListTag spamActions = new net.minecraft.nbt.ListTag();
        for (String type : List.of("SEND_CHAT", "DELAY", "REPEAT", "dupeaddon:packet_storm")) {
            CompoundTag a = new CompoundTag();
            a.putString("type", type);
            if (type.equals("SEND_CHAT")) a.putString("message", "Shop at /warp melon! Cheapest shulkers on the server");
            spamActions.add(a);
        }
        spam.put("actions", spamActions);
        DETAILS.put("a2demo0006", new Detail(demo.get(5), spam, MacroSafetyScan.scan(spam), ""));
        generation++;
    }

    private static Entry demoEntry(String id, String name, String desc, List<String> tags, String author, String role, int steps,
                                   List<String> types, int size, int stars, int downloads, long created) {
        return new Entry(id, name, desc, tags, new Author("demo-" + author, author, role), steps, types, size, "", "26.2", stars, downloads, created);
    }

    /** For screens: run on the client thread. */
    public static void onClient(Runnable r) { Minecraft.getInstance().execute(r); }
}
