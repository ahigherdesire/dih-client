package baritone.command.defaults;

import baritone.Baritone;
import baritone.api.IBaritone;
import baritone.api.command.Command;
import baritone.api.command.argument.IArgConsumer;
import baritone.api.command.exception.CommandException;
import baritone.api.command.exception.CommandInvalidStateException;
import baritone.api.command.helpers.TabCompleteHelper;
import baritone.beat.BeatCampaign;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * {@code #beat}: beat the game, phase by phase (gear, the Nether, blaze rods, pearls, eyes, the stronghold, the End,
 * the dragon). The campaign lives in {@link BeatCampaign}; this parses the chat input.
 */
public class BeatCommand extends Command {

    private static final List<String> SUBCOMMANDS = List.of("plan", "speedrun", "resume", "stop", "status", "restart");

    public BeatCommand(IBaritone baritone) {
        super(baritone, "beat");
    }

    @Override
    public void execute(String label, IArgConsumer args) throws CommandException {
        List<String> words = new java.util.ArrayList<>();
        while (args.hasAny()) words.add(args.getString().toLowerCase(Locale.ROOT));
        // The seed mode, anywhere on the line: setseed (a seed map may be used) or random (only what a player finds).
        for (String w : List.copyOf(words)) {
            Boolean setSeed = switch (w) {
                case "setseed", "set-seed", "ssg" -> true;
                case "random", "randomseed", "rsg" -> false;
                default -> null;
            };
            if (setSeed == null) continue;
            words.remove(w);
            Baritone.settings().setSeed.value = setSeed;
            logDirect(setSeed ? "Set seed: structures are looked up from the seed (#seedinput on a server)."
                    : "Random seed: no seed map; eyes, exploring and the pie chart only.");
        }
        String sub = words.isEmpty() ? "" : words.get(0);
        String next = words.size() > 1 ? words.get(1) : "";
        BeatCampaign beat = ((Baritone) baritone).getBeatCampaign();
        try {
            String reply = switch (sub) {
                case "" -> beat.start();
                case "plan" -> beat.plan();
                case "resume" -> beat.resume();
                case "stop" -> beat.stop();
                case "status" -> beat.status();
                case "restart" -> beat.restart(next.equals("speedrun"));
                case "speedrun" -> next.equals("plan") ? beat.planSpeedrun() : beat.start(true);
                default -> throw new CommandInvalidStateException("#beat " + sub + "? Try #beat, #beat plan, #beat resume, #beat stop.");
            };
            // start and resume say their own status line
            boolean saysItself = sub.isEmpty() || sub.equals("resume") || (sub.equals("speedrun") && !reply.startsWith("#beat speedrun, from"));
            if (!saysItself) for (String line : reply.split("\n")) logDirect(line);
        } catch (IllegalArgumentException e) {
            throw new CommandInvalidStateException(e.getMessage());
        }
    }

    @Override
    public Stream<String> tabComplete(String label, IArgConsumer args) throws CommandException {
        if (args.hasExactlyOne()) return new TabCompleteHelper().append(SUBCOMMANDS.stream()).filterPrefix(args.getString()).stream();
        args.getString();
        if (args.hasExactlyOne()) return new TabCompleteHelper().append(Stream.of("plan", "speedrun", "setseed", "random")).filterPrefix(args.getString()).stream();
        return Stream.empty();
    }

    @Override
    public String getShortDesc() {
        return "Beat the game: gear, the Nether, the End, the dragon";
    }

    @Override
    public List<String> getLongDesc() {
        return Arrays.asList(
                "Beats the game as a campaign of 9 phases: gear, a nether portal, blaze rods, pearls, home to the",
                "Overworld, eyes of ender, the stronghold, the End and the dragon. Progress is saved per world, so it",
                "survives a crash or restart.",
                "A speedrun skips the armour, takes 6 blaze rods and 12 pearls, and blows the dragon up with beds",
                "while it perches. Its status shows the run timer.",
                "Add setseed or random to pick the seed mode (the setSeed setting). Set seed: structures are",
                "looked up from the seed, as with a seed map (#seedinput on a server). Random (the default): no",
                "seed map; eyes of ender for the stronghold, exploring for the fortress, structure blocks only once",
                "in sight, and the F3 pie chart for spawners.",
                "",
                "Usage:",
                "> beat - start, or carry on with this world's saved campaign",
                "> beat plan - print every phase and step before anything runs",
                "> beat resume - continue the saved campaign",
                "> beat stop - stop (the campaign stays saved)",
                "> beat status - the phase and its progress",
                "> beat restart - forget the saved campaign and start over",
                "> beat speedrun - beat it the fast way: no armour, fewer rods and pearls, beds for the dragon",
                "> beat speedrun plan - print the speedrun route",
                "> beat restart speedrun - forget the saved campaign and start a speedrun",
                "> beat speedrun setseed - a set-seed speedrun (seed map allowed)",
                "> beat speedrun random - a random-seed speedrun (pie chart, eyes, no seed map)"
        );
    }
}
