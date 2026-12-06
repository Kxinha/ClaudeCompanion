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

    /** An action that shows no progress for this long fails by itself, so Claude replans instead of waiting on it. */
    static final int STALL_TICKS = 45 * 20;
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
    // Breathing reflex: swims to the nearest air when the air bar runs low, whatever it is doing.
    private boolean surfacing;
    private int airSpotY;
    private int surfaceTicks;
    private Body.Digger airDigger;
    private Action airAction;
    private int airDives;
    private long lastAirWarn;
    private int lastTorchTick;
    /** Blocks it dug out of the ground (not trees), oldest first, so fill_holes can put them back. */
    final java.util.LinkedHashSet<Long> dug = new java.util.LinkedHashSet<>();
    /** Failed tool calls and failure reasons, counted, so it notices when it repeats a mistake. Any thread, synchronized. */
    final java.util.LinkedHashMap<String, Integer> failMemo = new java.util.LinkedHashMap<>();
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
    /** Heavy melee mob id to the tick its swing cooldown ends, seen from its last swing. */
    final java.util.Map<Integer, Integer> swingWindow = new java.util.HashMap<>();
    /** Side it steps to when dodging arrows, flipped now and then. */
    int strafeDir = 1;
    /** Blocks still to put under itself while pillaring away from a crowd, and the spot it started from. */
    private int pillarLeft;
    private BlockPos pillarBase;
    private int pillarTicks;
    private Vanilla.Bunker bunker;
    private int bunkerEnd = -1000;
    private BlockPos clutchWater;
    private int clutchTicks;
    private boolean fallLogged;
    private Vec3 fallFrom;
    private static final boolean DEBUG_HURT = Boolean.getBoolean("claudecompanion.debugHurt");
    /** Top of the pillar it waits on until it healed or the crowd is gone. */
    private BlockPos perch;
    private int perchQuiet;
    private int pillarHeight;
    /** Ticks the swing has been ready on the pillar, for the jump hit fallback. */
    private int perchReady;
    /** Ticks on the pillar with nothing in reach to hit. */
    private int perchIdle;
    /** Last tick it swung from the pillar or had nothing in reach. */
    private int perchSwing;
    /** Pillar it is taking down again after the fight, top block first, and for how long. */
    private BlockPos unpillar;
    private int unpillarHeight;
    private int unpillarTicks;
    private Body.Digger unpillarDigger;
    /** Running from a Warden: a real path away, not a straight line into a cave wall, and never a pillar. */
    private boolean fleeWarden;
    private int wardenNavFailed = -1000;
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

    /** The current action in a few words, empty when idle. */
    String doing() {
        Action a = action;
        return a != null && !a.done() ? a.describe() : "";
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

    void setGuard(boolean on) {
        rec.guard = on;
        if (on) rec.follow = true;
        idleFollow = null;
        manager.save();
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
        if (tickCount % 20 == 0) {
            String worn = Inv.equipBestArmor(p);
            if (worn != null) session.event("Put on " + worn.replace("minecraft:", ""), false);
            if (Config.botUseShield && Inv.equipShield(p)) session.event("Put a shield in my off hand, it goes up by itself in fights.", false);
        }

        Action a = action;
        boolean canPause = a == null || a.interruptible();

        if (breathe(p, a)) return;
        if (tickCount % 20 == 0 && Config.botAutoTorch) autoTorch(p);
        if (tickCount % 20 == 10) Tfc.autoTongs(p);
        if (tickCount % 100 == 50) scanPlaces(p);
        if (lootAfter != 0 && tickCount >= lootAfter && fightTarget == null && reflexEat == null) {
            // Picks up what the mob it just killed dropped, quietly, like a player would. Any real action replaces it.
            lootAfter = 0;
            boolean guardFollow = rec.guard && action instanceof Actions.Follow && !action.done();
            if (idle() || guardFollow) {
                // While guarding, idle following takes over again once the loot is picked up.
                if (guardFollow) stopCurrent(p, "picking up loot");
                Action loot = new Actions.Collect(s -> true, 8);
                loot.reported.set(true);
                action = loot;
            }
        }

        if (reflexEat == null && canPause && !inMelee(p) && wantsFood(p)) {
            if (Actions.Eat.bestFood(p, null, Actions.Eat.mayEatBad(p)) >= 0) {
                if (a != null) nav.stop(p);
                reflexEat = new Actions.Eat(null);
            } else if (System.currentTimeMillis() - lastHungryWarn > 180_000 && p.getFoodData().getFoodLevel() <= 8) {
                lastHungryWarn = System.currentTimeMillis();
                session.event("I am hungry (food " + p.getFoodData().getFoodLevel() + "/20) and have no food.", true);
            }
        }
        BlockPos poured = Vanilla.clutch(p);
            if (poured != null) {
                clutchWater = poured;
                clutchTicks = 0;
                session.event("Fell from high up: poured my water bucket just before landing, no fall damage.", false);
                return;
            }
            if (clutchWater != null && (++clutchTicks > 100 || Vanilla.scoopClutch(p, clutchWater))) clutchWater = null;
            if (Vanilla.escapeLava(p) || Vanilla.escapeFire(p)) return;
        // Not while it makes obsidian on purpose from a lava pool.
        if (Config.botDefend && !(action != null && action.kind.equals("nether_portal")) && Vanilla.plugLava(this, p)) return;
        if (Config.botDefend && tickCount - combatTick < 60 && p.serverLevel().dimension() == net.minecraft.world.level.Level.NETHER
                && Vanilla.railEdges(this, p)) return;
        if (reflexEat != null && bunker != null && inMelee(p)) {
            // Something reached the gap mid bite: shield and sword first, eat when it is gone.
            if (p.isUsingItem()) p.stopUsingItem();
            reflexEat = null;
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

        if (Config.botDefend && Vanilla.deflectFireball(p)) return;
        if (Config.botDefend && canPause && !(action != null && !action.done() && action.ownsCombat()) && defend(p)) {
            // Fighting near the edges of fortress bridges: never slide off by accident.
            if (fleeTicks == 0 && p.serverLevel().dimension() == net.minecraft.world.level.Level.NETHER) Fight.brake(p);
            return;
        }

        if (a != null) {
            if (!(a instanceof Actions.Follow)) lastOwnActionMs = System.currentTimeMillis();
            a.ticks++;
            a.tick(this, p);
            if (tickCount % 20 == 0 && !a.done() && a.watched() && a.stalled(p, 20, STALL_TICKS)) {
                a.cleanup(this, p);
                a.fail("stopped by itself, nothing changed for " + STALL_TICKS / 20 + " seconds" + (a.status.isEmpty() ? "" : " (stuck at " + a.status + ")")
                        + ". Now at " + Actions.here(p) + ". Do not repeat the same call: pick another target or spot, go around or dig through "
                        + "what blocks the way, or get what is missing first" + a.gained(p));
            }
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
        if (rec.goalActive && !rec.goal.isBlank() && !rec.guard) return false;
        long last = lastOwnActionMs;
        long turn = session.turnStartedAt();
        if (turn != 0 && last >= turn) return false;
        return System.currentTimeMillis() - last >= (rec.guard ? 2_000 : BACK_TO_OWNER_DELAY_MS);
    }

    /** Swims up when idle under water, and during actions once half the air is gone. */
    private void keepAir(ServerPlayer p) {
        if (surfacing || !p.isEyeInFluid(FluidTags.WATER)) return;
        boolean busy = action != null || reflexEat != null || nav.state() == Nav.St.WORKING;
        if (!busy || p.getAirSupply() < p.getMaxAirSupply() / 2) p.setJumping(true);
    }

    private static boolean waterBreathing(ServerPlayer p) {
        return p.hasEffect(net.minecraft.world.effect.MobEffects.WATER_BREATHING) || p.hasEffect(net.minecraft.world.effect.MobEffects.CONDUIT_POWER);
    }

    /**
     * Drowning was its most common death: mine and collect_items walked it into flooded caves and it held its breath
     * until it died. Once a bit more than half the air is gone it drops everything, swims (digging if needed) to the
     * nearest spot where the head is in the open air, and stays there until the air bar is full again. True while busy.
     */
    private boolean breathe(ServerPlayer p, Action a) {
        boolean under = p.isEyeInFluid(FluidTags.WATER);
        int air = p.getAirSupply(), max = p.getMaxAirSupply();
        if (!surfacing) {
            if (!under || waterBreathing(p)) return false;
            // Turn back at a bit more than half the air, or earlier when the way back to air is long
            // (about half a second per block swum, plus a margin).
            int[] found = null;
            boolean go = air <= max * 0.55;
            if (!go && tickCount % 10 == 0) {
                found = World.nearestAirDist(p, 24, 6000);
                go = found == null ? air <= max * 0.8 : air <= found[3] * 13 + 60;
            }
            if (!go) return false;
            surfacing = true;
            surfaceTicks = 0;
            nav.stop(p);
            if (reflexEat != null) {
                p.stopUsingItem();
                reflexEat = null;
            }
            if (found == null) found = World.nearestAirDist(p, 24, 6000);
            BlockPos spot = found == null ? null : new BlockPos(found[0], found[1], found[2]);
            airSpotY = spot == null ? Integer.MAX_VALUE : spot.getY();
            if (spot != null) nav.go(PathSearch.near(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 0.6), true);
            if (a != null && !(a instanceof Actions.Follow)) {
                if (a == airAction) airDives++;
                else {
                    airAction = a;
                    airDives = 1;
                }
                if (airDives >= 2 && a.interruptible()) {
                    a.fail("I ran out of air twice doing this and swam up to breathe. The spot is under water: work from dry land, "
                            + "block the water with dirt or cobblestone first (place_block on the water), or do it somewhere else");
                }
            }
            if (System.currentTimeMillis() - lastAirWarn > 20_000) {
                lastAirWarn = System.currentTimeMillis();
                session.event("Running out of air under water at " + Actions.here(p) + ", swimming up to breathe"
                        + (spot == null ? " (no open air found nearby, digging up)" : " at " + Actions.fmt(spot)) + ".", false);
            }
        }
        surfaceTicks++;
        if (!under) {
            // Head in the air: wait for the air bar to fill, keeping the head up.
            if (airDigger != null) {
                airDigger.cancel(p);
                airDigger = null;
            }
            nav.stop(p);
            if (p.isInWater()) p.setJumping(true);
            if (air >= max - 10 || surfaceTicks > 400) {
                surfacing = false;
                return false;
            }
            return true;
        }
        if (surfaceTicks > 600) {
            // Something is badly wrong; let the other reflexes try.
            surfacing = false;
            nav.stop(p);
            return false;
        }
        if (airDigger != null) {
            int r = airDigger.tick(p, new StringBuilder());
            if (r == 0) return true;
            airDigger = null;
        }
        if (nav.state() == Nav.St.WORKING) {
            nav.tick(p);
            if (airSpotY >= p.getY() - 0.5) p.setJumping(true);
        } else {
            // No path or already there: swim straight up, and dig through a ceiling of natural blocks.
            p.setJumping(true);
            BlockPos head = BlockPos.containing(p.getX(), p.getEyeY() + 0.6, p.getZ());
            World w = new World(p.serverLevel());
            if (!w.passable(head.getX(), head.getY(), head.getZ()) && w.diggable(head.getX(), head.getY(), head.getZ(), true)) airDigger = new Body.Digger(head);
        }
        return true;
    }

    /** Lights up dark places it walks through (caves, inside buildings at night) with torches it carries. */
    private void autoTorch(ServerPlayer p) {
        if (tickCount - combatTick < 60 || fleeTicks > 0 || !p.onGround() || p.isInWater() || p.isUsingItem()) return;
        if (tickCount - lastTorchTick < 60) return;
        var lvl = p.serverLevel();
        BlockPos feet = p.blockPosition();
        if (lvl.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, feet) > 3) return;
        // Outside the sun or moon does the job and torches everywhere would just be litter.
        if (lvl.getBrightness(net.minecraft.world.level.LightLayer.SKY, feet) > 7) return;
        if (lvl.dimensionType().hasCeiling() && lvl.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, feet) > 0) return;
        java.util.function.Predicate<ItemStack> torch = s -> s.is(net.minecraft.world.item.Items.TORCH);
        if (Inv.find(p, torch) < 0) return;
        World w = new World(lvl);
        BlockPos spot = null;
        for (BlockPos c : new BlockPos[]{feet.north(), feet.south(), feet.east(), feet.west(),
                feet.north().east(), feet.north().west(), feet.south().east(), feet.south().west()}) {
            var s = lvl.getBlockState(c);
            if (!s.isAir() || !w.floor(c.getX(), c.getY() - 1, c.getZ())) continue;
            if (!lvl.getBlockState(c.below()).isFaceSturdy(lvl, c.below(), net.minecraft.core.Direction.UP)) continue;
            if (p.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(c))) continue;
            spot = c;
            break;
        }
        if (spot == null) return;
        var inv = p.getInventory();
        int was = inv.selected;
        ItemStack wasItem = inv.getItem(was);
        Inv.hold(p, torch);
        String err = Body.place(p, spot);
        // Give back whatever it was holding (a pickaxe in the middle of mining).
        int back = -1;
        for (int i = 0; i < 9; i++) if (inv.getItem(i) == wasItem) back = i;
        if (back >= 0) inv.selected = back;
        else inv.selected = was;
        lastTorchTick = tickCount;
        if (err != null) lastTorchTick += 200;
    }

    private boolean wantsFood(ServerPlayer p) {
        int f = p.getFoodData().getFoodLevel();
        // Health only comes back with food at 18 or more, so a hurt bot tops up early.
        return f <= 14 || f < 18 && p.getHealth() < p.getMaxHealth() * 0.8f || f < 20 && p.getHealth() < p.getMaxHealth() * 0.5f;
    }

    private void watchHealth(ServerPlayer p) {
        float h = p.getHealth();
        if (DEBUG_HURT && p.fallDistance > 4 && !fallLogged) {
            fallLogged = true;
            System.out.printf(Locale.ROOT, "[cc-fall] at %.1f %.1f %.1f from %s motion %s hurtTime=%d last=%s state=%s%n", p.getX(), p.getY(), p.getZ(), fallFrom,
                    p.getDeltaMovement(), p.hurtTime, p.getLastDamageSource() == null ? "-" : p.getLastDamageSource().getMsgId(),
                    bunker != null ? "bunker" : perch != null ? "perch" : pillarLeft > 0 ? "pillar" : unpillar != null ? "unpillar" : fleeTicks > 0 ? "flee" : fightTarget != null ? "fight" : action == null ? "idle" : action.kind + ":" + action.status);
        }
        if (p.onGround()) {
            fallLogged = false;
            fallFrom = p.position();
        }
        if (DEBUG_HURT && lastHealth >= 0 && h < lastHealth) {
            var src = p.getLastDamageSource();
            System.out.printf(Locale.ROOT, "[cc-hurt] %.1f -> %.1f %s by %s fire=%b block=%b wither=%b action=%s%n", lastHealth, h,
                    src == null ? "?" : src.getMsgId(), src == null || src.getEntity() == null ? "-" : src.getEntity().getName().getString(),
                    p.isOnFire(), p.isBlocking(), p.hasEffect(net.minecraft.world.effect.MobEffects.WITHER),
                    bunker != null ? "bunker" : perch != null ? "perch" : fleeTicks > 0 ? "flee" : fightTarget != null ? "fight" : action == null ? "idle" : action.kind);
        }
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
        if (perch != null) return false;
        if (bunker != null) {
            // Walled in, fightTarget is cleared: what counts is a mob that can reach it through a gap or the open front.
            return !p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(3),
                    m -> m.isAlive() && m.getTarget() == p && m.distanceTo(p) < 2.8 && !(m instanceof net.minecraft.world.entity.monster.Blaze)).isEmpty();
        }
        if (fleeTicks > 0) {
            for (Mob m : p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(9), m -> m.isAlive() && m.getTarget() == p)) {
                if (m.distanceTo(p) < 8) return true;
            }
            return fleeFrom != null && fleeFrom.distanceTo(p.position()) < 8;
        }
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
        if (pillarLeft > 0) return pillarTick(p);
        if (bunker != null) {
            if (bunker.tick(this, p, p.getHealth() >= 16 || !canHeal(p))) {
                combatTick = tickCount;
                return true;
            }
            if (!bunker.placed.isEmpty()) session.event("Left the shelter at " + Actions.fmt(bunker.at) + ", health " + Math.round(p.getHealth()) + "/20.", false);
            bunker = null;
            bunkerEnd = tickCount;
        }
        if (perch != null && perchTick(p)) return true;
        if (unpillar != null && unpillarTick(p)) return true;
        if (fleeTicks > 0 && fleeFrom != null) {
            fleeTicks--;
            if (fleeWarden && tickCount - wardenNavFailed > 40) {
                if (wardenRun(p)) {
                    // Runs the whole path out to a safe distance, not just while it is in sight
                    if (fleeTicks == 0 && fleeFrom.distanceTo(p.position()) < 28 && nav.state() == Nav.St.WORKING) fleeTicks = 1;
                    else if (fleeTicks == 0) nav.stop(p);
                    return true;
                }
                wardenNavFailed = tickCount;
                nav.stop(p);
            }
            if (!runFrom(p, fleeFrom, o)) {
                // A pillar is no use against a Warden, its sonic boom reaches up there.
                if (!fleeWarden && meleeCrowd(p, 5) >= 1 && startPillar(p)) {
                    fleeTicks = 0;
                    session.event("Cornered at " + Actions.fmt(p.blockPosition()) + ": pillared up out of reach to heal.", true);
                    return true;
                }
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
            // Early in the fuse, a charged sword hit knocks it back and the fuse stops: hit instead of running.
            boolean hitFirst = Fight.meleeCreeper(p) && c.getSwelling(1f) < 0.45f && p.getAttackStrengthScale(0.5f) >= 0.9f
                    && Fight.reach(p, c) <= Fight.REACH + 0.6 && p.hasLineOfSight(c);
            if (hitFirst) {
                Fight.holdWeapon(p);
                Body.lookAt(p, c);
                if (Fight.reach(p, c) <= Fight.REACH) {
                    if (Fight.blocking(p)) p.stopUsingItem();
                    p.setSprinting(true);
                    p.attack(c);
                    p.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
                    p.setSprinting(false);
                    fightTarget = c.getUUID();
                    fightChase.backoff = 14;
                } else {
                    p.zza = 1;
                }
                combatTick = tickCount;
                return true;
            }
            if (c.getSwellDir() > 0 && c.distanceTo(p) < 4.5) {
                nav.stop(p);
                fleeFrom = c.position();
                fleeTicks = 30;
                fleeWarden = false;
                fightTarget = null;
                return true;
            }
        }
        for (Warden w : p.serverLevel().getEntitiesOfClass(Warden.class, p.getBoundingBox().inflate(16), LivingEntity::isAlive)) {
            // Nobody wins that in melee, and its sonic boom goes through walls and pillars: get far away.
            if (!fleeWarden || fleeFrom == null || fleeFrom.distanceTo(w.position()) > 4) nav.stop(p);
            fleeFrom = w.position();
            fleeTicks = 60;
            fleeWarden = true;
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
                if (DEBUG_HURT) System.out.printf(Locale.ROOT, "[cc-kill] %s at %.1f %.1f %.1f lost=%s me=%.1f %.1f %.1f credit=%s removed=%s cause=%s%n",
                        t.getName().getString(), t.getX(), t.getY(), t.getZ(), Fight.dropLost(t), p.getX(), p.getY(), p.getZ(),
                        t.getKillCredit() == null ? "-" : t.getKillCredit().getName().getString(), t.getRemovalReason(),
                        t.getLastDamageSource() == null ? "-" : t.getLastDamageSource().getMsgId());
                fleeRounds = 0;
                if (idle() || rec.guard && action instanceof Actions.Follow) lootAfter = tickCount + 15;
            } else {
                ignoreUntil.put(t.getUUID(), tickCount + 200);
            }
            t = null;
            fightTarget = null;
            nav.stop(p);
        }
        int threats = 0;
        boolean heavyClose = (t == null || !Fight.heavyHitter(t)) && tickCount % 4 == 0
                && !p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(3.5),
                        m -> m.isAlive() && m.getTarget() == p && Fight.heavyHitter(m)).isEmpty();
        if (t == null || fightTicks % 20 == 19 || heavyClose) {
            // Who first: what attacks it, shooters, a creeper coming close, the nearly dead; then the nearest.
            LivingEntity best = null;
            double bestScore = Double.MAX_VALUE;
            for (LivingEntity m : threats(p, o)) {
                threats++;
                double sc = targetScore(p, m);
                if (sc < bestScore) {
                    bestScore = sc;
                    best = m;
                }
            }
            if (best == null && t == null) {
                fleeRounds = 0;
                return false;
            }
            if (best != null && (t == null || best != t && bestScore < targetScore(p, t) - 3)) {
                fightTarget = best.getUUID();
                fightTicks = 0;
                fightChase.reset();
                t = best;
                nav.stop(p);
            }
        } else if (p.getHealth() <= 6) {
            threats = threats(p, o).size();
        }
        // Nearly dead with only fists, outnumbered, or very low against a mob that is not almost dead itself:
        // back off and heal (the eating reflex works during the retreat), but fight when cornered.
        float hp = p.getHealth();
        boolean nearlyDead = hp <= 4 && t.getHealth() > 4;
        boolean weak = hp <= 6 && (Fight.weaponName(p) == null || threats >= 2 || t.getHealth() > 10);
        // Spiders climb, a pillar does not help against them.
        int crowd = meleeCrowd(p, 6, false);
        // A good player does not trade hits with a horde: two or three blocks up, they crowd under the pillar
        // and get hit from above where they cannot hit back.
        boolean horde = crowd >= 4 || crowd >= 3 && hp <= 14 || (nearlyDead || weak) && crowd >= 2;
        boolean blazes = !p.serverLevel().getEntitiesOfClass(net.minecraft.world.entity.monster.Blaze.class, p.getBoundingBox().inflate(20), LivingEntity::isAlive).isEmpty();
        if (!(t instanceof Creeper) && horde && !blazes && startPillar(p)) {
            session.event(String.format(Locale.ROOT, "%d monsters at once with health %.0f: pillared %d up out of their reach, "
                    + "I hit them from up here and heal before I come down.", crowd, hp, pillarHeight), true);
            return true;
        }
        // Running from a blaze or a ghast does not help: they fly after it and keep shooting. Shield up and fight.
        boolean flier = t instanceof net.minecraft.world.entity.monster.Blaze || t instanceof net.minecraft.world.entity.monster.Ghast;
        // Low where running is no use (fliers, the Nether): wall in with blocks and eat.
        boolean nether = p.serverLevel().dimension() == net.minecraft.world.level.Level.NETHER;
        // Two or more hard melee hitters in the Nether: into a nook, walls on three sides and a roof, front to them.
        if (nether && Fight.hasShield(p) && Fight.heavyHitter(t) && tickCount - bunkerEnd > 100 && hp > 8
                && p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(8),
                        m -> m.isAlive() && m.getTarget() == p && Fight.heavyHitter(m)).size() >= 2
                && (bunker = Vanilla.Bunker.start(p, net.minecraft.core.Direction.getNearest(t.getX() - p.getX(), 0, t.getZ() - p.getZ()))) != null) {
            nav.stop(p);
            fightTarget = null;
            bunkerEnd = tickCount;
            session.event(String.format(Locale.ROOT, "Several %ss at once: walled in on three sides at %s to take them one at a time.",
                    t.getName().getString(), Actions.fmt(p.blockPosition())), false);
            return true;
        }
        if (!(t instanceof Creeper) && hp <= (nether || p.hasEffect(net.minecraft.world.effect.MobEffects.WITHER) ? 12 : 8) && (flier || blazes || nether) && canHeal(p) && tickCount - bunkerEnd > 100
                && (bunker = Vanilla.Bunker.start(p)) != null) {
            nav.stop(p);
            fightTarget = null;
            bunkerEnd = tickCount;
            session.event(String.format(Locale.ROOT, "Health %.0f/20 next to a %s: walled myself in at %s to eat and heal.", hp, t.getName().getString(),
                    Actions.fmt(p.blockPosition())), true);
            return true;
        }
        if (flier && (nearlyDead || weak || hp <= 8) && meleeCrowd(p, 4) == 0 && Vanilla.takeCover(this, p)) return true;
        if (fleeRounds < 4 && !(t instanceof Creeper) && !flier && (nearlyDead || weak)) {
            fleeRounds++;
            fleeFrom = t.position();
            fleeTicks = 60;
            fleeWarden = false;
            nav.stop(p);
            if (System.currentTimeMillis() - lastFleeWarn > 30_000) {
                lastFleeWarn = System.currentTimeMillis();
                session.event(String.format(Locale.ROOT, "Backing off from a %s, health %.0f/20%s.", t.getName().getString(), p.getHealth(),
                        Fight.weaponName(p) == null ? " and no weapon. Get a sword (stone is cheap) and some food"
                                : threats >= 2 ? ", too many of them" : ", too hurt to win this one. Eat and heal before fighting again"), true);
            }
            return true;
        }
        if (t instanceof Creeper && !Fight.wantsBow(p, t, fightChase) && !Fight.meleeCreeper(p)) {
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

    /** Lower is attacked first. */
    private double targetScore(ServerPlayer p, LivingEntity m) {
        double d = m.distanceTo(p);
        double sc = d;
        if (m instanceof Mob mob && mob.getTarget() == p) sc -= 3;
        if (Fight.shooter(m)) sc -= 2;
        // Whatever is about to hit it in melee comes before a shooter far away.
        else if (m instanceof Mob mob && mob.getTarget() == p && d < 4) sc -= 5;
        if (m instanceof Creeper && d < 7) sc -= 4;
        if (m.getHealth() <= 6) sc -= 2;
        // A wither skeleton or the like right on it hits for a quarter of its health: it goes first, shield towards it.
        if (Fight.heavyHitter(m) && m instanceof Mob mob && mob.getTarget() == p && d < 3.5) sc -= 10;
        return sc;
    }

    /** Melee monsters close by that are after it (shooters and creepers do not count). */
    private int meleeCrowd(ServerPlayer p, double r) {
        return meleeCrowd(p, r, true);
    }

    private int meleeCrowd(ServerPlayer p, double r, boolean climbers) {
        int n = 0;
        for (Mob m : p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(r),
                m -> m.isAlive() && m instanceof Enemy && m.getTarget() == p)) {
            if (m instanceof Creeper || Fight.shooter(m)) continue;
            if (!climbers && m instanceof net.minecraft.world.entity.monster.Spider) continue;
            if (m.distanceTo(p) <= r) n++;
        }
        return n;
    }

    /**
     * How high the pillar must be. A zombie reaches a player whose feet are less than about two blocks above its own,
     * so 2 is enough on flat ground; with a ledge one block up right next to it, a mob standing there would still
     * reach the top, so it goes 3.
     */
    private static int pillarHeightAt(ServerPlayer p) {
        World w = new World(p.serverLevel());
        BlockPos b = p.blockPosition();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int dy = 1; dy <= 2; dy++) {
                    if (w.standable(b.getX() + dx, b.getY() + dy, b.getZ() + dz)) return 3;
                }
            }
        }
        return 2;
    }

    /** Starts building a pillar under itself, the old trick against zombies. False when it cannot. */
    private boolean startPillar(ServerPlayer p) {
        if (perch != null || !p.onGround() || p.isInWater() || p.onClimbable()) return false;
        int h = pillarHeightAt(p);
        if (Inv.count(p, Inv.JUNK) < h) return false;
        if (!p.serverLevel().noCollision(p, p.getBoundingBox().move(0, h + 0.5, 0))) return false;
        nav.stop(p);
        if (action != null && !action.done() && !action.resumesAfterPillar()) stopCurrent(p, "surrounded, pillared up to survive");
        pillarBase = p.blockPosition();
        pillarHeight = h;
        pillarLeft = h;
        pillarTicks = 0;
        unpillar = null;
        fightTarget = null;
        combatTick = tickCount;
        return true;
    }

    private boolean pillarTick(ServerPlayer p) {
        combatTick = tickCount;
        p.zza = 0;
        p.xxa = 0;
        p.setSprinting(false);
        if (++pillarTicks > 40 * pillarHeight) {
            pillarLeft = 0;
            return false;
        }
        int placed = pillarHeight - pillarLeft;
        BlockPos cell = pillarBase.above(placed);
        // Hits knock it sideways while it builds: steer back over the column, and give up once it is off it.
        double ox = pillarBase.getX() + 0.5 - p.getX(), oz = pillarBase.getZ() + 0.5 - p.getZ();
        if (Math.abs(ox) > 0.75 || Math.abs(oz) > 0.75) {
            pillarLeft = 0;
            return false;
        }
        if (ox * ox + oz * oz > 0.01) {
            double yaw = Math.toRadians(p.getYRot()), sin = Math.sin(yaw), cos = Math.cos(yaw);
            p.xxa = (float) Math.max(-1, Math.min(1, (ox * cos + oz * sin) * 5));
            p.zza = (float) Math.max(-1, Math.min(1, (oz * cos - ox * sin) * 5));
        }
        if (p.onGround() && p.getY() < cell.getY() + 0.5) p.setJumping(true);
        if (p.getY() >= cell.getY() + 1.0) {
            Body.lookAt(p, Vec3.atCenterOf(cell));
            Inv.hold(p, Inv.JUNK);
            if (Body.place(p, cell) == null) pillarLeft--;
        }
        if (pillarLeft == 0) {
            perch = pillarBase.above(pillarHeight);
            perchQuiet = 0;
            perchReady = 0;
            perchIdle = 0;
            perchSwing = tickCount;
        }
        return true;
    }

    /** It heals while it waits: food 18 or more, or food to eat (rotten flesh counts when hurt). */
    static boolean canHeal(ServerPlayer p) {
        return p.getFoodData().getFoodLevel() >= 18 || Actions.Eat.bestFood(p, null, Actions.Eat.mayEatBad(p)) >= 0;
    }

    /**
     * On the pillar: jump hits on whatever crowds below (they cannot hit back), let the eating reflex heal, and come
     * down once they are gone and it healed, or when healing is not possible. Then it takes the pillar down again.
     */
    private boolean perchTick(ServerPlayer p) {
        if (p.blockPosition().distManhattan(perch) > 1 || p.getY() < perch.getY() - 0.5) {
            perch = null;
            return false;
        }
        combatTick = tickCount;
        p.zza = 0;
        p.xxa = 0;
        p.setSprinting(false);
        int crowd = meleeCrowd(p, 8);
        perchQuiet = crowd == 0 ? perchQuiet + 1 : 0;
        float hp = p.getHealth();
        boolean healed = hp >= 16 || !canHeal(p);
        // A last one it can reach from up here dies up here too; only one that stays out of reach brings it down.
        // Ten seconds with a mob in reach and not one swing: something is off, fight it out on the ground.
        boolean stuck = tickCount - perchSwing > 200 && healed;
        if (perchQuiet > 60 && (healed || perchQuiet > 1200) || hp >= 18 && crowd <= 1 && perchIdle > 60 || stuck) {
            session.event("Coming down from the pillar at " + Actions.fmt(perch) + ", health " + Math.round(hp) + "/20.", false);
            if (crowd == 0) {
                unpillar = pillarBase;
                unpillarHeight = pillarHeight;
                unpillarTicks = 0;
                unpillarDigger = null;
            }
            perch = null;
            return false;
        }
        // Shooters reach it up here: deal with them normally.
        if (Fight.shooterAiming(p) != null) {
            perch = null;
            return false;
        }
        LivingEntity best = null;
        for (Mob m : p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(5), m -> m.isAlive() && m instanceof Enemy)) {
            if (Fight.reach(p, m) > Fight.REACH + 0.6 || !p.hasLineOfSight(m) || m instanceof Creeper && !Fight.meleeCreeper(p)) continue;
            // The weakest first: one dead mob is one less hitting the pillar crowd.
            if (best == null || m.getHealth() < best.getHealth()) best = m;
        }
        if (best == null) {
            perchReady = 0;
            perchIdle++;
            perchSwing = tickCount;
            return true;
        }
        perchIdle = 0;
        Fight.holdWeapon(p);
        Body.lookAt(p, best);
        float strength = p.getAttackStrengthScale(0.5f);
        if (strength >= 0.95f) perchReady++;
        boolean inReach = Fight.reach(p, best) <= Fight.REACH;
        boolean falling = !p.onGround() && p.fallDistance > 0;
        boolean jumps = Fight.headroom(p) && perchReady <= 12;
        if (inReach && (falling && strength >= 0.9f || p.onGround() && strength >= 0.95f && !jumps)) {
            if (Fight.blocking(p)) p.stopUsingItem();
            Fight.noSweep(p, best);
            p.attack(best);
            p.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
            perchReady = 0;
            perchSwing = tickCount;
        } else if (jumps && p.onGround() && strength >= 0.7f) {
            // Straight up and down on the pillar: the hit lands while falling, a critical one.
            p.setJumping(true);
        }
        return true;
    }

    /** Digs its own pillar away from the top, like a player tidying up, and gets the blocks back. */
    private boolean unpillarTick(ServerPlayer p) {
        BlockPos base = unpillar;
        if (++unpillarTicks > 40 * unpillarHeight || meleeCrowd(p, 6) > 0 || p.isInWater()) {
            unpillar = null;
            return false;
        }
        combatTick = tickCount;
        p.zza = 0;
        p.xxa = 0;
        if (!p.onGround()) return true;
        BlockPos feet = BlockPos.containing(p.getX(), p.getY() + 0.05, p.getZ());
        if (feet.getX() != base.getX() || feet.getZ() != base.getZ() || feet.getY() <= base.getY() || feet.getY() > base.getY() + unpillarHeight) {
            unpillar = null;
            return false;
        }
        BlockPos under = feet.below();
        if (unpillarDigger == null) {
            net.minecraft.world.level.block.state.BlockState st = p.serverLevel().getBlockState(under);
            if (!Inv.JUNK.test(new ItemStack(st.getBlock().asItem()))) {
                unpillar = null;
                return false;
            }
            unpillarDigger = new Body.Digger(under);
        }
        int r = unpillarDigger.tick(p, new StringBuilder());
        if (r != 0) unpillarDigger = null;
        if (r < 0) unpillar = null;
        return unpillar != null;
    }

    /** Runs a real path away from the Warden, at least 28 blocks. False when no way is found. */
    private boolean wardenRun(ServerPlayer p) {
        combatTick = tickCount;
        if (nav.state() != Nav.St.WORKING) {
            if (fleeFrom.distanceTo(p.position()) >= 28) return true;
            nav.go(PathSearch.away(fleeFrom.x, fleeFrom.y, fleeFrom.z, 30), false);
        }
        Nav.St st = nav.tick(p);
        if (st == Nav.St.FAILED) return false;
        p.setSprinting(p.getFoodData().getFoodLevel() > 6 && !p.isInWater());
        return true;
    }

    /** Mobs worth fighting right now. */
    private List<LivingEntity> threats(ServerPlayer p, ServerPlayer o) {
        LivingEntity hurtBy = p.getLastHurtByMob();
        LivingEntity ownerHit = o != null && o.level() == p.level() && o.tickCount - o.getLastHurtMobTimestamp() < 100 ? o.getLastHurtMob() : null;
        List<LivingEntity> out = new ArrayList<>();
        boolean bow = Fight.bowSlot(p) >= 0;
        boolean melee = Fight.meleeCreeper(p);
        boolean guarding = rec.guard && o != null && o.level() == p.level() && !o.isSpectator();
        for (Mob m : p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(24),
                m -> m.isAlive() && (bow || melee || !(m instanceof Creeper)) && !ignoreUntil.containsKey(m.getUUID()))) {
            if (!Actions.attackable(this, m, p) || m instanceof IronGolem) continue;
            double d = m.distanceTo(p);
            LivingEntity tg = m.getTarget();
            boolean threat = d <= 16 && (tg == p || tg != null && tg == o && m instanceof Enemy)
                    || m == hurtBy
                    || m == ownerHit && m instanceof Enemy && d <= 16
                    || guarding && m instanceof Enemy && !(tg == null && (m instanceof net.minecraft.world.entity.NeutralMob
                        || m instanceof net.minecraft.world.entity.monster.piglin.AbstractPiglin))
                        && m.distanceTo(o) <= 12 && d <= 20 && m.hasLineOfSight(o);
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
            if (!Fight.safeAhead(p, d[0], d[1], 3) || Fight.lavaEdge(p, d[0], d[1], 3)) continue;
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
    // Place memory

    private static final int MAX_PLACES = 48;

    /** The kind of useful block at a spot, or null. Works for modded blocks with the same names too. */
    static String placeKind(net.minecraft.world.level.block.state.BlockState st) {
        if (st.isAir()) return null;
        String path = Inv.id(st.getBlock());
        path = path.substring(path.indexOf(':') + 1);
        if (path.endsWith("_bed")) return "bed";
        if (path.equals("trapped_chest") || path.endsWith("_chest") && !path.equals("ender_chest") || path.equals("chest")) return "chest";
        for (String k : new String[]{"crafting_table", "blast_furnace", "smoker", "furnace", "barrel", "anvil", "enchanting_table",
                "brewing_stand", "smithing_table", "ender_chest"}) {
            if (path.equals(k) || path.endsWith("_" + k) && !k.equals("furnace")) return k;
        }
        if (path.endsWith("anvil")) return "anvil";
        if (path.equals("nether_portal")) return "nether_portal";
        if (path.equals("end_portal_frame") || path.equals("end_portal")) return "end_portal";
        // TerraFirmaCraft stations: workbench counts as a crafting table.
        if (path.endsWith("_workbench")) return "crafting_table";
        if (path.equals("firepit") || path.equals("grill") || path.equals("pot")) return "firepit";
        if (path.equals("pit_kiln")) return "pit_kiln";
        if (path.equals("bloomery") || path.equals("forge") || path.equals("crucible") || path.equals("quern")) return path;
        return null;
    }

    /** Remembers or refreshes a place. Server thread. */
    void rememberPlace(ServerPlayer p, BlockPos pos, String note) {
        String kind = placeKind(p.serverLevel().getBlockState(pos));
        if (kind == null) return;
        String dim = p.serverLevel().dimension().location().toString();
        synchronized (rec) {
            if (rec.places == null) rec.places = new ArrayList<>();
            for (BotManager.Place pl : rec.places) {
                // Double chests and beds are two blocks: one entry.
                if (pl.kind.equals(kind) && pl.dim.equals(dim) && Math.abs(pl.x - pos.getX()) + Math.abs(pl.y - pos.getY()) + Math.abs(pl.z - pos.getZ()) <= (kind.endsWith("_portal") ? 6 : 1)) {
                    if (note != null && !note.equals(pl.note)) {
                        pl.note = note;
                        placesDirty = true;
                    }
                    return;
                }
            }
            BotManager.Place pl = new BotManager.Place();
            pl.kind = kind;
            pl.dim = dim;
            pl.x = pos.getX();
            pl.y = pos.getY();
            pl.z = pos.getZ();
            pl.note = note == null ? "" : note;
            rec.places.add(pl);
            // Forget the farthest when full.
            while (rec.places.size() > MAX_PLACES) {
                BotManager.Place far = null;
                double fd = -1;
                for (BotManager.Place x : rec.places) {
                    if (kept(x.kind)) continue;
                    double d = x.dim.equals(dim) ? new BlockPos(x.x, x.y, x.z).distSqr(p.blockPosition()) : Double.MAX_VALUE;
                    if (d > fd) {
                        fd = d;
                        far = x;
                    }
                }
                rec.places.remove(far);
            }
            placesDirty = true;
        }
    }

    /** Built places (a house, a farm) are kept until another one of the same kind is made close by. */
    static boolean kept(String kind) {
        return kind.equals("home") || kind.equals("farm");
    }

    void rememberHome(ServerPlayer p, BlockPos pos) {
        rememberBuilt(p, pos, "home", "the house you built");
    }

    void rememberBuilt(ServerPlayer p, BlockPos pos, String kind, String note) {
        String dim = p.serverLevel().dimension().location().toString();
        synchronized (rec) {
            if (rec.places == null) rec.places = new ArrayList<>();
            rec.places.removeIf(pl -> pl.kind.equals(kind) && pl.dim.equals(dim) && new BlockPos(pl.x, pl.y, pl.z).distSqr(pos) < 24 * 24);
            BotManager.Place pl = new BotManager.Place();
            pl.kind = kind;
            pl.dim = dim;
            pl.x = pos.getX();
            pl.y = pos.getY();
            pl.z = pos.getZ();
            pl.note = note;
            rec.places.add(0, pl);
        }
        manager.save();
    }

    private boolean placesDirty;
    private int lootAfter;

    /** Looks around for useful blocks and forgets ones that are gone. */
    private void scanPlaces(ServerPlayer p) {
        var lvl = p.serverLevel();
        String dim = lvl.dimension().location().toString();
        synchronized (rec) {
            if (rec.places != null && rec.places.removeIf(pl -> !kept(pl.kind) && pl.dim.equals(dim) && lvl.hasChunkAt(new BlockPos(pl.x, pl.y, pl.z))
                    && new BlockPos(pl.x, pl.y, pl.z).distSqr(p.blockPosition()) < 48 * 48
                    && !pl.kind.equals(placeKind(lvl.getBlockState(new BlockPos(pl.x, pl.y, pl.z)))))) placesDirty = true;
        }
        BlockPos c = p.blockPosition();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        scanOres(p);
        for (int dx = -6; dx <= 6; dx++) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -6; dz <= 6; dz++) {
                    m.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                    if (placeKind(lvl.getBlockState(m)) != null) rememberPlace(p, m.immutable(), null);
                }
            }
        }
        if (placesDirty) {
            placesDirty = false;
            manager.save();
        }
    }

    /** Ores it can see right now: kind to {count, x, y, z of the nearest}. Rebuilt every scan, not saved. */
    private java.util.Map<String, int[]> oresSeen = java.util.Map.of();

    /** Ore blocks within 12 blocks that touch air or water, the ones a player walking by would notice. */
    private void scanOres(ServerPlayer p) {
        var lvl = p.serverLevel();
        BlockPos c = p.blockPosition();
        java.util.Map<String, int[]> out = new java.util.TreeMap<>();
        java.util.Map<String, Double> best = new java.util.HashMap<>();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -12; dx <= 12; dx++) {
            for (int dy = -8; dy <= 8; dy++) {
                for (int dz = -12; dz <= 12; dz++) {
                    m.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                    var st = lvl.getBlockState(m);
                    if (st.isAir()) continue;
                    String id = Inv.id(st.getBlock());
                    String path = id.substring(id.indexOf(':') + 1);
                    if (!path.endsWith("_ore") && !path.equals("ancient_debris")) continue;
                    if (!exposed(lvl, m)) continue;
                    String k = path.replace("deepslate_", "").replace("nether_", "nether ");
                    double d = m.distSqr(c);
                    int[] e = out.computeIfAbsent(k, x -> new int[4]);
                    e[0]++;
                    if (!best.containsKey(k) || d < best.get(k)) {
                        best.put(k, d);
                        e[1] = m.getX();
                        e[2] = m.getY();
                        e[3] = m.getZ();
                    }
                }
            }
        }
        oresSeen = out;
    }

    private static boolean exposed(net.minecraft.world.level.Level lvl, BlockPos pos) {
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
            var n = lvl.getBlockState(pos.relative(d));
            if (n.isAir() || !n.getFluidState().isEmpty()) return true;
        }
        return false;
    }

    private String ores(ServerPlayer p) {
        java.util.Map<String, int[]> o = oresSeen;
        if (o.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n[Ores in sight: ");
        int i = 0;
        for (var e : o.entrySet()) {
            int[] v = e.getValue();
            sb.append(i++ == 0 ? "" : "; ").append(v[0]).append(' ').append(e.getKey()).append(" nearest at ").append(v[1]).append(' ').append(v[2]).append(' ').append(v[3])
                    .append(String.format(Locale.ROOT, " (%.0f blocks)", Math.sqrt(new BlockPos(v[1], v[2], v[3]).distSqr(p.blockPosition()))));
        }
        return sb.append(". mine picks the nearest ones first.]").toString();
    }

    /** Nearest remembered place of one of these kinds in this dimension, or null. */
    BotManager.Place nearestPlace(ServerPlayer p, String... kinds) {
        String dim = p.serverLevel().dimension().location().toString();
        BotManager.Place best = null;
        double bd = Double.MAX_VALUE;
        synchronized (rec) {
            if (rec.places == null) return null;
            for (BotManager.Place pl : rec.places) {
                if (!pl.dim.equals(dim) || !java.util.Arrays.asList(kinds).contains(pl.kind)) continue;
                double d = new BlockPos(pl.x, pl.y, pl.z).distSqr(p.blockPosition());
                if (d < bd) {
                    bd = d;
                    best = pl;
                }
            }
        }
        return best;
    }

    /** Remembered containers whose last known contents mention an item, for "where do I get X". */
    List<String> chestsWith(ServerPlayer p, String item) {
        String dim = p.serverLevel().dimension().location().toString();
        String needle = " " + item.replace("minecraft:", "");
        List<String> out = new ArrayList<>();
        synchronized (rec) {
            if (rec.places == null) return out;
            for (BotManager.Place pl : rec.places) {
                if (pl.dim.equals(dim) && (" " + pl.note.replace(",", " ") + " ").contains(needle + " ")) {
                    out.add(pl.kind + " at " + pl.x + " " + pl.y + " " + pl.z + " (" + pl.note + ")");
                }
            }
        }
        return out;
    }

    private static String at(BotManager.Place pl, ServerPlayer p) {
        return String.format(Locale.ROOT, "%s at %d %d %d (%.0f blocks)", pl.kind, pl.x, pl.y, pl.z,
                Math.sqrt(new BlockPos(pl.x, pl.y, pl.z).distSqr(p.blockPosition())));
    }

    private static final Set<String> RAW_FOOD = Set.of("beef", "porkchop", "chicken", "mutton", "rabbit", "cod", "salmon", "potato");

    /** The nearest remembered places for the status line. */
    private String places(ServerPlayer p) {
        String dim = p.serverLevel().dimension().location().toString();
        List<BotManager.Place> l;
        synchronized (rec) {
            if (rec.places == null || rec.places.isEmpty()) return "";
            l = new ArrayList<>(rec.places);
        }
        l.removeIf(pl -> !pl.dim.equals(dim));
        if (l.isEmpty()) return "";
        BlockPos me = p.blockPosition();
        l.sort(java.util.Comparator.comparingDouble(pl -> new BlockPos(pl.x, pl.y, pl.z).distSqr(me)));
        StringBuilder sb = new StringBuilder("\n[Places you know here, nearest first: ");
        for (int i = 0; i < Math.min(8, l.size()); i++) {
            BotManager.Place pl = l.get(i);
            sb.append(i == 0 ? "" : "; ").append(pl.kind).append(" at ").append(pl.x).append(' ').append(pl.y).append(' ').append(pl.z)
                    .append(String.format(Locale.ROOT, " (%.0f blocks)", Math.sqrt(new BlockPos(pl.x, pl.y, pl.z).distSqr(me))));
            if (!pl.note.isBlank()) sb.append(", ").append(pl.note);
        }
        return sb.append(". Use them instead of making new ones.]").toString();
    }

    private static String thirstText(ServerPlayer p) {
        float t = Tfc.thirst(p);
        if (t < 0) return "";
        return String.format(Locale.ROOT, ", thirst %.0f/100%s", t, t < 30 ? " (DRINK SOON, use drink)" : "") + Tfc.bodyTempText(p);
    }

    String statusLine() {
        ServerPlayer p = player();
        if (p == null) return "[" + rec.name + " is not in the world right now]";
        ItemStack held = p.getMainHandItem();
        String weapon = Fight.weaponName(p);
        Action a = action;
        ServerPlayer o = owner();
        String ownerText;
        Watch.Saved watching = o == null ? null : manager.watch.of(o.getUUID());
        if (o == null) ownerText = rec.ownerName + " is offline";
        else if (watching != null && watching.bot.equals(rec.uuid)) ownerText = rec.ownerName + " is watching you play through your eyes (spectator camera), so following them makes no sense right now";
        else if (o.level() != p.level()) ownerText = rec.ownerName + " is in " + o.serverLevel().dimension().location() + " at " + Actions.fmt(o.blockPosition());
        else ownerText = String.format(Locale.ROOT, "%s is %.0f blocks away at %s", rec.ownerName, p.distanceTo(o), Actions.fmt(o.blockPosition()));
        long time = p.serverLevel().getDayTime();
        return String.format(Locale.ROOT,
                "[You: %s at %s in %s (%s), health %.0f/20, food %d/20" + thirstText(p) + ", xp level %d, holding %s, %s%s, %d free slots, %s. %s. %s. Time %d (%s), day %d.]",
                rec.name, Actions.here(p), p.serverLevel().dimension().location(), biome(p), p.getHealth(), p.getFoodData().getFoodLevel(),
                p.experienceLevel, held.isEmpty() ? "nothing" : held.getCount() + " " + Inv.id(held.getItem()).replace("minecraft:", ""),
                weapon == null ? "NO WEAPON (fists are very slow, craft a sword soon)" : "best weapon " + weapon,
                ranged(p),
                Inv.freeSlots(p), perch != null || pillarLeft > 0 ? "on a pillar out of the monsters' reach, hitting them from above and healing "
                        + "(you come down and take the pillar away by yourself, your action waits until then)"
                        : unpillar != null ? "taking down the pillar you fought from"
                        : fleeWarden && fleeTicks > 0 ? "running away from a Warden"
                        : a != null && !a.done() ? "doing " + a.describe()
                        : rec.guard && followsWhenIdle() ? "guarding " + rec.ownerName + " (bodyguard mode, you fight monsters near them by yourself)"
                        : followsWhenIdle() ? "following " + rec.ownerName + " because you have nothing else to do"
                        : rec.follow && rec.goalActive && !rec.goal.isBlank() ? "idle, staying here while you work on your goal (call follow to go with " + rec.ownerName + ")"
                        : rec.follow ? "idle, staying here for now, you walk back to " + rec.ownerName + " a few seconds after your turn ends"
                        : "idle, staying put",
                hostiles(p), ownerText, time % 24000, (time % 24000) < 12500 ? "day" : "night", time / 24000) + places(p) + ores(p) + hints(p);
    }

    /**
     * What it carries, short, for the start of every turn: stacks merged by item, tools with their durability, worn armor.
     * Saves the status and get_inventory calls every turn used to begin with.
     */
    String inventoryLine() {
        ServerPlayer p = player();
        if (p == null) return "";
        java.util.Map<String, Integer> n = new java.util.LinkedHashMap<>();
        List<String> tools = new ArrayList<>();
        var inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            String id = Inv.id(s.getItem()).replace("minecraft:", "");
            if (s.isDamageableItem() && s.getMaxDamage() > 0) tools.add(id + " " + (s.getMaxDamage() - s.getDamageValue()) + "/" + s.getMaxDamage());
            else n.merge(id + Tfc.itemInfo(s), s.getCount(), Integer::sum); // molds and vessels show their metal, hot items their heat
        }
        List<String> worn = new ArrayList<>();
        for (ItemStack s : p.getArmorSlots()) if (!s.isEmpty()) worn.add(Inv.id(s.getItem()).replace("minecraft:", ""));
        ItemStack off = p.getOffhandItem();
        StringBuilder b = new StringBuilder("\n[Inventory: ");
        if (n.isEmpty() && tools.isEmpty()) b.append("empty");
        int k = 0;
        for (var e : n.entrySet()) b.append(k++ > 0 ? ", " : "").append(e.getValue()).append(' ').append(e.getKey());
        for (String t : tools) b.append(k++ > 0 ? ", " : "").append(t);
        b.append(". Wearing ").append(worn.isEmpty() ? "no armor" : String.join(", ", worn));
        if (!off.isEmpty()) b.append(", off hand ").append(Inv.id(off.getItem()).replace("minecraft:", "")).append(Tfc.itemInfo(off));
        return b.append(".]").toString();
    }

    /** Problems worth acting on before they kill it, so the model plans around them instead of finding out the hard way. */
    /** The next upgrade a player would go for with what the bot has, so it progresses instead of idling. */
    private String nextStep(ServerPlayer p) {
        if (Tfc.loaded()) return Tfc.nextStep(p, nearestPlace(p, "firepit") != null);
        var inv = p.getInventory();
        int tier = 0, wood = 0, cobble = 0, rawIron = 0, iron = 0, diamonds = 0, coal = 0;
        boolean weapon = false, shield = false, bed = false;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            String id = Inv.id(s.getItem());
            if (s.getItem() instanceof net.minecraft.world.item.PickaxeItem) {
                int t = id.contains("wooden_") || id.contains("golden_") ? 1 : id.contains("stone_") ? 2 : id.contains("iron_") ? 3
                        : id.contains("diamond_") || id.contains("netherite_") ? 4 : 3;
                tier = Math.max(tier, t);
            }
            if (s.is(net.minecraft.tags.ItemTags.LOGS)) wood += s.getCount() * 4;
            if (s.is(net.minecraft.tags.ItemTags.PLANKS)) wood += s.getCount();
            if (s.is(net.minecraft.tags.ItemTags.STONE_CRAFTING_MATERIALS)) cobble += s.getCount();
            if (s.is(net.minecraft.world.item.Items.RAW_IRON)) rawIron += s.getCount();
            if (s.is(net.minecraft.world.item.Items.IRON_INGOT)) iron += s.getCount();
            if (s.is(net.minecraft.world.item.Items.DIAMOND)) diamonds += s.getCount();
            if (s.is(net.minecraft.world.item.Items.COAL) || s.is(net.minecraft.world.item.Items.CHARCOAL)) coal += s.getCount();
            if (s.getItem() instanceof net.minecraft.world.item.SwordItem || s.getItem() instanceof net.minecraft.world.item.AxeItem) weapon = true;
            if (s.is(net.minecraft.world.item.Items.SHIELD)) shield = true;
            if (s.is(net.minecraft.tags.ItemTags.BEDS)) bed = true;
        }
        if (p.getOffhandItem().is(net.minecraft.world.item.Items.SHIELD)) shield = true;
        if (tier == 0) return wood >= 11 ? "craft a crafting table and a wooden pickaxe" : "cut a tree (mine #minecraft:logs, 3 logs or more) for a table and a pickaxe";
        if (tier == 1) return cobble >= 5 ? "craft a stone pickaxe and a stone sword" : "mine 5 cobblestone (stone drops it) for stone tools";
        if (!weapon) return cobble >= 2 ? "craft a stone sword" : "craft a sword";
        if (tier == 2) {
            if (iron >= 3) return "craft an iron pickaxe (3 iron ingots, 2 sticks)";
            if (rawIron > 0) return "smelt the raw iron in a furnace" + (coal == 0 ? " (needs coal or charcoal)" : "");
            return "find iron ore and coal: caves and hill sides, mine #minecraft:iron_ores";
        }
        if (!shield) return iron >= 1 ? "craft a shield (6 planks, 1 iron ingot)" : "get 1 iron ingot for a shield";
        if (p.getArmorValue() < 12) return iron >= 5 ? "craft iron armor (helmet 5, chestplate 8, leggings 7, boots 4 ingots)" : "mine more iron for armor";
        if (!bed && nearestPlace(p, "bed") == null) return "make a bed (3 wool from sheep, 3 planks) to skip nights";
        if (tier == 3) return diamonds >= 3 ? "craft a diamond pickaxe" : "look for diamonds deep down (y -58 to 0), with torches and food";
        return Vanilla.endgame(p);
    }

    private String hints(ServerPlayer p) {
        List<String> h = new ArrayList<>();
        var inv = p.getInventory();
        int food = 0, torches = 0, raw = 0, cobble = 0;
        boolean pick = false;
        String worn = null;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            if (BotCompat.nutrition(s) > 0 && !BotCompat.harmfulFood(s)) food += s.getCount();
            if (s.is(net.minecraft.world.item.Items.TORCH)) torches += s.getCount();
            String path = Inv.id(s.getItem());
            if (path.startsWith("minecraft:") && RAW_FOOD.contains(path.substring(10))) raw += s.getCount();
            else if (Tfc.loaded() && Tfc.RAW_FOOD.test(s)) raw += s.getCount();
            if (s.is(net.minecraft.tags.ItemTags.STONE_CRAFTING_MATERIALS)) cobble += s.getCount();
            if (s.getItem() instanceof net.minecraft.world.item.PickaxeItem) pick = true;
            if (s.isDamageableItem() && s.getMaxDamage() > 0 && s.getMaxDamage() - s.getDamageValue() < Math.max(8, s.getMaxDamage() / 10)
                    && (s.getItem() instanceof net.minecraft.world.item.TieredItem)) {
                worn = Inv.id(s.getItem()).replace("minecraft:", "");
            }
        }
        String animals = food < 6 ? Actions.foodAnimalsNear(p, 32) : "";
        if (food == 0 && raw == 0) {
            h.add("no food at all: hunt (attack with target food takes the nearest cow, pig, sheep, chicken or rabbit), fish, or farm "
                    + "(the farm tool, with a hoe and seeds) before you get hungry" + (animals.isEmpty() ? "" : "; right here there are " + animals));
        } else if (!animals.isEmpty()) {
            h.add("only " + food + " food left and there are " + animals + " right here: attack food now instead of looking far away");
        }
        if (food > 0 && p.getFoodData().getFoodLevel() <= 6) h.add("food " + p.getFoodData().getFoodLevel() + ", you cannot sprint and do not heal, eat now");
        if (raw > 0 && raw * 2 >= food) {
            // Mostly raw meat: cooked food fills twice as much and raw chicken can poison.
            BotManager.Place f = nearestPlace(p, "smoker", "furnace");
            if (Tfc.loaded()) {
                BotManager.Place fp = nearestPlace(p, "firepit");
                h.add("most of your food is raw (" + raw + "): in TerraFirmaCraft cook it with the cook tool on a firepit, raw meat barely feeds and rots fast"
                        + (fp != null ? ", " + at(fp, p) : ", build one with the firepit tool"));
            } else h.add("most of your food is raw (" + raw + "), cook it with smelt: it fills about twice as much"
                    + (f != null ? ", " + at(f, p) : cobble >= 8 ? ", you can craft a furnace from 8 cobblestone" : ""));
        }
        if (p.getHealth() <= 8) h.add("health low, avoid fights until you healed (health only comes back with food 18 or more: eat, "
                + "rotten flesh too when there is nothing else, then wait a little)");
        if (biome(p).contains("deep_dark")) {
            h.add("this is the deep dark: sculk shriekers call a Warden after a few noises (sculk sensors, fights, mining), "
                    + "and it kills even in iron armor through walls. Leave quietly and mine somewhere else");
        }
        if (p.getArmorValue() == 0) h.add("no armor");
        if (!pick) h.add(cobble >= 3 ? "no pickaxe (you have cobblestone for a stone one)" : "no pickaxe");
        if (worn != null) h.add("your " + worn + " is about to break, make a new one");
        if (Inv.freeSlots(p) <= 3) {
            BotManager.Place c = nearestPlace(p, "chest", "barrel");
            h.add("inventory almost full, store things in a chest or drop junk" + (c != null ? ", " + at(c, p) : ""));
        }
        var lvl = p.serverLevel();
        long t = lvl.getDayTime() % 24000;
        if (lvl.dimensionType().hasSkyLight() && t >= 10500 && t < 12500) {
            BotManager.Place bed = nearestPlace(p, "bed");
            h.add("night starts in about " + (12500 - t) / 20 + " s, get near " + rec.ownerName + ", a shelter or a bed"
                    + (bed != null ? ", " + at(bed, p) : ""));
        }
        BlockPos feet = p.blockPosition();
        if (lvl.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, feet) <= 3 && lvl.getBrightness(net.minecraft.world.level.LightLayer.SKY, feet) <= 7 && torches == 0) {
            h.add("dark here and you have no torches (coal or charcoal plus a stick make 4)");
        }
        if (p.isEyeInFluid(FluidTags.WATER) && !waterBreathing(p)) h.add("under water, air " + Math.max(0, p.getAirSupply()) + "/" + p.getMaxAirSupply());
        Vanilla.dimensionHints(p, h);
        String next = nextStep(p);
        if (next != null) h.add("next step up the tech tree: " + next);
        return h.isEmpty() ? "" : "\n[Watch out: " + String.join("; ", h) + ".]";
    }
}
