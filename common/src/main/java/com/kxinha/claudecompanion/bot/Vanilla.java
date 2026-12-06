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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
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
            h.add("End: never look at endermen and never hit them unless ready (a carved pumpkin, shears on a pumpkin, worn on the head keeps them calm, fight_dragon puts it on); the edges drop into the void, which kills and loses all items");
        }
    }

    /** Standing in a fire block (blaze and ghast fireballs light the ground): step out of it first, before eating or fighting. */
    /**
     * Falling far with a water bucket: look straight down and pour it on the ground just before landing, so the fall
     * does no damage (the "water bucket clutch"), then scoop the water back up. Not in the Nether, water boils there.
     * Returns the cell where water was poured (to take back later), or null.
     */
    static BlockPos clutch(ServerPlayer p) {
        if (p.onGround() || p.isInWater() || p.fallDistance < 4 || p.getDeltaMovement().y > -0.4) return null;
        ServerLevel lvl = p.serverLevel();
        if (lvl.dimensionType().ultraWarm()) return null;
        int slot = Inv.find(p, st -> st.is(Items.WATER_BUCKET));
        if (slot < 0) return null;
        // Fall damage is fallDistance - 3: anything that would hurt is worth it.
        BlockPos feet = p.blockPosition();
        BlockPos ground = null;
        for (int d = 1; d <= 5; d++) {
            BlockPos q = feet.below(d);
            if (!lvl.getBlockState(q).getCollisionShape(lvl, q).isEmpty()) {
                ground = q;
                break;
            }
            if (!lvl.getFluidState(q).isEmpty()) return null;
        }
        if (ground == null) return null;
        // Lands within the next couple of ticks: pour now (water flows in the same tick it is placed).
        double gap = p.getY() - (ground.getY() + 1);
        if (gap > Math.max(2.0, -p.getDeltaMovement().y * 2.2)) return null;
        Inv.select(p, slot);
        if (p.isUsingItem()) p.stopUsingItem();
        Body.setRot(p, p.getYRot(), 90f);
        p.gameMode.useItem(p, lvl, p.getMainHandItem(), InteractionHand.MAIN_HAND);
        BlockPos w = ground.above();
        return lvl.getFluidState(w).is(FluidTags.WATER) ? w : null;
    }

    /** Takes back the clutch water once standing (an empty bucket in the hand, looking at the source). True when done. */
    static boolean scoopClutch(ServerPlayer p, BlockPos w) {
        ServerLevel lvl = p.serverLevel();
        if (!lvl.getFluidState(w).isSource() || !lvl.getFluidState(w).is(FluidTags.WATER)) return true;
        if (!p.onGround() && !p.isInWater()) return false;
        int slot = Inv.find(p, st -> st.is(Items.BUCKET));
        if (slot < 0) return true;
        Inv.select(p, slot);
        Body.lookAt(p, Vec3.atCenterOf(w).add(0, -0.3, 0));
        p.gameMode.useItem(p, lvl, p.getMainHandItem(), InteractionHand.MAIN_HAND);
        return !lvl.getFluidState(w).isSource();
    }

    /** In lava: swim and jump straight for the nearest dry ground, nothing else matters. */
    static boolean escapeLava(ServerPlayer p) {
        if (!p.isInLava()) return false;
        ServerLevel lvl = p.serverLevel();
        World w = new World(lvl);
        BlockPos at = p.blockPosition();
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos c : BlockPos.betweenClosed(at.offset(-5, -1, -5), at.offset(5, 2, 5))) {
            if (!w.standable(c.getX(), c.getY(), c.getZ())) continue;
            if (lvl.getFluidState(c).is(FluidTags.LAVA) || lvl.getFluidState(c.above()).is(FluidTags.LAVA)) continue;
            double d = c.distToCenterSqr(p.getX(), p.getY(), p.getZ()) + Math.max(0, c.getY() - at.getY()) * 2;
            if (d < bd) {
                bd = d;
                best = c.immutable();
            }
        }
        if (p.isUsingItem()) p.stopUsingItem();
        if (best != null) Body.face(p, best.getX() + 0.5, best.getZ() + 0.5);
        p.zza = 1;
        p.setSprinting(true);
        p.setJumping(true);
        return true;
    }

    static boolean escapeFire(ServerPlayer p) {
        ServerLevel lvl = p.serverLevel();
        BlockPos at = null;
        // The body overlaps up to four cells: fire in any of them burns.
        for (BlockPos c : BlockPos.betweenClosed(BlockPos.containing(p.getBoundingBox().minX, p.getY(), p.getBoundingBox().minZ),
                BlockPos.containing(p.getBoundingBox().maxX, p.getY() + 1, p.getBoundingBox().maxZ))) {
            if (lvl.getBlockState(c).getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock) {
                at = c.immutable();
                break;
            }
        }
        if (at == null) return false;
        // Punch the fire out like a player does; walled in (bunker, shelter) there is no way to step out.
        p.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        if (p.gameMode.destroyBlock(at)) return true;
        double bestScore = -1;
        double bx = 0, bz = 0;
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4, dx = Math.cos(a), dz = Math.sin(a);
            BlockPos to = BlockPos.containing(p.getX() + dx * 1.2, p.getY() + 0.05, p.getZ() + dz * 1.2);
            if (lvl.getBlockState(to).getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock) continue;
            if (!Fight.safeAhead(p, dx, dz, 1.2)) continue;
            double sc = Fight.lavaEdge(p, dx, dz, 1) ? 0.5 : 1;
            if (sc > bestScore) {
                bestScore = sc;
                bx = dx;
                bz = dz;
            }
        }
        if (bestScore < 0) return false;
        if (p.isUsingItem()) p.stopUsingItem();
        Body.face(p, p.getX() + bx, p.getZ() + bz);
        p.zza = 1;
        p.setSprinting(false);
        return true;
    }

    /**
     * Lava right next to where it stands or walks (a fortress lava pocket, a cave pool): cover it with a cheap block
     * like a player does before fighting there, so a knockback cannot push it in. One block every 6 ticks.
     */
    static boolean plugLava(Bot b, ServerPlayer p) {
        if (b.tickCount % 3 != 0 || p.isUsingItem()) return false;
        ServerLevel lvl = p.serverLevel();
        BlockPos c = p.blockPosition();
        BlockPos best = null;
        double bd = 9;
        for (BlockPos q : BlockPos.betweenClosed(c.offset(-2, -1, -2), c.offset(2, 0, 2))) {
            if (!lvl.getFluidState(q).is(FluidTags.LAVA)) continue;
            if (Body.eyeDist(p, q) > 4.4) continue;
            double d = q.distSqr(c);
            if (d < bd) {
                bd = d;
                best = q.immutable();
            }
        }
        if (best == null) return false;
        int slot = Inv.find(p, Inv.JUNK);
        if (slot < 0) return false;
        int held = p.getInventory().selected;
        Inv.select(p, slot);
        String err = Body.place(p, best);
        if (err != null) {
            Inv.select(p, held);
            return false;
        }
        return true;
    }

    /**
     * Fighting in the Nether next to a drop (fortress bridges, ledges over the lava sea): widen the floor around it with
     * a cheap block, so a hit or a fireball cannot knock it over the edge. One block every 3 ticks.
     */
    static boolean railEdges(Bot b, ServerPlayer p) {
        if (b.tickCount % 3 != 1 || p.isUsingItem() || !p.onGround()) return false;
        ServerLevel lvl = p.serverLevel();
        World w = new World(lvl);
        BlockPos c = p.blockPosition();
        if (!w.floor(c.getX(), c.getY() - 1, c.getZ())) return false;
        BlockPos best = null;
        double bd = 99;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos q = c.offset(dx, -1, dz);
                if (!lvl.getBlockState(q).canBeReplaced()) continue;
                // Only a real drop: nothing to land on within 3 blocks, or lava below.
                boolean drop = true;
                for (int d = 1; d <= 3 && drop; d++) {
                    BlockPos u = q.below(d - 1);
                    if (lvl.getFluidState(u).is(FluidTags.LAVA)) break;
                    if (!lvl.getBlockState(u).canBeReplaced()) drop = false;
                }
                if (!drop || !w.passable(q.getX(), q.getY() + 1, q.getZ())) continue;
                // Orthogonal first: the diagonals need those as a side to click on.
                double d = Math.abs(dx) + Math.abs(dz) + q.getCenter().distanceToSqr(p.position()) * 0.1;
                if (d < bd) {
                    bd = d;
                    best = q;
                }
            }
        }
        if (best == null) return false;
        int slot = Inv.find(p, Inv.JUNK);
        if (slot < 0) return false;
        int held = p.getInventory().selected;
        Inv.select(p, slot);
        if (Body.place(p, best) != null) {
            Inv.select(p, held);
            return false;
        }
        return true;
    }

    /**
     * Low on health with blazes or ghasts shooting: walk to a nearby spot none of them can see (behind a wall or pillar)
     * and heal there; their fireballs need a clear line. True while it is moving there or hiding.
     */
    static boolean takeCover(Bot b, ServerPlayer p) {
        ServerLevel lvl = p.serverLevel();
        var fliers = lvl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, p.getBoundingBox().inflate(32),
                m -> m.isAlive() && (m instanceof net.minecraft.world.entity.monster.Blaze || m instanceof net.minecraft.world.entity.monster.Ghast));
        if (fliers.isEmpty()) return false;
        if (hidden(lvl, p, p.getEyePosition(), fliers)) {
            b.nav.stop(p);
            Fight.guard(b, p, true);
            return true;
        }
        if (b.nav.state() == Nav.St.WORKING) {
            b.nav.tick(p);
            return true;
        }
        World w = new World(lvl);
        BlockPos c = p.blockPosition(), best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(c.offset(-10, -3, -10), c.offset(10, 3, 10))) {
            if (!w.floor(q.getX(), q.getY() - 1, q.getZ()) || !w.passable(q.getX(), q.getY(), q.getZ()) || !w.passable(q.getX(), q.getY() + 1, q.getZ())) continue;
            if (!lvl.getFluidState(q).isEmpty() || !lvl.getFluidState(q.below()).isEmpty()) continue;
            double d = q.distSqr(c);
            if (d >= bd) continue;
            if (!hidden(lvl, p, new Vec3(q.getX() + 0.5, q.getY() + 1.62, q.getZ() + 0.5), fliers)) continue;
            bd = d;
            best = q.immutable();
        }
        if (best == null) return false;
        b.nav.go(PathSearch.near(best.getX() + 0.5, best.getY(), best.getZ() + 0.5, 0.5), false);
        b.nav.tick(p);
        return true;
    }

    private static boolean hidden(ServerLevel lvl, ServerPlayer p, Vec3 eye, List<net.minecraft.world.entity.Mob> from) {
        for (var m : from) {
            var hit = lvl.clip(new net.minecraft.world.level.ClipContext(m.getEyePosition(), eye,
                    net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, p));
            if (hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS) return false;
        }
        return true;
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
        if (end) return "kill the Ender Dragon with the fight_dragon tool (bow, 64+ arrows, armor, food, blocks, a water bucket for falls, a carved pumpkin against endermen)";
        int eyePower = eyes + Math.min(pearls, rods * 2 + powder);
        if (eyePower >= 12) {
            if (nether) return "go back to the Overworld (use_portal) and look for the stronghold";
            if (eyes < 12) return "craft blaze powder from blaze rods, then 12 eyes of ender (1 pearl + 1 powder each)";
            return "find the stronghold and open the End portal with the find_stronghold tool";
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
        if (rods * 2 + powder < 12 - eyes) return "find a Nether fortress (explore looking_for fortress), then the blaze_rods tool there for " + Math.max(1, (13 - eyes - powder) / 2) + " blaze rods; carry food, a bow and fire resistance if you can";
        return "get " + (12 - eyes - pearls) + " more ender pearls: kill endermen (warped forest has many) or the barter tool (gold ingots to piglins, wear a gold piece)";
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
                        // An End portal has no floor to walk on: stand on a frame next to it and step in.
                        if (end && y == c.getY() + 1) {
                            for (Direction d : Direction.Plane.HORIZONTAL) {
                                if (lvl.getBlockState(new BlockPos(x, c.getY(), z).relative(d)).is(Blocks.END_PORTAL)) return true;
                            }
                        }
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
                // Step the last bit into the middle of the portal block (for an End portal the one next to the frame).
                BlockPos to = cell;
                if (end) {
                    double bd = Double.MAX_VALUE;
                    for (BlockPos q : BlockPos.betweenClosed(cell.offset(-4, 0, -4), cell.offset(4, 0, 4))) {
                        if (!lvl.getBlockState(q).is(Blocks.END_PORTAL)) continue;
                        double d2 = q.distToCenterSqr(p.getX(), q.getY() + 0.5, p.getZ());
                        if (d2 < bd) {
                            bd = d2;
                            to = q.immutable();
                        }
                    }
                }
                Body.lookAt(p, Vec3.atBottomCenterOf(to));
                Vec3 d = Vec3.atBottomCenterOf(to).subtract(p.position());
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

    /**
     * Blaze rods the way players get them: finds the fortress's blaze spawner (all fortress spawners are blaze ones),
     * waits near it so it spawns blazes, and kills them until it has enough rods.
     */
    static final class BlazeRods extends Action {
        /** Running the last stretch to its shelter: set every tick. */
        private boolean nearCamp;
        private final java.util.Set<BlockPos> badSpots = new java.util.HashSet<>();
        private final int want;
        private BlockPos spawner;
        private Action sub;
        private int idle;
        private boolean near;
        private Camp camp;
        private boolean campFailed;
        private int campFailedAt;

        BlazeRods(int want) {
            super("blaze_rods");
            this.want = want;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            int have = Inv.count(p, st -> st.is(Items.BLAZE_ROD));
            if (have >= want) {
                ok("have " + have + " blaze rods");
                return;
            }
            if (lvl.dimension() != net.minecraft.world.level.Level.NETHER) {
                fail("blazes live in Nether fortresses, go to the Nether first");
                return;
            }
            if (sub != null) {
                sub.ticks++;
                sub.tick(b, p);
                status = (sub.status.isEmpty() ? sub.kind : sub.status) + ", " + have + "/" + want + " rods";
                if (!sub.done()) return;
                sub.cleanup(b, p);
                sub = null;
                return;
            }
            nearCamp = camp != null && !camp.inside && camp.near(p);
            // Rods on the ground first, before they burn or despawn; from the shelter only once things are quiet.
            // Fireballs leave fire on the floor that burns dropped rods, so out of the shelter they are picked up right away.
            boolean holdPlace = camp != null && camp.inside && !camp.quiet(p) || p.getHealth() <= 8;
            var rods = holdPlace ? List.<net.minecraft.world.entity.item.ItemEntity>of()
                    : lvl.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, p.getBoundingBox().inflate(camp != null && camp.inside ? 12 : 20),
                    e -> e.isAlive() && e.getItem().is(Items.BLAZE_ROD) && !lvl.getFluidState(e.blockPosition()).is(FluidTags.LAVA));
            if (!rods.isEmpty()) {
                var it = rods.get(0);
                status = "picking up a blaze rod, " + have + "/" + want;
                if (b.nav.state() != Nav.St.WORKING || ticks % 40 == 0) b.nav.go(PathSearch.near(it.getX(), it.getY(), it.getZ(), 0.8), true);
                if (b.nav.tick(p) == Nav.St.FAILED) it.setPickUpDelay(32767);
                return;
            }
            if (spawner == null || !lvl.getBlockState(spawner).is(Blocks.SPAWNER)) spawner = findSpawner(lvl, p.blockPosition());
            // At a spawner it fights from a shelter; without one (or no room for it) out in the open.
            if (campFailed && ticks - campFailedAt > 600) campFailed = false;
            if (spawner != null && camp == null && !campFailed && spawner.distSqr(p.blockPosition()) < 128 * 128) {
                camp = Camp.at(p, spawner);
                if (camp == null) campFailed = true;
            }
            if (camp != null) {
                String err = camp.tick(b, p);
                if (err == null) {
                    status = camp.status + ", " + have + "/" + want + " rods";
                    if (camp.killsSeen()) idle = 0;
                    if (++idle > 20 * 180) fail("waited 3 minutes in my shelter at the spawner and no blaze came (" + have + " rods). Light levels or a block over the spawner can stop it");
                    return;
                }
                // Knocked about or blocked just short of it: another spot nearby usually works.
                badSpots.add(camp.at);
                Camp other = badSpots.size() <= 4 ? Camp.at(p, spawner, badSpots) : null;
                if (other != null) {
                    camp = other;
                    return;
                }
                session(b, "Shelter at the spawner did not work (" + err + "), fighting in the open.");
                campFailed = true;
                campFailedAt = ticks;
                camp = null;
            }
            var blaze = lvl.getEntitiesOfClass(net.minecraft.world.entity.monster.Blaze.class, p.getBoundingBox().inflate(24), e -> e.isAlive());
            if (!blaze.isEmpty()) {
                idle = 0;
                sub = new Actions.Attack(e -> e instanceof net.minecraft.world.entity.monster.Blaze, "blaze", blaze.size(), null);
                return;
            }
            if (spawner == null) {
                fail("no blaze spawner in view (within 128 blocks). Walk along the fortress bridges and halls (explore looking_for fortress, then explore around it) and try again");
                return;
            }
            // Close enough to keep the spawner going (16 blocks), with it in sight so the blazes come into reach.
            if (!(near && Math.sqrt(spawner.distSqr(p.blockPosition())) <= 14) && (Math.sqrt(spawner.distSqr(p.blockPosition())) > 7 || !seesBlock(p, spawner))) {
                status = "going to the blaze spawner at " + Actions.fmt(spawner) + ", " + have + "/" + want + " rods";
                if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.near(spawner.getX() + 0.5, spawner.getY(), spawner.getZ() + 0.5, 5), true);
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) {
                    // The spawner keeps spawning while a player is within 16 blocks: no way closer, wait here.
                    if (Math.sqrt(spawner.distSqr(p.blockPosition())) <= 14) near = true;
                    else fail("could not get to the blaze spawner at " + Actions.fmt(spawner) + " (" + b.nav.error + ")");
                    return;
                }
                if (st != Nav.St.ARRIVED) return;
                b.nav.stop(p);
            }
            status = "waiting for blazes at the spawner " + Actions.fmt(spawner) + ", " + have + "/" + want + " rods";
            Body.lookAt(p, Vec3.atCenterOf(spawner));
            if (++idle > 20 * 120) fail("waited 2 minutes at the spawner and no blaze came (" + have + " rods). Light levels or a block over the spawner can stop it");
        }

        @Override
        boolean watched() {
            return false;
        }

        @Override
        boolean resumesAfterPillar() {
            return true;
        }

        @Override
        boolean ownsCombat() {
            return camp != null && (camp.inside || nearCamp);
        }

        private static void session(Bot b, String msg) {
            b.session.event(msg, false);
        }

        static boolean seesBlock(ServerPlayer p, BlockPos pos) {
            var hit = p.serverLevel().clip(new net.minecraft.world.level.ClipContext(p.getEyePosition(), Vec3.atCenterOf(pos),
                    net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, p));
            return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS || hit.getBlockPos().equals(pos);
        }

        private static BlockPos findSpawner(ServerLevel lvl, BlockPos c) {
            BlockPos best = null;
            double bd = Double.MAX_VALUE;
            for (int cx = (c.getX() >> 4) - 8; cx <= (c.getX() >> 4) + 8; cx++) {
                for (int cz = (c.getZ() >> 4) - 8; cz <= (c.getZ() >> 4) + 8; cz++) {
                    if (!lvl.hasChunk(cx, cz)) continue;
                    for (var be : lvl.getChunk(cx, cz).getBlockEntities().values()) {
                        if (!(be instanceof net.minecraft.world.level.block.entity.SpawnerBlockEntity)) continue;
                        double d = be.getBlockPos().distSqr(c);
                        if (d < bd) {
                            bd = d;
                            best = be.getBlockPos().immutable();
                        }
                    }
                }
            }
            return best;
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            if (sub != null) sub.cleanup(b, p);
            b.nav.stop(p);
        }
    }

    static final Predicate<ItemStack> EYE = st -> st.is(Items.ENDER_EYE);

    /**
     * Finds the stronghold like a speedrunner: throws an eye of ender and reads which way it flies, walks sideways and
     * throws again, walks to where the two lines cross, throws once more there; when an eye dives down the stronghold is
     * under it, so it digs a staircase down until it sees the portal room, then puts eyes in the empty frames.
     */
    static final class Stronghold extends Action {
        private enum P { THROW, WATCH, PICKUP, SIDESTEP, TRAVEL, DIG, ROOM, FILL, DONE }
        private P phase = P.THROW;
        private net.minecraft.world.entity.projectile.EyeOfEnder eye;
        private Vec3 eyeStart, throwAt;
        private final List<Vec3[]> lines = new ArrayList<>();
        private Vec3 target;
        private int wait, throwsLeft = 10, digFails;
        private BlockPos frame;
        private Action sub;
        private final List<String> log = new ArrayList<>();

        Stronghold() {
            super("find_stronghold");
        }

        @Override
        boolean watched() {
            return phase != P.TRAVEL && phase != P.DIG;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            if (lvl.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
                fail("strongholds are in the Overworld");
                return;
            }
            if (sub != null) {
                sub.ticks++;
                sub.tick(b, p);
                status = phase.name().toLowerCase() + ", " + sub.status;
                if (!sub.done()) return;
                sub.cleanup(b, p);
                Action s = sub;
                sub = null;
                after(b, p, s);
                return;
            }
            switch (phase) {
                case THROW -> {
                    // A portal room in sight beats any eye.
                    BlockPos f = findFrame(lvl, p.blockPosition(), 160);
                    if (f != null) {
                        frame = f;
                        phase = P.ROOM;
                        return;
                    }
                    if (Inv.count(p, EYE) == 0) {
                        fail("no eyes of ender left to throw. " + String.join("; ", log));
                        return;
                    }
                    if (throwsLeft-- <= 0) {
                        fail("threw 10 eyes and still did not find it. " + String.join("; ", log));
                        return;
                    }
                    Inv.hold(p, EYE);
                    Body.lookAt(p, p.getEyePosition().add(0, 0.2, 1));
                    p.gameMode.useItem(p, lvl, p.getMainHandItem(), InteractionHand.MAIN_HAND);
                    eye = null;
                    throwAt = p.position();
                    wait = 0;
                    phase = P.WATCH;
                    status = "threw an eye of ender";
                }
                case WATCH -> {
                    if (eye == null) {
                        var l = lvl.getEntitiesOfClass(net.minecraft.world.entity.projectile.EyeOfEnder.class, p.getBoundingBox().inflate(4));
                        if (l.isEmpty()) {
                            if (++wait > 10) {
                                fail("the eye did not fly (no stronghold in this world?)");
                            }
                            return;
                        }
                        eye = l.get(0);
                        eyeStart = eye.position();
                        wait = 0;
                        return;
                    }
                    wait++;
                    Body.lookAt(p, eye.position());
                    if (wait < 12 && eye.isAlive()) return;
                    Vec3 d = eye.position().subtract(eyeStart);
                    double h = Math.hypot(d.x, d.z);
                    if (h < 0.3) {
                        phase = P.THROW;
                        return;
                    }
                    Vec3 dir = new Vec3(d.x / h, 0, d.z / h);
                    // Within about 12 blocks the eye stops climbing and sinks: the stronghold is right here.
                    boolean down = d.y < -0.05;
                    log.add(String.format(java.util.Locale.ROOT, "eye from %s flew %s%s", Actions.fmt(BlockPos.containing(throwAt)), compass(dir), down ? " and down" : ""));
                    phase = P.PICKUP;
                    wait = 0;
                    if (down) {
                        target = throwAt.add(dir.scale(6));
                        lines.clear();
                        next = P.DIG;
                        return;
                    }
                    lines.add(new Vec3[]{throwAt, dir});
                    if (lines.size() >= 2) {
                        Vec3 c = cross(lines.get(lines.size() - 2), lines.get(lines.size() - 1));
                        if (c != null) {
                            target = c;
                            log.add("lines cross near " + Actions.fmt(BlockPos.containing(c)));
                            next = P.TRAVEL;
                            return;
                        }
                    }
                    next = P.SIDESTEP;
                }
                case PICKUP -> {
                    // The eye drops as an item about 4 seconds after the throw, 4 times in 5.
                    if (++wait < 70) return;
                    var items = lvl.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, p.getBoundingBox().inflate(16),
                            e -> e.getItem().is(Items.ENDER_EYE));
                    if (!items.isEmpty() && wait < 260) {
                        var it = items.get(0);
                        if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.near(it.getX(), it.getY(), it.getZ(), 0.8), true);
                        Nav.St st = b.nav.tick(p);
                        if (st != Nav.St.ARRIVED && st != Nav.St.FAILED) return;
                        b.nav.stop(p);
                        if (st == Nav.St.ARRIVED && it.isAlive()) return;
                    }
                    phase = next;
                    wait = 0;
                    if (phase == P.SIDESTEP) {
                        Vec3[] last = lines.get(lines.size() - 1);
                        Vec3 side = new Vec3(-last[1].z, 0, last[1].x);
                        Vec3 to = p.position().add(side.scale(48)).add(last[1].scale(16));
                        sub = new Actions.GoTo(to, null, 4, true);
                    } else if (phase == P.TRAVEL) {
                        sub = leg(p);
                    } else if (phase == P.DIG) {
                        sub = dig(p);
                    }
                }
                default -> {}
                case ROOM -> {
                    status = "going to the end portal at " + Actions.fmt(frame);
                    sub = new Actions.GoTo(Vec3.atCenterOf(frame).add(0, 1, 0), null, 3.5);
                }
                case FILL -> {
                    BlockPos empty = null;
                    for (BlockPos q : BlockPos.betweenClosed(frame.offset(-6, -2, -6), frame.offset(6, 2, 6))) {
                        BlockState st = lvl.getBlockState(q);
                        if (st.is(Blocks.END_PORTAL_FRAME) && !st.getValue(net.minecraft.world.level.block.EndPortalFrameBlock.HAS_EYE)) {
                            if (empty == null || q.distSqr(p.blockPosition()) < empty.distSqr(p.blockPosition())) empty = q.immutable();
                        }
                    }
                    BlockPos portal = null;
                    for (BlockPos q : BlockPos.betweenClosed(frame.offset(-6, -2, -6), frame.offset(6, 2, 6))) {
                        if (lvl.getBlockState(q).is(Blocks.END_PORTAL)) {
                            portal = q.immutable();
                            break;
                        }
                    }
                    if (portal != null) {
                        ok("the End portal is open at " + Actions.fmt(portal) + ". Get ready (armor, food, bow with many arrows, blocks to climb, a bed is NOT for sleeping there), "
                                + "note it in set_notes, then use_portal with end true. " + String.join("; ", log));
                        return;
                    }
                    if (empty == null) {
                        fail("every frame has an eye but no portal opened");
                        return;
                    }
                    if (Inv.count(p, EYE) == 0) {
                        int n = 0;
                        for (BlockPos q : BlockPos.betweenClosed(frame.offset(-6, -2, -6), frame.offset(6, 2, 6)))
                            if (lvl.getBlockState(q).is(Blocks.END_PORTAL_FRAME) && !lvl.getBlockState(q).getValue(net.minecraft.world.level.block.EndPortalFrameBlock.HAS_EYE)) n++;
                        fail("found the portal room at " + Actions.fmt(frame) + " but " + n + " frames still need an eye and I have none. Craft more (ender pearl + blaze powder) and come back");
                        return;
                    }
                    final BlockPos e = empty;
                    sub = new Actions.UseBlock(e, EYE);
                }
            }
        }

        private P next = P.THROW;

        /** What to do after a step ends. */
        private void after(Bot b, ServerPlayer p, Action s) {
            switch (phase) {
                case SIDESTEP -> phase = P.THROW;
                case TRAVEL -> {
                    if (s.failed && ++digFails > 4) {
                        fail("could not walk to the stronghold area: " + s.result());
                        return;
                    }
                    if (Math.hypot(target.x - p.getX(), target.z - p.getZ()) > 24) sub = leg(p);
                    else {
                        lines.clear();
                        phase = P.THROW;
                    }
                }
                case DIG -> {
                    BlockPos f = findFrame(p.serverLevel(), p.blockPosition(), 160);
                    if (f != null) {
                        frame = f;
                        phase = P.ROOM;
                        return;
                    }
                    if (s.failed && ++digFails > 4) {
                        fail("could not dig down to the stronghold: " + s.result());
                        return;
                    }
                    if (p.getY() > 0 && !s.failed) sub = dig(p);
                    else {
                        lines.clear();
                        phase = P.THROW;
                    }
                }
                case ROOM -> phase = s.failed ? P.ROOM : P.FILL;
                case FILL -> {}
                default -> {}
            }
            if (phase == P.ROOM && s.failed && ++digFails > 6) fail("could not reach the portal room: " + s.result());
        }

        /** Next walk toward the target, at most 96 blocks at a time. */
        private Action leg(ServerPlayer p) {
            Vec3 d = target.subtract(p.position());
            double h = Math.hypot(d.x, d.z);
            Vec3 to = h <= 96 ? target : p.position().add(d.x / h * 96, 0, d.z / h * 96);
            return new Actions.GoTo(to, null, 6, true);
        }

        /** Down 16 blocks at a time near the target, in a staircase. */
        private Action dig(ServerPlayer p) {
            double y = Math.max(p.getY() - 16, -40);
            return new Actions.GoTo(new Vec3(target.x, y, target.z), null, 4);
        }

        static Vec3 cross(Vec3[] a, Vec3[] b) {
            double det = a[1].x * b[1].z - a[1].z * b[1].x;
            if (Math.abs(det) < 0.08) return null;
            double dx = b[0].x - a[0].x, dz = b[0].z - a[0].z;
            double t = (dx * b[1].z - dz * b[1].x) / det;
            if (t < 0) return null;
            return a[0].add(a[1].scale(t));
        }

        static String compass(Vec3 d) {
            String[] n = {"east", "southeast", "south", "southwest", "west", "northwest", "north", "northeast"};
            double a = Math.toDegrees(Math.atan2(d.z, d.x));
            return n[(int) Math.floorMod(Math.round(a / 45), 8)];
        }

        static BlockPos findFrame(ServerLevel lvl, BlockPos c, int r) {
            for (int cx = (c.getX() - r) >> 4; cx <= (c.getX() + r) >> 4; cx++) {
                for (int cz = (c.getZ() - r) >> 4; cz <= (c.getZ() + r) >> 4; cz++) {
                    if (!lvl.hasChunk(cx, cz)) continue;
                    var ch = lvl.getChunk(cx, cz);
                    var secs = ch.getSections();
                    for (int i = 0; i < secs.length; i++) {
                        var sec = secs[i];
                        if (sec.hasOnlyAir() || !sec.maybeHas(st -> st.is(Blocks.END_PORTAL_FRAME))) continue;
                        int by = lvl.getSectionYFromSectionIndex(i) << 4;
                        for (int x = 0; x < 16; x++)
                            for (int y = 0; y < 16; y++)
                                for (int z = 0; z < 16; z++)
                                    if (sec.getBlockState(x, y, z).is(Blocks.END_PORTAL_FRAME)) return new BlockPos((cx << 4) + x, by + y, (cz << 4) + z);
                    }
                }
            }
            return null;
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            if (sub != null) sub.cleanup(b, p);
            b.nav.stop(p);
        }
    }

    /**
     * The Ender Dragon fight, the way players do it: shoot every end crystal with the bow (for a caged one it pillars up
     * beside the tower, breaks the bars on its side, comes back down and shoots from out on the ground), then hit the
     * dragon's head while it sits on the portal and shoot it while it flies. Steps out of dragon breath.
     */
    static final class Dragon extends Action {
        private Action sub;
        private net.minecraft.world.entity.boss.enderdragon.EndCrystal crystal;
        private int aimTicks, shots, idle;
        private final Set<java.util.UUID> skipped = new HashSet<>();
        private final List<String> log = new ArrayList<>();
        private String step = "";

        Dragon() {
            super("fight_dragon");
        }

        @Override
        boolean watched() {
            return false;
        }

        @Override
        boolean interruptible() {
            return true;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            if (lvl.dimension() != net.minecraft.world.level.Level.END) {
                fail("the dragon is in the End: open the End portal in a stronghold (find_stronghold) and use_portal with end true");
                return;
            }
            var dragons = lvl.getDragons();
            var dragon = dragons.isEmpty() ? null : dragons.get(0);
            // A carved pumpkin on the head: endermen do not get angry when it looks at them (it looks around a lot here).
            var headSlot = net.minecraft.world.entity.EquipmentSlot.HEAD;
            int pk = Inv.find(p, st -> st.is(Items.CARVED_PUMPKIN));
            if (pk >= 0 && !p.getItemBySlot(headSlot).is(Items.CARVED_PUMPKIN)) {
                ItemStack old = p.getItemBySlot(headSlot).copy();
                p.setItemSlot(headSlot, p.getInventory().getItem(pk).split(1));
                if (!old.isEmpty() && !p.getInventory().add(old)) p.drop(old, false);
                log.add("put on a carved pumpkin so endermen stay calm");
            }
            if (Boolean.getBoolean("claudecompanion.debugHurt") && ticks % 200 == 0) {
                int n = lvl.getEntitiesOfClass(net.minecraft.world.entity.boss.enderdragon.EndCrystal.class, new net.minecraft.world.phys.AABB(-120, 0, -120, 120, 140, 120)).size();
                var dr = lvl.getDragons();
                System.out.printf(java.util.Locale.ROOT, "[cc-dragon] crystals=%d dragon=%s hp=%.0f at %s%n", n, dr.isEmpty() ? "none" : "yes",
                        dr.isEmpty() ? 0f : dr.get(0).getHealth(), p.blockPosition().toShortString());
            }
            // Keeps a drawn bow drawn (the bot lets go of combat items on ticks without a fight).
            b.combatTick = b.tickCount;
            mobsOnMe = !lvl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, p.getBoundingBox().inflate(8),
                    m -> m.isAlive() && m.getTarget() == p && !(m instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon)).isEmpty();
            var fightData = lvl.getDragonFight();
            boolean killed = fightData != null && fightData.hasPreviouslyKilledDragon();
            if (dragon == null && !killed) {
                // Not loaded yet (it lives over the middle of the island): walk in until it shows up.
                status = "looking for the dragon, walking to the middle of the island";
                if (++waitDragon > 20 * 90) {
                    fail("no dragon anywhere after 90 seconds, but the game says it was never killed");
                    return;
                }
                if (Math.hypot(p.getX(), p.getZ()) > 40 && sub == null) sub = new Actions.GoTo(new Vec3(20, 64, 0), null, 8, true);
                if (sub != null) {
                    sub.ticks++;
                    sub.tick(b, p);
                    if (sub.done()) {
                        sub.cleanup(b, p);
                        sub = null;
                    }
                }
                return;
            }
            if (dragon == null || !dragon.isAlive()) {
                ok("the Ender Dragon is dead! The exit portal in the middle of the island (0 ~ 0) takes you home. " + String.join("; ", log));
                return;
            }
            if (breath(b, p)) return;
            if (sub != null) {
                sub.ticks++;
                sub.tick(b, p);
                status = step + ", " + sub.status;
                if (!sub.done()) return;
                sub.cleanup(b, p);
                if (sub.failed) log.add(step + " failed: " + sub.result());
                sub = null;
                return;
            }
            // On the obsidian platform out in the void at first: cross to the island.
            if (Math.hypot(p.getX(), p.getZ()) > 70) {
                step = "going to the island";
                sub = new Actions.GoTo(new Vec3(0, 64, 0), null, 40, true);
                return;
            }
            List<net.minecraft.world.entity.boss.enderdragon.EndCrystal> crystals = lvl.getEntitiesOfClass(
                    net.minecraft.world.entity.boss.enderdragon.EndCrystal.class, new net.minecraft.world.phys.AABB(-120, 0, -120, 120, 256, 120),
                    e -> e.isAlive() && e.showsBottom() && !skipped.contains(e.getUUID()));
            if (!crystals.isEmpty() && Fight.bowSlot(p) < 0) {
                fail(crystals.size() + " end crystals still heal the dragon and I have no bow with arrows. Bring a bow and 64 arrows");
                return;
            }
            if (crystals.isEmpty() && !skipped.isEmpty() && retries < 3) {
                // Everything else is down: try the skipped ones again, from somewhere else this time.
                retries++;
                skipped.clear();
                return;
            }
            if (crystal == null || !crystal.isAlive()) {
                crystal = null;
                crystals.sort(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(p)));
                for (var c : crystals) {
                    crystal = c;
                    break;
                }
                aimTicks = 0;
                shots = 0;
            }
            if (crystal != null) {
                shootCrystal(b, p);
                return;
            }
            fightDragon(b, p, dragon);
        }

        private net.minecraft.world.entity.projectile.AbstractArrow tracked;
        private Vec3 trackedAim;
        private double best;

        private int waitDragon, retries;
        /** Something besides the dragon is after it (an angry enderman): the defend reflex handles that one. */
        private boolean mobsOnMe;

        @Override
        boolean ownsCombat() {
            return !mobsOnMe;
        }

        private void shootCrystal(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            if (tracked != null) {
                double d = tracked.position().distanceTo(trackedAim);
                if (d < best) best = d;
                if (!tracked.isAlive() || tracked.getDeltaMovement().lengthSqr() < 0.01 || tracked.tickCount > 80) {
                    System.out.printf(java.util.Locale.ROOT, "[cc-arrow] from %.1f %.1f %.1f aim %.1f %.1f %.1f closest %.2f end %.1f %.1f %.1f alive=%b%n",
                            p.getX(), p.getEyeY(), p.getZ(), trackedAim.x, trackedAim.y, trackedAim.z, best,
                            tracked.getX(), tracked.getY(), tracked.getZ(), tracked.isAlive());
                    tracked = null;
                }
            }
            Vec3 c = crystal.position().add(0, 1.0, 0);
            boolean caged = false;
            for (BlockPos q : BlockPos.betweenClosed(crystal.blockPosition().offset(-2, -1, -2), crystal.blockPosition().offset(2, 3, 2)))
                if (lvl.getBlockState(q).is(Blocks.IRON_BARS)) caged = true;
            float[] arc = arcAim(p, p.getEyePosition(), c);
            boolean clear = arc != null;
            double h = Math.hypot(c.x - p.getX(), c.z - p.getZ());
            if (!clear || h > 90 || h < 6) {
                if (caged && !clear) {
                    // Open the cage on the side facing the middle of the island, then shoot from out there.
                    step = "opening the cage of the crystal at " + Actions.fmt(crystal.blockPosition());
                    sub = cage(p, crystal.blockPosition());
                    if (sub == null) {
                        skipped.add(crystal.getUUID());
                        log.add("could not open the cage at " + Actions.fmt(crystal.blockPosition()));
                        crystal = null;
                    }
                    return;
                }
                step = "finding a clear shot at the crystal at " + Actions.fmt(crystal.blockPosition());
                Vec3 spot = shotSpot(p, c);
                if (spot == null || ++shots > 6) {
                    skipped.add(crystal.getUUID());
                    log.add("no clear shot at the crystal at " + Actions.fmt(crystal.blockPosition()));
                    crystal = null;
                    return;
                }
                sub = new Actions.GoTo(spot, null, 2.5, true);
                return;
            }
            b.nav.stop(p);
            status = "shooting the end crystal at " + Actions.fmt(crystal.blockPosition());
            if (!(p.getMainHandItem().getItem() instanceof net.minecraft.world.item.BowItem)) {
                if (p.isUsingItem()) p.stopUsingItem();
                Inv.select(p, Fight.bowSlot(p));
            }
            // The shield or food in use would be what gets "released": only the drawn bow counts.
            if (p.isUsingItem() && !(p.getUseItem().getItem() instanceof net.minecraft.world.item.BowItem)) p.stopUsingItem();
            float[] aim = arc;
            if (Boolean.getBoolean("claudecompanion.debugHurt") && ticks % 40 == 0)
                System.out.printf(java.util.Locale.ROOT, "[cc-bow] aim=%s using=%b item=%s ticks=%d main=%s%n", aim == null ? "null" : aim[0] + "/" + aim[1],
                        p.isUsingItem(), p.getUseItem(), p.getTicksUsingItem(), p.getMainHandItem());
            if (aim == null) {
                Body.lookAt(p, c);
                return;
            }
            Body.setRot(p, aim[0], aim[1]);
            if (!p.isUsingItem()) {
                p.gameMode.useItem(p, lvl, p.getMainHandItem(), InteractionHand.MAIN_HAND);
                b.combatUsing = true;
            } else if (p.getTicksUsingItem() >= 22) {
                p.releaseUsingItem();
                if (Boolean.getBoolean("claudecompanion.debugHurt")) {
                    var arrows = lvl.getEntitiesOfClass(net.minecraft.world.entity.projectile.AbstractArrow.class, p.getBoundingBox().inflate(3), a -> a.getOwner() == p);
                    if (!arrows.isEmpty()) {
                        tracked = arrows.get(0);
                        trackedAim = c;
                        best = 999;
                    }
                }
                if (++aimTicks > 12) {
                    skipped.add(crystal.getUUID());
                    log.add("12 arrows missed the crystal at " + Actions.fmt(crystal.blockPosition()));
                    crystal = null;
                }
            }
        }

        /**
         * Yaw and pitch for a full power arrow from eye that really flies to t: the arrow is simulated tick by tick
         * (speed 3, drag 0.99, gravity 0.05) and the flat arc is tried first, then the high lob. A lob comes down onto
         * a crystal on a tall tower from above, where the straight line from the ground hits the tower's edge. Null
         * when no arc gets there without hitting a block.
         */
        static float[] arcAim(ServerPlayer p, Vec3 eye, Vec3 t) {
            Vec3 from = eye.subtract(0, 0.1, 0);
            double hd = Math.hypot(t.x - from.x, t.z - from.z);
            if (hd < 1) return null;
            double dy = t.y - from.y;
            // Vertical miss at the target's distance for each elevation; roots are the hits.
            double prevE = -30, prevM = arcMiss(hd, dy, prevE);
            List<Double> roots = new ArrayList<>();
            for (double e = -29.5; e <= 85; e += 0.5) {
                double m = arcMiss(hd, dy, e);
                if (!Double.isNaN(m) && !Double.isNaN(prevM) && Math.signum(m) != Math.signum(prevM)) {
                    double lo = prevE, hi = e;
                    for (int i = 0; i < 20; i++) {
                        double mid = (lo + hi) / 2, mm = arcMiss(hd, dy, mid);
                        if (Double.isNaN(mm) || Math.signum(mm) == Math.signum(prevM)) lo = mid;
                        else hi = mid;
                    }
                    roots.add((lo + hi) / 2);
                }
                prevE = e;
                prevM = m;
            }
            float yaw = (float) (Math.toDegrees(Math.atan2(t.z - from.z, t.x - from.x)) - 90.0);
            for (double e : roots) {
                if (arcClear(p, from, t, hd, e)) return new float[]{yaw, (float) -e};
            }
            return null;
        }

        /** Height of the arrow minus dy when it has gone hd blocks out, NaN when it never gets that far. */
        private static double arcMiss(double hd, double dy, double elevDeg) {
            double r = Math.toRadians(elevDeg);
            double vx = Math.cos(r) * Fight.ARROW_SPEED, vy = Math.sin(r) * Fight.ARROW_SPEED, x = 0, y = 0;
            for (int i = 0; i < 200; i++) {
                double nx = x + vx, ny = y + vy;
                if (nx >= hd) return y + (ny - y) * (hd - x) / (nx - x) - dy;
                x = nx;
                y = ny;
                vx *= 0.99;
                vy = vy * 0.99 - 0.05;
                if (y < dy - 60) return Double.NaN;
            }
            return Double.NaN;
        }

        /** The simulated arc reaches t without a block in the way. */
        private static boolean arcClear(ServerPlayer p, Vec3 from, Vec3 t, double hd, double elevDeg) {
            ServerLevel lvl = p.serverLevel();
            double r = Math.toRadians(elevDeg);
            double ux = (t.x - from.x) / hd, uz = (t.z - from.z) / hd;
            double vh = Math.cos(r) * Fight.ARROW_SPEED, vy = Math.sin(r) * Fight.ARROW_SPEED, h = 0;
            Vec3 pos = from;
            for (int i = 0; i < 200; i++) {
                double step = Math.min(vh, hd - h);
                Vec3 next = pos.add(ux * step, vy * (step / vh), uz * step);
                var hit = lvl.clip(new net.minecraft.world.level.ClipContext(pos, next,
                        net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, p));
                // Near the end the crystal itself (2 blocks wide) takes the arrow first.
                if (hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS && hit.getLocation().distanceTo(t) > 1.2) return false;
                h += step;
                pos = next;
                if (h >= hd - 1e-6) return pos.distanceTo(t) < 1.0;
                vh *= 0.99;
                vy = vy * 0.99 - 0.05;
            }
            return false;
        }

        /** Nothing solid between the eye and the point. */
        private static boolean clearShot(ServerPlayer p, Vec3 t) {
            return clearFrom(p, p.getEyePosition(), t);
        }

        private static boolean clearFrom(ServerPlayer p, Vec3 eye, Vec3 t) {
            var hit = p.serverLevel().clip(new net.minecraft.world.level.ClipContext(eye, t,
                    net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, p));
            return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS;
        }

        /** Ground 20 to 40 blocks from the crystal's tower with a clear line to it, nearest to the bot. */
        private static Vec3 shotSpot(ServerPlayer p, Vec3 c) {
            ServerLevel lvl = p.serverLevel();
            Vec3 best = null;
            double bd = Double.MAX_VALUE;
            for (int r = 20; r <= 80; r += 10) {
                for (int i = 0; i < 24; i++) {
                    double a = i * Math.PI / 12;
                    int x = (int) Math.floor(c.x + Math.cos(a) * r), z = (int) Math.floor(c.z + Math.sin(a) * r);
                    if (!lvl.hasChunk(x >> 4, z >> 4)) continue;
                    int y = lvl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    if (y <= lvl.getMinBuildHeight() + 1) continue;
                    if (!lvl.getBlockState(new BlockPos(x, y - 1, z)).is(Blocks.END_STONE)) continue;
                    Vec3 eye = new Vec3(x + 0.5, y + 1.62, z + 0.5);
                    if (arcAim(p, eye, c) == null) continue;
                    double d = eye.distanceToSqr(p.position());
                    if (d < bd) {
                        bd = d;
                        best = new Vec3(x + 0.5, y, z + 0.5);
                    }
                }
            }
            return best;
        }

        /**
         * Iron bars on the line from eye to t, or null when something else (obsidian, the tower) blocks it. Arrows do not
         * pass bars, but one or two broken bars are a big enough window.
         */
        private static List<BlockPos> barsOnLine(ServerPlayer p, Vec3 eye, Vec3 t) {
            ServerLevel lvl = p.serverLevel();
            List<BlockPos> bars = new ArrayList<>();
            Vec3 from = eye, dir = t.subtract(eye).normalize();
            for (int i = 0; i < 8; i++) {
                var hit = lvl.clip(new net.minecraft.world.level.ClipContext(from, t,
                        net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, p));
                if (hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS) return bars;
                BlockPos q = hit.getBlockPos();
                if (!lvl.getBlockState(q).is(Blocks.IRON_BARS)) return null;
                if (!bars.contains(q)) bars.add(q.immutable());
                // Go on from just past this bar block.
                from = hit.getLocation().add(dir.scale(0.05));
                while (BlockPos.containing(from).equals(q)) from = from.add(dir.scale(0.1));
            }
            return null;
        }

        /**
         * A caged crystal: pick a ground spot 20 to 40 blocks off whose line to the crystal is blocked only by bars, then
         * pillar up and break just those bars (one or two), not the whole cage, and shoot from that spot.
         */
        private Action cage(ServerPlayer p, BlockPos cr) {
            ServerLevel lvl = p.serverLevel();
            Vec3 c = crystal.position().add(0, 1.0, 0);
            List<BlockPos> best = null;
            double bd = Double.MAX_VALUE;
            for (int r = 20; r <= 40; r += 10) {
                for (int i = 0; i < 24; i++) {
                    double a = i * Math.PI / 12;
                    int x = (int) Math.floor(c.x + Math.cos(a) * r), z = (int) Math.floor(c.z + Math.sin(a) * r);
                    if (!lvl.hasChunk(x >> 4, z >> 4)) continue;
                    int y = lvl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    if (y <= lvl.getMinBuildHeight() + 1 || !lvl.getBlockState(new BlockPos(x, y - 1, z)).is(Blocks.END_STONE)) continue;
                    List<BlockPos> bars = barsOnLine(p, new Vec3(x + 0.5, y + 1.62, z + 0.5), c);
                    if (bars == null || bars.isEmpty()) continue;
                    // Fewest bars, then closest to where it stands.
                    double score = bars.size() * 1000 + Math.hypot(x - p.getX(), z - p.getZ());
                    if (score < bd) {
                        bd = score;
                        best = bars;
                    }
                }
            }
            if (best == null) return null;
            best.sort(java.util.Comparator.comparingInt(BlockPos::getY));
            Plans.Seq s = new Plans.Seq("open_cage", "opened a window in the cage at " + Actions.fmt(cr));
            for (BlockPos q : best) s.step("bars", new Actions.BreakAt(q), true);
            return s;
        }

        private void fightDragon(Bot b, ServerPlayer p, net.minecraft.world.entity.boss.enderdragon.EnderDragon dragon) {
            ServerLevel lvl = p.serverLevel();
            boolean sitting = dragon.getPhaseManager().getCurrentPhase().isSitting();
            BlockPos portal = lvl.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, BlockPos.ZERO);
            if (sitting) {
                var head = dragon.head;
                double d = p.getEyePosition().distanceTo(head.position());
                status = "hitting the dragon's head while it sits on the portal, dragon health " + (int) dragon.getHealth();
                if (d > 3.5) {
                    if (b.nav.state() != Nav.St.WORKING || idle++ % 20 == 0) b.nav.go(PathSearch.near(head.getX(), head.getY() - 1, head.getZ(), 2.2), true);
                    b.nav.tick(p);
                    return;
                }
                b.nav.stop(p);
                Fight.holdWeapon(p);
                Body.lookAt(p, head.position());
                if (p.getAttackStrengthScale(0.5f) >= 0.95f) {
                    p.attack(head);
                    p.swing(InteractionHand.MAIN_HAND);
                }
                return;
            }
            // Flying: shoot it when in range, stay near the portal so it is close when it lands.
            double toPortal = Math.hypot(p.getX() - portal.getX(), p.getZ() - portal.getZ());
            if (toPortal > 14) {
                if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.nearXZ(portal.getX() + 8, portal.getZ(), 4), true);
                b.nav.tick(p);
                status = "going back near the portal, dragon health " + (int) dragon.getHealth();
                return;
            }
            b.nav.stop(p);
            status = "shooting the flying dragon, health " + (int) dragon.getHealth();
            if (Fight.bowSlot(p) < 0 || dragon.distanceTo(p) > 48) {
                Body.lookAt(p, dragon.position());
                return;
            }
            if (!(p.getMainHandItem().getItem() instanceof net.minecraft.world.item.BowItem)) {
                if (p.isUsingItem()) p.stopUsingItem();
                Inv.select(p, Fight.bowSlot(p));
            }
            float[] aim = Fight.aim(p, dragon);
            if (aim != null) Body.setRot(p, aim[0], aim[1]);
            if (!p.isUsingItem()) {
                p.gameMode.useItem(p, lvl, p.getMainHandItem(), InteractionHand.MAIN_HAND);
                b.combatUsing = true;
            } else if (p.getTicksUsingItem() >= 20 && aim != null && clearShot(p, dragon.position())) {
                p.releaseUsingItem();
            }
        }

        /** In a cloud of dragon breath: walk out of it. */
        private boolean breath(Bot b, ServerPlayer p) {
            for (var cloud : p.serverLevel().getEntitiesOfClass(net.minecraft.world.entity.AreaEffectCloud.class, p.getBoundingBox().inflate(6))) {
                double r = cloud.getRadius() + 1.0;
                double dx = p.getX() - cloud.getX(), dz = p.getZ() - cloud.getZ();
                if (dx * dx + dz * dz > r * r || Math.abs(p.getY() - cloud.getY()) > 3) continue;
                if (p.isUsingItem()) p.stopUsingItem();
                double l = Math.max(0.01, Math.hypot(dx, dz));
                if (!Fight.safeAhead(p, dx / l, dz / l, 2)) continue;
                b.nav.stop(p);
                Body.face(p, p.getX() + dx, p.getZ() + dz);
                p.zza = 1;
                p.setSprinting(true);
                status = "getting out of the dragon's breath";
                return true;
            }
            return false;
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            if (sub != null) sub.cleanup(b, p);
            if (p.isUsingItem()) p.stopUsingItem();
            b.nav.stop(p);
        }
    }

    /**
     * Piglin bartering: with a gold armor piece on, walks up to an adult piglin and tosses it one gold ingot, waits while
     * it looks the ingot over (6 seconds) and picks up what it throws back. Ender pearls come about 1 in 46 (2 to 4 each).
     */
    static final class Barter extends Action {
        private final int ingots;
        private int given, wait, goldStart;
        private net.minecraft.world.entity.monster.piglin.Piglin piglin;
        private final java.util.Map<String, Integer> got = new java.util.LinkedHashMap<>();
        private int before = -1;

        Barter(int ingots) {
            super("barter");
            this.ingots = ingots;
        }

        @Override
        boolean watched() {
            return false;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            if (before < 0) {
                before = Inv.count(p, st -> st.is(Items.ENDER_PEARL));
                goldStart = Inv.count(p, st -> st.is(Items.GOLD_INGOT));
            }
            // Ingots it walks over come back into the inventory: count what really left it.
            given = Math.max(0, goldStart - Inv.count(p, st -> st.is(Items.GOLD_INGOT)));
            boolean gold = false;
            for (ItemStack a : p.getArmorSlots()) if (a.getItem() instanceof net.minecraft.world.item.ArmorItem ai && ai.getMaterial() == net.minecraft.world.item.ArmorMaterials.GOLD) gold = true;
            if (!gold) {
                fail("wear a gold armor piece first (gold boots: 4 ingots), or the piglins attack you");
                return;
            }
            // Every calm piglin with a free off hand can admire an ingot at once (6 s each): keep as many ingots
            // on the ground as there are free piglins, and pick up what they throw back in between.
            int pearls = Inv.count(p, st -> st.is(Items.ENDER_PEARL)) - before;
            var calm = lvl.getEntitiesOfClass(net.minecraft.world.entity.monster.piglin.Piglin.class, p.getBoundingBox().inflate(16),
                    e -> e.isAlive() && e.isAdult() && e.getTarget() == null);
            int busy = 0;
            net.minecraft.world.entity.monster.piglin.Piglin free = null;
            for (var pg : calm) {
                if (!pg.getOffhandItem().isEmpty()) busy++;
                else if (free == null || pg.distanceTo(p) < free.distanceTo(p)) free = pg;
            }
            int lying = lvl.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, p.getBoundingBox().inflate(10),
                    e -> e.isAlive() && e.getItem().is(Items.GOLD_INGOT)).size();
            var drops = lvl.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, p.getBoundingBox().inflate(10),
                    e -> e.isAlive() && !e.getItem().is(Items.GOLD_INGOT) && e.tickCount > 10 && e.tickCount < 4000);
            boolean outOfGold = given >= ingots || Inv.count(p, st -> st.is(Items.GOLD_INGOT)) == 0;
            status = "bartering with " + calm.size() + " piglins, " + given + "/" + ingots + " ingots, " + pearls + " pearls";
            wait = outOfGold && busy == 0 && lying == 0 && drops.isEmpty() ? wait + 1 : 0;
            if (wait > 60) {
                ok("bartered " + given + " gold ingots, got " + pearls + " ender pearls" + (given < ingots ? " (out of gold)" : ""));
                return;
            }
            if (calm.isEmpty() && !outOfGold) {
                if (ticks > 200) fail("no calm adult piglin within 16 blocks (they live in crimson forests and nether wastes, not in warped forests). Got " + pearls + " pearls");
                return;
            }
            boolean toss = !outOfGold && free != null && lying < calm.size() - busy && ticks % 10 == 0;
            if (toss && free.distanceTo(p) <= 3) {
                b.nav.stop(p);
                Body.lookAt(p, free);
                for (ItemStack st : Inv.take(p, x -> x.is(Items.GOLD_INGOT), 1)) p.drop(st, false, true);
                piglin = free;
                return;
            }
            if (!drops.isEmpty() && !toss) {
                var it = drops.get(0);
                if (b.nav.state() != Nav.St.WORKING || ticks % 20 == 0) b.nav.go(PathSearch.near(it.getX(), it.getY(), it.getZ(), 0.8), true);
                b.nav.tick(p);
                return;
            }
            if (toss) {
                if (b.nav.state() != Nav.St.WORKING || ticks % 20 == 0) b.nav.go(PathSearch.near(free.getX(), free.getY(), free.getZ(), 2.5), true);
                if (b.nav.tick(p) == Nav.St.FAILED && ticks > 600 && given == 0) fail("could not reach a piglin");
                return;
            }
            b.nav.stop(p);
            if (piglin != null && piglin.isAlive()) Body.lookAt(p, piglin);
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            b.nav.stop(p);
        }
    }

    /**
     * The blaze farmer's shelter: walls around the feet and head, a roof, and one window at head height facing the
     * spawner. Blazes can only shoot it through the window, from the front, where the shield stops them; it hits the
     * ones that come close and shoots the others. Closes the window to heal.
     */
    static final class Camp {
        final BlockPos at;
        final Direction face;
        String status = "";
        boolean inside;
        private final Fight.Chase chase = new Fight.Chase();
        private boolean closed;
        private Body.Digger digger;
        private int navTicks, kills, killsBefore;
        private java.util.UUID last;
        /** Wall cells that would not take a block (nothing to click on), tried a few times then left open. */
        private final java.util.Map<BlockPos, Integer> tries = new java.util.HashMap<>();

        private Camp(BlockPos at, Direction face) {
            this.at = at;
            this.face = face;
        }

        /** A shelter spot 3 to 6 blocks from the spawner with a clear line to it, or null. */
        static Camp at(ServerPlayer p, BlockPos spawner) {
            return at(p, spawner, java.util.Set.of());
        }

        static Camp at(ServerPlayer p, BlockPos spawner, java.util.Set<BlockPos> avoid) {
            if (Inv.count(p, Inv.JUNK) < 12) return null;
            ServerLevel lvl = p.serverLevel();
            World w = new World(lvl);
            BlockPos best = null;
            double bd = Double.MAX_VALUE;
            for (BlockPos c : BlockPos.betweenClosed(spawner.offset(-6, -3, -6), spawner.offset(6, 2, 6))) {
                double d = Math.sqrt(c.distSqr(spawner));
                if (avoid.contains(c) || d < 3 || d > 6.5 || !w.standable(c.getX(), c.getY(), c.getZ()) || !w.passable(c.getX(), c.getY() + 2, c.getZ())) continue;
                if (!lvl.getBlockState(c.below()).isFaceSturdy(lvl, c.below(), Direction.UP)) continue;
                Vec3 eye = new Vec3(c.getX() + 0.5, c.getY() + 1.62, c.getZ() + 0.5);
                var hit = lvl.clip(new net.minecraft.world.level.ClipContext(eye, Vec3.atCenterOf(spawner),
                        net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, p));
                if (hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS && !hit.getBlockPos().equals(spawner)) continue;
                boolean lava = false;
                for (BlockPos q : BlockPos.betweenClosed(c.offset(-1, -1, -1), c.offset(1, 2, 1))) {
                    if (lvl.getFluidState(q).is(FluidTags.LAVA)) lava = true;
                }
                if (lava) continue;
                // Close to where it stands now, and about 4 from the spawner.
                double score = Math.abs(d - 4.5) * 2 + Math.sqrt(c.distSqr(p.blockPosition()));
                if (score < bd) {
                    bd = score;
                    best = c.immutable();
                }
            }
            if (best == null) return null;
            double dx = spawner.getX() - best.getX(), dz = spawner.getZ() - best.getZ();
            return new Camp(best, Direction.getNearest(dx, 0, dz));
        }

        boolean killsSeen() {
            boolean k = kills > killsBefore;
            killsBefore = kills;
            return k;
        }

        /** Within the last stretch to the shelter spot, where it runs instead of stopping to fight. */
        boolean near(ServerPlayer p) {
            return p.distanceToSqr(at.getX() + 0.5, at.getY(), at.getZ() + 0.5) < 20 * 20 && p.getHealth() > 8;
        }

        /** No blaze close, none glowing, healthy: it may step out for rods. */
        boolean quiet(ServerPlayer p) {
            if (p.getHealth() < 14 || Fight.chargingBlaze(p) != null) return false;
            return p.serverLevel().getEntitiesOfClass(net.minecraft.world.entity.monster.Blaze.class, p.getBoundingBox().inflate(10), e -> e.isAlive()).isEmpty();
        }

        private List<BlockPos> walls() {
            List<BlockPos> l = new ArrayList<>();
            for (Direction d : Direction.Plane.HORIZONTAL) {
                l.add(at.relative(d));
                if (d != face || closed) l.add(at.relative(d).above());
            }
            l.add(at.above(2));
            return l;
        }

        /** Null while fine, else why it does not work here. */
        String tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            double ox = at.getX() + 0.5 - p.getX(), oz = at.getZ() + 0.5 - p.getZ();
            inside = ox * ox + oz * oz < (inside ? 2.0 : 1.0) && Math.abs(p.getY() - at.getY()) < 0.6;
            if (!inside) {
                status = "going into my shelter spot " + Actions.fmt(at);
                if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.near(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0.4), true);
                Nav.St st = b.nav.tick(p);
                if (near(p)) {
                    // The last stretch is a run, like a player does it: stopping for every fight there never ends.
                    // Only a melee mob right on it gets a hit to push it away.
                    b.combatTick = b.tickCount;
                    if (p.getFoodData().getFoodLevel() > 6) p.setSprinting(true);
                    var close = lvl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, p.getBoundingBox().inflate(3),
                            m -> m.isAlive() && m.getTarget() == p && !(m instanceof Blaze) && Fight.reach(p, m) <= Fight.REACH);
                    if (!close.isEmpty() && p.getAttackStrengthScale(0.5f) >= 0.95f) {
                        if (p.isUsingItem()) p.stopUsingItem();
                        Fight.holdWeapon(p);
                        Body.lookAt(p, close.get(0));
                        Fight.noSweep(p, close.get(0));
                        p.attack(close.get(0));
                        p.swing(InteractionHand.MAIN_HAND, true);
                    }
                }
                if (st == Nav.St.FAILED || ++navTicks > 20 * 150) return "could not get to the shelter spot";
                return null;
            }
            navTicks = 0;
            if (b.nav.state() == Nav.St.WORKING) b.nav.stop(p);
            p.setSprinting(false);
            if (ox * ox + oz * oz > 0.02) {
                double yaw = Math.toRadians(p.getYRot()), sin = Math.sin(yaw), cos = Math.cos(yaw);
                p.xxa = (float) Math.max(-1, Math.min(1, (ox * cos + oz * sin) * 5));
                p.zza = (float) Math.max(-1, Math.min(1, (oz * cos - ox * sin) * 5));
            } else {
                p.xxa = 0;
                p.zza = 0;
            }
            b.combatTick = b.tickCount;
            // Heal behind a closed window, open it again once healthy.
            if (!closed && p.getHealth() <= 8 && Bot.canHeal(p)) closed = true;
            if (closed && (p.getHealth() >= 16 || !Bot.canHeal(p))) {
                BlockPos win = at.relative(face).above();
                if (lvl.getBlockState(win).isAir()) {
                    closed = false;
                } else {
                    if (digger == null) digger = new Body.Digger(win);
                    status = "opening my shelter window, health " + Math.round(p.getHealth());
                    if (digger.tick(p, new StringBuilder()) != 0) {
                        digger = null;
                        closed = false;
                    }
                    return null;
                }
            }
            for (BlockPos c : walls()) {
                if (!lvl.getBlockState(c).canBeReplaced() || lvl.getFluidState(c).is(FluidTags.LAVA)) continue;
                if (tries.getOrDefault(c, 0) >= 8) continue;
                tries.merge(c, 1, Integer::sum);
                if (Inv.count(p, Inv.JUNK) == 0) return "out of blocks for the shelter";
                if (p.isUsingItem()) p.stopUsingItem();
                Inv.hold(p, Inv.JUNK);
                Body.lookAt(p, Vec3.atCenterOf(c));
                String err = Body.place(p, c);
                status = "building my shelter at the spawner" + (err == null ? "" : " (" + Actions.fmt(c) + ": " + err + ")");
                if (err != null) {
                    // A mob standing there: hit it out of the way.
                    var in = lvl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, new net.minecraft.world.phys.AABB(c), m -> m.isAlive());
                    if (!in.isEmpty() && p.getAttackStrengthScale(0.5f) >= 0.9f) {
                        Fight.holdWeapon(p);
                        Body.lookAt(p, in.get(0));
                        p.attack(in.get(0));
                        p.swing(InteractionHand.MAIN_HAND, true);
                    }
                }
                return null;
            }
            if (closed) {
                status = "healing in my closed shelter, health " + Math.round(p.getHealth());
                if (p.isUsingItem() && !Fight.blocking(p)) p.stopUsingItem();
                return null;
            }
            // Fight through the window.
            LivingEntity t = null;
            for (net.minecraft.world.entity.Mob m : lvl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, p.getBoundingBox().inflate(24),
                    m -> m.isAlive() && m instanceof net.minecraft.world.entity.monster.Enemy && !(m instanceof net.minecraft.world.entity.monster.ZombifiedPiglin)
                            && p.hasLineOfSight(m))) {
                if (t == null || m.distanceTo(p) < t.distanceTo(p)) t = m;
            }
            if (last != null && (t == null || !t.getUUID().equals(last))) {
                Entity old = Actions.entity(p, last);
                if (old == null || !old.isAlive()) kills++;
            }
            last = t == null ? null : t.getUUID();
            float strength = p.getAttackStrengthScale(0.5f);
            if (t != null && Fight.reach(p, t) <= Fight.REACH) {
                status = "hitting a " + t.getName().getString() + " at my shelter window";
                Body.lookAt(p, t);
                if (strength >= 0.95f) {
                    if (p.isUsingItem()) p.stopUsingItem();
                    Fight.holdWeapon(p);
                    Fight.noSweep(p, t);
                    p.attack(t);
                    p.swing(InteractionHand.MAIN_HAND, true);
                } else {
                    Fight.holdWeapon(p);
                    Fight.guard(b, p, true);
                }
                return null;
            }
            Blaze glow = Fight.chargingBlaze(p);
            if (glow != null && Fight.hasShield(p)) {
                status = "shield up at my shelter window, a blaze is about to fire";
                if (p.isUsingItem() && !Fight.blocking(p)) p.stopUsingItem();
                Body.lookAt(p, glow.getEyePosition());
                Fight.guard(b, p, true);
                return null;
            }
            if (t != null && Fight.bowSlot(p) >= 0) {
                status = "shooting a " + t.getName().getString() + " from my shelter window";
                if (Fight.blocking(p)) p.stopUsingItem();
                if (!(p.getMainHandItem().getItem() instanceof net.minecraft.world.item.BowItem)) {
                    if (p.isUsingItem()) p.stopUsingItem();
                    Inv.select(p, Fight.bowSlot(p));
                }
                float[] aim = Fight.aim(p, t);
                if (aim != null) Body.setRot(p, aim[0], aim[1]);
                if (!p.isUsingItem()) {
                    p.gameMode.useItem(p, lvl, p.getMainHandItem(), InteractionHand.MAIN_HAND);
                    b.combatUsing = true;
                } else if (aim != null && p.getTicksUsingItem() >= 20 && !Fight.neutralInLine(p, t.position().add(0, t.getBbHeight() / 2, 0))) {
                    p.releaseUsingItem();
                    chase.shots++;
                }
                return null;
            }
            status = "waiting for blazes in my shelter at the spawner";
            if (p.isUsingItem() && !Fight.blocking(p)) p.stopUsingItem();
            Body.lookAt(p, Vec3.atCenterOf(at.relative(face, 3).above()));
            return null;
        }
    }

    /**
     * Too hurt to fight where fleeing does not work (blazes fly after it, the fortress is narrow and lava is near): wall
     * itself in with junk blocks at feet and head height plus a roof, eat until healed, then dig back out.
     */
    static final class Bunker {
        final BlockPos at;
        final List<BlockPos> placed = new ArrayList<>();
        private final List<BlockPos> todo = new ArrayList<>();
        private int ticks;
        private boolean leaving;
        private Body.Digger digger;
        /** Side left open to fight a crowd one at a time behind the shield; null = closed all round. */
        private Direction open;
        private int quiet;

        private Bunker(BlockPos at, Direction open) {
            this.at = at;
            this.open = open;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (d == open) continue;
                todo.add(at.relative(d));
                todo.add(at.relative(d).above());
            }
            todo.add(at.above(2));
            // A roof over the open cell too: wither skeletons (2.4 tall) cannot stand in a 2 high gap, so they stay a
            // cell further out, past their 1.6 block reach, while a sword reaches 3.
            if (open != null) todo.add(at.relative(open).above(2));
            // Corners last: a mob there is 1.41 blocks away, inside a wither skeleton's 1.6 block melee reach.
            for (int[] c : new int[][] {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}}) {
                todo.add(at.offset(c[0], 0, c[1]));
                todo.add(at.offset(c[0], 1, c[1]));
            }
        }

        static Bunker start(ServerPlayer p) {
            return start(p, null);
        }

        /** Walls on three sides and a roof, the open side towards the crowd: they come one by one at the shield. */
        static Bunker start(ServerPlayer p, Direction open) {
            if (!p.onGround() || p.isInWater() || p.isInLava() || Inv.count(p, Inv.JUNK) < 6) return null;
            ServerLevel lvl = p.serverLevel();
            BlockPos at = p.blockPosition();
            if (!lvl.getBlockState(at.below()).isFaceSturdy(lvl, at.below(), Direction.UP)) return null;
            int gaps = 0;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (lvl.getBlockState(at.relative(d)).canBeReplaced() || lvl.getBlockState(at.relative(d).above()).canBeReplaced()) gaps++;
            }
            return gaps == 0 && open == null ? null : new Bunker(at, open);
        }

        /** True while busy. */
        boolean tick(Bot b, ServerPlayer p, boolean healed) {
            ticks++;
            ServerLevel lvl = p.serverLevel();
            p.zza = 0;
            p.xxa = 0;
            p.setSprinting(false);
            double ox = at.getX() + 0.5 - p.getX(), oz = at.getZ() + 0.5 - p.getZ();
            if (!leaving && (ox * ox + oz * oz > 2.25 || Math.abs(p.getY() - at.getY()) > 1.2)) return false;
            if (!leaving && open != null) {
                var foes = lvl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, p.getBoundingBox().inflate(10),
                        m -> m.isAlive() && m.getTarget() == p && !(m instanceof net.minecraft.world.entity.monster.Blaze));
                quiet = foes.isEmpty() ? quiet + 1 : 0;
                boolean blazeSees = !lvl.getEntitiesOfClass(Blaze.class, p.getBoundingBox().inflate(16),
                        m -> m.isAlive() && m.getTarget() == p && m.hasLineOfSight(p)).isEmpty();
                if ((p.getHealth() <= 8 || blazeSees) && Inv.count(p, Inv.JUNK) > 0) {
                    // Too low to keep trading hits, or a blaze shooting through the open side: close the front.
                    todo.add(0, at.relative(open).above());
                    todo.add(0, at.relative(open));
                    open = null;
                    ticks = 0;
                } else if (quiet > 40 && (healed || p.getHealth() >= 14) || ticks > 20 * 120) leaving = true;
            }
            if (!leaving && open == null) {
                if (ticks > 20 * 90 || healed && ticks > 40) leaving = true;
            }
            if (!leaving) {
                {
                    // Knocked off the middle: step back, the walls only close around the centre cell.
                    if (ox * ox + oz * oz > 0.04) {
                        double yaw = Math.toRadians(p.getYRot()), sin = Math.sin(yaw), cos = Math.cos(yaw);
                        p.xxa = (float) Math.max(-1, Math.min(1, (ox * cos + oz * sin) * 5));
                        p.zza = (float) Math.max(-1, Math.min(1, (oz * cos - ox * sin) * 5));
                    }
                    // A mob standing in a cell keeps it open: leave it for later and fight it out instead of
                    // dropping the shield for a place that cannot work.
                    BlockPos free = null;
                    for (BlockPos c : todo) {
                        if (lvl.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new net.minecraft.world.phys.AABB(c),
                                e -> e != p && e.isAlive()).isEmpty()) {
                            free = c;
                            break;
                        }
                    }
                    // A hard hitter at the gap: shield first, place blocks only right after it struck.
                    boolean heavyNear = Fight.hasShield(p) && !lvl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, p.getBoundingBox().inflate(3),
                            m -> m.isAlive() && m.getTarget() == p && Fight.heavyHitter(m)).isEmpty();
                    if (free != null && ticks % 2 == 0 && (!heavyNear || Fight.swingWindow(b, p))) {
                        todo.remove(free);
                        BlockPos c = free;
                        if (lvl.getBlockState(c).canBeReplaced() && !lvl.getFluidState(c).is(FluidTags.LAVA)) {
                            Inv.hold(p, Inv.JUNK);
                            Body.lookAt(p, Vec3.atCenterOf(c));
                            if (Body.place(p, c) == null && !lvl.getBlockState(c).canBeReplaced()) placed.add(c);
                            else if (Inv.count(p, Inv.JUNK) > 0) todo.add(c);
                        }
                        return true;
                    }
                    // A mob standing in a gap keeps it open: hit it back out.
                    var in = lvl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, new net.minecraft.world.phys.AABB(at).inflate(open != null ? 2.5 : 1.2, 0.5, open != null ? 2.5 : 1.2),
                            m -> m.isAlive() && m instanceof net.minecraft.world.entity.monster.Enemy && (!(m instanceof net.minecraft.world.entity.NeutralMob) || m.getTarget() == p));
                    if (!in.isEmpty() && p.getAttackStrengthScale(0.5f) >= 0.9f && Fight.reach(p, in.get(0)) <= Fight.REACH
                            && (!Fight.hasShield(p) || !Fight.heavyHitter(in.get(0)) || Fight.swingWindow(b, p))) {
                        Fight.holdWeapon(p);
                        Body.lookAt(p, in.get(0));
                        if (Fight.blocking(p)) p.stopUsingItem();
                        // Sprint hit: the extra knockback pushes it out of the gap so the wall can go up.
                        p.setSprinting(true);
                        p.attack(in.get(0));
                        p.setSprinting(false);
                        p.swing(InteractionHand.MAIN_HAND, true);
                    } else if (!p.isUsingItem() && Fight.hasShield(p)) {
                        var th = lvl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, p.getBoundingBox().inflate(16),
                                m -> m.isAlive() && m instanceof net.minecraft.world.entity.monster.Enemy && (!(m instanceof net.minecraft.world.entity.NeutralMob) || m.getTarget() == p));
                        if (!th.isEmpty()) {
                            th.sort(java.util.Comparator.comparingDouble(m -> m.distanceToSqr(p)));
                            Body.lookAt(p, th.get(0));
                            Fight.guard(b, p, true);
                        }
                    }
                    return true;
                }
            }
            // Dig out again, the side walls first and the roof last, so it leaves the spot as it found it.
            if (digger == null) {
                placed.removeIf(c -> lvl.getBlockState(c).isAir());
                if (placed.isEmpty()) return false;
                digger = new Body.Digger(placed.get(0));
            }
            int r = digger.tick(p, new StringBuilder());
            if (r != 0) {
                placed.remove(digger.pos);
                digger = null;
            }
            return true;
        }
    }
}
