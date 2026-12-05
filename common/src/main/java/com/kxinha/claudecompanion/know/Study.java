package com.kxinha.claudecompanion.know;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.google.gson.JsonObject;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Reading a mod or an item from the pack's own files, with every part labeled by where it came from, so Claude
 * explains from sources and not from memory.
 */
final class Study {
    private Study() {}

    private static final Pattern NUM = Pattern.compile("(\\d+)$");

    /** Orders keys so text_2 comes before text_10. */
    private static final Comparator<String> KEYS = (a, b) -> {
        Matcher ma = NUM.matcher(a), mb = NUM.matcher(b);
        if (ma.find() && mb.find() && a.substring(0, ma.start()).equals(b.substring(0, mb.start()))) {
            return Long.compare(Long.parseLong(ma.group(1)), Long.parseLong(mb.group(1)));
        }
        return a.compareTo(b);
    };

    // about_item

    static String item(JsonObject args) {
        String key = s(args, "item").strip();
        if (key.isEmpty()) throw new IllegalArgumentException("item is empty");
        String id = resolve(key);
        if (id.startsWith("?")) return id.substring(1);
        int c = id.indexOf(':');
        String ns = id.substring(0, c), path = id.substring(c + 1);
        String name = Pack.name(id);
        StringBuilder o = new StringBuilder();
        Pack.Mod mod = Pack.mods().get(ns);
        o.append(name).append(" (").append(id).append("), from ").append(mod != null ? mod.name() : ns).append('\n');

        List<String> texts = described(ns, path);
        o.append("\n[mod texts: tooltips and descriptions]\n");
        o.append(texts.isEmpty() ? "none\n" : String.join("\n", texts) + "\n");

        List<String> ponder = ponder(path);
        if (!ponder.isEmpty()) o.append("\n[Ponder scenes]\n").append(String.join("\n", ponder)).append('\n');

        ResourceLocation rl = ResourceLocation.tryParse(id);
        Item it = rl == null ? Items.AIR : BuiltInRegistries.ITEM.get(rl);
        if (it != Items.AIR) {
            List<String> tags = it.builtInRegistryHolder().tags().map(t -> "#" + t.location()).sorted().toList();
            if (!tags.isEmpty()) o.append("\n[item tags]\n").append(String.join(", ", tags)).append('\n');
            o.append("\n[recipes that make it]\n").append(KnowTools.recipes.apply(id, false)).append('\n');
            o.append("\n[recipes that use it]\n").append(KnowTools.recipes.apply(id, true)).append('\n');
        }

        List<Guides.Entry> g = Guides.about(id, name);
        if (!g.isEmpty()) {
            o.append("\n[guide book entries about it] (read with read_guide entry)\n");
            for (Guides.Entry e : g.subList(0, Math.min(8, g.size()))) o.append("- ").append(e.title()).append("  entry ").append(e.id()).append('\n');
            try {
                String first = Guides.read(g.get(0));
                o.append("\nFirst entry, ").append(g.get(0).title()).append(":\n").append(first.length() > 4000 ? first.substring(0, 4000) + " […]" : first).append('\n');
            } catch (Exception ignored) {
            }
        }

        Quests.Book b = Quests.book();
        if (b != null) {
            List<String> qs = new ArrayList<>();
            for (Quests.Chapter ch : b.chapters) {
                for (Quests.Quest q : ch.quests) {
                    if (q.tasks.stream().anyMatch(t -> t.text().contains(id)) || q.rewards.stream().anyMatch(r -> r.contains(id))) {
                        qs.add("- " + q.title + " {" + ch.title + "} id " + q.id);
                    }
                }
            }
            if (!qs.isEmpty()) o.append("\n[quests that ask for it or give it]\n").append(String.join("\n", qs.subList(0, Math.min(15, qs.size())))).append('\n');
        }
        List<String> js = KnowTools.scriptsMentioning(id, 8);
        if (!js.isEmpty()) o.append("\n[KubeJS lines that change it]\n").append(String.join("\n", js)).append('\n');
        return o.toString();
    }

