package com.kxinha.claudecompanion.know;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kxinha.claudecompanion.ClaudeCompanion;
import com.kxinha.claudecompanion.bot.BotManager;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Tools that let Claude understand the pack: the quest book with the player's progress, what a mod is and adds,
 * the whole modpack at a glance, and the in game guide books. All read only. They read files, so they run off the
 * server thread and only hop onto it for live quest progress.
 */
public final class KnowTools {
    private KnowTools() {}

    public static final Set<String> NAMES = Set.of("get_quests", "about_mod", "read_guide", "about_item", "read_config", "study_mod",
            "craft_tree", "what_processes", "where_to_find", "next_step", "mod_page");

    /** Recipes that make (or use) an item, filled in by the version specific GameTools. */
    public static volatile java.util.function.BiFunction<String, Boolean, String> recipes = (i, u) -> "Recipes not available.";

    /** Indexes mods, names and guide books in the background at server start, so the first question is quick. */
    public static void warm(MinecraftServer server) {
        Thread t = new Thread(() -> {
            try {
                Pack.mods();
                Guides.all();
                Quests.book();
                World.index(server);
            } catch (Throwable e) {
                ClaudeCompanion.LOG.warn("Could not index the pack: {}", e.toString());
            }
        }, "ClaudeCompanion pack index");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    public static void addTo(JsonArray a, boolean bot) {
        String me = bot ? "your owner" : "the player";
        a.add(tool("get_quests",
                "The modpack's quest book (FTB Quests) with progress of " + me + ". The quest book is the pack's intended path, so read it "
                        + "before planning in a modpack. No arguments: chapters with done counts and the quests that can be done right now. "
                        + "chapter: every quest of that chapter with its status. quest: one quest in full (description, tasks with progress, rewards, "
                        + "what it needs and what it unlocks). search: quests whose text, tasks or rewards mention a word or item id.",
                props(p -> {
                    p.add("chapter", prop("string", "Chapter title or file name, or part of it."));
                    p.add("quest", prop("string", "Quest title (or part of it) or its 16 digit hex id."));
                    p.add("search", prop("string", "Word or item id to look for, for example steel or mekanism:osmium_ingot."));
                    p.add("player", prop("string", "Whose progress, default " + me + "."));
                    p.add("show_done", prop("boolean", "Also list finished quests in search and available lists. Default false."));
                    p.add("limit", prop("integer", "Max quests listed. Default 40, max 300."));
                })));
        a.add(tool("about_mod",
                "Understand a mod or the whole modpack. With mod (id, name or an item id of it): its own description, authors, what it adds "
                        + "(item, block, entity and fluid counts with example names), its guide book entries and the quests about it. "
                        + "Without mod: the modpack overview (pack name and version, Minecraft and loader, mod count, the biggest content mods, "
                        + "quest book size, KubeJS scripts that change recipes).",
                props(p -> {
                    p.add("mod", prop("string", "Mod id, name, or an item id like create:cogwheel. Leave out for the pack overview."));
                    p.add("items", prop("integer", "How many example item names. Default 40, max 400."));
                })));
        a.add(tool("about_item",
                "Everything the pack's own files say about one item or block, each part labeled with its source: the mod's tooltips and "
                        + "descriptions, Create Ponder scenes, JEI info, guide book entries about it, its tags, recipes that make and use it, quests "
                        + "that ask for it and KubeJS lines that change it. Use it before explaining what something does.",
                props(p -> {
                    p.add("item", prop("string", "Item or block id like create:mechanical_press, or its English name."));
                })));
        a.add(tool("read_config",
                "Config files of a mod as set in this pack (energy use, ore generation, limits, features turned off). Without file: lists the "
                        + "mod's config files. With file: reads it with its comments. With search: only the matching settings and their comments.",
                props(p -> {
                    p.add("mod", prop("string", "Mod id, for example mekanism."));
                    p.add("file", prop("string", "File path exactly as listed, to read it."));
                    p.add("search", prop("string", "Word to look for in the settings, for example energy or ore."));
                })));
        a.add(tool("study_mod",
                "A full study of one mod from its own files: its description and size, what it says about each of its items (tooltips, "
                        + "descriptions), its Ponder scenes and JEI info, its guide book contents, its config files and the quests about it. "
                        + "Long; read it once, then answer and save the key facts to memory. Cached per mod version.",
                props(p -> {
                    p.add("mod", prop("string", "Mod id, name or one of its item ids."));
                    p.add("refresh", prop("boolean", "Build it again instead of using the cached study."));
                })));
        a.add(tool("craft_tree",
                "Plans how to make an item all the way down to base materials, using the pack's real recipes (machine recipes too) and "
                        + "counting what " + (bot ? "you carry" : "the player carries") + " and what is in chests within 6 blocks. Shows the tree, the base "
                        + "materials still missing, the stations and machines needed and the steps in order. Picks the cheapest route.",
                props(p -> {
                    p.add("item", prop("string", "Item id or English name."));
                    p.add("count", prop("integer", "How many to make. Default 1."));
                    p.add("player", prop("string", "Whose inventory to count, default " + (bot ? "yours" : "the player's") + "."));
                })));
        a.add(tool("what_processes",
                "Every machine and station that uses an item (crushers, presses, infusers, furnaces...) with what each makes from it, "
                        + "and every way to make it, grouped by machine. Use it for questions like what can I do with this or where does this ore go.",
                props(p -> {
                    p.add("item", prop("string", "Item id or English name."));
                    p.add("limit", prop("integer", "Recipes shown per machine. Default 6, max 40."));
                })));
        a.add(tool("where_to_find",
                "Where an item or block comes from in this world: the ore or plant features that generate it with their height range, "
                        + "count per chunk and biomes per dimension (read from the live world generation, so the pack's configs count), the blocks "
                        + "that drop it, mob drops, structure chest loot, fishing and archaeology loot, and loot modifiers.",
                props(p -> p.add("item", prop("string", "Item or block id, or its English name.")))));
        a.add(tool("next_step",
                "The single next thing " + me + " should do. Without arguments: picks the quest to focus on (the chapter they are furthest "
                        + "into), finds its first open task and, for item tasks, walks the crafting tree against the inventory to the first "
                        + "action (gather this or craft that). With goal: the next step toward that item. Give only this step to the player.",
                props(p -> {
                    p.add("goal", prop("string", "Optional item to work toward instead of the quests."));
                    p.add("quest", prop("string", "Optional quest title or id to focus on."));
                    p.add("player", prop("string", "Whose quests and inventory, default " + me + "."));
                })));
        a.add(tool("mod_page",
                "The official Modrinth page of an installed mod, matched by the hash of its jar so it is the exact version: its description, "
                        + "wiki and source links, the changelog of the installed version and whether a newer one exists. Only the file hash is sent. "
                        + "Mods only on CurseForge are not found.",
                props(p -> {
                    p.add("mod", prop("string", "Mod id, name or one of its item ids."));
                    p.add("full", prop("boolean", "Whole description and longer changelog. Default false."));
                })));
        a.add(tool("read_guide",
                "Search and read the in game guide books (Patchouli books, AE2 and other markdown guides) that mods and the pack ship. "
                        + "search lists matching entries, entry reads one entry in full. Use it to learn how a machine or mechanic works.",
                props(p -> {
                    p.add("search", prop("string", "Words to find in entry titles, categories or ids, for example crusher or mana pool."));
                    p.add("mod", prop("string", "Only books of this mod id."));
                    p.add("entry", prop("string", "Entry id from a search result, to read it in full."));
                    p.add("limit", prop("integer", "Max entries listed. Default 30, max 200."));
                })));
    }

    public static String call(MinecraftServer server, UUID requester, boolean bot, String name, JsonObject args) throws Exception {
        return switch (name) {
            case "get_quests" -> quests(server, requester, bot, args);
            case "about_mod" -> args.has("mod") && !s(args, "mod").isBlank() ? aboutMod(args) : aboutPack();
            case "read_guide" -> guide(args);
            case "about_item" -> Study.item(args);
            case "read_config" -> Study.config(server, args);
            case "study_mod" -> Study.mod(args);
            case "craft_tree" -> Craft.tree(server, requester, need(args, "item"), clamp(i(args, "count", 1), 1, 100000), s(args, "player"));
            case "what_processes" -> Craft.processes(server, need(args, "item"), clamp(i(args, "limit", 6), 1, 40));
            case "where_to_find" -> World.find(server, need(args, "item"));
            case "next_step" -> Craft.next(server, requester, bot, s(args, "player"), s(args, "goal"), s(args, "quest"));
            case "mod_page" -> (bot ? com.kxinha.claudecompanion.Config.botAllowWeb : com.kxinha.claudecompanion.Config.allowWeb)
                    ? ModPage.page(need(args, "mod"), args.has("full") && args.get("full").getAsBoolean())
                    : "Web access is turned off in the config (" + (bot ? "botAllowWeb" : "allowWeb") + "), so the mod page cannot be fetched.";
            default -> throw new IllegalArgumentException("Unknown tool " + name);
        };
    }

    // get_quests

    private static String quests(MinecraftServer server, UUID requester, boolean bot, JsonObject args) throws Exception {
        Quests.Book b = Quests.book();
        if (b == null) {
            return "This pack has no FTB Quests book (no config/ftbquests/quests/chapters). Use about_mod for the pack overview, "
                    + "get_advancements for advancement goals and read_guide for guide books.";
        }
        Quests.Progress pr = progress(server, requester, bot, s(args, "player"));
        int limit = clamp(i(args, "limit", 40), 1, 300);
        boolean showDone = args.has("show_done") && args.get("show_done").getAsBoolean();
        StringBuilder o = new StringBuilder();
        if (!s(args, "quest").isBlank()) return quest(b, pr, s(args, "quest"));
        if (!s(args, "chapter").isBlank()) {
            Quests.Chapter c = chapter(b, s(args, "chapter"));
            if (c == null) return "No chapter matches \"" + s(args, "chapter") + "\". Chapters: " + String.join(", ", b.chapters.stream().map(x -> x.title).toList());
            head(o, b, pr);
            o.append("Chapter ").append(c.title).append(c.group.isEmpty() ? "" : " (group " + c.group + ")").append(", ")
                    .append(c.quests.size()).append(" quests").append(pr == null ? "" : ", " + count(c, pr) + " done").append('\n');
            if (!c.subtitle.isEmpty()) o.append(c.subtitle).append('\n');
            int n = 0;
            for (Quests.Quest q : c.quests) {
                if (n++ >= limit) {
                    o.append("[").append(c.quests.size() - limit).append(" more, raise limit]\n");
                    break;
                }
                line(o, b, pr, q, false);
            }
            return o.toString();
        }
        if (!s(args, "search").isBlank()) {
            String w = Pack.lower(s(args, "search"));
            List<Quests.Quest> hits = new ArrayList<>();
            for (Quests.Quest q : b.quests.values()) {
                if (!showDone && Quests.done(pr, q)) continue;
                StringBuilder t = new StringBuilder(q.title).append(' ').append(q.subtitle).append(' ');
                q.desc.forEach(x -> t.append(x).append(' '));
                q.tasks.forEach(x -> t.append(x.text()).append(' '));
                q.rewards.forEach(x -> t.append(x).append(' '));
                if (Pack.lower(t.toString()).contains(w)) hits.add(q);
            }
            head(o, b, pr);
            o.append(hits.size()).append(" quests mention \"").append(s(args, "search")).append("\"").append(showDone ? "" : " (finished ones hidden)").append(":\n");
            for (int k = 0; k < hits.size() && k < limit; k++) line(o, b, pr, hits.get(k), true);
            return o.toString();
        }
        head(o, b, pr);
        o.append("Chapters in order:\n");
        Map<String, List<Quests.Chapter>> byGroup = new LinkedHashMap<>();
        for (Quests.Chapter c : b.chapters) byGroup.computeIfAbsent(c.group, k -> new ArrayList<>()).add(c);
        for (var g : byGroup.entrySet()) {
            String pad = g.getKey().isEmpty() ? "" : "  ";
            if (!g.getKey().isEmpty()) o.append("[").append(g.getKey()).append("]\n");
            for (Quests.Chapter c : g.getValue()) {
                o.append(pad).append("• ").append(c.title).append(": ");
                if (pr != null) o.append(count(c, pr)).append('/');
                o.append(c.quests.size()).append(" quests");
                if (pr != null) {
                    long ready = c.quests.stream().filter(q -> Quests.ready(b, pr, q)).count();
                    if (ready > 0) o.append(", ").append(ready).append(" ready");
                }
                o.append('\n');
            }
        }
        if (pr != null) {
            List<Quests.Quest> ready = b.quests.values().stream().filter(q -> Quests.ready(b, pr, q)).toList();
            o.append("\nReady now (needed quests done, not finished yet), ").append(ready.size()).append(" total:\n");
            for (int k = 0; k < ready.size() && k < limit; k++) line(o, b, pr, ready.get(k), true);
            if (ready.size() > limit) o.append("[").append(ready.size() - limit).append(" more, raise limit or open a chapter]\n");
        }
        o.append("\nOpen a chapter or a quest for details.");
        return o.toString();
    }

    private static void head(StringBuilder o, Quests.Book b, Quests.Progress pr) {
        o.append("Quest book").append(b.title.isEmpty() ? "" : " \"" + b.title + "\"").append(": ").append(b.chapters.size()).append(" chapters, ")
                .append(b.quests.size()).append(" quests.\n");
        if (pr == null && b.kind.equals("Heracles")) o.append("This is a Heracles quest book; its progress is not read, so ask the player which quests they finished.\n");
        else if (pr == null) o.append("No quest progress found for this player yet (FTB Quests not running or no saved team data), so status is unknown.\n");
        else {
            long done = b.quests.values().stream().filter(q -> Quests.done(pr, q)).count();
            o.append("Progress of ").append(pr.who()).append(" (").append(pr.source()).append("): ").append(done).append('/').append(b.quests.size()).append(" done.\n");
        }
    }

    private static long count(Quests.Chapter c, Quests.Progress pr) {
        return c.quests.stream().filter(q -> Quests.done(pr, q)).count();
    }

    private static String status(Quests.Book b, Quests.Progress pr, Quests.Quest q) {
        if (pr == null) return "";
        if (Quests.done(pr, q)) return "[done] ";
        if (Quests.ready(b, pr, q)) return "[ready] ";
        return "[locked] ";
    }

    private static void line(StringBuilder o, Quests.Book b, Quests.Progress pr, Quests.Quest q, boolean withChapter) {
        o.append("- ").append(status(b, pr, q)).append(q.title);
        if (withChapter) {
            Quests.Chapter c = b.chapters.stream().filter(x -> x.id.equals(q.chapter)).findFirst().orElse(null);
            if (c != null) o.append(" {").append(c.title).append("}");
        }
        if (q.optional) o.append(" (optional)");
        o.append(" id ").append(q.id);
        if (!q.tasks.isEmpty()) {
            o.append(": ");
            List<String> ts = new ArrayList<>();
            for (Quests.Task t : q.tasks) ts.add(task(pr, t));
            o.append(String.join("; ", ts.size() > 4 ? ts.subList(0, 4) : ts));
            if (ts.size() > 4) o.append("; +").append(ts.size() - 4).append(" tasks");
        }
        if (pr != null && !Quests.done(pr, q) && !Quests.ready(b, pr, q)) {
            List<String> need = new ArrayList<>();
            for (String d : q.deps) {
                Quests.Quest dq = b.quests.get(d);
                if (dq != null && !pr.has(d)) need.add(dq.title);
            }
            if (!need.isEmpty()) o.append(" | needs ").append(q.anyDep ? "one of " : "").append(String.join(", ", need.size() > 3 ? need.subList(0, 3) : need))
                    .append(need.size() > 3 ? " +" + (need.size() - 3) : "");
        }
        o.append('\n');
    }

    private static String task(Quests.Progress pr, Quests.Task t) {
        if (pr == null) return t.text();
        if (pr.has(t.id())) return t.text() + " ✔";
        Long p = pr.tasks().get(t.id());
        return p != null && p > 0 && t.need() > 1 ? t.text() + " (" + p + "/" + t.need() + ")" : t.text();
    }

    private static String quest(Quests.Book b, Quests.Progress pr, String key) {
        String k = Pack.lower(key.strip());
        Quests.Quest q = b.quests.get(Quests.id(key.strip()).length() == 16 && key.strip().matches("[0-9A-Fa-f]{16}") ? Quests.id(key.strip()) : "");
        List<Quests.Quest> near = new ArrayList<>();
        if (q == null) {
            for (Quests.Quest x : b.quests.values()) {
                String t = Pack.lower(x.title);
                if (t.equals(k)) {
                    q = x;
                    break;
                }
                if (t.contains(k)) near.add(x);
            }
        }
        if (q == null && near.size() == 1) q = near.get(0);
        if (q == null) {
            if (near.isEmpty()) return "No quest called \"" + key + "\". Try search to look inside descriptions and tasks.";
            StringBuilder o = new StringBuilder("Several quests match, pick one by id:\n");
            for (int n = 0; n < near.size() && n < 30; n++) line(o, b, pr, near.get(n), true);
            return o.toString();
        }
        final Quests.Quest fq = q;
        StringBuilder o = new StringBuilder();
        Quests.Chapter c = b.chapters.stream().filter(x -> x.id.equals(fq.chapter)).findFirst().orElse(null);
        o.append("Quest ").append(q.title).append(" (id ").append(q.id).append(")");
        if (c != null) o.append(" in chapter ").append(c.title);
        o.append('\n');
        if (pr != null) o.append("Status for ").append(pr.who()).append(": ").append(status(b, pr, q).replace("[", "").replace("] ", ""))
                .append(" (").append(pr.source()).append(")\n");
        if (q.optional) o.append("Optional quest.\n");
        if (q.repeat) o.append("Can be repeated.\n");
        if (!q.subtitle.isEmpty()) o.append(q.subtitle).append('\n');
        if (!q.desc.isEmpty()) o.append("\nDescription:\n").append(String.join("\n", q.desc)).append('\n');
        o.append("\nTasks").append(q.tasks.size() > 1 ? " (all needed)" : "").append(":\n");
        for (Quests.Task t : q.tasks) o.append("- ").append(task(pr, t)).append('\n');
        if (!q.rewards.isEmpty()) o.append("\nRewards:\n").append(String.join("\n", q.rewards.stream().map(r -> "- " + r).toList())).append('\n');
        if (!q.deps.isEmpty()) {
            o.append("\nNeeds ").append(q.anyDep ? "one of" : "all of").append(":\n");
            for (String d : q.deps) {
                Quests.Quest dq = b.quests.get(d);
                if (dq != null) o.append("- ").append(status(b, pr, dq)).append(dq.title).append(" id ").append(dq.id).append('\n');
            }
        }
        List<Quests.Quest> next = b.unlocks.getOrDefault(q.id, List.of());
        if (!next.isEmpty()) {
            o.append("\nUnlocks:\n");
            for (int n = 0; n < next.size() && n < 15; n++) o.append("- ").append(next.get(n).title).append(" id ").append(next.get(n).id).append('\n');
        }
        return o.toString();
    }

    private static Quests.Chapter chapter(Quests.Book b, String key) {
        String k = Pack.lower(key.strip());
        for (Quests.Chapter c : b.chapters) if (Pack.lower(c.title).equals(k) || Pack.lower(c.file).equals(k) || c.id.equalsIgnoreCase(k)) return c;
        for (Quests.Chapter c : b.chapters) if (Pack.lower(c.title).contains(k) || Pack.lower(c.file).contains(k)) return c;
        return null;
    }

    static Quests.Progress progressFor(MinecraftServer server, UUID requester, boolean bot, String who) throws Exception {
        return progress(server, requester, bot, who);
    }

    /** Whose progress: the named player, else the bot's owner or the asking player. Live when possible. */
    private static Quests.Progress progress(MinecraftServer server, UUID requester, boolean bot, String who) throws Exception {
        Path world = server.getWorldPath(LevelResource.ROOT);
        UUID id = null;
        String name = who;
        if (!who.isBlank()) {
            ServerPlayer p = server.getPlayerList().getPlayerByName(who);
            id = p != null ? p.getUUID() : Quests.playerByName(world, who);
            if (id == null) throw new IllegalArgumentException("Unknown player " + who);
        } else {
            Map.Entry<UUID, String> owner = BotManager.ownerOf(requester);
            if (owner != null) {
                id = owner.getKey();
                name = owner.getValue();
            } else if (requester != null && requester.getLeastSignificantBits() != 0) {
                id = requester;
            } else {
                List<ServerPlayer> on = server.getPlayerList().getPlayers().stream().filter(p -> !BotManager.isBot(p.getUUID())).toList();
                if (on.size() == 1) id = on.get(0).getUUID();
            }
        }
        if (id == null) return null;
        if (!Quests.book().kind.equals("FTB Quests")) return null;
        final UUID pid = id;
        Quests.Book b = Quests.book();
        ServerPlayer online = server.getPlayerList().getPlayer(pid);
        if (name.isBlank()) name = online != null ? online.getGameProfile().getName() : pid.toString();
        final String nm = name;
        UUID team = Quests.team(world, pid);
        Quests.Progress live = server.submit(() -> Quests.live(b, online, team, nm)).get(20, TimeUnit.SECONDS);
        return live != null ? live : Quests.fromFile(world, pid, nm);
    }

    // about_mod

    static String aboutMod(JsonObject args) {
        String key = s(args, "mod").strip();
        String ns = key.contains(":") ? key.substring(0, key.indexOf(':')) : key;
        Map<String, Pack.Mod> mods = Pack.mods();
        Pack.Mod m = mods.get(ns);
        if (m == null) {
            for (Pack.Mod x : mods.values()) if (x.name().equalsIgnoreCase(key)) m = x;
        }
        if (m == null) {
            List<Pack.Mod> near = mods.values().stream().filter(x -> Pack.lower(x.name()).contains(Pack.lower(key)) || x.id().contains(Pack.lower(key))).toList();
            if (near.size() == 1) m = near.get(0);
            else if (!near.isEmpty()) return "Several mods match: " + String.join(", ", near.stream().limit(30).map(x -> x.name() + " (" + x.id() + ")").toList());
            else if (!namespaces().containsKey(ns)) return "No mod \"" + key + "\" is installed. Use list_mods to see them.";
        }
        String id = m != null ? m.id() : ns;
        StringBuilder o = new StringBuilder();
        if (m != null) {
            o.append(m.name()).append(" (id ").append(m.id()).append(m.version().isEmpty() ? "" : ", version " + m.version()).append(")\n");
            if (!m.authors().isEmpty()) o.append("Authors: ").append(m.authors()).append('\n');
            if (!m.url().isEmpty()) o.append("Page: ").append(m.url()).append('\n');
            if (m.jar() != null) o.append("File: mods/").append(m.jar().getFileName()).append('\n');
            if (!m.description().isEmpty()) o.append("\nDescription from the mod:\n").append(m.description().strip()).append('\n');
        } else {
            o.append("Namespace ").append(id).append(" (added by a mod or the pack's scripts)\n");
        }
        int[] c = namespaces().getOrDefault(id, new int[4]);
        o.append("\nAdds ").append(c[0]).append(" items, ").append(c[1]).append(" blocks, ").append(c[2]).append(" entities, ").append(c[3]).append(" fluids.\n");
        int max = clamp(i(args, "items", 40), 0, 400);
        if (max > 0 && c[0] > 0) {
            List<String> names = new ArrayList<>();
            for (ResourceLocation r : BuiltInRegistries.ITEM.keySet()) {
                if (!r.getNamespace().equals(id)) continue;
                names.add(Pack.name(r.toString()).equals(r.toString()) ? r.getPath() : Pack.name(r.toString()));
            }
            names.sort(String.CASE_INSENSITIVE_ORDER);
            o.append("Items: ").append(String.join(", ", names.size() > max ? names.subList(0, max) : names));
            if (names.size() > max) o.append(" and ").append(names.size() - max).append(" more");
            o.append('\n');
            List<String> ents = new ArrayList<>();
            for (ResourceLocation r : BuiltInRegistries.ENTITY_TYPE.keySet()) if (r.getNamespace().equals(id)) ents.add(Pack.name(r.toString()));
            if (!ents.isEmpty()) o.append("Entities: ").append(String.join(", ", ents.size() > 40 ? ents.subList(0, 40) : ents)).append('\n');
        }
        List<Guides.Entry> g = Guides.all().stream().filter(e -> e.ns().equals(id)).toList();
        if (!g.isEmpty()) {
            Map<String, Integer> books = new TreeMap<>();
            for (Guides.Entry e : g) books.merge(e.ns() + ":" + e.book(), 1, Integer::sum);
            o.append("\nGuide books: ");
            books.forEach((k, v) -> o.append(k).append(" (").append(v).append(" entries) "));
            o.append("\nUse read_guide with mod ").append(id).append(" to read them.\n");
        }
        Quests.Book b = Quests.book();
        if (b != null) {
            String tag = id + ":";
            Map<String, Integer> per = new LinkedHashMap<>();
            for (Quests.Chapter ch : b.chapters) {
                for (Quests.Quest q : ch.quests) {
                    boolean hit = q.icon.contains(tag) || q.tasks.stream().anyMatch(t -> t.text().contains(tag)) || q.rewards.stream().anyMatch(r -> r.contains(tag));
                    if (hit) per.merge(ch.title, 1, Integer::sum);
                }
            }
            if (!per.isEmpty()) {
                o.append("\nQuests about it: ");
                per.forEach((k, v) -> o.append(k).append(" (").append(v).append(") "));
                o.append("\nUse get_quests with search ").append(id).append(": to list them.\n");
            }
        }
        List<String> scripts = scriptsMentioning(id + ":", 12);
        if (!scripts.isEmpty()) o.append("\nThe pack's KubeJS scripts change it (recipes, items or tweaks), first lines that mention it:\n").append(String.join("\n", scripts)).append('\n');
        return o.toString();
    }

    /** Per namespace: items, blocks, entities, fluids. */
    static Map<String, int[]> namespaces() {
        Map<String, int[]> m = new HashMap<>();
        for (ResourceLocation r : BuiltInRegistries.ITEM.keySet()) m.computeIfAbsent(r.getNamespace(), k -> new int[4])[0]++;
        for (ResourceLocation r : BuiltInRegistries.BLOCK.keySet()) m.computeIfAbsent(r.getNamespace(), k -> new int[4])[1]++;
        for (ResourceLocation r : BuiltInRegistries.ENTITY_TYPE.keySet()) m.computeIfAbsent(r.getNamespace(), k -> new int[4])[2]++;
        for (ResourceLocation r : BuiltInRegistries.FLUID.keySet()) m.computeIfAbsent(r.getNamespace(), k -> new int[4])[3]++;
        return m;
    }

    private static List<Path> scripts() {
        List<Path> out = new ArrayList<>();
        Path k = Pack.gameDir().resolve("kubejs");
        for (String d : new String[]{"server_scripts", "startup_scripts", "client_scripts"}) {
            Path p = k.resolve(d);
            if (!Files.isDirectory(p)) continue;
            try (Stream<Path> st = Files.walk(p, 6)) {
                st.filter(x -> x.toString().endsWith(".js")).sorted().forEach(out::add);
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    static List<String> scriptsMentioning(String needle, int max) {
        List<String> out = new ArrayList<>();
        Path base = Pack.gameDir().resolve("kubejs");
        for (Path p : scripts()) {
            try {
                List<String> lines = Files.readAllLines(p);
                for (int n = 0; n < lines.size(); n++) {
                    String l = lines.get(n).strip();
                    if (!l.contains(needle) || l.startsWith("//")) continue;
                    out.add(base.relativize(p) + ":" + (n + 1) + "  " + (l.length() > 160 ? l.substring(0, 160) + "…" : l));
                    if (out.size() >= max) return out;
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static String aboutPack() {
        StringBuilder o = new StringBuilder();
        Path game = Pack.gameDir();
        String pack = "", ver = "";
        // BetterCompatibilityChecker, CurseForge and Modrinth exports, then the Prism instance.
        try {
            Path bcc = Pack.configDir().resolve("bcc-common.toml");
            if (Files.isRegularFile(bcc)) {
                for (String l : Files.readAllLines(bcc)) {
                    String t = l.strip();
                    if (t.startsWith("modpackName")) pack = t.replaceAll(".*=\\s*\"?([^\"]*)\"?.*", "$1");
                    if (t.startsWith("modpackVersion")) ver = t.replaceAll(".*=\\s*\"?([^\"]*)\"?.*", "$1");
                }
            }
            if (pack.isBlank() && Files.isRegularFile(game.resolve("manifest.json"))) {
                JsonObject j = JsonParser.parseString(Files.readString(game.resolve("manifest.json"))).getAsJsonObject();
                pack = s(j, "name");
                ver = s(j, "version");
            }
            if (pack.isBlank() && Files.isRegularFile(game.resolve("modrinth.index.json"))) {
                JsonObject j = JsonParser.parseString(Files.readString(game.resolve("modrinth.index.json"))).getAsJsonObject();
                pack = s(j, "name");
                ver = s(j, "versionId");
            }
            Path inst = game.getParent() == null ? null : game.getParent().resolve("instance.cfg");
            if (pack.isBlank() && inst != null && Files.isRegularFile(inst)) {
                for (String l : Files.readAllLines(inst)) if (l.startsWith("name=")) pack = l.substring(5).strip();
            }
        } catch (Exception ignored) {
        }
        Quests.Book qb = Quests.book();
        if (pack.isBlank() && qb != null && !qb.title.isBlank()) pack = qb.title + " (name taken from its quest book)";
        o.append("Modpack: ").append(pack.isBlank() ? "unnamed (" + game.getFileName() + ")" : pack).append(ver.isBlank() ? "" : " version " + ver).append('\n');
        o.append("Minecraft with ").append(ClaudeCompanion.platform().loaderName()).append(", ").append(Pack.mods().size()).append(" mods.\n");
        Map<String, int[]> ns = namespaces();
        List<Map.Entry<String, int[]>> big = new ArrayList<>(ns.entrySet());
        big.removeIf(e -> e.getKey().equals("minecraft"));
        big.sort(Comparator.comparingInt((Map.Entry<String, int[]> e) -> -(e.getValue()[0] + e.getValue()[1])));
        o.append("\nBiggest content mods (items/blocks):\n");
        for (int k = 0; k < big.size() && k < 25; k++) {
            var e = big.get(k);
            Pack.Mod m = Pack.mods().get(e.getKey());
            o.append("- ").append(m != null ? m.name() + " (" + e.getKey() + ")" : e.getKey()).append(": ").append(e.getValue()[0]).append('/').append(e.getValue()[1]).append('\n');
        }
        Quests.Book b = Quests.book();
        if (b != null) {
            o.append("\nQuest book").append(b.title.isEmpty() ? "" : " \"" + b.title + "\"").append(": ").append(b.chapters.size()).append(" chapters, ")
                    .append(b.quests.size()).append(" quests. First chapters: ")
                    .append(String.join(", ", b.chapters.stream().limit(12).map(c -> c.title).toList())).append(". Use get_quests.\n");
        } else {
            o.append("\nNo FTB Quests book. Advancements (get_advancements) are the goals.\n");
        }
        List<Path> sc = scripts();
        if (!sc.isEmpty()) {
            Path base = game.resolve("kubejs");
            o.append("\nKubeJS scripts (the pack's own changes, ").append(sc.size()).append(" files): ")
                    .append(String.join(", ", sc.stream().limit(30).map(p -> base.relativize(p).toString()).toList())).append(sc.size() > 30 ? " …" : "").append('\n');
        }
        Map<String, Integer> books = new TreeMap<>();
        for (Guides.Entry e : Guides.all()) books.merge(e.ns() + ":" + e.book(), 1, Integer::sum);
        if (!books.isEmpty()) {
            o.append("\nGuide books (").append(books.size()).append("): ");
            List<String> l = new ArrayList<>();
            books.forEach((k, v) -> l.add(k + " (" + v + ")"));
            o.append(String.join(", ", l.size() > 40 ? l.subList(0, 40) : l)).append(". Use read_guide.\n");
        }
        o.append("\nFor one mod use about_mod with its id.");
        return o.toString();
    }

    // read_guide

    private static String guide(JsonObject args) throws IOException {
        List<Guides.Entry> all = Guides.all();
        if (all.isEmpty()) return "No guide books found in this pack (no Patchouli or markdown guide in the mod jars).";
        String entry = s(args, "entry").strip();
        if (!entry.isEmpty()) {
            for (Guides.Entry e : all) {
                if (e.id().equalsIgnoreCase(entry)) {
                    String t = Guides.read(e);
                    return e.title() + " (" + e.id() + (e.category().isEmpty() ? "" : ", category " + e.category()) + ")\n\n" + (t.isEmpty() ? "[no text]" : t);
                }
            }
        }
        String mod = Pack.lower(s(args, "mod").strip());
        String q = Pack.lower((entry.isEmpty() ? s(args, "search") : entry).strip());
        String[] words = q.isEmpty() ? new String[0] : q.split("\\s+");
        int limit = clamp(i(args, "limit", 30), 1, 200);
        List<Guides.Entry> hits = new ArrayList<>();
        for (Guides.Entry e : all) {
            if (!mod.isEmpty() && !e.ns().equals(mod)) continue;
            String hay = Pack.lower(e.title() + " " + e.category() + " " + e.id());
            boolean ok = true;
            for (String w : words) ok &= hay.contains(w);
            if (ok) hits.add(e);
        }
        if (hits.size() == 1) {
            Guides.Entry e = hits.get(0);
            return e.title() + " (" + e.id() + ")\n\n" + Guides.read(e);
        }
        if (hits.isEmpty()) return "No guide entry matches. Try fewer words or another name" + (mod.isEmpty() ? "." : ", or leave out mod.");
        StringBuilder o = new StringBuilder(hits.size() + " entries" + (hits.size() > limit ? ", first " + limit : "") + ". Read one with entry:\n");
        for (int n = 0; n < hits.size() && n < limit; n++) {
            Guides.Entry e = hits.get(n);
            o.append("- ").append(e.title()).append(e.category().isEmpty() ? "" : " [" + e.category() + "]").append("  entry ").append(e.id()).append('\n');
        }
        return o.toString();
    }

    // Helpers

    private static String need(JsonObject o, String k) {
        String v = s(o, k).strip();
        if (v.isEmpty()) throw new IllegalArgumentException(k + " is required");
        return v;
    }

    private static String s(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    private static int i(JsonObject o, String k, int d) {
        try {
            return o.has(k) ? o.get(k).getAsInt() : d;
        } catch (Exception e) {
            return d;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static JsonObject tool(String name, String desc, JsonObject properties) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", properties);
        JsonObject t = new JsonObject();
        t.addProperty("name", name);
        t.addProperty("description", desc);
        t.add("inputSchema", schema);
        return t;
    }

    private static JsonObject props(Consumer<JsonObject> f) {
        JsonObject p = new JsonObject();
        f.accept(p);
        return p;
    }

    private static JsonObject prop(String type, String desc) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("description", desc);
        return o;
    }

}
