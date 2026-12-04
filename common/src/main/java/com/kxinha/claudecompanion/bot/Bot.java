package com.kxinha.claudecompanion.bot;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.kxinha.claudecompanion.ClaudeCompanion;
import com.kxinha.claudecompanion.Config;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/** One companion bot: the fake player's brain. Everything here runs on the server thread unless noted. */
public final class Bot {
    final MinecraftServer server;
    final BotManager manager;
    final BotManager.Record rec;
    final Nav nav = new Nav();
    final BotSession session;

    /** Current action, null when idle. Read from tool threads, written on the server thread. */
    volatile Action action;
    private final List<Action> finished = new ArrayList<>();
    private Actions.Follow idleFollow;
    /** Last time an action of its own (anything but following) was running. */
    private volatile long lastOwnActionMs;
    private static final long BACK_TO_OWNER_DELAY_MS = 15_000;

    // Reflex state
    private UUID fightTarget;
    private int fightTicks;
    private final Fight.Chase fightChase = new Fight.Chase();
    /** Mobs it gave up on (could not reach or took too long), until this tick. */
    private final java.util.Map<UUID, Integer> ignoreUntil = new java.util.HashMap<>();
    private Action reflexEat;
    private int fleeTicks;
    private Vec3 fleeFrom;
    private int fleeRounds;
    private long lastFleeWarn;

    private int deadTicks = -1;
    private float lastHealth = -1;
    private long lastLowHealthWarn;
    private long lastHungryWarn;
    private Set<String> advancements;
    int tickCount;
    /** Last tick the fight code ran, and whether it raised a shield or drew a bow that must be put down after. */
    int combatTick;
    boolean combatUsing;
    /** Shield stays up until this tick, facing shieldFrom: an arrow is on its way. */
    int shieldUntil;
    Vec3 shieldFrom;
    private final List<Object[]> later = new ArrayList<>();
    volatile String lastDeath = "";
    /** The fake player is in the world. Updated every tick, read by the session thread. */
    volatile boolean online;

    Bot(MinecraftServer server, BotManager manager, BotManager.Record rec) {
        this.server = server;
        this.manager = manager;
        this.rec = rec;
        this.session = new BotSession(this);
    }

    UUID id() {
        return rec.uuid;
    }

    String name() {
        return rec.name;
    }

    ServerPlayer player() {
        return server.getPlayerList().getPlayer(rec.uuid);
    }

    ServerPlayer owner() {
        return server.getPlayerList().getPlayer(rec.owner);
    }

    boolean idle() {
        Action a = action;
        return a == null || a.done();
    }

    /** Runs a task on the server thread after some ticks. */
    void later(int ticks, Runnable r) {
        later.add(new Object[]{tickCount + ticks, r});
    }

    // Chat

    /** Says something in public chat like a normal player. Safe from any thread. */
    void say(String text) {
        if (text == null || text.isBlank()) return;
        server.execute(() -> {
            ServerPlayer p = player();
            Component name = p != null ? p.getDisplayName() : Component.literal(rec.name);
            for (String raw : text.split("\n")) {
                String l = com.kxinha.claudecompanion.Msg.clean(raw).strip();
                if (l.isEmpty()) continue;
                if (l.length() > 256) l = l.substring(0, 253) + "...";
                server.getPlayerList().broadcastSystemMessage(Component.translatable("chat.type.text", name, l), false);
            }
        });
    }

    // Actions

    /** Starts an action, replacing the current one. Server thread. */
    void start(Action a) {
        ServerPlayer p = player();
        stopCurrent(p, "replaced by " + a.kind);
        reflexEat = null;
        action = a;
    }

    /** Server thread. */
    void stopCurrent(ServerPlayer p, String why) {
        Action old = action;
        if (old != null) {
            if (p != null) old.cleanup(this, p);
            old.fail(why);
            old.reported.set(true);
            action = null;
        }
        if (p != null) nav.stop(p);
    }

    void setFollow(boolean on) {
        rec.follow = on;
        idleFollow = null;
        manager.save();
    }

