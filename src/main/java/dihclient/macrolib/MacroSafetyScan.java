package dihclient.macrolib;

import dihclient.util.DihMacro;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The library's safety check, run on a macro's NBT before it is uploaded and again after it is downloaded (the Worker
 * runs a smaller version of the same check on upload). It never runs anything: it reads every step and every field.
 *
 * <p>A macro is {@link Verdict#BLOCKED} when it has a step that is not built into DIH (an addon step could be anything),
 * or carries Java source, a payload script or a file path, which sharing always strips. Built-in steps that can cost
 * the player something (send chat or commands, pay, trade, disconnect, raw packets, run tools, start other macros)
 * make it {@link Verdict#REVIEW}: they are allowed, but listed so the player reads them before running it.
 */
public final class MacroSafetyScan {
    public enum Verdict {
        SAFE("Safe", "Only in-game steps that cannot send chat, spend, or reach outside the game."),
        REVIEW("Review", "Allowed, but has steps that act for you on the server. Read them before running."),
        BLOCKED("Blocked", "Has a step DIH cannot verify. It will not be installed.");

        public final String label;
        public final String blurb;

        Verdict(String label, String blurb) {
            this.label = label;
            this.blurb = blurb;
        }
    }

    public enum Level { INFO, REVIEW, BLOCK }

    public record Finding(int step, Level level, String title, String detail) {}

    /** One step as shown in the inspector: its index, type, readable name, risk and every stored field. */
    public record Step(int index, String type, String name, Level level, String why, List<String> fields) {}

    private static final Set<String> FORBIDDEN_KEYS = Set.of("javaSource", "payloadScript", "customFilePath");
    private static final int MAX_FIELD_CHARS = 160;

    private static final Map<String, String> REVIEW_TYPES = new LinkedHashMap<>();
    static {
        REVIEW_TYPES.put("SEND_CHAT", "Sends a chat message as you");
        REVIEW_TYPES.put("SEND_COMMAND_PACKET", "Runs a server command as you");
        REVIEW_TYPES.put("PAY", "Pays money to another player");
        REVIEW_TYPES.put("TRADE", "Trades items with a villager or player");
        REVIEW_TYPES.put("DROP", "Drops items from your inventory");
        REVIEW_TYPES.put("DISCONNECT", "Disconnects you from the server");
        REVIEW_TYPES.put("PACKET", "Sends raw packets");
        REVIEW_TYPES.put("SEND_PACKET", "Sends raw packets");
        REVIEW_TYPES.put("PACKET_BURST", "Sends a burst of packets");
        REVIEW_TYPES.put("PAYLOAD", "Sends a custom payload packet");
        REVIEW_TYPES.put("NBT_BOOK", "Writes a book with crafted NBT");
        REVIEW_TYPES.put("SIGN_EDIT", "Writes text on signs");
        REVIEW_TYPES.put("AI_TOOL", "Runs a DIH tool (dangerous tools stay off)");
        REVIEW_TYPES.put("TOGGLE_MODULE", "Turns DIH modules on or off");
        REVIEW_TYPES.put("START_MACRO", "Starts another of your macros by name");
        REVIEW_TYPES.put("MULTI", "Controls your other accounts");
        REVIEW_TYPES.put("BUNDLE_DUPE_V2", "Runs a dupe routine");
        REVIEW_TYPES.put("ROLLBACK", "Desyncs and rolls back inventory");
        REVIEW_TYPES.put("DESYNC", "Desyncs your client from the server");
        REVIEW_TYPES.put("FAKE_GAMEMODE", "Fakes your gamemode client-side");
        REVIEW_TYPES.put("TP", "Teleports with packets");
        REVIEW_TYPES.put("VCLIP", "Clips through blocks vertically");
        REVIEW_TYPES.put("HCLIP", "Clips through blocks horizontally");
    }

    private final Verdict verdict;
    private final List<Finding> findings;
    private final List<Step> steps;
    private final String name;
    private final String description;

    private MacroSafetyScan(Verdict verdict, List<Finding> findings, List<Step> steps, String name, String description) {
        this.verdict = verdict;
        this.findings = List.copyOf(findings);
        this.steps = List.copyOf(steps);
        this.name = name;
        this.description = description;
    }

    public Verdict verdict() { return verdict; }
    public List<Finding> findings() { return findings; }
    public List<Step> steps() { return steps; }
    public String macroName() { return name; }
    public String macroDescription() { return description; }

    public int count(Level level) {
        int n = 0;
        for (Step s : steps) if (s.level() == level) n++;
        return n;
    }

    /** Short line for cards and the share dialog: "Safe · 7 steps" or "Review · 2 of 9 steps act for you". */
    public String summary() {
        return switch (verdict) {
            case SAFE -> "Safe · " + steps.size() + (steps.size() == 1 ? " step" : " steps");
            case REVIEW -> "Review · " + count(Level.REVIEW) + " of " + steps.size() + " steps act for you";
            case BLOCKED -> "Blocked · " + count(Level.BLOCK) + " unverifiable step" + (count(Level.BLOCK) == 1 ? "" : "s");
        };
    }

    /** A first verdict from a listing's step types alone, shown on cards before the macro is downloaded. */
    public static Verdict previewVerdict(List<String> stepTypes) {
        Verdict verdict = Verdict.SAFE;
        for (String type : stepTypes) {
            if (!DihMacro.isBuiltInActionType(type)) return Verdict.BLOCKED;
            if (REVIEW_TYPES.containsKey(type)) verdict = Verdict.REVIEW;
        }
        return verdict;
    }

    /** Scans the macro compound (the {@code macro} tag of a share payload). */
    public static MacroSafetyScan scan(CompoundTag macroTag) {
        List<Finding> findings = new ArrayList<>();
        List<Step> steps = new ArrayList<>();
        if (macroTag == null) {
            findings.add(new Finding(-1, Level.BLOCK, "Empty macro", "The download did not contain a macro."));
            return new MacroSafetyScan(Verdict.BLOCKED, findings, steps, "", "");
        }
        String name = macroTag.getStringOr("name", "");
        String description = macroTag.getStringOr("description", "");
        ListTag actions = macroTag.get("actions") instanceof ListTag list ? list : new ListTag();
        if (actions.isEmpty()) findings.add(new Finding(-1, Level.BLOCK, "No steps", "This macro has no steps."));

        for (int i = 0; i < actions.size(); i++) {
            if (!(actions.get(i) instanceof CompoundTag action)) {
                steps.add(new Step(i, "?", "Malformed step", Level.BLOCK, "Not a step", List.of()));
                findings.add(new Finding(i, Level.BLOCK, "Malformed step", "Step " + (i + 1) + " is not a valid step."));
                continue;
            }
            String type = action.getStringOr("type", "");
            List<String> fields = describeFields(action);
            Level level;
            String why;
            if (!DihMacro.isBuiltInActionType(type)) {
                level = Level.BLOCK;
                why = type.contains(":") ? "Addon step: runs code DIH cannot read" : "Unknown step type";
                findings.add(new Finding(i, Level.BLOCK, "Unverifiable step " + type, why));
            } else if (hasForbidden(action, 0)) {
                level = Level.BLOCK;
                why = "Carries Java source, a script or a file path";
                findings.add(new Finding(i, Level.BLOCK, "Code inside " + pretty(type), why));
            } else if (REVIEW_TYPES.containsKey(type)) {
                level = Level.REVIEW;
                why = REVIEW_TYPES.get(type);
                findings.add(new Finding(i, Level.REVIEW, pretty(type), why));
            } else {
                level = Level.INFO;
                why = "";
            }
            steps.add(new Step(i, type, stepName(action, type), level, why, fields));
        }
        if (hasForbidden(macroTag, 0) && findings.stream().noneMatch(f -> f.level() == Level.BLOCK)) {
            findings.add(new Finding(-1, Level.BLOCK, "Embedded code", "The macro carries Java source, a script or a file path."));
        }

        Verdict verdict = Verdict.SAFE;
        for (Finding f : findings) {
            if (f.level() == Level.BLOCK) { verdict = Verdict.BLOCKED; break; }
            if (f.level() == Level.REVIEW) verdict = Verdict.REVIEW;
        }
        return new MacroSafetyScan(verdict, findings, steps, name, description);
    }

    /** The step's own display name (e.g. "Delay 50ms") when it decodes; the type name otherwise. */
    private static String stepName(CompoundTag action, String type) {
        if (!DihMacro.isBuiltInActionType(type)) return type.isBlank() ? "Unknown step" : type;
        try {
            var decoded = DihMacro.createActionFromTag(action.copy());
            String name = decoded == null ? "" : decoded.getDisplayName();
            if (name != null && !name.isBlank()) return name;
        } catch (Throwable ignored) {
        }
        return pretty(type);
    }

    private static boolean hasForbidden(Tag tag, int depth) {
        if (depth > 32) return true;
        if (tag instanceof CompoundTag compound) {
            for (String key : compound.keySet()) {
                Tag child = compound.get(key);
                if (FORBIDDEN_KEYS.contains(key) && child != null && !child.asString().orElse("x").isEmpty()) return true;
                if ("payloadScriptEnabled".equals(key) && compound.getBooleanOr(key, false)) return true;
                if (hasForbidden(child, depth + 1)) return true;
            }
        } else if (tag instanceof ListTag list) {
            for (Tag child : list) if (hasForbidden(child, depth + 1)) return true;
        }
        return false;
    }

    /** "key: value" for every field but the type, values cut to a readable length, so nothing in a step is hidden. */
    private static List<String> describeFields(CompoundTag action) {
        List<String> out = new ArrayList<>();
        for (String key : action.keySet().stream().sorted().toList()) {
            if ("type".equals(key)) continue;
            Tag value = action.get(key);
            String text = value == null ? "" : value.asString().orElseGet(value::toString);
            text = text.replace('\n', ' ');
            if (text.length() > MAX_FIELD_CHARS) text = text.substring(0, MAX_FIELD_CHARS) + "... (" + text.length() + " chars)";
            out.add(key + ": " + text);
        }
        return out;
    }

    public static String pretty(String type) {
        if (type == null || type.isBlank()) return "Step";
        String lower = type.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }
}
