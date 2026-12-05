package com.kxinha.claudecompanion.bot;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import net.minecraft.world.inventory.Slot;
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
            // Public methods of a package private class (TFC's VesselCapability) are only callable through a public type.
            if (!java.lang.reflect.Modifier.isPublic(m.getDeclaringClass().getModifiers())) m = publicVersion(o.getClass(), m);
            return m.invoke(o, args);
        }
        throw new NoSuchMethodException(o.getClass().getName() + "." + name);
    }

    private static Method publicVersion(Class<?> c, Method m) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            if (java.lang.reflect.Modifier.isPublic(k.getModifiers())) {
                try {
                    return k.getMethod(m.getName(), m.getParameterTypes());
                } catch (NoSuchMethodException e) {
                    // not here
                }
            }
            for (Class<?> i : k.getInterfaces()) {
                Method x = publicVersion(i, m);
                if (x != m) return x;
            }
        }
        if (m.trySetAccessible()) return m;
        return m;
    }

    // Item details: heat and liquid metal

    private static Method heatGet, moldGet;
    private static boolean itemInfoBroken;

    /**
     * " (Molten: 144 mB Copper, 1100°C, can work)" for hot items, molds and vessels, or "" for anything plain.
     * Molds and vessels use TFC's own tooltip text, which also says what a vessel's ores will alloy into.
     */
    static String itemInfo(ItemStack s) {
        if (s.isEmpty() || itemInfoBroken || !loaded()) return "";
        StringBuilder sb = new StringBuilder();
        try {
            if (heatGet == null) {
                heatGet = Class.forName("net.dries007.tfc.common.capabilities.heat.HeatCapability").getMethod("get", ItemStack.class);
                moldGet = Class.forName("net.dries007.tfc.common.capabilities.MoldLike").getMethod("get", ItemStack.class);
            }
            Object mold = moldGet.invoke(null, s);
            if (mold != null) {
                List<net.minecraft.network.chat.Component> lines = new ArrayList<>();
                try {
                    call(mold, "addTooltipInfo", s, lines);
                } catch (NoSuchMethodException e) {
                    // molds without tooltip text: fluid below
                }
                for (var c : lines) {
                    String t = c.getString().trim();
                    if (!t.isEmpty()) sb.append(sb.length() > 0 ? "; " : "").append(t);
                }
                if (sb.length() == 0) {
                    Object fs = call(mold, "getFluidInTank", 0);
                    int mb = (Integer) call(fs, "getAmount");
                    if (mb > 0) sb.append(mb).append(" mB ").append(BuiltInRegistries.FLUID.getKey((net.minecraft.world.level.material.Fluid) call(fs, "getFluid")))
                            .append((Boolean) call(mold, "isMolten") ? " molten" : " solid");
                }
            }
            Object heat = heatGet.invoke(null, s);
            if (heat != null) {
                float t = (Float) call(heat, "getTemperature");
                if (t >= 1) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(Math.round(t)).append("°C");
                    // Only metals have working and welding temperatures; pottery and tools report 0 and would always "can weld".
                    if ((Float) call(heat, "getWeldingTemperature") > 0 && (Boolean) call(heat, "canWeld")) sb.append(", can weld");
                    else if ((Float) call(heat, "getWorkingTemperature") > 0 && (Boolean) call(heat, "canWork")) sb.append(", can work");
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            itemInfoBroken = true;
            com.kxinha.claudecompanion.ClaudeCompanion.LOG.warn("TFC item info unavailable: {}", e.toString());
        }
        String out = sb.toString().replace('\n', ' ');
        if (out.length() > 200) out = out.substring(0, 200) + "...";
        return out.isEmpty() ? "" : " (" + out + ")";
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

    /** An unlit pit kiln within reach that still wants straw or logs. */
    static BlockPos unfinishedKiln(ServerPlayer p) {
        BlockPos me = p.blockPosition(), best = null;
        for (BlockPos q : BlockPos.betweenClosed(me.offset(-4, -3, -4), me.offset(4, 3, 4))) {
            int st = kilnStage(p.serverLevel().getBlockState(q));
            if (st < 0 || st >= 15 || Body.eyeDist(p, q) > 4.5) continue;
            if (best == null || q.distSqr(me) < best.distSqr(me)) best = q.immutable();
        }
        return best;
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
    // Straw is in some log tags of the pack, so it is ruled out here or the kiln gets straw where it wants logs.
    static final Predicate<ItemStack> KILN_LOG = s -> (tag("tfc:pit_kiln_logs").test(s) || LOG.test(s)) && !STRAW.test(s);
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
        private boolean resume;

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
                    if (hole == null) {
                        // A kiln left half built (out of straw or logs, or interrupted) is finished instead of starting over.
                        hole = unfinishedKiln(p);
                        resume = hole != null;
                    }
                    int items = resume ? 1 : Inv.count(p, what);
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
                    if (resume) {
                        phase = 2;
                        status = "finishing the pit kiln at " + Actions.fmt(hole);
                        return;
                    }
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
                        ok("pit kiln lit at " + Actions.fmt(hole) + (resume ? " (finished the half built one there)" : " with " + placed + " items") + (skipped.isEmpty() ? "" : " (TFC refused " + skipped + ")") + ". It burns for about 8 in game hours (7 real minutes); "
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
                        ok("pit kiln lit at " + Actions.fmt(hole) + (resume ? " (finished the half built one there)" : " with " + placed + " items") + (skipped.isEmpty() ? "" : " (TFC refused " + skipped + ")")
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
        return beInventory(be, "Firepit");
    }

    /** The ItemStackHandler of a TFC InventoryBlockEntity whose class name contains kind, or null. */
    static Object beInventory(net.minecraft.world.level.block.entity.BlockEntity be, String kind) {
        if (be == null || !be.getClass().getSimpleName().contains(kind)) return null;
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
            return (ItemStack) call(inv, "insertItem", i, st, false);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return st;
        }
    }

    static ItemStack extract(Object inv, int i) {
        try {
            return (ItemStack) call(inv, "extractItem", i, 64, false);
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

    // Casting: molten vessel into molds

    private static Method heatTemp;

    static float temperature(ItemStack s) {
        if (s.isEmpty() || !loaded()) return 0;
        try {
            if (heatTemp == null) heatTemp = Class.forName("net.dries007.tfc.common.capabilities.heat.HeatCapability").getMethod("getTemperature", ItemStack.class);
            return (Float) heatTemp.invoke(null, s);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return 0;
        }
    }

    /**
     * TFG's HotOrNot throws items above 500°C out of the inventory unless tongs are in the offhand, and they land in
     * whatever fire is near. Called once a second: puts tongs in the offhand while it carries something hot, and keeps
     * them there when the offhand is free anyway, since a kiln or forge hands out hot items before the next check.
     */
    static void autoTongs(ServerPlayer p) {
        if (!loaded() || TONGS.test(p.getOffhandItem())) return;
        boolean hot = p.getOffhandItem().isEmpty();
        for (int i = 0; i < 36 && !hot; i++) hot = temperature(p.getInventory().getItem(i)) >= 300;
        if (!hot) return;
        int t = Inv.find(p, TONGS);
        if (t < 0 && p.getOffhandItem().isEmpty()) return;
        if (t < 0) {
            // The last tongs broke (TFG wooden tongs last 25 uses): make new ones from a knife and 2 sticks if I can
            Item tg = item("tfchotornot:tongs/wood");
            if (tg == null || BotCompat.craft(p, tg, 1, false).made() == 0 || (t = Inv.find(p, TONGS)) < 0) return;
        }
        ItemStack off = p.getOffhandItem().copy();
        p.setItemInHand(InteractionHand.OFF_HAND, p.getInventory().getItem(t).copy());
        p.getInventory().setItem(t, off);
    }

    private static Method vesselGet;

    /** TFC MoldLike capability of a mold or vessel, or null. */
    static Object moldLike(ItemStack s) {
        if (s.isEmpty() || !loaded()) return null;
        try {
            if (moldGet == null) moldGet = Class.forName("net.dries007.tfc.common.capabilities.MoldLike").getMethod("get", ItemStack.class);
            return moldGet.invoke(null, s);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    static boolean isVessel(ItemStack s) {
        if (s.isEmpty() || !loaded()) return false;
        try {
            if (vesselGet == null) vesselGet = Class.forName("net.dries007.tfc.common.capabilities.VesselLike").getMethod("get", ItemStack.class);
            return vesselGet.invoke(null, s) != null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    static boolean molten(ItemStack s) {
        Object m = moldLike(s);
        try {
            return m != null && (Boolean) call(m, "isMolten");
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /** Fluid id inside a mold or vessel ("" when empty or unknown). */
    static String fluidId(ItemStack s) {
        Object m = moldLike(s);
        if (m == null) return "";
        try {
            Object fl = call(m, "getFluidInTank", 0);
            return fl == null || (Boolean) call(fl, "isEmpty") ? "" : String.valueOf(BuiltInRegistries.FLUID.getKey((net.minecraft.world.level.material.Fluid) call(fl, "getFluid")));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "";
        }
    }

    /** {mB inside, capacity} of a mold or vessel, or null. */
    static int[] fill(ItemStack s) {
        Object m = moldLike(s);
        if (m == null) return null;
        try {
            return new int[] {(Integer) call(call(m, "getFluidInTank", 0), "getAmount"), (Integer) call(m, "getTankCapacity", 0)};
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Takes the metal out of every full, solid mold with the 2x2 crafting grid of the inventory, like a player putting the
     * mold in the grid (TFC's casting recipe gives the item and usually the mold back).
     */
    /** Metal id and mB that one of this item melts into, by TFC's heating recipe, or null. */
    static Object[] meltsTo(ItemStack s) {
        if (s.isEmpty()) return null;
        try {
            Object r = Class.forName("net.dries007.tfc.common.recipes.HeatingRecipe").getMethod("getRecipe", ItemStack.class).invoke(null, s.copyWithCount(1));
            if (r == null) return null;
            Object fl = call(r, "getDisplayOutputFluid");
            if (fl == null || (Boolean) call(fl, "isEmpty")) return null;
            Object metal = Class.forName("net.dries007.tfc.util.Metal").getMethod("get", net.minecraft.world.level.material.Fluid.class).invoke(null, call(fl, "getFluid"));
            if (metal == null) return null;
            return new Object[] {call(metal, "getId").toString(), call(fl, "getAmount")};
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** TFC alloy recipes: result metal id to {metal id: {min, max}}. */
    static Map<String, Map<String, double[]>> alloys(ServerLevel lvl) {
        Map<String, Map<String, double[]>> out = new java.util.TreeMap<>();
        try {
            for (Object o : lvl.getRecipeManager().getRecipes()) {
                // 1.21 wraps recipes in a RecipeHolder
                Object r = o instanceof Recipe<?> ? o : call(o, "value");
                if (!r.getClass().getName().equals("net.dries007.tfc.common.recipes.AlloyRecipe")) continue;
                String res = call(call(r, "getResult"), "getId").toString();
                Map<String, double[]> parts = new java.util.LinkedHashMap<>();
                for (var e : ((Map<?, ?>) call(r, "getRanges")).entrySet()) {
                    String id = call(e.getKey(), "id").toString();
                    parts.put(id, new double[] {(Double) call(e.getValue(), "min"), (Double) call(e.getValue(), "max")});
                }
                out.put(res, parts);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            com.kxinha.claudecompanion.ClaudeCompanion.LOG.info("alloy recipes", e);
        }
        return out;
    }

    /**
     * Fills the held small vessel with the right count of each ore (or ingot, nugget) so it melts into the asked alloy,
     * by TFC's own alloy ranges and each item's melt amount. Items already in the vessel count too.
     */
    static String alloy(ServerPlayer p, String want, int ingots) {
        ServerLevel lvl = p.serverLevel();
        Map<String, Map<String, double[]>> all = alloys(lvl);
        String key = want.toLowerCase(Locale.ROOT).replace(' ', '_');
        String result = null;
        for (String r : all.keySet()) if (r.equals(key) || r.endsWith(":" + key)) result = r;
        Map<String, double[]> ranges;
        if (result == null) {
            if (key.isEmpty() || key.equals("list")) {
                StringBuilder sb = new StringBuilder("TFC alloys (metal: share ranges):");
                all.forEach((r, m) -> {
                    sb.append("\n").append(r).append(":");
                    m.forEach((k, v) -> sb.append(" ").append(k).append(" ").append(Math.round(v[0] * 100)).append("-").append(Math.round(v[1] * 100)).append("%"));
                });
                return sb.toString();
            }
            // A plain metal (copper): every piece must melt into it
            result = key.contains(":") ? key : "tfc:" + key;
            ranges = Map.of(result, new double[] {1, 1});
        } else ranges = all.get(result);
        Object o = Screens.openItem(p, Tfc::isVessel);
        AbstractContainerMenu m = Screens.open(p);
        if (m == null) return o instanceof String str ? str : "Failed: could not open a small vessel (need an empty fired tfc:ceramic/vessel)";
        try {
            // Vessel slots and what is already in them
            List<Slot> vs = new ArrayList<>();
            Map<String, Integer> have = new HashMap<>();
            for (Slot sl : m.slots) {
                if (Screens.playerSlot(p, sl)) continue;
                vs.add(sl);
                Object[] mt = meltsTo(sl.getItem());
                if (sl.getItem().isEmpty()) continue;
                if (mt == null || !ranges.containsKey((String) mt[0])) {
                    p.closeContainer();
                    return "Failed: the vessel already holds " + sl.getItem().getCount() + " " + Inv.id(sl.getItem().getItem()) + " which does not belong in " + result + ". Take it out first (screen open with the vessel, take)";
                }
                have.merge((String) mt[0], (Integer) mt[1] * sl.getItem().getCount(), Integer::sum);
            }
            // Item kinds I carry that melt into a part of the alloy
            List<String> kinds = new ArrayList<>();
            Map<String, Integer> avail = new HashMap<>(), per = new HashMap<>();
            Map<String, String> metalOf = new HashMap<>();
            Map<String, ItemStack> sample = new HashMap<>();
            for (int i = 0; i < 36; i++) {
                ItemStack x = p.getInventory().getItem(i);
                Object[] mt = meltsTo(x);
                if (mt == null || !ranges.containsKey((String) mt[0]) || isVessel(x) || moldLike(x) != null) continue;
                String id = Inv.id(x.getItem());
                // Raw metal only, never melt finished tool parts or sheets
                if (!id.matches(".*(ore|nugget|ingot|dust|raw|crushed|powder).*") || id.contains("double") || id.contains("mold")) continue;
                if (!avail.containsKey(id)) {
                    kinds.add(id);
                    per.put(id, (Integer) mt[1]);
                    metalOf.put(id, (String) mt[0]);
                    sample.put(id, x);
                }
                avail.merge(id, x.getCount(), Integer::sum);
            }
            int freeSlots = 0;
            for (Slot sl : vs) if (sl.getItem().isEmpty()) freeSlots++;
            // Biggest melt per piece first, at most one kind per free slot
            kinds.sort((a, b) -> avail.get(b) * per.get(b) - avail.get(a) * per.get(a));
            if (kinds.size() > freeSlots) kinds = new ArrayList<>(kinds.subList(0, freeSlots));
            int cap = 3024;
            try {
                Object cfg = Class.forName("net.dries007.tfc.config.TFCConfig").getField("SERVER").get(null);
                Object v = cfg.getClass().getField("smallVesselCapacity").get(cfg);
                cap = (Integer) v.getClass().getMethod("get").invoke(v);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
            int haveMb = have.values().stream().mapToInt(Integer::intValue).sum();
            int goal = ingots > 0 ? Math.min(cap, ingots * 144) : cap;
            int n = kinds.size();
            int[] max = new int[n], best = null, cur = new int[n];
            for (int i = 0; i < n; i++) {
                int lim = vs.get(0).getMaxStackSize(sample.get(kinds.get(i)));
                max[i] = Math.min(Math.min(avail.get(kinds.get(i)), lim), Math.max(0, (goal - haveMb) / per.get(kinds.get(i)) + 1));
            }
            double[] bestScore = {-1};
            int[][] bestRef = {null};
            final List<String> kk = kinds;
            final Map<String, double[]> rg = ranges;
            java.util.function.IntConsumer[] rec = new java.util.function.IntConsumer[1];
            rec[0] = i -> {
                if (i == n) {
                    Map<String, Integer> mb = new HashMap<>(have);
                    int total = haveMb;
                    for (int j = 0; j < n; j++) {
                        int add = cur[j] * per.get(kk.get(j));
                        mb.merge(metalOf.get(kk.get(j)), add, Integer::sum);
                        total += add;
                    }
                    if (total <= 0 || total > goal) return;
                    double off = 0;
                    for (var e : rg.entrySet()) {
                        double share = mb.getOrDefault(e.getKey(), 0) / (double) total;
                        double lo = e.getValue()[0], hi = e.getValue()[1];
                        if (share < lo - 1e-9 || share > hi + 1e-9) return;
                        off += Math.abs(share - (lo + hi) / 2);
                    }
                    // Most whole ingots first, then the safest mix (furthest from the range edges)
                    double score = (total / 144) * 1000.0 + total / 1000.0 - off;
                    if (score > bestScore[0]) {
                        bestScore[0] = score;
                        bestRef[0] = cur.clone();
                    }
                    return;
                }
                for (int c = 0; c <= max[i]; c++) {
                    cur[i] = c;
                    rec[0].accept(i + 1);
                }
                cur[i] = 0;
            };
            rec[0].accept(0);
            best = bestRef[0];
            StringBuilder need = new StringBuilder();
            rg.forEach((k, v) -> need.append(" ").append(k).append(" ").append(Math.round(v[0] * 100)).append("-").append(Math.round(v[1] * 100)).append("%"));
            StringBuilder carry = new StringBuilder();
            for (String k : kinds) carry.append(" ").append(avail.get(k)).append(" ").append(k).append(" (").append(per.get(k)).append(" mB ").append(metalOf.get(k)).append(" each)");
            if (best == null) {
                p.closeContainer();
                return "Failed: no mix of what I carry makes " + result + " (it needs" + need + "). I carry:" + (carry.length() == 0 ? " nothing that melts into it" : carry)
                        + ". Get more of the missing metal's ore.";
            }
            StringBuilder done = new StringBuilder();
            int total = haveMb;
            for (int j = 0; j < n; j++) {
                if (best[j] == 0) continue;
                String id = kinds.get(j);
                Slot free = null;
                for (Slot sl : vs) if (sl.getItem().isEmpty()) {
                    free = sl;
                    break;
                }
                if (free == null) break;
                String r = Screens.put(p, m, free.index, x -> Inv.id(x.getItem()).equals(id), best[j]);
                if (r.startsWith("Failed")) {
                    p.closeContainer();
                    return r + " (while filling the vessel for " + result + ")";
                }
                done.append(", ").append(best[j]).append(" ").append(id);
                total += best[j] * per.get(id);
            }
            p.closeContainer();
            return "Filled the vessel for " + result + done.substring(Math.min(1, done.length())) + (haveMb > 0 ? " (plus " + haveMb + " mB already inside)" : "")
                    + ". It melts into about " + total + " mB = " + total / 144 + " ingot(s) worth (needs" + need + "). "
                    + "Next: put the vessel in a pit kiln (pit_kiln item tfc:ceramic/vessel) or heat it in a charcoal forge until molten, then cast.";
        } catch (RuntimeException e) {
            p.closeContainer();
            return "Failed: " + e;
        }
    }

    static String extractMolds(ServerPlayer p) {
        AbstractContainerMenu m = p.inventoryMenu;
        if (Screens.open(p) != null) p.closeContainer();
        List<String> got = new ArrayList<>(), skipped = new ArrayList<>();
        for (int guard = 0; guard < 36; guard++) {
            ItemStack mold = null;
            for (int i = 0; i < 36 && mold == null; i++) {
                ItemStack x = p.getInventory().getItem(i);
                int[] f = isVessel(x) ? null : fill(x);
                if (f == null || f[0] == 0) continue;
                if (f[0] < f[1] || molten(x)) {
                    String why = Inv.id(x.getItem()) + itemInfo(x);
                    if (!skipped.contains(why)) skipped.add(why);
                    continue;
                }
                mold = x;
            }
            if (mold == null) break;
            ItemStack target = mold;
            String r = Screens.put(p, m, 1, x -> x == target, 1, x -> true);
            if (r.startsWith("Failed")) {
                skipped.add(Inv.id(target.getItem()) + " (" + r.substring(8) + ")");
                break;
            }
            BotCompat.fillCraftResult(p, m);
            ItemStack res = m.slots.get(0).getItem();
            if (res.isEmpty()) {
                skipped.add(Inv.id(target.getItem()) + itemInfo(m.slots.get(1).getItem()) + " (no casting recipe gave anything)");
                Screens.take(p, m, 1);
                break;
            }
            got.add(res.getCount() + " " + Inv.id(res.getItem()));
            Screens.take(p, m, 0);
            for (int i = 1; i <= 4; i++) if (!m.slots.get(i).getItem().isEmpty()) Screens.take(p, m, i);
        }
        m.broadcastChanges();
        if (got.isEmpty()) return "Failed: no full, solid mold to empty" + (skipped.isEmpty() ? "" : ". Not ready: " + String.join("; ", skipped)
                + ". A mold that is not full stays a mold; melt more of the same metal and cast into it again, or wait until it is Solid");
        return "Took out " + String.join(", ", got) + (skipped.isEmpty() ? "" : ". Left as they are: " + String.join("; ", skipped)) + ".";
    }

    static final Predicate<ItemStack> TONGS = s -> !s.isEmpty() && (Inv.id(s.getItem()).contains("tongs") || Inv.id(s.getItem()).contains("potholder") || Inv.id(s.getItem()).contains("mitten"));
    /** TFC only gives a single mold its fluid capability, so a stack of molds counts as empty ones. */
    static final Predicate<ItemStack> EMPTY_MOLD = s -> {
        if (s.isEmpty() || isVessel(s) || Inv.id(s.getItem()).contains("unfired")) return false;
        int[] f = fill(s);
        return f != null ? f[0] == 0 : s.getCount() > 1 && Inv.id(s.getItem()).contains("mold");
    };
    /** Empty or partly filled: TFC tops a mold up with the same metal. */
    static final Predicate<ItemStack> OPEN_MOLD = s -> {
        if (EMPTY_MOLD.test(s)) return true;
        int[] f = isVessel(s) ? null : fill(s);
        return f != null && f[0] < f[1] && !Inv.id(s.getItem()).contains("unfired");
    };

    /**
     * Pours a molten vessel into empty fired molds through TFC's casting screen, one mold at a time, waiting until each
     * is full or the vessel cools. Tongs in the offhand (HotOrNot) when it has some.
     */
    static final class Cast extends Action {
        private final Predicate<ItemStack> molds;
        private final int max;
        private int done, wait, phase;
        private final List<String> report = new ArrayList<>();
        private final java.util.Set<ItemStack> refused = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        private int lastFill = -1;

        private String metal = "";
        private BlockPos forge;
        private int forgeSlot = -1, heatT;

        private Predicate<ItemStack> usable() {
            // A partly filled mold only takes more of the same metal
            return molds.and(OPEN_MOLD).and(x -> !refused.contains(x)).and(x -> EMPTY_MOLD.test(x) || metal.isEmpty() || fluidId(x).equals(metal));
        }

        @Override
        boolean watched() {
            return forgeSlot < 0;
        }

        Cast(Predicate<ItemStack> molds, int max) {
            super("cast");
            this.molds = molds;
            this.max = max;
        }

        @Override
        boolean interruptible() {
            return false;
        }

        @Override
        void cleanup(Bot b, ServerPlayer p) {
            if (Screens.open(p) != null) p.closeContainer();
        }

        private void finish(ServerPlayer p, String why) {
            if (Screens.open(p) != null) p.closeContainer();
            int vi = Inv.find(p, Tfc::isVessel);
            String left = vi < 0 ? "" : " Vessel now: " + Inv.id(p.getInventory().getItem(vi).getItem()) + itemInfo(p.getInventory().getItem(vi)) + ".";
            if (done == 0) fail(why + "." + left);
            else ok("cast " + done + " mold(s): " + String.join("; ", report) + ". " + why + "." + left
                    + (TONGS.test(p.getOffhandItem()) ? "" : " I have no tongs: TFG throws items above 500°C out of the inventory, craft tfchotornot:tongs/wood (2 sticks and a knife) before handling hot metal.")
                    + " Let the molds cool until Solid, then cast with extract true to take the metal out.");
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            switch (phase) {
                case 0 -> {
                    if (Inv.count(p, usable()) == 0) {
                        fail("no empty (or partly filled) fired mold. Knap clay into a mold (ingot, axe head, pickaxe head...) and fire it in a pit_kiln first");
                        return;
                    }
                    if (Inv.find(p, s -> isVessel(s) && molten(s)) < 0) {
                        int vi = Inv.find(p, Tfc::isVessel);
                        // Solid metal in the vessel (a pit kiln barely reaches bronze's melting point): melt it in a burning forge next to me
                        if (vi >= 0 && fill(p.getInventory().getItem(vi)) != null && fill(p.getInventory().getItem(vi))[0] > 0
                                && (forge = BuildForge.nearestForge(p, 6)) != null && heatLevel(p.serverLevel().getBlockState(forge)) > 0) {
                            Object fi = beInventory(p.serverLevel().getBlockEntity(forge), "CharcoalForge");
                            for (int sl = 5; sl <= 9 && fi != null; sl++) {
                                if (!slot(fi, sl).isEmpty()) continue;
                                autoTongs(p);
                                ItemStack back = insert(fi, sl, Inv.take(p, Tfc::isVessel, 1).get(0));
                                if (!back.isEmpty()) {
                                    Inv.give(p, back);
                                    break;
                                }
                                forgeSlot = sl;
                                heatT = 0;
                                phase = 5;
                                status = "melting the vessel in the forge at " + Actions.fmt(forge);
                                return;
                            }
                        }
                        vi = Inv.find(p, Tfc::isVessel);
                        fail(vi < 0 ? "no vessel. Fill a fired tfc:ceramic/vessel with ore (screen open with the vessel as item), then melt it in a pit_kiln"
                                : "the vessel is not molten" + itemInfo(p.getInventory().getItem(vi)) + ". Melt it in a pit_kiln (or a forge) first, then cast right after taking it out");
                        return;
                    }
                    autoTongs(p);
                    int mv = Inv.find(p, s -> isVessel(s) && molten(s));
                    metal = fluidId(p.getInventory().getItem(mv));
                    if (Inv.count(p, usable()) == 0) {
                        fail("no empty mold, and the partly filled ones hold another metal than " + metal);
                        return;
                    }
                    Object r = Screens.openItem(p, s -> isVessel(s) && molten(s));
                    if (r instanceof String str && str.startsWith("Failed")) {
                        fail(str.substring(8));
                        return;
                    }
                    phase = 1;
                }
                case 1 -> {
                    AbstractContainerMenu m = Screens.open(p);
                    if (m == null || m.slots.isEmpty()) {
                        finish(p, "the casting screen closed");
                        return;
                    }
                    var slot = m.slots.get(0);
                    if (slot.getItem().isEmpty()) {
                        if (done >= max || Inv.count(p, usable()) == 0) {
                            finish(p, done >= max ? "done" : "no more empty molds");
                            return;
                        }
                        if (!molten(p.getMainHandItem())) {
                            finish(p, "the vessel cooled down or ran empty");
                            return;
                        }
                        // Empty molds last, so half filled ones get finished first.
                        Predicate<ItemStack> pick = Inv.count(p, usable().and(EMPTY_MOLD.negate())) > 0 ? usable().and(EMPTY_MOLD.negate()) : usable();
                        String r = Screens.put(p, m, 0, pick, 1, x -> fill(x) != null);
                        lastFill = -1;
                        if (r.startsWith("Failed")) {
                            finish(p, "the casting slot did not take the mold (" + r.substring(8) + ")");
                            return;
                        }
                        wait = 0;
                        status = "pouring into mold " + (done + 1);
                        return;
                    }
                    int[] f = fill(slot.getItem());
                    boolean full = f != null && f[0] >= f[1];
                    if (f != null && wait % 40 == 39) {
                        if (f[0] == lastFill) {
                            // Another metal already in it, or the wrong mold for this metal: give it back and use another.
                            ItemStack back = slot.getItem();
                            refused.add(back);
                            Screens.take(p, m, 0);
                            for (int i = 0; i < 36; i++) if (BotCompat.sameStack(p.getInventory().getItem(i), back)) refused.add(p.getInventory().getItem(i));
                            wait = 0;
                            return;
                        }
                        lastFill = f[0];
                    }
                    if (!full && molten(p.getMainHandItem()) && ++wait < 400) {
                        if (f != null) status = "pouring " + f[0] + "/" + f[1] + " mB";
                        return;
                    }
                    String what = Inv.id(slot.getItem().getItem()) + itemInfo(slot.getItem());
                    Screens.take(p, m, 0);
                    report.add(what);
                    done++;
                    if (!full) {
                        finish(p, "the vessel ran out or cooled before the last mold was full");
                    }
                }
                case 5 -> {
                    Object fi = beInventory(p.serverLevel().getBlockEntity(forge), "CharcoalForge");
                    if (fi == null) {
                        fail("the forge at " + Actions.fmt(forge) + " is gone, and my vessel with it");
                        return;
                    }
                    ItemStack v = slot(fi, forgeSlot);
                    if (v.isEmpty()) {
                        fail("the vessel vanished from forge slot " + forgeSlot);
                        return;
                    }
                    // A little past molten so it does not freeze again while pouring
                    if (molten(v)) heatT = Math.max(heatT, 100000);
                    if (++heatT > 3000 && heatT < 100000) {
                        Inv.give(p, extract(fi, forgeSlot));
                        fail("the forge did not melt the vessel" + itemInfo(v) + " in 150 s (more charcoal? bellows?)");
                        return;
                    }
                    status = "melting the vessel in the forge" + itemInfo(v);
                    if (heatT < 100060) return;
                    autoTongs(p);
                    Inv.give(p, extract(fi, forgeSlot));
                    forgeSlot = -1;
                    phase = 0;
                }
                default -> { }
            }
        }
    }



    // Charcoal pit and charcoal forge

    static final Predicate<ItemStack> CHARCOAL = s -> !s.isEmpty() && Inv.id(s.getItem()).equals("minecraft:charcoal");
    static final Predicate<ItemStack> COVER = s -> !s.isEmpty() && s.getItem() instanceof net.minecraft.world.item.BlockItem bi
            && (Inv.id(bi).contains("dirt") || Inv.id(bi).contains("/grass/") || Inv.id(bi).contains("clay") && !Inv.id(bi).contains("ceramic"));

    static boolean insulation(BlockState s) {
        return s.is(TagKey.create(net.minecraft.core.registries.Registries.BLOCK, ResourceLocation.tryParse("tfc:forge_insulation")));
    }

    static final Predicate<ItemStack> INSULATION = s -> !s.isEmpty() && s.getItem() instanceof net.minecraft.world.item.BlockItem bi
            && insulation(bi.getBlock().defaultBlockState()) && !(bi.getBlock() instanceof net.minecraft.world.level.block.FallingBlock);

    /** A charcoal pile walled in by forge insulation below and on 4 sides: a forge waiting to be lit, not a pit to dig out. */
    static boolean forgeShell(ServerLevel lvl, BlockPos q) {
        if (!insulation(lvl.getBlockState(q.below()))) return false;
        for (Direction d : Direction.Plane.HORIZONTAL) if (!insulation(lvl.getBlockState(q.relative(d)))) return false;
        return true;
    }

    static int layers(BlockState s) {
        for (var prop : s.getProperties()) if (prop.getName().equals("layers")) return (Integer) s.getValue(prop);
        return 0;
    }

    /** Walking and firestarter lighting shared by the charcoal pit and the forge. */
    abstract static class Build extends Action {
        BlockPos spot;
        int phase, useStart = -1, tries;

        Build(String kind) {
            super(kind);
        }

        @Override
        boolean interruptible() {
            return false;
        }

        /** True once within reach of spot. */
        boolean walk(Bot b, ServerPlayer p) {
            if (Body.eyeDist(p, spot) <= 4.0) {
                b.nav.stop(p);
                return true;
            }
            if (b.nav.state() != Nav.St.WORKING) b.nav.go(PathSearch.reach(new World(p.serverLevel()), spot, 3.0), true);
            Nav.St st = b.nav.tick(p);
            if (st == Nav.St.FAILED) fail("could not reach " + Actions.fmt(spot) + " (" + b.nav.error + ")");
            return false;
        }

        /** Holds the firestarter 40 ticks like a player, then lights target. True when lit; fails itself after 4 tries. */
        boolean light(ServerPlayer p, BlockPos target, java.util.function.BooleanSupplier isLit) {
            if (isLit.getAsBoolean()) return true;
            if (!Inv.hold(p, FIRESTARTER)) {
                Item fs = item("tfc:firestarter");
                if (fs == null || BotCompat.craft(p, fs, 1, false).made() == 0 || !Inv.hold(p, FIRESTARTER)) {
                    fail("no firestarter (2 sticks) to light it");
                    return false;
                }
            }
            Body.lookAt(p, new Vec3(target.getX() + 0.5, target.getY() + 1.0, target.getZ() + 0.5));
            if (useStart < 0) useStart = ticks;
            if (ticks % 5 == 0) p.swing(InteractionHand.MAIN_HAND, true);
            if (ticks - useStart < 40) return false;
            useStart = ticks;
            if (startFire(p, target, Direction.UP, p.getMainHandItem())) BotCompat.wearHeld(p);
            if (isLit.getAsBoolean()) return true;
            if (++tries > 3) fail("it would not light at " + Actions.fmt(target));
            return false;
        }

        /** Breaks pos if needed and places an item matching what there. */
        String putBlock(ServerPlayer p, BlockPos pos, Predicate<ItemStack> what) {
            ServerLevel lvl = p.serverLevel();
            BlockState st = lvl.getBlockState(pos);
            if (!st.canBeReplaced()) {
                Body.lookAt(p, Vec3.atCenterOf(pos));
                int t = Inv.bestTool(p, st);
                if (t >= 0) Inv.select(p, t);
                p.gameMode.destroyBlock(pos);
                if (!lvl.getBlockState(pos).canBeReplaced()) return "could not clear " + Inv.id(st.getBlock()) + " at " + Actions.fmt(pos);
            }
            if (!Inv.hold(p, what)) return "ran out of blocks";
            String r = Body.place(p, pos);
            return r == null || r.isEmpty() || lvl.getBlockState(pos).getBlock() != net.minecraft.world.level.block.Blocks.AIR && !lvl.getBlockState(pos).canBeReplaced() ? null : r;
        }
    }

    /** A one log pile charcoal pit like the Field Guide: logs in a 1x1 hole, lit, covered with dirt. Charcoal after 18 in game hours. */
    static final class CharcoalPit extends Build {
        CharcoalPit() {
            super("charcoal_pit");
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            switch (phase) {
                case 0 -> {
                    if (spot == null) {
                        // A finished pit nearby is emptied first: each break takes one layer, one charcoal.
                        BlockPos me = p.blockPosition();
                        for (BlockPos q : BlockPos.betweenClosed(me.offset(-8, -4, -8), me.offset(8, 4, 8))) {
                            if (Inv.id(lvl.getBlockState(q).getBlock()).equals("tfc:charcoal_pile") && !forgeShell(lvl, q) && (spot == null || q.distSqr(me) < spot.distSqr(me))) spot = q.immutable();
                        }
                        if (spot != null) {
                            phase = 10;
                            status = "digging out the charcoal at " + Actions.fmt(spot);
                            return;
                        }
                        if (Inv.count(p, KILN_LOG) < 4) {
                            fail("a charcoal pit needs logs (4 to 16, more logs = more charcoal); I have " + Inv.count(p, KILN_LOG));
                            return;
                        }
                        if (Inv.count(p, COVER) == 0 && Inv.count(p, INSULATION) == 0) {
                            fail("I need a dirt block (or stone, cobble, bricks) to cover the pit; dig one up first");
                            return;
                        }
                        spot = PitKiln.findHole(p);
                        if (spot == null) {
                            fail("no spot within 8 blocks for a 1x1 hole with solid sides and floor. Go to flat ground");
                            return;
                        }
                    }
                    if (!walk(b, p)) return;
                    if (p.blockPosition().equals(spot.above()) || p.blockPosition().equals(spot)) {
                        fail("I am standing on the pit spot " + Actions.fmt(spot) + ", step aside and try again");
                        return;
                    }
                    if (!lvl.getBlockState(spot).isAir()) {
                        Body.lookAt(p, Vec3.atCenterOf(spot));
                        p.gameMode.destroyBlock(spot);
                    }
                    phase = 1;
                    status = "placing a log pile at " + Actions.fmt(spot);
                }
                case 1 -> {
                    if (!Inv.hold(p, KILN_LOG)) {
                        fail("ran out of logs");
                        return;
                    }
                    if (!Inv.id(lvl.getBlockState(spot).getBlock()).equals("tfc:log_pile")) {
                        Body.useOn(p, spot.below(), Direction.UP, true);
                        if (!Inv.id(lvl.getBlockState(spot).getBlock()).equals("tfc:log_pile")) {
                            if (++tries > 3) fail("TFC did not make a log pile at " + Actions.fmt(spot) + " (sneak right click with a log on the floor of the hole)");
                            return;
                        }
                    }
                    Object inv = beInventory(lvl.getBlockEntity(spot), "LogPile");
                    for (int i = 0; i < 4 && inv != null; i++) {
                        while (Inv.count(p, KILN_LOG) > 0) {
                            ItemStack one = Inv.take(p, KILN_LOG, 1).get(0);
                            ItemStack back = insert(inv, i, one);
                            if (!back.isEmpty()) {
                                Inv.give(p, back);
                                break;
                            }
                        }
                    }
                    tries = 0;
                    phase = 2;
                    status = "lighting the log pile";
                }
                case 2 -> {
                    if (!light(p, spot, () -> Inv.id(lvl.getBlockState(spot).getBlock()).contains("burning_log_pile"))) return;
                    phase = 3;
                }
                case 3 -> {
                    Predicate<ItemStack> cover = Inv.count(p, COVER) > 0 ? COVER : INSULATION;
                    String r = putBlock(p, spot.above(), cover);
                    if (r != null) {
                        fail("lit the pile at " + Actions.fmt(spot) + " but could not cover it (" + r + "). Cover the top with dirt NOW or the logs burn away");
                        return;
                    }
                    ok("charcoal pit burning at " + Actions.fmt(spot) + ", covered with " + Inv.id(lvl.getBlockState(spot.above()).getBlock())
                            + ". After about 18 in game hours (15 real minutes) it turns into a tfc:charcoal_pile: call charcoal_pit again near it to dig the charcoal out");
                }
                case 10 -> {
                    if (!walk(b, p)) return;
                    if (ticks % 4 != 0) return;
                    BlockPos top = spot.above();
                    BlockState ts = lvl.getBlockState(top);
                    if (!ts.isAir() && !Inv.id(ts.getBlock()).equals("tfc:charcoal_pile") && ts.getDestroySpeed(lvl, top) >= 0 && ts.getDestroySpeed(lvl, top) <= 2.5) {
                        Body.lookAt(p, Vec3.atCenterOf(top));
                        p.gameMode.destroyBlock(top);
                        return;
                    }
                    if (Inv.id(lvl.getBlockState(spot).getBlock()).equals("tfc:charcoal_pile")) {
                        if (++tries > 40) {
                            fail("could not dig the charcoal pile at " + Actions.fmt(spot));
                            return;
                        }
                        Body.lookAt(p, Vec3.atCenterOf(spot));
                        int t = Inv.bestTool(p, lvl.getBlockState(spot));
                        if (t >= 0) Inv.select(p, t);
                        p.gameMode.destroyBlock(spot);
                        return;
                    }
                    // pick up the drops
                    for (ItemEntity e : lvl.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(spot).inflate(3))) {
                        ItemStack st = e.getItem().copy();
                        Inv.give(p, st);
                        e.discard();
                    }
                    ok("dug out the charcoal pit at " + Actions.fmt(spot) + ", I now have " + Inv.count(p, CHARCOAL) + " charcoal");
                }
                default -> { }
            }
        }
    }

    /**
     * Builds and lights a charcoal forge like the Field Guide: a charcoal pile of 7 or 8 layers with forge insulation
     * (stone, cobble, bricks) below and on the four sides, air above with sky nearby. Reuses a forge within 16 blocks.
     */
    static final class BuildForge extends Build {
        private int fed;
        private final List<BlockPos> todo = new ArrayList<>();

        BuildForge() {
            super("forge");
        }

        static BlockPos nearestForge(ServerPlayer p, int r) {
            BlockPos me = p.blockPosition(), best = null;
            for (BlockPos q : BlockPos.betweenClosed(me.offset(-r, -4, -r), me.offset(r, 4, r))) {
                if (!Inv.id(p.serverLevel().getBlockState(q).getBlock()).equals("tfc:charcoal_forge")) continue;
                if (best == null || q.distSqr(me) < best.distSqr(me)) best = q.immutable();
            }
            return best;
        }

        private static int cost(ServerLevel lvl, BlockPos f) {
            if (!lvl.getBlockState(f).canBeReplaced() || !lvl.getBlockState(f.above()).isAir() || !lvl.canSeeSky(f.above())) return -1;
            int c = 0;
            List<BlockPos> ring = new ArrayList<>(List.of(f.below()));
            for (Direction d : Direction.Plane.HORIZONTAL) ring.add(f.relative(d));
            for (BlockPos q : ring) {
                BlockState s = lvl.getBlockState(q);
                if (insulation(s)) continue;
                if (s.hasBlockEntity() || s.getDestroySpeed(lvl, q) < 0 || s.getDestroySpeed(lvl, q) > 2.5) return -1;
                c++;
            }
            // The floor under the pile must be held up by something to place against
            if (!insulation(lvl.getBlockState(f.below())) && lvl.getBlockState(f.below(2)).canBeReplaced()) return -1;
            return c;
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            ServerLevel lvl = p.serverLevel();
            switch (phase) {
                case 0 -> {
                    if (spot == null) {
                        BlockPos old = nearestForge(p, 16);
                        if (old == null) {
                            // A forge built earlier but never lit
                            BlockPos me = p.blockPosition();
                            for (BlockPos q : BlockPos.betweenClosed(me.offset(-8, -3, -8), me.offset(8, 3, 8))) {
                                BlockState qs = lvl.getBlockState(q);
                                if (Inv.id(qs.getBlock()).equals("tfc:charcoal_pile") && forgeShell(lvl, q)) {
                                    old = q.immutable();
                                    spot = old;
                                    phase = layers(qs) >= 7 ? 3 : 2;
                                    status = "finishing the forge at " + Actions.fmt(spot);
                                    return;
                                }
                            }
                        }
                        if (old != null) {
                            spot = old;
                            phase = 3;
                            status = "going to the forge at " + Actions.fmt(spot);
                            return;
                        }
                        if (Inv.count(p, CHARCOAL) < 7) {
                            fail("a charcoal forge needs 7 or 8 charcoal for the pile (plus more as fuel); I have " + Inv.count(p, CHARCOAL)
                                    + ". Make charcoal with charcoal_pit");
                            return;
                        }
                        BlockPos me = p.blockPosition(), best = null;
                        int bc = 99;
                        for (BlockPos q : BlockPos.betweenClosed(me.offset(-6, -2, -6), me.offset(6, 2, 6))) {
                            if (q.equals(me) || q.equals(me.above())) continue;
                            int c = cost(lvl, q);
                            if (c < 0) continue;
                            c = c * 4 + (int) Math.sqrt(q.distSqr(me));
                            if (c < bc) {
                                bc = c;
                                best = q.immutable();
                            }
                        }
                        if (best == null) {
                            fail("no spot within 6 blocks for a forge (needs open sky above and diggable ground around)");
                            return;
                        }
                        spot = best;
                        if (!insulation(lvl.getBlockState(spot.below()))) todo.add(spot.below());
                        for (Direction d : Direction.Plane.HORIZONTAL) if (!insulation(lvl.getBlockState(spot.relative(d)))) todo.add(spot.relative(d));
                        if (Inv.count(p, INSULATION) < todo.size()) {
                            fail("the forge spot " + Actions.fmt(spot) + " needs " + todo.size() + " insulating blocks (raw stone, cobble or bricks, not sand or gravel) and I have "
                                    + Inv.count(p, INSULATION) + ". Get cobble: mine stone with a pickaxe, or craft 4 loose rocks of one kind into cobble");
                            return;
                        }
                    }
                    if (!walk(b, p)) return;
                    phase = 1;
                }
                case 1 -> {
                    if (!todo.isEmpty()) {
                        BlockPos q = todo.remove(0);
                        if (p.blockPosition().equals(q) || p.blockPosition().equals(q.above())) {
                            fail("I am standing where a forge wall goes (" + Actions.fmt(q) + "), step aside and try again");
                            return;
                        }
                        String r = putBlock(p, q, INSULATION);
                        if (r != null) fail("could not place the forge wall at " + Actions.fmt(q) + ": " + r);
                        return;
                    }
                    if (!lvl.getBlockState(spot).canBeReplaced() && !Inv.id(lvl.getBlockState(spot).getBlock()).equals("tfc:charcoal_pile")) p.gameMode.destroyBlock(spot);
                    phase = 2;
                    status = "piling charcoal";
                }
                case 2 -> {
                    BlockState here = lvl.getBlockState(spot);
                    if (layers(here) >= 7 && Inv.id(here.getBlock()).equals("tfc:charcoal_pile")) {
                        tries = 0;
                        phase = 3;
                        return;
                    }
                    if (!Inv.hold(p, CHARCOAL)) {
                        fail("ran out of charcoal at " + layers(here) + " of 7 layers");
                        return;
                    }
                    int before = Inv.count(p, CHARCOAL);
                    BlockPos target = Inv.id(here.getBlock()).equals("tfc:charcoal_pile") ? spot : spot.below();
                    Body.useOn(p, target, Direction.UP, ticks % 2 == 0);
                    if (Inv.count(p, CHARCOAL) == before && ++tries > 8) fail("TFC did not take charcoal onto the pile at " + Actions.fmt(spot) + " (" + layers(here) + " layers)");
                }
                case 3 -> {
                    if (!walk(b, p)) return;
                    // Lighting the 7 layer pile turns it into an unlit forge, TFC then needs fuel inside and a second light
                    boolean isForge = Inv.id(lvl.getBlockState(spot).getBlock()).equals("tfc:charcoal_forge");
                    Object inv = isForge ? beInventory(lvl.getBlockEntity(spot), "CharcoalForge") : null;
                    for (int i = 0; i <= 4 && inv != null; i++) {
                        if (!slot(inv, i).isEmpty() || Inv.count(p, CHARCOAL) == 0) continue;
                        ItemStack back = insert(inv, i, Inv.take(p, CHARCOAL, 1).get(0));
                        if (back.isEmpty()) fed++;
                        else Inv.give(p, back);
                    }
                    if (inv != null && heatLevel(lvl.getBlockState(spot)) == 0
                            && java.util.stream.IntStream.rangeClosed(0, 4).allMatch(i -> slot(inv, i).isEmpty())) {
                        fail("the forge at " + Actions.fmt(spot) + " has no fuel and I have no charcoal: make some with charcoal_pit");
                        return;
                    }
                    if (!light(p, spot, () -> Inv.id(lvl.getBlockState(spot).getBlock()).equals("tfc:charcoal_forge") && heatLevel(lvl.getBlockState(spot)) > 0)) return;
                    ok("charcoal forge burning at " + Actions.fmt(spot) + (fed > 0 ? ", added " + fed + " charcoal as fuel" : "")
                            + ". Heat metal there: screen open on it, put items in slots 5 to 9 (fuel is slots 0 to 4, keep it fed with charcoal), "
                            + "or just call smith next to it: smith heats the piece in this forge by itself");
                }
                default -> { }
            }
        }
    }

    static int heatLevel(BlockState s) {
        for (var prop : s.getProperties()) if (prop.getName().startsWith("heat")) return (Integer) s.getValue(prop);
        return 0;
    }

    /** {canWork, canWeld} for a metal piece by TFC's own heat rules. */
    static boolean[] workable(ItemStack s) {
        try {
            if (heatGet == null) heatGet = Class.forName("net.dries007.tfc.common.capabilities.heat.HeatCapability").getMethod("get", ItemStack.class);
            Object h = heatGet.invoke(null, s);
            if (h == null) return new boolean[] {false, false};
            return new boolean[] {(Boolean) call(h, "canWork"), (Boolean) call(h, "canWeld")};
        } catch (ReflectiveOperationException | RuntimeException e) {
            return new boolean[] {false, false};
        }
    }

    // Anvil smithing (TFC AnvilBlockEntity: chooseRecipe, work(player, step), weld(player))

    static final int ANVIL_MAIN = 0, ANVIL_SECOND = 1, ANVIL_HAMMER = 2, ANVIL_FLUX = 3;
    static final Predicate<ItemStack> HAMMER = s -> !s.isEmpty() && (tag("tfc:hammers").test(s) || tag("forge:tools/hammers").test(s) || Inv.id(s.getItem()).endsWith("_hammer"));
    static final Predicate<ItemStack> FLUX = s -> !s.isEmpty() && Inv.id(s.getItem()).endsWith("flux");

    static BlockPos nearestAnvil(ServerPlayer p, int r) {
        ServerLevel lvl = p.serverLevel();
        BlockPos me = p.blockPosition(), best = null;
        for (BlockPos q : BlockPos.betweenClosed(me.offset(-r, -4, -r), me.offset(r, 4, r))) {
            if (!Inv.id(lvl.getBlockState(q).getBlock()).contains("anvil")) continue;
            var be = lvl.getBlockEntity(q);
            if (be == null || !be.getClass().getSimpleName().contains("Anvil")) continue;
            if (best == null || q.distSqr(me) < best.distSqr(me)) best = q.immutable();
        }
        return best;
    }

    private static Object stepEnum(int ordinal) throws ReflectiveOperationException {
        return Class.forName("net.dries007.tfc.common.capabilities.forge.ForgeStep").getMethod("valueOf", int.class).invoke(null, ordinal);
    }

    /** The 8 forge steps with their work change, in TFC's enum order. */
    static int[] stepDeltas() throws ReflectiveOperationException {
        Object[] all = (Object[]) Class.forName("net.dries007.tfc.common.capabilities.forge.ForgeStep").getMethod("values").invoke(null);
        int[] d = new int[all.length];
        for (int i = 0; i < all.length; i++) d[i] = (Integer) call(all[i], "step");
        return d;
    }

    /** True when the three steps (oldest first) satisfy every rule, judged by TFC's own ForgeRule.matches. */
    static boolean rulesOk(Object[] rules, int[] last3) throws ReflectiveOperationException {
        Object steps = Class.forName("net.dries007.tfc.common.capabilities.forge.ForgeSteps").getConstructor().newInstance();
        for (int st : last3) call(steps, "addStep", stepEnum(st));
        for (Object r : rules) if (r != null && !(Boolean) call(r, "matches", steps)) return false;
        return true;
    }

    /**
     * Shortest step list from work to target whose last three satisfy the rules, never leaving 0..limit (outside the bar
     * the metal is ruined). Breadth first over work values for the free part, all 512 endings for the ruled part.
     */
    static List<Integer> planSteps(int work, int target, Object[] rules, int limit) throws ReflectiveOperationException {
        int[] d = stepDeltas();
        int n = d.length;
        // prev[v] = (from, step) for the shortest path from work to v
        int[] dist = new int[limit + 1], from = new int[limit + 1], via = new int[limit + 1];
        java.util.Arrays.fill(dist, -1);
        java.util.ArrayDeque<Integer> q = new java.util.ArrayDeque<>();
        if (work < 0 || work > limit) return null;
        dist[work] = 0;
        q.add(work);
        while (!q.isEmpty()) {
            int v = q.poll();
            for (int i = 0; i < n; i++) {
                int w = v + d[i];
                if (w < 0 || w > limit || dist[w] >= 0) continue;
                dist[w] = dist[v] + 1;
                from[w] = v;
                via[w] = i;
                q.add(w);
            }
        }
        List<Integer> best = null;
        for (int a = 0; a < n; a++) for (int b2 = 0; b2 < n; b2++) for (int c = 0; c < n; c++) {
            int start = target - d[a] - d[b2] - d[c];
            if (start < 0 || start > limit || dist[start] < 0) continue;
            int m1 = start + d[a], m2 = m1 + d[b2];
            if (m1 < 0 || m1 > limit || m2 < 0 || m2 > limit) continue;
            if (best != null && dist[start] + 3 >= best.size()) continue;
            if (!rulesOk(rules, new int[] {a, b2, c})) continue;
            List<Integer> path = new ArrayList<>();
            for (int v = start; v != work; v = from[v]) path.add(0, via[v]);
            path.add(a);
            path.add(b2);
            path.add(c);
            best = path;
        }
        return best;
    }

    static String slotTextOf(ItemStack s) {
        return s.isEmpty() ? "empty" : s.getCount() + " " + Inv.id(s.getItem());
    }

    static String stepName(int i) {
        String[] names = {"light hit", "medium hit", "hard hit", "draw", "punch", "bend", "upset", "shrink"};
        return i >= 0 && i < names.length ? names[i] : "step " + i;
    }

    /**
     * Works (or welds) metal on the nearest anvil: puts the hot piece and a hammer in, picks the anvil recipe whose
     * result matches the target, plans the exact steps from TFC's rules and work target, and hits until it is done.
     */
    static final class Smith extends Action {
        private final String target;
        private final Predicate<ItemStack> input;
        private final boolean weld;
        private BlockPos anvil;
        private boolean walking, placed, heated;
        private int reheats;
        private BlockPos forge;
        private final List<Integer> heating = new ArrayList<>();
        private int heatWait;
        private List<Integer> plan;
        private int next, waitT;
        private String recipeOut = "";
        private int count = 1;
        private final List<String> made = new ArrayList<>();

        Smith times(int c) {
            count = Math.max(1, c);
            return this;
        }

        private final List<ItemEntity> cooling = new ArrayList<>();
        private String finalMsg;
        private int coolT;

        /**
         * Finished hot pieces go on the ground by my feet: TFG throws anything above 500°C out of an inventory without tongs,
         * and wooden tongs wear out after 25 uses, so carrying a stack of hot double ingots loses them.
         */
        private void setAside(ServerPlayer p) {
            for (int i = 0; i < 36; i++) {
                ItemStack x = p.getInventory().getItem(i);
                if (x.isEmpty() || input.test(x) || temperature(x) < 400 || TONGS.test(x)) continue;
                ItemEntity e = new ItemEntity(p.serverLevel(), p.getX(), p.getY() + 0.1, p.getZ(), x.copy());
                e.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                e.setPickUpDelay(32767);
                p.serverLevel().addFreshEntity(e);
                cooling.add(e);
                p.getInventory().setItem(i, ItemStack.EMPTY);
            }
        }

        @Override
        boolean watched() {
            return finalMsg == null && (heated || heating.isEmpty());
        }

        /** Picks up the pieces that cooled; true when all are back. */
        private boolean collectCooled(ServerPlayer p, boolean force) {
            boolean all = true;
            for (ItemEntity e : cooling) {
                if (!e.isAlive()) continue;
                if (force || temperature(e.getItem()) < 400) {
                    if (force && temperature(e.getItem()) >= 400) {
                        e.setPickUpDelay(0);
                        continue;
                    }
                    Inv.give(p, e.getItem().copy());
                    e.discard();
                } else all = false;
            }
            return all;
        }

        /** One piece done: start the next one, or report all. */
        private void one(ServerPlayer p, String msg) {
            made.add(msg);
            setAside(p);
            if (made.size() >= count) {
                finalMsg = made.size() == 1 ? msg : made.size() + " done: " + String.join("; ", made);
                status = "letting the hot pieces cool before picking them up";
                return;
            }
            heated = placed = false;
            forge = null;
            heating.clear();
            plan = null;
            next = heatWait = waitT = reheats = 0;
            status = (weld ? "weld " : "smith ") + (made.size() + 1) + " of " + count;
        }

        /** Out of material: what was made so far still counts. */
        private void outOf(String why) {
            if (made.isEmpty()) fail(why);
            else ok(made.size() + " of " + count + " done (" + String.join("; ", made) + "), then " + why);
        }


        Smith(String target, Predicate<ItemStack> input, boolean weld) {
            super(weld ? "weld" : "smith");
            this.target = target.toLowerCase(Locale.ROOT);
            this.input = input;
            this.weld = weld;
        }

        @Override
        boolean interruptible() {
            return false;
        }

        private void giveBack(ServerPlayer p, Object inv) {
            for (int i : new int[] {ANVIL_MAIN, ANVIL_SECOND, ANVIL_HAMMER, ANVIL_FLUX}) {
                ItemStack x = extract(inv, i);
                if (!x.isEmpty()) Inv.give(p, x);
            }
        }

        @Override
        void tick(Bot b, ServerPlayer p) {
            if (finalMsg != null) {
                if (++coolT % 20 != 0) return;
                boolean timeUp = coolT > 2400;
                if (collectCooled(p, timeUp)) ok(finalMsg + (cooling.isEmpty() ? "" : ". Let the pieces cool on the ground and picked them up"));
                else if (timeUp) ok(finalMsg + ". Some pieces are still too hot to carry and lie at my feet, pick them up when cool");
                return;
            }
            ServerLevel lvl = p.serverLevel();
            if (anvil == null) {
                if (Inv.find(p, HAMMER) < 0) {
                    fail("no hammer. Knap a stone hammer head (rock knapping) and craft it with a stick, or cast a copper one");
                    return;
                }
                anvil = nearestAnvil(p, 16);
                if (anvil == null) {
                    fail("no anvil within 16 blocks. A stone anvil: use_block with a hammer on the top of a raw igneous rock block "
                            + "(granite, diorite, gabbro, basalt, andesite, rhyolite, dacite) that has air above it");
                    return;
                }
                if (Body.eyeDist(p, anvil) > 4) {
                    b.nav.go(PathSearch.reach(new World(lvl), anvil, 3.0), true);
                    walking = true;
                }
                status = "going to the anvil at " + Actions.fmt(anvil);
                return;
            }
            if (walking) {
                Nav.St st = b.nav.tick(p);
                if (st == Nav.St.FAILED) {
                    fail("could not reach the anvil at " + Actions.fmt(anvil) + " (" + b.nav.error + ")");
                    return;
                }
                if (st != Nav.St.ARRIVED && Body.eyeDist(p, anvil) > 4) return;
                b.nav.stop(p);
                walking = false;
            }
            var be = lvl.getBlockEntity(anvil);
            Object inv = beInventory(be, "Anvil");
            if (inv == null) {
                fail("the anvil at " + Actions.fmt(anvil) + " is gone");
                return;
            }
            Body.lookAt(p, Vec3.atCenterOf(anvil));
            try {
                if (!heated) {
                    // Metal cools in seconds, so it is heated in a forge right by the anvil and worked as soon as it comes out.
                    int need = weld ? 2 : 1;
                    if (forge == null) {
                        int ready = 0;
                        for (int i = 0; i < 36; i++) {
                            ItemStack x = p.getInventory().getItem(i);
                            if (input.test(x) && workable(x)[1]) ready += x.getCount();
                        }
                        if (ready >= need) {
                            heated = true;
                            return;
                        }
                        forge = BuildForge.nearestForge(p, 6);
                        if (forge == null) {
                            fail("the metal is not hot enough to " + (weld ? "weld" : "work") + " and there is no charcoal forge within 6 blocks. Build one next to the anvil with the forge tool");
                            return;
                        }
                        Object fi = beInventory(lvl.getBlockEntity(forge), "CharcoalForge");
                        if (fi == null || heatLevel(lvl.getBlockState(forge)) == 0 && java.util.stream.IntStream.rangeClosed(0, 4).allMatch(i -> slot(fi, i).isEmpty())) {
                            fail("the forge at " + Actions.fmt(forge) + " is not burning: use the forge tool to relight it (it needs charcoal)");
                            return;
                        }
                        int put = 0;
                        // Pieces already heating in this forge count too
                        for (int sl = 5; sl <= 9 && put < need; sl++) {
                            if (!input.test(slot(fi, sl))) continue;
                            heating.add(sl);
                            put++;
                        }
                        for (int sl = 5; sl <= 9 && put < need; sl++) {
                            if (!slot(fi, sl).isEmpty()) continue;
                            if (heating.contains(sl)) continue;
                            List<ItemStack> one = Inv.take(p, input, 1);
                            if (one.isEmpty()) break;
                            ItemStack back = insert(fi, sl, one.get(0));
                            if (back.isEmpty()) {
                                heating.add(sl);
                                put++;
                            } else Inv.give(p, back);
                        }
                        if (put < need) {
                            for (int sl : heating) Inv.give(p, extract(fi, sl));
                            (put == 0 && Inv.count(p, input) == 0 ? (java.util.function.Consumer<String>) this::outOf : (java.util.function.Consumer<String>) this::fail).accept(put == 0 && Inv.count(p, input) == 0 ? "I have nothing like that to " + (weld ? "weld" : "work") : "could not put " + need + " pieces in the forge (its slots 5 to 9 are full?)");
                            return;
                        }
                        status = "heating in the forge at " + Actions.fmt(forge);
                        return;
                    }
                    Object fi = beInventory(lvl.getBlockEntity(forge), "CharcoalForge");
                    if (fi == null) {
                        fail("the forge at " + Actions.fmt(forge) + " is gone");
                        return;
                    }
                    if (++heatWait % 10 != 0) return;
                    // Keep the forge fed while it heats
                    for (int i = 0; i <= 4; i++) {
                        if (!slot(fi, i).isEmpty() || Inv.count(p, CHARCOAL) == 0) continue;
                        ItemStack back = insert(fi, i, Inv.take(p, CHARCOAL, 1).get(0));
                        if (!back.isEmpty()) Inv.give(p, back);
                    }
                    boolean all = true;
                    String temps = "";
                    for (int sl : heating) {
                        ItemStack x = slot(fi, sl);
                        if (x.isEmpty()) {
                            fail("the piece in forge slot " + sl + " melted away or vanished (too hot? the forge melts metal past its melting point)");
                            return;
                        }
                        // Heated to welding heat even to work it: the piece then stays above working heat long enough for the whole plan
                        if (!workable(x)[1]) all = false;
                        temps += itemInfo(x);
                    }
                    if (!all) {
                        status = "heating in the forge" + temps;
                        if (heatWait > 3000) {
                            for (int sl : heating) Inv.give(p, extract(fi, sl));
                            fail("after 2.5 minutes the metal is still not hot enough" + temps + ". Feed the forge more charcoal (fuel slots 0 to 4), or use bellows");
                        }
                        return;
                    }
                    for (int sl : heating) Inv.give(p, extract(fi, sl));
                    heated = true;
                }
                if (!placed) {
                    placed = true;
                    giveBack(p, inv);
                    ItemStack hammer = Inv.take(p, HAMMER, 1).stream().findFirst().orElse(ItemStack.EMPTY);
                    Inv.give(p, insert(inv, ANVIL_HAMMER, hammer));
                    if (weld) {
                        List<ItemStack> two = new ArrayList<>();
                        for (int k = 0; k < 2; k++) two.addAll(Inv.take(p, input.and(x -> workable(x)[1]), 1));
                        if (two.size() < 2) {
                            two.forEach(x -> Inv.give(p, x));
                            giveBack(p, inv);
                            fail("welding needs two matching pieces (like two copper ingots for a double ingot)");
                            return;
                        }
                        Inv.give(p, insert(inv, ANVIL_MAIN, two.get(0)));
                        Inv.give(p, insert(inv, ANVIL_SECOND, two.get(1)));
                        ItemStack flux = Inv.take(p, FLUX, 1).stream().findFirst().orElse(ItemStack.EMPTY);
                        if (flux.isEmpty()) {
                            giveBack(p, inv);
                            fail("welding needs flux (tfc:powder/flux: grind borax, or limestone/dolomite in a quern)");
                            return;
                        }
                        Inv.give(p, insert(inv, ANVIL_FLUX, flux));
                        String before = "left " + Inv.id(slot(inv, ANVIL_MAIN).getItem()) + itemInfo(slot(inv, ANVIL_MAIN)) + ", right "
                                + Inv.id(slot(inv, ANVIL_SECOND).getItem()) + itemInfo(slot(inv, ANVIL_SECOND)) + ", flux slot " + slotTextOf(slot(inv, ANVIL_FLUX));
                        Object r = call(be, "weld", p);
                        ItemStack out = slot(inv, ANVIL_MAIN);
                        String res = Inv.id(out.getItem()) + itemInfo(out);
                        giveBack(p, inv);
                        if (String.valueOf(r).contains("SUCCESS") && slot(inv, ANVIL_SECOND).isEmpty() && !res.isEmpty()) one(p, "welded into " + res);
                        else fail("the weld did not happen (" + r + "; " + before + "). Both pieces must be hot enough to weld (check their heat, heat in a forge) and of a tier this anvil can weld");
                        return;
                    }
                    List<ItemStack> one = Inv.take(p, input.and(x -> workable(x)[0]), 1);
                    if (one.isEmpty()) one = Inv.take(p, input, 1);
                    if (one.isEmpty()) {
                        giveBack(p, inv);
                        outOf("I have nothing like that to work");
                        return;
                    }
                    ItemStack piece = one.get(0);
                    String pieceText = Inv.id(piece.getItem()) + itemInfo(piece);
                    Inv.give(p, insert(inv, ANVIL_MAIN, piece));
                    if (slot(inv, ANVIL_MAIN).isEmpty()) {
                        giveBack(p, inv);
                        fail("the anvil would not take " + pieceText);
                        return;
                    }
                    int tier = (Integer) call(be, "getTier");
                    Class<?> ar = Class.forName("net.dries007.tfc.common.recipes.AnvilRecipe");
                    @SuppressWarnings("unchecked")
                    List<Object> all = (List<Object>) ar.getMethod("getAll", net.minecraft.world.level.Level.class, ItemStack.class, int.class).invoke(null, lvl, slot(inv, ANVIL_MAIN), tier);
                    Object pick = null;
                    List<String> outs = new ArrayList<>();
                    for (Object r : all) {
                        ItemStack res = ((Recipe<?>) r).getResultItem(lvl.registryAccess());
                        String id = Inv.id(res.getItem());
                        outs.add(id);
                        if (pick == null && (id.equals(target) || id.contains(target))) {
                            pick = r;
                            recipeOut = id;
                        }
                    }
                    if (pick == null) {
                        giveBack(p, inv);
                        fail(all.isEmpty() ? pieceText + " has no anvil recipe on this tier " + tier + " anvil (a better anvil is needed, or it is the wrong item)"
                                : "no anvil recipe from " + pieceText + " makes " + target + ". It can make: " + String.join(", ", outs));
                        return;
                    }
                    call(be, "chooseRecipe", pick);
                    Object forging = call(be, "getMainInputForging");
                    int work = (Integer) call(forging, "getWork"), goal = (Integer) call(forging, "getWorkTarget");
                    Object[] rules = (Object[]) call(pick, "getRules");
                    int limit = (Integer) Class.forName("net.dries007.tfc.common.capabilities.forge.ForgeStep").getField("LIMIT").get(null);
                    plan = planSteps(work, goal, rules, limit);
                    if (plan == null) {
                        giveBack(p, inv);
                        fail("found no step plan from work " + work + " to target " + goal + " for " + recipeOut);
                        return;
                    }
                    status = "smithing " + recipeOut + ": " + plan.size() + " steps";
                    return;
                }
                if (++waitT % 6 != 0) return;
                ItemStack cur = slot(inv, ANVIL_MAIN);
                // TFG swaps some outputs for its own items (gtceu:copper_pickaxe_head), so a finished piece is also one that no longer is the input
                boolean madeIt = !cur.isEmpty() && (Inv.id(cur.getItem()).equals(recipeOut) || !input.test(cur) && Inv.id(cur.getItem()).contains(target));
                if (next >= plan.size() || cur.isEmpty() || madeIt) {
                    String res = Inv.id(cur.getItem()) + itemInfo(cur);
                    giveBack(p, inv);
                    if (madeIt) one(p, "smithed " + res + " in " + next + " steps on the anvil at " + Actions.fmt(anvil));
                    else fail("the plan ran out but the piece is still " + res + " (TFC rules not met?)");
                    return;
                }
                Object r = call(be, "work", p, stepEnum(plan.get(next)));
                if (!String.valueOf(r).contains("SUCCESS") && !String.valueOf(r).contains("CONSUME")) {
                    String res = Inv.id(cur.getItem()) + itemInfo(cur);
                    giveBack(p, inv);
                    if (!workable(cur)[0] && reheats++ < 4) {
                        // Cooled down mid plan: back into the forge, the piece keeps its work progress
                        heated = false;
                        placed = false;
                        heatWait = 0;
                        forge = null;
                        heating.clear();
                        plan = null;
                        next = 0;
                        status = "reheating " + res;
                        return;
                    }
                    fail("the anvil refused a " + stepName(plan.get(next)) + " (" + r + ") on " + res + ". It must be hot enough to work (heat it in a charcoal forge until it says can work), "
                            + "and the hammer must be fine. The piece keeps its progress, smith again once it is hot");
                    return;
                }
                next++;
                status = "smithing " + recipeOut + ": step " + next + "/" + plan.size();
            } catch (ReflectiveOperationException | RuntimeException e) {
                giveBack(p, inv);
                fail("TFC anvil call failed: " + e);
            }
        }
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
