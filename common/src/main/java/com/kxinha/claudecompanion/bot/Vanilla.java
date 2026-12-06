package com.kxinha.claudecompanion.bot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Vanilla progression the way a player does it: obsidian from lava, the Nether portal. */
final class Vanilla {
    private Vanilla() {}

    static final Predicate<ItemStack> OBSIDIAN = st -> st.is(Items.OBSIDIAN);
    static final Predicate<ItemStack> DIAMOND_PICK = st -> st.is(Items.DIAMOND_PICKAXE) || st.is(Items.NETHERITE_PICKAXE);

    /**
     * The nether_portal tool: makes the obsidian it lacks (water bucket on lava, mined with a diamond pickaxe),
     * builds a 4x5 frame with filler blocks in the corners, and lights it with flint and steel.
     */
    static Object portal(Bot b, ServerPlayer p, BlockPos at) {
        int have = Inv.count(p, OBSIDIAN);
        List<String> miss = new ArrayList<>();
        if (have < 10) {
            if (Inv.find(p, DIAMOND_PICK) < 0) miss.add("a diamond pickaxe (only it mines obsidian)");
            if (Inv.find(p, st -> st.is(Items.WATER_BUCKET)) < 0) miss.add("a water bucket (pour it on lava to make obsidian)");
        }
        if (Inv.find(p, st -> st.is(Items.FLINT_AND_STEEL) || st.is(Items.FIRE_CHARGE)) < 0) miss.add("flint and steel (craft 1 iron ingot + 1 flint, flint drops from gravel)");
        if (Inv.count(p, Inv.JUNK) < 4) miss.add("4 filler blocks for the corners, like cobblestone or dirt");
        if (!miss.isEmpty()) return "First get " + String.join(", ", miss) + ". You have " + have + " of 10 obsidian.";
        if (p.serverLevel().dimension() != net.minecraft.world.level.Level.OVERWORLD && p.serverLevel().dimension() != net.minecraft.world.level.Level.NETHER)
            return "Nether portals only work in the Overworld and the Nether.";
        Plans.Seq s = new Plans.Seq("nether_portal", "Nether portal");
        if (have < 10) s.step("obsidian", new Obsidian(10), false);
        s.step("frame", new Plans.Lazy("frame", () -> frame(p, at)), false);
        return s;
    }

    /** Dangers of the Nether and the End a player keeps in mind. */
    static void dimensionHints(ServerPlayer p, List<String> h) {
        var dim = p.serverLevel().dimension();
        if (dim == net.minecraft.world.level.Level.NETHER) {
            boolean gold = false;
            for (ItemStack a : p.getArmorSlots()) if (a.getItem() instanceof net.minecraft.world.item.ArmorItem ai && ai.getMaterial() == net.minecraft.world.item.ArmorMaterials.GOLD) gold = true;
            if (!gold) h.add("Nether: piglins attack you on sight unless you wear at least one gold armor piece (gold boots are 4 ingots); never hit a zombified piglin, the whole group comes");
            h.add("Nether: water does not work here, beds explode, lava is everywhere (look before you dig down or step off ledges); ghast fireballs get punched back by a hit, you do that by yourself");
        } else if (dim == net.minecraft.world.level.Level.END) {
            h.add("End: never look at endermen and never hit them unless ready; the edges drop into the void, which kills and loses all items");
        }
    }

    /** A ghast fireball flying at it within reach: punch it back, the way players do. True while it handles one. */
    static boolean deflectFireball(ServerPlayer p) {
        for (var f : p.serverLevel().getEntitiesOfClass(net.minecraft.world.entity.projectile.LargeFireball.class, p.getBoundingBox().inflate(6))) {
            Vec3 v = f.getDeltaMovement(), to = p.getEyePosition().subtract(f.position());
            if (v.lengthSqr() < 1e-4 || v.normalize().dot(to.normalize()) < 0.7) continue;
            double d = to.length();
            if (d > 4.2) {
                Body.lookAt(p, f.position());
                return true;
            }
            Body.lookAt(p, f.position());
            p.attack(f);
            p.swing(InteractionHand.MAIN_HAND);
            return true;
        }
        return false;
    }

