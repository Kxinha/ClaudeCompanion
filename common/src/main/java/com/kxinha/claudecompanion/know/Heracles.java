package com.kxinha.claudecompanion.know;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Reads a Heracles quest book (config/heracles/quests/<group>/<id>.json and groups.txt for the order) into the
 * same shape as an FTB Quests book. Field names follow Heracles' own codecs (display, dependencies, tasks, rewards).
 */
final class Heracles {
    private Heracles() {}

    private static Quests.Book cached;
    private static long cachedStamp;

    static Path dir() {
        return Pack.configDir().resolve("heracles");
    }

    static synchronized Quests.Book book() {
        Path d = dir().resolve("quests");
        if (!Files.isDirectory(d)) return null;
        List<Path> files;
        try (Stream<Path> st = Files.walk(d, 3)) {
            files = st.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        } catch (IOException e) {
            return null;
        }
        long stamp = 0;
        for (Path p : files) {
            try {
                stamp += Files.getLastModifiedTime(p).toMillis() ^ p.hashCode();
            } catch (IOException ignored) {
            }
        }
        if (cached != null && cachedStamp == stamp) return cached;
        Quests.Book b = new Quests.Book();
        b.kind = "Heracles";
        Map<String, Quests.Chapter> groups = new LinkedHashMap<>();
        try {
            Path order = dir().resolve("groups.txt");
            if (Files.isRegularFile(order)) {
                for (String g : Files.readAllLines(order)) if (!g.isBlank()) group(groups, g.strip());
            }
        } catch (IOException ignored) {
        }
        for (Path f : files) {
            try {
                JsonObject o = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
                Quests.Quest q = new Quests.Quest();
                q.id = f.getFileName().toString().replace(".json", "");
                JsonObject disp = o.has("display") ? o.getAsJsonObject("display") : new JsonObject();
                q.title = comp(disp.get("title"));
                q.subtitle = comp(disp.get("subtitle"));
                if (disp.has("description") && disp.get("description").isJsonArray()) {
                    for (JsonElement l : disp.getAsJsonArray("description")) {
                        String t = Pack.text(l.isJsonPrimitive() ? l.getAsString() : comp(l)).replaceAll("<[^>]+>", "").replace("**", "").strip();
                        if (!t.isEmpty() || (!q.desc.isEmpty() && !q.desc.get(q.desc.size() - 1).isEmpty())) q.desc.add(t);
                    }
                }
                String g = f.getParent().equals(d) ? "Main" : f.getParent().getFileName().toString();
                if (disp.has("groups") && disp.get("groups").isJsonObject() && !disp.getAsJsonObject("groups").keySet().isEmpty()) {
                    g = disp.getAsJsonObject("groups").keySet().iterator().next();
                }
                if (o.has("dependencies") && o.get("dependencies").isJsonArray()) {
                    for (JsonElement x : o.getAsJsonArray("dependencies")) q.deps.add(x.getAsString());
                }
                if (o.has("tasks") && o.get("tasks").isJsonObject()) {
                    for (var e : o.getAsJsonObject("tasks").entrySet()) {
                        if (e.getValue().isJsonObject()) q.tasks.add(task(e.getKey(), e.getValue().getAsJsonObject()));
                    }
                }
                if (o.has("rewards") && o.get("rewards").isJsonObject()) {
                    for (var e : o.getAsJsonObject("rewards").entrySet()) {
                        if (e.getValue().isJsonObject()) q.rewards.add(reward(e.getValue().getAsJsonObject()));
                    }
                }
                if (q.title.isEmpty() || q.title.equals("New Quest")) q.title = q.tasks.isEmpty() ? q.id : q.tasks.get(0).title();
                Quests.Chapter c = group(groups, g);
                q.chapter = c.id;
                c.quests.add(q);
                b.quests.put(q.id, q);
            } catch (Exception ignored) {
                // A quest file Heracles itself would also refuse.
            }
        }
        int i = 0;
        for (Quests.Chapter c : groups.values()) {
            c.order = i++;
            b.chapters.add(c);
        }
        for (Quests.Quest q : b.quests.values()) for (String dep : q.deps) b.unlocks.computeIfAbsent(dep, k -> new ArrayList<>()).add(q);
        cached = b;
        cachedStamp = stamp;
        return b;
    }

