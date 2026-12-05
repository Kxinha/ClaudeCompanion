package com.kxinha.claudecompanion.know;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Reads an FTB Quests book from config/ftbquests/quests the way the quest screen shows it, and a team's progress,
 * live from FTB Quests when it is loaded or else from the saved team file.
 */
public final class Quests {
    private Quests() {}

    /** item is the plain item id of an item task (empty for tags, filters and other task types). */
    public record Task(String id, String type, String text, String title, long need, String item) {
        public Task(String id, String type, String text, String title, long need) {
            this(id, type, text, title, need, "");
        }
    }

    public static final class Quest {
        public String id, chapter, title = "", subtitle = "", icon = "";
        public List<String> desc = new ArrayList<>();
        public List<String> deps = new ArrayList<>();
        public List<Task> tasks = new ArrayList<>();
        public List<String> rewards = new ArrayList<>();
        public boolean optional, anyDep, repeat;
    }

    public static final class Chapter {
        public String id, file, title = "", group = "", subtitle = "";
        public int order;
        public List<Quest> quests = new ArrayList<>();
    }

    public static final class Book {
        public String title = "";
        /** FTB Quests or Heracles. Progress is only read for FTB Quests. */
        public String kind = "FTB Quests";
        public final List<Chapter> chapters = new ArrayList<>();
        public final Map<String, Quest> quests = new LinkedHashMap<>();
        public final Map<String, String> groups = new HashMap<>();
        public final Map<String, List<Quest>> unlocks = new HashMap<>();
        long stamp;
    }

    /** Ids (quests and tasks) that are done, and progress per task. */
    public record Progress(String who, String source, Set<String> done, Map<String, Long> tasks) {
        boolean has(String id) {
            return done.contains(id);
        }
    }

    private static Book cached;

    public static Path dir() {
        return Pack.configDir().resolve("ftbquests").resolve("quests");
    }

    /** The parsed book, or null when the pack has no FTB Quests book. Re-read when a file changes. */
    public static synchronized Book book() {
        Path d = dir();
        if (!Files.isDirectory(d.resolve("chapters"))) return Heracles.book();
        long stamp = stamp(d);
        if (cached != null && cached.stamp == stamp) return cached;
        Book b = new Book();
        b.stamp = stamp;
        Map<String, String> tables = new HashMap<>();
        try {
            Map<String, Object> data = read(d.resolve("data.snbt"));
            b.title = Pack.text(Snbt.str(data.get("title")));
            for (Object g : Snbt.list(read(d.resolve("chapter_groups.snbt")).get("chapter_groups"))) {
                Map<String, Object> gm = Snbt.map(g);
                String id = id(gm.get("id"));
                b.groups.put(id, title(Snbt.str(gm.get("title")), "chapter_group." + id + ".title"));
            }
            Path rt = d.resolve("reward_tables");
            if (Files.isDirectory(rt)) {
                try (Stream<Path> st = Files.list(rt)) {
                    for (Path p : st.filter(x -> x.toString().endsWith(".snbt")).toList()) {
                        Map<String, Object> m = read(p);
                        String id = id(m.get("id"));
                        String t = title(Snbt.str(m.get("title")), "reward_table." + id + ".title");
                        if (t.isEmpty()) {
                            List<String> items = new ArrayList<>();
                            for (Object r : Snbt.list(m.get("rewards"))) {
                                Object it = Snbt.map(r).get("item");
                                if (it != null && items.size() < 3) items.add(Pack.name(it instanceof Map ? Snbt.str(Snbt.map(it).get("id")) : Snbt.str(it)));
                            }
                            t = items.isEmpty() ? "" : "a table with " + String.join(", ", items) + " and more";
                        }
                        tables.put(id, t);
                    }
                }
            }
            List<Path> files;
            try (Stream<Path> st = Files.walk(d.resolve("chapters"), 2)) {
                files = st.filter(x -> x.toString().endsWith(".snbt")).sorted().toList();
            }
            for (Path p : files) {
                Map<String, Object> m = read(p);
                Chapter c = new Chapter();
                c.id = id(m.get("id"));
                c.file = Snbt.str(m.getOrDefault("filename", p.getFileName().toString().replace(".snbt", "")));
                c.title = title(Snbt.str(m.get("title")), "chapter." + c.id + ".title");
                if (c.title.isEmpty()) c.title = c.file;
                Object sub = m.get("subtitle");
                c.subtitle = Pack.text(sub instanceof List<?> l ? String.join(" ", l.stream().map(Snbt::str).toList()) : Snbt.str(sub));
                c.group = b.groups.getOrDefault(id(m.get("group")), "");
                c.order = m.get("order_index") instanceof Long n ? n.intValue() : 0;
                for (Object qo : Snbt.list(m.get("quests"))) {
                    Quest q = quest(Snbt.map(qo), c, tables);
                    c.quests.add(q);
                    b.quests.put(q.id, q);
                }
                b.chapters.add(c);
            }
        } catch (IOException e) {
            return null;
        }
        b.chapters.sort((x, y) -> x.order - y.order);
        for (Quest q : b.quests.values()) for (String dep : q.deps) b.unlocks.computeIfAbsent(dep, k -> new ArrayList<>()).add(q);
        cached = b;
        return b;
    }

