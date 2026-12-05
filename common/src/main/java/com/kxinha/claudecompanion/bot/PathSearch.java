package com.kxinha.claudecompanion.bot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Incremental A* over block positions where the bot's feet can be. Runs a budget of nodes per server tick.
 * Moves: walk, diagonal, step up, drop down, swim, climb ladders, and when allowed dig through natural terrain
 * (sideways, stairs up and down, and straight down only as a last resort). Going deep it digs a straight staircase like
 * a player does, never a shaft it cannot see the bottom of and cannot walk back up. With dirt or cobblestone in the bag
 * it also bridges gaps and pillars up one block at a time, like a player crossing a ravine or climbing out of a hole.
 * Gaps of one or two blocks are jumped.
 */
final class PathSearch {
    static final byte WALK = 0, UP = 1, DOWN = 2, SWIM = 3, CLIMB = 4, DIG_DOWN = 5, BRIDGE = 6, PILLAR = 7, JUMP = 8;

    interface Goal {
        boolean reached(int x, int y, int z);

        double h(int x, int y, int z);

        /** The spot it heads for, or null when the height is open. Lets a deep target pull the search down. */
        default double[] target() {
            return null;
        }
    }

    record Step(int x, int y, int z, byte move) {
        BlockPos pos() {
            return new BlockPos(x, y, z);
        }
    }

    record Result(List<Step> steps, boolean partial, String error) {
        boolean ok() {
            return error == null;
        }
    }

    private static final class N {
        final int x, y, z;
        double g, f, h;
        N parent;
        byte move;
        boolean closed;
        /** Blocks placed on the way here, bridging or pillaring. */
        int used;
        /** Reached by digging a stair step down, in this direction. */
        boolean stair;
        byte sdx, sdz;
        /** Steps in a row with the head under water, the air it has used up. */
        byte under;
        /** Water here, or water will flow in once it is dug. */
        boolean wet;

