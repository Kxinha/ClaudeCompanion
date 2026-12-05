package com.kxinha.claudecompanion.know;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * Where things come from in this world: the ore and plant features of world generation (with their height, count and
 * biomes, read from the live registries so mod configs and biome modifiers are included) and the loot tables of
 * blocks, mobs, chests and fishing, read from the loaded data packs.
 */
public final class World {
    private World() {}

    private static final Pattern ID = Pattern.compile("\"([a-z0-9_.-]+:[a-z0-9_/.-]+)\"");

    /** A configured feature with the placed features that put it in the world. */
    record Feature(String id, String config, Set<String> blocks, Set<String> refs) {}

    record Placement(String id, String feature, String placement) {}

    static final class Index {
        final Map<String, Feature> configured = new HashMap<>();
        final Map<String, Placement> placed = new HashMap<>();
        /** Block id to the configured features that place it. */
        final Map<String, List<String>> blockFeatures = new HashMap<>();
        /** Configured feature id to the placed features in biomes that lead to it (directly or through another feature). */
        final Map<String, Set<String>> roots = new HashMap<>();
        /** Placed feature id to its biomes. */
        final Map<String, Set<String>> biomes = new HashMap<>();
        final Map<String, String> biomeDim = new HashMap<>();
        final Map<String, Integer> dimBiomes = new HashMap<>();
        /** Item id to loot table ids that drop it as an item entry. */
        final Map<String, List<String>> loot = new HashMap<>();
        /** Item id to loot modifiers (Forge and NeoForge global loot modifiers) that mention it. */
        final Map<String, List<String>> modifiers = new HashMap<>();
        final Set<String> worldgenBlocks = new HashSet<>();
        int tables;
        String error = "";
    }

    private static volatile Index index;
    private static volatile Object stamp;
    private static final Object LOCK = new Object();

    static Index index(MinecraftServer server) {
        Object s = server.getResourceManager();
        Index i = index;
        if (i != null && stamp == s) return i;
        synchronized (LOCK) {
            if (index != null && stamp == s) return index;
            Index n = new Index();
            try {
                worldgen(server, n);
            } catch (Throwable e) {
                n.error += "World generation not read: " + e + ". ";
            }
            try {
                loot(server, n);
            } catch (Throwable e) {
                n.error += "Loot tables not read: " + e + ". ";
            }
            index = n;
            stamp = s;
            return n;
        }
    }

