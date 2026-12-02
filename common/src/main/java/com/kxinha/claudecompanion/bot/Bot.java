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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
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
    private Action reflexEat;
    private int fleeTicks;
    private Vec3 fleeFrom;

    private int deadTicks = -1;
    private float lastHealth = -1;
    private long lastLowHealthWarn;
    private long lastHungryWarn;
    private Set<String> advancements;
    private int tickCount;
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

        watchHealth(p);
        if (tickCount % 40 == 0) watchAdvancements(p);
        if (tickCount % 100 == 0) {
            String worn = Inv.equipBestArmor(p);
            if (worn != null) session.event("Put on " + worn.replace("minecraft:", ""), false);
        }

        Action a = action;
        boolean canPause = a == null || a.interruptible();

        if (reflexEat == null && canPause && wantsFood(p)) {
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

    /** Fights monsters that target the bot or its owner, runs from creepers about to blow. True while busy. */
    private boolean defend(ServerPlayer p) {
        ServerPlayer o = owner();
        if (fleeTicks > 0 && fleeFrom != null) {
            fleeTicks--;
            Vec3 away = p.position().subtract(fleeFrom);
            Body.face(p, p.getX() + away.x, p.getZ() + away.z);
            p.zza = 1;
            p.setSprinting(true);
            if (p.horizontalCollision || p.isInWater()) p.setJumping(true);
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
        LivingEntity t = fightTarget == null ? null : (LivingEntity) Actions.entity(p, fightTarget);
        if (t != null && (!t.isAlive() || t.distanceTo(p) > 16 || fightTicks > 400)) {
            if (!t.isAlive()) session.event("Killed a " + t.getName().getString() + " that attacked us.", false);
            t = null;
            fightTarget = null;
            nav.stop(p);
        }
        if (t == null) {
            LivingEntity best = null;
            for (Mob m : p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(8),
                    m -> m.isAlive() && m instanceof Enemy && !(m instanceof Creeper))) {
                LivingEntity tg = m.getTarget();
                boolean threat = tg == p || o != null && tg == o || p.getLastHurtByMob() == m;
                if (!threat) continue;
                if (best == null || m.distanceTo(p) < best.distanceTo(p)) best = m;
            }
            if (best == null) return false;
            fightTarget = best.getUUID();
            fightTicks = 0;
            t = best;
            nav.stop(p);
        }
        fightTicks++;
        holdWeapon(p);
        double d = p.distanceTo(t);
        Body.lookAt(p, t);
        if (d > 2.8) {
            if (nav.state() != Nav.St.WORKING || fightTicks % 20 == 0) nav.go(PathSearch.near(t.getX(), t.getY(), t.getZ(), 1.8), false);
            nav.tick(p);
            Body.lookAt(p, t);
        } else {
            nav.stop(p);
            p.zza = d > 2.2 ? 0.5f : 0f;
            if (p.getAttackStrengthScale(0.5f) >= 0.95f && p.hasLineOfSight(t)) {
                p.attack(t);
                p.swing(InteractionHand.MAIN_HAND, true);
            }
        }
        return true;
    }

    static void holdWeapon(ServerPlayer p) {
        int best = -1;
        double bestDmg = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            double d = BotCompat.attackDamage(s);
            String id = BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
            if (id.contains("sword")) d += 0.5;
            if (d > bestDmg) {
                bestDmg = d;
                best = i;
            }
        }
        if (best >= 0 && best != p.getInventory().selected) Inv.select(p, best);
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

    /** One line describing the bot, for the prompt. Server thread. */
    String statusLine() {
        ServerPlayer p = player();
        if (p == null) return "[" + rec.name + " is not in the world right now]";
        ItemStack held = p.getMainHandItem();
        Action a = action;
        ServerPlayer o = owner();
        String ownerText;
        if (o == null) ownerText = rec.ownerName + " is offline";
        else if (o.level() != p.level()) ownerText = rec.ownerName + " is in " + o.serverLevel().dimension().location() + " at " + Actions.fmt(o.blockPosition());
        else ownerText = String.format(Locale.ROOT, "%s is %.0f blocks away at %s", rec.ownerName, p.distanceTo(o), Actions.fmt(o.blockPosition()));
        long time = p.serverLevel().getDayTime();
        return String.format(Locale.ROOT,
                "[You: %s at %s in %s, health %.0f/20, food %d/20, xp level %d, holding %s, %d free slots, %s. %s. Time %d (%s), day %d.]",
                rec.name, Actions.here(p), p.serverLevel().dimension().location(), p.getHealth(), p.getFoodData().getFoodLevel(),
                p.experienceLevel, held.isEmpty() ? "nothing" : held.getCount() + " " + Inv.id(held.getItem()).replace("minecraft:", ""),
                Inv.freeSlots(p), a != null && !a.done() ? "doing " + a.describe()
                        : followsWhenIdle() ? "following " + rec.ownerName + " because you have nothing else to do"
                        : rec.follow && rec.goalActive && !rec.goal.isBlank() ? "idle, staying here while you work on your goal (call follow to go with " + rec.ownerName + ")"
                        : rec.follow ? "idle, staying here for now, you walk back to " + rec.ownerName + " a few seconds after your turn ends"
                        : "idle, staying put",
                ownerText, time % 24000, (time % 24000) < 12500 ? "day" : "night", time / 24000);
    }
}
