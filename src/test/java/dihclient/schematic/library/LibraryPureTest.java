package dihclient.schematic.library;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LibraryPureTest {

    @Test
    void compactNumbers() {
        assertEquals("999", LibraryFormat.compact(999));
        assertEquals("3.1k", LibraryFormat.compact(3100));
        assertEquals("924.1k", LibraryFormat.compact(924_100));
        assertEquals("1.82M", LibraryFormat.compact(1_820_000));
        assertEquals("7.19M", LibraryFormat.compact(7_190_000));
        assertEquals("1M", LibraryFormat.compact(999_999));
        assertEquals("4.67 MB", LibraryFormat.bytes(4_896_850));
        assertEquals("184,200", LibraryFormat.grouped(184_200));
    }

    @Test
    void stacksAndShulkers() {
        // 106 shulkers + 16 stacks + 8 of a 64-stack item
        assertEquals("106 shulkers + 16 stacks + 8", LibraryFormat.stacks(106L * 27 * 64 + 16 * 64 + 8, 64));
        assertEquals("1 stack", LibraryFormat.stacks(64, 64));
        assertEquals("3", LibraryFormat.stacks(3, 64));
        assertEquals("0", LibraryFormat.stacks(0, 64));
        assertEquals("1 shulker + 1", LibraryFormat.stacks(27 * 16 + 1, 16));
    }

    @Test
    void agoReadsLikeTheSite() {
        long now = 1_000_000_000_000L;
        assertEquals("just now", LibraryFormat.ago(now - 5_000, now));
        assertEquals("12h ago", LibraryFormat.ago(now - 12 * 3_600_000L, now));
        assertEquals("3d ago", LibraryFormat.ago(now - 3 * 86_400_000L, now));
    }

    @Test
    void signatureCoversMethodPathBodyTimeAndNonce() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] body = "{\"on\":true}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> h = LibrarySigner.headers("POST", "/api/schematics/abcdefghijkm/star", body, 1234L, "nonce-123456789012345",
            "tok", kp.getPublic().getEncoded(), msg -> sign(kp, msg));
        assertEquals("tok", h.get("X-DIH-Id"));
        assertEquals("1234", h.get("X-DIH-Time"));
        String canonical = LibrarySigner.canonical("POST", "/api/schematics/abcdefghijkm/star", body, 1234L, "nonce-123456789012345");
        assertEquals("DIH-SCHEM-V1\nPOST\n/api/schematics/abcdefghijkm/star\n" + LibrarySigner.sha256Hex(body) + "\n1234\nnonce-123456789012345",
            canonical);
        Signature v = Signature.getInstance("Ed25519");
        v.initVerify(kp.getPublic());
        v.update(canonical.getBytes(StandardCharsets.UTF_8));
        assertTrue(v.verify(Base64.getDecoder().decode(h.get("X-DIH-Sig"))));
        assertNotEquals(canonical, LibrarySigner.canonical("POST", "/api/schematics/abcdefghijkm/star", new byte[0], 1234L, "nonce-123456789012345"));
    }

    @Test
    void buriedCellsAreLeftOutAndSlicesUncoverThem() {
        // a solid 3x3x3 cube: only the centre is buried
        VoxelModel m = VoxelModel.build(3, 3, 3, (x, y, z) -> 0xFF808080, 1000);
        assertEquals(27, m.solidCount);
        assertEquals(26, m.visibleCount());
        assertEquals(0, m.openSides(1, 1, 1));
        assertEquals(VoxelModel.PY, m.openSides(1, 2, 1));
        assertEquals(VoxelModel.PX | VoxelModel.PY | VoxelModel.PZ, m.openSides(2, 2, 2));

        IsoRenderer.Image whole = IsoRenderer.render(m, IsoRenderer.View.initial(3), 120, 90);
        IsoRenderer.Image layer = IsoRenderer.render(m, new IsoRenderer.View(0, 0, 1, 0, 0, 1, true), 120, 90);
        assertTrue(painted(whole) > 500, "the cube is drawn");
        // the centre cell of layer 1 is buried in the model but drawn once the layer is cut open
        int centre = layer.argb()[45 * 120 + 60];
        assertNotEquals(0, centre);
    }

    @Test
    void truncatesHugeModels() {
        VoxelModel m = VoxelModel.build(10, 10, 10, (x, y, z) -> (x + y + z) % 2 == 0 ? 0xFFFFFFFF : 0, 100);
        assertTrue(m.truncated);
        assertEquals(100, m.visibleCount());
    }

    private static int painted(IsoRenderer.Image img) {
        int n = 0;
        for (int p : img.argb()) if (p != 0) n++;
        return n;
    }

    private static byte[] sign(KeyPair kp, byte[] msg) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(kp.getPrivate());
            s.update(msg);
            return s.sign();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
