package baritone.acquire.exec;

import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalRunAway;
import baritone.api.pathing.goals.GoalXZ;
import dihclient.util.DihEntities;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.item.BedItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import baritone.api.utils.Rotation;
import baritone.api.utils.RotationUtils;
import baritone.combat.CombatRunner;

import java.util.List;
import java.util.Set;

/**
 * {@link baritone.acquire.model.Step.SlayDragon}: kill the ender dragon. It waits by the exit portal, out of the
 * dragon breath, until the dragon perches there. Then, with beds, it blows the dragon up the way speedrunners do:
 * a bed placed under the dragon's head and clicked, from a hole in the ground that the blast mostly goes over. Every
 * blast is worked out first with the game's own explosion maths (distance and how much of the player the blast can
 * see) and only set off if the player keeps a margin of health. With no beds, or no safe spot for one, it hits the
 * dragon's head with its sword instead. Done once the dragon is dying.
 *
 * <p>The End is full of endermen, and looking one in the eyes (which looking straight ahead while walking does, from
 * far off) sets it on the player. So the view stays pitched down except to look at the dragon, and never along a line
 * that passes an enderman's eyes. An enderman that gets angry anyway is fought off first.
 */
final class DragonRunner extends RunnerBase {

    private enum State { TO_ISLAND, POST, DIG, WAIT }

    /**
     * How far from the portal's middle to wait, the hole one block in from there. A perched dragon points its head at
     * the player, about 6.5 out, and swings it out to some 10; a perch that takes a quarter of its health ends at once,
     * and the wings throw what is within some 10.5 as it lifts off. The hole is past both.
     */
    private static final int POST_DISTANCE = 12;
    /** Bed explosions: power 5 in the End, reaching twice that. */
    static final float BED_POWER = 5;
    /** Health (half hearts) to keep after a blast, the worst case: 3 hearts, and one more for the fire it starts. */
    private static final float BLAST_MARGIN = 6;
    /** Health a blast must leave at least: a hit from the head (10) or an enderman (7) can follow it. */
    private static final float AFTER_BLAST = 10;
    /** A bed further than this from the dragon's head hardly hurts it. */
    private static final double BED_TO_HEAD = 4.5;
    /** Dragon breath this close gets walked away from. */
    private static final double BREATH_DISTANCE = 4;
    /** How far from where the flame lands to be when it starts: its cloud is 5 wide then, 7 at most. */
    private static final double FLAME_CLEAR = 7.5;
    /** Ticks into the roar (40 long) to leave the flame's way: what's left is time to walk clear. */
    private static final int FLAME_WARNING = 12;
    /** A dragon fireball this close and flying at the player gets dodged. */
    private static final double FIREBALL_DISTANCE = 40;
    /** How far to get from where a fireball was aimed. */
    private static final int DODGE_DISTANCE = 8;
    /** The fight is given up on if the dragon can't be seen for this long. */
    private static final int LOST_TICKS = 1200;
    /** Pitch (degrees down) to walk and wait with, so no enderman's eyes are in view. */
    private static final float SAFE_PITCH = 60;
    /** An angry enderman this close is fought before anything else (further off, it is let come). */
    private static final double ENDERMAN_FIGHT = 8;
    /** How wide a margin round the game's stare cone a look keeps from any enderman's eyes. */
    private static final double STARE_MARGIN = 4;
    private static final int DIG_TICKS = 200;
    /** Blocks to keep from the head of a dragon that isn't perched. */
    private static final double HEAD_CLEAR = 7;
    /** How far from a perched dragon's head to keep out of the hole: it swings a few blocks as the dragon looks round. */
    private static final double PERCHED_HEAD_CLEAR = 5;
    /** How far from a perched dragon's body its head can swing as it looks about, with a little to spare. */
    private static final double HEAD_SWING = 10.5;
    /** Ticks to stay down in a pit after the last sign of an angry enderman. */
    private static final int PIT_CALM_TICKS = 60;
    /** How near a creepy enderman sends the player down a pit while the dragon flies. */
    private static final double PIT_FLYING = 16;
    /** How far from a dragon's body its wings reach as it takes off (each wing reaches out some 9 blocks). */
    private static final double WING_CLEAR = 11;
    /** Below this health the sword waits: the dragon bites and breathes at whoever stands by its head. */
    private static final float SWORD_HEALTH = 12;

    private State state = State.TO_ISLAND;
    private BlockPos podium;
    /** The side of the portal to wait on; moves round when dragon breath lies on the spot. */
    private Direction side = Direction.SOUTH;
    private int postFails;
    /** Where the player waits, on the ground by the portal. */
    private BlockPos stand;
    /**
     * The one-deep hole beside {@link #stand}, toward the portal: the feet position in it. The player steps in while
     * the dragon perches, so a bed blast at ground level mostly goes over its head; it waits outside, where it can
     * dodge.
     */
    private BlockPos hole;
    private boolean holeDug;
    /** The floor block's top of a two-deep pit dug beside the stand ahead of time: the feet spot in it. */
    private BlockPos pit;
    private int pitTries;
    /** A bed placed this perch, waiting to be clicked: its foot. */
    private BlockPos bed;
    /** Beds placed and left standing (the flame, an enderman, a blast no longer safe): fetched back between perches. */
    private final java.util.LinkedHashSet<BlockPos> strayBeds = new java.util.LinkedHashSet<>();
    private BlockPos fetching;
    private int fetchTicks;
    private int bedTicks;
    private int lost;
    private int beds;
    private int hits;
    private int digTicks;
    private boolean breaking;
    private boolean fightingEnderman;
    /** Where a fireball was aimed, while dodging it. */
    private BlockPos dodgeFrom;
    private int dodgeTicks;
    /** Where the walk out of dragon breath goes: kept until reached or no longer clear, so it doesn't flip-flop. */
    private BlockPos escapeTo;
    /** The dragon's phase last tick and how many ticks it has lasted, to see the flame coming. */
    private Object lastPhase;
    private int phaseTicks;
    private long phaseStart;
    /** Flames so far this perch: the dragon takes off after the fourth. */
    private int flames;
    private BlockPos flameEscape;
    /** Where to wait out a perched dragon's flame, near the head. */
    private BlockPos flameWait;
    private int ticks;
    /** Why the last perch had no bed, for the trace. */
    private String noBed = "";
    /** The last blast's predicted damage and the health before it, for the trace; NaN when none is pending. */
    private float predicted = Float.NaN;
    private float healthBefore;
    private int sinceBlast;
    private boolean sneaking;
    /** What the last tick did, for the trace. */
    private String doing = "";

    /** A trace of the fight every second on standard out, for the game tests: {@code -Ddih.dragon.trace=true}. */
    private static boolean trace() {
        return Boolean.getBoolean("dih.dragon.trace");
    }

    DragonRunner(ExecContext x) {
        super(x);
    }

