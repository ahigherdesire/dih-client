package dihclient.schematic.library;

import java.util.Locale;

/**
 * Numbers as the library shows them: {@code 7.19M}, {@code 924.1k}, {@code 4.67 MB}, {@code 12h ago} and stacks of
 * items as shulkers, stacks and loose items. No game types, so it is unit tested.
 */
public final class LibraryFormat {

    private LibraryFormat() {}

    /** @return {@code 999}, {@code 1.2k}, {@code 924.1k}, {@code 1.82M}, {@code 3.4B} */
    public static String compact(long n) {
        long abs = Math.abs(n);
        if (abs < 1000) return Long.toString(n);
        if (abs < 999_950) return trim(String.format(Locale.ROOT, "%.1f", n / 1000.0)) + "k";
        if (abs < 1_000_000_000) return trim(String.format(Locale.ROOT, "%.2f", n / 1_000_000.0)) + "M";
        return trim(String.format(Locale.ROOT, "%.2f", n / 1_000_000_000.0)) + "B";
    }

    private static String trim(String s) {
        if (s.indexOf('.') < 0) return s;
        s = s.replaceAll("0+$", "");
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    /** @return {@code 812 B}, {@code 12.4 KB}, {@code 4.67 MB} */
    public static String bytes(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return trim(String.format(Locale.ROOT, "%.1f", n / 1024.0)) + " KB";
        return trim(String.format(Locale.ROOT, "%.2f", n / (1024.0 * 1024.0))) + " MB";
    }

    /** @return {@code 184,200} */
    public static String grouped(long n) {
        return String.format(Locale.ROOT, "%,d", n);
    }

    public static String ago(long thenMs, long nowMs) {
        long d = Math.max(0, nowMs - thenMs);
        if (d < 60_000L) return "just now";
        long mins = d / 60_000L;
        if (mins < 60) return mins + "m ago";
        long hrs = mins / 60;
        if (hrs < 24) return hrs + "h ago";
        long days = hrs / 24;
        if (days < 30) return days + "d ago";
        long months = days / 30;
        if (months < 12) return months + "mo ago";
        return (months / 12) + "y ago";
    }

    /**
     * @param stackSize 64 for most blocks, 16 for signs and the like, 1 for beds
     * @return {@code 106 shulkers + 16 stacks + 8}: a full shulker box holds 27 stacks
     */
    public static String stacks(long count, int stackSize) {
        int stack = Math.max(1, stackSize);
        long perShulker = 27L * stack;
        long shulkers = count / perShulker;
        long rest = count % perShulker;
        long stacks = rest / stack;
        long loose = rest % stack;
        StringBuilder out = new StringBuilder();
        if (shulkers > 0) out.append(shulkers).append(shulkers == 1 ? " shulker" : " shulkers");
        if (stacks > 0) {
            if (!out.isEmpty()) out.append(" + ");
            out.append(stacks).append(stacks == 1 ? " stack" : " stacks");
        }
        if (loose > 0 || out.isEmpty()) {
            if (!out.isEmpty()) out.append(" + ");
            out.append(loose);
        }
        return out.toString();
    }
}
