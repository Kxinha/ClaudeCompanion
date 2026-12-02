package com.kxinha.claudecompanion.bot;

import com.kxinha.claudecompanion.Config;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Melee like a decent player: the weapon with the best damage per second, a straight run at the target when the ground
 * is safe (the path finder only for obstacles), and jump hits for critical damage.
 */
final class Fight {
    private Fight() {}

    /** Survival reach from the eyes to the target's box, a little under the real 3 blocks. */
    static final double REACH = 2.9;
    /** A bare hand does about 2 damage a second against mobs. Below this nothing counts as a weapon. */
    static final double WEAPON_DPS = 5.0;

    /**
     * Damage per second of an item in the main hand. Mobs ignore hits that land less than 10 ticks after the last one,
     * so speed only counts up to 2 hits a second; that is why a fast fist loses to a slow axe.
     */
    static double dps(ItemStack s) {
        double dmg = 1 + (s.isEmpty() ? 0 : BotCompat.attackDamage(s));
        double speed = 4 + (s.isEmpty() ? 0 : BotCompat.attackSpeed(s));
        return Math.max(0, dmg) * Math.min(Math.max(speed, 0.1), 2.0);
    }

    /** Inventory slot of the best weapon, or -1 when nothing beats the bare hand. */
    static int bestWeapon(ServerPlayer p) {
        int best = -1;
        double bestDps = dps(ItemStack.EMPTY) + 0.01;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            double d = dps(s);
            // Prefer the one that will not break on the next hit.
            if (s.isDamageableItem() && s.getMaxDamage() - s.getDamageValue() <= 1) d *= 0.5;
            if (d > bestDps) {
                bestDps = d;
                best = i;
            }
        }
        return best;
    }

    /** Name of the best weapon carried, or null when only fists. */
    static String weaponName(ServerPlayer p) {
        int i = bestWeapon(p);
        if (i < 0) return null;
        ItemStack s = p.getInventory().getItem(i);
        return dps(s) >= WEAPON_DPS ? Inv.id(s.getItem()).replace("minecraft:", "") : null;
    }

    static void holdWeapon(ServerPlayer p) {
        int best = bestWeapon(p);
        if (best >= 0 && best != p.getInventory().selected) Inv.select(p, best);
    }

    /** Distance from the eyes to the nearest point of the entity's box, which is what melee reach measures. */
    static double reach(ServerPlayer p, Entity t) {
        Vec3 e = p.getEyePosition();
        AABB bb = t.getBoundingBox();
        double x = Math.max(bb.minX, Math.min(e.x, bb.maxX));
        double y = Math.max(bb.minY, Math.min(e.y, bb.maxY));
        double z = Math.max(bb.minZ, Math.min(e.z, bb.maxZ));
        return e.distanceTo(new Vec3(x, y, z));
    }

    /** Ground ahead in the direction (dx, dz) is safe to run on for a few blocks: no holes, lava or fire. */
    static boolean safeAhead(ServerPlayer p, double dx, double dz, double dist) {
        double len = Math.hypot(dx, dz);
        if (len < 1e-4) return true;
        dx /= len;
        dz /= len;
        World w = new World(p.serverLevel());
        int fy = BlockPos.containing(p.getX(), p.getY() + 0.05, p.getZ()).getY();
        for (double s = 0.6; s <= Math.min(dist, 3.0) + 0.01; s += 0.6) {
            int x = (int) Math.floor(p.getX() + dx * s), z = (int) Math.floor(p.getZ() + dz * s);
            BlockState feet = w.state(x, fy, z), head = w.state(x, fy + 1, z);
            if (feet == null || head == null || World.dangerous(feet) || World.dangerous(head)) return false;
            int y = fy;
            if (!w.passable(x, fy, z)) {
                // A one block step up is fine when there is room to jump onto it.
                if (!w.passable(x, fy + 1, z) || !w.passable(x, fy + 2, z)) return false;
                y = fy + 1;
            } else if (!w.passable(x, fy + 1, z)) {
                return false;
            }
            boolean ground = false;
            for (int d = 1; d <= 3 && !ground; d++) {
                BlockState below = w.state(x, y - d, z);
                if (below == null || World.dangerous(below)) return false;
                ground = w.floor(x, y - d, z) || World.isWater(below);
                if (!ground && !w.passable(x, y - d, z)) ground = true;
            }
            if (!ground && !w.water(x, y, z)) return false;
        }
        return true;
    }

    /** Room above the head for a jump. */
    static boolean headroom(ServerPlayer p) {
        return p.serverLevel().noCollision(p, p.getBoundingBox().move(0, 1.0, 0));
    }

    /** Per fight state for chasing one target. */
    static final class Chase {
        private Vec3 goalAt;
        private int sinceRepath;
        private int readyTicks;
        int navFails;
        int hits;

        void reset() {
            goalAt = null;
            sinceRepath = 0;
            readyTicks = 0;
            navFails = 0;
        }
    }

    /**
     * One tick of fighting t: hold the best weapon, close in, and hit when the swing is charged, jumping first for a
     * critical hit when there is room. Returns false when the path finder keeps failing to find a way to the target.
     */
    static boolean tick(Bot b, ServerPlayer p, LivingEntity t, Chase c, boolean dig) {
        holdWeapon(p);
        double r = reach(p, t);
        double dx = t.getX() - p.getX(), dz = t.getZ() - p.getZ();
        double dy = t.getY() - p.getY();
        double horiz = Math.hypot(dx, dz);
        boolean sees = p.hasLineOfSight(t);
        boolean inWater = p.isInWater();
        boolean canCrit = !inWater && !p.onClimbable() && !p.isPassenger() && !p.hasEffect(MobEffects.BLINDNESS) && headroom(p);
        float strength = p.getAttackStrengthScale(0.5f);
        double ticksLeft = (1 - strength) * p.getCurrentItemAttackStrengthDelay();
        if (strength >= 0.95f) c.readyTicks++;
        if (sees && horiz < 10) Body.lookAt(p, t);

        // Hit. On the ground it waits for the jump, unless the jump hits keep missing.
        if (r <= REACH && sees) {
            boolean falling = !p.onGround() && p.fallDistance > 0 && !inWater;
            boolean airborne = !p.onGround() && !inWater && !p.onClimbable();
            if (falling && strength >= 0.9f || !airborne && strength >= 0.95f && (!canCrit || c.readyTicks > 15)) {
                p.setSprinting(false);
                p.attack(t);
                p.swing(InteractionHand.MAIN_HAND, true);
                c.hits++;
                c.readyTicks = 0;
            }
        }

        // Move
        boolean direct = sees && horiz <= 12 && dy > -2.5 && dy < 1.6 && safeAhead(p, dx, dz, Math.min(horiz, 3.0));
        if (direct || r <= REACH + 0.3) {
            if (b.nav.state() == Nav.St.WORKING) b.nav.stop(p);
            c.goalAt = null;
            Body.lookAt(p, t);
            p.zza = r > 2.0 && (direct || horiz > 1.2) ? 1f : 0f;
            p.setSprinting(Config.botSprint && horiz > 5 && p.getFoodData().getFoodLevel() > 6 && !inWater);
            if (inWater && (dy > -0.5 || p.isEyeInFluid(FluidTags.WATER))) p.setJumping(true);
            else if (p.horizontalCollision && p.onGround()) p.setJumping(true);
            // Jump a moment before the swing is ready, so the hit lands while falling.
            else if (canCrit && p.onGround() && r <= 3.6 && ticksLeft <= 6) p.setJumping(true);
            c.navFails = 0;
            return true;
        }
        c.sinceRepath++;
        if (c.goalAt == null || b.nav.state() != Nav.St.WORKING || c.sinceRepath >= 10 && c.goalAt.distanceTo(t.position()) > 1.5) {
            b.nav.go(PathSearch.near(t.getX(), t.getY(), t.getZ(), 1.8), dig);
            c.goalAt = t.position();
            c.sinceRepath = 0;
        }
        Nav.St st = b.nav.tick(p);
        if (horiz < 8 && sees) Body.lookAt(p, t);
        if (st == Nav.St.FAILED) {
            c.goalAt = null;
            return ++c.navFails < 3;
        }
        return true;
    }
}
