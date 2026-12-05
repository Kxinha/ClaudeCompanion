package com.kxinha.claudecompanion.know;

import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import com.google.gson.JsonParser;
import com.kxinha.claudecompanion.bot.BotManager;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * The recipe book as data: every loaded recipe (including machine recipes whose inputs and outputs are only in their
 * own fields), a crafting planner down to raw materials that counts what the player already has, and the list of
 * machines that can process an item.
 */
public final class Craft {
    private Craft() {}

    /** All recipes as id and recipe, filled in by the version specific GameTools. Called on the server thread. */
    public static volatile Supplier<List<Map.Entry<String, Recipe<?>>>> recipeList = List::of;

    record St(String id, int n, float chance) {}

    record Slot(String[] opts, int n) {}

    /** extra lists inputs that are not items (fluids, chemicals, energy), by field name. */
    record Rec(String id, String type, List<St> out, List<Slot> in, String extra) {}

    static final class Index {
        final List<Rec> all = new ArrayList<>();
        final Map<String, List<Rec>> made = new HashMap<>();
        final Map<String, List<Rec>> used = new HashMap<>();
        int fromFields;
    }

    private static volatile Index index;
    private static volatile Object stamp;
    private static final Object LOCK = new Object();

    static Index index(MinecraftServer server) throws Exception {
        Object s = server.getRecipeManager();
        Index i = index;
        if (i != null && stamp == s) return i;
        synchronized (LOCK) {
            if (index != null && stamp == s) return index;
            // Only the list is taken on the server thread; reading thousands of recipes happens here.
            List<Map.Entry<String, Recipe<?>>> list = server.submit(() -> recipeList.get()).get(30, TimeUnit.SECONDS);
            Index n = build(server, list);
            index = n;
            stamp = s;
            return n;
        }
    }

    private static Index build(MinecraftServer server, List<Map.Entry<String, Recipe<?>>> list) {
        Index n = new Index();
        var access = server.registryAccess();
        for (Map.Entry<String, Recipe<?>> e : list) {
            Recipe<?> r = e.getValue();
            try {
                List<St> out = new ArrayList<>();
                List<Slot> in = new ArrayList<>();
                ItemStack res = ItemStack.EMPTY;
                try {
                    res = r.getResultItem(access);
                } catch (Throwable ignored) {
                }
                if (res != null && !res.isEmpty()) out.add(new St(id(res), res.getCount(), 1f));
                for (Ingredient ing : r.getIngredients()) {
                    if (ing == null || ing.isEmpty()) continue;
                    Slot sl = slot(ing, 1);
                    if (sl != null) in.add(sl);
                }
                StringBuilder extra = new StringBuilder();
                if (out.isEmpty() || in.isEmpty()) {
                    // Machine recipes often keep their items in their own fields.
                    List<St> fo = new ArrayList<>();
                    List<Slot> fi = new ArrayList<>();
                    walk(r, "", 0, fo, fi, extra, new IdentityHashMap<>());
                    if (out.isEmpty()) out.addAll(fo);
                    if (in.isEmpty()) in.addAll(fi);
                    if (!fo.isEmpty() || !fi.isEmpty()) n.fromFields++;
                } else {
                    nonItems(r, extra);
                }
                if (out.isEmpty()) continue;
                in = merge(in);
                String type = String.valueOf(BuiltInRegistries.RECIPE_TYPE.getKey(r.getType()));
                Rec rec = new Rec(e.getKey(), type, out, in, extra.toString());
                n.all.add(rec);
                Set<String> seen = new HashSet<>();
                for (St o : out) if (seen.add(o.id())) n.made.computeIfAbsent(o.id(), k -> new ArrayList<>()).add(rec);
                seen.clear();
                for (Slot sl : in) for (String o : sl.opts()) if (seen.add(o)) n.used.computeIfAbsent(o, k -> new ArrayList<>()).add(rec);
            } catch (Throwable ignored) {
            }
        }
        return n;
    }

    /** Same ingredient in several grid slots becomes one input with the summed count. */
    private static List<Slot> merge(List<Slot> in) {
        List<Slot> out = new ArrayList<>();
        for (Slot s : in) {
            int k = -1;
            for (int j = 0; j < out.size(); j++) if (java.util.Arrays.equals(out.get(j).opts(), s.opts())) k = j;
            if (k < 0) out.add(s);
            else out.set(k, new Slot(s.opts(), out.get(k).n() + s.n()));
        }
        return out;
    }

