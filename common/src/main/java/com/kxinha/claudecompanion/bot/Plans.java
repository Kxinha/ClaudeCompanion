package com.kxinha.claudecompanion.bot;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;

/** Bigger jobs made of several actions: a whole house, lighting up an area. */
final class Plans {
    private Plans() {}

    /** Runs actions one after another. Optional steps may fail without stopping the rest. */
    static final class Seq extends Action {
        private final List<Action> steps = new ArrayList<>();
        private final List<String> names = new ArrayList<>();
        private final List<Boolean> optional = new ArrayList<>();
        private final List<String> log = new ArrayList<>();
        private final String summary;
        private int i;

        Seq(String kind, String summary) {
            super(kind);
            this.summary = summary;
        }

        Seq step(String name, Action a, boolean opt) {
            steps.add(a);
            names.add(name);
            optional.add(opt);
            return this;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            if (i >= steps.size()) {
                ok(summary + ". " + String.join("; ", log) + "." + gained(p));
                return;
            }
            Action a = steps.get(i);
            status = names.get(i) + " " + (i + 1) + "/" + steps.size() + (a.status.isEmpty() ? "" : ", " + a.status);
            a.ticks++;
            a.tick(b, p);
            if (!a.done()) return;
            a.cleanup(b, p);
            String r = a.result();
            int cut = r.indexOf(" Now at ");
            if (cut > 0) r = r.substring(0, cut);
            while (r.endsWith(".")) r = r.substring(0, r.length() - 1);
            log.add(names.get(i) + (a.failed ? " failed: " : ": ") + r);
            if (a.failed && !optional.get(i)) {
                fail(summary + ", stopped at the " + names.get(i) + ". " + String.join("; ", log) + "." + gained(p));
                return;
            }
            i++;
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            if (i < steps.size() && !steps.get(i).done()) steps.get(i).cleanup(b, p);
            b.nav.stop(p);
        }
    }

    // House

    /** A building material the bot carries, best first. */
    private record Material(String name, Predicate<ItemStack> filter) {}