    @Override
    public Result tick(boolean calcFailed, boolean safeToCancel) {
        Level level = ctx.world();
        LocalPlayer player = ctx.player();
        EnderDragon dragon = dragon(level);
        // Endermen, the dragon, its fireballs and breath are dealt with here: the Guardian keeps to hazards.
        baritone.guardian.GuardianProcess.mobsHandledElsewhere(player.tickCount);
        if (++ticks % 20 == 0 && trace()) trace(dragon, player);
        releaseStep(); // pressed again below if still walking out of fire
        noteHurt(player);
        if (trace()) {
            traceHurt(level, player);
            traceAnger(level, player);
        }
        if (dragon != null && (dragon.dragonDeathTime > 0 || !dragon.isAlive())) return finish("The dragon is dead.");
        if (podium == null) podium = podium(level);
        if (dragon == null && podium != null && level.getBlockState(podium.offset(1, 0, 1)).is(Blocks.END_PORTAL)) {
            return finish("The exit portal is open: the dragon is dead.");
        }
        if (dragon == null) {
            if (++lost > LOST_TICKS) return Result.failed("no ender dragon in sight for a minute");
        } else {
            lost = 0;
        }

        if (!Float.isNaN(predicted) && ++sinceBlast == 10) {
            if (trace()) System.out.println("[DragonRunner] blast: predicted " + Math.round(predicted) + ", took "
                    + Math.round(healthBefore - health(player)));
            predicted = Float.NaN;
        }

        // Dragon breath on the ground: walk out of it first.
        AreaEffectCloud breath = breathNear(level, player);
        if (breath != null) {
            dropBed();
            unsneak();
            stopBreaking();
            lookDown(player);
            leaveEnderman();
            doing = "breath at " + breath.blockPosition().toShortString() + " r" + Math.round(breath.getRadius());
            if (escapeTo == null || !clearOfBreath(level, escapeTo)) escapeTo = escape(level, player, null, 0);
            return walk(escapeTo == null ? new GoalRunAway(BREATH_DISTANCE + 8, breath.blockPosition())
                    : new GoalXZ(escapeTo.getX(), escapeTo.getZ()));
        }
        escapeTo = null;
        // Standing in fire (a bed blast sets the ground alight): out of it, away from every burning block near.
        // By a perched body, only fire the player is in: a step out toward the head costs ten, the fire one or two.
        boolean byBody = perched(dragon) && horizontalDistanceSqr(dragon.position(), player.position()) < HEAD_SWING * HEAD_SWING;
        BlockPos fire = fireTouching(level, player, byBody ? 0 : 0.3);
        if (fire != null) {
            dropBed();
            unsneak();
            stopBreaking();
            lookDown(player);
            leaveEnderman();
            doing = "fire at " + fire.toShortString();
            // By hand: Baritone keeps clear of fire and finds no way out of the middle of it.
            BlockPos out = outOfFire(level, player, dragon);
            if (out != null) return stepTo(out, player);
            if (byBody) return Result.pause();
            return walk(new GoalRunAway(4, fire));
        }

        // A dragon that isn't perched hurts what its head touches and throws what its wings touch: never stand near
        // it then, the body least of all as it takes off from the portal.
        // Coming down onto the portal is the same: the wings sweep the ground round it before it sits.
        var current = dragon == null ? null : dragon.getPhaseManager().getCurrentPhase().getPhase();
        boolean wingsLow = current == net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase.TAKEOFF
                || (current == net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase.LANDING
                && dragon.getY() < player.getY() + 12);
        boolean takeoff = current == net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase.TAKEOFF;
        if (takeoff) {
            // It flies off the way its head points, at the player: out of its way to the side, not straight away.
            Vec3 aside = asideOf(dragon, player);
            if (horizontalDistanceSqr(aside, player.position()) > 2 * 2) {
                dropBed();
                unsneak();
                stopBreaking();
                lookDown(player);
                doing = "aside of the takeoff";
                return walk(new GoalXZ((int) Math.round(aside.x), (int) Math.round(aside.z)));
            }
            doing = "aside of the takeoff";
            return Result.pause();
        }
        if (wingsLow && podium != null) {
            // Round the portal, not the body, which wanders as it comes down: a fixed spot, out of their reach.
            Vec3 centre = Vec3.atBottomCenterOf(podium);
            double dx = player.getX() - centre.x;
            double dz = player.getZ() - centre.z;
            double length = Math.sqrt(dx * dx + dz * dz);
            boolean nearBody = horizontalDistanceSqr(dragon.position(), player.position()) < WING_CLEAR * WING_CLEAR;
            if (length < WING_CLEAR + 2 || nearBody) {
                if (length < 0.5) {
                    dx = 1;
                    dz = 0;
                    length = 1;
                }
                dropBed();
                unsneak();
                stopBreaking();
                lookDown(player);
                doing = "clear of the wings";
                double out = Math.max(WING_CLEAR + 3, length + (nearBody ? 4 : 0));
                return walk(new GoalXZ((int) Math.round(centre.x + dx / length * out),
                        (int) Math.round(centre.z + dz / length * out)));
            }
            // Out of reach: wait there until it sits.
            doing = "clear of the wings";
            lookDown(player);
            return Result.pause();
        }
        if (dragon != null && !perched(dragon) && dragon.head.distanceToSqr(player) < HEAD_CLEAR * HEAD_CLEAR) {
            dropBed();
            unsneak();
            stopBreaking();
            lookDown(player);
            doing = "clear of the head";
            return walk(new GoalRunAway(HEAD_CLEAR + 2, dragon.head.blockPosition()));
        }

        // A fireball on its way beats an enderman: the breath it leaves kills in seconds, and a pit is no way out
        // of it (the shot follows the player down and lands on the pit's floor).
        if (pitGroundY == null && dodgeTicks <= 0 && fireballIncoming(level, player)) {
            unsneak();
            dodgeFrom = ctx.playerFeet();
            dodgeTicks = 60;
            dropBed();
            stopBreaking();
            lookDown(player);
            leaveEnderman();
            doing = "dodge (before the enderman)";
            return walk(new GoalRunAway(DODGE_DISTANCE, dodgeFrom));
        }
        // While it lines up a shot, stay on the ground and free to dodge: no pit.
        boolean strafing = dragon != null && dragon.getPhaseManager().getCurrentPhase().getPhase()
                == net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase.STRAFE_PLAYER;
        boolean pitAllowed = pitGroundY != null || (!strafing && dodgeTicks <= 0);

        // An enderman set on us: fight it off, once out of fire and breath (those hurt faster than it does).
        EnderMan angry = angryEnderman(level, player);
        CombatRunner combat = CombatRunner.of(x.baritone);
        // One that is only near, not plainly after us, gets the pit or nothing: hitting it would set it on us.
        if (angry != null && !hostile(angry, player) && (!pitAllowed || !canPit(level, player))) angry = null;
        if (angry != null) {
            fightingEnderman = true;
            dropBed();
            stopBreaking();
            doing = "enderman";
            calmTicks = 0;
            // No armour and a stone sword lose to an enderman face to face. Two deep in the ground it can't reach
            // (a mob's reach doesn't go up or down), and its legs are still in reach of the sword.
            // A pit dug ahead of time close by: drop in, rather than dig with the enderman on us.
            if (pitAllowed && pitGroundY == null && pit != null && pitReady(level) && !perched(dragon) && pit.distSqr(ctx.playerFeet()) <= 4 * 4) {
                if (ctx.playerFeet().equals(pit)) {
                    pitTries = 0;
                    pitGroundY = pit.getY() + 2;
                } else {
                    doing = "enderman, to the pit";
                    unsneak();
                    lookDown(player);
                    // Three seconds to get in, else dig where we stand.
                    if (++pitTries > 60) {
                        pit = null;
                        pitTries = 0;
                        return Result.pause();
                    }
                    return walk(new GoalBlock(pit));
                }
            }
            Result pit = pitAllowed ? pitDefence(level, player, angry) : null;
            if (pit != null) return pit;
            // In the hole, or by a perched head (it swings and hits for ten): hit it when it comes, never chase it.
            boolean holdOn = (hole != null && ctx.playerFeet().equals(hole)) || (perched(dragon)
                    && dragon.head.distanceToSqr(player) < (PERCHED_HEAD_CLEAR + 2) * (PERCHED_HEAD_CLEAR + 2));
            if (holdOn) {
                combat.release();
                if (player.isWithinEntityInteractionRange(angry, -0.25D) && player.hasLineOfSight(angry)) {
                    selectSword(player);
                    // The middle of its body, under its eyes: looking at those would only anger the rest.
                    x.lookAt(angry.getBoundingBox().getCenter(), true);
                    if (player.getAttackStrengthScale(0.5F) >= 0.95F) {
                        ctx.minecraft().gameMode.attack(player, angry);
                        DihEntities.swing(player, InteractionHand.MAIN_HAND);
                    }
                }
                return Result.pause();
            }
            baritone.api.pathing.goals.Goal goal = combat.tick(angry);
            return goal == null ? Result.pause() : follow(goal);
        }
        if (fightingEnderman) {
            combat.release();
            fightingEnderman = false;
        }
        // Down in a pit: stay a few seconds after the enderman is gone (it may only be looking away), then on.
        if (pitGroundY != null) {
            if (++calmTicks < PIT_CALM_TICKS && inPit(player)) {
                doing = "in the pit";
                lookDown(player);
                return Result.pause();
            }
            pitGroundY = null;
        }

        // A fireball on its way: it was aimed where the player stands, so get away from there.
        if (dodgeTicks > 0) {
            dodgeTicks--;
            doing = "dodge";
            lookDown(player);
            return walk(new GoalRunAway(DODGE_DISTANCE, dodgeFrom));
        }
        if (fireballIncoming(level, player)) {
            unsneak();
            dodgeFrom = ctx.playerFeet();
            dodgeTicks = 60;
            dropBed();
            stopBreaking();
            lookDown(player);
            return walk(new GoalRunAway(DODGE_DISTANCE, dodgeFrom));
        }

        // A perched dragon roars for two seconds, then pours its flame out in front of its head: get clear first.
        if (dragon != null) {
            Object phase = dragon.getPhaseManager().getCurrentPhase().getPhase();
            if (phase != lastPhase) {
                lastPhase = phase;
                phaseStart = level.getGameTime();
                phaseTicks = 0;
                if (!perched(dragon)) flames = 0;
                else if (phase == net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase.SITTING_FLAMING) flames++;
            } else {
                // Game ticks, not ours: a client that can't keep up runs fewer ticks than the server, and the
                // server sets the clock right every second.
                phaseTicks = (int) Math.max(0, level.getGameTime() - phaseStart);
            }
            Vec3 flame = flameDue(dragon) && !inPit(player) ? flameCentre(dragon) : null;
            if (flame != null && horizontalDistanceSqr(flame, player.position()) < FLAME_CLEAR * FLAME_CLEAR) {
                // Set off what's placed, it's one click; only from where it was meant to go off, standing still.
                if (bed != null && player.onGround() && player.getDeltaMovement().horizontalDistanceSqr() < 1e-4) {
                    return detonate(dragon, player);
                }
                dropBed();
                unsneak();
                stopBreaking();
                lookDown(player);
                doing = "clear of the flame";
                if (flameEscape == null || horizontalDistanceSqr(flame, Vec3.atBottomCenterOf(flameEscape)) < FLAME_CLEAR * FLAME_CLEAR) {
                    flameEscape = escape(level, player, flame, FLAME_CLEAR);
                }
                Goal round = flameEscape == null ? null : roundTheBody(dragon, player, Vec3.atBottomCenterOf(flameEscape));
                // Not round by way of the flame's own ground.
                if (round instanceof GoalXZ step && horizontalDistanceSqr(flame, new Vec3(step.getX() + 0.5, 0, step.getZ() + 0.5))
                        < FLAME_CLEAR * FLAME_CLEAR) round = null;
                return walk(round != null ? round : flameEscape == null ? new GoalRunAway((int) FLAME_CLEAR + 2, BlockPos.containing(flame))
                        : new GoalXZ(flameEscape.getX(), flameEscape.getZ()));
            }
            if (flame == null) flameEscape = null;
        }

        // Beds left standing: back while the dragon is off and away, whatever the state.
        if (state != State.TO_ISLAND) {
            Result fetch = fetchStrayBed(level, dragon);
            if (fetch != null) return fetch;
        }

        switch (state) {
            case TO_ISLAND -> {
                BlockPos feet = ctx.playerFeet();
                if (podium == null || feet.distSqr(new BlockPos(0, feet.getY(), 0)) > 48 * 48) {
                    // Thrown through the air (wings, a blast): no path from there, so land first.
                    if (!player.onGround() && !player.isInWater()) return Result.pause();
                    if (calcFailed) return Result.failed("no way to the main End island from " + feet.toShortString());
                    lookDown(player);
                    return walk(new GoalXZ(0, POST_DISTANCE));
                }
                state = State.POST;
                return Result.pause();
            }
            case POST -> {
                BlockPos target = podium.relative(side, POST_DISTANCE);
                BlockPos feet = ctx.playerFeet();
                double dx = feet.getX() - target.getX();
                double dz = feet.getZ() - target.getZ();
                if (dx * dx + dz * dz <= 2.5 * 2.5 && player.onGround()) {
                    stand = feet;
                    hole = holeBeside(level, stand);
                    holeDug = hole != null && level.getBlockState(hole).isAir();
                    boolean dig = hasBed() && hole != null && !holeDug
                            && x.hasTool(new baritone.acquire.model.ToolReq("pickaxe", 1, true));
                    state = dig ? State.DIG : State.WAIT;
                    digTicks = 0;
                    return Result.pause();
                }
                // Perched with no hole made yet: no walk round a sitting dragon (its head turns after the player and
                // reaches some 8 blocks from the portal); keep off it and make the hole once it flies.
                if (perched(dragon)) return fight(dragon, player);
                if (calcFailed) {
                    // No way there just now (breath, a crater, the dragon in the way): try the next side.
                    if (++postFails > 8) return Result.failed("no way to the ground by the exit portal at " + target.toShortString());
                    side = side.getClockWise();
                    return Result.pause();
                }
                lookDown(player);
                return walk(new GoalXZ(target.getX(), target.getZ()));
            }
            case DIG -> {
                if (level.getBlockState(hole).isAir()) {
                    stopBreaking();
                    holeDug = true;
                    state = State.WAIT;
                    return Result.pause();
                }
                if (++digTicks > DIG_TICKS) {
                    stopBreaking();
                    hole = null;
                    state = State.WAIT;
                    return Result.pause();
                }
                return dig(hole);
            }
            case WAIT -> {
                BlockPos feet = ctx.playerFeet();
                boolean inHole = hole != null && feet.equals(hole);
                // Baritone fills gaps it walks over: a hole that got filled is dug again before the next perch.
                if (holeDug && !inHole && !level.getBlockState(hole).isAir()) holeDug = false;
                // Dragon breath lying on the spot (a fireball aimed at it, lasting half a minute): wait on another
                // side of the portal. A perch's flame is gone in ten seconds and the head turns to the hole anyway:
                // keep the hole then.
                if (!perched(dragon) && (breathOn(level, stand) || (hole != null && breathOn(level, hole)))) {
                    side = side.getClockWise();
                    stand = null;
                    pit = null;
                    hole = null;
                    holeDug = false;
                    dropBed();
                    unsneak();
                    state = State.POST;
                    doing = "new side " + side;
                    return Result.pause();
                }
                if (perched(dragon)) {
                    // Into the hole for the beds, once the flame's cloud is off it: the dragon turns its head to
                    // the player while it looks about, so the head comes over the hole.
                    boolean headOverHole = hole != null && horizontalDistanceSqr(dragon.head.position(), Vec3.atBottomCenterOf(hole)) < 2.5 * 2.5;
                    // Once the roar is under way the flame comes before the walk is done: wait for the next look round.
                    boolean roaring = dragon.getPhaseManager().getCurrentPhase().getPhase()
                            == net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase.SITTING_ATTACKING
                            && hole != null && Vec3.atBottomCenterOf(hole).distanceTo(player.position()) > 1.5;
                    if (hasBed() && holeDug && !inHole && bed == null && !breathOn(level, hole) && !headOverHole && !roaring
                            && !lastFlame(dragon)) {
                        doing = "to hole";
                        lookDown(player);
                        if (calcFailed) holeDug = false;
                        return walk(intoHole(dragon, player));
                    }
                    doing = "fight";
                    return fight(dragon, player);
                }
                dropBed();
                unsneak();
                doing = "wait";
                if (!feet.equals(stand)) {
                    // Out of the hole, or back from the sword or a dodge: to the stand again.
                    lookDown(player);
                    if (calcFailed) {
                        state = State.POST;
                        return Result.pause();
                    }
                    return walk(new GoalBlock(stand));
                }
                if (hole != null && !holeDug && hasBed()) {
                    state = State.DIG;
                    digTicks = 0;
                    return Result.pause();
                }
                // With the dragon well away, a pit ahead of time for endermen.
                if (dragon == null || dragon.distanceToSqr(player) > 40 * 40) {
                    if (pit == null) pit = pitBeside(level, stand);
                    if (pit != null && !pitReady(level)) {
                        BlockPos next = !level.getBlockState(pit.above()).isAir() ? pit.above() : pit;
                        doing = "digging the pit";
                        if (x.reachable(next).isEmpty()) {
                            pit = null;
                            return Result.pause();
                        }
                        return dig(next);
                    }
                }
                stopBreaking();
                if (dragon != null) safeLook(dragon.getBoundingBox().getCenter(), player);
                else lookDown(player);
                return Result.pause();
            }
        }
        return Result.pause();
    }