    /** An id from an id or an English name. Starts with ? when it is an answer instead. */
    private static String resolve(String key) {
        if (key.contains(":")) return key.toLowerCase();
        String k = key.toLowerCase();
        List<String> near = new ArrayList<>();
        List<String> modded = new ArrayList<>();
        for (ResourceLocation r : BuiltInRegistries.ITEM.keySet()) {
            String n = Pack.name(r.toString()).toLowerCase();
            if (n.equals(k) || r.getPath().equals(k.replace(' ', '_'))) return r.toString();
            if (n.contains(k)) (r.getNamespace().equals("minecraft") ? near : modded).add(Pack.named(r.toString()));
        }
        modded.addAll(near);
        near = modded.size() > 25 ? modded.subList(0, 25) : modded;
        if (near.isEmpty()) return "?No item called \"" + key + "\". Use search_registry to find the id.";
        return "?Several items match, call again with the id: " + String.join(", ", near);
    }

    /** The mod's own texts about an item: lang keys under its item or block key, and JEI info naming it. */
    private static List<String> described(String ns, String path) {
        TreeMap<String, String> hits = new TreeMap<>(KEYS);
        String[] prefixes = {"item." + ns + "." + path + ".", "block." + ns + "." + path + "."};
        for (var e : Pack.langMap().entrySet()) {
            String k = e.getKey();
            boolean own = k.startsWith(prefixes[0]) || k.startsWith(prefixes[1]);
            boolean info = !own && (k.contains("jei") || k.contains(".info") || k.contains("desc") || k.contains("tooltip"))
                    && (k.endsWith("." + path) || k.contains("." + path + ".")) && k.contains(ns);
            if (own || info) hits.put(k, e.getValue());
        }
        List<String> out = new ArrayList<>();
        for (var e : hits.entrySet()) {
            String t = Pack.plain(e.getValue()).replace('\n', ' ').strip();
            if (t.isEmpty() || out.size() >= 40) continue;
            String label = e.getKey().replaceFirst("^(item|block)\\.[^.]+\\.[^.]+\\.", "");
            out.add("- " + label + ": " + t);
        }
        return out;
    }

    /** Ponder scene texts whose scene name is this item, in order. */
    private static List<String> ponder(String path) {
        TreeMap<String, String> hits = new TreeMap<>(KEYS);
        Pattern p = Pattern.compile("^[a-z0-9_]+\\.ponder\\." + Pattern.quote(path) + "(_[a-z0-9_]+)?\\.(header|text_\\d+)$");
        for (var e : Pack.langMap().entrySet()) if (p.matcher(e.getKey()).matches()) hits.put(e.getKey(), e.getValue());
        List<String> out = new ArrayList<>();
        for (var e : hits.entrySet()) {
            String k = e.getKey();
            String t = Pack.plain(e.getValue()).replace('\n', ' ').strip();
            out.add(k.endsWith(".header") ? "Scene: " + t : "  " + t);
            if (out.size() >= 60) break;
        }
        return out;
    }

    // read_config

    private static final List<String> CONFIG_EXT = List.of(".toml", ".json", ".json5", ".cfg", ".properties", ".snbt", ".yml", ".yaml", ".txt");