    static boolean buildingBlock(ItemStack s) {
        if (s.isEmpty() || !(s.getItem() instanceof BlockItem bi)) return false;
        Block bl = bi.getBlock();
        if (bl instanceof FallingBlock || bl instanceof EntityBlock) return false;
        String id = Inv.id(bl);
        if (id.contains("_ore") || id.contains("leaves") || id.endsWith("debris") || id.contains("glass") || id.contains("ice")) return false;
        BlockState st = bl.defaultBlockState();
        return st.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    private static List<Material> materials() {
        List<Material> l = new ArrayList<>();
        l.add(new Material("planks", s -> s.is(ItemTags.PLANKS)));
        l.add(new Material("stone bricks", s -> buildingBlock(s) && Inv.id(s.getItem()).contains("brick")));
        l.add(new Material("cobblestone or stone", s -> s.is(ItemTags.STONE_CRAFTING_MATERIALS) || s.is(Items.STONE) || s.is(Items.DEEPSLATE)));
        l.add(new Material("logs", s -> s.is(ItemTags.LOGS)));
        l.add(new Material("any solid block", s -> buildingBlock(s) && !s.is(Items.DIRT) && !s.is(Items.COARSE_DIRT) && !s.is(Items.GRASS_BLOCK)));
        l.add(new Material("dirt", s -> s.is(Items.DIRT) || s.is(Items.COARSE_DIRT) || s.is(Items.GRASS_BLOCK)));
        return l;
    }

    /** Plans a house next to the bot (or at a corner), returns the action or an error text. */
    static Object house(Bot b, ServerPlayer p, Integer cx, Integer cy, Integer cz, int width, int depth, int height,
                        String doorSide, String materialQ, String roofQ, boolean windows, boolean torches) {
        ServerLevel lvl = p.serverLevel();
        BlockPos me = p.blockPosition();
        int x1, x2, z1, z2, y = cy != null ? cy : me.getY();
        Direction door;
        if (cx != null && cz != null) {
            x1 = cx;
            z1 = cz;
            x2 = x1 + width - 1;
            z2 = z1 + depth - 1;
            door = switch (doorSide) {
                case "north" -> Direction.NORTH;
                case "east" -> Direction.EAST;
                case "west" -> Direction.WEST;
                default -> Direction.SOUTH;
            };
        } else {
            // In front of the bot, door facing it, so it starts outside and walks in.
            Direction f = p.getDirection();
            int bx = me.getX(), bz = me.getZ();
            switch (f) {
                case NORTH -> { z2 = bz - 2; z1 = z2 - depth + 1; x1 = bx - width / 2; x2 = x1 + width - 1; }
                case SOUTH -> { z1 = bz + 2; z2 = z1 + depth - 1; x1 = bx - width / 2; x2 = x1 + width - 1; }
                case EAST -> { x1 = bx + 2; x2 = x1 + depth - 1; z1 = bz - width / 2; z2 = z1 + width - 1; }
                default -> { x2 = bx - 2; x1 = x2 - depth + 1; z1 = bz - width / 2; z2 = z1 + width - 1; }
            }
            door = f.getOpposite();
            if (!doorSide.isEmpty() && !doorSide.equals("auto")) {
                door = switch (doorSide) {
                    case "north" -> Direction.NORTH;
                    case "east" -> Direction.EAST;
                    case "west" -> Direction.WEST;
                    default -> Direction.SOUTH;
                };
            }
        }
        int dx = switch (door) { case EAST -> x2; case WEST -> x1; default -> (x1 + x2) / 2; };
        int dz = switch (door) { case SOUTH -> z2; case NORTH -> z1; default -> (z1 + z2) / 2; };
        BlockPos doorPos = new BlockPos(dx, y, dz);

        // Spots.
        List<BlockPos> floor = new ArrayList<>(), walls = new ArrayList<>(), glass = new ArrayList<>(), roof = new ArrayList<>();
        for (int x = x1; x <= x2; x++) {
            for (int z = z1; z <= z2; z++) {
                BlockPos f = new BlockPos(x, y - 1, z);
                if (lvl.getBlockState(f).canBeReplaced()) floor.add(f);
                roof.add(new BlockPos(x, y + height, z));
            }
        }
        for (int h = 0; h < height; h++) {
            for (int x = x1; x <= x2; x++) {
                for (int z = z1; z <= z2; z++) {
                    if (x != x1 && x != x2 && z != z1 && z != z2) continue;
                    BlockPos c = new BlockPos(x, y + h, z);
                    if (x == dx && z == dz && h < 2) continue;
                    boolean corner = (x == x1 || x == x2) && (z == z1 || z == z2);
                    // Windows at eye height, every third block along each wall, away from corners and the door.
                    boolean along = z == z1 || z == z2;
                    int off = along ? x - x1 : z - z1;
                    int len = along ? x2 - x1 : z2 - z1;
                    boolean nearDoor = Math.abs(x - dx) + Math.abs(z - dz) <= 1;
                    if (windows && h == 1 && !corner && !nearDoor && off >= 2 && off <= len - 2 && (off - len / 2) % 3 == 0) glass.add(c);
                    else walls.add(c);
                }
            }
        }
        List<BlockPos> lights = new ArrayList<>();
        if (torches) {
            lights.add(new BlockPos(x1 + 1, y, z1 + 1));
            lights.add(new BlockPos(x2 - 1, y, z2 - 1));
            if (width * depth >= 40) {
                lights.add(new BlockPos(x1 + 1, y, z2 - 1));
                lights.add(new BlockPos(x2 - 1, y, z1 + 1));
            }
            BlockPos inside = doorPos.relative(door.getOpposite());
            lights.removeIf(inside::equals);
        }

        // Materials.
        Predicate<ItemStack> glassF = s -> s.is(Items.GLASS) || s.is(Items.GLASS_PANE) || Inv.id(s.getItem()).endsWith("_glass") || Inv.id(s.getItem()).endsWith("_glass_pane");
        if (windows && Inv.count(p, glassF) < glass.size()) {
            // No glass: solid walls are safer than holes.
            walls.addAll(glass);
            glass.clear();
        }
        int needWalls = walls.size() + floor.size();
        int needAll = needWalls + roof.size();
        Material wall = pick(p, materialQ, needAll, needWalls);
        if (wall == null) return materialQ.isBlank() ? shortage(p, needAll) : "You have no " + materialQ + ".";
        int have = Inv.count(p, wall.filter);
        Material roofM = wall;
        if (!roofQ.isBlank()) {
            roofM = new Material(roofQ, Inv.itemFilter(roofQ));
            if (Inv.count(p, roofM.filter) < roof.size()) return "Not enough " + roofQ + " for the roof: it needs " + roof.size() + ".";
        } else if (have < needAll) {
            // Walls in one material, the roof in another one it has enough of.
            Material other = null;
            for (Material m : materials()) {
                if (m.name.equals(wall.name)) continue;
                if (Inv.count(p, m.filter) >= roof.size()) {
                    other = m;
                    break;
                }
            }
            if (other == null) {
                return "Not enough blocks for a " + width + "x" + depth + " house with " + height + " high walls: it needs about " + needAll
                        + " (" + needWalls + " for floor and walls, " + roof.size() + " for the roof) and you have " + have + " " + wall.name
                        + ". Make it smaller (width, depth, height), or get more blocks first (one log makes 4 planks).";
            }
            roofM = other;
        }
        if (have < needWalls) return "Not enough " + wall.name + " for the walls: they need " + needWalls + ", you have " + have + ".";

        String where = Actions.fmt(new BlockPos(x1, y, z1)) + " to " + Actions.fmt(new BlockPos(x2, y + height, z2));
        Seq s = new Seq("build_house", "House " + width + "x" + depth + " from " + where + ", door at " + Actions.fmt(doorPos)
                + " facing " + door.getName());
        if (!floor.isEmpty()) s.step("floor", new Actions.Build(wall.filter, wall.name, floor), true);
        s.step("walls", new Actions.Build(wall.filter, wall.name, walls), false);
        if (!glass.isEmpty()) s.step("windows", new Actions.Build(glassF, "glass", glass), true);
        s.step("roof", new Actions.Build(roofM.filter, roofM.name, roof), false);
        Predicate<ItemStack> doorF = st -> st.is(ItemTags.DOORS);
        if (Inv.count(p, doorF) > 0) s.step("door", new Actions.Place(doorF, "door", doorPos), true);
        int torchN = Inv.count(p, st -> st.is(Items.TORCH));
        if (torchN > 0 && !lights.isEmpty()) {
            s.step("torches", new Actions.Build(st -> st.is(Items.TORCH), "torch", lights.subList(0, Math.min(torchN, lights.size()))), true);
        }
        if (Inv.count(p, doorF) == 0) {
            s.step("note", new Note("no door in the inventory, the doorway at " + Actions.fmt(doorPos)
                    + " is open: craft a door (6 planks at a crafting table) and place_block it there"), true);
        }
        b.rememberHome(p, new BlockPos((x1 + x2) / 2, y, (z1 + z2) / 2));
        return s;
    }

    private static Material pick(ServerPlayer p, String q, int needAll, int needWalls) {
        if (!q.isBlank()) {
            Predicate<ItemStack> f = Inv.itemFilter(q);
            return Inv.count(p, f) > 0 ? new Material(q, f) : null;
        }
        Material enoughWalls = null, most = null;
        int mostN = 0;
        for (Material m : materials()) {
            int n = Inv.count(p, m.filter);
            if (n >= needAll) return m;
            if (n >= needWalls && enoughWalls == null) enoughWalls = m;
            if (n > mostN) {
                mostN = n;
                most = m;
            }
        }
        return enoughWalls != null ? enoughWalls : most;
    }

    private static String shortage(ServerPlayer p, int need) {
        return "You carry no building blocks. A small house needs about " + need + " (planks, cobblestone, logs or similar). "
                + "Cut trees with mine #minecraft:logs and craft planks, or mine stone.";
    }

    /** A step that only adds a line to the result. */
    static final class Note extends Action {
        private final String text;

        Note(String text) {
            super("note");
            this.text = text;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ok(text);
        }
    }

    // Lighting

    /** Torches on the ground wherever it is dark nearby, spread out, so monsters stop spawning around. */
    static Object light(ServerPlayer p, int radius) {
        Predicate<ItemStack> torch = s -> s.is(Items.TORCH);
        int have = Inv.count(p, torch);
        if (have == 0) return "You have no torches. Craft them from coal or charcoal and sticks (1 + 1 make 4).";
        ServerLevel lvl = p.serverLevel();
        BlockPos c = p.blockPosition();
        List<BlockPos> cand = new ArrayList<>();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) continue;
                for (int dy = -4; dy <= 4; dy++) {
                    m.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                    BlockState here = lvl.getBlockState(m);
                    if (!here.isAir()) continue;
                    BlockPos below = m.below();
                    BlockState under = lvl.getBlockState(below);
                    if (!under.isFaceSturdy(lvl, below, Direction.UP) || !under.getFluidState().isEmpty()) continue;
                    if (under.is(net.minecraft.world.level.block.Blocks.FARMLAND)) continue;
                    if (lvl.getBrightness(LightLayer.BLOCK, m) > 7) continue;
                    cand.add(m.immutable());
                }
            }
        }
        if (cand.isEmpty()) return "Everything within " + radius + " blocks is already lit (block light above 7).";
        cand.sort(java.util.Comparator.comparingDouble(x -> x.distSqr(c)));
        List<BlockPos> pick = new ArrayList<>();
        for (BlockPos x : cand) {
            boolean close = false;
            for (BlockPos t : pick) {
                if (Math.abs(t.getX() - x.getX()) + Math.abs(t.getZ() - x.getZ()) + Math.abs(t.getY() - x.getY()) < 7) {
                    close = true;
                    break;
                }
            }
            if (!close) pick.add(x);
            if (pick.size() >= have || pick.size() >= 64) break;
        }
        return new Actions.Build(torch, "torch", pick);
    }
}
