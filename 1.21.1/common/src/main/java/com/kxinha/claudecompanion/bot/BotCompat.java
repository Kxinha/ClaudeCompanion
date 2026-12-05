package com.kxinha.claudecompanion.bot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;

/** Everything the bot needs that differs between Minecraft versions. This copy is for 1.21.1. */
public final class BotCompat {
    private BotCompat() {}

    private static final java.util.Map<java.util.UUID, BotConnection> CONNS = new java.util.concurrent.ConcurrentHashMap<>();

    private static ClientInformation options() {
        return new ClientInformation("en_us", 8, ChatVisiblity.FULL, true, 0x7f, HumanoidArm.RIGHT, false, true);
    }

    /** Creates the bot player with a fake connection and adds it to the world like a joining player. */
    public static ServerPlayer spawn(MinecraftServer server, ServerLevel level, GameProfile profile) {
        ClientInformation info = options();
        ServerPlayer p = new ServerPlayer(server, level, profile, info);
        BotConnection conn = new BotConnection();
        conn.attach(p);
        CONNS.put(p.getUUID(), conn);
        server.getPlayerList().placeNewPlayer(conn, p, new CommonListenerCookie(profile, 0, info, false));
        applyOptions(p);
        return p;
    }

    public static void applyOptions(ServerPlayer p) {
        p.updateOptions(options());
    }

    public static void disconnect(ServerPlayer p, String reason) {
        BotConnection c = CONNS.remove(p.getUUID());
        if (c != null) c.markHandled();
        p.connection.onDisconnect(new DisconnectionDetails(Component.literal(reason)));
    }

    public static ServerPlayer respawn(ServerPlayer p) {
        ServerPlayer n = p.server.getPlayerList().respawn(p, false, Entity.RemovalReason.KILLED);
        // Vanilla points the listener at the new player in handleClientCommand, which a bot never sends.
        n.connection.player = n;
        BotConnection c = CONNS.get(n.getUUID());
        if (c != null) c.attach(n);
        applyOptions(n);
        return n;
    }

    public static boolean sameStack(ItemStack a, ItemStack b) {
        return ItemStack.isSameItemSameComponents(a, b);
    }

    public static boolean edible(ItemStack s) {
        return s.get(DataComponents.FOOD) != null;
    }

    public static int nutrition(ItemStack s) {
        Integer tfc = Tfc.hunger(s);
        if (tfc != null) return tfc;
        FoodProperties f = s.get(DataComponents.FOOD);
        return f == null ? 0 : f.nutrition();
    }

    public static boolean harmfulFood(ItemStack s) {
        if (Tfc.rotten(s)) return true;
        FoodProperties f = s.get(DataComponents.FOOD);
        return f != null && !f.effects().isEmpty() && !f.canAlwaysEat();
    }

    public static int useDuration(ItemStack s, LivingEntity e) {
        return s.getUseDuration(e);
    }

    public static double attackDamage(ItemStack s) {
        return mainHandBonus(s, Attributes.ATTACK_DAMAGE.value());
    }

    /** What the item adds to the attack speed (a sword is -2.4 on top of the base 4). */
    public static double attackSpeed(ItemStack s) {
        return mainHandBonus(s, Attributes.ATTACK_SPEED.value());
    }

    private static double mainHandBonus(ItemStack s, net.minecraft.world.entity.ai.attributes.Attribute a) {
        double d = 0;
        ItemAttributeModifiers mods = s.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        for (ItemAttributeModifiers.Entry e : mods.modifiers()) {
            if (e.attribute().value() != a || !e.slot().test(EquipmentSlot.MAINHAND)) continue;
            AttributeModifier m = e.modifier();
            if (m.operation() == AttributeModifier.Operation.ADD_VALUE) d += m.amount();
        }
        return d;
    }

    // Crafting

    private record Layout(int w, int h, List<Ingredient> ings) {}

