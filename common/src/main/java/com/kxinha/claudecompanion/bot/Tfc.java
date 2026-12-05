package com.kxinha.claudecompanion.bot;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * TerraFirmaCraft (and TerraFirmaGreg) hands: knapping, firepits, drinking, thirst. Everything goes through reflection
 * on TFC's own (unobfuscated) names, so the mod still loads and runs without TFC.
 */
final class Tfc {
    private Tfc() {}

    private static Boolean loaded;

    static boolean loaded() {
        if (loaded == null) loaded = BuiltInRegistries.ITEM.containsKey(ResourceLocation.tryParse("tfc:firestarter"));
        return loaded;
    }

    static Item item(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl != null && BuiltInRegistries.ITEM.containsKey(rl) ? BuiltInRegistries.ITEM.get(rl) : null;
    }

    static Predicate<ItemStack> tag(String id) {
        TagKey<Item> t = TagKey.create(net.minecraft.core.registries.Registries.ITEM, ResourceLocation.tryParse(id));
        return s -> !s.isEmpty() && s.is(t);
    }

    static final Predicate<ItemStack> STICK = s -> tag("tfc:firepit_sticks").test(s) || s.getItem() == net.minecraft.world.item.Items.STICK;
    static final Predicate<ItemStack> LOG = s -> tag("tfc:firepit_logs").test(s) || s.is(net.minecraft.tags.ItemTags.LOGS);
    static final Predicate<ItemStack> FIRESTARTER = s -> !s.isEmpty() && Inv.id(s.getItem()).equals("tfc:firestarter");
    /** Kindling raises the chance a firepit lights, 10 percent each, up to five. */
    static final Predicate<ItemStack> KINDLING = s -> !s.isEmpty() && (Inv.id(s.getItem()).equals("tfc:straw") || s.is(net.minecraft.tags.ItemTags.LEAVES)
            || Inv.id(s.getItem()).equals("minecraft:paper") || tag("tfc:firepit_kindling").test(s));

    private static Object call(Object o, String name, Object... args) throws ReflectiveOperationException {
        for (Method m : o.getClass().getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            return m.invoke(o, args);
        }
        throw new NoSuchMethodException(o.getClass().getName() + "." + name);
    }

    // Body temperature (TFC Ambiental, bundled in TFG)

