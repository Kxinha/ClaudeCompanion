package com.kxinha.claudecompanion.bot;

import com.kxinha.claudecompanion.Config;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.FlyingMob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Fights like a decent player: the weapon with the best damage per second, a straight run at the target when the ground
 * is safe (the path finder only for obstacles), jump hits for critical damage, a shield raised between swings and
 * against arrows, and a bow for creepers, skeletons, flying mobs and anything it cannot walk up to.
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
    /**
     * Running that way passes along a drop into lava, like a Nether fortress bridge: one hit of knockback there kills,
     * so it is better to stand and fight with the shield.
     */
    static boolean lavaEdge(ServerPlayer p, double dx, double dz, double dist) {
        double len = Math.hypot(dx, dz);
        if (len < 1e-4) return false;
        dx /= len;
        dz /= len;
        World w = new World(p.serverLevel());
        int fy = BlockPos.containing(p.getX(), p.getY() + 0.05, p.getZ()).getY();
        for (double s = 0; s <= dist; s += 1) {
            for (double side = -1.5; side <= 1.5; side += 1.5) {
                int x = (int) Math.floor(p.getX() + dx * s - dz * side), z = (int) Math.floor(p.getZ() + dz * s + dx * side);
                for (int d = 0; d <= 48; d++) {
                    BlockState b = w.state(x, fy - d, z);
                    if (b == null) break;
                    if (World.isLava(b)) return true;
                    if (!w.passable(x, fy - d, z)) break;
                }
            }
        }
        return false;
    }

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

    /**
     * Some mob is about to shoot at it: a bow or crossbow drawn its way. Faces the closest one, since a shield only
     * stops what comes from the front.
     */
    static boolean incoming(Bot b, ServerPlayer p, LivingEntity target, boolean turn) {
        if (!hasShield(p)) return false;
        net.minecraft.world.entity.Mob shooter = null;
        for (net.minecraft.world.entity.Mob m : p.serverLevel().getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                p.getBoundingBox().inflate(24), m -> m instanceof RangedAttackMob && m.isAlive() && m.getTarget() == p
                        && m.isUsingItem() && m.getTicksUsingItem() >= 15 && m.hasLineOfSight(p))) {
            if (shooter == null || m.distanceTo(p) < shooter.distanceTo(p)) shooter = m;
        }
        if (shooter != null) {
            // Mobs loose at about 20 ticks of drawing and a shield needs 5 to work: up a moment before the shot,
            // down once the arrow has landed, and walk on at full speed in between.
            int flight = (int) Math.ceil(shooter.distanceTo(p) / 2.5);
            b.shieldUntil = Math.max(b.shieldUntil, b.tickCount + Math.max(0, 20 - shooter.getTicksUsingItem()) + flight + 2);
            b.shieldFrom = shooter.position();
        }
        for (Blaze bl : p.serverLevel().getEntitiesOfClass(Blaze.class, p.getBoundingBox().inflate(20),
                m -> m.isAlive() && m.getTarget() == p && m.isOnFire() && m.hasLineOfSight(p))) {
            // Glowing: its fireballs come any moment, three in a row.
            b.shieldUntil = Math.max(b.shieldUntil, b.tickCount + 6);
            b.shieldFrom = bl.getEyePosition();
        }
        Vec3 eye = p.getEyePosition();
        for (net.minecraft.world.entity.projectile.Projectile a : p.serverLevel().getEntitiesOfClass(
                net.minecraft.world.entity.projectile.Projectile.class, p.getBoundingBox().inflate(14),
                e -> e instanceof net.minecraft.world.entity.projectile.AbstractArrow || e instanceof net.minecraft.world.entity.projectile.SmallFireball)) {
            Vec3 v = a.getDeltaMovement();
            if (a.getOwner() == p || v.lengthSqr() < (a instanceof net.minecraft.world.entity.projectile.SmallFireball ? 0.01 : 0.25)) continue;
            Vec3 to = eye.subtract(a.position());
            double t = to.dot(v) / v.lengthSqr();
            if (t <= 0 || t > 12) continue;
            if (a.position().add(v.scale(t)).distanceTo(eye) < 2.0) {
                b.shieldUntil = Math.max(b.shieldUntil, b.tickCount + 4);
                b.shieldFrom = a.position();
            }
        }
        if (b.tickCount >= b.shieldUntil) return false;
        // A shield only stops what comes from the front. The mob in reach is about to be hit anyway.
        if (turn && b.shieldFrom != null && reach(p, target) > REACH) Body.lookAt(p, b.shieldFrom);
        return true;
    }

    /** The nearest blaze in sight that glows (charging or firing) at this player, or null. */
    static Blaze chargingBlaze(ServerPlayer p) {
        Blaze best = null;
        for (Blaze bl : p.serverLevel().getEntitiesOfClass(Blaze.class, p.getBoundingBox().inflate(24),
                m -> m.isAlive() && m.getTarget() == p && m.isOnFire() && m.hasLineOfSight(p))) {
            if (best == null || bl.distanceTo(p) < best.distanceTo(p)) best = bl;
        }
        return best;
    }

    /** Still sliding toward a drop it did not mean to take: let go of the keys like a player and stop. */
    static void brake(ServerPlayer p) {
        Vec3 v = p.getDeltaMovement();
        if (!p.onGround() || v.x * v.x + v.z * v.z < 0.0025) return;
        if (!safeAhead(p, v.x, v.z, 1.2)) {
            p.zza = 0;
            p.xxa = 0;
            p.setSprinting(false);
            p.setDeltaMovement(0, v.y, 0);
        }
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
        int shots;
        /** Using the bow on this target; kept until it gets close, so it does not flip every tick. */
        boolean ranged;
        /** Running from a creeper to get room for the next shot. */
        boolean retreat;
        /** Ticks of stepping back after a hit, so a melee mob cannot hit back while the swing recharges. */
        int backoff;

        void reset() {
            goalAt = null;
            sinceRepath = 0;
            readyTicks = 0;
            navFails = 0;
            ranged = false;
            retreat = false;
            backoff = 0;
        }
    }

    // Shield

    /**
     * Its drops would be lost: nothing solid under it (void) or lava first, where items burn. Blazes hover over the
     * lava sea next to fortress bridges, and a rod only counts if it lands on the bridge.
     */
    static boolean dropLost(LivingEntity t) {
        var lvl = t.level();
        net.minecraft.core.BlockPos.MutableBlockPos c = t.blockPosition().mutable();
        for (int i = 0; i < 48 && c.getY() > lvl.getMinBuildHeight(); i++, c.move(0, -1, 0)) {
            var st = lvl.getBlockState(c);
            if (st.getFluidState().is(net.minecraft.tags.FluidTags.LAVA) || st.getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock) return true;
            if (!st.getCollisionShape(lvl, c).isEmpty()) return false;
        }
        return true;
    }

    /** A blaze one hit from death over lava: wait behind the shield until it drifts back over the bridge. */
    static boolean holdFire(LivingEntity t) {
        return t instanceof Blaze && t.getHealth() <= 11 && dropLost(t);
    }

    /**
     * Safe to drop the shield for a swing: every hard hitter in reach has just struck (a mob swings its arm when it
     * attacks and then waits 20 ticks), so there is a window before the next blow. Unknown timing counts as unsafe.
     */
    static boolean swingWindow(Bot b, ServerPlayer p) {
        b.swingWindow.values().removeIf(until -> until < b.tickCount - 40);
        boolean safe = true;
        for (net.minecraft.world.entity.Mob m : p.serverLevel().getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                p.getBoundingBox().inflate(3.5), m -> m.isAlive() && m.getTarget() == p && heavyHitter(m))) {
            // Out of its own reach (mob width x2 squared plus ours, the 1.20 melee rule) it cannot strike back.
            double w = m.getBbWidth() * 2;
            if (m.distanceToSqr(p.getX(), p.getY(), p.getZ()) > w * w + p.getBbWidth() + 0.6) continue;
            if (m.swinging && m.swingTime <= 2) b.swingWindow.put(m.getId(), b.tickCount + 13 - m.swingTime);
            Integer until = b.swingWindow.get(m.getId());
            if (until == null || b.tickCount > until) safe = false;
        }
        return safe;
    }

    static boolean heavyHitter(LivingEntity t) {
        return t instanceof net.minecraft.world.entity.monster.WitherSkeleton || t instanceof net.minecraft.world.entity.monster.Vindicator
                || t instanceof net.minecraft.world.entity.monster.piglin.PiglinBrute || t instanceof net.minecraft.world.entity.monster.Ravager;
    }

    static boolean hasShield(ServerPlayer p) {
        return Config.botUseShield && p.getOffhandItem().getItem() instanceof ShieldItem;
    }

    static boolean blocking(ServerPlayer p) {
        return p.isUsingItem() && p.getUsedItemHand() == InteractionHand.OFF_HAND && p.getUseItem().getItem() instanceof ShieldItem;
    }

    /** Raises or lowers the shield. It only blocks from the 5th tick up, like for a player. */
    static void guard(Bot b, ServerPlayer p, boolean up) {
        boolean now = blocking(p);
        if (up && !now && hasShield(p)) {
            if (p.isUsingItem()) p.stopUsingItem();
            p.gameMode.useItem(p, p.serverLevel(), p.getOffhandItem(), InteractionHand.OFF_HAND);
            b.combatUsing = true;
        } else if (!up && now) {
            p.stopUsingItem();
        }
        if (blocking(p)) {
            // A player walks at a fifth of the speed while using an item.
            p.zza *= 0.2f;
            p.setSprinting(false);
        }
    }

    // Bow

    /** Full power arrow speed in blocks per tick. */
    static final double ARROW_SPEED = 3.0;

    /** Inventory slot of a bow it can shoot with (it has arrows), or -1. */
    static int bowSlot(ServerPlayer p) {
        if (!Config.botUseBow) return -1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.getItem() instanceof BowItem && s.getMaxDamage() - s.getDamageValue() > 1 && !p.getProjectile(s).isEmpty()) return i;
        }
        return -1;
    }

    /** Arrows carried, for the status line. */
    static int arrows(ServerPlayer p) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.getItem() instanceof net.minecraft.world.item.ArrowItem) n += s.getCount();
        }
        ItemStack off = p.getOffhandItem();
        if (off.getItem() instanceof net.minecraft.world.item.ArrowItem) n += off.getCount();
        return n;
    }

    /**
     * A neutral mob (zombified piglin, enderman, iron golem) stands close enough to get caught by a sword's sweep:
     * a sprint hit never sweeps, so it hits that way. Hitting one by accident brings the whole group.
     */
    static void noSweep(ServerPlayer p, net.minecraft.world.entity.Entity target) {
        if (!p.onGround()) return;
        if (!p.serverLevel().getEntitiesOfClass(LivingEntity.class, target.getBoundingBox().inflate(1.5, 0.25, 1.5),
                e -> e != target && e != p && e instanceof net.minecraft.world.entity.NeutralMob && e.isAlive()).isEmpty()) p.setSprinting(true);
    }

    /** Something it must not hit is near the arrow's line to the target. */
    static boolean neutralInLine(ServerPlayer p, Vec3 to) {
        Vec3 from = p.getEyePosition(), d = to.subtract(from);
        double len = d.length();
        if (len < 0.5) return false;
        Vec3 u = d.scale(1 / len);
        for (LivingEntity e : p.serverLevel().getEntitiesOfClass(LivingEntity.class, new net.minecraft.world.phys.AABB(from, to).inflate(2),
                e -> e instanceof net.minecraft.world.entity.NeutralMob && e.isAlive() && !(e instanceof net.minecraft.world.entity.Mob m && m.getTarget() == p))) {
            Vec3 c = e.position().add(0, e.getBbHeight() / 2, 0).subtract(from);
            double t = c.dot(u);
            if (t < 0 || t > len) continue;
            if (c.subtract(u.scale(t)).length() < 1.6) return true;
        }
        return false;
    }

    /** Shoots from afar. Wither skeletons are skeletons in the code but swing a sword. */
    static boolean shooter(net.minecraft.world.entity.Entity m) {
        return m instanceof RangedAttackMob && !(m instanceof net.minecraft.world.entity.monster.WitherSkeleton);
    }

    /** Mobs better shot than hit: creepers blow up, the others shoot back, fly or stand where it cannot walk. */
    static boolean wantsBow(ServerPlayer p, LivingEntity t, Chase c) {
        if (p.isInWater() || bowSlot(p) < 0 || !p.hasLineOfSight(t)) return false;
        double d = p.distanceTo(t);
        if (d > 40) return false;
        if (t instanceof Creeper) return true;
        if (c.ranged) return d > 3.5;
        if (d < 6) return false;
        if (shooter(t) || t instanceof FlyingMob || t instanceof Blaze) return true;
        double dy = t.getY() - p.getY();
        return c.navFails > 0 || dy > 2.5 || dy < -4;
    }

    /**
     * A creeper can be beaten with a sword like a player does it: sprint hit (the knockback stops the fuse), step back,
     * repeat. Only healthy and armed, never in water.
     */
    static boolean meleeCreeper(ServerPlayer p) {
        return weaponName(p) != null && p.getHealth() >= 14 && !p.isInWater();
    }

    /** A skeleton or similar is drawing a bow at it right now, with a clear shot. */
    static net.minecraft.world.entity.Mob shooterAiming(ServerPlayer p) {
        for (net.minecraft.world.entity.Mob m : p.serverLevel().getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                p.getBoundingBox().inflate(24), m -> m.isAlive() && m.getTarget() == p && m.distanceTo(p) > 3 && m.hasLineOfSight(p)
                        && (shooter(m) && m.isUsingItem() && m.distanceTo(p) > 5
                            // A blaze glows (on fire) while it charges its three fireballs.
                            || m instanceof Blaze && m.isOnFire()))) {
            return m;
        }
        return null;
    }

    /** Sideways steps against arrows when there is no shield: an arrow aimed at where it stood misses. */
    static void dodge(Bot b, ServerPlayer p, double dx, double dz) {
        if (hasShield(p) || p.isInWater() || shooterAiming(p) == null) return;
        if (b.tickCount % 24 == 0) b.strafeDir = -b.strafeDir;
        // Strafe only where the side ground is safe.
        double sx = -dz * b.strafeDir, sz = dx * b.strafeDir;
        if (safeAhead(p, sx, sz, 1.5)) p.xxa = b.strafeDir;
        else if (safeAhead(p, -sx, -sz, 1.5)) p.xxa = -b.strafeDir;
    }

    /** One tick with the bow: aim with drop and lead, draw to full power, shoot, and keep away from creepers. */
    private static void shoot(Bot b, ServerPlayer p, LivingEntity t, Chase c) {
        if (b.nav.state() == Nav.St.WORKING) b.nav.stop(p);
        c.goalAt = null;
        c.ranged = true;
        if (!(p.getMainHandItem().getItem() instanceof BowItem)) {
            if (p.isUsingItem()) p.stopUsingItem();
            Inv.select(p, bowSlot(p));
        }
        double d = p.distanceTo(t);
        double dx = t.getX() - p.getX(), dz = t.getZ() - p.getZ();
        float[] aim = aim(p, t);
        if (aim != null) Body.setRot(p, aim[0], aim[1]);
        else Body.lookAt(p, t);
        boolean creeper = t instanceof Creeper;
        p.setSprinting(false);
        // Creepers walk slower than a sprint: run off to about 10 blocks, then turn and shoot, like a player.
        if (creeper && d < 6) c.retreat = true;
        else if (d >= 10) c.retreat = false;
        if (c.retreat) {
            if (p.isUsingItem()) p.stopUsingItem();
            if (b.runFrom(p, t.position(), b.owner())) return;
            c.retreat = false;
        }
        if (aim != null) {
            if (!p.isUsingItem()) {
                p.gameMode.useItem(p, p.serverLevel(), p.getMainHandItem(), InteractionHand.MAIN_HAND);
                b.combatUsing = true;
            } else if (p.getTicksUsingItem() >= 20 && !neutralInLine(p, t.position().add(0, t.getBbHeight() / 2, 0))) {
                p.releaseUsingItem();
                c.shots++;
            }
        }
        if ((aim == null || d > 28) && safeAhead(p, dx, dz, 2)) p.zza = 1;
        if (p.isUsingItem()) p.zza *= 0.2f;
        if (p.horizontalCollision && p.onGround()) p.setJumping(true);
    }

    /** Yaw and pitch that put a full power arrow on t, with the drop and where t will be, or null when out of range. */
    static float[] aim(ServerPlayer p, LivingEntity t) {
        Vec3 from = p.getEyePosition().subtract(0, 0.1, 0);
        // Where it really moved last tick; the stored motion of a walking mob is already cut by ground friction.
        Vec3 v = new Vec3(t.getX() - t.xo, t.getY() - t.yo, t.getZ() - t.zo);
        double ty = t.getY() + t.getBbHeight() * 0.5;
        double ax = t.getX(), ay = ty, az = t.getZ();
        double[] sol = null;
        for (int i = 0; i < 3; i++) {
            sol = elevation(Math.hypot(ax - from.x, az - from.z), ay - from.y, ARROW_SPEED);
            if (sol == null) return null;
            ax = t.getX() + v.x * sol[1];
            az = t.getZ() + v.z * sol[1];
            ay = ty + (t.onGround() ? 0 : v.y * sol[1]);
        }
        sol = elevation(Math.hypot(ax - from.x, az - from.z), ay - from.y, ARROW_SPEED);
        if (sol == null) return null;
        float yaw = (float) (Math.toDegrees(Math.atan2(az - from.z, ax - from.x)) - 90.0);
        return new float[]{yaw, (float) -sol[0]};
    }

    /** Yaw and pitch that put a full power arrow on a still point, or null when out of range. */
    static float[] aimAt(ServerPlayer p, Vec3 t) {
        Vec3 from = p.getEyePosition().subtract(0, 0.1, 0);
        double[] sol = elevation(Math.hypot(t.x - from.x, t.z - from.z), t.y - from.y, ARROW_SPEED);
        if (sol == null) return null;
        float yaw = (float) (Math.toDegrees(Math.atan2(t.z - from.z, t.x - from.x)) - 90.0);
        return new float[]{yaw, (float) -sol[0]};
    }

    /** Elevation in degrees (low arc) and flight ticks for an arrow to pass h blocks away at dy height, or null. */
    static double[] elevation(double h, double dy, double speed) {
        double lo = -75, hi = 42;
        if (fly(h, speed, hi)[0] < dy) return null;
        for (int i = 0; i < 32; i++) {
            double mid = (lo + hi) / 2;
            if (fly(h, speed, mid)[0] < dy) lo = mid;
            else hi = mid;
        }
        return new double[]{hi, fly(h, speed, hi)[1]};
    }

    /** Height and ticks of an arrow when it has flown h blocks sideways, with the game's drag and gravity. */
    private static double[] fly(double h, double speed, double elevDeg) {
        double a = Math.toRadians(elevDeg);
        double vx = speed * Math.cos(a), vy = speed * Math.sin(a), x = 0, y = 0;
        for (int t = 1; t <= 200; t++) {
            double nx = x + vx, ny = y + vy;
            if (nx >= h) {
                double f = (h - x) / (nx - x);
                return new double[]{y + (ny - y) * f, t - 1 + f};
            }
            x = nx;
            y = ny;
            vx *= 0.99;
            vy = vy * 0.99 - 0.05;
        }
        return new double[]{-1e9, 200};
    }

    /**
     * One tick of fighting t: hold the best weapon, close in, and hit when the swing is charged, jumping first for a
     * critical hit when there is room. Returns false when the path finder keeps failing to find a way to the target.
     */
    static boolean tick(Bot b, ServerPlayer p, LivingEntity t, Chase c, boolean dig) {
        b.combatTick = b.tickCount;
        // A glowing blaze is about to fire three fireballs: they set it on fire and knock it off bridges. A player
        // stands still behind the shield through the volley and hits or shoots in the quiet time after.
        Blaze volley = hasShield(p) && reach(p, t) > REACH && !p.isInLava() ? chargingBlaze(p) : null;
        if (volley != null) {
            if (p.isUsingItem() && !blocking(p)) p.stopUsingItem();
            c.ranged = false;
            if (b.nav.state() == Nav.St.WORKING) b.nav.stop(p);
            p.zza = 0;
            p.xxa = 0;
            p.setSprinting(false);
            Body.lookAt(p, volley.getEyePosition());
            guard(b, p, true);
            return true;
        }
        if (holdFire(t) && hasShield(p)) {
            if (p.isUsingItem() && !blocking(p)) p.stopUsingItem();
            c.ranged = false;
            if (b.nav.state() == Nav.St.WORKING) b.nav.stop(p);
            p.zza = 0;
            p.xxa = 0;
            p.setSprinting(false);
            Body.lookAt(p, t.getEyePosition());
            guard(b, p, true);
            return true;
        }
        if (wantsBow(p, t, c)) {
            if (blocking(p)) p.stopUsingItem();
            shoot(b, p, t, c);
            return true;
        }
        if (c.ranged) {
            c.ranged = false;
            if (p.isUsingItem() && !blocking(p)) p.stopUsingItem();
        }
        holdWeapon(p);
        double r = reach(p, t);
        double dx = t.getX() - p.getX(), dz = t.getZ() - p.getZ();
        double dy = t.getY() - p.getY();
        double horiz = Math.hypot(dx, dz);
        boolean sees = p.hasLineOfSight(t);
        boolean inWater = p.isInWater();
        // Hard melee hitters (a wither skeleton takes about a quarter of the health through iron per hit): a player
        // keeps the shield up and only drops it for the swing, no jump crits that leave it open for the whole jump.
        boolean heavy = hasShield(p) && heavyHitter(t);
        boolean canCrit = !heavy && !inWater && !p.onClimbable() && !p.isPassenger() && !p.hasEffect(MobEffects.BLINDNESS) && headroom(p);
        float strength = p.getAttackStrengthScale(0.5f);
        double ticksLeft = (1 - strength) * p.getCurrentItemAttackStrengthDelay();
        if (strength >= 0.95f) c.readyTicks++;
        if (sees && horiz < 10) Body.lookAt(p, t);

        // Hit. On the ground it waits for the jump, unless the jump hits keep missing.
        if (r <= REACH && sees) {
            boolean falling = !p.onGround() && p.fallDistance > 0 && !inWater;
            boolean airborne = !p.onGround() && !inWater && !p.onClimbable();
            boolean window = !heavy || swingWindow(b, p);
            if (window && (falling && strength >= 0.9f || !airborne && strength >= 0.95f && (!canCrit || c.readyTicks > 15))) {
                // A player cannot swing while the shield is up.
                if (blocking(p)) p.stopUsingItem();
                boolean creeper = t instanceof Creeper;
                // Against creepers a sprint hit pushes them away (no critical, but the fuse stops); otherwise crit.
                p.setSprinting(creeper);
                noSweep(p, t);
                p.attack(t);
                p.swing(InteractionHand.MAIN_HAND, true);
                p.setSprinting(false);
                c.hits++;
                c.readyTicks = 0;
                // Hit and step back: a zombie cannot hit what is out of its reach while the swing recharges.
                // With a shield it blocks instead. Not against shooters, they keep their distance anyway.
                if (creeper) c.backoff = 14;
                else if (!hasShield(p) && !shooter(t)) c.backoff = 6;
            }
        }

        // Move
        boolean direct = sees && horiz <= 12 && dy > -2.5 && dy < 1.6 && safeAhead(p, dx, dz, Math.min(horiz, 3.0));
        if (c.backoff > 0 && (direct || r <= REACH + 1.5)) {
            c.backoff--;
            if (b.nav.state() == Nav.St.WORKING) b.nav.stop(p);
            Body.lookAt(p, t);
            p.setSprinting(false);
            // Backwards, only onto safe ground; a creeper that starts to hiss is handled by the flee reflex.
            p.zza = safeAhead(p, -dx, -dz, 1.5) ? -1f : 0f;
            if (p.zza == 0 && t instanceof Creeper) c.backoff = 0;
            dodge(b, p, dx, dz);
            guard(b, p, !(t instanceof Creeper) || incoming(b, p, t, true));
            return true;
        }
        if (direct || r <= REACH + 0.3) {
            if (b.nav.state() == Nav.St.WORKING) b.nav.stop(p);
            c.goalAt = null;
            Body.lookAt(p, t);
            // Never off a bridge edge after something hovering over the drop (blazes over the lava sea).
            p.zza = r > 2.0 && (direct || horiz > 1.2) && safeAhead(p, dx, dz, 1.5) ? 1f : 0f;
            // A drop ahead: no sprint and no jump hits, their momentum carries it over the edge.
            boolean edge = !safeAhead(p, dx, dz, 3.0);
            p.setSprinting(Config.botSprint && !edge && horiz > 5 && p.getFoodData().getFoodLevel() > 6 && !inWater);
            if (inWater && (dy > -0.5 || p.isEyeInFluid(FluidTags.WATER))) p.setJumping(true);
            else if (p.horizontalCollision && p.onGround() && !edge) p.setJumping(true);
            // Jump a moment before the swing is ready, so the hit lands while falling.
            else if (canCrit && !edge && p.onGround() && r <= 3.6 && ticksLeft <= 6) p.setJumping(true);
            brake(p);
            dodge(b, p, dx, dz);
            // Shield up while the swing charges, down again just before the jump hit.
            guard(b, p, heavy || r <= REACH + 1.0 && ticksLeft > 7 || incoming(b, p, t, true));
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
        guard(b, p, incoming(b, p, t, false));
        if (horiz < 8 && sees) Body.lookAt(p, t);
        if (st == Nav.St.FAILED) {
            c.goalAt = null;
            return ++c.navFails < 3;
        }
        return true;
    }
}