    /**
     * Width and height of mod recipes that wrap a shaped recipe (TerraFirmaCraft's tool damaging recipes) or carry
     * Forge's IShapedRecipe, found by reflection so no loader classes are needed. Null for shapeless ones.
     */
    private static int[] shapeOf(Object r) {
        for (int depth = 0; depth < 4 && r != null; depth++) {
            if (r instanceof ShapedRecipe s) return new int[]{s.getWidth(), s.getHeight()};
            try {
                var c = r.getClass();
                var w = c.getMethod("getRecipeWidth");
                var h = c.getMethod("getRecipeHeight");
                return new int[]{(int) w.invoke(r), (int) h.invoke(r)};
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
            try {
                r = r.getClass().getMethod("getDelegate").invoke(r);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    private static Layout layout(CraftingRecipe r) {
        List<Ingredient> ings = new ArrayList<>(r.getIngredients());
        if (r instanceof ShapedRecipe s) return new Layout(s.getWidth(), s.getHeight(), ings);
        int[] wh = shapeOf(r);
        if (wh != null) return new Layout(wh[0], wh[1], ings);
        if (ings.isEmpty() || ings.size() > 9) return null;
        int side = ings.size() <= 4 ? 2 : 3;
        while (ings.size() < side * side) ings.add(Ingredient.EMPTY);
        return new Layout(side, side, ings);
    }

    public static CraftResult craft(ServerPlayer p, Item target, int count, boolean table) {
        ServerLevel lvl = p.serverLevel();
        RegistryAccess ra = lvl.registryAccess();
        List<RecipeHolder<CraftingRecipe>> cands = new ArrayList<>();
        for (RecipeHolder<CraftingRecipe> h : p.server.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            CraftingRecipe r = h.value();
            if (r.isSpecial()) continue;
            ItemStack res = r.getResultItem(ra);
            if (!res.isEmpty() && res.getItem() == target) cands.add(h);
        }
        String name = Inv.id(target);
        if (cands.isEmpty()) return new CraftResult(0, false, "no crafting recipe makes " + name + " (it may need a furnace or a machine, check get_recipes)");
        int made = 0;
        int crafts = 0;
        boolean wantedTable = false;
        String missing = null;
        int bestMissing = Integer.MAX_VALUE;
        while (made < count && crafts < 64) {
            boolean ok = false;
            for (RecipeHolder<CraftingRecipe> h : cands) {
                CraftingRecipe r = h.value();
                Layout l = layout(r);
                if (l == null) continue;
                if ((l.w > 2 || l.h > 2) && !table) {
                    wantedTable = true;
                    continue;
                }
                CraftPlan plan = CraftPlan.allocate(p, l.ings);
                if (plan == null) {
                    List<Ingredient> miss = CraftPlan.missing(p, l.ings);
                    if (miss.size() < bestMissing) {
                        bestMissing = miss.size();
                        missing = "still missing " + CraftPlan.describe(miss) + " (full recipe " + CraftPlan.describe(l.ings) + ")";
                    }
                    continue;
                }
                CraftingInput grid = CraftingInput.of(l.w, l.h, plan.grid());
                if (!r.matches(grid, lvl)) continue;
                ItemStack out = r.assemble(grid, ra);
                if (out.isEmpty()) continue;
                NonNullList<ItemStack> rest = r.getRemainingItems(grid);
                List<ItemStack> used = new ArrayList<>(plan.grid());
                plan.consume(p);
                out.onCraftedBy(lvl, p, out.getCount());
                p.triggerRecipeCrafted(h, used);
                p.awardRecipes(List.of(h));
                made += out.getCount();
                Inv.give(p, out);
                for (ItemStack s : rest) if (!s.isEmpty()) Inv.give(p, s.copy());
                crafts++;
                ok = true;
                break;
            }
            if (!ok) break;
        }
        if (made > 0) return new CraftResult(made, false, "crafted " + made + " " + name + (made < count ? " (ran out of materials for more)" : ""));
        if (wantedTable && missing == null) return new CraftResult(0, true, name + " needs a crafting table");
        if (wantedTable) return new CraftResult(0, true, name + " needs a crafting table, and maybe more materials: " + missing);
        return new CraftResult(0, false, "not enough materials for " + name + ", " + (missing == null ? "it needs other items" : missing));
    }

    /** Ingredient grids of the crafting recipes for an item that fit the grid available (2x2, or 3x3 at a table). */
    public static List<List<Ingredient>> recipeGrids(ServerPlayer p, Item target, boolean table) {
        RegistryAccess ra = p.serverLevel().registryAccess();
        List<List<Ingredient>> out = new ArrayList<>();
        for (var h : p.server.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            CraftingRecipe r = h.value();
            if (r.isSpecial()) continue;
            ItemStack res = r.getResultItem(ra);
            if (res.isEmpty() || res.getItem() != target) continue;
            Layout l = layout(r);
            if (l == null || (l.w > 2 || l.h > 2) && !table) continue;
            out.add(l.ings);
        }
        return out;
    }

    public static boolean canSmelt(ServerLevel lvl, ItemStack s, AbstractFurnaceBlockEntity f) {
        RecipeType<? extends AbstractCookingRecipe> type = f instanceof BlastFurnaceBlockEntity ? RecipeType.BLASTING
                : f instanceof SmokerBlockEntity ? RecipeType.SMOKING : RecipeType.SMELTING;
        return canCook(lvl, s, type);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean canCook(ServerLevel lvl, ItemStack s, RecipeType type) {
        return lvl.getServer().getRecipeManager().getRecipeFor(type, new SingleRecipeInput(s.copyWithCount(1)), lvl).isPresent();
    }

    // Advancements

    public static Set<String> doneAdvancements(ServerPlayer p) {
        Set<String> out = new HashSet<>();
        for (AdvancementHolder a : p.server.getAdvancements().getAllAdvancements()) {
            if (a.value().display().isEmpty()) continue;
            if (p.getAdvancements().getOrStartProgress(a).isDone()) out.add(a.id().toString());
        }
        return out;
    }

    public static String advancementTitle(MinecraftServer server, String id) {
        for (AdvancementHolder a : server.getAdvancements().getAllAdvancements()) {
            if (a.id().toString().equals(id) && a.value().display().isPresent()) return a.value().display().get().getTitle().getString();
        }
        return id;
    }

    /** Advancements with display info: done flag, title, description, remaining criteria. */
    public static JsonObject advancements(ServerPlayer p, String filter, boolean includeDone, int limit) {
        String f = filter == null ? "" : filter.toLowerCase(Locale.ROOT);
        JsonArray list = new JsonArray();
        int done = 0, total = 0;
        for (AdvancementHolder a : p.server.getAdvancements().getAllAdvancements()) {
            DisplayInfo d = a.value().display().orElse(null);
            if (d == null) continue;
            String id = a.id().toString();
            String title = d.getTitle().getString();
            AdvancementProgress pr = p.getAdvancements().getOrStartProgress(a);
            total++;
            if (pr.isDone()) done++;
            if (!f.isEmpty() && !id.toLowerCase(Locale.ROOT).contains(f) && !title.toLowerCase(Locale.ROOT).contains(f)) continue;
            if (pr.isDone() && !includeDone) continue;
            if (list.size() >= limit) continue;
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("title", title);
            o.addProperty("description", d.getDescription().getString());
            o.addProperty("frame", d.getType().getSerializedName());
            o.addProperty("done", pr.isDone());
            if (d.isHidden()) o.addProperty("hidden", true);
            a.value().parent().ifPresent(par -> o.addProperty("parent", par.toString()));
            if (!pr.isDone()) {
                JsonArray rem = new JsonArray();
                int n = 0;
                for (String c : pr.getRemainingCriteria()) {
                    if (n++ >= 12) break;
                    rem.add(c);
                }
                o.add("remaining_criteria", rem);
            }
            list.add(o);
        }
        JsonObject out = new JsonObject();
        out.addProperty("player", p.getGameProfile().getName());
        out.addProperty("done", done);
        out.addProperty("total", total);
        out.add("advancements", list);
        return out;
    }

    /** Every recipe of a type, by its registry id (for mod recipe types like tfc:knapping). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static List<net.minecraft.world.item.crafting.Recipe<?>> recipesOf(net.minecraft.server.MinecraftServer server, String typeId) {
        RecipeType type = net.minecraft.core.registries.BuiltInRegistries.RECIPE_TYPE.get(net.minecraft.resources.ResourceLocation.tryParse(typeId));
        if (type == null) return List.of();
        List<net.minecraft.world.item.crafting.Recipe<?>> out = new ArrayList<>();
        for (Object h : server.getRecipeManager().getAllRecipesFor(type)) out.add(((RecipeHolder<?>) h).value());
        return out;
    }

    /** One point of wear on the held item, like using it once. */
    public static void wearHeld(net.minecraft.server.level.ServerPlayer p) {
        p.getMainHandItem().hurtAndBreak(1, p, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
    }

    /** Not needed on 1.21.1 so far: crafting results come from the menu itself. */
    public static boolean fillCraftResult(net.minecraft.server.level.ServerPlayer p, net.minecraft.world.inventory.AbstractContainerMenu m) {
        return false;
    }
}