    /** {current, target} body temperature in °C, or null without TFC Ambiental. */
    static float[] bodyTemp(ServerPlayer p) {
        try {
            Class<?> c = Class.forName("su.terrafirmagreg.tfcambiental.capability.TemperatureCapability");
            Object cap = c.getField("CAPABILITY").get(null);
            Object lazy = null;
            for (Method m : p.getClass().getMethods()) {
                if (m.getName().equals("getCapability") && m.getParameterCount() == 1) {
                    lazy = m.invoke(p, cap);
                    break;
                }
            }
            if (lazy == null) return null;
            Object opt = lazy.getClass().getMethod("resolve").invoke(lazy);
            if (!(opt instanceof java.util.Optional<?> o) || o.isEmpty()) return null;
            Object t = o.get();
            return new float[] {(float) c.getMethod("getTemperature").invoke(t), (float) c.getMethod("getTargetTemperature").invoke(t)};
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** ", body 14°C" with a warning near TFC Ambiental's damage points (freeze below -15, burn above 30). */
    static String bodyTempText(ServerPlayer p) {
        float[] t = bodyTemp(p);
        if (t == null) return "";
        String warn = "";
        if (t[0] <= 0 || t[1] <= -10)
            warn = " (COLD, below -15 hurts: stand by a lit firepit, get indoors under a roof, wear clothing; nights and high mountains are cold)";
        else if (t[0] >= 25 || t[1] >= 32)
            warn = " (HOT, above 30 hurts: get into shade or water, go indoors, avoid running)";
        return String.format(Locale.ROOT, ", body %.0f°C going to %.0f°C%s", t[0], t[1], warn);
    }

    // Thirst

    /** Thirst 0 to 100, or -1 without TFC. */
    static float thirst(ServerPlayer p) {
        if (!loaded()) return -1;
        try {
            return ((Number) call(p.getFoodData(), "getThirst")).floatValue();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    // Food

    private static Method foodGet, foodRotten;

    private static Object foodOf(ItemStack s) {
        if (!loaded() || s.isEmpty()) return null;
        try {
            if (foodGet == null) {
                Class<?> c = Class.forName("net.dries007.tfc.common.capabilities.food.FoodCapability");
                foodGet = c.getMethod("get", ItemStack.class);
                foodRotten = c.getMethod("isRotten", ItemStack.class);
            }
            return foodGet.invoke(null, s);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Hunger a TFC food fills, 0 when it cannot be eaten as it is (rotten, raw grain, unedible), null when the item has
     * no TFC food data (then the vanilla value counts).
     */
    static Integer hunger(ItemStack s) {
        Object f = foodOf(s);
        if (f == null) return null;
        try {
            if (rotten(s) || !BotCompat.edible(s)) return 0;
            Object d = call(f, "getData");
            int h = ((Number) call(d, "hunger")).intValue();
            return Math.max(h, 1);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    static boolean rotten(ItemStack s) {
        if (foodOf(s) == null) return false;
        try {
            return (boolean) foodRotten.invoke(null, s);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    // Knapping

    record KnapOption(Recipe<?> recipe, String type, Item result, int out) {}

    /** Knapping recipes that make the item, with the knapping kind (rock, clay, leather...) each needs. */
    static List<KnapOption> knapRecipes(ServerPlayer p, Item target) {
        List<KnapOption> out = new ArrayList<>();
        var ra = p.serverLevel().registryAccess();
        for (Recipe<?> r : BotCompat.recipesOf(p.server, "tfc:knapping")) {
            ItemStack res = r.getResultItem(ra);
            if (res.isEmpty() || target != null && res.getItem() != target) continue;
            String type = "?";
            try {
                type = String.valueOf(call(call(r, "getKnappingType"), "getId"));
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
            out.add(new KnapOption(r, type, res.getItem(), res.getCount()));
        }
        return out;
    }

    /** The inventory slot whose stack can be knapped into this recipe (right input item and enough of it), or -1. */
    private static int inputSlot(ServerPlayer p, Recipe<?> r) {
        try {
            Ingredient ing = (Ingredient) call(r, "getIngredient");
            @SuppressWarnings("unchecked")
            Predicate<ItemStack> typeIn = (Predicate<ItemStack>) call(call(r, "getKnappingType"), "inputItem");
            var inv = p.getInventory();
            for (int i = 0; i < inv.items.size(); i++) {
                ItemStack s = inv.items.get(i);
                if (s.isEmpty()) continue;
                if ((ing == null || ing.isEmpty() || ing.test(s)) && typeIn.test(s)) return i;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return -1;
    }

    static boolean canKnap(ServerPlayer p, KnapOption o) {
        return inputSlot(p, o.recipe) >= 0;
    }

    /** What the knapping kinds take, for error messages. */
    static String inputsNote(ServerPlayer p, List<KnapOption> opts) {
        StringBuilder sb = new StringBuilder();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (KnapOption o : opts) {
            if (!seen.add(o.type)) continue;
            try {
                Object in = call(call(o.recipe, "getKnappingType"), "inputItem");
                Ingredient ing = (Ingredient) call(in, "ingredient");
                int n = ((Number) call(in, "count")).intValue();
                ItemStack[] ex = ing.getItems();
                Ingredient rIng = (Ingredient) call(o.recipe, "getIngredient");
                ItemStack[] rex = rIng == null || rIng.isEmpty() ? ex : rIng.getItems();
                if (sb.length() > 0) sb.append("; ");
                sb.append(o.type).append(" knapping needs ").append(n).append(" or more of ");
                for (int i = 0; i < Math.min(3, rex.length); i++) sb.append(i > 0 ? " or " : "").append(Inv.id(rex[i].getItem()));
                if (rex.length > 3) sb.append(" (or similar)");
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        return sb.toString();
    }

    /**
     * Knaps the item like a player: holds the input, opens the knapping grid, removes the pieces the pattern does not
     * use and takes the result. Runs on the server thread, in one go.
     */
    static String knap(ServerPlayer p, Item target, int count) {
        List<KnapOption> opts = knapRecipes(p, target);
        if (opts.isEmpty()) return "Failed: no knapping recipe makes " + Inv.id(target) + ". Check get_recipes or about_item for how it is made.";
        int made = 0, rounds = 0;
        String err = null;
        Item before = null;
        while (made < count && rounds++ < 64) {
            KnapOption use = null;
            int slot = -1;
            for (KnapOption o : opts) {
                slot = inputSlot(p, o.recipe);
                if (slot >= 0) {
                    use = o;
                    break;
                }
            }
            if (use == null) {
                if (made > 0) break;
                return "Failed: nothing to knap " + Inv.id(target) + " from. " + inputsNote(p, opts)
                        + (opts.stream().anyMatch(o -> o.type.contains("clay"))
                                ? ". Dig clay blocks (#tfc:clay_grass or tfc:clay/..., near water) with a shovel, each gives clay balls."
                                : ". Pick up loose rocks from the ground (mine block #tfc:loose_rocks).");
            }
            Inv.select(p, slot);
            ItemStack held = p.getMainHandItem();
            before = held.getItem();
            p.closeContainer();
            p.gameMode.useItem(p, p.serverLevel(), held, InteractionHand.MAIN_HAND);
            AbstractContainerMenu m = p.containerMenu;
            if (m == null || m == p.inventoryMenu || !m.getClass().getSimpleName().contains("Knapping")) {
                err = "using " + Inv.id(before) + " did not open a knapping grid (TFC needs at least the amount above in one stack)";
                break;
            }
            try {
                Object want = call(use.recipe, "getPattern");
                Object grid = call(m, "getPattern");
                int gw = ((Number) call(grid, "getWidth")).intValue(), gh = ((Number) call(grid, "getHeight")).intValue();
                boolean[] keep = solve(want, gw, gh);
                if (keep == null) {
                    err = "could not fit the " + Inv.id(target) + " pattern into the grid";
                    p.closeContainer();
                    break;
                }
                for (int i = 0; i < keep.length; i++) if (!keep[i]) call(m, "onButtonPress", i, null);
                ItemStack out = m.getSlot(0).getItem();
                if (out.isEmpty() || out.getItem() != target) {
                    err = "the grid made " + (out.isEmpty() ? "nothing" : Inv.id(out.getItem())) + " instead";
                    p.closeContainer();
                    break;
                }
                int had = Inv.count(p, s -> s.getItem() == target);
                m.clicked(0, 0, ClickType.QUICK_MOVE, p);
                if (!m.getCarried().isEmpty()) {
                    Inv.give(p, m.getCarried().copy());
                    m.setCarried(ItemStack.EMPTY);
                }
                int got = Inv.count(p, s -> s.getItem() == target) - had;
                if (got <= 0) {
                    ItemStack left = m.getSlot(0).getItem();
                    if (!left.isEmpty()) {
                        m.clicked(0, 0, ClickType.PICKUP, p);
                        if (!m.getCarried().isEmpty()) {
                            Inv.give(p, m.getCarried().copy());
                            m.setCarried(ItemStack.EMPTY);
                        }
                        got = Inv.count(p, s -> s.getItem() == target) - had;
                    }
                }
                p.closeContainer();
                if (got <= 0) {
                    err = "the result could not be taken out (inventory full?)";
                    break;
                }
                made += got;
                p.swing(InteractionHand.MAIN_HAND, true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                p.closeContainer();
                err = "knapping failed inside TFC (" + e + ")";
                break;
            }
        }
        if (made == 0) return "Failed: " + (err == null ? "made nothing" : err) + ".";
        return "Knapped " + made + " " + Inv.id(target) + (before != null ? " from " + Inv.id(before) : "") + (err != null ? " (stopped: " + err + ")" : "")
                + (made < count && err == null ? " (ran out of material for more)" : "") + ".";
    }

    /**
     * Cells to keep in the grid so the recipe pattern matches: tries every offset, with the space around it either
     * cleared or kept, and checks with TFC's own matcher. Null when nothing fits.
     */
    private static boolean[] solve(Object want, int gw, int gh) throws ReflectiveOperationException {
        int w = ((Number) call(want, "getWidth")).intValue(), h = ((Number) call(want, "getHeight")).intValue();
        Class<?> kp = want.getClass();
        var ctor = kp.getConstructor(int.class, int.class, boolean.class);
        for (int pass = 0; pass < 2; pass++) {
            boolean outside = pass == 1;
            for (int oy = 0; oy <= gh - h; oy++) {
                for (int ox = 0; ox <= gw - w; ox++) {
                    boolean[] keep = new boolean[gw * gh];
                    Object cand = ctor.newInstance(gw, gh, false);
                    for (int y = 0; y < gh; y++) {
                        for (int x = 0; x < gw; x++) {
                            int lx = x - ox, ly = y - oy;
                            boolean v = lx >= 0 && ly >= 0 && lx < w && ly < h ? (boolean) call(want, "get", lx, ly) : outside;
                            keep[y * gw + x] = v;
                            call(cand, "set", y * gw + x, v);
                        }
                    }
                    if ((boolean) call(cand, "matches", want)) return keep;
                }
            }
        }
        return null;
    }

    // Drinking

    /** Fresh water within reach that the bot looks at, by TFC's own drink rules. */
    static boolean drinkOnce(ServerPlayer p) {
        try {
            Class<?> d = Class.forName("net.dries007.tfc.util.Drinkable");
            Method m = d.getMethod("attemptDrink", net.minecraft.world.level.Level.class, net.minecraft.world.entity.player.Player.class, boolean.class);
            Object r = m.invoke(null, p.level(), p, true);
            return r instanceof net.minecraft.world.InteractionResult ir && ir.consumesAction();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    static boolean freshWater(FluidState f) {
        if (f.isEmpty() || !f.isSource()) return false;
        String id = BuiltInRegistries.FLUID.getKey(f.getType()).toString();
        return id.equals("minecraft:water") || id.contains("spring_water");
    }

    /** Walks to fresh water and drinks until thirst is full (or until salt water is all there is). */
    static final class Drink extends Action {
        private BlockPos water;
        private int sips, phase, lastSip = -100, misses;
        private String blocked = "";

        Drink() {
            super("drink");
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            if (water == null) {
                List<BlockPos> l = Actions.findBlocks(p, s -> freshWater(s.getFluidState()) && s.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock, 48, 40, null);
                for (BlockPos c : l) {
                    if (!lvl.getBlockState(c.above()).isAir()) continue;
                    water = c;
                    break;
                }
                if (water == null) {
                    fail("no fresh water source with open air above it within 48 blocks (salt water from the sea makes you thirstier). explore with looking_for minecraft:water to find a lake or river");
                    return;
                }
                b.nav.go(PathSearch.reach(new World(lvl), water, 2.8), true);
                status = "walking to water at " + Actions.fmt(water);
                return;
            }
            if (phase == 0) {
                if (Body.eyeDist(p, water) > 3.2) {
                    Nav.St st = b.nav.tick(p);
                    if (st == Nav.St.FAILED) fail("could not reach the water at " + Actions.fmt(water) + " (" + b.nav.error + ")");
                    else if (st != Nav.St.ARRIVED) return;
                    if (Body.eyeDist(p, water) > 4.4) {
                        fail("could not get close enough to the water at " + Actions.fmt(water));
                        return;
                    }
                }
                b.nav.stop(p);
                phase = 1;
            }
            // TFC allows one sip every 10 ticks.
            if (ticks - lastSip < 12) return;
            lastSip = ticks;
            float t = thirst(p);
            if (t >= 99 || sips > 40) {
                ok("drank " + sips + " sips of water near " + Actions.fmt(water) + ", thirst now " + Math.round(Math.max(t, 0)) + "/100");
                return;
            }
            // Aim at the surface of any open water source in reach; plants on the shore can block one line of sight.
            boolean drank = false;
            BlockPos eye = BlockPos.containing(p.getEyePosition());
            for (BlockPos c : BlockPos.betweenClosed(eye.offset(-4, -4, -4), eye.offset(4, 1, 4))) {
                if (!freshWater(lvl.getFluidState(c)) || !lvl.getFluidState(c.above()).isEmpty()) continue;
                Vec3 aim = new Vec3(c.getX() + 0.5, c.getY() + 0.8, c.getZ() + 0.5);
                if (aim.distanceTo(p.getEyePosition()) > 4.3) continue;
                Body.lookAt(p, aim);
                if (drinkOnce(p)) {
                    drank = true;
                    break;
                }
                var hit = lvl.clip(new net.minecraft.world.level.ClipContext(p.getEyePosition(), aim, net.minecraft.world.level.ClipContext.Block.OUTLINE,
                        net.minecraft.world.level.ClipContext.Fluid.SOURCE_ONLY, p));
                if (hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) blocked = Inv.id(lvl.getBlockState(hit.getBlockPos()).getBlock());
            }
            if (drank) {
                sips++;
                misses = 0;
                status = "drinking, thirst " + Math.round(t) + "/100";
                return;
            }
            if (++misses >= 3) {
                if (sips > 0) ok("drank " + sips + " sips, thirst " + Math.round(t) + "/100");
                else fail("could not drink at " + Actions.fmt(water) + (blocked.isEmpty() ? "" : ", my view of the water is blocked by " + blocked)
                        + ". Stand right at the edge of open water and try again");
            }
        }
    }

    // Firepit

    /**
     * Makes a firepit like the Field Guide says: one log, three sticks and up to five kindling thrown on one spot,
     * then the firestarter held on it until it catches. Crafts the firestarter from two sticks when missing.
     */
    static final class Firepit extends Action {
        private BlockPos spot;
        private final List<ItemEntity> thrown = new ArrayList<>();
        private int tries, useStart = -1000;
        private String note = "";

        Firepit() {
            super("firepit");
        }

        @Override
        boolean interruptible() {
            return false;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            if (spot == null) {
                if (Inv.find(p, FIRESTARTER) < 0) {
                    Item fs = item("tfc:firestarter");
                    if (fs == null || BotCompat.craft(p, fs, 1, false).made() == 0) {
                        fail("I have no firestarter and could not craft one (it takes 2 sticks)");
                        return;
                    }
                    note += " Crafted a firestarter.";
                }
                if (Inv.count(p, LOG) < 1 || Inv.count(p, STICK) < 3) {
                    fail("a firepit needs 1 log and 3 sticks thrown on one spot (I have " + Inv.count(p, LOG) + " logs, " + Inv.count(p, STICK)
                            + " sticks). Sticks: mine tfc:groundcover/stick or leaves; logs need an axe");
                    return;
                }
                spot = Actions.freeSpot(p);
                if (spot == null) {
                    fail("no free spot on solid ground next to me");
                    return;
                }
                throwOn(p, LOG, 1);
                throwOn(p, STICK, 3);
                int k = Math.min(5, Inv.count(p, KINDLING));
                if (k > 0) throwOn(p, KINDLING, k);
                status = "lighting a firepit at " + Actions.fmt(spot);
                return;
            }
            if (isFirepit(lvl.getBlockState(spot))) {
                ok("made a firepit at " + Actions.fmt(spot) + " after " + tries + " tries." + note
                        + " Use it with use_block to open it, add logs as fuel; it cooks food and heats items.");
                return;
            }
            if (!p.isUsingItem() || ticks - useStart > 200) {
                if (tries >= 12) {
                    fail("the firepit at " + Actions.fmt(spot) + " did not catch after " + tries + " tries. Add kindling (straw) for a better chance");
                    return;
                }
                if (!Inv.hold(p, FIRESTARTER)) {
                    fail("I have no firestarter in hand anymore (" + Inv.count(p, FIRESTARTER) + " in the inventory; it breaks after some uses), craft another from 2 sticks");
                    return;
                }
                p.releaseUsingItem();
                Body.useOn(p, spot.below(), Direction.UP, false);
                useStart = ticks;
                tries++;
            }
            Body.lookAt(p, new Vec3(spot.getX() + 0.5, spot.getY() + 0.02, spot.getZ() + 0.5));
        }

        private void throwOn(ServerPlayer p, Predicate<ItemStack> f, int n) {
            for (ItemStack s : Inv.take(p, f, n)) {
                ItemEntity e = new ItemEntity(p.serverLevel(), spot.getX() + 0.5, spot.getY() + 0.05, spot.getZ() + 0.5, s);
                e.setDeltaMovement(Vec3.ZERO);
                e.setPickUpDelay(20 * 60);
                p.serverLevel().addFreshEntity(e);
                thrown.add(e);
            }
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            super.cleanup(b, p);
            p.releaseUsingItem();
            for (ItemEntity e : thrown) if (e.isAlive()) e.setPickUpDelay(0);
        }
    }

    // Placing items on the ground and the pit kiln

    /**
     * Same as TFC's "place item" key (V) on the floor of {@code pos}: makes it a placed item block if it is air and
     * inserts the held item into quarter {@code slot} (0..3). Calls TFC directly, so no line of sight is needed.
     */
    static boolean placeHeldItem(ServerPlayer p, BlockPos pos, int slot) {
        try {
            ServerLevel lvl = p.serverLevel();
            ItemStack held = p.getMainHandItem();
            if (held.isEmpty()) return false;
            boolean created = false;
            if (lvl.getBlockState(pos).isAir()) {
                var block = net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(ResourceLocation.tryParse("tfc:placed_item"));
                Class<?> pib = Class.forName("net.dries007.tfc.common.blocks.devices.PlacedItemBlock");
                BlockState st = (BlockState) pib.getMethod("updateStateValues", net.minecraft.world.level.LevelAccessor.class, BlockPos.class, BlockState.class)
                        .invoke(null, lvl, pos.below(), block.defaultBlockState()); // TFC wants the supporting block
                if ((boolean) pib.getMethod("isEmpty", BlockState.class).invoke(null, st)) {
                    com.kxinha.claudecompanion.ClaudeCompanion.LOG.info("placeHeldItem: no support at {}", pos);
                    return false;
                }
                lvl.setBlock(pos, st, 3);
                created = true;
            }
            var be = lvl.getBlockEntity(pos);
            if (be == null || !be.getClass().getSimpleName().equals("PlacedItemBlockEntity")) {
                com.kxinha.claudecompanion.ClaudeCompanion.LOG.info("placeHeldItem: block entity {} at {}", be, pos);
                return false;
            }
            int before = held.getCount();
            be.getClass().getMethod("insertItem", net.minecraft.world.entity.player.Player.class, ItemStack.class, int.class).invoke(be, p, held, slot);
            boolean ok = p.getMainHandItem().getCount() < before || p.getMainHandItem().isEmpty();
            if (!ok && created) lvl.removeBlock(pos, false); // nothing went in, leave no empty placed item block
            return ok;
        } catch (ReflectiveOperationException | RuntimeException e) {
            com.kxinha.claudecompanion.ClaudeCompanion.LOG.info("placeHeldItem failed", e);
            return false;
        }
    }

    /** TFC's StartFireEvent, what a firestarter, flint and steel or torch fires on the block it is used on. */
    static boolean startFire(ServerPlayer p, BlockPos pos, Direction face, ItemStack with) {
        try {
            Class<?> c = Class.forName("net.dries007.tfc.util.events.StartFireEvent");
            return (boolean) c.getMethod("startFire", net.minecraft.world.level.Level.class, BlockPos.class, BlockState.class, Direction.class,
                    net.minecraft.world.entity.player.Player.class, ItemStack.class).invoke(null, p.serverLevel(), pos, p.serverLevel().getBlockState(pos), face, p, with);
        } catch (ReflectiveOperationException | RuntimeException e) {
            com.kxinha.claudecompanion.ClaudeCompanion.LOG.info("startFire failed", e);
            return false;
        }
    }

    static boolean pitKilnValid(ServerLevel lvl, BlockPos pos) {
        try {
            Class<?> c = Class.forName("net.dries007.tfc.common.blockentities.PitKilnBlockEntity");
            return (boolean) c.getMethod("isValid", net.minecraft.world.level.Level.class, BlockPos.class).invoke(null, lvl, pos);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /** Pit kiln stage 0..16, 17 is lit (TFC PitKilnBlock.STAGE / LIT), or -1 when it is no pit kiln. */
    static int kilnStage(BlockState s) {
        if (!Inv.id(s.getBlock()).equals("tfc:pit_kiln")) return -1;
        for (var prop : s.getProperties()) if (prop.getName().equals("stage")) return (Integer) s.getValue(prop);
        return -1;
    }

    static final Predicate<ItemStack> SHARP = s -> !s.isEmpty() && (tag("tfc:sharp_tools").test(s) || tag("tfc:knives").test(s)
            || Inv.id(s.getItem()).endsWith("_knife") || Inv.id(s.getItem()).endsWith("_scythe"));

    /** Grass plants that drop straw when cut with a sharp tool (not grass soil blocks). */
    static boolean strawGrass(BlockState s) {
        String id = Inv.id(s.getBlock());
        return id.contains("grass") && !id.startsWith("tfc:grass/") && !id.contains("grass_block") && !id.contains("path") && !id.contains("seagrass")
                && s.getDestroySpeed(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO) == 0;
    }

    static final Predicate<ItemStack> STRAW = s -> !s.isEmpty() && (Inv.id(s.getItem()).endsWith(":straw") || tag("tfc:pit_kiln_straw").test(s));
    static final Predicate<ItemStack> KILN_LOG = s -> tag("tfc:pit_kiln_logs").test(s) || LOG.test(s);
    static final Predicate<ItemStack> UNFIRED = s -> !s.isEmpty() && Inv.id(s.getItem()).contains("unfired");

    /**
     * Fires up to four unfired clay items like the Field Guide says: a 1x1 hole in the ground, the items placed in it,
     * 8 straw, 8 logs, then fire on top. Burns for about 8 in game hours.
     */
    static final class PitKiln extends Action {
        private final Predicate<ItemStack> what;
        private BlockPos hole;
        private int phase, placed, straw, logs, tries, useStart = -1;
        private String skipped = "";

        PitKiln(Predicate<ItemStack> what) {
            super("pit_kiln");
            this.what = what;
        }

        @Override
        boolean interruptible() {
            return false;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            switch (phase) {
                case 0 -> {
                    int items = Inv.count(p, what);
                    if (items == 0) {
                        fail("nothing unfired to put in the kiln (knap clay into a jug, vessel or mold first)");
                        return;
                    }
                    if (Inv.count(p, STRAW) < 8 || Inv.count(p, KILN_LOG) < 8) {
                        fail("a pit kiln takes 8 straw and 8 logs (I have " + Inv.count(p, STRAW) + " straw, " + Inv.count(p, KILN_LOG)
                                + " logs). Straw: carry a knife and mine #tfc:replaceable_plants");
                        return;
                    }
                    if (Inv.find(p, FIRESTARTER) < 0) {
                        Item fs = item("tfc:firestarter");
                        if (fs == null || BotCompat.craft(p, fs, 1, false).made() == 0) {
                            fail("no firestarter and could not craft one (2 sticks)");
                            return;
                        }
                    }
                    if (hole == null) {
                        hole = findHole(p);
                        if (hole == null) {
                            fail("no spot within 8 blocks where a 1x1 hole has solid ground on all four sides and below. Go to flat dirt, sand or stone");
                            return;
                        }
                        if (Body.eyeDist(p, hole) > 3.5) b.nav.go(PathSearch.reach(new World(lvl), hole, 2.5), true);
                    }
                    if (Body.eyeDist(p, hole) > 3.5) {
                        status = "walking to a pit kiln spot at " + Actions.fmt(hole);
                        Nav.St nst = b.nav.tick(p);
                        if (nst == Nav.St.FAILED) fail("could not reach the pit kiln spot at " + Actions.fmt(hole) + " (" + b.nav.error + ")");
                        else if (nst == Nav.St.ARRIVED && Body.eyeDist(p, hole) > 4.5) fail("could not get close to the pit kiln spot at " + Actions.fmt(hole));
                        if (nst != Nav.St.ARRIVED || Body.eyeDist(p, hole) > 4.5) return;
                    }
                    b.nav.stop(p);
                    if (p.blockPosition().equals(hole.above()) || p.blockPosition().equals(hole)) {
                        fail("I am standing on the pit kiln spot at " + Actions.fmt(hole) + ", step aside and try again");
                        return;
                    }
                    if (!lvl.getBlockState(hole).isAir()) {
                        Body.lookAt(p, Vec3.atCenterOf(hole));
                        p.gameMode.destroyBlock(hole);
                        p.swing(InteractionHand.MAIN_HAND, true);
                    }
                    phase = 1;
                    status = "digging a pit kiln hole at " + Actions.fmt(hole);
                }
                case 1 -> {
                    // Up to four items, one per quarter of the hole floor.
                    java.util.Set<Item> refused = new java.util.HashSet<>();
                    Body.lookAt(p, Vec3.atCenterOf(hole));
                    while (placed < 4) {
                        Predicate<ItemStack> next = what.and(st -> !refused.contains(st.getItem()));
                        if (Inv.count(p, next) == 0 || !Inv.hold(p, next)) break;
                        Item it = p.getMainHandItem().getItem();
                        if (placeHeldItem(p, hole, placed)) placed++;
                        else refused.add(it);
                    }
                    if (!refused.isEmpty()) skipped = refused.stream().map(Inv::id).collect(java.util.stream.Collectors.joining(", "));
                    if (placed == 0) {
                        fail("TFC would not place " + (skipped.isEmpty() ? "the items" : skipped) + " in the pit kiln hole at " + Actions.fmt(hole)
                                + (skipped.contains("large_vessel") ? " (a large vessel is a block: place it in the hole with place_block, then add straw)" : ""));
                        return;
                    }
                    phase = 2;
                    status = "covering the kiln with straw";
                }
                case 2 -> {
                    // TFC: straw while the stage is below 7 (the first one turns the placed items into the kiln), logs until 15.
                    int st = kilnStage(lvl.getBlockState(hole));
                    if (st >= 15) {
                        phase = 3;
                        tries = 0;
                        return;
                    }
                    boolean wantStraw = st < 7;
                    Predicate<ItemStack> next = wantStraw ? STRAW : KILN_LOG;
                    if (!Inv.hold(p, next)) {
                        fail("ran out of " + (wantStraw ? "straw" : "logs") + " for the kiln at " + Actions.fmt(hole) + " (stage " + st + " of 15)");
                        return;
                    }
                    int had = Inv.count(p, next);
                    var res = Body.useOn(p, hole, Direction.UP, false);
                    if (Inv.count(p, next) >= had && kilnStage(lvl.getBlockState(hole)) == st) {
                        com.kxinha.claudecompanion.ClaudeCompanion.LOG.info("pit kiln: {} with {} gave {} at stage {}", hole, p.getMainHandItem(), res, st);
                        if (++tries > 6) fail("the kiln at " + Actions.fmt(hole) + " does not take " + (wantStraw ? "straw" : "logs") + " (stage " + st + ")");
                        return;
                    }
                    if (wantStraw) straw++;
                    else logs++;
                    tries = 0;
                    status = "pit kiln stage " + Math.max(st + 1, 0) + "/15";
                }
                case 3 -> {
                    BlockState s = lvl.getBlockState(hole);
                    if (kilnStage(s) == 17 || Inv.id(s.getBlock()).equals("tfc:pit_kiln") && s.getProperties().stream().anyMatch(pr -> pr.getName().equals("lit") && (Boolean) s.getValue(pr))) {
                        p.releaseUsingItem();
                        ok("pit kiln lit at " + Actions.fmt(hole) + " with " + placed + " items" + (skipped.isEmpty() ? "" : " (TFC refused " + skipped + ")") + ". It burns for about 8 in game hours (7 real minutes); "
                                + "then use_block on it with item \"none\" (empty hand) to take the fired items, one per click. Do something else meanwhile");
                        return;
                    }
                    if (!Inv.hold(p, FIRESTARTER)) {
                        fail("no firestarter left to light the kiln at " + Actions.fmt(hole));
                        return;
                    }
                    Body.lookAt(p, new Vec3(hole.getX() + 0.5, hole.getY() + 1.0, hole.getZ() + 0.5));
                    if (useStart < 0) useStart = ticks;
                    if (ticks % 5 == 0) p.swing(InteractionHand.MAIN_HAND, true);
                    if (ticks - useStart < 40) return; // drilling with the firestarter, like a player holding it
                    // Same as the end of a successful firestarter use, without its line of sight to the top face.
                    boolean lit = startFire(p, hole, Direction.UP, p.getMainHandItem());
                    if (lit) {
                        BotCompat.wearHeld(p);
                        ok("pit kiln lit at " + Actions.fmt(hole) + " with " + placed + " items" + (skipped.isEmpty() ? "" : " (TFC refused " + skipped + ")")
                                + ". It burns for about 8 in game hours (7 real minutes); then use_block on it with item \"none\" (empty hand) to take the fired items, one per click. Do something else meanwhile");
                        return;
                    }
                    useStart = ticks;
                    if (!lit && ++tries > 3) {
                        fail("the kiln at " + Actions.fmt(hole) + " would not light (is it covered with 8 logs and is there air above it?)");
                    }
                }
                default -> fail("bad state");
            }
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            super.cleanup(b, p);
            p.releaseUsingItem();
        }

        /** The nearest ground block within 8 blocks that, dug out, is a valid pit kiln hole: solid on four sides and below, open above. */
        private static BlockPos findHole(ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            BlockPos f = p.blockPosition();
            BlockPos best = null;
            double bestD = Double.MAX_VALUE;
            for (BlockPos c : BlockPos.betweenClosed(f.offset(-8, -3, -8), f.offset(8, 1, 8))) {
                if (c.equals(f.below()) || c.equals(f)) continue;
                BlockState s = lvl.getBlockState(c);
                if (!lvl.getBlockState(c.above()).isAir() || !lvl.getBlockState(c.above(2)).isAir()) continue;
                boolean dug = s.isAir();
                if (!dug && (!s.isFaceSturdy(lvl, c, Direction.UP) || s.getDestroySpeed(lvl, c) < 0 || s.getDestroySpeed(lvl, c) > 2 || s.hasBlockEntity())) continue;
                if (!lvl.getBlockState(c.below()).isFaceSturdy(lvl, c.below(), Direction.UP)) continue;
                boolean walls = true;
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    BlockPos n = c.relative(d);
                    if (!lvl.getBlockState(n).isFaceSturdy(lvl, n, d.getOpposite())) walls = false;
                }
                if (!walls) continue;
                double d = c.distSqr(f) + (dug ? 0 : 1);
                if (d < bestD) {
                    bestD = d;
                    best = c.immutable();
                }
            }
            return best;
        }
    }

    // Firepit cooking, through the firepit's own item handler (TFC FirepitBlockEntity slots)

    static final int FP_FUEL_CONSUME = 0, FP_FUEL_INPUT = 3, FP_INPUT = 4, FP_OUT_1 = 5, FP_OUT_2 = 6;

    /** The firepit block entity's ItemStackHandler, or null. */
    static Object firepitInventory(net.minecraft.world.level.block.entity.BlockEntity be) {
        if (be == null || !be.getClass().getSimpleName().contains("Firepit")) return null;
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass()) {
            try {
                var fld = c.getDeclaredField("inventory");
                fld.setAccessible(true);
                return fld.get(be);
            } catch (NoSuchFieldException e) {
                // keep looking up
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    static ItemStack slot(Object inv, int i) {
        try {
            return call(inv, "getStackInSlot", i) instanceof ItemStack st ? st : ItemStack.EMPTY;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return ItemStack.EMPTY;
        }
    }

    /** Inserts and returns what did not fit. */
    static ItemStack insert(Object inv, int i, ItemStack st) {
        try {
            return (ItemStack) inv.getClass().getMethod("insertItem", int.class, ItemStack.class, boolean.class).invoke(inv, i, st, false);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return st;
        }
    }

    static ItemStack extract(Object inv, int i) {
        try {
            return (ItemStack) inv.getClass().getMethod("extractItem", int.class, int.class, boolean.class).invoke(inv, i, 64, false);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return ItemStack.EMPTY;
        }
    }

    static boolean lit(BlockState s) {
        for (var prop : s.getProperties()) if (prop.getName().equals("lit")) return (Boolean) s.getValue(prop);
        return false;
    }

    static final Predicate<ItemStack> RAW_FOOD = s -> {
        if (s.isEmpty()) return false;
        String id = Inv.id(s.getItem());
        return isRawId(id) && hunger(s) != null && !rotten(s);
    };

    private static final java.util.Map<String, Boolean> RAW_IDS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Raw food: "raw" in the id, dough, or a TFC food that has a cooked_ twin (tfc:food/pork and tfc:food/cooked_pork). */
    static boolean isRawId(String id) {
        return RAW_IDS.computeIfAbsent(id, k -> {
            if (k.contains("/raw_") || k.contains(":raw_") || k.contains("/food/raw") || k.contains("dough")) return true;
            int slash = k.lastIndexOf('/');
            if (slash < 0 || k.substring(slash + 1).startsWith("cooked_")) return false;
            return item(k.substring(0, slash + 1) + "cooked_" + k.substring(slash + 1)) != null;
        });
    }

    /** Cooks items one at a time on a firepit: walks to it, feeds fuel, lights it with the firestarter and collects the output. */
    static final class Cook extends Action {
        private final Predicate<ItemStack> what;
        private final int want;
        private BlockPos fire;
        private boolean walking;
        private int done, waitTicks, lightTicks = -1, lightTries;
        private final java.util.Map<String, Integer> got = new java.util.LinkedHashMap<>();

        Cook(Predicate<ItemStack> what, int want) {
            super("cook");
            this.what = what;
            this.want = want;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            if (fire == null) {
                if (Inv.count(p, what) == 0) {
                    fail("nothing to cook (raw meat, fish, dough or other raw food)");
                    return;
                }
                BlockPos f = p.blockPosition();
                double bd = Double.MAX_VALUE;
                for (BlockPos c : BlockPos.betweenClosed(f.offset(-24, -6, -24), f.offset(24, 6, 24))) {
                    if (Inv.id(lvl.getBlockState(c).getBlock()).equals("tfc:firepit") && c.distSqr(f) < bd) {
                        bd = c.distSqr(f);
                        fire = c.immutable();
                    }
                }
                if (fire == null) {
                    fail("no firepit within 24 blocks: build one with the firepit tool first");
                    return;
                }
                if (Body.eyeDist(p, fire) > 4) {
                    b.nav.go(PathSearch.reach(new World(lvl), fire, 3.0), true);
                    walking = true;
                }
                status = "going to the firepit at " + Actions.fmt(fire);
                return;
            }
            if (walking) {
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) {
                    fail("could not reach the firepit at " + Actions.fmt(fire) + " (" + b.nav.error + ")");
                    return;
                }
                if (st != Nav.St.ARRIVED && Body.eyeDist(p, fire) > 4) return;
                b.nav.stop(p);
                walking = false;
            }
            BlockState bs = lvl.getBlockState(fire);
            Object inv = firepitInventory(lvl.getBlockEntity(fire));
            if (inv == null) {
                fail("the firepit at " + Actions.fmt(fire) + " is gone (a grill or pot on it? those are not supported yet)");
                return;
            }
            Body.lookAt(p, Vec3.atCenterOf(fire));
            if (ticks % 10 != 0) return;
            // Collect what is cooked.
            for (int i : new int[] {FP_OUT_1, FP_OUT_2}) {
                ItemStack out = extract(inv, i);
                if (out.isEmpty()) continue;
                got.merge(Inv.id(out.getItem()), out.getCount(), Integer::sum);
                done += out.getCount();
                Inv.give(p, out);
                waitTicks = 0;
            }
            ItemStack in = slot(inv, FP_INPUT);
            if (in.isEmpty()) {
                if (done >= want || Inv.count(p, what) == 0) {
                    ok("cooked " + (got.isEmpty() ? "nothing" : got.entrySet().stream().map(e -> e.getValue() + " " + e.getKey())
                            .collect(java.util.stream.Collectors.joining(", "))) + " on the firepit at " + Actions.fmt(fire)
                            + (done < want ? " (ran out of raw food)" : "") + ". Eat with the eat tool; cooked food still rots, a vessel or jug slows it");
                    return;
                }
                int s = Inv.find(p, what);
                ItemStack one = p.getInventory().getItem(s).copy();
                one.setCount(1);
                ItemStack left = insert(inv, FP_INPUT, one);
                if (!left.isEmpty()) {
                    fail("the firepit does not take " + Inv.id(one.getItem()) + " (nothing to cook it into)");
                    return;
                }
                p.getInventory().getItem(s).shrink(1);
                waitTicks = 0;
                status = "cooking " + Inv.id(one.getItem()) + " (" + done + "/" + want + " done)";
            } else if ((waitTicks += 10) > 2400) {
                Inv.give(p, extract(inv, FP_INPUT));
                fail("waited 2 minutes and " + Inv.id(in.getItem()) + " did not cook; the fire may be too weak, add logs");
                return;
            }
            // Fuel: keep at least one piece waiting.
            boolean fuel = false;
            for (int i = FP_FUEL_CONSUME; i <= FP_FUEL_INPUT; i++) fuel |= !slot(inv, i).isEmpty();
            if (!fuel) {
                int s = Inv.find(p, LOG.or(STICK));
                if (s < 0) {
                    fail("the firepit needs fuel and I have no logs or sticks");
                    return;
                }
                ItemStack one = p.getInventory().getItem(s).copy();
                one.setCount(1);
                if (insert(inv, FP_FUEL_INPUT, one).isEmpty()) p.getInventory().getItem(s).shrink(1);
                else if (Inv.find(p, LOG) >= 0 && LOG.test(p.getInventory().getItem(Inv.find(p, LOG)))) {
                    ItemStack log = p.getInventory().getItem(Inv.find(p, LOG)).copy();
                    log.setCount(1);
                    if (insert(inv, FP_FUEL_INPUT, log).isEmpty()) p.getInventory().getItem(Inv.find(p, LOG)).shrink(1);
                }
            }
            if (!lit(bs)) {
                if (!Inv.hold(p, FIRESTARTER)) {
                    Item fs = item("tfc:firestarter");
                    if (fs == null || BotCompat.craft(p, fs, 1, false).made() == 0 || !Inv.hold(p, FIRESTARTER)) {
                        fail("the firepit is out and I have no firestarter (craft tfc:firestarter from 2 sticks)");
                        return;
                    }
                }
                p.swing(InteractionHand.MAIN_HAND, true);
                if (lightTicks < 0) lightTicks = ticks;
                if (ticks - lightTicks >= 40) {
                    lightTicks = -1;
                    if (startFire(p, fire, Direction.UP, p.getMainHandItem())) BotCompat.wearHeld(p);
                    else if (++lightTries > 3) fail("could not relight the firepit at " + Actions.fmt(fire));
                }
                status = "relighting the firepit";
            }
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            super.cleanup(b, p);
            b.nav.stop(p);
        }
    }

    static boolean isFirepit(BlockState s) {
        String id = Inv.id(s.getBlock());
        return id.equals("tfc:firepit") || id.equals("tfc:grill") || id.equals("tfc:pot");
    }

    /** Short rules for the prompt, only when TFC is loaded. */
    static String promptRules() {
        return """

                TerraFirmaCraft rules (this world runs TerraFirmaCraft, or TerraFirmaGreg on top of it; forget vanilla habits):
                You cannot punch trees for logs and there is no vanilla crafting table at first. The start is the Stone Age: \
                pick up loose rocks and sticks lying on the ground (mine block #tfc:loose_rocks and tfc:groundcover/stick, by hand, it is instant), \
                then knap the rocks into tool heads with the knap tool (two or more rocks in one stack: axe head, knife blade, shovel head, hoe head, javelin head, hammer head) \
                and craft each head with a stick into the tool. A stone axe cuts logs; a knife cuts grass for straw. \
                Water: you get thirsty, use the drink tool at a lake or river (never sea water). Food spoils over time, eat fresh things first. \
                Fire: the firepit tool lights a firepit from 1 log, 3 sticks and straw; it cooks food and makes torches from sticks. \
                Clay knapping (5 clay) makes molds, jugs and vessels that are fired in a pit kiln. \
                Ores show up as small ore pieces on the surface; prospect before digging. \
                Read the quest book with get_quests and the Field Guide with read_guide (book tfc:field_guide or tfg:field_guide) whenever unsure, \
                they explain every step of this pack. The status line shows thirst.
                """;
    }

    /** The next Stone Age step for the status hints, from what the bot carries. Null once past it (the quest book leads then). */
    static String nextStep(ServerPlayer p, boolean firepitKnown) {
        int rocks = 0, sticks = 0, logs = 0, straw = 0, clay = 0;
        boolean axe = false, knife = false, heads = false, vessel = false, ore = false;
        var inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            String id = Inv.id(s.getItem());
            if (id.startsWith("tfc:rock/loose/")) rocks += s.getCount();
            if (STICK.test(s)) sticks += s.getCount();
            if (LOG.test(s)) logs += s.getCount();
            if (id.endsWith("straw")) straw += s.getCount();
            if (id.equals("minecraft:clay_ball")) clay += s.getCount();
            if (id.contains("_head") && (id.contains("stone") || id.contains("flint"))) heads = true;
            if (s.getItem() instanceof net.minecraft.world.item.AxeItem || id.endsWith("_axe") && !id.contains("pickaxe")) axe = true;
            if (id.contains("knife") && !id.contains("head")) knife = true;
            if (id.contains("vessel") || id.contains("jug")) vessel = true;
            if (id.contains("small_") || id.contains("/small/") || id.contains("ore") && !id.contains("core")) ore = true;
        }
        if (heads && sticks > 0) return "craft your stone tool heads with sticks into tools (craft the tool id, for example gtceu:stone_axe or gtceu:stone_knife)";
        if (!axe || !knife) {
            if (rocks >= 2) return "knap " + (!axe ? "a stone axe head" : "a stone knife head") + " with the knap tool, then craft it with a stick"
                    + (sticks == 0 ? " (break leaves by hand for sticks, or pick up tfc:groundcover/stick)" : "");
            return "pick up loose rocks from the ground (mine #tfc:loose_rocks, 6 or more) and sticks (break leaves by hand)";
        }
        if (logs < 2) return "cut a tree with your stone axe (mine #minecraft:logs, 4 or more)";
        if (!firepitKnown) return "make a firepit with the firepit tool (1 log, 3 sticks, straw helps)";
        if (straw < 8) return "cut grass for straw: carry a knife and mine #tfc:replaceable_plants (grasses like bluegrass give straw, 8 or more)";
        if (!vessel) return clay >= 5 ? "knap clay into a jug or a small vessel (knap tool), then fire it in a pit kiln"
                : "find clay (dig near rivers and lakes, clay indicator plants show it) for pottery, 5 clay per knap";
        if (!ore) return "look for small ore pieces lying on the surface (native copper, malachite, tetrahedrite); they show which ore is below";
        return null;
    }
}