    /** The way to the Ender Dragon once it has a diamond pickaxe, one step at a time. */
    static String endgame(ServerPlayer p) {
        int rods = Inv.count(p, st -> st.is(Items.BLAZE_ROD)), powder = Inv.count(p, st -> st.is(Items.BLAZE_POWDER)),
                pearls = Inv.count(p, st -> st.is(Items.ENDER_PEARL)), eyes = Inv.count(p, st -> st.is(Items.ENDER_EYE));
        var dim = p.serverLevel().dimension();
        boolean nether = dim == net.minecraft.world.level.Level.NETHER, end = dim == net.minecraft.world.level.Level.END;
        if (end) return "kill the Ender Dragon: first shoot the end crystals on top of the obsidian towers with a bow, then hit the dragon when it lands on the portal";
        int eyePower = eyes + Math.min(pearls, rods * 2 + powder);
        if (eyePower >= 12) {
            if (nether) return "go back to the Overworld (use_portal) and look for the stronghold";
            if (eyes < 12) return "craft blaze powder from blaze rods, then 12 eyes of ender (1 pearl + 1 powder each)";
            return "find the stronghold: throw an eye of ender (use_item ender_eye) and walk the way it flies, again until it goes down into the ground";
        }
        if (!nether) {
            boolean portal = false;
            for (BlockPos q : BlockPos.betweenClosed(p.blockPosition().offset(-24, -8, -24), p.blockPosition().offset(24, 8, 24)))
                if (p.serverLevel().getBlockState(q).is(Blocks.NETHER_PORTAL)) {
                    portal = true;
                    break;
                }
            if (portal) return "go to the Nether: use_portal (write the portal coordinates in your notes first)";
            return "make a Nether portal with the nether_portal tool (needs a water bucket, a diamond pickaxe, flint and steel and lava nearby)";
        }
        if (rods * 2 + powder < 12 - eyes) return "find a Nether fortress (dark red nether brick walls) and kill blazes there for " + Math.max(1, (13 - eyes - powder) / 2) + " blaze rods; carry food, a bow and fire resistance if you can";
        return "get " + (12 - eyes - pearls) + " more ender pearls: kill endermen (warped forest has many) or barter gold ingots with piglins; wear gold armor so piglins stay calm";
    }

    /** Picks a spot and returns the build steps plus the lighting, as one sequence. */
    private static Action frame(ServerPlayer p, BlockPos at) {
        ServerLevel lvl = p.serverLevel();
        Direction fwd = p.getDirection(), right = fwd.getClockWise();
        BlockPos base = at != null && fits(lvl, at, right) ? at : null;
        if (base == null && at != null && fits(lvl, at, fwd)) {
            base = at;
            right = fwd;
        }
        BlockPos me = p.blockPosition();
        for (int d = 2; d <= 7 && base == null; d++) {
            for (int dy : new int[]{0, -1, 1, -2, 2}) {
                for (int side : new int[]{-1, 0, -2, 1, -3}) {
                    BlockPos c = me.relative(fwd, d).relative(right, side).above(dy);
                    if (fits(lvl, c, right)) {
                        base = c;
                        break;
                    }
                }
                if (base != null) break;
            }
        }
        if (base == null) return new Err("No flat open spot 4 wide and 5 tall in front of you. Turn or walk to open flat ground and try again, or give x y z.");
        Direction r = right;
        BlockPos b0 = base;
        List<BlockPos> lowCorners = List.of(b0, b0.relative(r, 3));
        List<BlockPos> obs = new ArrayList<>();
        obs.add(b0.relative(r, 1));
        obs.add(b0.relative(r, 2));
        for (int j = 1; j <= 3; j++) {
            obs.add(b0.relative(r, 0).above(j));
            obs.add(b0.relative(r, 3).above(j));
        }
        List<BlockPos> topCorners = List.of(b0.above(4), b0.relative(r, 3).above(4));
        List<BlockPos> top = List.of(b0.relative(r, 1).above(4), b0.relative(r, 2).above(4));
        Plans.Seq s = new Plans.Seq("frame", "portal frame at " + Actions.fmt(b0));
        s.step("corners", new Actions.Build(Inv.JUNK, "filler", lowCorners), false);
        s.step("sides", new Actions.Build(OBSIDIAN, "obsidian", obs), false);
        s.step("top corners", new Actions.Build(Inv.JUNK, "filler", topCorners), false);
        s.step("top", new Actions.Build(OBSIDIAN, "obsidian", top), false);
        s.step("light", new Light(b0.relative(r, 1)), false);
        return s;
    }

