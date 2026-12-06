package com.kxinha.claudecompanion.bot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Inventory helpers. Slots follow Inventory numbering, 0 to 8 hotbar, 9 to 35 main. */
final class Inv {
    static final EquipmentSlot[] ARMOR = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};

    private Inv() {}

    private static final java.util.Set<String> JUNK_IDS = java.util.Set.of("minecraft:dirt", "minecraft:cobblestone", "minecraft:cobbled_deepslate",
            "minecraft:netherrack", "minecraft:andesite", "minecraft:diorite", "minecraft:granite", "minecraft:tuff", "minecraft:blackstone",
            "minecraft:coarse_dirt", "minecraft:stone", "minecraft:deepslate", "minecraft:basalt");

    /** Cheap full blocks good for pillars and filling holes. */
    static final Predicate<ItemStack> JUNK = s -> !s.isEmpty() && JUNK_IDS.contains(id(s.getItem()));

    static String id(Item i) {
        return BuiltInRegistries.ITEM.getKey(i).toString();
    }

    static String id(Block b) {
        return BuiltInRegistries.BLOCK.getKey(b).toString();
    }

    /** Item filter: #tag, exact id, bare path (any namespace) or a substring of the id or display name. */
    static Predicate<ItemStack> itemFilter(String q) {
        if (q == null || q.isBlank() || q.equals("*") || q.equalsIgnoreCase("any")) return s -> !s.isEmpty();
        String f = q.trim().toLowerCase(Locale.ROOT);
        if (f.startsWith("#")) {
            ResourceLocation rl = ResourceLocation.tryParse(f.substring(1));
            if (rl == null) return s -> false;
            TagKey<Item> tag = TagKey.create(Registries.ITEM, rl);
            return s -> !s.isEmpty() && s.is(tag);
        }
        Item exact = exactItem(f);
        if (exact != null) return s -> !s.isEmpty() && s.getItem() == exact;
        return s -> !s.isEmpty() && (id(s.getItem()).contains(f) || s.getHoverName().getString().toLowerCase(Locale.ROOT).contains(f));
    }

    /** Resolves minecraft:iron_ingot or iron_ingot (vanilla first, then any namespace). Null when unknown. */
    static Item exactItem(String q) {
        String f = q.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        if (f.contains(":")) {
            ResourceLocation rl = ResourceLocation.tryParse(f);
            return rl == null ? null : BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
        }
        ResourceLocation v = ResourceLocation.tryParse("minecraft:" + f);
        if (v != null) {
            Item i = BuiltInRegistries.ITEM.getOptional(v).orElse(null);
            if (i != null) return i;
        }
        for (ResourceLocation rl : BuiltInRegistries.ITEM.keySet()) {
            if (rl.getPath().equals(f)) return BuiltInRegistries.ITEM.get(rl);
        }
        return null;
    }

    /**
     * Block filter. #tag, exact namespaced id, or a bare name: iron_ore matches every block whose path is iron_ore or
     * ends with _iron_ore (deepslate and modded variants), log matches every log. Stripped logs only when asked.
     * Anything else falls back to a substring of the id.
     */
    static Predicate<BlockState> blockFilter(String q) {
        String f = q.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        if (f.startsWith("#")) {
            ResourceLocation rl = ResourceLocation.tryParse(f.substring(1));
            if (rl == null) return s -> false;
            TagKey<Block> tag = TagKey.create(Registries.BLOCK, rl);
            return s -> s.is(tag);
        }
        if (f.contains(":")) {
            ResourceLocation rl = ResourceLocation.tryParse(f);
            Block exact = rl == null ? null : BuiltInRegistries.BLOCK.getOptional(rl).orElse(null);
            return s -> exact != null && s.getBlock() == exact;
        }
        boolean stripped = f.contains("stripped");
        Predicate<String> byPath = id -> {
            String path = id.substring(id.indexOf(':') + 1);
            return path.equals(f) || (path.endsWith("_" + f) && (stripped || !path.startsWith("stripped_")));
        };
        boolean any = false;
        for (ResourceLocation rl : BuiltInRegistries.BLOCK.keySet()) {
            if (byPath.test(rl.toString())) { any = true; break; }
        }
        if (any) return cached(s -> byPath.test(id(s.getBlock())));
        return cached(s -> !s.isAir() && id(s.getBlock()).contains(f));
    }

    /** The answer only depends on the block, so remember it per block (chunk scans test thousands of states). */
    private static Predicate<BlockState> cached(Predicate<BlockState> f) {
        java.util.Map<Block, Boolean> m = new java.util.IdentityHashMap<>();
        return s -> m.computeIfAbsent(s.getBlock(), b -> f.test(s));
    }

    static int count(ServerPlayer p, Predicate<ItemStack> f) {
        Inventory inv = p.getInventory();
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (f.test(s)) n += s.getCount();
        }
        if (f.test(p.getOffhandItem())) n += p.getOffhandItem().getCount();
        return n;
    }

    /** Changes whenever an item, a count or a tool's wear changes anywhere in the inventory. */
    static int fingerprint(ServerPlayer p) {
        Inventory inv = p.getInventory();
        int h = 1;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            h = h * 31 + i;
            h = h * 31 + System.identityHashCode(s.getItem());
            h = h * 31 + s.getCount();
            h = h * 31 + s.getDamageValue();
        }
        return h;
    }

    static int find(ServerPlayer p, Predicate<ItemStack> f) {
        Inventory inv = p.getInventory();
        if (f.test(inv.getItem(inv.selected))) return inv.selected;
        for (int i = 0; i < 36; i++) if (f.test(inv.getItem(i))) return i;
        return -1;
    }

    /** Puts the stack in slot into the main hand by moving it to the hotbar. */
    static void select(ServerPlayer p, int slot) {
        Inventory inv = p.getInventory();
        if (slot < 0) return;
        if (slot < 9) {
            inv.selected = slot;
            return;
        }
        int hot = -1;
        for (int i = 0; i < 9; i++) if (inv.getItem(i).isEmpty()) { hot = i; break; }
        if (hot < 0) hot = inv.selected;
        ItemStack a = inv.getItem(hot);
        inv.setItem(hot, inv.getItem(slot));
        inv.setItem(slot, a);
        inv.selected = hot;
    }

    static boolean hold(ServerPlayer p, Predicate<ItemStack> f) {
        int s = find(p, f);
        if (s < 0) return false;
        select(p, s);
        return true;
    }

    /** Removes up to count matching items and returns them. */
    static List<ItemStack> take(ServerPlayer p, Predicate<ItemStack> f, int count) {
        List<ItemStack> out = new ArrayList<>();
        Inventory inv = p.getInventory();
        int left = count;
        for (int i = 0; i < 36 && left > 0; i++) {
            ItemStack s = inv.getItem(i);
            if (!f.test(s)) continue;
            ItemStack part = s.split(Math.min(left, s.getCount()));
            left -= part.getCount();
            out.add(part);
        }
        return out;
    }

    static void give(ServerPlayer p, ItemStack s) {
        if (s.isEmpty()) return;
        if (!p.getInventory().add(s) && !s.isEmpty()) p.drop(s, false);
    }

    /** Best tool in the inventory for the block, slot or -1 for the empty hand. */
    static int bestTool(ServerPlayer p, BlockState st) {
        Inventory inv = p.getInventory();
        if (Tfc.loaded() && Tfc.strawGrass(st)) {
            // TerraFirmaCraft: grass cut with a knife or scythe drops straw.
            for (int i = 0; i < 36; i++) if (Tfc.SHARP.test(inv.getItem(i))) return i;
        }
        int best = -1;
        float bestSpeed = 1.0f;
        boolean bestCorrect = !st.requiresCorrectToolForDrops();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            if (s.isDamageableItem() && s.getMaxDamage() - s.getDamageValue() <= 2) continue;
            boolean correct = !st.requiresCorrectToolForDrops() || s.isCorrectToolForDrops(st);
            float speed = s.getDestroySpeed(st);
            if ((correct && !bestCorrect) || (correct == bestCorrect && speed > bestSpeed + 0.01f)) {
                best = i;
                bestSpeed = speed;
                bestCorrect = correct;
            }
        }
        return best;
    }

    static boolean canHarvest(ServerPlayer p, BlockState st) {
        if (!st.requiresCorrectToolForDrops()) return true;
        Inventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) if (inv.getItem(i).isCorrectToolForDrops(st)) return true;
        return false;
    }

    /** Ticks to break the block with the best tool the bot carries. */
    static int breakTicks(ServerPlayer p, BlockState st, float hardness) {
        if (hardness < 0) return Integer.MAX_VALUE;
        if (hardness == 0) return 1;
        int slot = bestTool(p, st);
        ItemStack tool = slot < 0 ? ItemStack.EMPTY : p.getInventory().getItem(slot);
        float speed = tool.isEmpty() ? 1.0f : tool.getDestroySpeed(st);
        boolean correct = !st.requiresCorrectToolForDrops() || (!tool.isEmpty() && tool.isCorrectToolForDrops(st));
        float perTick = speed / hardness / (correct ? 30f : 100f);
        return (int) Math.ceil(1.0 / Math.max(perTick, 1e-4));
    }

    /** Compact inventory listing, item id to count. */
    static Map<String, Integer> summary(ServerPlayer p) {
        Map<String, Integer> m = new LinkedHashMap<>();
        Inventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty()) m.merge(id(s.getItem()), s.getCount(), Integer::sum);
        }
        return m;
    }

    static int freeSlots(ServerPlayer p) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (p.getInventory().getItem(i).isEmpty()) n++;
        return n;
    }

    /** Wears better armor found in the inventory. Returns what was put on, or null. */
    private static boolean isGold(ItemStack s) {
        return s.getItem() instanceof ArmorItem a && a.getMaterial() == net.minecraft.world.item.ArmorMaterials.GOLD;
    }

    static String equipBestArmor(ServerPlayer p) {
        String changed = null;
        // In the Nether one gold piece keeps the piglins calm: never swap the last one off, and put one on if carried.
        boolean nether = p.serverLevel().dimension() == net.minecraft.world.level.Level.NETHER;
        EquipmentSlot keepGold = null;
        if (nether) {
            for (EquipmentSlot slot : ARMOR) if (isGold(p.getItemBySlot(slot))) keepGold = slot;
            if (keepGold == null) {
                for (int i = 0; i < 36 && keepGold == null; i++) {
                    ItemStack s = p.getInventory().getItem(i);
                    if (isGold(s)) {
                        EquipmentSlot slot = ((ArmorItem) s.getItem()).getEquipmentSlot();
                        p.getInventory().setItem(i, p.getItemBySlot(slot).copy());
                        p.setItemSlot(slot, s.copy());
                        keepGold = slot;
                        changed = id(s.getItem());
                    }
                }
            }
        }
        for (EquipmentSlot slot : ARMOR) {
            if (slot == keepGold) continue;
            ItemStack worn = p.getItemBySlot(slot);
            // A carved pumpkin is worn on purpose in the End (endermen stay calm): leave it there.
            if (slot == EquipmentSlot.HEAD && worn.is(net.minecraft.world.item.Items.CARVED_PUMPKIN)
                    && p.serverLevel().dimension() == net.minecraft.world.level.Level.END) continue;
            int wornDef = worn.getItem() instanceof ArmorItem a ? a.getDefense() : 0;
            int best = -1;
            int bestDef = wornDef;
            for (int i = 0; i < 36; i++) {
                ItemStack s = p.getInventory().getItem(i);
                if (s.getItem() instanceof ArmorItem a && a.getEquipmentSlot() == slot && a.getDefense() > bestDef) {
                    best = i;
                    bestDef = a.getDefense();
                }
            }
            if (best >= 0) {
                ItemStack s = p.getInventory().getItem(best);
                p.getInventory().setItem(best, worn.copy());
                p.setItemSlot(slot, s.copy());
                changed = id(s.getItem());
            }
        }
        return changed;
    }

    /** Moves a shield from the inventory to an empty off hand. True when it did. */
    static boolean equipShield(ServerPlayer p) {
        if (!p.getOffhandItem().isEmpty()) return false;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.getItem() instanceof net.minecraft.world.item.ShieldItem) {
                p.setItemSlot(EquipmentSlot.OFFHAND, s.copy());
                p.getInventory().setItem(i, ItemStack.EMPTY);
                return true;
            }
        }
        return false;
    }
}