    private static Quests.Chapter group(Map<String, Quests.Chapter> m, String name) {
        return m.computeIfAbsent(name, k -> {
            Quests.Chapter c = new Quests.Chapter();
            c.id = k;
            c.file = k;
            c.title = k;
            return c;
        });
    }

    /** A text component: a plain string, {"text": ...}, {"translate": ...} or a list of them. */
    private static String comp(JsonElement e) {
        if (e == null || e.isJsonNull()) return "";
        if (e.isJsonPrimitive()) return Pack.text(e.getAsString()).strip();
        return Pack.plain(e.toString()).strip();
    }

    private static String s(JsonObject o, String k) {
        JsonElement e = o.get(k);
        if (e == null) return "";
        if (e.isJsonPrimitive()) return e.getAsString();
        if (e.isJsonObject()) {
            JsonObject x = e.getAsJsonObject();
            for (String f : new String[]{"type", "id", "item", "entity"}) if (x.has(f) && x.get(f).isJsonPrimitive()) return x.get(f).getAsString();
        }
        if (e.isJsonArray() && e.getAsJsonArray().size() > 0) return e.getAsJsonArray().get(0).toString().replace("\"", "");
        return e.toString();
    }

    private static String thing(String id) {
        return id.startsWith("#") ? "anything tagged " + id : Pack.named(id);
    }

    private static Quests.Task task(String id, JsonObject o) {
        String type = s(o, "type").replace("heracles:", "");
        long n = o.has("amount") && o.get("amount").isJsonPrimitive() ? o.get("amount").getAsLong() : 1;
        String text = switch (type) {
            case "item" -> (n > 1 ? n + "x " : "") + thing(s(o, "item")) + (o.has("manual") && o.get("manual").getAsBoolean() ? ", handed in" : "");
            case "kill_entity" -> "kill " + n + "x " + thing(s(o, "entity"));
            case "advancement" -> "get the advancement " + s(o, "advancements");
            case "biome" -> "visit the biome " + s(o, "biomes");
            case "structure" -> "find the structure " + s(o, "structures");
            case "changed_dimension" -> "travel to " + s(o, "to");
            case "xp" -> "reach " + n + " xp " + s(o, "xptype").toLowerCase();
            case "recipe" -> "craft " + s(o, "recipes");
            case "location" -> "go to a place";
            case "check", "dummy" -> "click the checkmark in the quest";
            case "item_interaction", "item_use" -> "use " + thing(s(o, "item"));
            case "block_interaction" -> "right click " + thing(s(o, "block"));
            case "entity_interaction" -> "interact with " + thing(s(o, "entity"));
            case "stat" -> "stat " + s(o, "stat") + " to " + s(o, "target");
            default -> type;
        };
        String title = o.has("title") ? comp(o.get("title")) : "";
        return new Quests.Task(id, type, title.isEmpty() ? text : title + ": " + text, title.isEmpty() ? text : title, Math.max(1, n),
                type.equals("item") && !s(o, "item").startsWith("#") ? s(o, "item") : "");
    }

    private static String reward(JsonObject o) {
        String type = s(o, "type").replace("heracles:", "");
        return switch (type) {
            case "item" -> {
                JsonElement it = o.get("item");
                String id = it != null && it.isJsonObject() ? s(it.getAsJsonObject(), "id") : s(o, "item");
                long n = it != null && it.isJsonObject() && it.getAsJsonObject().has("count") ? it.getAsJsonObject().get("count").getAsLong() : 1;
                yield (n > 1 ? n + "x " : "") + thing(id);
            }
            case "xp" -> s(o, "amount") + " xp " + s(o, "xptype").toLowerCase();
            case "loottable" -> "loot from " + s(o, "loot_table");
            case "command" -> "a server command";
            case "select" -> "a choice of rewards";
            default -> type;
        };
    }
}