    /** A 4 wide, 5 tall open box at base going right, with ground under its bottom row. */
    private static boolean fits(ServerLevel lvl, BlockPos base, Direction right) {
        for (int i = 0; i < 4; i++) {
            BlockPos g = base.relative(right, i).below();
            if (!lvl.getBlockState(g).isFaceSturdy(lvl, g, Direction.UP)) return false;
            for (int j = 0; j < 5; j++) {
                BlockPos c = base.relative(right, i).above(j);
                BlockState s = lvl.getBlockState(c);
                if (!(s.isAir() || s.canBeReplaced()) || !s.getFluidState().isEmpty()) return false;
            }
        }
        return true;
    }

    static final class Err extends Action {
        Err(String msg) {
            super("error");
            fail(msg);
        }

        @Override
        void tick(Bot b, ServerPlayer p) {}
    }

    /** Lights the portal from the inside top face of a bottom obsidian block. */
    static final class Light extends Actions.AtBlock {
        private int tries;

        Light(BlockPos floor) {
            super("light", floor);
        }

        @Override
        void act(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            if (lvl.getBlockState(pos.above()).is(Blocks.NETHER_PORTAL)) {
                ok("the portal is lit at " + Actions.fmt(pos.above()) + ". Walk into it (go_to that spot) and stand still 4 seconds to go to the Nether");
                return;
            }
            if (ticks % 10 != 0) return;
            if (++tries > 4) {
                fail("the portal did not light, check the frame is complete: 2 obsidian at the bottom, 3 up each side, 2 on top");
                return;
            }
            if (!Inv.hold(p, st -> st.is(Items.FLINT_AND_STEEL) || st.is(Items.FIRE_CHARGE))) {
                fail("no flint and steel");
                return;
            }
            Body.lookAt(p, new Vec3(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5));
            Body.useOn(p, pos, Direction.UP, false);
        }
    }

    /** Pours water on lava sources until it has mined enough obsidian. */
    static final class Obsidian extends Action {
        private final int want;
        private final Set<Long> tried = new HashSet<>();
        private BlockPos lava;
        private Action mine;
        private int phase, wait, made;
        private boolean poured;
        private String lastRay = "";

