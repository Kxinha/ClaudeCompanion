package com.kxinha.claudecompanion.bot;

import java.util.ArrayList;
import java.util.List;

import com.kxinha.claudecompanion.Config;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;

/** Finds a path with PathSearch and walks it, digging and opening doors on the way. */
final class Nav {
    enum St { IDLE, WORKING, ARRIVED, FAILED }

    private static final int BUDGET = 2500;

    private PathSearch.Goal goal;
    private boolean dig;
    private PathSearch search;
    private List<PathSearch.Step> path = List.of();
    private boolean partial;
    private int idx;
    private BlockPos startPos;
    private Body.Digger digger;
    private int replans;
    private int partialHops;
    private int hopsNoGain;
    private double bestH;
    private int stuck;
    private int noProgress;
    private double lastX, lastY, lastZ;
    private int doorWait;
    private int placeWait;
    private int placeFails;
    /** A door it opened on the way, closed again behind it like a player would (keeps mobs out of houses). */
    private BlockPos openedDoor;
    private St state = St.IDLE;
    String error = "";

    St state() {
        return state;
    }

    /** Blocks it pillared up on or bridged with along paths, so a job can take its scaffolding down afterwards. Cleared by whoever tracks it. */
    final List<BlockPos> pillared = new java.util.ArrayList<>();

    void go(PathSearch.Goal g, boolean allowDig) {
        goal = g;
        dig = allowDig && Config.botDigForPaths;
        replans = 0;
        partialHops = 0;
        hopsNoGain = 0;
        bestH = Double.MAX_VALUE;
        error = "";
        state = St.WORKING;
        search = null;
        path = List.of();
    }

    void stop(ServerPlayer p) {
        if (digger != null && p != null) digger.cancel(p);
        digger = null;
        search = null;
        path = List.of();
        state = St.IDLE;
        if (p != null) {
            p.zza = 0;
            p.xxa = 0;
            p.setSprinting(false);
            p.setShiftKeyDown(false);
        }
    }

    /** Remaining path length, for progress text. */
    int remaining() {
        return Math.max(0, path.size() - idx);
    }

    static BlockPos feet(World w, ServerPlayer p) {
        BlockPos b = BlockPos.containing(p.getX(), p.getY() + 0.05, p.getZ());
        if (!w.feetOk(b.getX(), b.getY(), b.getZ())) b = b.above();
        return b;
    }

    St tick(ServerPlayer p) {
        if (state != St.WORKING) return state;
        World w = new World(p.serverLevel());
        if (search == null && path.isEmpty()) {
            BlockPos f = feet(w, p);
            if (goal.reached(f.getX(), f.getY(), f.getZ())) return state = St.ARRIVED;
            startPos = f;
            search = new PathSearch(w, p, f, goal, dig, Config.botMaxPathNodes);
        }
        if (search != null) {
            PathSearch.Result r = search.step(BUDGET);
            if (r == null) return St.WORKING;
            search = null;
            if (!r.ok()) {
                error = r.error();
                return state = St.FAILED;
            }
            path = new ArrayList<>(r.steps());
            partial = r.partial();
            idx = 0;
            stuck = 0;
            noProgress = 0;
            lastX = p.getX();
            lastY = p.getY();
            lastZ = p.getZ();
            if (path.isEmpty()) return state = partial ? St.FAILED : St.ARRIVED;
        }
        return follow(p, w);
    }

    private St replan(ServerPlayer p, String why) {
        if (digger != null) digger.cancel(p);
        digger = null;
        path = List.of();
        p.zza = 0;
        if (++replans > 5) {
            error = why;
            return state = St.FAILED;
        }
        return St.WORKING;
    }

