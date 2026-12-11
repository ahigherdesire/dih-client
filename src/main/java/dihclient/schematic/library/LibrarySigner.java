package dihclient.schematic.library;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * The headers that sign a Schematic Library request, as {@code website/worker/schematics.js} checks them: the Discord ID
 * token, the client key it is bound to, and an Ed25519 signature by that key over the method, path with query, body
 * hash, time and a single-use nonce. No game types, so it can be tested on its own.
 */
public final class LibrarySigner {

    static final String VERSION = "DIH-SCHEM-V1";

    private LibrarySigner() {}

    public static String canonical(String method, String pathAndQuery, byte[] body, long timeMs, String nonce) {
        return VERSION + "\n" + method + "\n" + pathAndQuery + "\n" + sha256Hex(body == null ? new byte[0] : body) + "\n"
            + timeMs + "\n" + nonce;
    }

    /**
     * @param sign signs bytes with the key whose SPKI is {@code spki}
     */
    public static Map<String, String> headers(String method, String pathAndQuery, byte[] body, long timeMs, String nonce,
                                              String idToken, byte[] spki, UnaryOperator<byte[]> sign) {
        byte[] signature = sign.apply(canonical(method, pathAndQuery, body, timeMs, nonce).getBytes(StandardCharsets.UTF_8));
        Map<String, String> out = new LinkedHashMap<>();
        out.put("X-DIH-Id", idToken);
        out.put("X-DIH-Key", Base64.getEncoder().encodeToString(spki));
        out.put("X-DIH-Time", Long.toString(timeMs));
        out.put("X-DIH-Nonce", nonce);
        out.put("X-DIH-Sig", Base64.getEncoder().encodeToString(signature));
        return out;
    }

    public static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