    private static long stamp(Path d) {
        try (Stream<Path> st = Files.walk(d, 3)) {
            return st.mapToLong(p -> {
                try {
                    return Files.getLastModifiedTime(p).toMillis() ^ p.hashCode();
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }

    private static Map<String, Object> read(Path p) throws IOException {
        if (!Files.isRegularFile(p)) return Map.of();
        return Snbt.map(Snbt.parse(Files.readString(p)));
    }

    /** Hex ids, upper case and 16 digits, as the progress files write them. */
    static String id(Object o) {
        if (o instanceof Long n) return pad(Long.toHexString(n).toUpperCase(Locale.ROOT));
        String s = Snbt.str(o).trim();
        if (s.isEmpty()) return "";
        if (s.matches("-?\\d+[lL]")) {
            String d = s.substring(0, s.length() - 1);
            s = Long.toHexString(d.startsWith("-") ? Long.parseLong(d) : Long.parseUnsignedLong(d));
        } else if (s.matches("-?\\d+") && s.length() < 16) {
            s = Long.toHexString(Long.parseLong(s));
        }
        return pad(s.toUpperCase(Locale.ROOT));
    }

    private static String pad(String s) {
        StringBuilder b = new StringBuilder(s);
        while (b.length() < 16) b.insert(0, '0');
        return b.toString();
    }

    private static String title(String raw, String langKey) {
        String t = Pack.text(raw);
        if (t.isEmpty()) {
            String v = Pack.tr(langKey);
            if (v != null) t = Pack.text(v);
        }
        return t.strip();
    }

    private static Quest quest(Map<String, Object> m, Chapter c, Map<String, String> tables) {
        Quest q = new Quest();
        q.id = id(m.get("id"));
        q.chapter = c.id;
        q.title = title(Snbt.str(m.get("title")), "quest." + q.id + ".title");
        q.subtitle = title(Snbt.str(m.get("subtitle")), "quest." + q.id + ".quest_subtitle");
        Object d = m.get("description");
        List<String> lines = new ArrayList<>();
        if (d instanceof List<?> l) for (Object x : l) lines.add(Snbt.str(x));
        else if (d != null) lines.add(Snbt.str(d));
        if (lines.isEmpty()) {
            String v = Pack.tr("quest." + q.id + ".quest_desc");
            if (v != null) lines.add(v);
        }
        for (String line : lines) {
            for (String part : Pack.text(line).split("\n")) {
                String t = part.strip();
                if (!t.isEmpty() || (!q.desc.isEmpty() && !q.desc.get(q.desc.size() - 1).isEmpty())) q.desc.add(t);
            }
        }
        while (!q.desc.isEmpty() && q.desc.get(q.desc.size() - 1).isEmpty()) q.desc.remove(q.desc.size() - 1);
        for (Object o : Snbt.list(m.get("dependencies"))) q.deps.add(id(o));
        q.anyDep = "one_completed".equals(Snbt.str(m.get("dependency_requirement")));
        q.optional = Boolean.TRUE.equals(m.get("optional"));
        q.repeat = Boolean.TRUE.equals(m.get("can_repeat"));
        q.icon = itemText(m.get("icon"));
        for (Object o : Snbt.list(m.get("tasks"))) q.tasks.add(task(Snbt.map(o)));
        for (Object o : Snbt.list(m.get("rewards"))) {
            String r = reward(Snbt.map(o), tables);
            if (!r.isEmpty()) q.rewards.add(r);
        }
        if (q.title.isEmpty()) {
            if (!q.tasks.isEmpty()) q.title = q.tasks.get(0).title();
            else if (!q.icon.isEmpty()) q.title = q.icon;
            else q.title = "Quest " + q.id;
        }
        return q;
    }

    /** The item id of a task or reward item, or empty when it is a filter or tag. */
    static String plainItem(Object o) {
        String id = o instanceof Map ? Snbt.str(Snbt.map(o).get("id")) : Snbt.str(o);
        return id.contains(":") && !id.startsWith("itemfilters:") && !id.startsWith("ftbfiltersystem:") && !id.startsWith("#") ? id : "";
    }

    /** Item, tag filter or smart filter text, without the count. */
    static String itemText(Object o) {
        if (o == null) return "";
        if (!(o instanceof Map)) return Pack.named(Snbt.str(o));
        Map<String, Object> m = Snbt.map(o);
        String id = Snbt.str(m.get("id"));
        Map<String, Object> tag = Snbt.map(m.containsKey("tag") ? m.get("tag") : m.get("components"));
        if (id.equals("itemfilters:tag") && tag.containsKey("value")) return "any item tagged #" + Snbt.str(tag.get("value"));
        if (id.startsWith("itemfilters:") && tag.get("items") instanceof List<?> l) {
            List<String> names = new ArrayList<>();
            for (Object x : l) names.add(itemText(x));
            String how = id.equals("itemfilters:and") ? "all of " : id.equals("itemfilters:not") ? "anything except " : "any of ";
            return how + String.join(", ", names);
        }
        if (id.startsWith("itemfilters:")) return "items matching " + id.substring(12) + " filter " + Snbt.str(tag.getOrDefault("value", tag.get("items")));
        if (id.startsWith("ftbfiltersystem:")) {
            for (var e : tag.entrySet()) if (e.getKey().contains("filter")) return "items matching " + Snbt.str(e.getValue());
        }
        return Pack.named(id);
    }

    private static long count(Map<String, Object> m) {
        if (m.get("count") instanceof Long n) return n;
        Object it = m.get("item");
        if (it instanceof Map<?, ?>) {
            Map<String, Object> im = Snbt.map(it);
            Object c = im.containsKey("Count") ? im.get("Count") : im.get("count");
            if (c instanceof Long n) return n;
        }
        return 1;
    }

    private static Task task(Map<String, Object> m) {
        String id = id(m.get("id"));
        String type = Snbt.str(m.get("type")).replace("ftbquests:", "");
        String t = title(Snbt.str(m.get("title")), "task." + id + ".title");
        long n = count(m);
        long need = n;
        String text = switch (type) {
            case "item" -> {
                String it = itemText(m.get("item"));
                yield (n > 1 ? n + "x " : "") + it + (Boolean.TRUE.equals(m.get("consume_items")) ? ", handed in" : "");
            }
            case "kill" -> {
                need = m.get("value") instanceof Long v ? v : 1;
                yield "kill " + need + "x " + Pack.named(Snbt.str(m.get("entity")));
            }
            case "dimension" -> "enter the dimension " + Snbt.str(m.get("dimension"));
            case "structure" -> "find the structure " + Snbt.str(m.get("structure"));
            case "biome" -> "visit the biome " + Pack.named(Snbt.str(m.get("biome")));
            case "advancement" -> "get the advancement " + Snbt.str(m.get("advancement"));
            case "xp" -> {
                need = m.get("value") instanceof Long v ? v : 1;
                yield "reach " + need + (Boolean.TRUE.equals(m.get("points")) ? " xp points" : " xp levels");
            }
            case "xp_levels" -> {
                need = m.get("value") instanceof Long v ? v : 1;
                yield "reach " + need + " xp levels";
            }
            case "checkmark" -> "click the checkmark in the quest";
            case "observation" -> "look at " + Pack.named(Snbt.str(m.get("to_observe")));
            case "location" -> "go to " + Snbt.str(m.get("dimension")) + " " + Snbt.str(m.get("position"));
            case "fluid" -> {
                need = m.get("amount") instanceof Long v ? v : 1000;
                yield need + " mB of " + Pack.named(Snbt.str(m.get("fluid")));
            }
            case "forge_energy", "fe" -> {
                need = m.get("value") instanceof Long v ? v : 1;
                yield need + " FE of energy";
            }
            case "stat" -> {
                need = m.get("value") instanceof Long v ? v : 1;
                yield "stat " + Snbt.str(m.get("stat")) + " to " + need;
            }
            case "gamestage" -> "have the game stage " + Snbt.str(m.get("stage"));
            default -> type;
        };
        String short_ = !t.isEmpty() ? t : type.equals("item") ? itemText(m.get("item")) : text;
        if (!t.isEmpty() && !type.equals("item")) text = t + " (" + text + ")";
        else if (!t.isEmpty()) text = t + ": " + text;
        return new Task(id, type, text, short_, Math.max(1, need), type.equals("item") ? plainItem(m.get("item")) : "");
    }

    private static String reward(Map<String, Object> m, Map<String, String> tables) {
        String type = Snbt.str(m.get("type")).replace("ftbquests:", "");
        String t = title(Snbt.str(m.get("title")), "reward." + id(m.get("id")) + ".title");
        String table = tables.getOrDefault(id(m.get("table_id")), "");
        String r = switch (type) {
            case "item" -> {
                long n = count(m);
                yield (n > 1 ? n + "x " : "") + itemText(m.get("item"));
            }
            case "xp" -> Snbt.str(m.getOrDefault("xp", m.get("amount"))) + " xp";
            case "xp_levels" -> Snbt.str(m.getOrDefault("xp_levels", m.get("amount"))) + " xp levels";
            case "loot", "random", "all_table", "choice" -> (type.equals("choice") ? "choose from " : type.equals("all_table") ? "all of " : "loot from ")
                    + (table.isEmpty() ? "a reward table" : table);
            case "command" -> "a server command";
            case "toast" -> "";
            default -> type;
        };
        return t.isEmpty() ? r : t + " (" + r + ")";
    }

    // Progress

    /** Team uuid of a player from the FTB Teams files: their party when they joined one, else their own team. */
    static UUID team(Path world, UUID player) {
        Path party = world.resolve("ftbteams").resolve("party");
        if (Files.isDirectory(party)) {
            try (Stream<Path> st = Files.list(party)) {
                for (Path p : st.filter(x -> x.toString().endsWith(".snbt")).toList()) {
                    Map<String, Object> m = read(p);
                    Object rank = Snbt.map(m.get("ranks")).get(player.toString());
                    String rk = Snbt.str(rank);
                    if (rk.equals("owner") || rk.equals("officer") || rk.equals("member")) return UUID.fromString(Snbt.str(m.get("id")));
                }
            } catch (Exception ignored) {
            }
        }
        return player;
    }

    /** Player uuid from a name, using the FTB Teams player files. */
    public static UUID playerByName(Path world, String name) {
        Path dir = world.resolve("ftbteams").resolve("player");
        if (!Files.isDirectory(dir)) return null;
        try (Stream<Path> st = Files.list(dir)) {
            for (Path p : st.filter(x -> x.toString().endsWith(".snbt")).toList()) {
                Map<String, Object> m = read(p);
                if (Snbt.str(m.get("player_name")).equalsIgnoreCase(name)) return UUID.fromString(Snbt.str(m.get("id")));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Progress from the saved team file. */
    public static Progress fromFile(Path world, UUID player, String name) {
        UUID team = team(world, player);
        Path f = world.resolve("ftbquests").resolve(team + ".snbt");
        if (!Files.isRegularFile(f)) return null;
        try {
            Map<String, Object> m = read(f);
            Set<String> done = new HashSet<>();
            for (String k : Snbt.map(m.get("completed")).keySet()) done.add(id(k));
            Map<String, Long> tasks = new HashMap<>();
            for (var e : Snbt.map(m.get("task_progress")).entrySet()) if (e.getValue() instanceof Long v) tasks.put(id(e.getKey()), v);
            String when = Instant.ofEpochMilli(Files.getLastModifiedTime(f).toMillis()).toString().replace('T', ' ').substring(0, 16) + " UTC";
            String teamName = Snbt.str(m.get("name"));
            return new Progress(name + (team.equals(player) ? "" : " (team " + teamName + ")"), "last world save at " + when, done, tasks);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Live progress from the running FTB Quests, through reflection so the mod has no hard dependency. Call on the
     * server thread. Null when FTB Quests is missing or its API changed.
     */
    public static Progress live(Book b, Object playerEntity, UUID teamOrPlayer, String name) {
        try {
            Class<?> sqf = cls("dev.ftb.mods.ftbquests.quest.ServerQuestFile");
            Object file = sqf.getField("INSTANCE").get(null);
            if (file == null) return null;
            Object data = null;
            if (playerEntity != null) {
                for (Method m : file.getClass().getMethods()) {
                    if (m.getName().equals("getOrCreateTeamData") && m.getParameterCount() == 1
                            && m.getParameterTypes()[0].isInstance(playerEntity)) {
                        data = m.invoke(file, playerEntity);
                        break;
                    }
                }
            }
            if (data == null && teamOrPlayer != null) data = file.getClass().getMethod("getNullableTeamData", UUID.class).invoke(file, teamOrPlayer);
            if (data == null) return null;
            Method get = file.getClass().getMethod("get", long.class);
            Class<?> qo = cls("dev.ftb.mods.ftbquests.quest.QuestObject");
            Method done = data.getClass().getMethod("isCompleted", qo);
            Method prog = data.getClass().getMethod("getProgress", long.class);
            Set<String> d = new HashSet<>();
            Map<String, Long> tasks = new HashMap<>();
            for (Quest q : b.quests.values()) {
                Object o = get.invoke(file, Long.parseUnsignedLong(q.id, 16));
                if (o != null && (boolean) done.invoke(data, o)) d.add(q.id);
                for (Task t : q.tasks) {
                    long id = Long.parseUnsignedLong(t.id, 16);
                    long p = (long) prog.invoke(data, id);
                    if (p > 0) tasks.put(t.id, p);
                    Object to = get.invoke(file, id);
                    if (to != null && (boolean) done.invoke(data, to)) d.add(t.id);
                }
            }
            return new Progress(name, "live", d, tasks);
        } catch (Throwable e) {
            return null;
        }
    }

    private static Class<?> cls(String n) throws ClassNotFoundException {
        try {
            return Class.forName(n, false, Quests.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            return Class.forName(n, false, Thread.currentThread().getContextClassLoader());
        }
    }

    // Status

    public static boolean done(Progress p, Quest q) {
        return p != null && p.has(q.id);
    }

    /** Can be worked on now: not done and the quests it depends on are done. */
    public static boolean ready(Book b, Progress p, Quest q) {
        if (p == null || done(p, q)) return false;
        if (q.deps.isEmpty()) return true;
        int ok = 0, known = 0;
        for (String d : q.deps) {
            Quest dq = b.quests.get(d);
            if (dq == null) continue;
            known++;
            if (p.has(d)) ok++;
        }
        if (known == 0) return true;
        return q.anyDep ? ok > 0 : ok == known;
    }
}
