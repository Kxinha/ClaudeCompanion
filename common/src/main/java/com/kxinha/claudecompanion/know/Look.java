package com.kxinha.claudecompanion.know;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CollectionTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Readable parts of a block entity: what is inside it and the values that tell whether a machine is working. */
public final class Look {
    private Look() {}

    private static final String STATE = "(?i).*(energy|power|stored|capacity|\\bfe\\b|rf|progress|burn|cook|time|fluid|tank|amount|recipe|error|status|active|running|"
            + "redstone|mode|heat|temp|pressure|speed|stress|rpm|mana|source|owner|locked|enabled|output|input).*";

    public static void add(JsonObject o, BlockEntity be, CompoundTag tag) {
        if (be == null) return;
        o.addProperty("name", Pack.name(String.valueOf(BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()))));
        if (be instanceof Container c) {
            Map<String, Integer> items = new LinkedHashMap<>();
            int used = 0;
            for (int k = 0; k < c.getContainerSize() && k < 400; k++) {
                ItemStack s = c.getItem(k);
                if (s == null || s.isEmpty()) continue;
                used++;
                items.merge(Pack.name(BuiltInRegistries.ITEM.getKey(s.getItem()).toString()), s.getCount(), Integer::sum);
            }
            JsonArray a = new JsonArray();
            items.forEach((k, v) -> a.add(v + " " + k));
            o.addProperty("slots", used + " of " + c.getContainerSize() + " used");
            o.add("contents", a);
        }
        if (tag != null) {
            List<String> st = new ArrayList<>();
            walk(tag, "", st, 0);
            if (!st.isEmpty()) {
                JsonArray a = new JsonArray();
                st.forEach(a::add);
                o.add("machine_values", a);
            }
        }
    }

    private static void walk(Tag t, String path, List<String> out, int depth) {
        if (out.size() >= 40 || depth > 5) return;
        if (t instanceof CompoundTag c) {
            for (String k : c.getAllKeys()) {
                Tag v = c.get(k);
                String p = path.isEmpty() ? k : path + "." + k;
                if (v instanceof CompoundTag || v instanceof CollectionTag<?>) walk(v, p, out, depth + 1);
                else if (k.matches(STATE) || path.matches(STATE)) {
                    String s = v instanceof NumericTag n ? String.valueOf(n.getAsNumber()) : v.getAsString();
                    if (s.length() > 120) s = s.substring(0, 120) + "…";
                    out.add(p + " = " + s);
                }
            }
        } else if (t instanceof CollectionTag<?> l) {
            int k = 0;
            for (Tag x : l) {
                if (k >= 12) break;
                walk(x, path + "[" + k++ + "]", out, depth + 1);
            }
        }
    }
}
