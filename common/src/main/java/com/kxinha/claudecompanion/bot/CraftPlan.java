package com.kxinha.claudecompanion.bot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

/** Picks inventory items for each cell of a crafting grid. Version independent. */
public record CraftPlan(List<ItemStack> grid, int[] take) {

    /** Null when the inventory lacks something. */
    public static CraftPlan allocate(ServerPlayer p, List<Ingredient> ings) {
        Inventory inv = p.getInventory();
        int[] left = new int[36];
        for (int i = 0; i < 36; i++) left[i] = inv.getItem(i).getCount();
        int[] take = new int[36];
        List<ItemStack> grid = new ArrayList<>(ings.size());
        Map<Ingredient, Integer> lastSlot = new java.util.IdentityHashMap<>();
        for (Ingredient ing : ings) {
            if (ing == null || ing.isEmpty()) {
                grid.add(ItemStack.EMPTY);
                continue;
            }
            int slot = -1;
            Integer prev = lastSlot.get(ing);
            if (prev != null && left[prev] > 0 && ing.test(inv.getItem(prev))) slot = prev;
            if (slot < 0) {
                int bestCount = 0;
                for (int i = 0; i < 36; i++) {
                    ItemStack s = inv.getItem(i);
                    if (left[i] > 0 && !s.isEmpty() && ing.test(s) && left[i] > bestCount) {
                        slot = i;
                        bestCount = left[i];
                    }
                }
            }
            if (slot < 0) return null;
            left[slot]--;
            take[slot]++;
            lastSlot.put(ing, slot);
            grid.add(inv.getItem(slot).copyWithCount(1));
        }
        return new CraftPlan(grid, take);
    }

    /** The grid cells the inventory cannot fill, using the same greedy allocation. */
    public static List<Ingredient> missing(ServerPlayer p, List<Ingredient> ings) {
        Inventory inv = p.getInventory();
        int[] left = new int[36];
        for (int i = 0; i < 36; i++) left[i] = inv.getItem(i).getCount();
        List<Ingredient> miss = new ArrayList<>();
        for (Ingredient ing : ings) {
            if (ing == null || ing.isEmpty()) continue;
            int slot = -1;
            for (int i = 0; i < 36 && slot < 0; i++) {
                if (left[i] > 0 && ing.test(inv.getItem(i))) slot = i;
            }
            if (slot < 0) miss.add(ing);
            else left[slot]--;
        }
        return miss;
    }

    public void consume(ServerPlayer p) {
        Inventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) if (take[i] > 0) inv.getItem(i).shrink(take[i]);
    }

    /** Human readable list of what a recipe needs, for error messages. */
    public static String describe(List<Ingredient> ings) {
        Map<String, Integer> need = new LinkedHashMap<>();
        for (Ingredient ing : ings) {
            if (ing == null || ing.isEmpty()) continue;
            ItemStack[] opts = ing.getItems();
            String n = opts.length == 0 ? "?" : Inv.id(opts[0].getItem()) + (opts.length > 1 ? " (or similar)" : "");
            need.merge(n, 1, Integer::sum);
        }
        StringBuilder b = new StringBuilder();
        need.forEach((k, v) -> b.append(b.length() == 0 ? "" : ", ").append(v).append("x ").append(k));
        return b.toString();
    }
}