    private St follow(ServerPlayer p, World w) {
        if (idx >= path.size()) {
            if (partial) {
                // Far trips are walked leg by leg. Keep going while the legs get closer, however far it is.
                BlockPos f = feet(w, p);
                double h = goal.h(f.getX(), f.getY(), f.getZ());
                if (h < bestH - 3) {
                    bestH = h;
                    hopsNoGain = 0;
                } else if (++hopsNoGain >= 4) {
                    error = "the way there is blocked";
                    return state = St.FAILED;
                }
                if (++partialHops > 2000) {
                    error = "the way there is too long";
                    return state = St.FAILED;
                }
                replans = 0;
                path = List.of();
                return St.WORKING;
            }
            p.zza = 0;
            p.setSprinting(false);
            return state = St.ARRIVED;
        }
        PathSearch.Step n = path.get(idx);
        PathSearch.Step prev = idx == 0 ? new PathSearch.Step(startPos.getX(), startPos.getY(), startPos.getZ(), PathSearch.WALK) : path.get(idx - 1);

        // Clear the way first
        if (digger != null) {
            StringBuilder why = new StringBuilder();
            int r = digger.tick(p, why);
            if (r == 0) return St.WORKING;
            digger = null;
            if (r < 0) return replan(p, why.toString());
            noProgress = 0;
        }
        for (BlockPos b : toClear(prev, n)) {
            if (!w.passable(b.getX(), b.getY(), b.getZ()) && !(b.getY() == n.y() && w.feetOk(b.getX(), b.getY(), b.getZ()))) {
                BlockState s = w.state(b);
                if (s != null && World.openable(s)) continue;
                if (!dig) return replan(p, "path blocked");
                digger = new Body.Digger(b);
                return St.WORKING;
            }
        }

        // Doors and gates in the way, in the next cell or in the doorway it stands in
        for (PathSearch.Step c : new PathSearch.Step[]{n, prev}) {
            for (int dy = 0; dy <= 1; dy++) {
                BlockPos b = new BlockPos(c.x(), c.y() + dy, c.z());
                BlockState s = w.state(b);
                if (s != null && World.openable(s) && !World.isOpen(s)) {
                    if (Body.eyeDist(p, b) < 4.5) {
                        if (doorWait-- <= 0) {
                            Body.useOn(p, b, Body.faceToward(p, b), false);
                            BlockState after = w.state(b);
                            if (after != null && World.isOpen(after)) openedDoor = s.getBlock() instanceof net.minecraft.world.level.block.DoorBlock
                                    && s.hasProperty(net.minecraft.world.level.block.DoorBlock.HALF)
                                    && s.getValue(net.minecraft.world.level.block.DoorBlock.HALF) == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER ? b.below() : b;
                            doorWait = 10;
                        }
                        p.zza = 0;
                        return St.WORKING;
                    }
                }
            }
        }
        closeDoorBehind(p, w, n);

        // Bridging and pillaring: the block goes in first
        if (n.move() == PathSearch.BRIDGE || n.move() == PathSearch.PILLAR) {
            St r = placeFor(p, w, prev, n);
            if (r != null) return r;
        } else if (p.isShiftKeyDown()) {
            p.setShiftKeyDown(false);
        }

        double tx = n.x() + 0.5, tz = n.z() + 0.5;
        double dx = tx - p.getX(), dz = tz - p.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        double dy = p.getY() - n.y();
        boolean last = idx == path.size() - 1;
        boolean supported = p.onGround() || p.isInWater() || p.onClimbable();
        double tol = last ? 0.3 : 0.45;
        if (horiz < tol && dy > -0.65 && dy < 0.8 && (supported || Math.abs(dy) < 0.25)) {
            idx++;
            noProgress = 0;
            return follow(p, w);
        }
        // Off the path means far from this step, or outside the heights between the last step and this one
        // (a drop into deep water is a legal step that starts well above it).
        if (horiz > 5 || p.getY() < Math.min(prev.y(), n.y()) - 3 || p.getY() > Math.max(prev.y(), n.y()) + 3) {
            return replan(p, "pushed off the path");
        }

        Body.face(p, tx, tz);
        p.zza = horiz < 0.15 ? 0f : 1f;
        boolean water = p.isInWater();
        boolean up = n.y() > prev.y();
        if (water) {
            // floor(y) was wrong here: a bot hovering just under a whole block counted as one level lower and swam up forever.
            if (n.y() > p.getY() - 0.2 || p.isEyeInFluid(FluidTags.WATER) && n.y() >= prev.y() && n.y() > p.getY() - 0.6) p.setJumping(true);
            else if (n.y() < p.getY() - 0.3) {
                // Dive like a player holding sneak (the client does this, a server side body has to do it itself).
                p.setDeltaMovement(p.getDeltaMovement().add(0, -0.04, 0));
            }
        } else if (p.onClimbable() && n.y() > p.getY() - 0.1) {
            p.setJumping(true);
        } else if (up && p.onGround() && horiz < 1.6) {
            p.setJumping(true);
        } else if (p.horizontalCollision && p.onGround()) {
            p.setJumping(true);
        }
        p.setSprinting(Config.botSprint && !water && p.getFoodData().getFoodLevel() > 6 && straightAhead() && horiz > 0.9);

        if (n.move() == PathSearch.JUMP && !water) {
            // Run at the edge and jump just before it, like a player.
            int sx = Integer.signum(n.x() - prev.x()), sz = Integer.signum(n.z() - prev.z());
            double along = (p.getX() - (prev.x() + 0.5)) * sx + (p.getZ() - (prev.z() + 0.5)) * sz;
            p.setSprinting(Config.botSprint && p.getFoodData().getFoodLevel() > 6);
            if (p.onGround() && along >= 0.25 && along < 1.1) p.setJumping(true);
            if (p.onGround() && p.getY() < n.y() - 0.5) return replan(p, "missed a jump");
        }

        double moved = Math.abs(p.getX() - lastX) + Math.abs(p.getY() - lastY) + Math.abs(p.getZ() - lastZ);
        lastX = p.getX();
        lastY = p.getY();
        lastZ = p.getZ();
        if (moved < 0.02) {
            if (++stuck > 30 && p.onGround()) p.setJumping(true);
        } else {
            stuck = 0;
        }
        if (++noProgress > 120) return replan(p, "stuck");
        return St.WORKING;
    }

