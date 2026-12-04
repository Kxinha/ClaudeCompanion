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
        // Look for the flattest open ground around that spot: little to fill, little to dig, no trees, water or buildings.
        World w = new World(lvl);
        List<BlockPos> clear = new ArrayList<>();
        if (cx == null) {
            Direction f = door.getOpposite();
            Direction side = f.getClockWise();
            double best = Double.MAX_VALUE;
            int bx = 0, bz = 0, by = 0;
            for (int fwd = 0; fwd <= 6; fwd++) {
                for (int lat = -4; lat <= 4; lat++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        if (cy != null && dy != 0) continue;
                        int ox = f.getStepX() * fwd + side.getStepX() * lat, oz = f.getStepZ() * fwd + side.getStepZ() * lat;
                        double c = siteCost(lvl, w, x1 + ox, z1 + oz, x2 + ox, z2 + oz, y + dy, height, null);
                        if (c < 0) continue;
                        c += 0.4 * (fwd + Math.abs(lat)) + 1.5 * Math.abs(dy);
                        if (c < best) {
                            best = c;
                            bx = ox;
                            bz = oz;
                            by = dy;
                        }
                    }
                }
            }
            if (best == Double.MAX_VALUE) {
                return "No open ground in front of you for a " + width + "x" + depth + " house: trees, water, steep hills or buildings are in the way. "
                        + "Walk to flatter open ground, turn to face it and try again, or give x, y and z.";
            }
            x1 += bx;
            x2 += bx;
            z1 += bz;
            z2 += bz;
            y += by;
        }
        siteCost(lvl, w, x1, z1, x2, z2, y, height, clear);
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
        // Furniture along the back wall, seen from the door: table and furnace on the left, bed in the middle, chest on the right.
        Room room = new Room(x1 + 1, z1 + 1, x2 - 1, z2 - 1, y, door);
        BlockPos table = room.at(0, 0), furnace = room.at(0, 1), chest = room.at(room.umax, 0);
        BlockPos bedFoot = room.at(room.umax / 2, 1), bedStand = room.at(room.umax / 2, 2);
        BlockPos inside = doorPos.relative(door.getOpposite());
        List<BlockPos> lights = new ArrayList<>();
        if (torches) {
            lights.add(room.at(0, room.vmax));
            lights.add(room.at(room.umax, room.vmax));
            if (width * depth >= 40) {
                lights.add(room.at(room.umax, 2));
                lights.add(room.at(0, 3));
            }
            for (BlockPos taken : List.of(table, furnace, chest, bedFoot, room.at(room.umax / 2, 0), inside, bedStand)) lights.removeIf(taken::equals);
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
        if (!clear.isEmpty()) s.step("clearing", new Clear(clear), true);
        if (!floor.isEmpty()) s.step("floor", new Actions.Build(wall.filter, wall.name, floor), true);
        s.step("walls", new Actions.Build(wall.filter, wall.name, walls), false);
        if (!glass.isEmpty()) s.step("windows", new Actions.Build(glassF, "glass", glass), true);
        s.step("roof", new Actions.Build(roofM.filter, roofM.name, roof), false);
        Predicate<ItemStack> doorF = st -> st.is(ItemTags.DOORS);
        if (Inv.count(p, doorF) > 0) s.step("door", new Actions.Place(doorF, "door", doorPos), true);
        List<String> missing = new ArrayList<>();
        Predicate<ItemStack> bedF = st -> st.is(ItemTags.BEDS);
        if (Inv.count(p, bedF) > 0) s.step("bed", new Actions.Place(bedF, "bed", bedFoot, bedStand), true);
        else missing.add("a bed (3 wool and 3 planks)");
        Predicate<ItemStack> tableF = st -> st.is(Items.CRAFTING_TABLE);
        if (Inv.count(p, tableF) > 0) s.step("crafting table", new Actions.Place(tableF, "crafting table", table), true);
        Predicate<ItemStack> furnaceF = st -> st.is(Items.FURNACE);
        if (Inv.count(p, furnaceF) > 0) s.step("furnace", new Actions.Place(furnaceF, "furnace", furnace), true);
        else missing.add("a furnace (8 cobblestone)");
        Predicate<ItemStack> chestF = st -> st.is(Items.CHEST);
        if (Inv.count(p, chestF) > 0) s.step("chest", new Actions.Place(chestF, "chest", chest), true);
        else missing.add("a chest (8 planks)");
        int torchN = Inv.count(p, st -> st.is(Items.TORCH));
        if (torchN > 0 && !lights.isEmpty()) {
            s.step("torches", new Actions.Build(st -> st.is(Items.TORCH), "torch", lights.subList(0, Math.min(torchN, lights.size()))), true);
        }
        if (Inv.count(p, doorF) == 0) {
            s.step("note", new Note("no door in the inventory, the doorway at " + Actions.fmt(doorPos)
                    + " is open: craft a door (6 planks at a crafting table) and place_block it there"), true);
        }
        if (!missing.isEmpty()) {
            s.step("furniture", new Note("spots left inside for " + String.join(", ", missing) + ": bed foot at " + Actions.fmt(bedFoot)
                    + ", furnace at " + Actions.fmt(furnace) + ", chest at " + Actions.fmt(chest)), true);
        }
        b.rememberHome(p, new BlockPos((x1 + x2) / 2, y, (z1 + z2) / 2));
        return s;
    }

    /** The inside of a house in door relative steps: u along the back wall from the left, v from the back wall towards the door. */
    private static final class Room {
        final int ix1, iz1, ix2, iz2, y, umax, vmax;
        final Direction door;

        Room(int ix1, int iz1, int ix2, int iz2, int y, Direction door) {
            this.ix1 = ix1;
            this.iz1 = iz1;
            this.ix2 = ix2;
            this.iz2 = iz2;
            this.y = y;
            this.door = door;
            boolean ns = door == Direction.NORTH || door == Direction.SOUTH;
            umax = ns ? ix2 - ix1 : iz2 - iz1;
            vmax = ns ? iz2 - iz1 : ix2 - ix1;
        }

        BlockPos at(int u, int v) {
            u = Math.max(0, Math.min(umax, u));
            v = Math.max(0, Math.min(vmax, v));
            return switch (door) {
                case SOUTH -> new BlockPos(ix1 + u, y, iz1 + v);
                case NORTH -> new BlockPos(ix2 - u, y, iz2 - v);
                case EAST -> new BlockPos(ix1 + v, y, iz2 - u);
                default -> new BlockPos(ix2 - v, y, iz1 + u);
            };
        }
    }

    /**
     * How much work a house spot is: blocks to fill under the floor plus blocks to dig out of the room.
     * Negative when the spot is no good (water, lava, trees, someone's blocks). Fills clear with what has to be dug.
     */
    private static double siteCost(ServerLevel lvl, World w, int x1, int z1, int x2, int z2, int y, int height, List<BlockPos> clear) {
        double fill = 0;
        int dig = 0;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = x1; x <= x2; x++) {
            for (int z = z1; z <= z2; z++) {
                BlockState f = lvl.getBlockState(m.set(x, y - 1, z));
                if (!f.getFluidState().isEmpty()) return -1;
                if (f.canBeReplaced()) {
                    fill++;
                    if (lvl.getBlockState(m.set(x, y - 2, z)).canBeReplaced()) fill += 2;
                }
            }
        }
        List<BlockPos> out = new ArrayList<>();
        for (int h = height; h >= 0; h--) {
            for (int x = x1; x <= x2; x++) {
                for (int z = z1; z <= z2; z++) {
                    BlockState s = lvl.getBlockState(m.set(x, y + h, z));
                    if (s.isAir()) continue;
                    if (!s.getFluidState().isEmpty()) {
                        if (clear == null) return -1;
                        continue;
                    }
                    if (s.canBeReplaced()) continue;
                    boolean plant = s.getCollisionShape(lvl, m).isEmpty();
                    boolean ok = !s.hasBlockEntity() && !s.is(net.minecraft.tags.BlockTags.LOGS) && !s.is(net.minecraft.tags.BlockTags.LEAVES)
                            && (plant || w.natural(s)) && s.getDestroySpeed(lvl, m) >= 0;
                    if (!ok) {
                        if (clear == null) return -1;
                        continue;
                    }
                    dig++;
                    out.add(m.immutable());
                }
            }
        }
        if (clear == null && (dig > 80 || fill > (x2 - x1 + 1) * (z2 - z1 + 1) + 20)) return -1;
        if (clear != null) clear.addAll(out);
        return fill + dig * 1.5;
    }

    /** Breaks blocks one by one, top first, so a house spot is open before the walls go up. */
    static final class Clear extends Action {
        private final List<BlockPos> todo;
        private Actions.BreakAt cur;
        private int broke, failedN;
        private String lastErr = "";

        Clear(List<BlockPos> spots) {
            super("clear");
            todo = new ArrayList<>(spots);
            todo.sort((a, c) -> Integer.compare(c.getY(), a.getY()));
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            status = broke + " cleared, " + todo.size() + " left";
            if (cur == null) {
                while (!todo.isEmpty() && p.serverLevel().getBlockState(todo.get(0)).canBeReplaced()) todo.remove(0);
                if (todo.isEmpty()) {
                    ok("cleared " + broke + " blocks" + (failedN > 0 ? ", " + failedN + " could not be broken (" + lastErr + ")" : ""));
                    return;
                }
                cur = new Actions.BreakAt(todo.remove(0));
            }
            cur.ticks++;
            cur.tick(b, p);
            if (!cur.done()) return;
            cur.cleanup(b, p);
            if (cur.failed) {
                lastErr = cur.result();
                if (++failedN > 8) fail("cleared " + broke + " blocks, then too many failed (" + lastErr + ")");
            } else {
                broke++;
            }
            cur = null;
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            if (cur != null) cur.cleanup(b, p);
            b.nav.stop(p);
        }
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

    // Farm

    static final Predicate<ItemStack> HOE = st -> st.getItem() instanceof net.minecraft.world.item.HoeItem;
    private static final net.minecraft.world.item.Item[] SEEDS = {Items.CARROT, Items.POTATO, Items.WHEAT_SEEDS, Items.BEETROOT_SEEDS};

    static boolean seed(ItemStack st) {
        for (var i : SEEDS) if (st.is(i)) return true;
        return false;
    }

    private static boolean tillable(BlockState s) {
        return s.is(net.minecraft.world.level.block.Blocks.DIRT) || s.is(net.minecraft.world.level.block.Blocks.GRASS_BLOCK);
    }

    /** Harvests grown crops around, replants them, and tills and plants new plots next to water. */
    static Object farm(Bot b, ServerPlayer p, int radius, int max) {
        ServerLevel lvl = p.serverLevel();
        BlockPos c = p.blockPosition();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        List<BlockPos> ripe = new ArrayList<>(), empty = new ArrayList<>();
        BlockPos water = null;
        double wd = Double.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -3; dy <= 3; dy++) {
                    m.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                    BlockState s = lvl.getBlockState(m);
                    if (s.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop && crop.isMaxAge(s)) ripe.add(m.immutable());
                    else if (s.is(net.minecraft.world.level.block.Blocks.FARMLAND) && lvl.getBlockState(m.above()).isAir()) empty.add(m.immutable());
                    else if (s.getFluidState().is(net.minecraft.tags.FluidTags.WATER) && s.getFluidState().isSource()
                            && lvl.getBlockState(m.above()).isAir()) {
                        double d = m.distSqr(c);
                        if (d < wd) {
                            wd = d;
                            water = m.immutable();
                        }
                    }
                }
            }
        }
        boolean hoe = Inv.count(p, HOE) > 0;
        int seeds = Inv.count(p, Plans::seed);
        List<BlockPos> plots = new ArrayList<>();
        Seq seq = new Seq("farm", "Farm");
        if (water == null && hoe && Inv.count(p, st -> st.is(Items.WATER_BUCKET)) > 0) {
            // No water around: dig a hole in the ground in front and pour the bucket in, the middle of a 9x9 field.
            BlockPos hole = p.blockPosition().relative(p.getDirection(), 3).below();
            for (int dy = 2; dy >= -2; dy--) {
                BlockPos h = hole.above(dy);
                if (tillable(lvl.getBlockState(h)) && lvl.getBlockState(h.above()).canBeReplaced()) {
                    hole = h;
                    break;
                }
            }
            if (tillable(lvl.getBlockState(hole))) {
                water = hole;
                seq.step("hole", new Actions.BreakAt(hole), false);
                seq.step("water", new Pour(hole), false);
            }
        }
        if (water != null && hoe) {
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    BlockPos t = water.offset(dx, 0, dz);
                    BlockState s = lvl.getBlockState(t);
                    BlockState above = lvl.getBlockState(t.above());
                    if ((tillable(s) || s.is(net.minecraft.world.level.block.Blocks.FARMLAND))
                            && (above.isAir() || above.canBeReplaced() && above.getFluidState().isEmpty())
                            && !empty.contains(t)) plots.add(t);
                }
            }
            BlockPos wc = water;
            plots.sort(java.util.Comparator.comparingDouble(x -> x.distSqr(wc)));
        }
        if (ripe.isEmpty() && empty.isEmpty() && plots.isEmpty()) {
            if (!hoe) return "No grown crops or farmland here, and you have no hoe to make some. Craft a hoe: 2 planks or cobblestone and 2 sticks.";
            return "No water within " + radius + " blocks to farm next to, and no water bucket. Go near a river or lake (crops need water within 4 blocks), "
                    + "or fill a bucket (3 iron ingots) with use_block on water and bring it.";
        }
        List<BlockPos> work = new ArrayList<>(ripe);
        work.addAll(empty);
        for (BlockPos t : plots) if (work.size() < max + ripe.size()) work.add(t);
        seq.step("fields", new Farm(work), false);
        seq.step("pick up", new Actions.Collect(st -> true, 6), true);
        if (seeds == 0 && ripe.isEmpty()) {
            seq.step("note", new Note("no seeds to plant: break grass for wheat seeds, or get carrots and potatoes from villages and zombies"), true);
        }
        if (water != null) b.rememberBuilt(p, water, "farm", "the farm you made, run farm there to harvest and replant");
        else if (!ripe.isEmpty()) b.rememberBuilt(p, ripe.get(0), "farm", "a farm, run farm there to harvest and replant");
        return seq;
    }

    /** Empties a water bucket into a hole. */
    static final class Pour extends Action {
        private final BlockPos hole;
        private int poured;

        Pour(BlockPos hole) {
            super("pour");
            this.hole = hole;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            if (p.serverLevel().getFluidState(hole).is(net.minecraft.tags.FluidTags.WATER)) {
                ok("water poured at " + Actions.fmt(hole));
                return;
            }
            // Right next to it, so the look ray goes into the hole and not onto the ground before it.
            if (Math.hypot(p.getX() - hole.getX() - 0.5, p.getZ() - hole.getZ() - 0.5) > 1.6 || p.getY() < hole.getY() + 0.9) {
                if (b.nav.state() != Nav.St.WORKING) {
                    PathSearch.Goal near = PathSearch.near(hole.getX() + 0.5, hole.getY() + 1, hole.getZ() + 0.5, 1.5);
                    b.nav.go(new PathSearch.Goal() {
                        @Override public boolean reached(int x, int y, int z) {
                            return y == hole.getY() + 1 && !(x == hole.getX() && z == hole.getZ()) && near.reached(x, y, z);
                        }

                        @Override public double h(int x, int y, int z) {
                            return near.h(x, y, z);
                        }
                    }, false);
                }
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) fail("could not get to the hole (" + b.nav.error + ")");
                if (st != Nav.St.ARRIVED) return;
                b.nav.stop(p);
            }
            if (poured > 0) {
                // Give flowing water a moment to show up.
                if (++poured > 20) fail("the water did not land in the hole at " + Actions.fmt(hole) + ", it went next to it");
                return;
            }
            if (!Inv.hold(p, st -> st.is(Items.WATER_BUCKET))) {
                fail("no water bucket");
                return;
            }
            // Aim at the far bottom corner, so the ray clears the near edge even from the side of the next block.
            double ax = hole.getX() + 0.5 - p.getX(), az = hole.getZ() + 0.5 - p.getZ(), al = Math.max(0.01, Math.hypot(ax, az));
            Body.lookAt(p, new net.minecraft.world.phys.Vec3(hole.getX() + 0.5 + 0.35 * ax / al, hole.getY() + 0.05, hole.getZ() + 0.5 + 0.35 * az / al));
            p.gameMode.useItem(p, p.serverLevel(), p.getMainHandItem(), net.minecraft.world.InteractionHand.MAIN_HAND);
            if (!p.getMainHandItem().is(Items.WATER_BUCKET)) poured = 1;
            if (ticks > 60) fail("the water would not go into the hole at " + Actions.fmt(hole));
        }
    }

    /** Works plot by plot: break a grown crop, till dirt, plant. */
    static final class Farm extends Action {
        private final List<BlockPos> todo;
        /** Farmland emptied by a harvest, planted again once the drops (the seeds) are picked up. */
        private final List<BlockPos> replant = new ArrayList<>();
        private Actions.Collect pickup;
        private BlockPos cur;
        private Body.Digger digger;
        private int harvested, tilled, planted, skipped, wait;

        Farm(List<BlockPos> plots) {
            super("farm");
            todo = new ArrayList<>(plots);
        }

        private String report(ServerPlayer p) {
            return "harvested " + harvested + ", tilled " + tilled + ", planted " + planted + (skipped > 0 ? ", " + skipped + " plots skipped" : "")
                    + "." + gained(p);
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            snapshot(p);
            status = harvested + " harvested, " + tilled + " tilled, " + planted + " planted";
            if (wait > 0) {
                wait--;
                return;
            }
            ServerLevel lvl = p.serverLevel();
            if (pickup != null) {
                pickup.ticks++;
                pickup.tick(b, p);
                if (!pickup.done() && pickup.ticks < 200) return;
                pickup.cleanup(b, p);
                pickup = null;
                todo.addAll(replant);
                replant.clear();
            }
            if (cur == null) {
                if (todo.isEmpty() && !replant.isEmpty()) {
                    pickup = new Actions.Collect(st -> true, 8);
                    return;
                }
                if (todo.isEmpty()) {
                    ok(report(p));
                    return;
                }
                // Nearest next, so it walks along the rows.
                todo.sort(java.util.Comparator.comparingDouble(x -> x.distToCenterSqr(p.getX(), p.getY(), p.getZ())));
                cur = todo.remove(0);
            }
            BlockState s = lvl.getBlockState(cur);
            boolean crop = s.getBlock() instanceof net.minecraft.world.level.block.CropBlock;
            BlockPos hit = crop ? cur.below() : cur;
            if (Body.eyeDist(p, cur) > 4.2) {
                if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.reach(new World(lvl), cur, 4.0), true);
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) {
                    skipped++;
                    cur = null;
                    b.nav.stop(p);
                }
                if (st != Nav.St.ARRIVED) return;
                b.nav.stop(p);
            }
            // 1. A grown crop: break it (the drops are picked up after), then plant the farmland under it.
            if (crop) {
                if (digger == null) digger = new Body.Digger(cur);
                int r = digger.tick(p, new StringBuilder());
                if (r == 0) return;
                digger = null;
                if (r > 0) {
                    harvested++;
                    replant.add(hit);
                } else {
                    skipped++;
                }
                cur = null;
                wait = 2;
                return;
            }
            // 2. Something growing on top (grass, flowers): break it first.
            BlockState above = lvl.getBlockState(cur.above());
            if (!above.isAir() && !(above.getBlock() instanceof net.minecraft.world.level.block.CropBlock)) {
                if (digger == null) digger = new Body.Digger(cur.above());
                int r = digger.tick(p, new StringBuilder());
                if (r == 0) return;
                digger = null;
                if (r < 0) {
                    skipped++;
                    cur = null;
                }
                return;
            }
            // 3. Till.
            if (tillable(s)) {
                if (!Inv.hold(p, HOE)) {
                    fail("no hoe left, " + report(p));
                    return;
                }
                Body.useOn(p, cur, Direction.UP, false);
                if (lvl.getBlockState(cur).is(net.minecraft.world.level.block.Blocks.FARMLAND)) tilled++;
                else skipped++;
                wait = 3;
                if (!lvl.getBlockState(cur).is(net.minecraft.world.level.block.Blocks.FARMLAND)) cur = null;
                return;
            }
            // 4. Plant.
            if (s.is(net.minecraft.world.level.block.Blocks.FARMLAND) && above.isAir() && Inv.hold(p, Plans::seed)) {
                Body.useOn(p, cur, Direction.UP, false);
                if (lvl.getBlockState(cur.above()).getBlock() instanceof net.minecraft.world.level.block.CropBlock) planted++;
                wait = 3;
            }
            cur = null;
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            if (digger != null) digger.cancel(p);
            if (pickup != null) pickup.cleanup(b, p);
            b.nav.stop(p);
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
