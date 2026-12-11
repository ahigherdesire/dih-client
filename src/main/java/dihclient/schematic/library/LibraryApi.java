package dihclient.schematic.library;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dihclient.util.DihBackgroundTasks;
import dihclient.util.mm.MmPrefs;
import dihclient.util.mm.ServerClock;
import dihclient.util.mm.crypto.MmCrypto;
import dihclient.util.mm.crypto.MmIdentity;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * The Public Schematic Library on the DIH site ({@code /api/schematics}, see {@code website/worker/schematics.js}).
 * Every call blocks; {@link #async} runs one in the background. Requests are signed whenever the player is signed in
 * with Discord, so reads also say what they starred and which uploads are theirs; writes need it.
 */
public final class LibraryApi {

    /** The site; {@code -Ddih.schematics.api=http://127.0.0.1:8787} points the client at a local {@code wrangler dev}. */
    public static final String BASE = System.getProperty("dih.schematics.api", "https://dihclient.com").replaceAll("/+$", "");
    public static final List<String> CATEGORIES = List.of("Base", "Farm", "Redstone", "Decoration", "PvP", "Statue", "Storage", "Other");
    public static final List<String> REPORT_REASONS = List.of("Broken file", "Stolen / not theirs", "Offensive", "Spam", "Wrong category", "Other");
    public static final long MAX_FILE_BYTES = 5L * 1024 * 1024;
    public static final int MAX_THUMB_BYTES = 256 * 1024;
    private static final int TIMEOUT_MS = 20_000;

    public enum Sort {
        STARS("stars", "Most starred"), DOWNLOADS("downloads", "Most downloaded"), NEW("new", "Newest");

        public final String key;
        public final String label;

        Sort(String key, String label) {
            this.key = key;
            this.label = label;
        }
    }

    public enum Scope { EXPLORE, STARRED, MINE }

    public record Author(String id, String name, String role) {}

    public record Entry(String id, String name, Author author, List<String> categories, String format, long fileSize,
                        int sizeX, int sizeY, int sizeZ, long blocks, int types, boolean thumb, int stars, int downloads,
                        boolean hidden, long createdAt, String description, boolean starred, boolean mine, boolean canDelete) {
        public Entry withStar(boolean on, int count) {
            return new Entry(id, name, author, categories, format, fileSize, sizeX, sizeY, sizeZ, blocks, types, thumb, count,
                downloads, hidden, createdAt, description, on, mine, canDelete);
        }

        public String sizeLabel() {
            return sizeX + "x" + sizeY + "x" + sizeZ;
        }
    }

    public record Page(List<Entry> items, int total, int all, Map<String, Integer> categories, int page, int per) {
        public int pages() {
            return Math.max(1, (total + per - 1) / Math.max(1, per));
        }
    }

    public record Me(String id, String name, String role, boolean admin, int uploadsLeft, int uploadsPerHour,
                     long nextUploadAt, int starred, int uploads) {}

    public record Query(Scope scope, String text, String category, Sort sort, int page) {
        public Query withPage(int p) {
            return new Query(scope, text, category, sort, p);
        }
    }

    /** A request the server (or the network) turned down; the message is for the player. */
    public static final class ApiException extends RuntimeException {
        public final int status;
        public final String code;

        public ApiException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    private LibraryApi() {}

    // ---- identity ----

    public static boolean signedIn() {
        String token = MmPrefs.get().discordIdToken();
        return token != null && !token.isEmpty();
    }

    public static String signedInName() {
        String name = MmPrefs.get().discordName();
        return name == null || name.isBlank() ? "Discord user" : name;
    }

    // ---- calls ----

    public static Page list(Query query) {
        StringBuilder path = new StringBuilder("/api/schematics?sort=").append(query.sort().key)
            .append("&page=").append(Math.max(1, query.page())).append("&per=24");
        if (query.text() != null && !query.text().isBlank()) path.append("&q=").append(enc(query.text().trim()));
        if (query.category() != null && !query.category().isEmpty()) path.append("&cat=").append(enc(query.category()));
        if (query.scope() == Scope.STARRED) path.append("&starred=1");
        if (query.scope() == Scope.MINE) path.append("&mine=1");
        JsonObject o = json(send("GET", path.toString(), null, query.scope() != Scope.EXPLORE, 0));
        List<Entry> items = new ArrayList<>();
        for (JsonElement e : arr(o, "items")) items.add(entry(e.getAsJsonObject()));
        Map<String, Integer> cats = new LinkedHashMap<>();
        JsonObject c = o.has("categories") ? o.getAsJsonObject("categories") : new JsonObject();
        for (String cat : CATEGORIES) cats.put(cat, c.has(cat) ? c.get(cat).getAsInt() : 0);
        return new Page(items, num(o, "total"), num(o, "all"), cats, Math.max(1, num(o, "page")), Math.max(1, num(o, "per")));
    }

    public static Entry detail(String id) {
        return entry(json(send("GET", "/api/schematics/" + id(id), null, false, 0)));
    }

    public static Me me() {
        JsonObject o = json(send("GET", "/api/schematics/me", null, true, 0));
        return new Me(str(o, "id"), str(o, "name"), str(o, "role"), bool(o, "admin"), num(o, "uploadsLeft"),
            num(o, "uploadsPerHour"), o.has("nextUploadAt") ? o.get("nextUploadAt").getAsLong() : 0L, num(o, "starred"), num(o, "uploads"));
    }

    /**
     * Downloads the file, refusing anything over 5 MB or whose SHA-256 is not the one the server recorded.
     *
     * @param preview fetched only to draw the preview, so the server does not count it as a download
     */
    public static byte[] download(Entry entry, boolean preview) {
        Response r = send("GET", "/api/schematics/" + id(entry.id()) + "/file" + (preview ? "?preview=1" : ""), null, false,
            MAX_FILE_BYTES);
        String expected = r.headers.getOrDefault("x-dih-sha256", "");
        if (!expected.isEmpty() && !expected.equalsIgnoreCase(LibrarySigner.sha256Hex(r.body))) {
            throw new ApiException(0, "bad_hash", "The download is damaged (checksum mismatch). Try again.");
        }
        return r.body;
    }

    public static byte[] thumb(String id) {
        return send("GET", "/api/schematics/" + id(id) + "/thumb", null, false, MAX_THUMB_BYTES).body;
    }

    public static Entry upload(String name, String description, List<String> categories, String fileName, byte[] file,
                               byte[] thumbPng, long blocks, int types) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("description", description);
        JsonArray cats = new JsonArray();
        categories.forEach(cats::add);
        o.add("categories", cats);
        o.addProperty("fileName", fileName);
        o.addProperty("file", Base64.getEncoder().encodeToString(file));
        if (thumbPng != null) o.addProperty("thumb", Base64.getEncoder().encodeToString(thumbPng));
        o.addProperty("blocks", blocks);
        o.addProperty("types", types);
        return entry(json(send("POST", "/api/schematics", o.toString().getBytes(StandardCharsets.UTF_8), true, 0)));
    }

    /** @return the new star count */
    public static int star(String id, boolean on) {
        JsonObject o = new JsonObject();
        o.addProperty("on", on);
        return num(json(send("POST", "/api/schematics/" + id(id) + "/star", o.toString().getBytes(StandardCharsets.UTF_8), true, 0)), "stars");
    }

    public static void report(String id, String reason, String detail) {
        JsonObject o = new JsonObject();
        o.addProperty("reason", reason);
        o.addProperty("detail", detail == null ? "" : detail);
        send("POST", "/api/schematics/" + id(id) + "/report", o.toString().getBytes(StandardCharsets.UTF_8), true, 0);
    }

    public static void delete(String id) {
        send("DELETE", "/api/schematics/" + id(id), null, true, 0);
    }

    /** Runs a call in the background; failures complete the future with an {@link ApiException}. */
    public static <T> CompletableFuture<T> async(String name, java.util.function.Supplier<T> call) {
        return DihBackgroundTasks.supplyTracked("DIH-Library-" + name, call);
    }

    /** @return the message to show for a failed call */
    public static String message(Throwable t) {
        Throwable cause = t instanceof CompletionException && t.getCause() != null ? t.getCause() : t;
        if (cause instanceof ApiException e) return e.getMessage();
        if (cause instanceof IllegalArgumentException e && e.getMessage() != null) return e.getMessage();
        return "Something went wrong: " + cause;
    }

    // ---- http ----

    private record Response(int status, byte[] body, Map<String, String> headers) {}

    private static Response send(String method, String path, byte[] body, boolean needsAuth, long maxBytes) {
        boolean sign = signedIn();
        if (needsAuth && !sign) throw new ApiException(401, "sign_in", "Sign in with Discord (Accounts) to do that.");
        byte[] payload = body == null ? new byte[0] : body;
        try {
            Proxy proxy = Minecraft.getInstance().getProxy();
            HttpURLConnection c = (HttpURLConnection) URI.create(BASE + path).toURL().openConnection(proxy == null ? Proxy.NO_PROXY : proxy);
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS * 3);
            c.setRequestMethod(method);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json, application/octet-stream, image/png");
            c.setRequestProperty("User-Agent", "DIH-Client");
            if (sign) {
                MmIdentity identity = MmIdentity.get();
                String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(MmCrypto.randomBytes(18));
                LibrarySigner.headers(method, path, payload, ServerClock.nowMs(), nonce, MmPrefs.get().discordIdToken(),
                    identity.publicKeySpki(), identity::sign).forEach(c::setRequestProperty);
            }
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(payload.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(payload);
                }
            }
            int status = c.getResponseCode();
            long cap = maxBytes > 0 ? maxBytes : 4L * 1024 * 1024;
            if (status >= 200 && status < 300 && c.getContentLengthLong() > cap) {
                throw new ApiException(status, "too_large", "The server sent more than " + (cap / 1024 / 1024) + " MB; refusing it.");
            }
            byte[] bytes;
            try (InputStream in = status >= 200 && status < 300 ? c.getInputStream() : c.getErrorStream()) {
                bytes = in == null ? new byte[0] : in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, cap + 1));
            }
            if (bytes.length > cap) throw new ApiException(status, "too_large", "The server sent too much data; refusing it.");
            Map<String, String> headers = new LinkedHashMap<>();
            c.getHeaderFields().forEach((k, v) -> {
                if (k != null && v != null && !v.isEmpty()) headers.put(k.toLowerCase(Locale.ROOT), v.getFirst());
            });
            if (status < 200 || status >= 300) throw failure(status, bytes);
            return new Response(status, bytes, headers);
        } catch (ApiException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new ApiException(-1, "network", "Could not reach the schematic library (" + e.getClass().getSimpleName()
                + (e.getMessage() == null ? "" : ": " + e.getMessage()) + ").");
        }
    }

    private static ApiException failure(int status, byte[] body) {
        try {
            JsonObject o = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
            String code = str(o, "error");
            String message = str(o, "message");
            if (code.equals("expired") || code.equals("bad_signature")) {
                message += " (Accounts > Discord)";
            }
            return new ApiException(status, code, message.isEmpty() ? "The library said no (HTTP " + status + ")." : message);
        } catch (RuntimeException e) {
            return new ApiException(status, "http_" + status, "The library answered HTTP " + status + ".");
        }
    }

    // ---- json ----

    private static JsonObject json(Response r) {
        try {
            return JsonParser.parseString(new String(r.body, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new ApiException(r.status, "bad_json", "The library sent something unreadable.");
        }
    }

    private static Entry entry(JsonObject o) {
        JsonObject a = o.has("author") ? o.getAsJsonObject("author") : new JsonObject();
        List<String> cats = new ArrayList<>();
        for (JsonElement e : arr(o, "categories")) cats.add(e.getAsString());
        JsonArray size = arr(o, "size");
        int sx = size.size() == 3 ? size.get(0).getAsInt() : 0;
        int sy = size.size() == 3 ? size.get(1).getAsInt() : 0;
        int sz = size.size() == 3 ? size.get(2).getAsInt() : 0;
        return new Entry(str(o, "id"), str(o, "name"), new Author(str(a, "id"), str(a, "name"), str(a, "role")), List.copyOf(cats),
            str(o, "format"), lng(o, "fileSize"), sx, sy, sz, lng(o, "blocks"), num(o, "types"), bool(o, "thumb"),
            num(o, "stars"), num(o, "downloads"), bool(o, "hidden"), lng(o, "createdAt"), str(o, "description"),
            bool(o, "starred"), bool(o, "mine"), bool(o, "canDelete"));
    }

    private static JsonArray arr(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    private static int num(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsInt() : 0;
    }

    private static long lng(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsLong() : 0L;
    }

    private static boolean bool(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() && o.get(k).getAsBoolean();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String id(String id) {
        if (id == null || !id.matches("[a-z0-9]{12}")) throw new ApiException(0, "bad_id", "Bad schematic id.");
        return id;
    }
}