    // Tick

    void tick() {
        tickCount++;
        for (Iterator<Object[]> it = later.iterator(); it.hasNext(); ) {
            Object[] l = it.next();
            if ((int) l[0] <= tickCount) {
                it.remove();
                try {
                    ((Runnable) l[1]).run();
                } catch (RuntimeException e) {
                    ClaudeCompanion.LOG.debug("Bot task failed", e);
                }
            }
        }
        ServerPlayer p = player();
        online = p != null;
        if (p == null) return;
        if (p.isDeadOrDying() || p.isRemoved()) {
            dead(p);
            return;
        }
        deadTicks = -1;
        reportFinished();
        try {
            brain(p);
            keepAir(p);
            if (combatUsing && combatTick < tickCount) {
                combatUsing = false;
                if (p.isUsingItem() && (Fight.blocking(p) || p.getUseItem().getItem() instanceof net.minecraft.world.item.BowItem)) p.stopUsingItem();
            }
        } catch (RuntimeException e) {
            ClaudeCompanion.LOG.warn("Claude Companion bot tick failed", e);
            Action a = action;
            if (a != null) {
                a.fail("crashed: " + e);
                a.cleanup(this, p);
            }
        }
        physics(p);
    }

    private void dead(ServerPlayer p) {
        if (deadTicks < 0) {
            deadTicks = 0;
            // die() resets the combat tracker, the last damage source still knows what happened.
            var src = p.getLastDamageSource();
            String msg = src != null ? src.getLocalizedDeathMessage(p).getString() : p.getCombatTracker().getDeathMessage().getString();
            lastDeath = msg;
            Action a = action;
            rememberDeath(p, msg, a);
            if (a != null) {
                a.fail("I died");
                a.reported.set(true);
                action = null;
            }
            nav.stop(null);
            fightTarget = null;
            reflexEat = null;
            BlockPos at = p.blockPosition();
            session.event("I died (" + msg + ") at " + Actions.fmt(at) + " in " + p.serverLevel().dimension().location()
                    + ". My items dropped there unless keepInventory is on. I respawn at my spawn point.", true);
        }
        if (++deadTicks >= 30) {
            deadTicks = -1;
            ServerPlayer n = BotCompat.respawn(p);
            lastHealth = n.getHealth();
        }
    }

    /** What it carried a moment ago; at death the items are already on the ground. */
    private String loadout = "nothing";

    private static String loadout(ServerPlayer p) {
        String weapon = Fight.weaponName(p);
        int armor = 0;
        for (ItemStack s : p.getArmorSlots()) if (!s.isEmpty()) armor++;
        return (weapon == null ? "no weapon" : weapon) + ", " + armor + " armor pieces" + (Fight.hasShield(p) ? ", a shield" : "")
                + (Fight.bowSlot(p) >= 0 ? ", a bow" : "");
    }

    /** Keeps the last deaths with what was going on, shown every turn so it can avoid the same mistake. */
    private void rememberDeath(ServerPlayer p, String msg, Action a) {
        String doing = a != null && !a.done() ? a.describe() : fightTarget != null ? "fighting" : "idle";
        long time = p.serverLevel().getDayTime();
        String entry = String.format(Locale.ROOT, "day %d %s, %s at %s in %s %s, while %s, had %s",
                time / 24000, (time % 24000) < 12500 ? "daytime" : "night", msg, Actions.fmt(p.blockPosition()),
                biome(p), p.serverLevel().dimension().location().getPath(), doing, loadout);
        synchronized (rec) {
            if (rec.deaths == null) rec.deaths = new ArrayList<>();
            rec.deaths.add(entry);
            while (rec.deaths.size() > BotManager.maxDeaths()) rec.deaths.remove(0);
        }
        manager.save();
    }

    static String biome(ServerPlayer p) {
        return p.serverLevel().getBiome(p.blockPosition()).unwrapKey()
                .map(k -> k.location().toString().replace("minecraft:", "")).orElse("unknown biome");
    }

