package baritone.combat;

import dihclient.util.DihEntities;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * Melee swings that land as critical hits (half as much again) where they can: with the cooldown full, jump, and hit
 * on the way down. Vanilla's terms: falling, not on the ground, a ladder or in water, not sprinting, blind or riding,
 * and a living target (a dragon's head is a part, not one, so it never takes a crit).
 */
public final class Crits {

    /** Attack strength that counts as a full swing. */
    public static final float READY = 0.95F;

    private Crits() {
    }

    /** Whether a hit now would be a critical one, the cooldown aside. */
    public static boolean critting(LocalPlayer player) {
        return !player.onGround() && player.fallDistance > 0 && player.getDeltaMovement().y < 0
                && !player.onClimbable() && !player.isInWater() && !player.isInLava() && !player.isPassenger()
                && !player.isSprinting() && !player.hasEffect(MobEffects.BLINDNESS);
    }

    /** Whether a jump can make the next hit critical: the target can take one and there's room over the head. */
    public static boolean worthJumping(LocalPlayer player, Entity target) {
        if (!(target instanceof LivingEntity)) return false;
        if (player.isInWater() || player.isInLava() || player.onClimbable() || player.isPassenger()) return false;
        if (player.hasEffect(MobEffects.BLINDNESS)) return false;
        // A block a jump would hit leaves no fall to crit with.
        return player.level().noCollision(player, player.getBoundingBox().move(0, 1.25, 0));
    }

    /**
     * One tick of a swing at {@code target}, already looked at and in reach: hit as soon as a hit would be critical,
     * jump for one when the cooldown is full and a jump can make it, else plain hit with a full cooldown. True when
     * it hit this tick.
     *
     * @param mayJump false where a jump would be unwise (under a perched dragon's head, say): plain hits only
     */
    public static boolean swing(Minecraft mc, LocalPlayer player, Entity target, boolean mayJump) {
        if (player.getAttackStrengthScale(0.5F) < READY) return false;
        boolean jump = mayJump && worthJumping(player, target);
        if (jump) {
            player.setSprinting(false);
            if (critting(player)) return hit(mc, player, target);
            // On the ground: up we go, the hit comes on the way down. In the air rising: wait for the fall. Back
            // down with no hit (under lag the fall can pass between two ticks): a plain hit, not another hop.
            if (player.onGround()) {
                if (jumped) return hit(mc, player, target);
                player.jumpFromGround();
                jumped = true;
            }
            return false;
        }
        return hit(mc, player, target);
    }

    /** A jump made for a crit with no swing since. */
    private static boolean jumped;

    private static boolean hit(Minecraft mc, LocalPlayer player, Entity target) {
        jumped = false;
        mc.gameMode.attack(player, target);
        DihEntities.swing(player, InteractionHand.MAIN_HAND);
        return true;
    }
}