    /** Recipes the planner may use: they take items and do not consume what they make (trims, repairs, upgrades). */
    private static boolean plannable(Rec r, String item) {
        if (r.in().isEmpty()) return false;
        for (Slot s : r.in()) for (String o : s.opts()) if (o.equals(item)) return false;
        return true;
    }

    private static String id(ItemStack s) {
        return BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
    }

    private static Slot slot(Ingredient ing, int count) {
        ItemStack[] items = ing.getItems();
        if (items.length == 0) return null;
        List<String> ids = new ArrayList<>();
        int n = Math.max(count, items[0].getCount());
        for (ItemStack s : items) {
            if (s.isEmpty()) continue;
            String id = id(s);
            if (!ids.contains(id)) ids.add(id);
        }
        return ids.isEmpty() ? null : new Slot(ids.toArray(new String[0]), n);
    }

    private static final String NON_ITEM = "(?i).*(fluid|chemical|gas|infus|slurry|pigment|energy|mana|source|essence|power|heat|temperature|time|duration|ticks).*";

    /** Notes fields of a standard recipe that are not items, like a fluid input. */
    private static void nonItems(Object r, StringBuilder extra) {
        for (Class<?> c = r.getClass(); c != null && c != Object.class && !c.getName().startsWith("net.minecraft."); c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !f.getName().matches(NON_ITEM)) continue;
                Object v = get(f, r);
                if (v != null && !(v instanceof ItemStack) && !(v instanceof Ingredient)) note(extra, f.getName(), v);
            }
        }
    }

    private static void note(StringBuilder extra, String name, Object v) {
        if (extra.length() > 300 || v == null) return;
        if (v instanceof Collection<?> c && c.isEmpty()) return;
        if (v instanceof Object[] a && a.length == 0) return;
        if (v instanceof Number num && num.doubleValue() == 0) return;
        if (v instanceof Boolean) return;
        if (v instanceof Enum<?> e && e.name().matches("(?i)none|empty")) return;
        if (v instanceof CharSequence cs && cs.toString().isBlank()) return;
        String t = v instanceof Number || v instanceof Enum<?> ? String.valueOf(v).toLowerCase(Locale.ROOT) : "";
        if (extra.length() > 0) extra.append(", ");
        extra.append(name).append(t.isEmpty() ? "" : " " + t);
    }

    private static Object get(Field f, Object o) {
        try {
            if (!f.trySetAccessible()) return null;
            return f.get(o);
        } catch (Throwable e) {
            return null;
        }
    }

    /** Finds item stacks (outputs) and ingredients (inputs) in a recipe's own fields, a few levels deep. */
    private static void walk(Object v, String field, int depth, List<St> out, List<Slot> in, StringBuilder extra, IdentityHashMap<Object, Boolean> seen) {
        if (v == null || depth > 4 || out.size() + in.size() > 40) return;
        if (v instanceof ItemStack s) {
            if (s.isEmpty()) return;
            if (field.matches("(?i).*(input|ingredient|catalyst|consume).*")) in.add(new Slot(new String[]{id(s)}, s.getCount()));
            else out.add(new St(id(s), s.getCount(), 1f));
            return;
        }
        if (v instanceof Ingredient ing) {
            if (!ing.isEmpty()) {
                Slot sl = slot(ing, 1);
                if (sl != null) in.add(sl);
            }
            return;
        }
        if (v instanceof Optional<?> o) {
            o.ifPresent(x -> walk(x, field, depth, out, in, extra, seen));
            return;
        }
        if (v instanceof Collection<?> c) {
            int k = 0;
            for (Object x : c) {
                if (k++ > 30) break;
                walk(x, field, depth + 1, out, in, extra, seen);
            }
            return;
        }
        if (v instanceof Object[] a) {
            for (int k = 0; k < a.length && k < 30; k++) walk(a[k], field, depth + 1, out, in, extra, seen);
            return;
        }
        Class<?> cl = v.getClass();
        String cn = cl.getName();
        if (cl.isPrimitive() || cl.isEnum() || cl.isSynthetic() || cn.contains("$$Lambda") || cn.startsWith("java.") || cn.startsWith("javax.")
                || cn.startsWith("com.google.") || cn.startsWith("com.mojang.") || cn.startsWith("it.unimi.") || cn.startsWith("net.minecraft.")) return;
        if (seen.put(v, Boolean.TRUE) != null) return;
        // An object holding one ingredient and an amount, like a "3x iron ingot" input.
        int amount = 0;
        float chance = 1f;
        List<Field> fields = new ArrayList<>();
        for (Class<?> c = cl; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) if (!Modifier.isStatic(f.getModifiers())) fields.add(f);
        }
        for (Field f : fields) {
            String fn = f.getName().toLowerCase(Locale.ROOT);
            if ((fn.equals("amount") || fn.equals("count")) && (f.getType() == int.class || f.getType() == long.class)) {
                Object x = get(f, v);
                if (x instanceof Number num) amount = (int) Math.min(Integer.MAX_VALUE, num.longValue());
            }
            if (fn.contains("chance") && (f.getType() == float.class || f.getType() == double.class)) {
                Object x = get(f, v);
                if (x instanceof Number num) chance = num.floatValue();
            }
        }
        int before = in.size(), beforeOut = out.size();
        for (Field f : fields) {
            Object x = get(f, v);
            if (x == null) continue;
            String name = field.isEmpty() ? f.getName() : field + "." + f.getName();
            int a = in.size() + out.size();
            walk(x, name, depth + 1, out, in, extra, seen);
            if (in.size() + out.size() == a && depth == 0 && f.getName().matches(NON_ITEM)) note(extra, f.getName(), x);
        }
        if (amount > 1 && in.size() == before + 1) {
            Slot s = in.get(before);
            in.set(before, new Slot(s.opts(), amount));
        }
        if (amount > 1 && out.size() == beforeOut + 1 && out.get(beforeOut).n() == 1) out.set(beforeOut, new St(out.get(beforeOut).id(), amount, chance));
        if (chance < 1f) {
            for (int k = beforeOut; k < out.size(); k++) out.set(k, new St(out.get(k).id(), out.get(k).n(), chance));
        }
    }

    // Labels

    static String how(String type) {
        return switch (type) {
            case "minecraft:crafting" -> "craft";
            case "minecraft:smelting" -> "smelt in a furnace";
            case "minecraft:blasting" -> "blast furnace";
            case "minecraft:smoking" -> "smoker";
            case "minecraft:campfire_cooking" -> "campfire";
            case "minecraft:stonecutting" -> "stonecutter";
            case "minecraft:smithing" -> "smithing table";
            default -> type + machine(type);
        };
    }

    private static final Map<String, String> MACHINES = new HashMap<>();

    /** A block of the same mod whose id matches the recipe type's name, like mekanism:crusher for mekanism:crushing. */
    static String machine(String type) {
        return MACHINES.computeIfAbsent(type, t -> {
            int c = t.indexOf(':');
            if (c < 0) return "";
            String ns = t.substring(0, c), path = t.substring(c + 1).replaceAll("_recipes?$", "").replaceAll("^recipe_", "");
            String first = path.split("_")[0];
            if (first.matches("item|block|fluid|recipe|custom|special|generic|shaped|shapeless|compat")) return "";
            String stem = first.replaceAll("(ing|ion|er|or)$", "");
            if (stem.length() > 5) stem = stem.substring(0, 5);
            if (stem.length() < 3) return "";
            String best = null;
            int bestScore = Integer.MAX_VALUE;
            for (ResourceLocation r : BuiltInRegistries.ITEM.keySet()) {
                if (!r.getNamespace().equals(ns)) continue;
                String p = r.getPath();
                int at = p.indexOf(stem);
                if (at < 0 || (at > 0 && p.charAt(at - 1) != '_')) continue;
                if (!(BuiltInRegistries.ITEM.get(r) instanceof net.minecraft.world.item.BlockItem)) continue;
                int score = p.length() + (p.matches("(basic|advanced|elite|ultimate|creative|hardened|reinforced|resonant)_.*|.*_factory") ? 100 : 0);
                if (score < bestScore) {
                    bestScore = score;
                    best = p;
                }
            }
            return best == null ? "" : " (machine by name " + Pack.named(ns + ":" + best) + ")";
        });
    }

    /** Short station name for the summary. */
    static String station(String type) {
        return switch (type) {
            case "minecraft:crafting" -> "crafting table";
            case "minecraft:smelting" -> "furnace";
            default -> how(type);
        };
    }

    private static double penalty(String type) {
        return switch (type) {
            case "minecraft:crafting" -> 0.1;
            case "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking", "minecraft:stonecutting", "minecraft:smithing" -> 0.5;
            default -> 3;
        };
    }

    /** The recipe's file in the data packs, compact, for machine details like fluids, energy and time. */
    static String json(MinecraftServer server, String recipeId) {
        ResourceLocation id = ResourceLocation.tryParse(recipeId);
        if (id == null) return "";
        for (String dir : new String[]{"recipes/", "recipe/"}) {
            ResourceLocation f = ResourceLocation.tryParse(id.getNamespace() + ":" + dir + id.getPath() + ".json");
            if (f == null) continue;
            var res = server.getResourceManager().getResource(f);
            if (res.isEmpty()) continue;
            try (Reader r = new InputStreamReader(res.get().open(), StandardCharsets.UTF_8)) {
                return World.compact(JsonParser.parseReader(r));
            } catch (Exception e) {
                return "";
            }
        }
        return "";
    }

    static int madeBy(MinecraftServer server, String item) {
        try {
            return index(server).made.getOrDefault(item, List.of()).size();
        } catch (Exception e) {
            return 0;
        }
    }

    // Stock: what the player holds and what sits in containers around them.

    record Stock(String who, Map<String, Integer> inv, Map<String, Integer> near, int containers) {
        int have(String id) {
            return inv.getOrDefault(id, 0) + near.getOrDefault(id, 0);
        }
    }

    static final int RADIUS = 6;

    static Stock stock(MinecraftServer server, ServerPlayer p) throws Exception {
        if (p == null) return new Stock("", Map.of(), Map.of(), 0);
        return server.submit(() -> {
            Map<String, Integer> inv = new HashMap<>(), near = new HashMap<>();
            var pi = p.getInventory();
            for (int k = 0; k < pi.getContainerSize(); k++) add(inv, pi.getItem(k));
            int boxes = 0;
            ServerLevel lvl = p.serverLevel();
            BlockPos c = p.blockPosition();
            for (BlockPos pos : BlockPos.betweenClosed(c.offset(-RADIUS, -RADIUS, -RADIUS), c.offset(RADIUS, RADIUS, RADIUS))) {
                if (!lvl.isLoaded(pos)) continue;
                BlockEntity be = lvl.getBlockEntity(pos);
                if (be instanceof Container box) {
                    boxes++;
                    for (int k = 0; k < box.getContainerSize() && k < 300; k++) add(near, box.getItem(k));
                }
            }
            return new Stock(p.getGameProfile().getName(), inv, near, boxes);
        }).get(20, TimeUnit.SECONDS);
    }

    private static void add(Map<String, Integer> m, ItemStack s) {
        if (s != null && !s.isEmpty()) m.merge(id(s), s.getCount(), Integer::sum);
    }

    /** The player to plan for: the named one, else the bot itself or the asking player, else the only player online. */
    static ServerPlayer player(MinecraftServer server, UUID requester, String who, boolean owner) throws Exception {
        return server.submit(() -> {
            if (who != null && !who.isBlank()) {
                return server.getPlayerList().getPlayerByName(who.strip());
            }
            if (owner) {
                Map.Entry<UUID, String> o = BotManager.ownerOf(requester);
                if (o != null) {
                    ServerPlayer p = server.getPlayerList().getPlayer(o.getKey());
                    if (p != null) return p;
                }
            }
            ServerPlayer p = requester == null ? null : server.getPlayerList().getPlayer(requester);
            if (p != null) return p;
            List<ServerPlayer> on = server.getPlayerList().getPlayers().stream().filter(x -> !BotManager.isBot(x.getUUID())).toList();
            return on.size() == 1 ? on.get(0) : null;
        }).get(20, TimeUnit.SECONDS);
    }

    // Planner

    static final double UNREACHABLE = 1000;

    static final class Plan {
        final MinecraftServer server;
        final Index idx;
        final Stock stock;
        final Map<String, Integer> left = new HashMap<>();
        final Map<String, Double> cost = new HashMap<>();
        final Set<String> busy = new HashSet<>();
        final Map<String, Rec> chosen = new HashMap<>();
        final StringBuilder tree = new StringBuilder();
        final List<String> steps = new ArrayList<>();
        final List<List<String>> stepPath = new ArrayList<>();
        final Map<String, Integer> gather = new LinkedHashMap<>();
        final Map<String, Integer> gatherStep = new HashMap<>();
        final Map<String, Integer> used = new LinkedHashMap<>();
        final Set<String> stations = new java.util.LinkedHashSet<>();
        int lines;

        Plan(MinecraftServer server, Index idx, Stock stock) {
            this.server = server;
            this.idx = idx;
            this.stock = stock;
            stock.inv().forEach((k, v) -> left.merge(k, v, Integer::sum));
            stock.near().forEach((k, v) -> left.merge(k, v, Integer::sum));
        }

        /** Rough effort to get one of the item: 1 for something gathered, more for each crafting step and machine. */
        double cost(String item, int depth) {
            Double c = cost.get(item);
            if (c != null) return c;
            int nat = World.natural(server, item);
            double best = nat == 1 ? 0.5 : nat == 2 ? 3 : nat == 3 ? 400 : Double.MAX_VALUE;
            if (depth > 12) return best == Double.MAX_VALUE ? UNREACHABLE : best;
            if (busy.contains(item)) return best == Double.MAX_VALUE ? 1e6 : best;
            busy.add(item);
            Rec pick = null;
            for (Rec r : idx.made.getOrDefault(item, List.of())) {
                int outN = 0;
                for (St o : r.out()) if (o.id().equals(item) && o.chance() >= 1f) outN += o.n();
                if (outN <= 0 || !plannable(r, item)) continue;
                double pen = penalty(r.type()), sum = 0;
                for (Slot s : r.in()) {
                    double m = Double.MAX_VALUE;
                    for (int k = 0; k < s.opts().length && k < 24; k++) m = Math.min(m, cost(s.opts()[k], depth + 1));
                    sum += s.n() * m;
                    if (sum / outN + pen >= best) break;
                }
                // The station or machine is needed once, however many the recipe makes.
                double per = sum / outN + pen;
                if (per < best) {
                    best = per;
                    pick = r;
                }
            }
            busy.remove(item);
            // Nothing gatherable leads to it (no recipe, or only loops): a base material that comes from elsewhere.
            if (best >= 1e5) {
                best = UNREACHABLE;
                pick = null;
            }
            if (pick != null) chosen.put(item, pick);
            else chosen.remove(item);
            cost.put(item, best);
            return best;
        }

        void expand(String item, int need, int depth, List<String> path) {
            String pad = "  ".repeat(depth);
            int have = left.getOrDefault(item, 0);
            int take = Math.min(have, need);
            if (take > 0) {
                left.put(item, have - take);
                used.merge(item, take, Integer::sum);
            }
            int missing = need - take;
            line(pad + "• " + need + " " + Pack.name(item) + (take > 0 ? ", have " + take : "") + (missing == 0 ? " ✔" : ""));
            if (missing == 0) return;
            cost(item, 0);
            Rec r = chosen.get(item);
            List<String> here = new ArrayList<>(path);
            here.add(item);
            if (r == null || depth >= 10 || path.contains(item)) {
                String hint = World.gatherHint(server, item);
                tree.setLength(tree.length() - 1);
                line(", get " + missing + (hint.isEmpty() ? (idx.made.containsKey(item) ? " (no recipe chain leads to it from gatherable things, so it comes from somewhere else: see where_to_find)" : " (no recipe makes it, see where_to_find)") : " (" + hint + ")"));
                Integer at = gatherStep.get(item);
                if (at == null) {
                    gatherStep.put(item, steps.size());
                    steps.add("");
                    stepPath.add(here);
                }
                int total = gather.getOrDefault(item, 0) + missing;
                steps.set(gatherStep.get(item), "get " + total + " " + Pack.named(item) + (hint.isEmpty() ? "" : ": " + hint));
                gather.merge(item, missing, Integer::sum);
                return;
            }
            int outN = 0;
            for (St o : r.out()) if (o.id().equals(item) && o.chance() >= 1f) outN += o.n();
            int times = (missing + outN - 1) / outN;
            String h = how(r.type());
            stations.add(station(r.type()));
            tree.setLength(tree.length() - 1);
            line(", make " + missing + ": " + h + " ×" + times + " (recipe " + r.id() + (outN > 1 ? ", makes " + outN + " each" : "") + ")");
            if (!r.extra().isEmpty()) line(pad + "  also needs non item input: " + r.extra() + recipeFile(r));
            else if (penalty(r.type()) >= 3) {
                String j = json(server, r.id());
                if (!j.isEmpty()) line(pad + "  recipe file: " + j);
            }
            List<String> parts = new ArrayList<>();
            for (Slot s : r.in()) {
                String pickOpt = option(s);
                int n = s.n() * times;
                parts.add(n + " " + Pack.name(pickOpt) + others(s));
                if (lines < 150) expand(pickOpt, n, depth + 1, here);
            }
            int extraOut = times * outN - missing;
            if (extraOut > 0) left.merge(item, extraOut, Integer::sum);
            steps.add(h + " ×" + times + " to make " + missing + " " + Pack.named(item) + " from " + String.join(", ", parts));
            stepPath.add(here);
        }

        private String recipeFile(Rec r) {
            String j = json(server, r.id());
            return j.isEmpty() ? "" : " | recipe file: " + j;
        }

        /** Option the player has the most of, else the cheapest. */
        String option(Slot s) {
            String best = null;
            int most = 0;
            for (String o : s.opts()) {
                int h = left.getOrDefault(o, 0);
                if (h > most) {
                    most = h;
                    best = o;
                }
            }
            if (best != null) return best;
            double c = Double.MAX_VALUE;
            for (int k = 0; k < s.opts().length && k < 24; k++) {
                double x = cost(s.opts()[k], 1);
                if (x < c) {
                    c = x;
                    best = s.opts()[k];
                }
            }
            return best == null ? s.opts()[0] : best;
        }

        private void line(String s) {
            if (lines++ > 160) return;
            tree.append(s).append('\n');
        }
    }

    private static String others(Slot s) {
        int n = s.opts().length - 1;
        return n <= 0 ? "" : " (or " + n + (n == 1 ? " other)" : " others)");
    }

    // craft_tree

    static String tree(MinecraftServer server, UUID requester, String key, int count, String who) throws Exception {
        String item = Study.resolve(key.strip());
        if (item.startsWith("?")) return item.substring(1);
        if (!BuiltInRegistries.ITEM.containsKey(ResourceLocation.tryParse(item))) return "Unknown item " + item + ". Use search_registry to find its id.";
        Index idx = index(server);
        ServerPlayer p = player(server, requester, who, false);
        Stock st = stock(server, p);
        Plan plan = new Plan(server, idx, st);
        plan.expand(item, Math.max(1, count), 0, List.of());
        StringBuilder o = new StringBuilder("Crafting plan for ").append(count).append(' ').append(Pack.named(item));
        o.append(p == null ? ", nothing counted as owned (" + (who.isBlank() ? "no player online" : who + " is not online") + ")" : ", counting what " + st.who() + " carries and "
                + st.containers() + " containers within " + RADIUS + " blocks").append(".\n");
        o.append("Each line: amount needed, how much is already there, then how to get the rest. The cheapest route is picked ")
                .append("(crafting first, then furnaces, then machines); other routes exist, see get_recipes or what_processes.\n\n");
        o.append(plan.tree);
        if (plan.lines > 160) o.append("[tree cut, ask for a part of it]\n");
        if (!plan.gather.isEmpty()) {
            o.append("\nBase materials still missing: ");
            List<String> g = new ArrayList<>();
            plan.gather.forEach((k, v) -> g.add(v + " " + Pack.name(k)));
            o.append(String.join(", ", g)).append('\n');
        }
        if (!plan.used.isEmpty()) {
            List<String> u = new ArrayList<>();
            plan.used.forEach((k, v) -> u.add(v + " " + Pack.name(k) + where(st, k)));
            o.append("Uses what is already there: ").append(String.join(", ", u)).append('\n');
        }
        if (!plan.stations.isEmpty()) o.append("Stations and machines: ").append(String.join("; ", plan.stations)).append('\n');
        if (!plan.steps.isEmpty()) {
            o.append("\nSteps in order (").append(plan.steps.size()).append("):\n");
            for (int k = 0; k < plan.steps.size() && k < 40; k++) o.append(k + 1).append(". ").append(plan.steps.get(k)).append('\n');
        } else {
            o.append("\nEverything is already there.\n");
        }
        if (idx.fromFields > 0) o.append("\n(").append(idx.fromFields).append(" machine recipes were read from their own fields; inputs that are not items are named but not planned.)\n");
        return o.toString();
    }

    private static String where(Stock st, String k) {
        boolean inv = st.inv().getOrDefault(k, 0) > 0, near = st.near().getOrDefault(k, 0) > 0;
        return inv && near ? " (inventory and nearby containers)" : near ? " (nearby containers)" : "";
    }

    // what_processes

    static String processes(MinecraftServer server, String key, int limit) throws Exception {
        String item = Study.resolve(key.strip());
        if (item.startsWith("?")) return item.substring(1);
        Index idx = index(server);
        List<Rec> uses = idx.used.getOrDefault(item, List.of());
        List<Rec> makes = idx.made.getOrDefault(item, List.of());
        StringBuilder o = new StringBuilder();
        o.append(Pack.named(item)).append(": used by ").append(uses.size()).append(" recipes, made by ").append(makes.size()).append(".\n");
        group(o, server, "What it can be turned into or used for, by machine or station", uses, item, true, limit);
        group(o, server, "How it is made, by machine or station", makes, item, false, limit);
        if (uses.isEmpty() && makes.isEmpty()) o.append("\nNo loaded recipe uses or makes it. Check about_item and read_guide; some mods keep recipes in code or only show them in JEI.\n");
        return o.toString();
    }

    private static void group(StringBuilder o, MinecraftServer server, String title, List<Rec> rs, String item, boolean uses, int limit) {
        if (rs.isEmpty()) return;
        Map<String, List<Rec>> by = new TreeMap<>((a, b) -> {
            int c = Double.compare(penalty(a), penalty(b));
            return c != 0 ? c : a.compareTo(b);
        });
        for (Rec r : rs) by.computeIfAbsent(r.type(), k -> new ArrayList<>()).add(r);
        o.append('\n').append(title).append(" (").append(by.size()).append(by.size() == 1 ? " kind):\n" : " kinds):\n");
        int types = 0;
        for (var e : by.entrySet()) {
            if (types++ >= 40) {
                o.append("[").append(by.size() - 40).append(" more kinds]\n");
                break;
            }
            o.append("[").append(how(e.getKey())).append("] ").append(e.getValue().size()).append(e.getValue().size() == 1 ? " recipe\n" : " recipes\n");
            int k = 0;
            for (Rec r : e.getValue()) {
                if (k++ >= limit) {
                    o.append("  … ").append(e.getValue().size() - limit).append(" more\n");
                    break;
                }
                List<String> ins = new ArrayList<>();
                for (Slot s : r.in()) {
                    String first = s.opts()[0];
                    for (String x : s.opts()) if (x.equals(item)) first = x;
                    ins.add((s.n() > 1 ? s.n() + " " : "") + Pack.name(first) + others(s));
                }
                List<String> outs = new ArrayList<>();
                for (St s : r.out()) outs.add((s.n() > 1 ? s.n() + " " : "") + Pack.name(s.id()) + (s.chance() < 1f ? " (" + Math.round(s.chance() * 100) + "% chance)" : ""));
                o.append("  ").append(String.join(" + ", ins)).append(" → ").append(String.join(" + ", outs));
                if (!r.extra().isEmpty()) o.append("  [also ").append(r.extra()).append(']');
                o.append("  (").append(r.id()).append(")\n");
            }
        }
    }

    // next_step

    static String next(MinecraftServer server, UUID requester, boolean bot, String who, String goal, String questKey) throws Exception {
        ServerPlayer p = player(server, requester, who, true);
        if (goal != null && !goal.isBlank()) return step(server, p, goal.strip(), 1, "Goal: " + goal.strip(), List.of());
        Quests.Book b = Quests.book();
        if (b == null) return "This pack has no quest book. Give next_step a goal item, or use get_advancements for the vanilla goals.";
        Quests.Progress pr = KnowTools.progressFor(server, requester, bot, who);
        if (pr == null) return "Quest progress is not readable here (" + b.kind + "). Ask the player which quest they are on and give next_step that quest or a goal item.";
        Quests.Quest focus = null;
        if (questKey != null && !questKey.isBlank()) {
            String k = Pack.lower(questKey.strip());
            for (Quests.Quest q : b.quests.values()) if (q.id.equalsIgnoreCase(k) || Pack.lower(q.title).equals(k)) focus = q;
            if (focus == null) for (Quests.Quest q : b.quests.values()) if (Pack.lower(q.title).contains(k)) {
                focus = q;
                break;
            }
            if (focus == null) return "No quest matches \"" + questKey + "\".";
        }
        List<Quests.Quest> ready = new ArrayList<>();
        for (Quests.Chapter c : b.chapters) for (Quests.Quest q : c.quests) if (Quests.ready(b, pr, q)) ready.add(q);
        if (focus == null) {
            // The chapter the player is furthest into, its first ready quest that is not optional.
            double bestScore = -1;
            for (Quests.Chapter c : b.chapters) {
                long done = c.quests.stream().filter(q -> Quests.done(pr, q)).count();
                List<Quests.Quest> r = c.quests.stream().filter(q -> Quests.ready(b, pr, q)).toList();
                if (r.isEmpty()) continue;
                Quests.Quest first = r.stream().filter(q -> !q.optional).findFirst().orElse(r.get(0));
                boolean main = Pack.lower(c.group + " " + c.title).contains("main");
                double score = (main ? 2 : 0) + (done > 0 ? 1 : 0) + (double) done / Math.max(1, c.quests.size()) + (first.optional ? -1 : 0) - c.order * 1e-4;
                if (score > bestScore) {
                    bestScore = score;
                    focus = first;
                }
            }
        }
        if (focus == null) return "No quest is ready for " + pr.who() + " right now (" + pr.source() + "). Everything open is done or locked.";
        final Quests.Quest fq = focus;
        Quests.Chapter ch = b.chapters.stream().filter(x -> x.id.equals(fq.chapter)).findFirst().orElse(null);
        String head = "Focus quest: " + focus.title + (ch == null ? "" : " {" + ch.title + "}") + " id " + focus.id
                + (Quests.done(pr, focus) ? " [done]" : Quests.ready(b, pr, focus) ? " [ready]" : " [locked]") + " for " + pr.who() + ".";
        List<String> others = new ArrayList<>();
        for (Quests.Quest q : ready) if (q != focus && others.size() < 6) others.add(q.title);
        for (Quests.Task t : focus.tasks) {
            if (pr.has(t.id())) continue;
            long got = pr.tasks().getOrDefault(t.id(), 0L);
            long rest = Math.max(1, t.need() - got);
            String taskLine = "Open task: " + t.text() + (got > 0 ? " (" + got + "/" + t.need() + ")" : "");
            if (t.type().equals("item") && !t.item().isEmpty() && BuiltInRegistries.ITEM.containsKey(ResourceLocation.tryParse(t.item()))) {
                return step(server, p, t.item(), (int) Math.min(rest, 4096), head + "\n" + taskLine, others);
            }
            return head + "\n" + taskLine + "\nNext step: " + t.text() + ". Explain it in a sentence, use where_to_find or read_guide when the player needs to know where or how."
                    + tail(others);
        }
        return head + "\nAll its tasks look done; the player may only need to open the quest book to claim it." + tail(others);
    }

    private static String step(MinecraftServer server, ServerPlayer p, String key, int count, String head, List<String> others) throws Exception {
        String item = Study.resolve(key);
        if (item.startsWith("?")) return head + "\n" + item.substring(1);
        Index idx = index(server);
        Stock st = stock(server, p);
        Plan plan = new Plan(server, idx, st);
        plan.expand(item, Math.max(1, count), 0, List.of());
        StringBuilder o = new StringBuilder(head).append('\n');
        if (plan.steps.isEmpty()) {
            o.append("Next step: ").append(st.who().isEmpty() ? "the player" : st.who()).append(" already has ").append(count).append(' ')
                    .append(Pack.name(item)).append(where(st, item)).append("; hand it in or keep it in the inventory so the quest counts it.");
        } else {
            o.append("Next step: ").append(plan.steps.get(0)).append('\n');
            List<String> path = plan.stepPath.get(0);
            if (path.size() > 1) {
                List<String> chain = new ArrayList<>();
                for (int k = path.size() - 1; k >= 0; k--) chain.add(Pack.name(path.get(k)));
                o.append("Why: ").append(String.join(" → ", chain)).append('\n');
            }
            if (plan.steps.size() > 1) o.append("After it: ").append(plan.steps.size() - 1).append(" more steps (call next_step again when this one is done; craft_tree shows them all).\n");
        }
        o.append("\nTell the player only this step, in a sentence or two, then wait.");
        o.append(tail(others));
        return o.toString();
    }

    private static String tail(List<String> others) {
        return others.isEmpty() ? "" : "\nOther ready quests: " + String.join(", ", others) + ".";
    }
}