        Obsidian(int want) {
            super("obsidian");
            this.want = want;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            int have = Inv.count(p, OBSIDIAN);
            if (have >= want) {
                ok("have " + have + " obsidian");
                return;
            }
            if (mine != null) {
                mine.ticks++;
                mine.tick(b, p);
                status = "mining obsidian, " + have + "/" + want;
                if (!mine.done()) return;
                mine.cleanup(b, p);
                mine = null;
            }
            // Obsidian already around (from an earlier pour, or a ruined portal): mine it first.
            if (phase == 0 && near(lvl, p.blockPosition(), 8) && Inv.find(p, DIAMOND_PICK) >= 0) {
                mine = new Actions.Mine(s -> s.is(Blocks.OBSIDIAN), "obsidian", want - have, 8, false);
                phase = 1;
                return;
            }
            phase = Math.max(phase, 1);
            if (lava == null) {
                lava = findLava(lvl, p.blockPosition(), 32);
                if (lava == null) {
                    fail("no lava pool with open air above it within 32 blocks (have " + have + " of " + want + " obsidian). Explore, caves around y 10 have many lava lakes");
                    return;
                }
                wait = 0;
            }
            status = "making obsidian at the lava at " + Actions.fmt(lava) + ", " + have + "/" + want;
            if (Body.eyeDist(p, lava) > 4.0 || b.nav.state() == Nav.St.WORKING) {
                if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.reach(new World(lvl), lava, 3.8), true);
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) {
                    tried.add(lava.asLong());
                    lava = null;
                    return;
                }
                if (st != Nav.St.ARRIVED) return;
                b.nav.stop(p);
            }
            if (!poured) {
                if (!lvl.getFluidState(lava).is(FluidTags.LAVA)) {
                    lava = null;
                    return;
                }
                if (!Inv.hold(p, st -> st.is(Items.WATER_BUCKET))) {
                    fail("no water bucket");
                    return;
                }
                Body.lookAt(p, new Vec3(lava.getX() + 0.5, lava.getY() + 0.9, lava.getZ() + 0.5));
                p.gameMode.useItem(p, lvl, p.getMainHandItem(), InteractionHand.MAIN_HAND);
                if (!p.getMainHandItem().is(Items.WATER_BUCKET)) {
                    poured = true;
                    wait = 0;
                } else if (++wait > 6) {
                    tried.add(lava.asLong());
                    lava = null;
                }
                return;
            }
            // Let the lava around turn, then take the water back from its source block.
            if (++wait < 30) return;
            if (Inv.find(p, st -> st.is(Items.WATER_BUCKET)) < 0) {
                BlockPos src = water(lvl, lava, 4);
                if (src == null) src = water(lvl, p.blockPosition(), 24);
                if (src == null || wait > 400) {
                    fail("could not take the water back near " + Actions.fmt(lava) + (src == null ? ", the water is gone and there is no other water within 24 blocks to fill the bucket" : ", ray " + lastRay));
                    return;
                }
                // Only scoop when the bucket's own ray lands on that water, never on lava in front of it.
                Vec3 eye = p.getEyePosition(), aim = new Vec3(src.getX() + 0.5, src.getY() + 0.5, src.getZ() + 0.5);
                var hit = lvl.clip(new net.minecraft.world.level.ClipContext(eye, eye.add(aim.subtract(eye).normalize().scale(5)),
                        net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.SOURCE_ONLY, p));
                lastRay = hit.getType() + " " + Actions.fmt(hit.getBlockPos()) + " from " + Actions.fmt(p.blockPosition()) + " to " + Actions.fmt(src);
                if (!hit.getBlockPos().equals(src)) {
                    final BlockPos w = src;
                    PathSearch.Goal near = PathSearch.near(w.getX() + 0.5, w.getY() + 1, w.getZ() + 0.5, 4);
                    if (b.nav.state() != Nav.St.WORKING) b.nav.go(new PathSearch.Goal() {
                        @Override public boolean reached(int x, int y, int z) {
                            return near.reached(x, y, z) && y > w.getY() && dry(lvl, new BlockPos(x, y, z)) && sees(lvl, p, new Vec3(x + 0.5, y + 1.62, z + 0.5), w);
                        }

                        @Override public double h(int x, int y, int z) {
                            return near.h(x, y, z);
                        }
                    }, false);
                    if (b.nav.tick(p) == Nav.St.ARRIVED) b.nav.stop(p);
                    return;
                }
                b.nav.stop(p);
                if (Inv.hold(p, st -> st.is(Items.BUCKET))) {
                    Body.lookAt(p, aim);
                    p.gameMode.useItem(p, lvl, p.getMainHandItem(), InteractionHand.MAIN_HAND);
                }
                return;
            }
            poured = false;
            made++;
            lava = null;
            if (Inv.find(p, DIAMOND_PICK) < 0) {
                fail("made obsidian but have no diamond pickaxe to mine it");
                return;
            }
            mine = new Actions.Mine(s -> s.is(Blocks.OBSIDIAN), "obsidian", want - have, 8, false);
            if (made > 12) fail("poured 12 times and still have only " + have + " obsidian");
        }

        /** Nearest still water source to c, any lake will do to fill a bucket. */
        static BlockPos water(ServerLevel lvl, BlockPos c, int r) {
            BlockPos best = null;
            double bd = Double.MAX_VALUE;
            for (BlockPos q : BlockPos.betweenClosed(c.offset(-r, -Math.min(r, 8), -r), c.offset(r, Math.min(r, 8), r))) {
                var f = lvl.getFluidState(q);
                if (!f.is(FluidTags.WATER) || !f.isSource()) continue;
                double d = q.distSqr(c);
                if (d < bd) {
                    bd = d;
                    best = q.immutable();
                }
            }
            return best;
        }

        /** No water or lava in or next to the feet and head cells, or right under the feet. */
        static boolean dry(ServerLevel lvl, BlockPos feet) {
            for (BlockPos q : BlockPos.betweenClosed(feet.offset(-1, -1, -1), feet.offset(1, 1, 1)))
                if (!lvl.getFluidState(q).isEmpty() && (q.getY() >= feet.getY() || (q.getX() == feet.getX() && q.getZ() == feet.getZ()))) return false;
            return true;
        }

        /** The bucket's ray from that eye towards the water lands on it. */
        static boolean sees(ServerLevel lvl, ServerPlayer p, Vec3 eye, BlockPos w) {
            Vec3 aim = Vec3.atCenterOf(w);
            var hit = lvl.clip(new net.minecraft.world.level.ClipContext(eye, eye.add(aim.subtract(eye).normalize().scale(5)),
                    net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.SOURCE_ONLY, p));
            return hit.getBlockPos().equals(w);
        }

        private static boolean near(ServerLevel lvl, BlockPos c, int r) {
            for (BlockPos q : BlockPos.betweenClosed(c.offset(-r, -4, -r), c.offset(r, 4, r)))
                if (lvl.getBlockState(q).is(Blocks.OBSIDIAN)) return true;
            return false;
        }

        /** Nearest lava source with air or water above (a surface it can pour onto), not already tried. */
        private BlockPos findLava(ServerLevel lvl, BlockPos c, int r) {
            BlockPos best = null;
            double bd = Double.MAX_VALUE;
            for (BlockPos q : BlockPos.betweenClosed(c.offset(-r, -16, -r), c.offset(r, 8, r))) {
                var f = lvl.getFluidState(q);
                if (!f.is(FluidTags.LAVA) || !f.isSource() || tried.contains(q.asLong())) continue;
                if (!lvl.getBlockState(q.above()).isAir()) continue;
                double d = q.distSqr(c);
                if (d < bd) {
                    bd = d;
                    best = q.immutable();
                }
            }
            return best;
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            if (mine != null) mine.cleanup(b, p);
            b.nav.stop(p);
        }
    }

    /** Walks into the nearest Nether or End portal and stays there until it takes the bot to the other side. */
    static final class UsePortal extends Action {
        private final boolean end;
        private BlockPos cell;
        private net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> from;
        private int inside, out;

        UsePortal(boolean end) {
            super("use_portal");
            this.end = end;
        }

        @Override
        boolean interruptible() {
            return cell == null || inside == 0;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            if (from == null) from = lvl.dimension();
            if (lvl.dimension() != from) {
                b.nav.stop(p);
                ok("went through the portal, now in " + lvl.dimension().location() + " at " + Actions.fmt(p.blockPosition())
                        + ". Remember this spot (set_notes), the way back is the portal you stand in");
                return;
            }
            if (cell == null) {
                cell = find(lvl, p.blockPosition(), 48);
                if (cell == null) {
                    fail("no " + (end ? "lit End portal" : "lit Nether portal") + " within 48 blocks");
                    return;
                }
            }
            var here = lvl.getBlockState(p.blockPosition());
            boolean in = here.is(Blocks.NETHER_PORTAL) || here.is(Blocks.END_PORTAL);
            // Just came through: the game only lets a player use a portal again after stepping out of it for a moment.
            if (p.isOnPortalCooldown() || out > 0) {
                if (in || b.nav.state() == Nav.St.WORKING) {
                    status = "stepping out of the portal first";
                    if (b.nav.state() != Nav.St.WORKING) {
                        final BlockPos c = p.blockPosition();
                        b.nav.go(new PathSearch.Goal() {
                            @Override public boolean reached(int x, int y, int z) {
                                var st = lvl.getBlockState(new BlockPos(x, y, z));
                                return !st.is(Blocks.NETHER_PORTAL) && !st.is(Blocks.END_PORTAL) && Math.abs(x - c.getX()) + Math.abs(z - c.getZ()) >= 2;
                            }

                            @Override public double h(int x, int y, int z) {
                                return 0;
                            }
                        }, false);
                    }
                    Nav.St st = b.nav.tick(p);
                    if (st == Nav.St.FAILED) fail("could not step out of the portal to use it again (" + b.nav.error + ")");
                    if (st == Nav.St.ARRIVED) b.nav.stop(p);
                    out = 1;
                    return;
                }
                if (p.isOnPortalCooldown() || ++out < 10) return;
                out = 0;
            }
            if (in) {
                b.nav.stop(p);
                p.setDeltaMovement(0, p.getDeltaMovement().y, 0);
                status = "standing in the portal";
                if (++inside > 200) fail("stood in the portal for 10 seconds and nothing happened");
                return;
            }
            status = "walking to the portal at " + Actions.fmt(cell);
            if (b.nav.state() != Nav.St.WORKING) {
                final BlockPos c = cell;
                b.nav.go(new PathSearch.Goal() {
                    @Override public boolean reached(int x, int y, int z) {
                        return x == c.getX() && y == c.getY() && z == c.getZ();
                    }

                    @Override public double h(int x, int y, int z) {
                        return Math.abs(x - c.getX()) + Math.abs(y - c.getY()) + Math.abs(z - c.getZ());
                    }
                }, false);
            }
            Nav.St st = b.nav.tick(p);
            if (st == Nav.St.FAILED) fail("could not walk into the portal at " + Actions.fmt(cell) + " (" + b.nav.error + ")");
            else if (st == Nav.St.ARRIVED || st == Nav.St.IDLE) {
                // Step the last bit into the middle of the portal block.
                Body.lookAt(p, Vec3.atBottomCenterOf(cell));
                Vec3 d = Vec3.atBottomCenterOf(cell).subtract(p.position());
                p.setDeltaMovement(d.x * 0.3, p.getDeltaMovement().y, d.z * 0.3);
            }
        }

        /** A portal cell a body can stand in: the lowest one of its column (End portals are one flat layer). */
        private BlockPos find(ServerLevel lvl, BlockPos c, int r) {
            BlockPos best = null;
            double bd = Double.MAX_VALUE;
            for (BlockPos q : BlockPos.betweenClosed(c.offset(-r, -24, -r), c.offset(r, 24, r))) {
                BlockState s = lvl.getBlockState(q);
                if (!(end ? s.is(Blocks.END_PORTAL) : s.is(Blocks.NETHER_PORTAL))) continue;
                if (!end && lvl.getBlockState(q.below()).is(Blocks.NETHER_PORTAL)) continue;
                double d = q.distSqr(c);
                if (d < bd) {
                    bd = d;
                    best = q.immutable();
                }
            }
            return best;
        }
    }
}
