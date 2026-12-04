package com.kxinha.claudecompanion.bot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import com.kxinha.claudecompanion.Config;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** The bot's actions. Each one is ticked on the server thread until it reports ok or fail. */
final class Actions {
    private Actions() {}

    static String fmt(BlockPos b) {
        return b.getX() + " " + b.getY() + " " + b.getZ();
    }

    static String here(ServerPlayer p) {
        return fmt(p.blockPosition());
    }

    // World queries

    /** Matching blocks in loaded chunks around the bot, nearest first, at most max. */
    static List<BlockPos> findBlocks(ServerPlayer p, Predicate<BlockState> f, int radius, int max, Set<Long> skip) {
        ServerLevel lvl = p.serverLevel();
        BlockPos c = p.blockPosition();
        List<long[]> found = new ArrayList<>();
        int r2 = radius * radius;
        int minY = Math.max(lvl.getMinBuildHeight(), c.getY() - radius), maxY = Math.min(lvl.getMaxBuildHeight() - 1, c.getY() + radius);
        for (int cx = (c.getX() - radius) >> 4; cx <= (c.getX() + radius) >> 4; cx++) {
            for (int cz = (c.getZ() - radius) >> 4; cz <= (c.getZ() + radius) >> 4; cz++) {
                LevelChunk ch = lvl.getChunkSource().getChunkNow(cx, cz);
                if (ch == null) continue;
                LevelChunkSection[] secs = ch.getSections();
                for (int i = 0; i < secs.length; i++) {
                    LevelChunkSection s = secs[i];
                    if (s == null || s.hasOnlyAir() || !s.maybeHas(f)) continue;
                    int baseY = ch.getSectionYFromSectionIndex(i) << 4;
                    if (baseY + 15 < minY || baseY > maxY) continue;
                    for (int y = 0; y < 16; y++) {
                        int wy = baseY + y;
                        if (wy < minY || wy > maxY) continue;
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                if (!f.test(s.getBlockState(x, y, z))) continue;
                                int wx = (cx << 4) + x, wz = (cz << 4) + z;
                                long dx = wx - c.getX(), dy = wy - c.getY(), dz = wz - c.getZ();
                                long d2 = dx * dx + dy * dy * 2 + dz * dz;
                                if (dx * dx + dy * dy + dz * dz > r2) continue;
                                long key = BlockPos.asLong(wx, wy, wz);
                                if (skip != null && skip.contains(key)) continue;
                                found.add(new long[]{d2, key});
                            }
                        }
                    }
                }
            }
        }
        found.sort((a, b) -> Long.compare(a[0], b[0]));
        List<BlockPos> out = new ArrayList<>();
        for (int i = 0; i < found.size() && out.size() < max; i++) out.add(BlockPos.of(found.get(i)[1]));
        return out;
    }

    static BlockPos nearestTable(ServerPlayer p, int radius) {
        List<BlockPos> l = findBlocks(p, s -> s.getBlock() instanceof CraftingTableBlock
                || BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath().contains("crafting_table"), radius, 1, null);
        return l.isEmpty() ? null : l.get(0);
    }

    static Predicate<BlockState> furnaces() {
        return s -> s.getBlock() instanceof AbstractFurnaceBlock;
    }

    /** A free spot next to the bot where a block can be placed and later reached. */
    static BlockPos freeSpot(ServerPlayer p) {
        World w = new World(p.serverLevel());
        BlockPos f = Nav.feet(w, p);
        int[][] offs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, -1}, {1, -1}, {-1, 1}, {2, 0}, {0, 2}, {-2, 0}, {0, -2}};
        for (int dy : new int[]{0, 1, -1}) {
            for (int[] o : offs) {
                BlockPos b = f.offset(o[0], dy, o[1]);
                BlockState s = p.serverLevel().getBlockState(b);
                if (!s.canBeReplaced() || !s.getFluidState().isEmpty()) continue;
                if (!w.floor(b.getX(), b.getY() - 1, b.getZ())) continue;
                if (p.getBoundingBox().intersects(new AABB(b))) continue;
                if (Body.eyeDist(p, b) > 4.3) continue;
                return b;
            }
        }
        return null;
    }

    /** Places a block from the inventory next to the bot. Returns the position or null with why filled. */
    static BlockPos placeNearby(ServerPlayer p, Predicate<ItemStack> item, StringBuilder why) {
        if (!Inv.hold(p, item)) {
            why.append("I do not have it");
            return null;
        }
        BlockPos spot = freeSpot(p);
        if (spot == null) {
            why.append("no free spot to place it");
            return null;
        }
        String err = Body.place(p, spot);
        if (err != null) {
            why.append(err);
            return null;
        }
        return spot;
    }

    static boolean teleportNear(ServerPlayer p, ServerPlayer target) {
        ServerLevel lvl = target.serverLevel();
        World w = new World(lvl);
        BlockPos o = target.blockPosition();
        double yaw = Math.toRadians(target.getYRot());
        int bx = (int) Math.round(Math.sin(yaw) * 2), bz = (int) Math.round(-Math.cos(yaw) * 2);
        int[][] offs = {{bx, bz}, {2, 0}, {-2, 0}, {0, 2}, {0, -2}, {1, 1}, {-1, -1}, {1, -1}, {-1, 1}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] off : offs) {
            for (int dy = 1; dy >= -2; dy--) {
                int x = o.getX() + off[0], y = o.getY() + dy, z = o.getZ() + off[1];
                if (w.standable(x, y, z) && !w.water(x, y, z)) {
                    p.teleportTo(lvl, x + 0.5, y, z + 0.5, target.getYRot(), 0f);
                    p.fallDistance = 0;
                    return true;
                }
            }
        }
        p.teleportTo(lvl, target.getX(), target.getY(), target.getZ(), target.getYRot(), 0f);
        p.fallDistance = 0;
        return true;
    }

    static Entity entity(ServerPlayer p, UUID id) {
        return id == null ? null : p.serverLevel().getEntity(id);
    }

    // Movement

    static final class GoTo extends Action {
        private final Vec3 target;
        private final UUID follow;
        private final double range;
        private final boolean anyHeight;
        private Vec3 goalAt;

        GoTo(Vec3 target, UUID follow, double range) {
            this(target, follow, range, false);
        }

        /** anyHeight: only x and z matter, for far places where the ground height is unknown. */
        GoTo(Vec3 target, UUID follow, double range, boolean anyHeight) {
            super("go_to");
            this.target = target;
            this.follow = follow;
            this.range = range;
            this.anyHeight = anyHeight;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            Vec3 t = target;
            if (follow != null) {
                Entity e = entity(p, follow);
                if (e == null) {
                    fail("lost track of the target");
                    return;
                }
                t = e.position();
                if (p.position().distanceTo(t) <= range + 0.3) {
                    ok("next to " + e.getName().getString() + " at " + here(p));
                    return;
                }
            }
            if (goalAt == null || (follow != null && goalAt.distanceTo(t) > 2.5) || b.nav.state() == Nav.St.IDLE) {
                b.nav.go(anyHeight ? PathSearch.nearXZ(t.x, t.z, range) : PathSearch.near(t.x, t.y, t.z, range), true);
                goalAt = t;
            }
            Nav.St st = b.nav.tick(p);
            double left = anyHeight ? Math.hypot(t.x - p.getX(), t.z - p.getZ()) : p.position().distanceTo(t);
            status = String.format(Locale.ROOT, "%.0f blocks to go", left);
            if (st == Nav.St.ARRIVED) ok("arrived, now at " + here(p));
            else if (st == Nav.St.FAILED) fail("could not get there (" + b.nav.error + "), stopped at " + here(p));
        }
    }

    static final class Follow extends Action {
        private final UUID target;
        private final double dist;
        private Vec3 goalAt;
        private int cooldown;
        private int fails;
        private boolean toldLost;

        Follow(UUID target, double dist) {
            super("follow");
            this.target = target;
            this.dist = dist;
        }

        @Override
        boolean endless() {
            return true;
        }

        UUID target() {
            return target;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerPlayer o = b.server.getPlayerList().getPlayer(target);
            if (o == null || o.isSpectator()) {
                status = "waiting, they are not here";
                b.nav.stop(p);
                return;
            }
            String name = o.getGameProfile().getName();
            status = name;
            String tp = Config.botTeleport;
            boolean far = tp.equals("far");
            if (o.level() != p.level()) {
                b.nav.stop(p);
                if (far || tp.equals("dimension")) {
                    teleportNear(p, o);
                } else {
                    status = name + ", who is in another dimension, waiting here";
                    if (!toldLost) {
                        toldLost = true;
                        b.session.event(name + " went to " + o.serverLevel().dimension().location()
                                + ". You do not teleport, so you stay here unless you walk through a portal yourself.", false);
                    }
                }
                return;
            }
            double d = p.distanceTo(o);
            if (far && d > Config.botTeleportDistance) {
                b.nav.stop(p);
                teleportNear(p, o);
                return;
            }
            if (d <= dist + 0.5) {
                if (b.nav.state() == Nav.St.WORKING) b.nav.stop(p);
                Body.lookAt(p, o);
                fails = 0;
                toldLost = false;
                return;
            }
            if (cooldown > 0) {
                cooldown--;
                return;
            }
            if (b.nav.state() != Nav.St.WORKING || goalAt == null || goalAt.distanceTo(o.position()) > 2.0) {
                // Walk around first; dig through natural blocks only when that found no way.
                b.nav.go(PathSearch.near(o.getX(), o.getY(), o.getZ(), Math.max(1.5, dist - 0.5)), fails > 0);
                goalAt = o.position();
            }
            Nav.St st = b.nav.tick(p);
            if (st == Nav.St.FAILED) {
                cooldown = 30;
                if (++fails >= 3 && far && d > 10 && o.onGround()) {
                    teleportNear(p, o);
                    fails = 0;
                } else if (fails >= 3) {
                    // Keep trying now and then, it may open up when they move, without burning server time.
                    cooldown = 200;
                    if (!toldLost) {
                        toldLost = true;
                        b.session.event("Could not find a way to walk to " + name + " (" + b.nav.error + "), " + Math.round(d)
                                + " blocks away. Still trying every few seconds.", false);
                    }
                }
            } else if (st == Nav.St.ARRIVED) {
                b.nav.stop(p);
                fails = 0;
            }
        }
    }

    // Blocks

    static final class Mine extends Action {
        private final Predicate<BlockState> filter;
        private final String what;
        private final int want;
        private final int radius;
        private final boolean force;
        private final Set<Long> skip = new HashSet<>();
        private int mined;
        private int failures;
        private int phase;
        private BlockPos target;
        private Body.Digger digger;
        private BlockPos lastBroken;
        private int collectTicks;
        private UUID chasing;
        private final List<BlockPos> broken = new ArrayList<>();
        private int sweepTicks;

        Mine(Predicate<BlockState> filter, String what, int want, int radius, boolean force) {
            super("mine");
            this.filter = filter;
            this.what = what;
            this.want = want;
            this.radius = radius;
            this.force = force;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            status = mined + "/" + want + " " + what;
            ServerLevel lvl = p.serverLevel();
            switch (phase) {
                case 0 -> {
                    if (mined >= want) {
                        phase = 4;
                        return;
                    }
                    if (Inv.freeSlots(p) == 0) {
                        ok("inventory full after mining " + mined + " " + what + "." + gained(p));
                        return;
                    }
                    List<BlockPos> cand = findBlocks(p, filter, radius, 24, skip);
                    if (cand.isEmpty()) {
                        if (mined > 0) ok("mined " + mined + " " + what + ", no more within " + radius + " blocks." + gained(p));
                        else fail("no " + what + " found within " + radius + " blocks of " + here(p) + " (only loaded chunks are searched)."
                                + " Next, explore with looking_for " + what + " to search farther" + (radius < 96 ? ", or mine again with radius 96" : "")
                                + ". Ores are underground, dig down or look in caves");
                        return;
                    }
                    World w = new World(lvl);
                    BlockPos best = null;
                    double bestScore = Double.MAX_VALUE;
                    for (BlockPos c : cand) {
                        double s = Math.sqrt(c.distSqr(p.blockPosition())) + Math.abs(c.getY() - p.getY()) * 0.7
                                + (w.exposed(c.getX(), c.getY(), c.getZ()) ? 0 : 4);
                        if (s < bestScore) {
                            bestScore = s;
                            best = c;
                        }
                    }
                    target = best;
                    BlockState st = lvl.getBlockState(target);
                    if (!force && !Inv.canHarvest(p, st)) {
                        fail("I need a better tool to get drops from " + Inv.id(st.getBlock()) + " (craft the right pickaxe or axe first, or pass force true)");
                        return;
                    }
                    b.nav.go(PathSearch.reach(w, target, 4.2), true);
                    phase = 1;
                }
                case 1 -> {
                    if (!filter.test(lvl.getBlockState(target))) {
                        phase = 0;
                        return;
                    }
                    Nav.St st = b.nav.tick(p);
                    if (st == Nav.St.ARRIVED || st == Nav.St.IDLE && Body.eyeDist(p, target) < 4.5) {
                        b.nav.stop(p);
                        digger = new Body.Digger(target);
                        phase = 2;
                    } else if (st == Nav.St.FAILED || st == Nav.St.IDLE) {
                        skip.add(target.asLong());
                        if (++failures > 10) fail("could not reach any " + what + " (" + b.nav.error + "), mined " + mined + "." + gained(p));
                        phase = 0;
                    }
                }
                case 2 -> {
                    StringBuilder why = new StringBuilder();
                    int r = digger.tick(p, why);
                    if (r == 0) return;
                    if (r < 0) {
                        skip.add(target.asLong());
                        if (++failures > 10) fail(why + ", mined " + mined + "." + gained(p));
                        phase = 0;
                        return;
                    }
                    mined++;
                    lastBroken = target;
                    broken.add(target);
                    collectTicks = 0;
                    chasing = null;
                    phase = 3;
                }
                case 3 -> {
                    if (++collectTicks > 100) {
                        phase = 0;
                        return;
                    }
                    Vec3 at = Vec3.atCenterOf(lastBroken);
                    List<ItemEntity> items = lvl.getEntitiesOfClass(ItemEntity.class, new AABB(lastBroken).inflate(6),
                            e -> e.isAlive() && e.position().distanceTo(at) < 7);
                    if (items.isEmpty() || Inv.freeSlots(p) == 0) {
                        phase = 0;
                        return;
                    }
                    ItemEntity it = items.get(0);
                    for (ItemEntity e : items) if (e.distanceTo(p) < it.distanceTo(p)) it = e;
                    if (!it.getUUID().equals(chasing) || b.nav.state() != Nav.St.WORKING) {
                        b.nav.go(PathSearch.near(it.getX(), it.getY(), it.getZ(), 0.6), true);
                        chasing = it.getUUID();
                    }
                    if (b.nav.tick(p) == Nav.St.FAILED) phase = 0;
                }
                case 4 -> {
                    // Last sweep for drops that fell or bounced away while the bot moved on.
                    ItemEntity it = null;
                    if (++sweepTicks < 200 && Inv.freeSlots(p) > 0) {
                        for (BlockPos bp : broken) {
                            Vec3 at = Vec3.atCenterOf(bp);
                            for (ItemEntity e : lvl.getEntitiesOfClass(ItemEntity.class, new AABB(bp).inflate(8),
                                    e -> e.isAlive() && e.position().distanceTo(at) < 9)) {
                                if (it == null || e.distanceTo(p) < it.distanceTo(p)) it = e;
                            }
                        }
                    }
                    if (it == null) {
                        ok("mined " + mined + " " + what + ", now at " + here(p) + "." + gained(p));
                        return;
                    }
                    if (!it.getUUID().equals(chasing) || b.nav.state() != Nav.St.WORKING) {
                        b.nav.go(PathSearch.near(it.getX(), it.getY(), it.getZ(), 0.6), true);
                        chasing = it.getUUID();
                    }
                    if (b.nav.tick(p) == Nav.St.FAILED) sweepTicks += 40;
                }
                default -> phase = 0;
            }
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            if (digger != null) digger.cancel(p);
            super.cleanup(b, p);
        }
    }

    static final class BreakAt extends Action {
        private final BlockPos pos;
        private Body.Digger digger;

        BreakAt(BlockPos pos) {
            super("break_block");
            this.pos = pos;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            BlockState s = p.serverLevel().getBlockState(pos);
            if (digger == null && s.isAir()) {
                ok("there is nothing at " + fmt(pos));
                return;
            }
            if (digger == null) {
                if (b.nav.state() != Nav.St.WORKING && Body.eyeDist(p, pos) > 4.5) b.nav.go(PathSearch.reach(new World(p.serverLevel()), pos, 4.2), true);
                if (Body.eyeDist(p, pos) <= 4.5 && b.nav.state() != Nav.St.WORKING) {
                    digger = new Body.Digger(pos);
                } else {
                    Nav.St st = b.nav.tick(p);
                    if (st == Nav.St.ARRIVED) {
                        b.nav.stop(p);
                        digger = new Body.Digger(pos);
                    } else if (st == Nav.St.FAILED) {
                        fail("could not reach " + fmt(pos) + " (" + b.nav.error + ")");
                    }
                    return;
                }
            }
            StringBuilder why = new StringBuilder();
            int r = digger.tick(p, why);
            if (r > 0) ok("broke " + Inv.id(s.getBlock()) + " at " + fmt(pos) + "." + gained(p));
            else if (r < 0) fail(why.toString());
        }
    }

    static final class Place extends Action {
        private final Predicate<ItemStack> item;
        private final String what;
        private final BlockPos pos;

        Place(Predicate<ItemStack> item, String what, BlockPos pos) {
            super("place_block");
            this.item = item;
            this.what = what;
            this.pos = pos;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            if (Inv.find(p, item) < 0) {
                fail("I have no " + what);
                return;
            }
            boolean inside = p.getBoundingBox().intersects(new AABB(pos));
            if (Body.eyeDist(p, pos) > 4.5 || inside) {
                if (b.nav.state() != Nav.St.WORKING) {
                    World w = new World(p.serverLevel());
                    PathSearch.Goal near = PathSearch.near(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 3.2);
                    b.nav.go(new PathSearch.Goal() {
                        @Override public boolean reached(int x, int y, int z) {
                            boolean overlap = x == pos.getX() && z == pos.getZ() && (y == pos.getY() || y + 1 == pos.getY());
                            return !overlap && near.reached(x, y, z);
                        }

                        @Override public double h(int x, int y, int z) {
                            return near.h(x, y, z);
                        }
                    }, true);
                }
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) fail("could not get close to " + fmt(pos) + " (" + b.nav.error + ")");
                if (st != Nav.St.ARRIVED) return;
                b.nav.stop(p);
            }
            Inv.hold(p, item);
            String err = Body.place(p, pos);
            if (err == null) ok("placed " + Inv.id(p.serverLevel().getBlockState(pos).getBlock()) + " at " + fmt(pos));
            else fail(err);
        }
    }

    // Items

    static final class Collect extends Action {
        private final Predicate<ItemStack> filter;
        private final int radius;
        private final Set<UUID> skip = new HashSet<>();
        private UUID chasing;

        Collect(Predicate<ItemStack> filter, int radius) {
            super("collect_items");
            this.filter = filter;
            this.radius = radius;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            if (ticks > 20 * 60) {
                ok("stopped collecting after a minute." + gained(p));
                return;
            }
            if (Inv.freeSlots(p) == 0) {
                ok("inventory full." + gained(p));
                return;
            }
            List<ItemEntity> items = p.serverLevel().getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(radius),
                    e -> e.isAlive() && !skip.contains(e.getUUID()) && filter.test(e.getItem()));
            if (items.isEmpty()) {
                ok("nothing left to pick up." + gained(p));
                return;
            }
            ItemEntity it = items.get(0);
            for (ItemEntity e : items) if (e.distanceTo(p) < it.distanceTo(p)) it = e;
            status = items.size() + " items around";
            if (!it.getUUID().equals(chasing) || b.nav.state() != Nav.St.WORKING) {
                b.nav.go(PathSearch.near(it.getX(), it.getY(), it.getZ(), 0.6), true);
                chasing = it.getUUID();
            }
            Nav.St st = b.nav.tick(p);
            if (st == Nav.St.FAILED) skip.add(it.getUUID());
        }
    }

    static final class Give extends Action {
        private final Predicate<ItemStack> item;
        private final String what;
        private final int count;
        private final UUID to;

        Give(Predicate<ItemStack> item, String what, int count, UUID to) {
            super(to == null ? "drop" : "give");
            this.item = item;
            this.what = what;
            this.count = count;
            this.to = to;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            int have = Inv.count(p, item);
            if (have == 0) {
                fail("I have no " + what);
                return;
            }
            Entity target = null;
            if (to != null) {
                target = b.server.getPlayerList().getPlayer(to);
                if (target == null || target.level() != p.level()) {
                    fail("they are not here");
                    return;
                }
                if (p.distanceTo(target) > 2.8) {
                    if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.near(target.getX(), target.getY(), target.getZ(), 2.0), false);
                    Nav.St st = b.nav.tick(p);
                    if (st == Nav.St.FAILED) fail("could not reach them (" + b.nav.error + ")");
                    if (ticks > 20 * 40) fail("could not reach them in time");
                    return;
                }
                b.nav.stop(p);
                Body.lookAt(p, target);
            } else {
                Body.setRot(p, p.getYRot(), 50f);
            }
            int n = 0;
            for (ItemStack s : Inv.take(p, item, Math.min(count, have))) {
                n += s.getCount();
                p.drop(s, false, true);
            }
            ok((to == null ? "dropped " : "threw to " + target.getName().getString() + " ") + n + " " + what);
        }
    }

    static final class Eat extends Action {
        private final Predicate<ItemStack> filter;
        private boolean started;
        private String ate = "";

        Eat(Predicate<ItemStack> filter) {
            super("eat");
            this.filter = filter;
        }

        @Override
        boolean interruptible() {
            return false;
        }

        static int bestFood(ServerPlayer p, Predicate<ItemStack> filter, boolean starving) {
            int best = -1;
            int bestScore = -1;
            for (int i = 0; i < 36; i++) {
                ItemStack s = p.getInventory().getItem(i);
                int n = BotCompat.nutrition(s);
                if (n <= 0 || (filter != null && !filter.test(s))) continue;
                boolean bad = BotCompat.harmfulFood(s);
                if (bad && !starving && filter == null) continue;
                int score = n * 10 - (bad ? 50 : 0) - (Inv.id(s.getItem()).contains("golden") ? 40 : 0);
                if (score > bestScore) {
                    bestScore = score;
                    best = i;
                }
            }
            return best;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            p.zza = 0;
            if (!started) {
                int slot = bestFood(p, filter, p.getFoodData().getFoodLevel() <= 6);
                if (slot < 0) {
                    fail("I have nothing good to eat");
                    return;
                }
                ItemStack s = p.getInventory().getItem(slot);
                if (!p.canEat(false) && !BotCompat.harmfulFood(s) && !Inv.id(s.getItem()).contains("golden")) {
                    fail("I am not hungry (food " + p.getFoodData().getFoodLevel() + "/20)");
                    return;
                }
                Inv.select(p, slot);
                ate = Inv.id(s.getItem()).replace("minecraft:", "");
                p.gameMode.useItem(p, p.serverLevel(), p.getMainHandItem(), InteractionHand.MAIN_HAND);
                started = true;
                if (!p.isUsingItem()) fail("could not eat " + ate);
                return;
            }
            if (!p.isUsingItem()) ok("ate " + ate + ", food " + p.getFoodData().getFoodLevel() + "/20, health " + Math.round(p.getHealth()) + "/20");
            else if (ticks > 100) {
                p.stopUsingItem();
                fail("eating took too long");
            }
        }
    }

    static final class UseItem extends Action {
        private final Predicate<ItemStack> item;
        private final Vec3 lookAt;
        private final UUID lookEntity;
        private boolean started;
        private int release;

        UseItem(Predicate<ItemStack> item, Vec3 lookAt, UUID lookEntity) {
            super("use_item");
            this.item = item;
            this.lookAt = lookAt;
            this.lookEntity = lookEntity;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            p.zza = 0;
            if (!started) {
                if (item != null && !Inv.hold(p, item)) {
                    fail("I do not have that item");
                    return;
                }
                Entity e = entity(p, lookEntity);
                if (e != null) Body.lookAt(p, e);
                else if (lookAt != null) Body.lookAt(p, lookAt);
                ItemStack held = p.getMainHandItem();
                String name = held.isEmpty() ? "empty hand" : Inv.id(held.getItem());
                InteractionResult r = p.gameMode.useItem(p, p.serverLevel(), held, InteractionHand.MAIN_HAND);
                p.swing(InteractionHand.MAIN_HAND, true);
                started = true;
                if (!p.isUsingItem()) {
                    ok("used " + name + " (" + r + ")");
                    return;
                }
                int d = BotCompat.useDuration(p.getUseItem(), p);
                release = d > 200 ? 22 : d + 5;
                status = "using " + name;
                return;
            }
            Entity e = entity(p, lookEntity);
            if (e != null) Body.lookAt(p, e);
            if (!p.isUsingItem()) {
                ok("finished using it");
            } else if (ticks >= release) {
                p.releaseUsingItem();
                ok("released it");
            }
        }
    }

    // Blocks with a purpose

    /** Gets within reach of a block, then runs once. */
    abstract static class AtBlock extends Action {
        final BlockPos pos;

        AtBlock(String kind, BlockPos pos) {
            super(kind);
            this.pos = pos;
        }

        abstract void act(Bot b, ServerPlayer p);

        @Override
        void tick(Bot b, ServerPlayer p) {
            if (Body.eyeDist(p, pos) <= 4.5 && b.nav.state() != Nav.St.WORKING) {
                act(b, p);
                return;
            }
            if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.reach(new World(p.serverLevel()), pos, 4.2), true);
            Nav.St st = b.nav.tick(p);
            if (st == Nav.St.ARRIVED) {
                b.nav.stop(p);
                act(b, p);
            } else if (st == Nav.St.FAILED) {
                fail("could not reach " + fmt(pos) + " (" + b.nav.error + ")");
            }
        }
    }

    static final class UseBlock extends AtBlock {
        private final Predicate<ItemStack> item;

        UseBlock(BlockPos pos, Predicate<ItemStack> item) {
            super("use_block", pos);
            this.item = item;
        }

        @Override
        void act(Bot b, ServerPlayer p) {
            BlockState s = p.serverLevel().getBlockState(pos);
            if (item != null && !Inv.hold(p, item)) {
                fail("I do not have that item");
                return;
            }
            if (s.getBlock() instanceof BedBlock) {
                BlockPos head = s.getValue(BedBlock.PART) == BedPart.HEAD ? pos : pos.relative(s.getValue(BedBlock.FACING));
                Body.lookAt(p, Vec3.atCenterOf(head));
                var r = p.startSleepInBed(head);
                if (r.left().isPresent()) {
                    var prob = r.left().get();
                    fail("cannot sleep: " + (prob.getMessage() == null ? prob.name().toLowerCase(Locale.ROOT) : prob.getMessage().getString()));
                } else {
                    ok("sleeping in the bed (spawn point set)");
                }
                return;
            }
            InteractionResult r = Body.useOn(p, pos, Body.faceToward(p, pos), false);
            BlockState after = p.serverLevel().getBlockState(pos);
            ok("used " + Inv.id(s.getBlock()) + " at " + fmt(pos) + " (" + r + (after != s ? ", block changed to " + Inv.id(after.getBlock()) : "") + ")");
        }
    }

    static final class ContainerOp extends AtBlock {
        private final String op;
        private final Predicate<ItemStack> filter;
        private final int count;

        ContainerOp(BlockPos pos, String op, Predicate<ItemStack> filter, int count) {
            super("container", pos);
            this.op = op;
            this.filter = filter;
            this.count = count;
        }

        static Container containerAt(ServerLevel lvl, BlockPos pos) {
            BlockState s = lvl.getBlockState(pos);
            if (s.getBlock() instanceof ChestBlock cb) {
                Container c = ChestBlock.getContainer(cb, s, lvl, pos, true);
                if (c != null) return c;
            }
            BlockEntity be = lvl.getBlockEntity(pos);
            return be instanceof Container c ? c : null;
        }

        @Override
        void act(Bot b, ServerPlayer p) {
            snapshot(p);
            Container c = containerAt(p.serverLevel(), pos);
            if (c == null) {
                fail("there is no container I can open at " + fmt(pos));
                return;
            }
            Body.lookAt(p, Vec3.atCenterOf(pos));
            c.startOpen(p);
            b.later(25, () -> c.stopOpen(p));
            switch (op) {
                case "deposit" -> {
                    int left = count, moved = 0;
                    for (int i = 0; i < 36 && left > 0; i++) {
                        ItemStack s = p.getInventory().getItem(i);
                        if (s.isEmpty() || !filter.test(s)) continue;
                        int n = Math.min(left, s.getCount());
                        ItemStack part = s.copyWithCount(n);
                        int put = n - insert(c, part);
                        s.shrink(put);
                        left -= put;
                        moved += put;
                        if (put < n) break;
                    }
                    c.setChanged();
                    ok("stored " + moved + " items." + gained(p) + (left > 0 && moved < count && count < 100000 ? " The container may be full." : ""));
                }
                case "withdraw" -> {
                    int left = count, moved = 0;
                    for (int i = 0; i < c.getContainerSize() && left > 0; i++) {
                        ItemStack s = c.getItem(i);
                        if (s.isEmpty() || !filter.test(s)) continue;
                        int n = Math.min(left, s.getCount());
                        ItemStack part = s.copyWithCount(n);
                        if (!p.getInventory().add(part)) {
                            int put = n - part.getCount();
                            s.shrink(put);
                            moved += put;
                            break;
                        }
                        s.shrink(n);
                        left -= n;
                        moved += n;
                    }
                    c.setChanged();
                    ok("took " + moved + " items." + gained(p));
                }
                default -> {
                    StringBuilder sb = new StringBuilder();
                    java.util.Map<String, Integer> m = new java.util.LinkedHashMap<>();
                    for (int i = 0; i < c.getContainerSize(); i++) {
                        ItemStack s = c.getItem(i);
                        if (!s.isEmpty()) m.merge(Inv.id(s.getItem()).replace("minecraft:", ""), s.getCount(), Integer::sum);
                    }
                    m.forEach((k, v) -> sb.append(sb.length() == 0 ? "" : ", ").append(v).append(' ').append(k));
                    ok(m.isEmpty() ? "it is empty (" + c.getContainerSize() + " slots)" : "contains " + sb);
                }
            }
        }

        /** Puts as much as fits, returns what is left. */
        static int insert(Container c, ItemStack s) {
            for (int i = 0; i < c.getContainerSize() && !s.isEmpty(); i++) {
                ItemStack t = c.getItem(i);
                if (!t.isEmpty() && BotCompat.sameStack(t, s) && c.canPlaceItem(i, s)) {
                    int room = Math.min(t.getMaxStackSize(), c.getMaxStackSize()) - t.getCount();
                    int n = Math.min(room, s.getCount());
                    if (n > 0) {
                        t.grow(n);
                        s.shrink(n);
                    }
                }
            }
            for (int i = 0; i < c.getContainerSize() && !s.isEmpty(); i++) {
                if (c.getItem(i).isEmpty() && c.canPlaceItem(i, s)) {
                    int n = Math.min(s.getCount(), Math.min(s.getMaxStackSize(), c.getMaxStackSize()));
                    c.setItem(i, s.split(n));
                }
            }
            return s.getCount();
        }
    }

    static final class Craft extends Action {
        private final net.minecraft.world.item.Item item;
        private final int count;
        private int phase;
        private BlockPos table;
        private boolean triedParts;
        private String tableNote = "";

        Craft(net.minecraft.world.item.Item item, int count) {
            super("craft");
            this.item = item;
            this.count = count;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            if (phase == 1) {
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) {
                    fail("could not reach the crafting table at " + fmt(table) + " (" + b.nav.error + ")");
                    return;
                }
                if (st != Nav.St.ARRIVED && Body.eyeDist(p, table) > 4.5) return;
                b.nav.stop(p);
                phase = 2;
            }
            BlockPos near = nearestTable(p, 5);
            boolean atTable = near != null && Body.eyeDist(p, near) <= 4.8;
            CraftResult r = BotCompat.craft(p, item, count, atTable);
            if (r.made() == 0 && (!r.needsTable() || atTable) && !triedParts) {
                triedParts = true;
                for (int round = 0; round < 3 && r.made() == 0; round++) {
                    if (!makeParts(p, item, atTable, 2)) break;
                    r = BotCompat.craft(p, item, count, atTable);
                }
            }
            if (r.made() > 0) {
                if (atTable) Body.lookAt(p, Vec3.atCenterOf(near));
                p.swing(InteractionHand.MAIN_HAND, true);
                ok(r.message() + "." + tableNote + gained(p));
                return;
            }
            if (!r.needsTable() || phase == 2 && atTable) {
                fail(r.message());
                return;
            }
            table = nearestTable(p, 24);
            if (table == null) {
                Predicate<ItemStack> isTable = s -> s.getItem() == Items.CRAFTING_TABLE;
                boolean made = false;
                if (Inv.find(p, isTable) < 0) {
                    // Like a player: make a table from planks or a log on the spot.
                    made = BotCompat.craft(p, Items.CRAFTING_TABLE, 1, false).made() > 0
                            || makeParts(p, Items.CRAFTING_TABLE, false, 2) && BotCompat.craft(p, Items.CRAFTING_TABLE, 1, false).made() > 0;
                    if (!made) {
                        fail(r.message() + ". There is no crafting table within 24 blocks and I cannot make one (it takes 4 planks, one log is enough)");
                        return;
                    }
                }
                StringBuilder why = new StringBuilder();
                BlockPos placed = placeNearby(p, isTable, why);
                if (placed == null) {
                    fail(r.message() + ". There is no crafting table nearby and I could not place " + (made ? "the one I made" : "mine") + " (" + why + ")");
                    return;
                }
                tableNote = " Placed a crafting table" + (made ? " I made" : "") + " at " + fmt(placed) + ".";
                table = placed;
                phase = 2;
                return;
            }
            b.nav.go(PathSearch.reach(new World(p.serverLevel()), table, 4.0), true);
            phase = 1;
        }
    }

    /**
     * Crafts missing ingredients (planks, sticks, ingots from blocks...) for the recipe that lacks the fewest items.
     * Returns true when something was crafted.
     */
    static boolean makeParts(ServerPlayer p, net.minecraft.world.item.Item item, boolean table, int depth) {
        List<List<net.minecraft.world.item.crafting.Ingredient>> grids = BotCompat.recipeGrids(p, item, table);
        grids.sort(java.util.Comparator.comparingInt(g -> CraftPlan.missing(p, g).size()));
        for (List<net.minecraft.world.item.crafting.Ingredient> g : grids) {
            List<net.minecraft.world.item.crafting.Ingredient> miss = CraftPlan.missing(p, g);
            if (miss.isEmpty()) return false;
            java.util.Map<net.minecraft.world.item.crafting.Ingredient, Integer> need = new java.util.IdentityHashMap<>();
            for (var ing : miss) need.merge(ing, 1, Integer::sum);
            boolean any = false;
            for (var e : need.entrySet()) {
                ItemStack[] opts = e.getKey().getItems();
                boolean got = false;
                for (int i = 0; i < opts.length && i < 24 && !got; i++) {
                    net.minecraft.world.item.Item part = opts[i].getItem();
                    if (part == item) continue;
                    CraftResult cr = BotCompat.craft(p, part, e.getValue(), table);
                    if (cr.made() == 0 && depth > 1 && makeParts(p, part, table, depth - 1)) cr = BotCompat.craft(p, part, e.getValue(), table);
                    got = cr.made() > 0;
                }
                any |= got;
                if (!got) break;
            }
            if (any) return true;
        }
        return false;
    }

    static final class Smelt extends Action {
        private final Predicate<ItemStack> input;
        private final String what;
        private final int want;
        private final Predicate<ItemStack> fuel;
        private BlockPos furnace;
        private int phase;
        private int got;
        private boolean loaded;

        Smelt(Predicate<ItemStack> input, String what, int want, Predicate<ItemStack> fuel) {
            super("smelt");
            this.input = input;
            this.what = what;
            this.want = want;
            this.fuel = fuel;
        }

        private AbstractFurnaceBlockEntity be(ServerPlayer p) {
            return furnace != null && p.serverLevel().getBlockEntity(furnace) instanceof AbstractFurnaceBlockEntity f ? f : null;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            status = "got " + got + (want > 0 ? "/" + want : "");
            if (ticks > 20 * (60 + 12 * Math.max(want, 1))) {
                fail("smelting took too long, got " + got + "." + gained(p));
                return;
            }
            switch (phase) {
                case 0 -> {
                    ItemStack sample = ItemStack.EMPTY;
                    int slot = Inv.find(p, input);
                    if (want > 0) {
                        if (slot < 0) {
                            fail("I have no " + what + " to smelt");
                            return;
                        }
                        sample = p.getInventory().getItem(slot);
                    }
                    BlockPos best = null;
                    for (BlockPos c : findBlocks(p, furnaces(), 24, 12, null)) {
                        if (!(p.serverLevel().getBlockEntity(c) instanceof AbstractFurnaceBlockEntity f)) continue;
                        if (want > 0 && !BotCompat.canSmelt(p.serverLevel(), sample, f)) continue;
                        ItemStack in = f.getItem(0);
                        if (want == 0 && f.getItem(2).isEmpty()) continue;
                        if (in.isEmpty() || ItemStack.isSameItem(in, sample)) {
                            best = c;
                            break;
                        }
                        if (best == null) best = c;
                    }
                    if (best == null) {
                        if (want == 0) {
                            ok("no furnace nearby has anything to collect");
                            return;
                        }
                        StringBuilder why = new StringBuilder();
                        best = placeNearby(p, s -> Inv.id(s.getItem()).equals("minecraft:furnace"), why);
                        if (best == null) {
                            fail("no furnace nearby that can smelt " + what + " and none to place (" + why + "). A furnace takes 8 cobblestone at a crafting table");
                            return;
                        }
                    }
                    furnace = best;
                    phase = 1;
                }
                case 1 -> {
                    if (Body.eyeDist(p, furnace) <= 4.5 && b.nav.state() != Nav.St.WORKING) {
                        phase = 2;
                        return;
                    }
                    if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.reach(new World(p.serverLevel()), furnace, 4.0), true);
                    Nav.St st = b.nav.tick(p);
                    if (st == Nav.St.FAILED) fail("could not reach the furnace (" + b.nav.error + ")");
                    else if (st == Nav.St.ARRIVED) {
                        b.nav.stop(p);
                        phase = 2;
                    }
                }
                case 2 -> {
                    AbstractFurnaceBlockEntity f = be(p);
                    if (f == null) {
                        phase = 0;
                        return;
                    }
                    Body.lookAt(p, Vec3.atCenterOf(furnace));
                    if (!loaded && want > 0) {
                        loaded = true;
                        load(p, f);
                    }
                    phase = 3;
                }
                case 3 -> {
                    AbstractFurnaceBlockEntity f = be(p);
                    if (f == null) {
                        fail("the furnace is gone");
                        return;
                    }
                    if (Body.eyeDist(p, furnace) > 4.8) {
                        phase = 1;
                        return;
                    }
                    ItemStack out = f.getItem(2);
                    if (!out.isEmpty()) {
                        ItemStack taken = f.removeItem(2, out.getCount());
                        taken.onCraftedBy(p.serverLevel(), p, taken.getCount());
                        got += taken.getCount();
                        Inv.give(p, taken);
                        f.awardUsedRecipesAndPopExperience(p);
                        f.setChanged();
                    }
                    boolean inputLeft = !f.getItem(0).isEmpty();
                    if (want > 0 && got >= want || !inputLeft && f.getItem(2).isEmpty()) {
                        ok("smelted and collected " + got + "." + gained(p));
                        return;
                    }
                    BlockState s = p.serverLevel().getBlockState(furnace);
                    boolean lit = s.hasProperty(AbstractFurnaceBlock.LIT) && s.getValue(AbstractFurnaceBlock.LIT);
                    if (inputLeft && !lit && f.getItem(1).isEmpty() && ticks > 40) {
                        fail("the furnace ran out of fuel, collected " + got + " so far." + gained(p));
                    }
                }
                default -> phase = 0;
            }
        }

        private void load(ServerPlayer p, AbstractFurnaceBlockEntity f) {
            ItemStack in = f.getItem(0);
            if (!in.isEmpty() && !input.test(in)) {
                Inv.give(p, f.removeItem(0, in.getCount()));
                in = ItemStack.EMPTY;
            }
            int room = in.isEmpty() ? 64 : in.getMaxStackSize() - in.getCount();
            int n = Math.min(Math.min(want, room), Inv.count(p, input));
            List<ItemStack> parts = Inv.take(p, input, n);
            for (ItemStack s : parts) {
                ItemStack cur = f.getItem(0);
                if (cur.isEmpty()) f.setItem(0, s);
                else {
                    cur.grow(s.getCount());
                }
            }
            int toCook = f.getItem(0).getCount();
            var fuelMap = AbstractFurnaceBlockEntity.getFuel();
            ItemStack curFuel = f.getItem(1);
            int have = curFuel.isEmpty() ? 0 : curFuel.getCount() * fuelMap.getOrDefault(curFuel.getItem(), 0) / 200;
            int needSmelts = toCook - have;
            if (needSmelts <= 0) return;
            int best = -1;
            int bestBurn = 0;
            for (int i = 0; i < 36; i++) {
                ItemStack s = p.getInventory().getItem(i);
                if (s.isEmpty() || input.test(s)) continue;
                if (fuel != null ? !fuel.test(s) : !AbstractFurnaceBlockEntity.isFuel(s)) continue;
                if (!curFuel.isEmpty() && !ItemStack.isSameItem(curFuel, s)) continue;
                int burn = fuelMap.getOrDefault(s.getItem(), 1600);
                String id = Inv.id(s.getItem());
                if (id.contains("lava_bucket") || id.contains("sapling")) burn = Math.min(burn, 100);
                if (burn > bestBurn) {
                    bestBurn = burn;
                    best = i;
                }
            }
            if (best < 0) return;
            ItemStack fuelStack = p.getInventory().getItem(best);
            int items = (int) Math.ceil(needSmelts * 200.0 / Math.max(bestBurn, 1));
            ItemStack put = fuelStack.split(Math.min(items, fuelStack.getCount()));
            if (curFuel.isEmpty()) f.setItem(1, put);
            else curFuel.grow(put.getCount());
            f.setChanged();
        }
    }

    // Entities

    static boolean attackable(Bot b, LivingEntity e, ServerPlayer self) {
        if (e == self || !e.isAlive() || e instanceof Player) return false;
        if (e instanceof TamableAnimal t && t.isTame()) return false;
        return !BotManager.isBot(e.getUUID());
    }

    static Predicate<Entity> entityFilter(String q) {
        String f = q == null ? "" : q.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        return e -> {
            if (f.isEmpty() || f.equals("hostile") && e instanceof net.minecraft.world.entity.monster.Enemy) return true;
            String id = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
            return id.equals(f) || id.endsWith(":" + f) || id.contains(f) || e.getName().getString().toLowerCase(Locale.ROOT).contains(f);
        };
    }

    static final class Attack extends Action {
        static final int RADIUS = 64;
        private final Predicate<Entity> filter;
        private final String what;
        private final int want;
        private final Set<UUID> skip = new HashSet<>();
        private final Fight.Chase chase = new Fight.Chase();
        private UUID target;
        private int kills;
        private int unreachable;
        private int targetTicks;
        private String lastWhy = "";
        /** Where the last kill dropped its loot, picked up before moving on. */
        private Vec3 lootAt;
        private int lootTicks;
        private UUID chasingItem;

        Attack(Predicate<Entity> filter, String what, int want, UUID first) {
            super("attack");
            this.filter = filter;
            this.what = what;
            this.want = want;
            this.target = first;
        }

        /** The defend reflex may step in against something attacking it meanwhile, and it eats when hungry. */
        @Override
        boolean interruptible() {
            return true;
        }

        private String weaponText(ServerPlayer p) {
            String w = Fight.weaponName(p);
            String bow = chase.shots > 0 ? " Shot " + chase.shots + " arrows." : "";
            if (w == null && chase.hits == 0 && chase.shots > 0) return bow;
            return (w != null ? " Fought with " + w + "." : " Fought bare handed, a sword or axe kills several times faster.") + bow;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            status = kills + "/" + want + " " + what;
            Entity cur = entity(p, target);
            if (cur instanceof LivingEntity le && !le.isAlive()) {
                kills++;
                lootAt = le.position();
                lootTicks = 0;
                target = null;
                cur = null;
            }
            if (lootAt != null && pickUpLoot(b, p)) return;
            if (cur == null || cur.level() != p.level()) {
                target = null;
                if (kills >= want) {
                    ok("killed " + kills + " " + what + "." + weaponText(p) + gained(p));
                    return;
                }
                LivingEntity best = null;
                for (LivingEntity e : p.serverLevel().getEntitiesOfClass(LivingEntity.class, p.getBoundingBox().inflate(RADIUS),
                        e -> attackable(b, e, p) && filter.test(e) && !skip.contains(e.getUUID()))) {
                    if (best == null || e.distanceTo(p) < best.distanceTo(p)) best = e;
                }
                if (best == null) {
                    String unreach = unreachable > 0 ? " (" + unreachable + " I saw were out of reach" + (lastWhy.isEmpty() ? "" : ", " + lastWhy) + ")" : "";
                    if (kills > 0) ok("killed " + kills + " " + what + ", no more within " + RADIUS + " blocks" + unreach + "." + weaponText(p) + gained(p));
                    else fail("no " + what + " within " + RADIUS + " blocks of " + here(p) + unreach + ". Next, explore with looking_for " + what
                            + " to search farther (animals live on grass, monsters come out at night and in caves)");
                    return;
                }
                target = best.getUUID();
                cur = best;
                chase.reset();
                targetTicks = 0;
            }
            LivingEntity t = (LivingEntity) cur;
            if (p.distanceTo(t) > RADIUS + 16 || ++targetTicks > 20 * 60) {
                giveUp(b, p, t, p.distanceTo(t) > RADIUS + 16 ? "one got away" : "one took too long");
                return;
            }
            if (!Fight.tick(b, p, t, chase, true)) giveUp(b, p, t, b.nav.error);
        }

        /** True while there is loot left to walk to, for a few seconds at most. */
        private boolean pickUpLoot(Bot b, ServerPlayer p) {
            if (++lootTicks > 120 || Inv.freeSlots(p) == 0) {
                lootAt = null;
                return false;
            }
            Vec3 at = lootAt;
            ItemEntity best = null;
            for (ItemEntity e : p.serverLevel().getEntitiesOfClass(ItemEntity.class, new AABB(at, at).inflate(6), e -> e.isAlive())) {
                if (best == null || e.distanceTo(p) < best.distanceTo(p)) best = e;
            }
            if (best == null) {
                // Loot appears on the death tick, but give it a moment in case it is still flying.
                if (lootTicks > 5) lootAt = null;
                return lootAt != null;
            }
            if (!best.getUUID().equals(chasingItem) || b.nav.state() != Nav.St.WORKING) {
                b.nav.go(PathSearch.near(best.getX(), best.getY(), best.getZ(), 0.6), false);
                chasingItem = best.getUUID();
            }
            if (b.nav.tick(p) == Nav.St.FAILED) {
                lootAt = null;
                return false;
            }
            return true;
        }

        private void giveUp(Bot b, ServerPlayer p, LivingEntity t, String why) {
            skip.add(t.getUUID());
            unreachable++;
            lastWhy = why == null ? "" : why;
            target = null;
            b.nav.stop(p);
        }
    }

    /** Walks in a direction leg by leg, notes what it sees, and stops early when it finds what it looks for. */
    static final class Explore extends Action {
        private final double dirX, dirZ;
        private final String dirName;
        private final int distance;
        private final String lookingFor;
        private final Predicate<BlockState> blocks;
        private final Predicate<Entity> entities;
        private Vec3 start;
        private boolean walking;
        private Vec3 legStart;
        private int legFails;
        private double turn;
        private final Set<String> biomes = new java.util.LinkedHashSet<>();
        private final java.util.Map<String, Integer> seen = new java.util.LinkedHashMap<>();
        private final java.util.Map<String, BlockPos> spotted = new java.util.LinkedHashMap<>();

        Explore(double dirX, double dirZ, String dirName, int distance, String lookingFor, Predicate<BlockState> blocks, Predicate<Entity> entities) {
            super("explore");
            double l = Math.hypot(dirX, dirZ);
            this.dirX = dirX / l;
            this.dirZ = dirZ / l;
            this.dirName = dirName;
            this.distance = distance;
            this.lookingFor = lookingFor;
            this.blocks = blocks;
            this.entities = entities;
        }

        private String summary() {
            StringBuilder sb = new StringBuilder();
            if (!biomes.isEmpty()) sb.append(" Biomes ").append(String.join(", ", biomes)).append('.');
            if (!seen.isEmpty()) {
                sb.append(" Saw ");
                int n = 0;
                for (var e : seen.entrySet()) {
                    if (n++ >= 12) break;
                    sb.append(n > 1 ? ", " : "").append(e.getKey()).append(e.getValue() > 1 ? " x" + e.getValue() : "");
                }
                sb.append('.');
            }
            if (!spotted.isEmpty()) {
                sb.append(" In view ");
                int n = 0;
                for (var e : spotted.entrySet()) sb.append(n++ > 0 ? ", " : "").append(e.getKey()).append(" at ").append(fmt(e.getValue()));
                sb.append('.');
            }
            return sb.toString();
        }

        private static final java.util.Map<net.minecraft.world.level.block.Block, Boolean> NOTABLE = new java.util.concurrent.ConcurrentHashMap<>();

        /** Ores, chests and spawners are worth a note. */
        private static boolean notable(BlockState s) {
            return NOTABLE.computeIfAbsent(s.getBlock(), bl -> {
                String id = Inv.id(bl);
                return id.endsWith("_ore") || id.endsWith("chest") || id.endsWith("spawner");
            });
        }

        private void look(ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            lvl.getBiome(p.blockPosition()).unwrapKey().ifPresent(k -> biomes.add(k.location().getPath()));
            java.util.Map<String, Integer> now = new java.util.HashMap<>();
            for (Entity e : lvl.getEntities(p, p.getBoundingBox().inflate(24), e -> e instanceof LivingEntity && e.isAlive() && !(e instanceof Player))) {
                now.merge(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath(), 1, Integer::sum);
            }
            now.forEach((k, v) -> seen.merge(k, v, Math::max));
            // Ores and the like in cave walls, where a player would spot them. The first of each kind is kept.
            World w = new World(lvl);
            for (BlockPos bp : findBlocks(p, Explore::notable, 16, 30, null)) {
                if (spotted.size() >= 12) break;
                if (!w.exposed(bp.getX(), bp.getY(), bp.getZ())) continue;
                spotted.putIfAbsent(Inv.id(lvl.getBlockState(bp).getBlock()).replace("minecraft:", ""), bp);
            }
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            if (start == null) start = p.position();
            double went = Math.hypot(p.getX() - start.x, p.getZ() - start.z);
            status = String.format(Locale.ROOT, "%.0f/%d blocks %s%s", went, distance, dirName, lookingFor == null ? "" : ", looking for " + lookingFor);
            if (ticks % 20 == 1 && lookingFor != null) {
                Entity foundE = null;
                if (entities != null) {
                    for (Entity e : p.serverLevel().getEntities(p, p.getBoundingBox().inflate(48), e -> e.isAlive() && entities.test(e))) {
                        if (foundE == null || e.distanceTo(p) < foundE.distanceTo(p)) foundE = e;
                    }
                }
                if (foundE != null) {
                    ok(String.format(Locale.ROOT, "found %s at %s, %.0f blocks from me, after %.0f blocks %s. I am at %s.%s",
                            foundE.getName().getString(), fmt(foundE.blockPosition()), foundE.distanceTo(p), went, dirName, here(p), summary()));
                    return;
                }
                if (blocks != null) {
                    List<BlockPos> l = findBlocks(p, blocks, 24, 1, null);
                    if (!l.isEmpty()) {
                        BlockPos f = l.get(0);
                        ok(String.format(Locale.ROOT, "found %s at %s, %.0f blocks from me, after %.0f blocks %s. I am at %s.%s",
                                Inv.id(p.serverLevel().getBlockState(f).getBlock()), fmt(f), Math.sqrt(f.distSqr(p.blockPosition())), went, dirName, here(p), summary()));
                        return;
                    }
                }
            }
            if (ticks % 40 == 1) look(p);
            if (went >= distance) {
                ok(String.format(Locale.ROOT, "explored %.0f blocks %s, now at %s.%s%s", went, dirName, here(p),
                        lookingFor == null ? "" : " Did not find " + lookingFor + ", try another direction or go farther.", summary()));
                return;
            }
            if (!walking || b.nav.state() != Nav.St.WORKING) {
                double ang = Math.atan2(dirZ, dirX) + turn;
                // Legs are never shorter than the arrival radius, or the last one would end without a step.
                double step = Math.max(10, Math.min(32, distance - went + 6));
                b.nav.go(PathSearch.nearXZ(p.getX() + Math.cos(ang) * step, p.getZ() + Math.sin(ang) * step, 2.5), true);
                legStart = p.position();
                walking = true;
            }
            Nav.St st = b.nav.tick(p);
            if (st == Nav.St.ARRIVED && legStart.distanceTo(p.position()) < 2) st = Nav.St.FAILED;
            if (st == Nav.St.ARRIVED) {
                walking = false;
                legFails = 0;
                turn *= 0.5;
            } else if (st == Nav.St.FAILED) {
                walking = false;
                legFails++;
                turn = (legFails % 2 == 1 ? 1 : -1) * Math.PI / 4 * ((legFails + 1) / 2);
                if (legFails > 6) {
                    fail(String.format(Locale.ROOT, "the way %s is blocked (%s), explored %.0f blocks, now at %s. Try another direction.%s",
                            dirName, b.nav.error, went, here(p), summary()));
                }
            }
        }
    }

    /** Places many blocks of one kind in a box: filled, hollow, walls, floor or roof. Bottom layer first. */
    static final class Build extends Action {
        static final int MAX = 512;
        private final Predicate<ItemStack> item;
        private final String what;
        private final List<BlockPos> todo;
        private final Set<Long> pending = new HashSet<>();
        private final java.util.Map<Long, Integer> tries = new java.util.HashMap<>();
        private final int total;
        private int placed;
        private int occupied;
        private int failedSpots;
        private BlockPos target;
        private int cooldown;
        private int navFails;
        private String lastErr = "";

        Build(Predicate<ItemStack> item, String what, List<BlockPos> spots) {
            super("build");
            this.item = item;
            this.what = what;
            this.todo = new ArrayList<>(spots);
            this.total = spots.size();
            for (BlockPos b : spots) pending.add(b.asLong());
        }

        static List<BlockPos> shape(BlockPos a, BlockPos b, String mode) {
            int x1 = Math.min(a.getX(), b.getX()), x2 = Math.max(a.getX(), b.getX());
            int y1 = Math.min(a.getY(), b.getY()), y2 = Math.max(a.getY(), b.getY());
            int z1 = Math.min(a.getZ(), b.getZ()), z2 = Math.max(a.getZ(), b.getZ());
            List<BlockPos> out = new ArrayList<>();
            for (int y = y1; y <= y2; y++) {
                for (int x = x1; x <= x2; x++) {
                    for (int z = z1; z <= z2; z++) {
                        boolean side = x == x1 || x == x2 || z == z1 || z == z2;
                        boolean keep = switch (mode) {
                            case "hollow" -> side || y == y1 || y == y2;
                            case "walls" -> side;
                            case "floor" -> y == y1;
                            case "roof" -> y == y2;
                            default -> true;
                        };
                        if (keep) {
                            out.add(new BlockPos(x, y, z));
                            if (out.size() > MAX) return out;
                        }
                    }
                }
            }
            return out;
        }

        private static boolean supported(ServerLevel lvl, BlockPos pos) {
            for (Direction d : Direction.values()) {
                BlockPos n = pos.relative(d);
                BlockState s = lvl.getBlockState(n);
                if (!s.canBeReplaced() && !s.getCollisionShape(lvl, n).isEmpty()) return true;
            }
            return false;
        }

        private boolean overlapsPending(int x, int y, int z) {
            return pending.contains(BlockPos.asLong(x, y, z)) || pending.contains(BlockPos.asLong(x, y + 1, z));
        }

        private void drop(BlockPos b) {
            todo.remove(b);
            pending.remove(b.asLong());
            if (b.equals(target)) target = null;
        }

        private String report(ServerPlayer p) {
            StringBuilder sb = new StringBuilder("placed " + placed + " of " + total + " " + what);
            if (occupied > 0) sb.append(", ").append(occupied).append(" spots already had other blocks (left alone)");
            if (failedSpots > 0) sb.append(", ").append(failedSpots).append(" spots failed (").append(lastErr).append(')');
            if (!todo.isEmpty()) sb.append(", ").append(todo.size()).append(" left");
            return sb.append(". Now at ").append(here(p)).append('.').append(gained(p)).toString();
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            status = placed + "/" + total + " " + what;
            if (cooldown > 0) {
                cooldown--;
                return;
            }
            ServerLevel lvl = p.serverLevel();
            if (target == null) {
                // Skip what is already done or taken, then the lowest supported spot, nearest first.
                BlockPos best = null;
                double bestScore = Double.MAX_VALUE;
                for (BlockPos c : new ArrayList<>(todo)) {
                    BlockState s = lvl.getBlockState(c);
                    if (!s.canBeReplaced()) {
                        if (!item.test(new ItemStack(s.getBlock().asItem()))) occupied++;
                        drop(c);
                        continue;
                    }
                    if (!supported(lvl, c)) continue;
                    double score = c.getY() * 1000.0 + Math.sqrt(c.distToCenterSqr(p.getX(), p.getEyeY(), p.getZ()));
                    if (score < bestScore) {
                        bestScore = score;
                        best = c;
                    }
                }
                if (todo.isEmpty()) {
                    ok(report(p));
                    return;
                }
                if (best == null) {
                    fail(report(p) + " The rest has nothing next to it to place against, build up to it first");
                    return;
                }
                target = best;
                navFails = 0;
            }
            if (Inv.find(p, item) < 0) {
                fail("ran out of " + what + ", " + report(p));
                return;
            }
            BlockPos t = target;
            boolean inside = p.getBoundingBox().intersects(new AABB(t));
            if (Body.eyeDist(p, t) > 4.5 || inside) {
                if (b.nav.state() != Nav.St.WORKING) {
                    PathSearch.Goal near = PathSearch.reach(new World(lvl), t, 4.2);
                    b.nav.go(new PathSearch.Goal() {
                        @Override public boolean reached(int x, int y, int z) {
                            return !overlapsPending(x, y, z) && near.reached(x, y, z);
                        }

                        @Override public double h(int x, int y, int z) {
                            return near.h(x, y, z);
                        }
                    }, true);
                }
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) {
                    lastErr = "could not get close, " + b.nav.error;
                    failedSpots++;
                    drop(t);
                    if (++navFails > 8) fail(report(p) + " Could not reach the rest");
                }
                if (st != Nav.St.ARRIVED) return;
                b.nav.stop(p);
            }
            Inv.hold(p, item);
            String err = Body.place(p, t);
            if (err == null) {
                placed++;
                drop(t);
                cooldown = 3;
                return;
            }
            lastErr = err;
            int n = tries.merge(t.asLong(), 1, Integer::sum);
            target = null;
            cooldown = 5;
            if (n >= 3) {
                failedSpots++;
                drop(t);
            }
        }
    }

    static final class UseEntity extends Action {
        private final Predicate<Entity> filter;
        private final String what;
        private final Predicate<ItemStack> item;
        private UUID target;

        UseEntity(Predicate<Entity> filter, String what, Predicate<ItemStack> item) {
            super("use_entity");
            this.filter = filter;
            this.what = what;
            this.item = item;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            Entity t = entity(p, target);
            if (t == null) {
                Entity best = null;
                for (Entity e : p.serverLevel().getEntities(p, p.getBoundingBox().inflate(16), e -> e.isAlive() && filter.test(e))) {
                    if (best == null || e.distanceTo(p) < best.distanceTo(p)) best = e;
                }
                if (best == null) {
                    fail("no " + what + " within 16 blocks. go_to it first, or explore with looking_for " + what + " to search farther");
                    return;
                }
                target = best.getUUID();
                t = best;
            }
            if (p.distanceTo(t) > 2.8) {
                if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.near(t.getX(), t.getY(), t.getZ(), 1.8), true);
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) fail("could not reach it (" + b.nav.error + ")");
                if (ticks > 20 * 40) fail("could not reach it in time");
                return;
            }
            b.nav.stop(p);
            if (item != null && !Inv.hold(p, item)) {
                fail("I do not have that item");
                return;
            }
            Body.lookAt(p, t);
            InteractionResult r = p.interactOn(t, InteractionHand.MAIN_HAND);
            p.swing(InteractionHand.MAIN_HAND, true);
            ok("used " + (p.getMainHandItem().isEmpty() ? "my hand" : Inv.id(p.getMainHandItem().getItem())) + " on " + t.getName().getString() + " (" + r + ")");
        }
    }

    static Direction horizontal(Direction d) {
        return d.getAxis().isHorizontal() ? d : Direction.NORTH;
    }
}
