package dihclient.schematic.library;

import baritone.utils.schematic.LoadedSchematic;
import baritone.utils.schematic.format.SchematicLoadException;
import baritone.utils.schematic.format.SchematicLoader;
import dihclient.DihClientAddon;
import dihclient.schematic.SchematicFiles;
import dihclient.schematic.Schematics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.ReportedNbtException;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipException;

/**
 * Reading shared schematics safely and putting downloads where the rest of DIH finds them. Both directions use the
 * same checks as the server: at most 5 MB on disk, at most 48 MB of NBT once unpacked, and the tags must make a
 * Litematica, Sponge or structure file matching the extension. Anything else is refused before the loader sees it.
 */
public final class LibraryFiles {

    public static final List<String> SHAREABLE = List.of("litematic", "schem", "nbt");
    private static final long MAX_NBT_BYTES = 48L * 1024 * 1024;

    private LibraryFiles() {}

    public static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * Parses a schematic from bytes with the library's limits.
     *
     * @throws IllegalArgumentException with a message for the player
     */
    public static LoadedSchematic parse(byte[] bytes, String fileName) {
        String ext = extension(fileName);
        if (!SHAREABLE.contains(ext)) {
            throw new IllegalArgumentException("Only .litematic, .schem and .nbt files can be shared (" + fileName + ").");
        }
        if (bytes.length == 0) throw new IllegalArgumentException(fileName + " is empty.");
        if (bytes.length > LibraryApi.MAX_FILE_BYTES) {
            throw new IllegalArgumentException(fileName + " is " + LibraryFormat.bytes(bytes.length) + "; the limit is 5 MB.");
        }
        CompoundTag root;
        try {
            NbtAccounter accounter = NbtAccounter.create(MAX_NBT_BYTES);
            if ((bytes[0] & 0xFF) == 0x1F && bytes.length > 1 && (bytes[1] & 0xFF) == 0x8B) {
                root = NbtIo.readCompressed(new ByteArrayInputStream(bytes), accounter);
            } else if (bytes[0] == 10) {
                root = NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes)), accounter);
            } else {
                throw new IllegalArgumentException(fileName + " is not an NBT file, so it is no schematic.");
            }
        } catch (EOFException e) {
            throw new IllegalArgumentException(fileName + " is cut short.");
        } catch (ZipException e) {
            throw new IllegalArgumentException(fileName + " is damaged: its compressed data is corrupt.");
        } catch (ReportedNbtException e) {
            throw new IllegalArgumentException(fileName + " unpacks to more than 48 MB of NBT or is damaged.");
        } catch (IOException | RuntimeException e) {
            if (e instanceof IllegalArgumentException iae) throw iae;
            throw new IllegalArgumentException(fileName + " could not be read as NBT: " + e.getMessage());
        }
        String detected = detect(root);
        if (detected == null) {
            throw new IllegalArgumentException(fileName + " is not a Litematica, Sponge (.schem) or structure (.nbt) schematic.");
        }
        if (!detected.equals(ext)) {
            throw new IllegalArgumentException(fileName + " holds a ." + detected + " schematic but is named ." + ext + ".");
        }
        try {
            return SchematicLoader.fromNbt(root, fileName).named(SchematicLoader.baseName(fileName));
        } catch (SchematicLoadException e) {
            throw new IllegalArgumentException(e.getMessage());
        } catch (OutOfMemoryError e) {
            throw new IllegalArgumentException(fileName + " is too large for the memory available.");
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(fileName + " can't be loaded: " + e.getMessage());
        }
    }

    /** @return which shareable format the tags make, as {@code website/worker/schematics.js} decides it, or null */
    static String detect(CompoundTag root) {
        if (root.getCompound("Regions").isPresent()) return "litematic";
        if (root.getCompound("Schematic").isPresent() || root.contains("BlockData")
            || (root.contains("Palette") && root.contains("Width") && !root.contains("Materials"))) {
            return "schem";
        }
        if (root.getList("size").isPresent() && root.getList("blocks").isPresent()) return "nbt";
        return null;
    }

    /**
     * @return a file name for a library entry: its name with characters file systems refuse replaced, and its format
     */
    public static String fileName(LibraryApi.Entry entry) {
        String base = entry.name().replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "_").strip();
        if (base.isEmpty() || base.chars().allMatch(c -> c == '.')) base = "schematic";
        return base + "." + entry.format();
    }

    /** Where downloaded files wait: {@code config/dih/library-cache/<id>/<name>.<format>}. */
    private static Path cachePath(LibraryApi.Entry entry) {
        return DihClientAddon.FOLDER.toPath().resolve("library-cache").resolve(entry.id()).resolve(fileName(entry));
    }

    /** @return the cached bytes of an entry, or null when they are not cached */
    public static byte[] cached(LibraryApi.Entry entry) {
        try {
            Path p = cachePath(entry);
            if (Files.isRegularFile(p) && Files.size(p) <= LibraryApi.MAX_FILE_BYTES) return Files.readAllBytes(p);
        } catch (IOException | RuntimeException ignored) {
            // download again
        }
        return null;
    }

    public static void cache(LibraryApi.Entry entry, byte[] bytes) {
        try {
            Path p = cachePath(entry);
            Files.createDirectories(p.getParent());
            Files.write(p, bytes);
        } catch (IOException | RuntimeException e) {
            DihClientAddon.LOG.warn("Could not cache library schematic {}", entry.id(), e);
        }
    }

    /**
     * Saves a downloaded entry into {@code schematics/library/}, reusing an identical file already there.
     *
     * @return its path relative to the schematics folder, ready for {@link Schematics#place}
     */
    public static String saveToSchematics(LibraryApi.Entry entry, byte[] bytes) {
        try {
            Path p = cachePath(entry);
            Files.createDirectories(p.getParent());
            Files.write(p, bytes);
            String rel = SchematicFiles.importInto(Schematics.folder().toPath().resolve("library"), p);
            return "library/" + rel;
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("Could not save " + fileName(entry) + ": " + e.getMessage());
        }
    }
}