    private static void worldgen(MinecraftServer server, Index n) {
        var access = server.registryAccess();
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, access);
        Registry<ConfiguredFeature<?, ?>> cfs = access.registryOrThrow(Registries.CONFIGURED_FEATURE);
        Registry<PlacedFeature> pfs = access.registryOrThrow(Registries.PLACED_FEATURE);
        Set<String> cfIds = new HashSet<>(), pfIds = new HashSet<>();
        cfs.keySet().forEach(k -> cfIds.add(k.toString()));
        pfs.keySet().forEach(k -> pfIds.add(k.toString()));
        for (var e : cfs.entrySet()) {
            String id = e.getKey().location().toString();
            String json;
            try {
                json = ConfiguredFeature.DIRECT_CODEC.encodeStart(ops, e.getValue()).result().map(JsonElement::toString).orElse("");
            } catch (Throwable t) {
                json = "";
            }
            Set<String> blocks = new LinkedHashSet<>(), refs = new LinkedHashSet<>();
            placedBlocks(json, blocks);
            Matcher m = ID.matcher(json);
            while (m.find()) {
                String x = m.group(1);
                if (!x.equals(id) && (cfIds.contains(x) || pfIds.contains(x))) refs.add(x);
            }
            n.configured.put(id, new Feature(id, json, blocks, refs));
            for (String b : blocks) n.blockFeatures.computeIfAbsent(b, k -> new ArrayList<>()).add(id);
        }
        for (var e : pfs.entrySet()) {
            String id = e.getKey().location().toString();
            PlacedFeature pf = e.getValue();
            String feat = pf.feature().unwrapKey().map(k -> k.location().toString()).orElse("");
            String placement = "";
            try {
                JsonElement j = PlacedFeature.DIRECT_CODEC.encodeStart(ops, pf).result().orElse(null);
                if (j != null && j.isJsonObject()) {
                    JsonObject o = j.getAsJsonObject();
                    if (o.has("placement")) placement = compact(o.get("placement"));
                    if (feat.isEmpty() && o.has("feature") && o.get("feature").isJsonPrimitive()) feat = o.get("feature").getAsString();
                }
            } catch (Throwable ignored) {
            }
            if (feat.isEmpty()) {
                // Inline feature: index it under the placed id.
                try {
                    String json = ConfiguredFeature.DIRECT_CODEC.encodeStart(ops, pf.feature().value()).result().map(JsonElement::toString).orElse("");
                    Set<String> blocks = new LinkedHashSet<>(), refs = new LinkedHashSet<>();
                    placedBlocks(json, blocks);
                    Matcher m = ID.matcher(json);
                    while (m.find()) if (cfIds.contains(m.group(1)) || pfIds.contains(m.group(1))) refs.add(m.group(1));
                    feat = "inline:" + id;
                    n.configured.put(feat, new Feature(feat, json, blocks, refs));
                    for (String b : blocks) n.blockFeatures.computeIfAbsent(b, k -> new ArrayList<>()).add(feat);
                } catch (Throwable ignored) {
                }
            }
            n.placed.put(id, new Placement(id, feat, placement));
        }
        // Biomes and the dimensions that use them.
        for (ServerLevel lvl : server.getAllLevels()) {
            String dim = lvl.dimension().location().toString();
            int c = 0;
            for (Holder<Biome> b : lvl.getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
                String bid = b.unwrapKey().map(k -> k.location().toString()).orElse("");
                if (bid.isEmpty()) continue;
                n.biomeDim.putIfAbsent(bid, dim);
                c++;
            }
            n.dimBiomes.put(dim, c);
        }
        Registry<Biome> biomes = access.registryOrThrow(Registries.BIOME);
        for (var e : biomes.entrySet()) {
            String bid = e.getKey().location().toString();
            for (HolderSet<PlacedFeature> step : e.getValue().getGenerationSettings().features()) {
                for (Holder<PlacedFeature> h : step) {
                    String pid = h.unwrapKey().map(k -> k.location().toString()).orElse("");
                    if (!pid.isEmpty()) n.biomes.computeIfAbsent(pid, k -> new LinkedHashSet<>()).add(bid);
                }
            }
        }
        // Follow each biome feature down to the configured features it uses (trees use random selectors and so on).
        for (String pid : n.biomes.keySet()) {
            Deque<String> q = new ArrayDeque<>();
            Set<String> seen = new HashSet<>();
            q.add(pid);
            int depth = 0;
            while (!q.isEmpty() && depth++ < 200) {
                String x = q.poll();
                if (!seen.add(x)) continue;
                Placement p = n.placed.get(x);
                String cf = p != null ? p.feature() : x;
                Feature f = n.configured.get(cf);
                if (f == null) continue;
                n.roots.computeIfAbsent(cf, k -> new LinkedHashSet<>()).add(pid);
                q.addAll(f.refs());
            }
        }
        for (var e : n.blockFeatures.entrySet()) {
            for (String cf : e.getValue()) {
                if (n.roots.containsKey(cf)) {
                    n.worldgenBlocks.add(e.getKey());
                    break;
                }
            }
        }
    }

    private static void loot(MinecraftServer server, Index n) {
        var rm = server.getResourceManager();
        Map<ResourceLocation, Resource> tables = new HashMap<>();
        String dir = "loot_tables";
        for (String d : new String[]{"loot_tables", "loot_table"}) {
            Map<ResourceLocation, Resource> m = rm.listResources(d, p -> p.getPath().endsWith(".json"));
            if (!m.isEmpty()) {
                tables = m;
                dir = d;
                break;
            }
        }
        for (var e : tables.entrySet()) {
            String path = e.getKey().getPath();
            String id = e.getKey().getNamespace() + ":" + path.substring(dir.length() + 1, path.length() - 5);
            try (Reader r = new InputStreamReader(e.getValue().open(), StandardCharsets.UTF_8)) {
                JsonElement j = JsonParser.parseReader(r);
                Set<String> items = new LinkedHashSet<>();
                entries(j, items, 0);
                for (String it : items) n.loot.computeIfAbsent(it, k -> new ArrayList<>()).add(id);
                n.tables++;
            } catch (Throwable ignored) {
            }
        }
        for (var e : rm.listResources("loot_modifiers", p -> p.getPath().endsWith(".json")).entrySet()) {
            String path = e.getKey().getPath();
            String id = e.getKey().getNamespace() + ":" + path.substring("loot_modifiers/".length(), path.length() - 5);
            if (id.endsWith(":global_loot_modifiers")) continue;
            try (Reader r = new InputStreamReader(e.getValue().open(), StandardCharsets.UTF_8)) {
                String text = JsonParser.parseReader(r).toString();
                Matcher m = ID.matcher(text);
                Set<String> seen = new HashSet<>();
                while (m.find()) {
                    ResourceLocation rl = ResourceLocation.tryParse(m.group(1));
                    if (rl != null && BuiltInRegistries.ITEM.containsKey(rl) && !m.group(1).equals("minecraft:air") && seen.add(m.group(1))) {
                        n.modifiers.computeIfAbsent(m.group(1), k -> new ArrayList<>()).add(id);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** Blocks a feature places: block ids in its config, except in the lists of blocks it may replace or grow on. */
    private static void placedBlocks(String json, Set<String> out) {
        if (json.isEmpty()) return;
        try {
            blocksIn(JsonParser.parseString(json), out, 0);
        } catch (Exception ignored) {
        }
    }

    private static void blocksIn(JsonElement e, Set<String> out, int depth) {
        if (depth > 40 || e == null) return;
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) blocksIn(x, out, depth + 1);
        } else if (e.isJsonObject()) {
            for (var en : e.getAsJsonObject().entrySet()) {
                String k = en.getKey().toLowerCase(java.util.Locale.ROOT);
                if (k.equals("target") || k.contains("replace") || k.contains("place_on") || k.contains("predicate") || k.contains("grow_through")
                        || k.contains("matching") || k.contains("ignore") || k.contains("check") || k.contains("filter")) continue;
                blocksIn(en.getValue(), out, depth + 1);
            }
        } else if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            String x = e.getAsString();
            ResourceLocation rl = x.contains(":") ? ResourceLocation.tryParse(x) : null;
            if (rl != null && !x.equals("minecraft:air") && BuiltInRegistries.BLOCK.containsKey(rl)) out.add(x);
        }
    }

    /** Item entries of a loot table: objects whose type is an item entry, with their name. */
    private static void entries(JsonElement j, Set<String> out, int depth) {
        if (depth > 30 || j == null) return;
        if (j.isJsonArray()) {
            for (JsonElement x : j.getAsJsonArray()) entries(x, out, depth + 1);
            return;
        }
        if (!j.isJsonObject()) return;
        JsonObject o = j.getAsJsonObject();
        String type = o.has("type") && o.get("type").isJsonPrimitive() ? o.get("type").getAsString() : "";
        if ((type.equals("minecraft:item") || type.equals("item")) && o.has("name") && o.get("name").isJsonPrimitive()) {
            // An entry that needs a tool (silk touch, shears) is the block itself, not what mining it gives.
            String cond = o.has("conditions") ? o.get("conditions").toString() : "";
            if (!(cond.contains("match_tool") && !cond.contains("inverted"))) out.add(o.get("name").getAsString());
        }
        for (var e : o.entrySet()) {
            if (e.getKey().equals("conditions") || e.getKey().equals("predicate") || e.getKey().equals("predicates")) continue;
            if (e.getValue().isJsonObject() || e.getValue().isJsonArray()) entries(e.getValue(), out, depth + 1);
        }
    }

    /** Short JSON with the minecraft: prefix and quotes dropped. */
    static String compact(JsonElement e) {
        String s = e.toString().replace("\"minecraft:", "\"").replace("\"", "");
        return s.length() > 420 ? s.substring(0, 420) + "…" : s;
    }

    // How easy an item is to get without crafting, used by the crafting planner.

    /** A world generated block that gives itself when mined without silk touch or shears. */
    private static boolean dropsItself(Index n, String item) {
        if (!n.worldgenBlocks.contains(item)) return false;
        int c = item.indexOf(':');
        String own = item.substring(0, c) + ":blocks/" + item.substring(c + 1);
        List<String> tables = n.loot.getOrDefault(item, List.of());
        if (tables.contains(own)) return true;
        // No loot table of its own that names something else: treat it as gathered as is.
        for (List<String> l : n.loot.values()) if (l.contains(own)) return false;
        return true;
    }

    /**
     * 1 when a world generated block is it or drops it, 2 when a mob drops it, 3 when another block that is not world
     * generation drops it (a crystal cluster in a meteorite), 0 otherwise.
     */
    static int natural(MinecraftServer server, String item) {
        Index n = index(server);
        if (dropsItself(n, item)) return 1;
        int best = 0;
        boolean other = false;
        for (String t : n.loot.getOrDefault(item, List.of())) {
            int c = t.indexOf(':');
            String ns = t.substring(0, c), path = t.substring(c + 1);
            if (path.startsWith("blocks/")) {
                String b = ns + ":" + path.substring(7);
                if (placedForm(b, item)) continue;
                if (n.worldgenBlocks.contains(b)) return 1;
                other = true;
            } else if (path.startsWith("entities/")) best = 2;
        }
        return best != 0 ? best : other ? 3 : 0;
    }

    /** Short text for the crafting planner: how this raw item is gathered. */
    static String gatherHint(MinecraftServer server, String item) {
        Index n = index(server);
        if (dropsItself(n, item)) return "found in the world, where_to_find tells where";
        List<String> mine = new ArrayList<>(), kill = new ArrayList<>(), other = new ArrayList<>();
        for (String t : n.loot.getOrDefault(item, List.of())) {
            int c = t.indexOf(':');
            String ns = t.substring(0, c), path = t.substring(c + 1);
            if (path.startsWith("blocks/")) {
                String b = ns + ":" + path.substring(7);
                if (placedForm(b, item) || b.contains(":potted_") || b.contains("infested_")) continue;
                if (n.worldgenBlocks.contains(b)) mine.add("mine " + Pack.name(b));
                else other.add("break " + Pack.name(b));
            } else if (path.startsWith("entities/")) kill.add("kill " + Pack.name(ns + ":" + path.substring(9)));
        }
        List<String> from = new ArrayList<>(mine);
        from.addAll(kill);
        from.addAll(other);
        return String.join(", ", from.size() > 3 ? from.subList(0, 3) : from);
    }

    // where_to_find

    static String find(MinecraftServer server, String key) {
        String item = Study.resolve(key.strip());
        if (item.startsWith("?")) return item.substring(1);
        if (!BuiltInRegistries.ITEM.containsKey(ResourceLocation.tryParse(item))) return "Unknown item " + item + ". Use search_registry to find its id.";
        Index n = index(server);
        StringBuilder o = new StringBuilder("Where to get ").append(Pack.named(item)).append(", from this world's loaded data (")
                .append(n.tables).append(" loot tables, ").append(n.placed.size()).append(" placed features):\n");
        if (!n.error.isEmpty()) o.append(n.error).append('\n');
        Map<String, List<String>> byKind = new TreeMap<>();
        for (String t : n.loot.getOrDefault(item, List.of())) {
            int c = t.indexOf(':');
            String ns = t.substring(0, c), path = t.substring(c + 1);
            int s = path.indexOf('/');
            String kind = s < 0 ? "other" : path.substring(0, s);
            byKind.computeIfAbsent(kind, k -> new ArrayList<>()).add(t);
        }
        // The blocks that drop it, then where those blocks generate.
        Set<String> sources = new LinkedHashSet<>();
        Item it = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(item));
        if (it instanceof BlockItem bi) sources.add(BuiltInRegistries.BLOCK.getKey(bi.getBlock()).toString());
        List<String> dropBlocks = new ArrayList<>();
        for (String t : byKind.getOrDefault("blocks", List.of())) {
            int c = t.indexOf(':');
            String b = t.substring(0, c) + ":" + t.substring(c + 1 + 7);
            ResourceLocation brl = ResourceLocation.tryParse(b);
            if (brl == null || !BuiltInRegistries.BLOCK.containsKey(brl)) {
                byKind.computeIfAbsent("other", k -> new ArrayList<>()).add(t);
                continue;
            }
            if (!sources.contains(b)) dropBlocks.add(b);
            sources.add(b);
        }
        if (!dropBlocks.isEmpty()) {
            o.append("\nDropped when these blocks are broken (block loot tables):\n");
            for (int k = 0; k < dropBlocks.size() && k < 25; k++) o.append("- ").append(Pack.named(dropBlocks.get(k))).append('\n');
            if (dropBlocks.size() > 25) o.append("- and ").append(dropBlocks.size() - 25).append(" more\n");
        }
        Map<String, List<String>> byFeature = new LinkedHashMap<>();
        for (String b : sources) {
            for (String cf : n.blockFeatures.getOrDefault(b, List.of())) {
                if (n.roots.getOrDefault(cf, Set.of()).isEmpty()) continue;
                List<String> l = byFeature.computeIfAbsent(cf, k -> new ArrayList<>());
                if (!l.contains(b)) l.add(b);
            }
        }
        // Features in the most biomes first.
        List<Map.Entry<String, List<String>>> feats = new ArrayList<>(byFeature.entrySet());
        feats.sort((x, y) -> Integer.compare(spread(n, y.getKey()), spread(n, x.getKey())));
        byFeature = new LinkedHashMap<>();
        for (var e : feats) byFeature.put(e.getKey(), e.getValue());
        int shown = 0;
        StringBuilder wg = new StringBuilder();
        for (var fe : byFeature.entrySet()) {
            String cf = fe.getKey();
            if (shown++ >= 4) {
                List<String> rest = new ArrayList<>(byFeature.keySet()).subList(4, byFeature.size());
                wg.append("- also in ").append(rest.size()).append(" more features: ")
                        .append(String.join(", ", rest.stream().limit(15).map(x -> x.startsWith("inline:") ? x.substring(7) : x).toList()))
                        .append(rest.size() > 15 ? " …" : "").append('\n');
                break;
            }
            Set<String> roots = n.roots.get(cf);
            Feature f = n.configured.get(cf);
            wg.append("- ").append(String.join(" and ", fe.getValue().stream().map(Pack::name).toList())).append(", feature ")
                    .append(cf.startsWith("inline:") ? cf.substring(7) : cf).append('\n');
            JsonObject cfg = null;
            try {
                if (f != null && !f.config().isEmpty()) cfg = JsonParser.parseString(f.config()).getAsJsonObject();
            } catch (Exception ignored) {
            }
            if (cfg != null) wg.append("  config: ").append(compact(cfg)).append('\n');
            int r = 0;
            for (String pid : roots) {
                if (r++ >= 3) {
                    wg.append("  (").append(roots.size() - 3).append(" more placements)\n");
                    break;
                }
                Placement p = n.placed.get(pid);
                wg.append("  placed as ").append(pid);
                if (p != null && !p.feature().equals(cf)) wg.append(" (through ").append(p.feature()).append(')');
                wg.append('\n');
                if (p != null && !p.placement().isEmpty()) wg.append("  placement: ").append(p.placement()).append('\n');
                wg.append("  biomes: ").append(biomes(n, n.biomes.getOrDefault(pid, Set.of()))).append('\n');
            }
            String type = cfg != null && cfg.has("type") && cfg.get("type").isJsonPrimitive() ? cfg.get("type").getAsString() : "";
            String placement = "";
            for (String pid : roots) placement += n.placed.containsKey(pid) ? n.placed.get(pid).placement() : "";
            String modType = !type.isEmpty() && !type.startsWith("minecraft:") ? type : "";
            java.util.regex.Matcher mt = Pattern.compile("type:([a-z0-9_.-]+):").matcher(placement);
            while (modType.isEmpty() && mt.find()) modType = mt.group(1) + ":";
            if (!modType.isEmpty()) {
                wg.append("  (uses ").append(modType.substring(0, modType.indexOf(':'))).append("'s own world generation types, so the numbers may be in its config: read_config ")
                        .append(modType.substring(0, modType.indexOf(':'))).append(" with search ore)\n");
            }
        }
        if (wg.length() > 0) {
            o.append("\nWorld generation (count is per chunk, height_range is the y range, rarity_filter is 1 in N chunks):\n").append(wg);
        } else if (!sources.isEmpty()) {
            o.append("\nNo world generation feature places ").append(String.join(" or ", sources.stream().limit(4).map(Pack::name).toList()))
                    .append(" (it may still appear inside structures, which are not read here).\n");
        }
        section(o, "Mob drops (entity loot tables)", byKind.remove("entities"), "entities/");
        section(o, "Chest loot in structures", byKind.remove("chests"), "chests/");
        section(o, "Archaeology (brushing suspicious sand or gravel)", byKind.remove("archaeology"), "archaeology/");
        section(o, "Gameplay loot (fishing, cat and villager gifts, piglin bartering)", byKind.remove("gameplay"), "gameplay/");
        byKind.remove("blocks");
        for (var e : byKind.entrySet()) section(o, "Other loot tables (" + e.getKey() + ")", e.getValue(), "");
        List<String> mods = n.modifiers.getOrDefault(item, List.of());
        if (!mods.isEmpty()) {
            o.append("\nGlobal loot modifiers that mention it (mods adding it to existing loot): ").append(String.join(", ", mods.size() > 12 ? mods.subList(0, 12) : mods)).append('\n');
        }
        List<String> kube = KnowTools.scriptsMentioning(item, 40).stream().filter(l -> l.toLowerCase().contains("loot")).limit(8).toList();
        if (!kube.isEmpty()) o.append("\nKubeJS loot lines that mention it:\n").append(String.join("\n", kube)).append('\n');
        int made = Craft.madeBy(server, item);
        if (made > 0) o.append("\n").append(made).append(" recipes make it; craft_tree plans the cheapest way.\n");
        if (o.indexOf("\n-") < 0 && made == 0) o.append("\nNothing in the loaded loot tables, world generation or recipes gives it. It may come from a structure, a trade, a mod's code or a script; check about_item and read_guide.\n");
        return o.toString();
    }

    /** The block is just the item placed down (redstone wire for redstone, a wall torch for a torch). */
    private static boolean placedForm(String block, String item) {
        if (block.equals(item)) return true;
        ResourceLocation rl = ResourceLocation.tryParse(block);
        // A table under blocks/ that is not a block (AE2's blocks/chests/meteorite) is skipped like a placed form.
        if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) return true;
        return BuiltInRegistries.ITEM.getKey(BuiltInRegistries.BLOCK.get(rl).asItem()).toString().equals(item);
    }

    private static int spread(Index n, String cf) {
        Set<String> all = new HashSet<>();
        for (String pid : n.roots.getOrDefault(cf, Set.of())) all.addAll(n.biomes.getOrDefault(pid, Set.of()));
        return all.size();
    }

    private static void section(StringBuilder o, String title, List<String> ids, String strip) {
        if (ids == null || ids.isEmpty()) return;
        o.append('\n').append(title).append(":\n");
        for (int k = 0; k < ids.size() && k < 20; k++) {
            String t = ids.get(k);
            o.append("- ").append(t);
            if (strip.equals("entities/")) {
                int c = t.indexOf(':');
                String e = t.substring(0, c) + ":" + t.substring(c + 1 + strip.length());
                String nm = Pack.name(e);
                if (!nm.equals(e)) o.append(" (").append(nm).append(')');
            }
            o.append('\n');
        }
        if (ids.size() > 20) o.append("- and ").append(ids.size() - 20).append(" more\n");
    }

    private static String biomes(Index n, Set<String> bs) {
        if (bs.isEmpty()) return "none listed";
        Map<String, List<String>> per = new LinkedHashMap<>();
        for (String b : bs) per.computeIfAbsent(n.biomeDim.getOrDefault(b, "biomes no dimension of this world uses"), k -> new ArrayList<>()).add(b);
        List<String> parts = new ArrayList<>();
        for (var e : per.entrySet()) {
            int all = n.dimBiomes.getOrDefault(e.getKey(), -1);
            List<String> l = e.getValue();
            if (all > 0 && l.size() >= all) parts.add(e.getKey() + " (all " + all + " biomes)");
            else if (l.size() > 8) parts.add(e.getKey() + " (" + l.size() + (all > 0 ? " of " + all : "") + " biomes, like " + String.join(", ", l.subList(0, 5).stream().map(World::biomeName).toList()) + ")");
            else parts.add(e.getKey() + " (" + String.join(", ", l.stream().map(World::biomeName).toList()) + ")");
        }
        return String.join("; ", parts);
    }

    private static String biomeName(String id) {
        String t = Pack.tr("biome." + id.replace(':', '.'));
        return t != null ? t : id;
    }
}