    /** The feet spot of a one-deep hole beside {@code stand}, toward the portal (or to a side); null if none fits. */
    private BlockPos holeBeside(Level level, BlockPos stand) {
        Direction toPortal = Direction.getApproximateNearest(podium.getX() - stand.getX(), 0, podium.getZ() - stand.getZ());
        for (Direction d : List.of(toPortal, toPortal.getClockWise(), toPortal.getCounterClockWise())) {
            BlockPos column = stand.relative(d);
            BlockPos feet = column.below();
            // Open above, one block to dig, a floor under it.
            if (!level.getBlockState(column).isAir() || !level.getBlockState(column.above()).isAir()) continue;
            if (!level.getBlockState(feet).isAir() && !level.getBlockState(feet).is(Blocks.END_STONE)) continue;
            if (!level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP)) continue;
            return feet;
        }
        return null;
    }

    /**
     * The feet spot of a two-deep pit beside {@code stand}, away from the portal (or to a side, not the hole):
     * end stone to dig, a floor under it. Null if none fits.
     */
    private BlockPos pitBeside(Level level, BlockPos stand) {
        Direction away = Direction.getApproximateNearest(stand.getX() - podium.getX(), 0, stand.getZ() - podium.getZ());
        for (Direction d : List.of(away, away.getClockWise(), away.getCounterClockWise())) {
            BlockPos top = stand.relative(d).below();
            BlockPos feet = top.below();
            if (top.equals(hole) || feet.equals(hole)) continue;
            if (!level.getBlockState(top.above()).isAir() || !level.getBlockState(top.above(2)).isAir()) continue;
            boolean diggable = (level.getBlockState(top).isAir() || level.getBlockState(top).is(Blocks.END_STONE))
                    && (level.getBlockState(feet).isAir() || level.getBlockState(feet).is(Blocks.END_STONE));
            if (!diggable || !level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP)) continue;
            return feet.immutable();
        }
        return null;
    }

    /** Whether the pit is dug out, both blocks. */
    private boolean pitReady(Level level) {
        return pit != null && level.getBlockState(pit).isAir() && level.getBlockState(pit.above()).isAir();
    }

    /** One tick of breaking {@code pos} with the pickaxe, from where the player stands. */
    private Result dig(BlockPos pos) {
        var rotation = x.reachable(pos);
        if (rotation.isEmpty()) {
            stopBreaking();
            // Out of reach: back to the stand beside it first.
            if (!ctx.playerFeet().equals(stand)) return walk(new GoalBlock(stand));
            hole = null;
            state = State.WAIT;
            return Result.pause();
        }
        x.look(rotation.get(), true);
        var trace = baritone.api.utils.RayTraceUtils.rayTraceTowards(ctx.player(), rotation.get(), x.reach());
        if (!(trace instanceof BlockHitResult hit) || !hit.getBlockPos().equals(pos)) return Result.pause();
        int slot = InventoryOps.toHotbar(ctx, stack -> stack.getItem().toString().endsWith("_pickaxe"));
        if (slot >= 0) ctx.player().getInventory().setSelectedSlot(slot);
        if (!breaking) {
            ctx.playerController().clickBlock(pos, hit.getDirection());
            breaking = true;
        } else {
            ctx.playerController().onPlayerDamageBlock(pos, hit.getDirection());
        }
        DihEntities.swing(ctx.player(), InteractionHand.MAIN_HAND);
        return Result.pause();
    }

    private void stopBreaking() {
        if (!breaking) return;
        ctx.playerController().resetBlockRemoving();
        breaking = false;
    }

    /**
     * The nearest spot on land that every breath cloud near stays clear of, even grown to its widest (a fireball's
     * cloud spreads to 7 blocks), with room to spare. Fleeing only the nearest cloud can walk into the next one.
     */
    private BlockPos escape(Level level, LocalPlayer player, Vec3 danger, double dangerReach) {
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        for (int distance = 6; distance <= 24; distance += 3) {
            for (int i = 0; i < 24; i++) {
                double angle = Math.PI * 2 * i / 24;
                int x = (int) Math.round(player.getX() + Math.cos(angle) * distance);
                int z = (int) Math.round(player.getZ() + Math.sin(angle) * distance);
                int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
                if (top <= level.getMinY() + 1 || Math.abs(top - player.getY()) > 4) continue; // void, a pillar or a pit
                BlockPos spot = new BlockPos(x, top, z);
                if (!level.getBlockState(spot.below()).is(Blocks.END_STONE)) continue;
                if (podium != null && spot.distSqr(new BlockPos(podium.getX(), top, podium.getZ())) < 5 * 5) continue;
                if (!clearOfBreath(level, spot)) continue;
                EnderDragon dragon = dragon(level);
                // A perched dragon's head swings round its body: never a spot in its reach, nor a way past it.
                boolean sitting = perched(dragon);
                if (sitting && horizontalDistanceSqr(dragon.position(), Vec3.atBottomCenterOf(spot)) < HEAD_SWING * HEAD_SWING) continue;
                if (sitting && inTakeoffPath(dragon, Vec3.atBottomCenterOf(spot))) continue;
                if (danger != null && horizontalDistanceSqr(danger, Vec3.atBottomCenterOf(spot)) < (dangerReach + 1) * (dangerReach + 1)) continue;
                // Short walks first, and none that cross a cloud on the way.
                double cost = distance + (crossesBreath(level, player.position(), Vec3.atBottomCenterOf(spot)) ? 20 : 0)
                        + (sitting && passes(player.position(), Vec3.atBottomCenterOf(spot), dragon.position(), HEAD_SWING - 2) ? 20 : 0)
                        + (danger != null && passes(player.position(), Vec3.atBottomCenterOf(spot), danger, dangerReach - 1) ? 20 : 0);
                if (cost < bestCost) {
                    bestCost = cost;
                    best = spot;
                }
            }
            if (best != null && bestCost < 20) return best;
        }
        return best;
    }

    /**
     * Whether the flame is about to start: late in the roar (the flame follows 40 ticks after it starts), or the
     * first ticks of the flame, before its cloud is there to see. A dragon that has roared turns no more.
     */
    private boolean flameDue(EnderDragon dragon) {
        var phase = dragon.getPhaseManager().getCurrentPhase().getPhase();
        return (phase == net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase.SITTING_ATTACKING
                && phaseTicks >= FLAME_WARNING)
                || (phase == net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase.SITTING_FLAMING
                && phaseTicks < 15);
    }

    /** The standing spot nearest the head that the flame's cloud, and any other, can't reach. */
    private BlockPos flameWaitSpot(Level level, EnderDragonPart head, Vec3 flame) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        int y = ctx.playerFeet().getY();
        for (int dx = -14; dx <= 14; dx++) {
            for (int dz = -14; dz <= 14; dz++) {
                int x = (int) Math.floor(head.getX()) + dx;
                int z = (int) Math.floor(head.getZ()) + dz;
                int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
                if (Math.abs(top - y) > 3) continue;
                BlockPos spot = new BlockPos(x, top, z);
                // Nearest the hole, to be back in it in the second and a half between this flame and the next roar;
                // with no hole, nearest the head, for the beds from the ground.
                Vec3 to = hole != null && holeDug ? Vec3.atBottomCenterOf(hole) : head.position();
                double d = horizontalDistanceSqr(to, Vec3.atBottomCenterOf(spot));
                if (d >= bestDistance || !waitable(level, spot, flame)) continue;
                bestDistance = d;
                best = spot;
            }
        }
        return best;
    }

    /** End stone to stand on, off the portal, and out of reach of the flame's cloud and every other at their widest. */
    private boolean waitable(Level level, BlockPos spot, Vec3 flame) {
        EnderDragon dragon = dragon(level);
        if (!level.getBlockState(spot.below()).is(Blocks.END_STONE)) return false;
        if (!level.getBlockState(spot).isAir() || !level.getBlockState(spot.above()).isAir()) return false;
        if (podium != null && spot.distSqr(new BlockPos(podium.getX(), spot.getY(), podium.getZ())) < 4 * 4) return false;
        Vec3 at = Vec3.atBottomCenterOf(spot);
        if (horizontalDistanceSqr(flame, at) < FLAME_CLEAR * FLAME_CLEAR) return false;
        // From the third flame the perch can end with it: taking off, the wings throw what is near the body high.
        // The head swings round the body as the dragon looks about, out to some 6.5 blocks: past its reach.
        if (dragon != null && horizontalDistanceSqr(dragon.position(), at) < HEAD_SWING * HEAD_SWING) return false;
        // Any perch can end at once (a quarter of its health taken, nobody in sight): past the wings, and out of
        // the way it will fly off.
        if (dragon != null && horizontalDistanceSqr(dragon.position(), at) < WING_CLEAR * WING_CLEAR) return false;
        if (inTakeoffPath(dragon, at)) return false;
        for (AreaEffectCloud cloud : level.getEntitiesOfClass(AreaEffectCloud.class, new AABB(spot).inflate(12))) {
            double reach = Math.max(7, cloud.getRadius()) + 1.5;
            if (horizontalDistanceSqr(cloud.position(), at) < reach * reach) return false;
        }
        return true;
    }

    /**
     * A spot out of a taking-off dragon's way: to the side of the line it faces along, on the side the player is
     * already, past the reach of its wings.
     */
    private static Vec3 asideOf(EnderDragon dragon, LocalPlayer player) {
        double fx = dragon.head.getX() - dragon.getX();
        double fz = dragon.head.getZ() - dragon.getZ();
        double fl = Math.sqrt(fx * fx + fz * fz);
        if (fl < 1e-3) {
            fx = 1;
            fz = 0;
            fl = 1;
        }
        fx /= fl;
        fz /= fl;
        double px = player.getX() - dragon.getX();
        double pz = player.getZ() - dragon.getZ();
        double along = px * fx + pz * fz;
        double lx = px - fx * along;
        double lz = pz - fz * along;
        double ll = Math.sqrt(lx * lx + lz * lz);
        if (ll < 0.5) {
            lx = -fz;
            lz = fx;
            ll = 1;
        }
        double side = Math.max(WING_CLEAR + 4, ll);
        double keep = Math.max(-6, Math.min(6, along));
        return new Vec3(dragon.getX() + fx * keep + lx / ll * side, player.getY(), dragon.getZ() + fz * keep + lz / ll * side);
    }

    /** Where the flame's cloud goes: on the ground two and a half blocks out in front of the head. */
    private static Vec3 flameCentre(EnderDragon dragon) {
        double dx = dragon.head.getX() - dragon.getX();
        double dz = dragon.head.getZ() - dragon.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1e-3) return dragon.head.position();
        return new Vec3(dragon.head.getX() + dx / length * 2.5, dragon.head.getY(), dragon.head.getZ() + dz / length * 2.5);
    }

    private static double horizontalDistanceSqr(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return dx * dx + dz * dz;
    }

    /**
     * With the dragon perched, the way to {@code to} round its body rather than across it: a step along the ring
     * past the head's swing, toward {@code to}. Null when the straight walk keeps clear (or the player is inside the
     * swing already, where only out is right).
     */
    private static Goal roundTheBody(EnderDragon dragon, LocalPlayer player, Vec3 to) {
        if (!perched(dragon)) return null;
        Vec3 body = dragon.position();
        double pr = Math.sqrt(horizontalDistanceSqr(body, player.position()));
        if (pr < HEAD_SWING - 1 || !passes(player.position(), to, body, HEAD_SWING - 0.5)) return null;
        double pa = Math.atan2(player.getZ() - body.z, player.getX() - body.x);
        double ta = Math.atan2(to.z - body.z, to.x - body.x);
        double turn = Math.atan2(Math.sin(ta - pa), Math.cos(ta - pa));
        double a = pa + Math.copySign(Math.min(Math.abs(turn), Math.toRadians(35)), turn);
        double r = Math.max(HEAD_SWING + 1.5, pr);
        return new GoalXZ((int) Math.round(body.x + Math.cos(a) * r), (int) Math.round(body.z + Math.sin(a) * r));
    }

    /**
     * The way into the hole round a perched dragon: out round the ring to behind the hole, then straight in toward
     * the body, so only the last steps are in the head's swing.
     */
    private Goal intoHole(EnderDragon dragon, LocalPlayer player) {
        Vec3 in = Vec3.atBottomCenterOf(hole);
        Vec3 body = dragon.position();
        double hx = in.x - body.x, hz = in.z - body.z;
        double hl = Math.sqrt(hx * hx + hz * hz);
        if (hl < 1e-3) return new GoalBlock(hole);
        Vec3 behind = new Vec3(body.x + hx / hl * (HEAD_SWING + 1.5), in.y, body.z + hz / hl * (HEAD_SWING + 1.5));
        // Off the line from the body out through the hole: to behind it first.
        double px = player.getX() - body.x, pz = player.getZ() - body.z;
        double along = (px * hx + pz * hz) / hl;
        double across = Math.abs(px * hz - pz * hx) / hl;
        if (across > 1.5 || along < hl - 0.5) {
            if (horizontalDistanceSqr(player.position(), behind) < 1.5 * 1.5) return new GoalBlock(hole);
            Goal round = roundTheBody(dragon, player, behind);
            return round != null ? round : new GoalXZ((int) Math.floor(behind.x), (int) Math.floor(behind.z));
        }
        return new GoalBlock(hole);
    }

    /** The perch's fourth flame, after which the dragon takes off. */
    private boolean lastFlame(EnderDragon dragon) {
        return flames >= 4 && breathing(dragon);
    }

    /**
     * Whether {@code at} lies in the band a perched dragon sweeps as it lifts off along its head: ahead of its body
     * (or level with it), within 30, and nearer the line of flight than its wings reach to the side, with room.
     */
    private static boolean inTakeoffPath(EnderDragon dragon, Vec3 at) {
        if (!perched(dragon)) return false;
        double fx = dragon.head.getX() - dragon.getX();
        double fz = dragon.head.getZ() - dragon.getZ();
        double fl = Math.sqrt(fx * fx + fz * fz);
        if (fl < 1e-3) return false;
        fx /= fl;
        fz /= fl;
        double sx = at.x - dragon.getX();
        double sz = at.z - dragon.getZ();
        double along = sx * fx + sz * fz;
        double aside = Math.abs(sx * fz - sz * fx);
        return along > -6 && along < 30 && aside < WING_CLEAR + 3;
    }

    /** A spot {@code distance} out from the dragon's body, straight past the player. */
    private static Goal outFromBody(EnderDragon dragon, LocalPlayer player, double distance) {
        double dx = player.getX() - dragon.getX();
        double dz = player.getZ() - dragon.getZ();
        double l = Math.sqrt(dx * dx + dz * dz);
        if (l < 1e-3) {
            dx = 1;
            dz = 0;
            l = 1;
        }
        return new GoalXZ((int) Math.round(dragon.getX() + dx / l * distance), (int) Math.round(dragon.getZ() + dz / l * distance));
    }

    /** Whether the straight way from {@code from} to {@code to} comes within {@code r} of {@code point}, flat. */
    private static boolean passes(Vec3 from, Vec3 to, Vec3 point, double r) {
        double ax = to.x - from.x, az = to.z - from.z;
        double len = ax * ax + az * az;
        double t = len < 1e-6 ? 0 : Math.max(0, Math.min(1, ((point.x - from.x) * ax + (point.z - from.z) * az) / len));
        double cx = from.x + ax * t - point.x, cz = from.z + az * t - point.z;
        return cx * cx + cz * cz <= r * r;
    }

    /** Whether every breath cloud near stays out of reach of {@code pos}, grown to its widest. */
    private static boolean clearOfBreath(Level level, BlockPos pos) {
        Vec3 at = Vec3.atBottomCenterOf(pos);
        for (AreaEffectCloud cloud : level.getEntitiesOfClass(AreaEffectCloud.class, new AABB(pos).inflate(20))) {
            double reach = Math.max(7, cloud.getRadius()) + BREATH_DISTANCE;
            double dx = cloud.getX() - at.x;
            double dz = cloud.getZ() - at.z;
            if (dx * dx + dz * dz <= reach * reach) return false;
        }
        return true;
    }

    /** Whether the straight walk from {@code from} to {@code to} passes through a breath cloud as it is now. */
    private static boolean crossesBreath(Level level, Vec3 from, Vec3 to) {
        for (AreaEffectCloud cloud : level.getEntitiesOfClass(AreaEffectCloud.class, new AABB(from, to).inflate(10))) {
            double r = cloud.getRadius() + 1;
            double ax = to.x - from.x, az = to.z - from.z;
            double len = ax * ax + az * az;
            double t = len < 1e-6 ? 0 : Math.max(0, Math.min(1, ((cloud.getX() - from.x) * ax + (cloud.getZ() - from.z) * az) / len));
            double cx = from.x + ax * t - cloud.getX(), cz = from.z + az * t - cloud.getZ();
            if (cx * cx + cz * cz <= r * r) return true;
        }
        return false;
    }

    /** A dragon fireball within {@link #FIREBALL_DISTANCE}, flying at the player. */
    private static boolean fireballIncoming(Level level, LocalPlayer player) {
        for (Entity e : level.getEntitiesOfClass(net.minecraft.world.entity.projectile.hurtingprojectile.DragonFireball.class,
                player.getBoundingBox().inflate(FIREBALL_DISTANCE))) {
            Vec3 velocity = e.getDeltaMovement();
            Vec3 toPlayer = player.position().subtract(e.position());
            if (velocity.lengthSqr() < 1e-6 || toPlayer.lengthSqr() < 1e-6) return true;
            if (velocity.normalize().dot(toPlayer.normalize()) > 0.8) return true;
        }
        return false;
    }

    /** One tick of the perch: a bed if one is safe, else the sword (out of the way while it breathes fire). */
    private Result fight(EnderDragon dragon, LocalPlayer player) {
        EnderDragonPart head = dragon.head;
        boolean inHole = hole != null && ctx.playerFeet().equals(hole);
        // The fourth flame ends the perch: the dragon lifts off along its head, the wings throwing what is near.
        // Out of the hole for a spot past them and out of its way before then.
        if ((hasBed() || !strayBeds.isEmpty()) && (inHole || !holeDug || !hasBed()) && !lastFlame(dragon)) {
            boolean still = player.onGround() && player.getDeltaMovement().horizontalDistanceSqr() < 1e-4
                    && (!sneaking || player.isCrouching());
            if (bed != null) return still ? detonate(dragon, player) : Result.pause();
            // A bed left standing in reach, its blast safe and near the head: set that one off, it's one click.
            BlockPos stray = usableStray(player, head);
            if (stray != null) {
                strayBeds.remove(stray);
                bed = stray;
                bedTicks = 0;
                doing = "stray bed";
                return still ? detonate(dragon, player) : Result.pause();
            }
            // Look for a spot first and settle only for one: stopping every tick to look makes the walk in crawl.
            BedSpot spot = hasBed() ? bestBedSpot(player, head) : null;
            if (spot != null) {
                // Crouched in the hole the blast sees less of the player; settle before any bed goes off.
                if (inHole && emptyHandSlot(player) >= 0) sneak();
                if (!still || (sneaking && !player.isCrouching())) return Result.pause();
                doing = "bed";
                return placeBed(spot, player);
            }
            // Beds left but none safe from here: stay down and wait for the head to come round, rather than the sword.
            if (inHole) {
                if (dragon != null) safeLook(head.getBoundingBox().getCenter(), player);
                return Result.pause();
            }
        }
        unsneak();
        if (breathing(dragon)) {
            // The flame lies in front of the head: wait as near the head as its cloud allows, grown to its widest,
            // to be in reach of a bed spot quickly when it stops (the next roar leaves two seconds or so).
            doing = "wait out the flame";
            Vec3 flame = flameCentre(dragon);
            if (flameWait == null || !waitable(ctx.world(), flameWait, flame)) flameWait = flameWaitSpot(ctx.world(), head, flame);
            if (flameWait != null && !ctx.playerFeet().equals(flameWait)) {
                lookDown(player);
                Goal round = roundTheBody(dragon, player, Vec3.atBottomCenterOf(flameWait));
                return walk(round != null ? round : new GoalBlock(flameWait));
            }
            if (flameWait == null && horizontalDistanceSqr(flame, player.position()) < FLAME_CLEAR * FLAME_CLEAR) {
                lookDown(player);
                return walk(new GoalRunAway((int) FLAME_CLEAR + 1, BlockPos.containing(flame)));
            }
            safeLook(head.getBoundingBox().getCenter(), player);
            return Result.pause();
        }
        flameWait = null;
        // Beds still about (in hand, or standing to fetch between perches): no sword yet.
        if (hasBed() || !strayBeds.isEmpty()) {
            // Beds left: they do the damage, from the hole. Out of it, keep off the head, which swings about as the
            // dragon looks round and hits for ten.
            doing = "off the head";
            boolean nearBody = horizontalDistanceSqr(dragon.position(), player.position()) < HEAD_SWING * HEAD_SWING;
            if (nearBody || head.distanceToSqr(player) < PERCHED_HEAD_CLEAR * PERCHED_HEAD_CLEAR) {
                lookDown(player);
                // Straight out from the body: running from the head alone can run in past the body.
                return walk(outFromBody(dragon, player, HEAD_SWING + (nearBody ? 2 : 4)));
            }
            safeLook(head.getBoundingBox().getCenter(), player);
            return Result.pause();
        }
        doing = "sword";
        return strike(head, player);
    }

    /** A hotbar slot with nothing in it, when the offhand is empty too; else -1. */
    private static int emptyHandSlot(LocalPlayer player) {
        if (!player.getOffhandItem().isEmpty()) return -1;
        for (int i = 0; i < 9; i++) if (player.getInventory().getItem(i).isEmpty()) return i;
        return -1;
    }

    private void sneak() {
        x.baritone.getInputOverrideHandler().setInputForceState(baritone.api.utils.input.Input.SNEAK, true);
        sneaking = true;
    }

    private void unsneak() {
        if (!sneaking) return;
        x.baritone.getInputOverrideHandler().setInputForceState(baritone.api.utils.input.Input.SNEAK, false);
        sneaking = false;
    }

    private static boolean breathing(EnderDragon dragon) {
        var phase = dragon.getPhaseManager().getCurrentPhase().getPhase();
        return phase == net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase.SITTING_FLAMING;
    }

    private float lastHealth = -1;
    /** For the trace: endermen seen creepy, and when each was last looked in the eyes. */
    private final java.util.Set<Integer> creepySeen = new java.util.HashSet<>();
    private final java.util.Map<Integer, Integer> staredAt = new java.util.HashMap<>();

    /** Each enderman that turns creepy near, with what the player was doing and whether it was looked at lately. */
    private void traceAnger(Level level, LocalPlayer player) {
        Vec3 view = player.getViewVector(1.0F);
        for (EnderMan e : level.getEntitiesOfClass(EnderMan.class, player.getBoundingBox().inflate(24))) {
            Vec3 toEyes = new Vec3(e.getX() - player.getX(), e.getEyeY() - player.getEyeY(), e.getZ() - player.getZ());
            double distance = toEyes.length();
            if (distance > 1e-3 && view.dot(toEyes.scale(1 / distance)) > 1 - 0.025 / distance && player.hasLineOfSight(e)) {
                staredAt.put(e.getId(), player.tickCount);
            }
            if (e.isCreepy() && creepySeen.add(e.getId())) {
                Integer last = staredAt.get(e.getId());
                System.out.println(String.format("[DragonRunner] enderman %d creepy at %.1f, doing %s, pitch %.0f, looked at %s",
                        e.getId(), distance, doing, player.getXRot(), last == null ? "never" : (player.tickCount - last) + " ticks ago"));
            } else if (!e.isCreepy()) {
                creepySeen.remove(e.getId());
            }
        }
    }
    /** The feet height of the ground a pit is dug down from, while one is in use against an enderman. */
    private Integer pitGroundY;
    private int calmTicks;
    /** The enderman that last hit the player, and when (the player's tickCount). */
    private int hitById = -1;
    private int hitAt = Integer.MIN_VALUE / 2;
    private float healthSeen = -1;

    /** Notes the enderman behind a hurt, if one was. */
    private void noteHurt(LocalPlayer player) {
        float now = health(player);
        if (healthSeen >= 0 && now < healthSeen - 0.01f) {
            var source = player.getLastDamageSource();
            if (source != null && source.getEntity() instanceof EnderMan e) {
                hitById = e.getId();
                hitAt = player.tickCount;
            }
        }
        healthSeen = now;
    }

    /** Every hurt on standard out, with what did it and the endermen about: a death between traces says nothing. */
    private void traceHurt(Level level, LocalPlayer player) {
        float now = health(player);
        if (lastHealth >= 0 && now < lastHealth - 0.01f) {
            var source = player.getLastDamageSource();
            StringBuilder endermen = new StringBuilder();
            for (EnderMan e : level.getEntitiesOfClass(EnderMan.class, player.getBoundingBox().inflate(16))) {
                endermen.append(String.format(" %.1f%s", Math.sqrt(e.distanceToSqr(player)), e.isCreepy() ? "!" : ""));
            }
            System.out.println("[DragonRunner] hurt " + Math.round((lastHealth - now) * 10) / 10f + " to " + Math.round(now)
                    + " by " + (source == null ? "?" : source.getMsgId() + (source.getEntity() == null ? ""
                    : "/" + source.getEntity().getType().toShortString())) + " doing " + doing + " at "
                    + ctx.playerFeet().toShortString() + " endermen" + (endermen.length() == 0 ? " none" : endermen));
        }
        lastHealth = now;
    }

    private void trace(EnderDragon dragon, LocalPlayer player) {
        String phase = dragon == null ? "none" : dragon.getPhaseManager().getCurrentPhase().getPhase().toString();
        String head = dragon == null ? "-" : String.format("%.1f %.1f %.1f (%.1f away)", dragon.head.getX(), dragon.head.getY(),
                dragon.head.getZ(), Math.sqrt(dragon.head.distanceToSqr(player)));
        System.out.println("[DragonRunner] " + state + " (" + doing + ") feet " + ctx.playerFeet().toShortString()
                + (stand == null ? "" : " stand " + stand.toShortString()) + (hole == null ? "" : " hole " + hole.toShortString()
                + (holeDug ? " dug" : "")) + " health "
                + Math.round(health(player)) + " dragon " + phase + " " + (dragon == null ? "" : Math.round(dragon.getHealth()))
                + " head " + head + " flames " + flames + " beds " + beds + " hits " + hits + " held " + bedCount() + " stray " + strayBeds.size() + (noBed.isEmpty() ? "" : " nobed: " + noBed));
    }

    /** Swings at the dragon's head when in reach and the sword is ready; walks under it otherwise. */
    private Result strike(EnderDragonPart head, LocalPlayer player) {
        if (health(player) < SWORD_HEALTH) {
            // Too hurt to stand by the head: keep off and let the health come back (food, regeneration).
            doing = "healing";
            if (head.distanceToSqr(player) < 10 * 10) {
                lookDown(player);
                return walk(new GoalRunAway(10, head.blockPosition()));
            }
            safeLook(head.getBoundingBox().getCenter(), player);
            return Result.pause();
        }
        if (player.isWithinEntityInteractionRange(head, -0.25D)) {
            selectSword(player);
            if (!safeLook(head.getBoundingBox().getCenter(), player)) return Result.pause();
            if (player.getAttackStrengthScale(0.5F) >= 0.95F) {
                ctx.minecraft().gameMode.attack(player, head);
                DihEntities.swing(player, InteractionHand.MAIN_HAND);
                hits++;
            }
            return Result.pause();
        }
        BlockPos under = BlockPos.containing(head.getX(), ctx.playerFeet().getY(), head.getZ());
        lookDown(player);
        return follow(new GoalNear(under, 2));
    }

    private Result placeBed(BedSpot spot, LocalPlayer player) {
        int slot = InventoryOps.toHotbar(ctx, stack -> stack.getItem() instanceof BedItem);
        if (slot < 0) return Result.pause();
        player.getInventory().setSelectedSlot(slot);
        BlockPos support = spot.foot().below();
        Vec3 top = Vec3.atCenterOf(support).add(0, 0.5, 0);
        x.lookAt(top, true);
        // The bed's head goes the way the player faces at the click; the turn takes a tick or more, and a bed
        // turned the other way puts its blast at the player.
        Direction want = Direction.getApproximateNearest(spot.head().getX() - spot.foot().getX(), 0, spot.head().getZ() - spot.foot().getZ());
        if (player.getDirection() != want) return Result.pause();
        if (use(new BlockHitResult(top, Direction.UP, support, false), InteractionHand.MAIN_HAND)) {
            bed = spot.foot();
            if (trace()) System.out.println("[DragonRunner] placed a bed at " + bed.toShortString() + ", " + bedCount() + " in hand");
            bedTicks = 0;
        }
        return Result.pause();
    }

    /** A bed left standing within reach whose blast is safe and lands near the head; null if none. */
    private BlockPos usableStray(LocalPlayer player, EnderDragonPart head) {
        Level level = ctx.world();
        Vec3 headCentre = head.getBoundingBox().getCenter();
        for (BlockPos pos : strayBeds) {
            BlockState state = level.getBlockState(pos);
            if (!(state.getBlock() instanceof BedBlock)) continue;
            if (player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) > x.reach() - 0.3) continue;
            BlockPos headPos = state.getValue(BedBlock.PART) == net.minecraft.world.level.block.state.properties.BedPart.HEAD
                    ? pos : pos.relative(BedBlock.getConnectedDirection(state));
            Vec3 blast = Vec3.atCenterOf(headPos);
            if (blast.distanceTo(headCentre) > BED_TO_HEAD) continue;
            BlockPos other = headPos.equals(pos) ? pos.relative(BedBlock.getConnectedDirection(state)) : headPos;
            if (!safeBlast(blastDamage(player, blast, Set.of(pos, other)), health(player))) continue;
            return pos;
        }
        return null;
    }

    /** Forgets the bed placed, keeping it in mind to fetch back if it is still standing. */
    private void dropBed() {
        if (bed != null) {
            strayBeds.add(bed);
            if (trace()) System.out.println("[DragonRunner] left the bed at " + bed.toShortString() + " doing " + doing);
        }
        bed = null;
    }

    /**
     * Fetches back a bed left standing, while the dragon is off its perch and well away: one tick of breaking it,
     * then a walk over where it stood for the dropped item. Null when there is none to fetch.
     */
    private Result fetchStrayBed(Level level, EnderDragon dragon) {
        if (dragon != null && (perched(dragon) || dragon.distanceToSqr(ctx.player()) < 24 * 24)) {
            stopBreaking();
            return null;
        }
        if (fetching == null) {
            var it = strayBeds.iterator();
            while (it.hasNext() && fetching == null) {
                BlockPos pos = it.next();
                it.remove();
                if (level.getBlockState(pos).getBlock() instanceof BedBlock && !breathOn(level, pos)) {
                    fetching = pos;
                    fetchTicks = 0;
                }
            }
            if (fetching == null) return null;
        }
        if (++fetchTicks > 400) {
            stopBreaking();
            fetching = null;
            return null;
        }
        doing = "fetching a bed";
        if (level.getBlockState(fetching).getBlock() instanceof BedBlock) {
            var rotation = x.reachable(fetching);
            if (rotation.isEmpty()) {
                stopBreaking();
                lookDown(ctx.player());
                return walk(new GoalNear(fetching, 2));
            }
            x.look(rotation.get(), true);
            var trace = baritone.api.utils.RayTraceUtils.rayTraceTowards(ctx.player(), rotation.get(), x.reach());
            if (!(trace instanceof BlockHitResult hit)) return Result.pause();
            if (!breaking) {
                ctx.playerController().clickBlock(hit.getBlockPos(), hit.getDirection());
                breaking = true;
            } else {
                ctx.playerController().onPlayerDamageBlock(hit.getBlockPos(), hit.getDirection());
            }
            DihEntities.swing(ctx.player(), InteractionHand.MAIN_HAND);
            return Result.pause();
        }
        stopBreaking();
        // Broken: the item lies about where it stood.
        var items = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(fetching).inflate(4),
                e -> e.getItem().getItem() instanceof BedItem);
        if (items.isEmpty()) {
            fetching = null;
            return null;
        }
        lookDown(ctx.player());
        return walk(new GoalBlock(items.get(0).blockPosition()));
    }

    /** Clicks the bed placed a tick ago, if it is still safe to; drops it from mind if it never appeared. */
    private Result detonate(EnderDragon dragon, LocalPlayer player) {
        Level level = ctx.world();
        BlockState state = level.getBlockState(bed);
        if (!(state.getBlock() instanceof BedBlock)) {
            if (++bedTicks > 30) {
                doing = "bed never there";
                dropBed();
            }
            return Result.pause();
        }
        BlockPos headPos = state.getValue(BedBlock.PART) == net.minecraft.world.level.block.state.properties.BedPart.HEAD
                ? bed : bed.relative(BedBlock.getConnectedDirection(state));
        Vec3 blast = Vec3.atCenterOf(headPos);
        float damage = blastDamage(player, blast, Set.of(bed, headPos));
        if (!safeBlast(damage, health(player))) {
            // The player moved or the bed came out another way: leave it for later.
            doing = "bed blast " + Math.round(damage) + " of " + Math.round(health(player));
            dropBed();
            return Result.pause();
        }
        x.lookAt(Vec3.atCenterOf(bed), true);
        java.util.Optional<BlockHitResult> hit = aim(bed);
        if (hit.isEmpty()) {
            // The turn to it is smoothed over a few ticks, more on a slow client; a low bed seen from the hole may
            // never come under the crosshair at all. In reach, the server takes a click on it all the same.
            if (++bedTicks > 8 && player.getEyePosition().distanceTo(Vec3.atCenterOf(bed)) < x.reach() - 0.3) {
                hit = java.util.Optional.of(new BlockHitResult(Vec3.atCenterOf(bed).add(0, 0.06, 0), Direction.UP, bed, false));
            } else {
                if (bedTicks > 30) {
                    doing = "bed out of aim";
                    dropBed();
                }
                return Result.pause();
            }
        }
        // A sneaking click with an item in hand would place it instead of using the bed: crouched, the hand is empty.
        if (sneaking) {
            int empty = emptyHandSlot(player);
            if (empty < 0) {
                unsneak();
                return Result.pause();
            }
            player.getInventory().setSelectedSlot(empty);
        }
        healthBefore = health(player);
        if (use(hit.get(), InteractionHand.MAIN_HAND)) {
            predicted = damage;
            sinceBlast = 0;
            beds++;
            x.logDirect("Bed " + beds + " set off under the dragon (" + Math.round(dragon.getHealth()) + " health left).");
            // Gone, though the client may show it a few ticks more until the server's word comes: not a bed to
            // click again.
            strayBeds.remove(bed);
            bed = null;
            return Result.pause();
        }
        dropBed();
        return Result.pause();
    }

    private record BedSpot(BlockPos foot, BlockPos head, double toHead, float damage) {
    }

    /**
     * The bed placement within reach that puts its blast nearest the dragon's head while keeping the player's
     * worst-case damage under its health less {@link #BLAST_MARGIN}; null when there is none.
     */
    private BedSpot bestBedSpot(LocalPlayer player, EnderDragonPart head) {
        Level level = ctx.world();
        BlockPos feet = ctx.playerFeet();
        Vec3 eye = player.getEyePosition();
        Vec3 headCentre = head.getBoundingBox().getCenter();
        float health = health(player);
        BedSpot best = null;
        int reachable = 0;
        int nearHead = 0;
        float safest = Float.MAX_VALUE;
        for (int dy = -1; dy <= 2; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    BlockPos foot = feet.offset(dx, dy, dz);
                    Vec3 top = Vec3.atCenterOf(foot.below()).add(0, 0.5, 0);
                    if (eye.distanceTo(top) > x.reach() - 0.3) continue;
                    // The bed's head goes the way the player faces when placing it: from the eye toward the click.
                    Direction facing = Direction.fromYRot(Math.toDegrees(Math.atan2(-(top.x - eye.x), top.z - eye.z)));
                    BlockPos headPos = foot.relative(facing);
                    if (!placeable(level, foot) || !placeable(level, headPos)) continue;
                    if (player.getBoundingBox().intersects(new AABB(foot)) || player.getBoundingBox().intersects(new AABB(headPos))) continue;
                    reachable++;
                    Vec3 blast = Vec3.atCenterOf(headPos);
                    double toHead = blast.distanceTo(headCentre);
                    if (toHead > BED_TO_HEAD || (best != null && toHead >= best.toHead())) continue;
                    nearHead++;
                    float damage = blastDamage(player, blast, Set.of(foot, headPos));
                    safest = Math.min(safest, damage);
                    if (!safeBlast(damage, health)) continue;
                    best = new BedSpot(foot, headPos, toHead, damage);
                }
            }
        }
        noBed = best != null ? "" : reachable == 0 ? "no spot in reach" : nearHead == 0 ? "none of " + reachable
                + " spots near the head" : "safest blast " + Math.round(safest) + " of " + Math.round(health) + " health";
        return best;
    }

    /** Whether a blast doing {@code damage} keeps both the margin for a wrong guess and enough health after it. */
    private static boolean safeBlast(float damage, float health) {
        return damage < health - BLAST_MARGIN && health - damage >= AFTER_BLAST;
    }

    private static boolean placeable(Level level, BlockPos pos) {
        return level.getBlockState(pos).canBeReplaced() && level.getFluidState(pos).isEmpty()
                && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP);
    }

    /**
     * The damage a bed blast at {@code blast} would do to the player, as the game works it out: the distance from
     * the player's feet over the blast's reach, times the share of the player the blast can see (the bed's own two
     * blocks are gone by then), scaled for the difficulty. Armour is left out, so this is the worst case.
     */
    float blastDamage(LocalPlayer player, Vec3 blast, Set<BlockPos> gone) {
        double radius = BED_POWER * 2;
        double distance = Math.sqrt(player.distanceToSqr(blast)) / radius;
        if (distance > 1) return 0;
        double impact = (1 - distance) * seenPercent(ctx.world(), blast, player, gone);
        float damage = (float) ((impact * impact + impact) / 2 * 7 * radius + 1);
        Difficulty difficulty = ctx.world().getDifficulty();
        return switch (difficulty) {
            case PEACEFUL -> 0;
            case EASY -> Math.min(damage / 2 + 1, damage);
            case NORMAL -> damage;
            case HARD -> damage * 1.5F;
        };
    }

    /** The game's explosion exposure: the share of points over the entity's box with a clear line to the blast. */
    static float seenPercent(Level level, Vec3 blast, Entity entity, Set<BlockPos> gone) {
        AABB box = entity.getBoundingBox();
        double sx = 1.0 / ((box.maxX - box.minX) * 2.0 + 1.0);
        double sy = 1.0 / ((box.maxY - box.minY) * 2.0 + 1.0);
        double sz = 1.0 / ((box.maxZ - box.minZ) * 2.0 + 1.0);
        double ox = (1.0 - Math.floor(1.0 / sx) * sx) / 2.0;
        double oz = (1.0 - Math.floor(1.0 / sz) * sz) / 2.0;
        if (sx < 0 || sy < 0 || sz < 0) return 0;
        CollisionContext collision = CollisionContext.of(entity);
        int clear = 0;
        int total = 0;
        for (double fx = 0; fx <= 1; fx += sx) {
            for (double fy = 0; fy <= 1; fy += sy) {
                for (double fz = 0; fz <= 1; fz += sz) {
                    Vec3 from = new Vec3(Mth.lerp(fx, box.minX, box.maxX) + ox, Mth.lerp(fy, box.minY, box.maxY),
                            Mth.lerp(fz, box.minZ, box.maxZ) + oz);
                    Boolean blocked = BlockGetter.traverseBlocks(from, blast, level, (l, pos) -> {
                        if (gone.contains(pos)) return null;
                        BlockState state = l.getBlockState(pos);
                        VoxelShape shape = state.getCollisionShape(l, pos, collision);
                        return shape.clip(from, blast, pos) != null ? Boolean.TRUE : null;
                    }, l -> Boolean.FALSE);
                    if (!blocked) clear++;
                    total++;
                }
            }
        }
        return total == 0 ? 0 : (float) clear / total;
    }

    // ---------------------------------------------------------------- endermen

    /** Pitches the view down (keeping the heading) so walking never stares an enderman in the eyes. */
    private void lookDown(LocalPlayer player) {
        x.look(new Rotation(player.getYRot(), SAFE_PITCH), false);
    }

    /**
     * Looks at {@code point} unless that line passes near an enderman's eyes; then looks down instead. False when it
     * had to look away.
     */
    private boolean safeLook(Vec3 point, LocalPlayer player) {
        Rotation rotation = RotationUtils.calcRotationFromVec3d(ctx.playerHead(), point, ctx.playerRotations());
        if (staresAtEnderman(ctx.world(), player, rotation)) {
            lookDown(player);
            return false;
        }
        x.look(rotation, false);
        return true;
    }

    /**
     * Whether looking along {@code rotation} would meet an enderman's eyes: the game's own test (the view within
     * 0.025 / distance of the line to its eyes, in plain sight), with a margin.
     */
    static boolean staresAtEnderman(Level level, LocalPlayer player, Rotation rotation) {
        Vec3 view = Vec3.directionFromRotation(rotation.getPitch(), rotation.getYaw());
        for (EnderMan enderman : level.getEntitiesOfClass(EnderMan.class, player.getBoundingBox().inflate(64))) {
            Vec3 toEyes = new Vec3(enderman.getX() - player.getX(), enderman.getEyeY() - player.getEyeY(),
                    enderman.getZ() - player.getZ());
            double distance = toEyes.length();
            if (distance < 1e-3) return true;
            double dot = view.dot(toEyes.scale(1 / distance));
            if (dot > 1 - STARE_MARGIN * 0.025 / distance && player.hasLineOfSight(enderman)) return true;
        }
        return false;
    }

    /**
     * One tick of the pit defence: dig down to two below the ground (straight down, end stone only, a floor under it),
     * then hit the enderman's legs whenever they are in reach. Null when no pit can be dug here.
     */
    private Result pitDefence(Level level, LocalPlayer player, EnderMan angry) {
        BlockPos feet = ctx.playerFeet();
        if (pitGroundY == null) {
            // From the bed hole, the ground is a block up.
            pitGroundY = hole != null && feet.equals(hole) ? feet.getY() + 1 : feet.getY();
        }
        int depth = pitGroundY - feet.getY();
        EnderDragon dragon = dragon(level);
        // The bed hole near, and no perched head over it: a block of the pit already dug.
        if (depth <= 0 && hole != null && holeDug && !perched(dragon) && !breathOn(level, hole)
                && hole.distSqr(feet) <= 4 * 4 && level.getBlockState(hole).isAir()) {
            doing = "enderman, into the hole";
            unsneak();
            lookDown(player);
            return walk(new GoalBlock(hole));
        }
        if (depth <= 0 && perched(dragon)
                && horizontalDistanceSqr(dragon.position(), player.position()) < (HEAD_SWING + 1) * (HEAD_SWING + 1)) {
            // No pit where the perched head swings: out from the body first.
            pitGroundY = null;
            doing = "enderman, out of the head's way";
            lookDown(player);
            return walk(outFromBody(dragon, player, HEAD_SWING + 3));
        }
        if (depth < 2) {
            BlockPos below = feet.below();
            boolean diggable = level.getBlockState(below).is(Blocks.END_STONE)
                    && level.getBlockState(below.below()).isFaceSturdy(level, below.below(), Direction.UP)
                    && x.hasTool(new baritone.acquire.model.ToolReq("pickaxe", 1, true));
            if (!diggable || !player.onGround()) {
                if (depth <= 0 && !diggable) {
                    pitGroundY = null;
                    return null;
                }
                return Result.pause();
            }
            doing = "digging a pit";
            unsneak();
            return digDown(below);
        }
        stopBreaking();
        doing = "enderman, from the pit";
        if (player.isWithinEntityInteractionRange(angry, -0.25D) && hostile(angry, player)) {
            AABB box = angry.getBoundingBox();
            Vec3 legs = new Vec3((box.minX + box.maxX) / 2, box.minY + 0.3, (box.minZ + box.maxZ) / 2);
            selectSword(player);
            x.lookAt(legs, true);
            var trace = player.pick(x.reach(), 1.0F, false);
            boolean clear = trace.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK
                    || trace.getLocation().distanceToSqr(player.getEyePosition()) >= legs.distanceToSqr(player.getEyePosition()) - 0.25;
            if (clear && player.getAttackStrengthScale(0.5F) >= 0.95F) {
                ctx.minecraft().gameMode.attack(player, angry);
                DihEntities.swing(player, InteractionHand.MAIN_HAND);
            }
        } else {
            lookDown(player);
        }
        return Result.pause();
    }

    /** One tick of breaking the block under the feet, looking straight down. */
    private Result digDown(BlockPos pos) {
        Rotation down = new Rotation(ctx.player().getYRot(), 90);
        x.look(down, true);
        int slot = InventoryOps.toHotbar(ctx, stack -> stack.getItem().toString().endsWith("_pickaxe"));
        if (slot >= 0) ctx.player().getInventory().setSelectedSlot(slot);
        if (!breaking) {
            ctx.playerController().clickBlock(pos, Direction.UP);
            breaking = true;
        } else {
            ctx.playerController().onPlayerDamageBlock(pos, Direction.UP);
        }
        DihEntities.swing(ctx.player(), InteractionHand.MAIN_HAND);
        if (ctx.world().getBlockState(pos).isAir()) stopBreaking();
        return Result.pause();
    }

    /** Whether the player's head is below the pit's ground: out of a mob's reach, and under breath lying there. */
    private boolean inPit(LocalPlayer player) {
        return pitGroundY != null && player.getBoundingBox().maxY < pitGroundY;
    }

    private boolean stepping;

    /** The nearest block within three with a floor, room for the player and no fire within one; null if none. */
    private BlockPos outOfFire(Level level, LocalPlayer player, EnderDragon dragon) {
        BlockPos feet = ctx.playerFeet();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos spot = feet.offset(dx, dy, dz);
                    if (!level.getBlockState(spot).isAir() || !level.getBlockState(spot.above()).isAir()) continue;
                    if (!level.getBlockState(spot.below()).isFaceSturdy(level, spot.below(), Direction.UP)) continue;
                    boolean burning = false;
                    for (BlockPos near : BlockPos.betweenClosed(spot.offset(-1, -1, -1), spot.offset(1, 1, 1))) {
                        if (level.getBlockState(near).is(net.minecraft.tags.BlockTags.FIRE)) {
                            burning = true;
                            break;
                        }
                    }
                    if (burning) continue;
                    if (perched(dragon) && horizontalDistanceSqr(dragon.position(), Vec3.atBottomCenterOf(spot)) < HEAD_SWING * HEAD_SWING) continue;
                    double d = spot.distSqr(feet);
                    if (d < bestDistance) {
                        bestDistance = d;
                        best = spot.immutable();
                    }
                }
            }
        }
        return best;
    }

    /** Walks straight at {@code to} with the keys, looking down, jumping onto a step up. */
    private Result stepTo(BlockPos to, LocalPlayer player) {
        Vec3 target = Vec3.atBottomCenterOf(to);
        double yaw = Math.toDegrees(Math.atan2(-(target.x - player.getX()), target.z - player.getZ()));
        x.look(new Rotation((float) yaw, 60), true);
        var input = x.baritone.getInputOverrideHandler();
        input.setInputForceState(baritone.api.utils.input.Input.MOVE_FORWARD, true);
        input.setInputForceState(baritone.api.utils.input.Input.JUMP, to.getY() > ctx.playerFeet().getY() || player.horizontalCollision);
        stepping = true;
        return Result.pause();
    }

    private void releaseStep() {
        if (!stepping) return;
        var input = x.baritone.getInputOverrideHandler();
        input.setInputForceState(baritone.api.utils.input.Input.MOVE_FORWARD, false);
        input.setInputForceState(baritone.api.utils.input.Input.JUMP, false);
        stepping = false;
    }

    /** Whether a pit can be dug, or is already dug, where the player stands. */
    private boolean canPit(Level level, LocalPlayer player) {
        if (inPit(player)) return true;
        BlockPos below = ctx.playerFeet().below();
        return level.getBlockState(below).is(Blocks.END_STONE)
                && level.getBlockState(below.below()).isFaceSturdy(level, below.below(), Direction.UP)
                && x.hasTool(new baritone.acquire.model.ToolReq("pickaxe", 1, true));
    }

    /** Whether this enderman is plainly after the player: it hit the player lately, or faces it. */
    private boolean hostile(EnderMan enderman, LocalPlayer player) {
        if (enderman.getId() == hitById && player.tickCount - hitAt < 100) return true;
        Vec3 to = player.getEyePosition().subtract(enderman.getEyePosition()).normalize();
        return enderman.isCreepy() && enderman.getViewVector(1.0F).dot(to) >= 0.9;
    }

    private void leaveEnderman() {
        if (!fightingEnderman) return;
        CombatRunner.of(x.baritone).release();
        fightingEnderman = false;
    }

    /** The nearest enderman that is set on the player, or creepy and close, within {@link #ENDERMAN_FIGHT}. */
    private EnderMan angryEnderman(Level level, LocalPlayer player) {
        EnderMan nearest = null;
        // With the dragon off its perch there is time to get down early: an enderman crosses this in a teleport or two.
        // Perched, only one plainly after us: a pit dug for every enderman that comes near costs the perch.
        double early = perched(dragon(level)) ? 0 : PIT_FLYING;
        double best = Math.max(ENDERMAN_FIGHT, early) * Math.max(ENDERMAN_FIGHT, early);
        for (EnderMan enderman : level.getEntitiesOfClass(EnderMan.class, player.getBoundingBox().inflate(Math.max(ENDERMAN_FIGHT, early)))) {
            if (!enderman.isCreepy() || !enderman.isAlive()) continue;
            double d = enderman.distanceToSqr(player);
            // Creepy is any target, the dragon too (its breath hurts them), and hitting one that isn't after us
            // turns it on us: after us only if it just hit us, or faces us. Its last hit is seen by its id, as
            // the damage source of the player's last hurt.
            // A creepy one close by is reason enough to get down the pit (that angers nothing); it is only hit
            // once plainly after us (see hostile).
            if (!hostile(enderman, player) ? d > early * early : d > ENDERMAN_FIGHT * ENDERMAN_FIGHT) continue;
            if (d < best) {
                best = d;
                nearest = enderman;
            }
        }
        return nearest;
    }

    private static float health(LocalPlayer player) {
        return player.getHealth() + player.getAbsorptionAmount();
    }

    private static boolean perched(EnderDragon dragon) {
        return dragon != null && dragon.getPhaseManager().getCurrentPhase().isSitting();
    }

    private int bedCount() {
        int n = 0;
        var inv = ctx.player().getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) if (inv.getItem(i).getItem() instanceof BedItem) n += inv.getItem(i).getCount();
        return n;
    }

    private boolean hasBed() {
        for (ItemStack stack : ctx.player().getInventory().getNonEquipmentItems()) {
            if (stack.getItem() instanceof BedItem) return true;
        }
        return false;
    }

    private void selectSword(LocalPlayer player) {
        int slot = InventoryOps.toHotbar(ctx, stack -> stack.is(Items.NETHERITE_SWORD) || stack.is(Items.DIAMOND_SWORD)
                || stack.is(Items.IRON_SWORD) || stack.is(Items.STONE_SWORD) || stack.is(Items.GOLDEN_SWORD)
                || stack.is(Items.WOODEN_SWORD));
        if (slot >= 0) player.getInventory().setSelectedSlot(slot);
    }

    private Result finish(String line) {
        unsneak();
        x.logDirect(line + (beds > 0 ? " Beds used: " + beds + "." : "") + (hits > 0 ? " Sword hits: " + hits + "." : ""));
        return Result.done();
    }

    @Override
    public void cancel() {
        stopBreaking();
        unsneak();
        if (fightingEnderman) CombatRunner.of(x.baritone).release();
        fightingEnderman = false;
    }

    // ---------------------------------------------------------------- the arena

    static EnderDragon dragon(Level level) {
        if (!(level instanceof ClientLevel client)) return null;
        for (Entity e : client.entitiesForRendering()) if (e instanceof EnderDragon dragon) return dragon;
        return null;
    }

    /**
     * The exit portal's portal layer at the middle of the island: the top of the bedrock pillar at 0 0 is four above
     * it. Null while that column isn't loaded.
     */
    static BlockPos podium(Level level) {
        if (!level.isLoaded(BlockPos.ZERO)) return null;
        for (int y = level.getMaxY(); y > level.getMinY(); y--) {
            if (level.getBlockState(new BlockPos(0, y, 0)).is(Blocks.BEDROCK)) return new BlockPos(0, y - 3, 0);
        }
        return null;
    }

    /** A fire block touching the player (or right under its feet), or null. */
    private static BlockPos fireTouching(Level level, LocalPlayer player, double margin) {
        AABB box = player.getBoundingBox().inflate(margin, 0, margin).expandTowards(0, -0.2, 0);
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ),
                BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
            BlockState state = level.getBlockState(pos);
            if (state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE) || state.is(Blocks.LAVA)) return pos.immutable();
        }
        return null;
    }

    /** Whether a breath cloud covers, or will spread to, {@code pos}. */
    private static boolean breathOn(Level level, BlockPos pos) {
        if (pos == null) return false;
        Vec3 at = Vec3.atBottomCenterOf(pos);
        for (AreaEffectCloud cloud : level.getEntitiesOfClass(AreaEffectCloud.class, new AABB(pos).inflate(12))) {
            double reach = Math.min(7, cloud.getRadius() + 2) + 1;
            double dx = cloud.getX() - at.x;
            double dz = cloud.getZ() - at.z;
            if (dx * dx + dz * dz <= reach * reach && Math.abs(cloud.getY() - at.y) < 3) return true;
        }
        return false;
    }

    private static AreaEffectCloud breathNear(Level level, LocalPlayer player) {
        List<AreaEffectCloud> clouds = level.getEntitiesOfClass(AreaEffectCloud.class,
                player.getBoundingBox().inflate(BREATH_DISTANCE + 8));
        for (AreaEffectCloud cloud : clouds) {
            // Its size now, what it grows in a second or two, and a step to spare: only the radius is synced, and
            // a cloud grows to 7 at most. Wider than this and a perch's flame keeps the beds away the whole perch.
            double reach = Math.min(7, cloud.getRadius() + 1) + 1.5;
            double dx = cloud.getX() - player.getX();
            double dz = cloud.getZ() - player.getZ();
            // A cloud lies flat on the ground: it reaches only what stands in it, not what is down a pit under it.
            boolean sameLevel = cloud.getY() <= player.getBoundingBox().maxY && player.getY() <= cloud.getY() + 1;
            if (dx * dx + dz * dz <= reach * reach && sameLevel) return cloud;
        }
        return null;
    }
}