    /** Hostile mobs within 16 blocks, grouped by kind, closest first, for the status line. */
    private static String hostiles(ServerPlayer p) {
        java.util.Map<String, Integer> count = new java.util.LinkedHashMap<>();
        List<Mob> near = p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(16),
                m -> m.isAlive() && m instanceof Enemy && m.distanceTo(p) <= 16);
        if (near.isEmpty()) return "no monsters within 16 blocks";
        near.sort(java.util.Comparator.comparingDouble(m -> m.distanceTo(p)));
        for (Mob m : near) count.merge(m.getName().getString().toLowerCase(Locale.ROOT), 1, Integer::sum);
        StringBuilder b = new StringBuilder("monsters near: ");
        int i = 0;
        for (var e : count.entrySet()) {
            if (i++ > 0) b.append(", ");
            b.append(e.getValue()).append(' ').append(e.getKey());
        }
        return b.append(String.format(Locale.ROOT, " (closest %.0f blocks)", near.get(0).distanceTo(p))).toString();
    }

    private void reportFinished() {
        Action a = action;
        if (a != null && a.done()) {
            finished.add(a);
            ServerPlayer p = player();
            if (p != null) a.cleanup(this, p);
            action = null;
        }
        for (Iterator<Action> it = finished.iterator(); it.hasNext(); ) {
            Action f = it.next();
            if (f.reported.get()) {
                it.remove();
            } else if (!f.awaited && f.reported.compareAndSet(false, true)) {
                it.remove();
                session.event("Background action " + f.kind + (f.failed ? " failed: " : " finished: ") + f.result(), true);
            }
        }
    }

    private void brain(ServerPlayer p) {
        p.zza = 0;
        p.xxa = 0;
        p.setJumping(false);

        if (tickCount % 10 == 0) loadout = loadout(p);
        watchHealth(p);
        if (tickCount % 40 == 0) watchAdvancements(p);
        if (tickCount % 100 == 0) {
            String worn = Inv.equipBestArmor(p);
            if (worn != null) session.event("Put on " + worn.replace("minecraft:", ""), false);
            if (Config.botUseShield && Inv.equipShield(p)) session.event("Put a shield in my off hand, it goes up by itself in fights.", false);
        }

        Action a = action;
        boolean canPause = a == null || a.interruptible();

        if (reflexEat == null && canPause && !inMelee(p) && wantsFood(p)) {
            if (Actions.Eat.bestFood(p, null, p.getFoodData().getFoodLevel() <= 6) >= 0) {
                if (a != null) nav.stop(p);
                reflexEat = new Actions.Eat(null);
            } else if (System.currentTimeMillis() - lastHungryWarn > 180_000 && p.getFoodData().getFoodLevel() <= 8) {
                lastHungryWarn = System.currentTimeMillis();
                session.event("I am hungry (food " + p.getFoodData().getFoodLevel() + "/20) and have no food.", true);
            }
        }
        if (reflexEat != null) {
            reflexEat.ticks++;
            reflexEat.tick(this, p);
            if (reflexEat.done()) {
                if (!reflexEat.failed) session.event("Ate: " + reflexEat.result(), false);
                reflexEat = null;
            }
            return;
        }

        if (Config.botDefend && canPause && defend(p)) return;

        if (a != null) {
            if (!(a instanceof Actions.Follow)) lastOwnActionMs = System.currentTimeMillis();
            a.ticks++;
            a.tick(this, p);
            return;
        }
        if (followsWhenIdle()) {
            if (idleFollow == null) idleFollow = new Actions.Follow(rec.owner, Config.botFollowDistance);
            idleFollow.tick(this, p);
        } else if (nav.state() == Nav.St.WORKING) {
            nav.stop(p);
        }
    }

    /**
     * Walks back to the owner only when it has nothing of its own going on: no active goal, and not in the middle of a
     * plan (a turn that already did something, or a short pause after its last action). Otherwise it stays where its
     * own actions took it, however far. An explicit follow is a real action and is not affected.
     */
    boolean followsWhenIdle() {
        if (!rec.follow) return false;
        if (rec.goalActive && !rec.goal.isBlank()) return false;
        long last = lastOwnActionMs;
        long turn = session.turnStartedAt();
        if (turn != 0 && last >= turn) return false;
        return System.currentTimeMillis() - last >= BACK_TO_OWNER_DELAY_MS;
    }

    /** Swims up when idle under water, and during actions once half the air is gone. */
    private void keepAir(ServerPlayer p) {
        if (!p.isEyeInFluid(FluidTags.WATER)) return;
        boolean busy = action != null || reflexEat != null || nav.state() == Nav.St.WORKING;
        if (!busy || p.getAirSupply() < p.getMaxAirSupply() / 2) p.setJumping(true);
    }

    private boolean wantsFood(ServerPlayer p) {
        int f = p.getFoodData().getFoodLevel();
        return f <= 14 || f < 20 && p.getHealth() < p.getMaxHealth() * 0.5f;
    }

    private void watchHealth(ServerPlayer p) {
        float h = p.getHealth();
        if (lastHealth >= 0 && h < lastHealth && h <= 8 && System.currentTimeMillis() - lastLowHealthWarn > 15_000) {
            lastLowHealthWarn = System.currentTimeMillis();
            LivingEntity by = p.getLastHurtByMob();
            session.event(String.format(Locale.ROOT, "Health low, %.0f/20%s.", h,
                    by != null ? ", hurt by " + by.getName().getString() : ""), true);
        }
        lastHealth = h;
    }

    private void watchAdvancements(ServerPlayer p) {
        Set<String> now = BotCompat.doneAdvancements(p);
        if (advancements != null) {
            for (String id : now) {
                if (!advancements.contains(id)) {
                    session.event("Advancement made: " + BotCompat.advancementTitle(server, id) + " (" + id + ")", true);
                }
            }
        }
        advancements = now;
    }

    /** Busy running away, or the mob it fights is close: no time to stop and eat. */
    private boolean inMelee(ServerPlayer p) {
        if (fleeTicks > 0) return true;
        Entity t = fightTarget == null ? null : Actions.entity(p, fightTarget);
        return t != null && t.isAlive() && t.distanceTo(p) < 6;
    }

    /**
     * Fights monsters that target the bot or its owner, the mob that just hurt it (skeletons shoot from far), and
     * monsters the owner is fighting. Runs from creepers about to blow, and backs off when nearly dead without a
     * weapon so the eating reflex can heal it. True while busy.
     */
    private boolean defend(ServerPlayer p) {
        ServerPlayer o = owner();
        if (fleeTicks > 0 && fleeFrom != null) {
            fleeTicks--;
            if (!runFrom(p, fleeFrom, o)) {
                if (Fight.hasShield(p)) {
                    // Cornered: face it behind the shield, which stops most of a blast.
                    combatTick = tickCount;
                    Body.lookAt(p, fleeFrom);
                    Fight.guard(this, p, true);
                    return true;
                }
                fleeTicks = 0;
            }
            return true;
        }
        for (Creeper c : p.serverLevel().getEntitiesOfClass(Creeper.class, p.getBoundingBox().inflate(5))) {
            if (c.getSwellDir() > 0 && c.distanceTo(p) < 4.5) {
                nav.stop(p);
                fleeFrom = c.position();
                fleeTicks = 30;
                fightTarget = null;
                return true;
            }
        }
        for (Warden w : p.serverLevel().getEntitiesOfClass(Warden.class, p.getBoundingBox().inflate(16), LivingEntity::isAlive)) {
            // Nobody wins that in melee.
            nav.stop(p);
            fleeFrom = w.position();
            fleeTicks = 60;
            fightTarget = null;
            if (System.currentTimeMillis() - lastFleeWarn > 30_000) {
                lastFleeWarn = System.currentTimeMillis();
                session.event("Running from a Warden at " + Actions.fmt(w.blockPosition()) + ", it cannot be beaten in melee. Stay quiet and away.", true);
            }
            return true;
        }
        ignoreUntil.values().removeIf(until -> until <= tickCount);
        LivingEntity t = fightTarget == null ? null : (LivingEntity) Actions.entity(p, fightTarget);
        if (t != null && (!t.isAlive() || t.level() != p.level() || t.distanceTo(p) > 24 || fightTicks > 600)) {
            if (!t.isAlive()) {
                session.event("Killed a " + t.getName().getString() + " that attacked us.", false);
                fleeRounds = 0;
            } else {
                ignoreUntil.put(t.getUUID(), tickCount + 200);
            }
            t = null;
            fightTarget = null;
            nav.stop(p);
        }
        int threats = 0;
        if (t == null) {
            LivingEntity best = null;
            for (LivingEntity m : threats(p, o)) {
                threats++;
                if (best == null || m.distanceTo(p) < best.distanceTo(p)) best = m;
            }
            if (best == null) {
                fleeRounds = 0;
                return false;
            }
            fightTarget = best.getUUID();
            fightTicks = 0;
            fightChase.reset();
            t = best;
            nav.stop(p);
        } else if (p.getHealth() <= 6) {
            threats = threats(p, o).size();
        }
        // Nearly dead with only fists, or outnumbered: back off and heal, but fight when cornered.
        if (p.getHealth() <= 6 && fleeRounds < 3 && (Fight.weaponName(p) == null || threats >= 2)) {
            fleeRounds++;
            fleeFrom = t.position();
            fleeTicks = 60;
            nav.stop(p);
            if (System.currentTimeMillis() - lastFleeWarn > 30_000) {
                lastFleeWarn = System.currentTimeMillis();
                session.event(String.format(Locale.ROOT, "Backing off from a %s, health %.0f/20%s.", t.getName().getString(), p.getHealth(),
                        Fight.weaponName(p) == null ? " and no weapon. Get a sword (stone is cheap) and some food" : ", too many of them"), true);
            }
            return true;
        }
        if (t instanceof Creeper && !Fight.wantsBow(p, t, fightChase)) {
            // Out of arrows or out of sight: never walk up to a creeper.
            fightTarget = null;
            ignoreUntil.put(t.getUUID(), tickCount + 100);
            nav.stop(p);
            return false;
        }
        fightTicks++;
        if (!Fight.tick(this, p, t, fightChase, false)) {
            ignoreUntil.put(t.getUUID(), tickCount + 200);
            fightTarget = null;
            nav.stop(p);
            return false;
        }
        return true;
    }

    /** Mobs worth fighting right now. */
    private List<LivingEntity> threats(ServerPlayer p, ServerPlayer o) {
        LivingEntity hurtBy = p.getLastHurtByMob();
        LivingEntity ownerHit = o != null && o.level() == p.level() && o.tickCount - o.getLastHurtMobTimestamp() < 100 ? o.getLastHurtMob() : null;
        List<LivingEntity> out = new ArrayList<>();
        boolean bow = Fight.bowSlot(p) >= 0;
        for (Mob m : p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(24),
                m -> m.isAlive() && (bow || !(m instanceof Creeper)) && !ignoreUntil.containsKey(m.getUUID()))) {
            if (!Actions.attackable(this, m, p) || m instanceof IronGolem) continue;
            double d = m.distanceTo(p);
            LivingEntity tg = m.getTarget();
            boolean threat = d <= 16 && (tg == p || tg != null && tg == o && m instanceof Enemy)
                    || m == hurtBy
                    || m == ownerHit && m instanceof Enemy && d <= 16;
            if (threat) out.add(m);
        }
        return out;
    }

    /** Runs away from a spot, towards the owner when that is away too, around holes and lava. False when cornered. */
    boolean runFrom(ServerPlayer p, Vec3 from, ServerPlayer o) {
        Vec3 away = p.position().subtract(from);
        double ax = away.x, az = away.z;
        if (Math.hypot(ax, az) < 0.1) {
            ax = -Math.sin(Math.toRadians(p.getYRot()));
            az = Math.cos(Math.toRadians(p.getYRot()));
        }
        List<double[]> dirs = new ArrayList<>();
        if (o != null && o.level() == p.level() && o.distanceTo(p) > 4 && o.distanceTo(p) < 48) {
            double ox = o.getX() - p.getX(), oz = o.getZ() - p.getZ();
            if (ox * ax + oz * az > 0) dirs.add(new double[]{ox, oz});
        }
        double base = Math.atan2(az, ax);
        for (double turn : new double[]{0, 0.6, -0.6, 1.2, -1.2, 1.8, -1.8}) dirs.add(new double[]{Math.cos(base + turn), Math.sin(base + turn)});
        for (double[] d : dirs) {
            if (!Fight.safeAhead(p, d[0], d[1], 3)) continue;
            Body.face(p, p.getX() + d[0], p.getZ() + d[1]);
            p.zza = 1;
            p.setSprinting(p.getFoodData().getFoodLevel() > 6);
            if (p.horizontalCollision || p.isInWater()) p.setJumping(true);
            return true;
        }
        return false;
    }

    private void physics(ServerPlayer p) {
        double x0 = p.getX(), y0 = p.getY(), z0 = p.getZ();
        p.doTick();
        if (p.isRemoved()) return;
        p.doCheckFallDamage(p.getX() - x0, p.getY() - y0, p.getZ() - z0, p.onGround());
        p.serverLevel().getChunkSource().move(p);
        if (p.isChangingDimension()) p.hasChangedDimension();
    }

    // Info for prompts and status

    private static String ranged(ServerPlayer p) {
        int arrows = Fight.arrows(p);
        boolean bow = Fight.bowSlot(p) >= 0;
        String s = bow ? ", bow with " + arrows + " arrows" : arrows > 0 ? ", " + arrows + " arrows but no bow" : "";
        return s + (Fight.hasShield(p) ? ", shield in off hand" : "");
    }

    /** One line describing the bot, for the prompt. Server thread. */
    String statusLine() {
        ServerPlayer p = player();
        if (p == null) return "[" + rec.name + " is not in the world right now]";
        ItemStack held = p.getMainHandItem();
        String weapon = Fight.weaponName(p);
        Action a = action;
        ServerPlayer o = owner();
        String ownerText;
        if (o == null) ownerText = rec.ownerName + " is offline";
        else if (o.level() != p.level()) ownerText = rec.ownerName + " is in " + o.serverLevel().dimension().location() + " at " + Actions.fmt(o.blockPosition());
        else ownerText = String.format(Locale.ROOT, "%s is %.0f blocks away at %s", rec.ownerName, p.distanceTo(o), Actions.fmt(o.blockPosition()));
        long time = p.serverLevel().getDayTime();
        return String.format(Locale.ROOT,
                "[You: %s at %s in %s (%s), health %.0f/20, food %d/20, xp level %d, holding %s, %s%s, %d free slots, %s. %s. %s. Time %d (%s), day %d.]",
                rec.name, Actions.here(p), p.serverLevel().dimension().location(), biome(p), p.getHealth(), p.getFoodData().getFoodLevel(),
                p.experienceLevel, held.isEmpty() ? "nothing" : held.getCount() + " " + Inv.id(held.getItem()).replace("minecraft:", ""),
                weapon == null ? "NO WEAPON (fists are very slow, craft a sword soon)" : "best weapon " + weapon,
                ranged(p),
                Inv.freeSlots(p), a != null && !a.done() ? "doing " + a.describe()
                        : followsWhenIdle() ? "following " + rec.ownerName + " because you have nothing else to do"
                        : rec.follow && rec.goalActive && !rec.goal.isBlank() ? "idle, staying here while you work on your goal (call follow to go with " + rec.ownerName + ")"
                        : rec.follow ? "idle, staying here for now, you walk back to " + rec.ownerName + " a few seconds after your turn ends"
                        : "idle, staying put",
                hostiles(p), ownerText, time % 24000, (time % 24000) < 12500 ? "day" : "night", time / 24000);
    }
}