    /** Puts the block a bridge or pillar step needs. Null when it is there and the bot can move on. */
    private St placeFor(ServerPlayer p, World w, PathSearch.Step prev, PathSearch.Step n) {
        BlockPos cell = new BlockPos(n.x(), n.y() - 1, n.z());
        if (w.floor(cell.getX(), cell.getY(), cell.getZ())) {
            placeFails = 0;
            return null;
        }
        if (Inv.count(p, Inv.JUNK) == 0) return replan(p, "out of blocks to bridge or pillar with");
        if (!w.air(cell.getX(), cell.getY(), cell.getZ()) && !w.passable(cell.getX(), cell.getY(), cell.getZ())) return null;
        p.setSprinting(false);
        p.zza = 0;
        boolean pillar = n.move() == PathSearch.PILLAR;
        if (pillar) {
            // Jump, and at the top of the jump put the block where the feet were.
            Body.face(p, n.x() + 0.5, n.z() + 0.5);
            if (p.onGround() && p.getY() < cell.getY() + 0.5) p.setJumping(true);
            if (p.getY() < cell.getY() + 1.0) return St.WORKING;
        } else {
            // Sneak at the edge so the momentum does not carry it off, then place against the floor it stands on.
            p.setShiftKeyDown(true);
            if (!p.onGround()) return St.WORKING;
        }
        if (placeWait-- > 0) return St.WORKING;
        Body.lookAt(p, net.minecraft.world.phys.Vec3.atCenterOf(cell));
        Inv.hold(p, Inv.JUNK);
        String err = Body.place(p, cell);
        if (err != null) {
            placeWait = 4;
            if (++placeFails > 5) {
                placeFails = 0;
                return replan(p, "could not " + (pillar ? "pillar up" : "bridge") + " (" + err + ")");
            }
            return St.WORKING;
        }
        placeWait = 2;
        noProgress = 0;
        {
            pillared.add(cell);
            if (pillared.size() > 64) pillared.remove(0);
        }
        return St.WORKING;
    }

    private void closeDoorBehind(ServerPlayer p, World w, PathSearch.Step next) {
        BlockPos d = openedDoor;
        if (d == null) return;
        BlockState s = w.state(d);
        if (s == null || !World.openable(s) || !World.isOpen(s)) {
            openedDoor = null;
            return;
        }
        double far = Body.eyeDist(p, d);
        if (far > 6) {
            openedDoor = null;
            return;
        }
        // Past it: not in the doorway, not about to walk back through it, and nobody else in it.
        if (far < 1.8 || next.x() == d.getX() && next.z() == d.getZ()) return;
        for (int i = idx; i < Math.min(path.size(), idx + 3); i++) {
            PathSearch.Step st = path.get(i);
            if (st.x() == d.getX() && st.z() == d.getZ()) return;
        }
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(d).expandTowards(0, 1, 0);
        if (!p.serverLevel().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, box).isEmpty()) return;
        if (far > 4.5) return;
        Body.useOn(p, d, Body.faceToward(p, d), false);
        openedDoor = null;
    }

    private boolean straightAhead() {
        if (idx + 3 > path.size()) return false;
        PathSearch.Step a = path.get(idx), b = path.get(idx + 1), c = path.get(idx + 2);
        int dx1 = b.x() - a.x(), dz1 = b.z() - a.z(), dx2 = c.x() - b.x(), dz2 = c.z() - b.z();
        return dx1 == dx2 && dz1 == dz2 && a.y() == b.y() && b.y() == c.y() && a.move() == PathSearch.WALK && b.move() == PathSearch.WALK;
    }

    /** Blocks that must be empty before stepping from prev to n, top first. */
    private static List<BlockPos> toClear(PathSearch.Step prev, PathSearch.Step n) {
        List<BlockPos> out = new ArrayList<>(4);
        switch (n.move()) {
            case PathSearch.UP -> {
                out.add(new BlockPos(prev.x(), prev.y() + 2, prev.z()));
                out.add(new BlockPos(n.x(), n.y() + 1, n.z()));
                out.add(new BlockPos(n.x(), n.y(), n.z()));
            }
            case PathSearch.DOWN -> {
                out.add(new BlockPos(n.x(), prev.y() + 1, n.z()));
                out.add(new BlockPos(n.x(), prev.y(), n.z()));
                if (n.y() == prev.y() - 1) out.add(new BlockPos(n.x(), n.y(), n.z()));
            }
            case PathSearch.DIG_DOWN -> out.add(new BlockPos(n.x(), n.y(), n.z()));
            case PathSearch.PILLAR -> out.add(new BlockPos(n.x(), n.y() + 1, n.z()));
            case PathSearch.JUMP -> {
                out.add(new BlockPos(n.x(), n.y() + 1, n.z()));
                out.add(new BlockPos(n.x(), n.y(), n.z()));
            }
            case PathSearch.WALK, PathSearch.BRIDGE -> {
                out.add(new BlockPos(n.x(), n.y() + 1, n.z()));
                out.add(new BlockPos(n.x(), n.y(), n.z()));
            }
            default -> { }
        }
        return out;
    }

    static boolean isCardinal(Direction d) {
        return d.getAxis().isHorizontal();
    }
}