    /** Config files of a mod: display path to real path. */
    private static Map<String, Path> configs(MinecraftServer server, String mod) {
        Map<String, Path> out = new LinkedHashMap<>();
        String m = mod.toLowerCase();
        Path[][] roots = {
                {Pack.configDir(), Path.of("config")},
                {server.getWorldPath(LevelResource.ROOT).resolve("serverconfig"), Path.of("world", "serverconfig")},
                {Pack.gameDir().resolve("defaultconfigs"), Path.of("defaultconfigs")}};
        for (Path[] r : roots) {
            if (!Files.isDirectory(r[0])) continue;
            try (Stream<Path> st = Files.walk(r[0], 4)) {
                for (Path f : st.filter(Files::isRegularFile).sorted().toList()) {
                    String rel = r[0].relativize(f).toString().replace('\\', '/');
                    String low = rel.toLowerCase();
                    if (CONFIG_EXT.stream().noneMatch(low::endsWith)) continue;
                    String first = low.contains("/") ? low.substring(0, low.indexOf('/')) : low;
                    if (first.startsWith(m) || first.startsWith(m.replace("_", "")) || first.startsWith(m.replace("_", "-"))) {
                        out.put(r[1].resolve(rel).toString().replace('\\', '/'), f);
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    static String config(MinecraftServer server, JsonObject args) throws IOException {
        String mod = s(args, "mod").strip();
        String file = s(args, "file").strip();
        if (mod.isEmpty() && file.contains("/")) {
            String name = file.substring(file.lastIndexOf('/') + 1);
            mod = name.split("[-_.]")[0];
        }
        if (mod.isEmpty()) throw new IllegalArgumentException("mod is empty");
        Map<String, Path> files = configs(server, mod);
        if (files.isEmpty()) return "No config files for " + mod + " in config, world/serverconfig or defaultconfigs. The mod may have none, or uses another name; list_mods shows ids.";
        String search = s(args, "search").strip().toLowerCase();
        if (!file.isEmpty()) {
            Path f = files.get(file);
            if (f == null) return "Not one of this mod's config files. Its files: " + String.join(", ", files.keySet());
            return "[" + file + "]\n" + cut(Files.readString(f), 40_000);
        }
        if (!search.isEmpty()) {
            StringBuilder o = new StringBuilder();
            int hits = 0;
            for (var e : files.entrySet()) {
                List<String> lines;
                try {
                    lines = Files.readAllLines(e.getValue());
                } catch (IOException x) {
                    continue;
                }
                StringBuilder part = new StringBuilder();
                for (int n = 0; n < lines.size() && hits < 80; n++) {
                    String l = lines.get(n);
                    String t = l.strip();
                    if (t.startsWith("#") || t.startsWith("//") || !t.toLowerCase().contains(search)) continue;
                    int from = n;
                    while (from > 0 && n - from < 6 && lines.get(from - 1).strip().startsWith("#")) from--;
                    int to = n;
                    // A [section] header: also show the settings inside it.
                    if (t.startsWith("[")) {
                        while (to + 1 < lines.size() && to - n < 14 && !lines.get(to + 1).strip().startsWith("[")) to++;
                        while (to > n && lines.get(to).strip().startsWith("#")) to--;
                    }
                    for (int k = from; k <= to; k++) if (!lines.get(k).isBlank()) part.append(lines.get(k).strip()).append('\n');
                    n = to;
                    part.append('\n');
                    hits++;
                }
                if (part.length() > 0) o.append("[").append(e.getKey()).append("]\n").append(part);
            }
            return hits == 0 ? "No setting mentions \"" + search + "\" in " + String.join(", ", files.keySet()) : cut(o.toString(), 40_000);
        }
        StringBuilder o = new StringBuilder("Config files of " + mod + ":\n");
        for (var e : files.entrySet()) {
            long size = 0;
            try {
                size = Files.size(e.getValue());
            } catch (IOException ignored) {
            }
            o.append("- ").append(e.getKey()).append(" (").append(size / 1024 + 1).append(" KB)\n");
        }
        o.append("Read one with file, or look for settings with search. Files in world/serverconfig apply to this world, defaultconfigs are copied into new worlds.");
        return o.toString();
    }

    // study_mod

    static String mod(JsonObject args) throws IOException {
        String key = s(args, "mod").strip();
        String ns = key.contains(":") ? key.substring(0, key.indexOf(':')) : key.toLowerCase();
        Pack.Mod m = Pack.mods().get(ns);
        if (m == null) {
            for (Pack.Mod x : Pack.mods().values()) if (x.name().equalsIgnoreCase(key)) m = x;
            if (m != null) ns = m.id();
        }
        if (m == null && !KnowTools.namespaces().containsKey(ns)) return "No mod \"" + key + "\". Use list_mods or about_mod to find its id.";
        Path dir = Pack.gameDir().resolve("claudecompanion").resolve("studies");
        Path file = dir.resolve(ns.replaceAll("[^a-z0-9_.-]", "_") + ".md");
        String version = m != null ? m.version() : "";
        boolean refresh = args.has("refresh") && args.get("refresh").getAsBoolean();
        if (!refresh && Files.isRegularFile(file)) {
            String cached = Files.readString(file);
            if (cached.startsWith("<!-- " + ns + " " + version + " -->")) return "(cached study, refresh to rebuild)\n" + cached;
        }
        String mid = ns;
        StringBuilder o = new StringBuilder("<!-- " + ns + " " + version + " -->\n");
        o.append("Study of ").append(m != null ? m.name() : ns).append(", built from the files of this pack. Every part names its source.\n\n");
        JsonObject a = new JsonObject();
        a.addProperty("mod", ns);
        a.addProperty("items", 0);
        o.append("[mod metadata, registries, guide, quests, KubeJS]\n").append(KnowTools.aboutMod(a)).append('\n');

        // What the mod says about each of its items.
        Map<String, List<String>> perItem = new TreeMap<>();
        Pattern own = Pattern.compile("^(?:item|block)\\." + Pattern.quote(ns) + "\\.([a-z0-9_/]+)\\.(.+)$");
        List<String> loose = new ArrayList<>();
        for (var e : new TreeMap<>(Pack.langMap()).entrySet()) {
            String k = e.getKey();
            String t = Pack.plain(e.getValue()).replace('\n', ' ').strip();
            if (t.length() < 12) continue;
            Matcher mm = own.matcher(k);
            if (mm.matches()) {
                perItem.computeIfAbsent(mm.group(1), x -> new ArrayList<>()).add(t);
            } else if ((k.startsWith(ns + ".") || k.contains("." + ns + ".")) && !k.contains(".ponder.") && !k.startsWith("book.") && t.length() >= 30
                    && (k.contains("tooltip") || k.contains("desc") || k.contains("info") || k.contains("jei") || k.contains("hint") || k.contains("tip"))) {
                loose.add(t);
            }
        }
        if (!perItem.isEmpty()) {
            o.append("[mod texts per item: tooltips and descriptions]\n");
            int chars = 0;
            for (var e : perItem.entrySet()) {
                String line = "- " + Pack.name(ns + ":" + e.getKey()) + " (" + e.getKey() + "): " + String.join(" ", e.getValue().subList(0, Math.min(3, e.getValue().size())));
                if (line.length() > 400) line = line.substring(0, 400) + "…";
                o.append(line).append('\n');
                chars += line.length();
                if (chars > 18_000) {
                    o.append("[more items, use about_item for the rest]\n");
                    break;
                }
            }
            o.append('\n');
        }
        if (!loose.isEmpty()) {
            o.append("[other mod texts: JEI info, hints, descriptions]\n");
            int chars = 0;
            for (String t : loose) {
                String line = "- " + (t.length() > 300 ? t.substring(0, 300) + "…" : t);
                o.append(line).append('\n');
                chars += line.length();
                if (chars > 8_000) break;
            }
            o.append('\n');
        }
        List<String> scenes = new ArrayList<>();
        for (var e : Pack.langMap().entrySet()) {
            if (e.getKey().startsWith(mid + ".ponder.") && e.getKey().endsWith(".header")) scenes.add(Pack.plain(e.getValue()));
        }
        if (!scenes.isEmpty()) {
            scenes.sort(String.CASE_INSENSITIVE_ORDER);
            o.append("[Ponder scenes] ").append(String.join("; ", scenes.subList(0, Math.min(120, scenes.size())))).append("\n\n");
        }
        Map<String, List<String>> cats = new TreeMap<>();
        for (Guides.Entry e : Guides.all()) if (e.ns().equals(mid)) cats.computeIfAbsent(e.book() + " / " + e.category(), x -> new ArrayList<>()).add(e.title());
        if (!cats.isEmpty()) {
            o.append("[guide book contents] (read entries with read_guide)\n");
            cats.forEach((k, v) -> o.append("- ").append(k).append(": ").append(String.join(", ", v.subList(0, Math.min(40, v.size())))).append('\n'));
            o.append('\n');
        }
        Quests.Book b = Quests.book();
        if (b != null) {
            List<String> qs = new ArrayList<>();
            for (Quests.Chapter ch : b.chapters) {
                for (Quests.Quest q : ch.quests) {
                    if (q.icon.contains(mid + ":") || q.tasks.stream().anyMatch(t -> t.text().contains(mid + ":"))) qs.add(q.title + " {" + ch.title + "}");
                }
            }
            if (!qs.isEmpty()) o.append("[quests about it] ").append(String.join("; ", qs.subList(0, Math.min(80, qs.size())))).append("\n\n");
        }
        String text = cut(o.toString(), 55_000);
        try {
            Files.createDirectories(dir);
            Files.writeString(file, text);
        } catch (IOException ignored) {
        }
        return text + "\nConfig files: call read_config with mod " + mid + ".";
    }

    private static String cut(String t, int max) {
        return t.length() > max ? t.substring(0, max) + "\n[cut, ask for a part]" : t;
    }

    private static String s(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }
}