        N(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final double WEIGHT = 1.3;
    /** Digging straight down hides what is under the feet and leaves a shaft nobody can climb back up. */
    private static final double SHAFT = 14;
    /** A staircase that keeps one direction, instead of zigzagging into a 2x1 hole. */
    private static final double STAIR_TURN = 6;
    /** Expected extra cost per level still to go down, so a deep trip digs down at once instead of searching the surface. */
    private static final double DESCENT = 7;
    /** Digging a block that touches water lets the water in. */
    private static final double WET = 12;
    /** Cells in a row it may plan with the head under water: a breath lasts 15 seconds and swimming down is slow. */
    private static final int AIR_STEPS = 8;

    private final World w;
    private final ServerPlayer p;
    private final Goal goal;
    private final boolean dig;
    private final int maxNodes;
    /** Throwaway blocks it may place on this path. */
    private final int blocks;
    /** Sprinting needs food above 6; a two block gap needs a sprint jump. */
    private final boolean sprint;
    private final Map<Long, N> nodes = new HashMap<>();
    private final PriorityQueue<N> open = new PriorityQueue<>((a, b) -> Double.compare(a.f, b.f));
    private final Map<BlockState, Double> digCost = new IdentityHashMap<>();
    private final N start;
    private N best;
    private int expanded;

    PathSearch(World w, ServerPlayer p, BlockPos from, Goal goal, boolean dig, int maxNodes) {
        this.w = w;
        this.p = p;
        this.goal = goal;
        this.dig = dig;
        this.maxNodes = maxNodes;
        this.blocks = dig ? Math.min(64, Inv.count(p, Inv.JUNK)) : 0;
        this.sprint = com.kxinha.claudecompanion.Config.botSprint && p.getFoodData().getFoodLevel() > 6;
        start = node(from.getX(), from.getY(), from.getZ());
        start.g = 0;
        start.wet = w.water(start.x, start.y, start.z) || w.water(start.x, start.y + 1, start.z);
        start.h = goal.h(start.x, start.y, start.z);
        start.f = start.h * WEIGHT + descent(start.x, start.y, start.z);
        best = start;
        open.add(start);
    }

    private static long key(int x, int y, int z) {
        return BlockPos.asLong(x, y, z);
    }

    private N node(int x, int y, int z) {
        return nodes.computeIfAbsent(key(x, y, z), k -> new N(x, y, z));
    }

    /** Runs up to budget expansions. Null while still searching. */
    Result step(int budget) {
        for (int i = 0; i < budget; i++) {
            N c = open.poll();
            if (c == null) return finish("no path");
            if (c.closed) continue;
            c.closed = true;
            if (goal.reached(c.x, c.y, c.z)) return build(c, false);
            if (c.h < best.h) best = c;
            if (++expanded >= maxNodes) return finish("too far or blocked");
            expand(c);
        }
        return null;
    }

    private Result finish(String why) {
        if (Boolean.getBoolean("claudecompanion.debugPath")) {
            int deeper = 0;
            for (N n : nodes.values()) if (n.y < start.y) deeper++;
            com.kxinha.claudecompanion.ClaudeCompanion.LOG.info("path {}: start {} {} {} h {} best {} {} {} h {} expanded {} nodes {} deeper {} open {}", why,
                    start.x, start.y, start.z, start.h, best.x, best.y, best.z, best.h, expanded, nodes.size(), deeper, open.size());
        }
        if (best != start && best.h < start.h - 2) return build(best, true);
        return new Result(List.of(), false, why);
    }

    private Result build(N end, boolean partial) {
        List<Step> out = new ArrayList<>();
        for (N n = end; n != null && n != start; n = n.parent) out.add(new Step(n.x, n.y, n.z, n.move));
        java.util.Collections.reverse(out);
        if (Boolean.getBoolean("claudecompanion.debugPath")) {
            StringBuilder b = new StringBuilder();
            for (Step st : out) b.append(st.x()).append(',').append(st.y()).append(',').append(st.z()).append(':').append(st.move()).append(' ');
            com.kxinha.claudecompanion.ClaudeCompanion.LOG.info("path built partial {} g {} expanded {}: {}", partial, end.g, expanded, b);
        }
        return new Result(out, partial, null);
    }

    /**
     * Estimated extra cost of the levels still to go down when the target is below. Only with
     * digging: then the way down is a staircase that costs about ten per level, the straight line distance counts it as
     * one, and the search would comb the whole surface first. Walking down a cave or a slope still wins, it lowers the
     * height for less. Climbing raises this, so it never pays to go up first.
     */
    private double descent(int x, int y, int z) {
        if (!dig) return 0;
        double[] t = goal.target();
        if (t == null) return 0;
        double below = y - t[1] - 1;
        return below > 0 ? DESCENT * below : 0;
    }

    private N offer(N from, int x, int y, int z, double cost, byte move) {
        if ((move == BRIDGE || move == PILLAR) && from.used >= blocks) return null;
        N n = node(x, y, z);
        if (n.closed) return null;
        double g = from.g + cost;
        if (n.parent != null && g >= n.g) return null;
        if (n == start) return null;
        // Water follows it into everything it digs open from a wet cell, and digging under water is five times slower
        boolean dug = dig && (!w.passable(x, y, z) || !w.passable(x, y + 1, z));
        boolean wet = w.water(x, y, z) || w.water(x, y + 1, z) || dug && (from.wet || wetSide(x, y, z) || wetSide(x, y + 1, z));
        int under = w.water(x, y + 1, z) || dug && wet ? from.under + (dug ? 4 : 1) : 0;
        if (under > AIR_STEPS) return null;
        n.g = g;
        n.h = goal.h(x, y, z);
        n.f = g + n.h * WEIGHT + descent(x, y, z);
        n.parent = from;
        n.move = move;
        n.used = from.used + (move == BRIDGE || move == PILLAR ? 1 : 0);
        n.stair = false;
        n.under = (byte) under;
        n.wet = wet;
        open.add(n);
        return n;
    }

    /** Extra cost of getting the body into this cell, digging if needed. Negative when impossible. */
    private double clear(int x, int y, int z, boolean top) {
        if (w.passable(x, y, z)) return 0;
        if (!dig || !w.diggable(x, y, z, false)) return -1;
        if (top && w.fallingAbove(x, y, z)) return -1;
        BlockState s = w.state(x, y, z);
        Double c = digCost.get(s);
        if (c == null) {
            int t = Inv.breakTicks(p, s, s.getDestroySpeed(w.level, new BlockPos(x, y, z)));
            c = t > 300 ? -1.0 : 1.0 + t / 4.0;
            digCost.put(s, c);
        }
        return c + (wetSide(x, y, z) ? WET : 0);
    }

    /** Water beside or above a block floods the hole once it is dug, and digging under a lake drowns. */
    private boolean wetSide(int x, int y, int z) {
        return w.water(x, y + 1, z) || w.water(x + 1, y, z) || w.water(x - 1, y, z) || w.water(x, y, z + 1) || w.water(x, y, z - 1);
    }

    private double feetClear(int x, int y, int z) {
        return w.feetOk(x, y, z) ? 0 : clear(x, y, z, false);
    }

    private double danger(int x, int y, int z) {
        double d = 0;
        for (int[] dir : DIRS) {
            if (dir[0] != 0 && dir[1] != 0) continue;
            var s = w.state(x + dir[0], y, z + dir[1]);
            var b = w.state(x + dir[0], y - 1, z + dir[1]);
            if ((s != null && World.dangerous(s)) || (b != null && World.isLava(b))) d += 6;
        }
        return d;
    }

    /** Diving costs extra, so paths keep the head above water when they can. */
    private double drown(int x, int y, int z) {
        return w.water(x, y + 1, z) ? 3 : 0;
    }

    private boolean door(int x, int y, int z) {
        BlockState s = w.state(x, y, z), t = w.state(x, y + 1, z);
        return s != null && World.openable(s) || t != null && World.openable(t);
    }

    /** Standing on something solid, or on a block it will have placed by then. */
    private boolean onFloor(N c) {
        return c.move == BRIDGE || c.move == PILLAR || w.floor(c.x, c.y - 1, c.z);
    }

    /** An open hole: room for the body and the jump, and nothing to stand on below. */
    private boolean gap(int x, int y, int z) {
        return w.passable(x, y, z) && w.passable(x, y + 1, z) && w.passable(x, y + 2, z) && w.passable(x, y - 1, z)
                && !w.floor(x, y - 1, z) && !w.water(x, y, z) && !w.water(x, y - 1, z);
    }

    /** It walked into this cell in the same direction, so it has speed for a long jump. */
    private static boolean runUp(N c, int[] d) {
        N a = c.parent;
        return a != null && c.move == WALK && a.y == c.y && a.x == c.x - d[0] && a.z == c.z - d[1];
    }

    private void expand(N c) {
        int x = c.x, y = c.y, z = c.z;
        boolean inWater = w.water(x, y, z);
        double waterMul = inWater ? 2.0 : 1.0;

        for (int[] d : DIRS) {
            int nx = x + d[0], nz = z + d[1];
            boolean diag = d[0] != 0 && d[1] != 0;
            if (diag) {
                // Doors count as passable, but their panel blocks a corner: go through doors straight only.
                if (w.passable(x + d[0], y, z) && w.passable(x + d[0], y + 1, z)
                        && w.passable(x, y, z + d[1]) && w.passable(x, y + 1, z + d[1])
                        && w.standable(nx, y, nz) && !door(x, y, z) && !door(nx, y, nz)
                        && !door(x + d[0], y, z) && !door(x, y, z + d[1])) {
                    offer(c, nx, y, nz, 1.414 * waterMul + danger(nx, y, nz) + drown(nx, y, nz), inWater ? SWIM : WALK);
                }
                continue;
            }

            // Same level
            if (w.standable(nx, y, nz)) {
                offer(c, nx, y, nz, waterMul + danger(nx, y, nz) + drown(nx, y, nz), w.water(nx, y, nz) ? SWIM : WALK);
            } else if (dig && w.floor(nx, y - 1, nz)) {
                double a = feetClear(nx, y, nz), b = clear(nx, y + 1, nz, true);
                if (a >= 0 && b >= 0) offer(c, nx, y, nz, 1 + a + b + danger(nx, y, nz), WALK);
            } else if (blocks > 0 && !inWater && onFloor(c) && w.air(nx, y - 1, nz) && w.passable(nx, y, nz) && w.passable(nx, y + 1, nz)
                    && !w.water(nx, y, nz)) {
                // Bridge: put a block where the floor is missing and walk on. Dearer than walking around a small hole.
                offer(c, nx, y, nz, 4 + danger(nx, y, nz), BRIDGE);
            }

            // Jump a gap of one or two blocks, no blocks needed. Two need a sprint and a straight run up.
            if (!inWater && c.move != BRIDGE && c.move != PILLAR && w.floor(x, y - 1, z) && w.passable(x, y + 2, z) && gap(nx, y, nz)) {
                for (int g = 2; g <= 3; g++) {
                    int lx = x + d[0] * g, lz = z + d[1] * g;
                    if (g == 3 && !(sprint && runUp(c, d))) break;
                    if (w.standable(lx, y, lz) && w.floor(lx, y - 1, lz) && w.passable(lx, y + 2, lz) && !w.water(lx, y, lz)) {
                        offer(c, lx, y, lz, 1.5 + g + danger(lx, y, lz), JUMP);
                        break;
                    }
                    if (!gap(x + d[0] * g, y, z + d[1] * g)) break;
                }
            }

            // One up
            double head = clear(x, y + 2, z, true);
            if (head >= 0) {
                if (w.standable(nx, y + 1, nz)) {
                    offer(c, nx, y + 1, nz, 2 + head + danger(nx, y + 1, nz), UP);
                } else if (dig && w.floor(nx, y, nz)) {
                    double a = feetClear(nx, y + 1, nz), b = clear(nx, y + 2, nz, true);
                    if (a >= 0 && b >= 0) offer(c, nx, y + 1, nz, 2 + head + a + b + danger(nx, y + 1, nz), UP);
                }
            }

            // Down: walk off an edge and fall (digging into the edge first when allowed, like breaking into a cave from
            // the side), or dig a stair step down
            boolean open = w.passable(nx, y, nz) && w.passable(nx, y + 1, nz);
            double ea = open ? 0 : clear(nx, y, nz, false), eb = open ? 0 : clear(nx, y + 1, nz, true);
            if (ea >= 0 && eb >= 0 && !w.floor(nx, y - 1, nz)) {
                for (int k = 1; k <= 24; k++) {
                    int ty = y - k;
                    if (!w.feetOk(nx, ty, nz)) break;
                    if (w.standable(nx, ty, nz)) {
                        boolean wet = w.water(nx, ty, nz);
                        if (k <= 3 || open && wet && w.deepStillWater(nx, ty, nz)) {
                            offer(c, nx, ty, nz, 1 + k * 0.5 + ea + eb + danger(nx, ty, nz), wet ? SWIM : DOWN);
                        }
                        break;
                    }
                }
            } else if (dig && w.floor(nx, y - 2, nz)) {
                double a = clear(nx, y + 1, nz, true), b = clear(nx, y, nz, false), e = feetClear(nx, y - 1, nz);
                if (a >= 0 && b >= 0 && e >= 0 && (a + b + e) > 0) {
                    boolean turn = c.stair && (c.sdx != d[0] || c.sdz != d[1]);
                    N s = offer(c, nx, y - 1, nz, 1.5 + a + b + e + danger(nx, y - 1, nz) + (turn ? STAIR_TURN : 0), DOWN);
                    if (s != null) {
                        s.stair = true;
                        s.sdx = (byte) d[0];
                        s.sdz = (byte) d[1];
                    }
                }
            }
        }

        // Pillar: jump and put a block under the feet, to climb out of holes and up walls it may not dig.
        if (blocks > 0 && !inWater && onFloor(c) && !w.climbable(x, y, z) && w.passable(x, y + 2, z) && w.air(x, y, z)) {
            offer(c, x, y + 1, z, 5, PILLAR);
        }

        // Ladders and vines
        if (w.climbable(x, y, z) && w.passable(x, y + 2, z) && (w.climbable(x, y + 1, z) || w.standable(x, y + 1, z))) {
            offer(c, x, y + 1, z, 1.5, CLIMB);
        }
        if (w.climbable(x, y - 1, z) && w.passable(x, y - 1, z)) offer(c, x, y - 1, z, 1.0, CLIMB);

        // Swimming up and down
        if (inWater) {
            if (w.passable(x, y + 2, z) && (w.water(x, y + 1, z) || w.standable(x, y + 1, z))) offer(c, x, y + 1, z, 1.5, SWIM);
            if (w.water(x, y - 1, z) && w.passable(x, y - 1, z)) offer(c, x, y - 1, z, 1.5 + drown(x, y - 1, z), SWIM);
        }

        // Dig straight down onto solid ground: only when no staircase fits (tight spots, a block or two)
        if (dig && !inWater && w.diggable(x, y - 1, z, false) && w.floor(x, y - 2, z)) {
            double a = clear(x, y - 1, z, false);
            if (a > 0) offer(c, x, y - 1, z, 1 + a + danger(x, y - 1, z) + SHAFT, DIG_DOWN);
        }
    }

    // Goals

    static Goal near(double tx, double ty, double tz, double r) {
        return new Goal() {
            @Override public boolean reached(int x, int y, int z) {
                double dx = x + 0.5 - tx, dy = y - ty, dz = z + 0.5 - tz;
                return dx * dx + dz * dz + dy * dy * 0.5 <= r * r;
            }

            @Override public double h(int x, int y, int z) {
                double dx = x + 0.5 - tx, dy = y - ty, dz = z + 0.5 - tz;
                return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - r);
            }

            @Override public double[] target() {
                return new double[]{tx, ty, tz};
            }
        };
    }

    /** At least r blocks from a spot, for running away from something that cannot be fought. */
    static Goal away(double fx, double fy, double fz, double r) {
        return new Goal() {
            @Override public boolean reached(int x, int y, int z) {
                double dx = x + 0.5 - fx, dy = y - fy, dz = z + 0.5 - fz;
                return dx * dx + dy * dy + dz * dz >= r * r;
            }

            @Override public double h(int x, int y, int z) {
                double dx = x + 0.5 - fx, dy = y - fy, dz = z + 0.5 - fz;
                return Math.max(0, r - Math.sqrt(dx * dx + dy * dy + dz * dz));
            }
        };
    }

    /** Any height within r blocks horizontally, for far places where the ground height is not known yet. */
    static Goal nearXZ(double tx, double tz, double r) {
        return new Goal() {
            @Override public boolean reached(int x, int y, int z) {
                double dx = x + 0.5 - tx, dz = z + 0.5 - tz;
                return dx * dx + dz * dz <= r * r;
            }

            @Override public double h(int x, int y, int z) {
                double dx = x + 0.5 - tx, dz = z + 0.5 - tz;
                return Math.max(0, Math.sqrt(dx * dx + dz * dz) - r);
            }
        };
    }

    /** Stand where the eyes are within reach of the block and the block can be hit. */
    static Goal reach(World w, BlockPos b, double reach) {
        boolean exposed = w.exposed(b.getX(), b.getY(), b.getZ());
        double cx = b.getX() + 0.5, cy = b.getY() + 0.5, cz = b.getZ() + 0.5;
        return new Goal() {
            @Override public boolean reached(int x, int y, int z) {
                if (x == b.getX() && z == b.getZ() && (y == b.getY() || y + 1 == b.getY())) return false;
                double dx = x + 0.5 - cx, dy = y + 1.62 - cy, dz = z + 0.5 - cz;
                if (dx * dx + dy * dy + dz * dz > reach * reach) return false;
                if (exposed) return true;
                int ax = Math.abs(x - b.getX()), az = Math.abs(z - b.getZ());
                int dyFeet = b.getY() - y;
                return (ax + az == 1 && (dyFeet == 0 || dyFeet == 1)) || (ax == 0 && az == 0 && (dyFeet == -1 || dyFeet == 2));
            }

            @Override public double h(int x, int y, int z) {
                double dx = x + 0.5 - cx, dy = y + 1.62 - cy, dz = z + 0.5 - cz;
                return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - reach + 0.5);
            }

            @Override public double[] target() {
                return new double[]{cx, b.getY(), cz};
            }
        };
    }
}
