package com.kxinha.claudecompanion.bot;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** MCP tools only the companion bot gets. They act through its body like a player would. */
public final class BotTools {
    private static final java.util.Set<String> EMPTY_WORDS = java.util.Set.of("none", "empty", "hand", "empty_hand", "nothing", "air");

    private BotTools() {}

    private static final int BLOCK_SECONDS = 45;

    public static final Set<String> READ_ONLY_GAME_TOOLS = Set.of("get_inventory", "scan_area", "get_nearby_entities", "get_block",
            "search_registry", "get_recipes", "list_mods", "get_world_info", "get_advancements", "get_quests", "about_mod", "read_guide", "about_item", "read_config", "study_mod",
            "craft_tree", "what_processes", "where_to_find", "next_step", "mod_page");

    public static JsonArray list() {
        JsonArray a = new JsonArray();
        a.add(tool("status", "Your full state: position, health, food, armor, effects, current action, goal, notes, owner position.", props()));
        a.add(tool("chat", "Say something in public chat as yourself. Keep it short.",
                props("text", "string", "What to say."), "text"));
        a.add(tool("go_to", "Walk (digging and swimming if needed) to coordinates, to a player, or to the nearest entity of a type. "
                        + "There is no distance limit: far trips go leg by leg as chunks load, and keep going in the background.",
                props("x", "number", "X", "y", "number", "Y. Leave it out for far places or when you do not know the ground height there.", "z", "number", "Z",
                        "player", "string", "Player name to walk to instead of coordinates.",
                        "entity", "string", "Entity type or name to walk to, for example cow or minecraft:villager.",
                        "range", "number", "How close is close enough, default 1.5 (2.5 for players and entities).")));
        a.add(tool("follow", "Walk behind a player (default your owner) until you start another action or call stop. Replaces the current action.",
                props("player", "string", "Player name, default your owner.")));
        a.add(tool("guard", "Bodyguard mode: walk with your owner and fight every monster that comes near them, by yourself, until turned off. "
                        + "Use it when asked to protect, guard or defend them. on false ends it.",
                props("on", "boolean", "true (default) starts guarding, false stops.")));
        a.add(tool("stop", "Stop the current action. stay true also stops following, so you wait where you are.",
                props("stay", "boolean", "Stay in place afterwards instead of following.")));
        a.add(tool("mine", "Find and mine blocks in loaded chunks, then pick up the drops. Selects the best tool by itself.",
                props("block", "string", "Block id, name, or #tag, for example oak_log, #minecraft:logs, iron_ore, #c:ores/iron, stone.",
                        "count", "integer", "How many blocks, default 1, max 256.",
                        "radius", "integer", "Search radius, default 48, max 96.",
                        "force", "boolean", "Mine even without the right tool (no drops for ores and stone)."), "block"));
        a.add(tool("collect_items", "Pick up dropped items nearby.",
                props("item", "string", "Only items matching this id or name. Empty means all.",
                        "radius", "integer", "Default 16, max 32.")));
        a.add(tool("craft", "Craft an item from your inventory. Uses or places a crafting table when the recipe needs a 3x3 grid.",
                props("item", "string", "Exact item id, for example minecraft:stone_pickaxe or create:andesite_alloy.",
                        "count", "integer", "How many items to make, default 1."), "item"));
        a.add(tool("smelt", "Smelt or cook items in a nearby furnace, smoker or blast furnace (or one you carry), adding fuel, and collect the output.",
                props("item", "string", "Item to smelt, for example raw_iron or beef.",
                        "count", "integer", "How many, default all you carry, max 64.",
                        "fuel", "string", "Fuel to use, default the best fuel you carry.",
                        "collect_only", "boolean", "Only collect finished output from nearby furnaces.")));
        a.add(tool("place_block", "Place a block from your inventory, at coordinates or next to you.",
                props("item", "string", "Block item to place.", "x", "integer", "X", "y", "integer", "Y", "z", "integer", "Z"), "item"));
        a.add(tool("break_block", "Break the block at coordinates (walks there first).",
                props("x", "integer", "X", "y", "integer", "Y", "z", "integer", "Z"), "x", "y", "z"));
        a.add(tool("attack", "Hunt and kill mobs within 64 blocks. Holds your best weapon (a sword or axe kills several times faster than fists), "
                        + "runs straight at them and jumps for critical hits. Never attacks players or tamed pets.",
                props("target", "string", "Entity type or name, hostile for any monster, or food for the nearest cow, pig, sheep, chicken or rabbit "
                                + "(use food when you hunt to eat, so the chicken next to you counts).",
                        "count", "integer", "How many to kill, default 1."), "target"));
        a.add(tool("explore", "Walk in a direction to see new land, and stop early when you find what you look for. "
                        + "Use it when mine, attack or go_to find nothing nearby. Reports biomes, mobs and ores seen on the way.",
                props("direction", "string", "north, south, east, west, northeast, northwest, southeast, southwest, or any. Default any.",
                        "distance", "integer", "How far to walk, default 128, max 1500.",
                        "looking_for", "string", "Optional block or entity to find, for example food (any animal that gives meat), cow, village, "
                                + "oak_log, iron_ore, #minecraft:logs, fortress (Nether fortress, seen from up to 96 blocks away), bastion.")));
        a.add(tool("build", "Place many blocks of one kind in a box between two corners, or at a list of spots, layer by layer from the bottom. "
                        + "Good for walls, floors, roofs, pillars and shelters. Skips spots that already have a block.",
                props("item", "string", "Block item to place, for example cobblestone or oak_planks.",
                        "x1", "integer", "First corner X", "y1", "integer", "First corner Y", "z1", "integer", "First corner Z",
                        "x2", "integer", "Second corner X", "y2", "integer", "Second corner Y", "z2", "integer", "Second corner Z",
                        "mode", "string", "fill (every block, default), hollow (closed shell), walls (four sides only), floor (bottom layer) or roof (top layer). At most 512 blocks.",
                        "positions", "string", "Instead of corners, any list of x,y,z spots, for example \"10,64,5 11,64,5 12,65,5\". "
                                + "Use it for shapes that are not boxes (stairs, arches, letters, a door frame) instead of many place_block calls."),
                "item"));
        a.add(tool("build_house", "Build a whole house in one go, like a player would. The default cabin has log corner posts, plank walls with glass "
                        + "windows if you carry glass, a pitched roof of stairs with an overhang and gable ends, a door, and a bed, crafting table, furnace "
                        + "and chest inside if you carry them, plus torches. It gets its own wood: cuts nearby trees (never logs of buildings), crafts "
                        + "planks, stairs and the door, so you do not have to gather first. It picks the flattest open ground in front of you, "
                        + "clears it and fixes the floor, and takes away any scaffolding at the end. Without coordinates it builds right in front of you "
                        + "with the door facing you. Far better than place_block or build one by one. Big houses take a few minutes; wait for it. "
                        + "If it stops, call it again with the same x, y, z and size to finish it (done blocks are skipped).",
                props("width", "integer", "5 to 21, default 7.", "depth", "integer", "5 to 21, default 7.",
                        "height", "integer", "Wall height 3 to 6, default 3 (4 for houses 11 wide or more).",
                        "x", "integer", "Optional corner X (the lowest x and z corner).", "y", "integer", "Optional ground Y (where you stand inside).", "z", "integer", "Optional corner Z.",
                        "door", "string", "Side with the door: north, south, east or west. Default facing you.",
                        "style", "string", "cabin (default, pitched stair roof and log posts) or simple (flat roofed box from blocks you carry, quickest).",
                        "material", "string", "Block for floor and walls, default planks for a cabin, what you have most of for simple.",
                        "roof", "string", "Block for the whole roof, default stairs on the slopes for a cabin.",
                        "gather", "boolean", "Cut trees and craft the missing wood by yourself, default true.",
                        "windows", "boolean", "Glass windows when you carry glass, default true.",
                        "torches", "boolean", "Torches inside when you carry them, default true.")));
        a.add(tool("light_area", "Place torches on the ground around you wherever it is dark, spread about 7 blocks apart, so monsters stop spawning there. "
                        + "Use it to light up a base, a house, a farm or a cave.",
                props("radius", "integer", "Default 12, max 24.")));
        a.add(tool("farm", "Make and tend a farm in one go: harvests grown crops around you and plants them again, then tills dirt next to water "
                        + "with your hoe and plants carrots, potatoes, wheat seeds or beetroot seeds. With no water near but a water bucket, it digs a hole "
                        + "and pours the water in first. Run it again every few days near the farm to harvest. Needs a hoe for new fields.",
                props("radius", "integer", "How far to look for crops and water, default 8, max 16.",
                        "count", "integer", "Most new plots to make, default 24, max 80.")));
        a.add(tool("fish", "Fish with a fishing rod: finds open water nearby, stands on the shore next to it, casts into the water and reels in "
                        + "when a fish bites, again and again. Never fish on dry ground with use_item.",
                props("count", "integer", "How many fish to catch, default 10, max 64.",
                        "radius", "integer", "How far to look for water, default 32, max 64.")));
        a.add(tool("fill_holes", "Fill the holes you dug in the ground nearby (mining, digging paths) with dirt or cobblestone, bottom up, "
                        + "so the land around the base looks as before. Holes open to the sky only, unless tunnels is true.",
                props("radius", "integer", "Default 16, max 48.",
                        "item", "string", "Block to fill with, default any dirt, cobblestone or similar you carry.",
                        "tunnels", "boolean", "Also fill dug cells deep underground (tunnels, caves)."))); 
        a.add(tool("nether_portal", "Make a Nether portal in one go: if you have fewer than 10 obsidian it pours your water bucket on a lava pool "
                        + "nearby (within 32 blocks), takes the water back and mines the obsidian with a diamond pickaxe, again until 10; then builds "
                        + "a 4 wide 5 tall frame (filler blocks in the 4 corners) in front of you and lights it with flint and steel.",
                props("x", "integer", "Optional bottom left corner of the frame; omit to pick open flat ground in front of you.",
                        "y", "integer", "", "z", "integer", "")));
        a.add(tool("blaze_rods", "In a Nether fortress: finds the blaze spawner (within 128 blocks), waits near it and kills the blazes it spawns "
                        + "until you have enough blaze rods (7 make the 14 powder for 12 eyes of ender with spare). Bring a bow, a shield, food and armor.",
                props("count", "integer", "Blaze rods to have, default 7.")));
        a.add(tool("find_stronghold", "In the Overworld with eyes of ender: throws an eye and watches where it flies, walks sideways and throws again, "
                        + "goes to where the lines cross, and when an eye dives down digs a staircase down to the stronghold. When it sees the "
                        + "portal room it puts eyes in the empty frames and opens the End portal. Picks thrown eyes back up (1 in 5 breaks), so bring 12 plus a few.",
                props()));
        a.add(tool("fight_dragon", "In the End: crosses to the island, shoots every end crystal with the bow (opens caged ones first), then hits the "
                        + "dragon's head while it sits on the portal and shoots it while it flies, stepping out of its breath. Needs a bow and lots of arrows, "
                        + "a sword, armor, food and blocks. Runs until the dragon dies; you get events on the way.",
                props()));
        a.add(tool("barter", "Nether, wearing a gold armor piece: tosses gold ingots to every calm adult piglin nearby (each looks one over "
                        + "for 6 s) and picks up what they throw back. About 1 in 46 trades gives ender pearls (2 to 4, vanilla table "
                        + "weight 10 of 459), so roughly 150 ingots for 10 pearls; more piglins around make it faster.",
                props("ingots", "integer", "Gold ingots to trade, default all you carry, max 64.")));
        a.add(tool("use_portal", "Walk into the nearest lit Nether portal (or End portal with end true) within 48 blocks and stand in it "
                        + "until it takes you to the other dimension. Write the portal coordinates in your notes first, it is your way home.",
                props("end", "boolean", "Use an End portal instead of a Nether portal.")));
        if (Tfc.loaded()) {
            a.add(tool("knap", "TerraFirmaCraft knapping: shape rocks (2 or more in a stack), clay (5), leather or similar into a tool head, mold or vessel, "
                            + "like a player clicking the knapping grid. Picks the right pattern by itself. Then craft the head with a stick into the tool.",
                    props("item", "string", "What to make, for example tfc:stone/axe_head/igneous_extrusive, tfc:stone/knife_head/sedimentary, "
                                    + "tfc:ceramic/unfired_jug or a name like axe head. Leave it out to list what you can knap now.",
                            "count", "integer", "How many, default 1.")));
            a.add(tool("pit_kiln", "TerraFirmaCraft pottery firing: digs a 1x1 hole next to you, places up to 4 unfired clay items (jug, vessel, molds) in it, "
                            + "adds 8 straw and 8 logs and lights it. Fired after about 8 in game hours; then use_block on it with an empty hand to take them.",
                    props("item", "string", "Which unfired items, default any unfired ones you carry.")));
            a.add(tool("cook", "TerraFirmaCraft cooking: goes to the nearest firepit (24 blocks), feeds it logs or sticks, relights it with a firestarter "
                            + "and cooks raw food one piece at a time, collecting the cooked items.",
                    props("item", "string", "What to cook, default any raw food you carry.", "count", "integer", "How many, default 8.")));
            a.add(tool("cast", "TerraFirmaCraft casting: right after taking a molten vessel out of a pit kiln (or forge), pours it into your empty fired molds "
                            + "one by one through TFC's casting screen, waiting until each is full. Holds tongs in the offhand if you have them.",
                    props("item", "string", "Which molds, default any empty fired mold.", "count", "integer", "How many molds at most, default all.",
                            "extract", "boolean", "true: instead of pouring, take the metal out of every full mold that has cooled to Solid (the mold usually comes back).")));
            a.add(tool("smith", "TerraFirmaCraft anvil: goes to the nearest anvil, puts your hammer and the hot metal piece in, picks the anvil recipe for the target "
                            + "and does the exact hits TFC's rules ask for (planned for you). With weld true it welds two hot pieces with flux instead (double ingots for a metal anvil). "
                            + "The piece must be hot enough (heat it in a charcoal forge until it says can work / can weld).",
                    props("target", "string", "What to make, like pickaxe_head, copper_sheet, copper_rod (part of the result id).",
                            "item", "string", "The metal piece to work, default any ingot.", "weld", "boolean", "true to weld two pieces instead.", "count", "integer", "How many to make in a row, default 1 (a metal anvil is 7 double ingots crafted XXX / X / XXX).")));
            a.add(tool("alloy", "TerraFirmaCraft alloys: works out how many of each ore, nugget or ingot you carry go into your small vessel so it melts into the alloy "
                            + "(bronze, bismuth_bronze, black_bronze, brass, rose_gold, sterling_silver...) within TFC's exact percentages, and puts them in. "
                            + "Also for a plain metal (copper) it only puts pieces that melt into it. metal list shows every alloy and its ranges.",
                    props("metal", "string", "The alloy or metal, like bronze, or list.", "ingots", "integer", "How many ingots worth at most, default as much as fits.")));
            a.add(tool("charcoal_pit", "TerraFirmaCraft charcoal: digs a 1x1 hole, fills a log pile with up to 16 of your logs, lights it and covers it with dirt. "
                            + "About 18 in game hours later call it again nearby and it digs the charcoal out. Needs logs, a dirt block and a firestarter.", props()));
            a.add(tool("forge", "TerraFirmaCraft charcoal forge: builds one (7 charcoal as a pile, stone/cobble/brick below and on the 4 sides, sky above) "
                            + "within 6 blocks and lights it, or relights and refuels the nearest one. Smith uses it to heat metal.", props()));
            a.add(tool("drink", "TerraFirmaCraft thirst: walk to the nearest lake or river and drink until full. Sea water is salty and makes it worse.", props()));
            a.add(tool("firepit", "TerraFirmaCraft fire: throw 1 log, 3 sticks and up to 5 straw on a spot next to you and use a firestarter on it until "
                    + "a firepit catches (crafts the firestarter from 2 sticks if needed). The firepit cooks food, makes torches from sticks and keeps you warm.", props()));
        }
        a.add(tool("eat", "Eat food from your inventory now. You also eat by yourself when hungry.",
                props("item", "string", "Food to eat, default the best one.")));
        a.add(tool("equip", "Hold an item in your main hand or offhand, or wear armor.",
                props("item", "string", "Item to equip.", "slot", "string", "hand (default), offhand or armor."), "item"));
        a.add(tool("give", "Throw items to a player, or drop them on the ground when no player is given.",
                props("item", "string", "Item id or name.", "count", "integer", "How many, default all.",
                        "player", "string", "Player to give to. Empty drops at your feet."), "item"));
        a.add(tool("use_item", "Right click with an item in the air: throw, drink, shoot a bow, use a bucket or ender eye, and so on.",
                props("item", "string", "Item to use, default the held item.",
                        "x", "number", "Optional X to look at.", "y", "number", "Optional Y to look at.", "z", "number", "Optional Z to look at.",
                        "entity", "string", "Optional entity to aim at.")));
        a.add(tool("use_block", "Right click a block: open doors, press buttons, pull levers, sleep in a bed, plant seeds, till with a hoe, fill a bucket, light a portal, trade tables and so on.",
                props("x", "integer", "X", "y", "integer", "Y", "z", "integer", "Z",
                        "item", "string", "Item to hold while clicking, default the held item. \"none\" clicks with an empty hand (take items out)."), "x", "y", "z"));
        a.add(tool("use_entity", "Right click an entity nearby: breed or feed animals, shear sheep, milk cows, mount, name tag, and so on.",
                props("target", "string", "Entity type or name.", "item", "string", "Item to hold, for example wheat or shears."), "target"));
        a.add(tool("container", "Open a chest, barrel, shulker box or other container and list, deposit or withdraw items.",
                props("x", "integer", "X", "y", "integer", "Y", "z", "integer", "Z",
                        "action", "string", "list (default), deposit or withdraw.",
                        "item", "string", "Item filter for deposit or withdraw. Empty means everything.",
                        "count", "integer", "How many items, default all."), "x", "y", "z"));
        a.add(tool("screen", "Use any block's screen (GUI) of any mod like a player: open it, read its slots and values, put items into a slot, "
                        + "take from a slot, click a slot, press a button, close it. Works on machines, workbenches, anvils, barrels, crucibles and so on.",
                props("action", "string", "open (x y z of a block, or only item to open a held item's own screen like a TFC vessel or the casting screen of a molten vessel), look, put (slot, item, count), take (slot), click (slot, button 0 left 1 right, mode pickup, quick_move, swap, throw or pickup_all), button (id), close.",
                        "x", "integer", "X", "y", "integer", "Y", "z", "integer", "Z",
                        "slot", "integer", "Slot index on the open screen, as listed by open or look.",
                        "from", "integer", "For put: the exact screen slot to take from, when several items share an id (molds with different contents).",
                        "item", "string", "Item for put; for open, an item to hold while right clicking (default empty hand), or alone the item whose screen to open.",
                        "count", "integer", "How many for put, default 1.",
                        "button", "integer", "Mouse button for click (0 left, 1 right) or with action button the button id.",
                        "mode", "string", "Click mode for click, default pickup."), "action"));
        a.add(tool("wait", "Wait for the current action to finish, for news, or just for time to pass. Returns early on chat messages.",
                props("seconds", "integer", "1 to 50, default 30.")));
        a.add(tool("set_goal", "Set or change your own long term goal. It stays active across turns until finished.",
                props("goal", "string", "The goal."), "goal"));
        a.add(tool("finish_goal", "Mark the current goal as done (or impossible) and stop working on it.",
                props("summary", "string", "Short summary of how it went.")));
        a.add(tool("set_notes", "Replace your notes. They are shown to you at the start of every turn. Keep them short (base location, progress, plans).",
                props("notes", "string", "The new notes, at most 2000 characters."), "notes"));
        return a;
    }

    public static boolean handles(String name) {
        return switch (name) {
            case "status", "chat", "go_to", "follow", "stop", "mine", "collect_items", "craft", "smelt", "place_block", "break_block",
                    "attack", "explore", "build", "eat", "equip", "give", "use_item", "use_block", "use_entity", "container", "wait", "set_goal",
                    "finish_goal", "set_notes", "fish", "fill_holes", "guard", "build_house", "light_area", "farm", "knap", "drink", "firepit", "pit_kiln", "cook", "screen", "cast", "smith", "charcoal_pit", "forge", "alloy", "nether_portal", "use_portal", "blaze_rods", "find_stronghold", "fight_dragon", "barter" -> true;
            default -> false;
        };
    }

    /** Adds new chat messages and events to a tool result. */
    public static void decorate(UUID botId, JsonObject result) {
        Bot b = bot(botId);
        if (b == null || result == null || !result.has("content")) return;
        String news = b.session.drainNews();
        if (news.isEmpty()) return;
        JsonArray content = result.getAsJsonArray("content");
        if (!content.isEmpty() && content.get(0).isJsonObject()) {
            JsonObject c = content.get(0).getAsJsonObject();
            c.addProperty("text", c.get("text").getAsString() + news);
        }
    }

    private static Bot bot(UUID id) {
        BotManager m = BotManager.get();
        return m == null ? null : m.byPlayer(id);
    }

    public static JsonObject call(UUID botId, String name, JsonObject a) {
        Bot b = bot(botId);
        if (b == null) return text("You are not in the world right now.", true);
        JsonObject r = call0(b, name, a);
        if (READ_ONLY.contains(name)) return r;
        try {
            String t = r.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
            boolean failed = r.has("isError") && r.get("isError").getAsBoolean() || t.startsWith("Failed: ");
            String key = name + " " + (a == null ? "{}" : a.toString());
            String why = t.length() > 80 ? t.substring(0, 80) : t;
            synchronized (b.failMemo) {
                if (!failed) {
                    b.failMemo.remove(key);
                    return r;
                }
                Integer times = b.failMemo.merge(key, 1, Integer::sum);
                Integer same = b.failMemo.merge(name + " => " + why, 1, Integer::sum);
                while (b.failMemo.size() > 64) b.failMemo.remove(b.failMemo.keySet().iterator().next());
                String tip = times >= 2 ? "\nYou already made exactly this call " + times + " times and it failed every time. Do not call it again like this. "
                        + "Change the plan: another spot, another tool, get what is missing first, or ask " + b.rec.ownerName + "."
                        : same >= 3 ? "\nThis tool failed the same way " + same + " times now. Fix the cause before trying again."
                        : "";
                if (!tip.isEmpty()) r.getAsJsonArray("content").get(0).getAsJsonObject().addProperty("text", t + tip);
            }
        } catch (RuntimeException ignored) {
            // Odd result shape, return as is.
        }
        return r;
    }

    private static final Set<String> READ_ONLY = Set.of("status", "wait", "chat", "set_goal", "finish_goal", "set_notes");

    private static JsonObject call0(Bot b, String name, JsonObject a) {
        try {
            return switch (name) {
                // Tool calls time out after about a minute on the Claude side, so waits stay under that.
                case "wait" -> waitFor(b, clamp(integer(a, "seconds", 30), 1, 50));
                case "chat" -> {
                    String t = str(a, "text", "").trim();
                    if (t.isEmpty()) yield text("text is empty", true);
                    b.session.spoke = true;
                    b.say(t);
                    yield text("Said it.", false);
                }
                default -> {
                    Object r = onServer(b, () -> start(b, name, a));
                    if (r instanceof Action act) {
                        if (act.endless()) yield text("Started " + act.describe() + ". You walk behind them (never teleport) until you start another action or call stop.", false);
                        yield await(b, act, BLOCK_SECONDS);
                    }
                    if (r instanceof Err e) yield text(e.msg, true);
                    yield text(String.valueOf(r), false);
                }
            };
        } catch (TimeoutException e) {
            return text("The server did not answer in time (paused or lagging).", true);
        } catch (Exception e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            return text("Error: " + c, true);
        }
    }


    /** What the bot could knap right now, grouped by knapping kind, so Claude can pick an exact id. */
    private static String knapList(ServerPlayer p) {
        java.util.Map<String, java.util.TreeSet<String>> by = new java.util.TreeMap<>();
        for (Tfc.KnapOption o : Tfc.knapRecipes(p, null)) by.computeIfAbsent(o.type(), k -> new java.util.TreeSet<>()).add(Inv.id(o.result()));
        StringBuilder sb = new StringBuilder("Knapping results by kind (you need the input in one stack):");
        for (var e : by.entrySet()) {
            sb.append("\n").append(e.getKey()).append(": ");
            int n = 0;
            for (String id : e.getValue()) {
                if (n++ >= 40) {
                    sb.append(" ...");
                    break;
                }
                sb.append(n > 1 ? ", " : "").append(id);
            }
        }
        return sb.toString();
    }

    /** Matches a loose name like "axe head" to a knapping result, preferring ones the bot has the input for. */
    private static Item knapByName(ServerPlayer p, String q) {
        String want = q.toLowerCase(Locale.ROOT).replace(' ', '_');
        Item best = null;
        for (Tfc.KnapOption o : Tfc.knapRecipes(p, null)) {
            String id = Inv.id(o.result());
            if (!id.contains(want)) continue;
            if (best == null || Tfc.canKnap(p, o)) best = o.result();
        }
        return best;
    }

    private record Err(String msg) {}

    private static Object onServer(Bot b, java.util.function.Supplier<Object> c) throws Exception {
        return b.server.submit(c).get(10, TimeUnit.SECONDS);
    }

    private static JsonObject await(Bot b, Action a, int seconds) throws InterruptedException {
        a.awaited = true;
        long end = System.currentTimeMillis() + seconds * 1000L;
        boolean chat = false;
        try {
            while (!a.done() && System.currentTimeMillis() < end) {
                if (b.session.hasUrgent()) {
                    chat = true;
                    break;
                }
                Thread.sleep(100);
            }
        } finally {
            a.awaited = false;
        }
        if (a.done()) {
            // The caller waited for this one, so it gets the result even if something else already marked it reported.
            a.reported.set(true);
            return text((a.failed ? "Failed: " : "Done: ") + a.result(), false);
        }
        return text("Still working: " + a.describe() + "." + (chat ? " Stopped waiting because news arrived." : "")
                + " It keeps going in the background and you get an event when it ends."
                + " Call wait to keep waiting, or start another action to replace it.", false);
    }

    private static JsonObject waitFor(Bot b, int seconds) throws InterruptedException {
        Action a = b.action;
        if (a != null && !a.done()) return await(b, a, seconds);
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end && !b.session.hasUrgent()) Thread.sleep(100);
        return text("Waited " + Math.max(0, seconds - (end - System.currentTimeMillis()) / 1000) + "s.", false);
    }

    /** Runs on the server thread. Returns an Action to wait for, an Err, or a plain result. */
    private static Object start(Bot b, String name, JsonObject a) {
        ServerPlayer p = b.player();
        if (p == null) return new Err("You are not in the world right now.");
        if (!p.isAlive()) return new Err("You are dead, wait a moment to respawn.");
        BotManager.Record rec = b.rec;
        switch (name) {
            case "status" -> {
                return status(b, p);
            }
            case "stop" -> {
                b.stopCurrent(p, "stopped");
                if (bool(a, "stay", false)) {
                    b.setGuard(false);
                    b.setFollow(false);
                    return "Stopped. Staying here.";
                }
                if (!rec.follow) return "Stopped.";
                if (rec.goalActive && !rec.goal.isBlank()) return "Stopped. You stay here while the goal is active, call follow to go with " + rec.ownerName + ".";
                return "Stopped. A few seconds after this turn you walk back to " + rec.ownerName + ", use stay true to remain here.";
            }
            case "follow" -> {
                String who = str(a, "player", "");
                ServerPlayer t;
                if (who.isEmpty() || who.equalsIgnoreCase(rec.ownerName)) {
                    t = b.owner();
                    if (t == null) return new Err(rec.ownerName + " is not online.");
                    b.setFollow(true);
                } else {
                    t = b.server.getPlayerList().getPlayerByName(who);
                    if (t == null) return new Err(who + " is not online.");
                }
                Action f = new Actions.Follow(t.getUUID(), com.kxinha.claudecompanion.Config.botFollowDistance);
                b.start(f);
                return f;
            }
            case "guard" -> {
                if (!bool(a, "on", true)) {
                    b.setGuard(false);
                    return "Bodyguard mode off.";
                }
                ServerPlayer o = b.owner();
                if (o == null) return new Err(rec.ownerName + " is not online.");
                b.setGuard(true);
                Action f = new Actions.Follow(o.getUUID(), com.kxinha.claudecompanion.Config.botFollowDistance);
                b.start(f);
                return "Bodyguard mode on. You walk with " + rec.ownerName + " and fight monsters near them by yourself, even between turns. "
                        + "Keep a sword, armor, a shield and food ready. stop with stay true, or guard on false, ends it.";
            }
            case "set_goal" -> {
                String g = str(a, "goal", "").trim();
                if (g.isEmpty()) return new Err("goal is empty");
                rec.goal = g.length() > 1000 ? g.substring(0, 1000) : g;
                rec.goalActive = true;
                b.manager.save();
                return "Goal set.";
            }
            case "finish_goal" -> {
                rec.goalActive = false;
                String s = str(a, "summary", "");
                if (!s.isBlank()) rec.notes = (rec.notes.isBlank() ? "" : rec.notes + " ") + "Finished goal: " + s;
                if (rec.notes.length() > 2000) rec.notes = rec.notes.substring(rec.notes.length() - 2000);
                b.manager.save();
                return "Goal finished. You stay with " + rec.ownerName + " until you get a new one.";
            }
            case "set_notes" -> {
                String n = str(a, "notes", "").trim();
                rec.notes = n.length() > 2000 ? n.substring(0, 2000) : n;
                b.manager.save();
                return "Notes saved.";
            }
            case "equip" -> {
                return equip(p, str(a, "item", ""), str(a, "slot", "hand").toLowerCase(Locale.ROOT));
            }
            default -> {
                Object o = makeAction(b, p, name, a);
                if (o instanceof Action act) b.start(act);
                return o;
            }
        }
    }

    private static Object makeAction(Bot b, ServerPlayer p, String name, JsonObject a) {
        switch (name) {
            case "go_to" -> {
                String who = str(a, "player", "");
                String ent = str(a, "entity", "");
                if (!who.isEmpty()) {
                    ServerPlayer t = b.server.getPlayerList().getPlayerByName(who);
                    if (t == null) return new Err(who + " is not online.");
                    if (t.level() != p.level()) return new Err(who + " is in another dimension (" + t.serverLevel().dimension().location() + ").");
                    return new Actions.GoTo(null, t.getUUID(), dbl(a, "range", 2.5));
                }
                if (!ent.isEmpty()) {
                    Predicate<Entity> f = Actions.entityFilter(ent);
                    Entity best = null;
                    for (Entity e : p.serverLevel().getEntities(p, p.getBoundingBox().inflate(64), e -> e.isAlive() && f.test(e))) {
                        if (best == null || e.distanceTo(p) < best.distanceTo(p)) best = e;
                    }
                    if (best == null) return new Err("No " + ent + " within 64 blocks. Use explore with looking_for " + ent + " to search farther.");
                    return new Actions.GoTo(null, best.getUUID(), dbl(a, "range", 2.5));
                }
                if (!a.has("x") || !a.has("z")) return new Err("Give x and z (y optional), or player, or entity.");
                boolean anyHeight = !a.has("y") || a.get("y").isJsonNull();
                double y = anyHeight ? p.getY() : dbl(a, "y", p.getY());
                return new Actions.GoTo(new Vec3(dbl(a, "x", 0), y, dbl(a, "z", 0)), null, Math.max(0.5, dbl(a, "range", 1.5)), anyHeight);
            }
            case "mine" -> {
                String q = str(a, "block", "");
                Predicate<BlockState> f = Inv.blockFilter(q);
                if (f == null) return new Err("Unknown block " + q + ". Check the id with search_registry.");
                return new Actions.Mine(f, q, clamp(integer(a, "count", 1), 1, 256), clamp(integer(a, "radius", 48), 4, 96), bool(a, "force", false));
            }
            case "collect_items" -> {
                String q = str(a, "item", "");
                return new Actions.Collect(q.isEmpty() ? s -> true : Inv.itemFilter(q), clamp(integer(a, "radius", 16), 2, 32));
            }
            case "craft" -> {
                String q = str(a, "item", "");
                Item it = Inv.exactItem(q);
                if (it == null) return new Err("Unknown item " + q + ". Use the exact id from search_registry or get_recipes.");
                return new Actions.Craft(it, clamp(integer(a, "count", 1), 1, 576));
            }
            case "smelt" -> {
                String fuelQ = str(a, "fuel", "");
                Predicate<ItemStack> fuel = fuelQ.isEmpty() ? null : Inv.itemFilter(fuelQ);
                if (bool(a, "collect_only", false)) return new Actions.Smelt(s -> false, "output", 0, fuel);
                String q = str(a, "item", "");
                if (q.isEmpty()) return new Err("Say which item to smelt, or collect_only true.");
                Predicate<ItemStack> in = Inv.itemFilter(q);
                int have = Inv.count(p, in);
                if (have == 0) return new Err("You have no " + q + ".");
                return new Actions.Smelt(in, q, clamp(integer(a, "count", have), 1, Math.min(64, have)), fuel);
            }
            case "place_block" -> {
                String q = str(a, "item", str(a, "block", "")).trim();
                if (q.isEmpty()) return new Err("place_block needs item, the block item to place.");
                Predicate<ItemStack> f = Inv.itemFilter(q);
                if (Inv.find(p, f) < 0) return new Err("You have no " + q + ".");
                BlockPos pos;
                if (a.has("x") && a.has("y") && a.has("z")) {
                    pos = new BlockPos(integer(a, "x", 0), integer(a, "y", 0), integer(a, "z", 0));
                } else {
                    pos = Actions.freeSpot(p);
                    if (pos == null) return new Err("No free spot next to you, give coordinates.");
                }
                return new Actions.Place(f, q, pos);
            }
            case "break_block" -> {
                return new Actions.BreakAt(new BlockPos(integer(a, "x", 0), integer(a, "y", 0), integer(a, "z", 0)));
            }
            case "attack" -> {
                String q = str(a, "target", "hostile");
                return new Actions.Attack(Actions.entityFilter(q), Actions.foodWord(q) ? "food animals" : q, clamp(integer(a, "count", 1), 1, 64), null);
            }
            case "explore" -> {
                return explore(p, a);
            }
            case "build" -> {
                String q = str(a, "item", "");
                Predicate<ItemStack> f = Inv.itemFilter(q);
                if (q.isBlank() || Inv.find(p, f) < 0) return new Err("You have no " + q + ".");
                String mode = str(a, "mode", "fill").toLowerCase(Locale.ROOT);
                if (!Set.of("fill", "hollow", "walls", "floor", "roof").contains(mode)) return new Err("mode must be fill, hollow, walls, floor or roof.");
                String list = str(a, "positions", "").trim();
                if (!list.isEmpty()) {
                    java.util.regex.Matcher mt = java.util.regex.Pattern.compile("-?\\d+").matcher(list);
                    java.util.List<Integer> n = new java.util.ArrayList<>();
                    while (mt.find()) n.add(Integer.parseInt(mt.group()));
                    if (n.isEmpty() || n.size() % 3 != 0) return new Err("positions must be x,y,z triples, for example \"10,64,5 11,64,5\". Got " + n.size() + " numbers.");
                    java.util.LinkedHashSet<BlockPos> set = new java.util.LinkedHashSet<>();
                    for (int i = 0; i < n.size(); i += 3) set.add(new BlockPos(n.get(i), n.get(i + 1), n.get(i + 2)));
                    if (set.size() > Actions.Build.MAX) return new Err("That is more than " + Actions.Build.MAX + " blocks, split it into smaller parts.");
                    for (BlockPos c : set) if (Math.sqrt(c.distSqr(p.blockPosition())) > 96) return new Err(Actions.fmt(c) + " is more than 96 blocks away, go_to there first.");
                    java.util.List<BlockPos> spots = new java.util.ArrayList<>(set);
                    // Bottom up so every block has something under it, in the given order within a layer.
                    spots.sort(java.util.Comparator.comparingInt(BlockPos::getY));
                    return new Actions.Build(f, q, spots);
                }
                for (String k : new String[]{"x1", "y1", "z1", "x2", "y2", "z2"}) if (!a.has(k)) return new Err("Give both corners, x1 y1 z1 and x2 y2 z2, or a positions list.");
                BlockPos c1 = new BlockPos(integer(a, "x1", 0), integer(a, "y1", 0), integer(a, "z1", 0));
                BlockPos c2 = new BlockPos(integer(a, "x2", 0), integer(a, "y2", 0), integer(a, "z2", 0));
                if (Math.sqrt(c1.distSqr(p.blockPosition())) > 64 && Math.sqrt(c2.distSqr(p.blockPosition())) > 64) return new Err("That is more than 64 blocks away, go_to there first.");
                java.util.List<BlockPos> spots = Actions.Build.shape(c1, c2, mode);
                if (spots.size() > Actions.Build.MAX) return new Err("That is more than " + Actions.Build.MAX + " blocks, split it into smaller parts.");
                return new Actions.Build(f, q, spots);
            }
            case "eat" -> {
                String q = str(a, "item", "");
                return new Actions.Eat(q.isEmpty() ? null : Inv.itemFilter(q));
            }
            case "give" -> {
                String q = str(a, "item", "");
                Predicate<ItemStack> f = Inv.itemFilter(q);
                String who = str(a, "player", "");
                UUID to = null;
                if (!who.isEmpty()) {
                    ServerPlayer t = b.server.getPlayerList().getPlayerByName(who);
                    if (t == null) return new Err(who + " is not online.");
                    to = t.getUUID();
                }
                return new Actions.Give(f, q, clamp(integer(a, "count", 100000), 1, 100000), to);
            }
            case "knap" -> {
                if (!Tfc.loaded()) return new Err("knap needs TerraFirmaCraft.");
                String q = str(a, "item", "").trim();
                if (q.isEmpty()) return knapList(p);
                Item it = Inv.exactItem(q);
                if (it == null) it = knapByName(p, q);
                if (it == null) return new Err("No knapping result matches " + q + ". Call knap without item to list them.");
                String r = Tfc.knap(p, it, clamp(integer(a, "count", 1), 1, 64));
                return r.startsWith("Failed") ? new Err(r) : r;
            }
            case "drink" -> {
                if (!Tfc.loaded()) return new Err("drink needs TerraFirmaCraft; in vanilla there is no thirst.");
                return new Tfc.Drink();
            }
            case "cook" -> {
                if (!Tfc.loaded()) return new Err("cook needs TerraFirmaCraft, use smelt with a furnace.");
                String q = str(a, "item", "").trim();
                return new Tfc.Cook(q.isEmpty() ? Tfc.RAW_FOOD : Inv.itemFilter(q), clamp(integer(a, "count", 8), 1, 64));
            }
            case "charcoal_pit" -> {
                if (!Tfc.loaded()) return new Err("charcoal_pit needs TerraFirmaCraft.");
                return new Tfc.CharcoalPit();
            }
            case "forge" -> {
                if (!Tfc.loaded()) return new Err("forge needs TerraFirmaCraft.");
                return new Tfc.BuildForge();
            }
            case "smith" -> {
                if (!Tfc.loaded()) return new Err("smith needs TerraFirmaCraft.");
                boolean weld = a != null && a.has("weld") && a.get("weld").getAsBoolean();
                String t = str(a, "target", "").trim();
                if (t.isEmpty() && !weld) return new Err("smith needs a target, like pickaxe_head.");
                String q = str(a, "item", "").trim();
                java.util.function.Predicate<net.minecraft.world.item.ItemStack> in = q.isEmpty()
                        ? s -> !s.isEmpty() && !Inv.id(s.getItem()).contains("mold") && (Inv.id(s.getItem()).contains("ingot") || Inv.id(s.getItem()).contains("bloom"))
                        : Inv.itemFilter(q);
                return new Tfc.Smith(t, in, weld).times(clamp(integer(a, "count", 1), 1, 32));
            }
            case "alloy" -> {
                if (!Tfc.loaded()) return new Err("alloy needs TerraFirmaCraft.");
                return Tfc.alloy(p, str(a, "metal", "list").trim(), integer(a, "ingots", 0));
            }
            case "cast" -> {
                if (!Tfc.loaded()) return new Err("cast needs TerraFirmaCraft.");
                if (a != null && a.has("extract") && a.get("extract").getAsBoolean()) return Tfc.extractMolds(p);
                String q = str(a, "item", "").trim();
                return new Tfc.Cast(q.isEmpty() ? s -> true : Inv.itemFilter(q), clamp(integer(a, "count", 64), 1, 64));
            }
            case "pit_kiln" -> {
                if (!Tfc.loaded()) return new Err("pit_kiln needs TerraFirmaCraft.");
                String q = str(a, "item", "").trim();
                return new Tfc.PitKiln(q.isEmpty() ? Tfc.UNFIRED : Inv.itemFilter(q));
            }
            case "firepit" -> {
                if (!Tfc.loaded()) return new Err("firepit needs TerraFirmaCraft; use a furnace or a campfire.");
                return new Tfc.Firepit();
            }
            case "use_item" -> {
                String q = str(a, "item", "");
                Vec3 look = a.has("x") && a.has("y") && a.has("z") ? new Vec3(dbl(a, "x", 0), dbl(a, "y", 0), dbl(a, "z", 0)) : null;
                UUID ent = null;
                String e = str(a, "entity", "");
                if (!e.isEmpty()) {
                    Predicate<Entity> f = Actions.entityFilter(e);
                    Entity best = null;
                    for (Entity x : p.serverLevel().getEntities(p, p.getBoundingBox().inflate(32), x -> x.isAlive() && f.test(x))) {
                        if (best == null || x.distanceTo(p) < best.distanceTo(p)) best = x;
                    }
                    if (best == null) return new Err("No " + e + " within 32 blocks.");
                    ent = best.getUUID();
                }
                return new Actions.UseItem(q.isEmpty() ? null : Inv.itemFilter(q), look, ent);
            }
            case "use_block" -> {
                String q = str(a, "item", "");
                Predicate<ItemStack> f = q.isEmpty() ? null : EMPTY_WORDS.contains(q.toLowerCase(Locale.ROOT)) ? ItemStack::isEmpty : Inv.itemFilter(q);
                return new Actions.UseBlock(new BlockPos(integer(a, "x", 0), integer(a, "y", 0), integer(a, "z", 0)), f);
            }
            case "use_entity" -> {
                String q = str(a, "item", "");
                String t = str(a, "target", "");
                return new Actions.UseEntity(Actions.entityFilter(t), t, q.isEmpty() ? null : Inv.itemFilter(q));
            }
            case "build_house" -> {
                Integer x = a.has("x") ? integer(a, "x", 0) : null, y = a.has("y") ? integer(a, "y", 0) : null, z = a.has("z") ? integer(a, "z", 0) : null;
                if ((x == null) != (z == null)) return new Err("Give both x and z for the corner, or neither to build in front of you.");
                if (x != null && Math.hypot(x - p.getX(), z - p.getZ()) > 48) return new Err("That corner is more than 48 blocks away, go_to there first.");
                int wd = clamp(integer(a, "width", 7), 5, 21), dp = clamp(integer(a, "depth", 7), 5, 21);
                String style = str(a, "style", "cabin").toLowerCase(Locale.ROOT);
                boolean cabin = !style.equals("simple") && !style.equals("box") && !style.equals("flat");
                Object o = Plans.house(b, p, x, y, z, wd, dp, clamp(integer(a, "height", Math.min(wd, dp) >= 11 ? 4 : 3), 3, 6),
                        str(a, "door", "").toLowerCase(Locale.ROOT), str(a, "material", ""), str(a, "roof", ""), bool(a, "windows", true), bool(a, "torches", true),
                        cabin, bool(a, "gather", true));
                return o instanceof String msg ? new Err(msg) : o;
            }
            case "barter" -> {
                return new Vanilla.Barter(clamp(integer(a, "ingots", 64), 1, 64));
            }
            case "fight_dragon" -> {
                return new Vanilla.Dragon();
            }
            case "find_stronghold" -> {
                return new Vanilla.Stronghold();
            }
            case "blaze_rods" -> {
                return new Vanilla.BlazeRods(clamp(integer(a, "count", 7), 1, 64));
            }
            case "use_portal" -> {
                return new Vanilla.UsePortal(bool(a, "end", false));
            }
            case "nether_portal" -> {
                BlockPos at = a.has("x") && a.has("z") ? new BlockPos(integer(a, "x", 0), integer(a, "y", p.getBlockY()), integer(a, "z", 0)) : null;
                Object o = Vanilla.portal(b, p, at);
                return o instanceof String msg ? new Err(msg) : o;
            }
            case "farm" -> {
                Object o = Plans.farm(b, p, clamp(integer(a, "radius", 8), 3, 16), clamp(integer(a, "count", 24), 1, 80));
                return o instanceof String msg ? new Err(msg) : o;
            }
            case "light_area" -> {
                Object o = Plans.light(p, clamp(integer(a, "radius", 12), 3, 24));
                return o instanceof String msg ? new Err(msg) : o;
            }
            case "fish" -> {
                return new Actions.Fish(clamp(integer(a, "count", 10), 1, 64), clamp(integer(a, "radius", 32), 8, 64));
            }
            case "fill_holes" -> {
                String q = str(a, "item", "");
                Predicate<ItemStack> dirt = st -> st.is(net.minecraft.world.item.Items.DIRT);
                Predicate<ItemStack> f = !q.isBlank() ? Inv.itemFilter(q) : Inv.find(p, dirt) >= 0 ? dirt : Inv.JUNK;
                if (Inv.find(p, f) < 0) return new Err(q.isBlank() ? "You carry no dirt, cobblestone or similar block to fill with." : "You have no " + q + ".");
                int r = clamp(integer(a, "radius", 16), 2, 48);
                boolean tunnels = bool(a, "tunnels", false);
                var lvl = p.serverLevel();
                java.util.List<BlockPos> spots = new java.util.ArrayList<>();
                for (long l : b.dug) {
                    BlockPos c = BlockPos.of(l);
                    if (c.distSqr(p.blockPosition()) > (double) r * r) continue;
                    var st = lvl.getBlockState(c);
                    if (!st.canBeReplaced()) continue;
                    if (!tunnels && lvl.getBrightness(net.minecraft.world.level.LightLayer.SKY, c) == 0) continue;
                    spots.add(c);
                }
                if (spots.isEmpty()) return ("No holes of yours to fill within " + r + " blocks" + (tunnels ? "" : " (open to the sky; tunnels true also fills tunnels)") + ".");
                spots.sort(java.util.Comparator.<BlockPos>comparingInt(c -> c.getY()).thenComparingDouble(c -> c.distSqr(p.blockPosition())));
                if (spots.size() > Actions.Build.MAX) spots = new java.util.ArrayList<>(spots.subList(0, Actions.Build.MAX));
                int have = Inv.count(p, f);
                if (have < spots.size()) spots = new java.util.ArrayList<>(spots.subList(0, have));
                return new Actions.Build(f, q.isBlank() ? "dirt or cobblestone" : q, spots);
            }
            case "screen" -> {
                String op = str(a, "action", "look").toLowerCase(Locale.ROOT);
                if (op.equals("open")) {
                    String q = str(a, "item", "");
                    if (!a.has("x") || !a.has("y") || !a.has("z")) {
                        if (q.isEmpty()) return new Err("open needs x, y and z of a block, or just an item whose own screen to open (a vessel, a bag).");
                        return Screens.openItem(p, Inv.itemFilter(q));
                    }
                    return new Screens.Open(new BlockPos(integer(a, "x", 0), integer(a, "y", 0), integer(a, "z", 0)), q.isEmpty() ? null : Inv.itemFilter(q));
                }
                var m = Screens.open(p);
                if (m == null) return new Err("No screen is open. Use screen with action open and the block's x y z first.");
                switch (op) {
                    case "look" -> { return Screens.describe(p, m); }
                    case "close" -> {
                        p.closeContainer();
                        return "Closed the screen.";
                    }
                    case "put" -> {
                        String q = str(a, "item", "");
                        if ((q.isEmpty() && !a.has("from")) || !a.has("slot")) return new Err("put needs slot and item (or from, the screen slot to move from).");
                        if (a.has("from")) {
                            // A precise source slot, for several items with the same id but different contents.
                            int from = integer(a, "from", -1);
                            if (from < 0 || from >= m.slots.size() || m.slots.get(from).getItem().isEmpty()) return new Err("from must be a non empty slot of this screen.");
                            ItemStack src = m.slots.get(from).getItem();
                            return Screens.put(p, m, integer(a, "slot", -1), x -> x == src, clamp(integer(a, "count", 1), 1, 6400), x -> true);
                        }
                        return Screens.put(p, m, integer(a, "slot", -1), Inv.itemFilter(q), clamp(integer(a, "count", 1), 1, 6400));
                    }
                    case "take" -> { return Screens.take(p, m, integer(a, "slot", -1)); }
                    case "click" -> {
                        String mode = Screens.clickTypes().get(str(a, "mode", "pickup").toLowerCase(Locale.ROOT));
                        if (mode == null) return new Err("mode must be pickup, quick_move, swap, throw or pickup_all.");
                        int sl = integer(a, "slot", -1);
                        if (sl < -999 || sl >= m.slots.size()) return new Err("No slot " + sl + ".");
                        Screens.click(p, m, sl, integer(a, "button", 0), net.minecraft.world.inventory.ClickType.valueOf(mode));
                        return "Clicked. " + Screens.describe(p, m);
                    }
                    case "button" -> {
                        String r = Screens.button(p, m, integer(a, "button", 0));
                        return r + " " + Screens.describe(p, m);
                    }
                    default -> { return new Err("action must be open, look, put, take, click, button or close."); }
                }
            }
            case "container" -> {
                String op = str(a, "action", "list").toLowerCase(Locale.ROOT);
                if (!Set.of("list", "deposit", "withdraw").contains(op)) return new Err("action must be list, deposit or withdraw.");
                String q = str(a, "item", "");
                return new Actions.ContainerOp(new BlockPos(integer(a, "x", 0), integer(a, "y", 0), integer(a, "z", 0)), op,
                        q.isEmpty() ? s -> true : Inv.itemFilter(q), clamp(integer(a, "count", 100000), 1, 100000));
            }
            default -> {
                return new Err("Unknown tool " + name);
            }
        }
    }

    private static final String[][] DIRS = {{"north", "0", "-1"}, {"south", "0", "1"}, {"east", "1", "0"}, {"west", "-1", "0"},
            {"northeast", "1", "-1"}, {"northwest", "-1", "-1"}, {"southeast", "1", "1"}, {"southwest", "-1", "1"}};

    private static Object explore(ServerPlayer p, JsonObject a) {
        String dir = str(a, "direction", "any").toLowerCase(Locale.ROOT).replace(" ", "").replace("_", "").replace("-", "");
        String[] d = null;
        for (String[] x : DIRS) {
            // north or n, northeast or ne
            String abbr = x[0].length() > 5 ? "" + x[0].charAt(0) + x[0].charAt(5) : x[0].substring(0, 1);
            if (x[0].equals(dir) || abbr.equals(dir)) d = x;
        }
        if (d == null) {
            if (!dir.isEmpty() && !dir.equals("any") && !dir.equals("random")) return new Err("direction must be north, south, east, west, northeast, northwest, southeast, southwest or any.");
            d = DIRS[p.getRandom().nextInt(DIRS.length)];
        }
        int dist = clamp(integer(a, "distance", 128), 16, 1500);
        String q = str(a, "looking_for", "").trim();
        Predicate<BlockState> blocks = null;
        Predicate<Entity> entities = null;
        if (!q.isEmpty()) {
            String e = q.toLowerCase(Locale.ROOT).replace(' ', '_');
            if (e.equals("village") || e.equals("villages")) e = "villager";
            String structure = switch (e.replace("minecraft:", "")) {
                case "fortress", "nether_fortress", "fortresses" -> "minecraft:nether_bricks";
                case "bastion", "bastion_remnant" -> "minecraft:gilded_blackstone";
                default -> null;
            };
            if (structure != null) {
                return new Actions.Explore(Double.parseDouble(d[1]), Double.parseDouble(d[2]), d[0], dist, q, Inv.blockFilter(structure), null).far();
            }
            if (Actions.foodWord(e)) {
                entities = Actions::foodAnimal;
                q = "food animals";
            } else if (Actions.FOOD_ANIMALS.contains(e.replace("minecraft:", "")) && Actions.Eat.goodFood(p) < 6) {
                // Low on food and looking for one kind of meat: the chicken on the way is just as good.
                entities = Actions::foodAnimal;
                q = e.replace("minecraft:", "") + " or any other food animal (you are low on food)";
            } else if (entityType(e)) {
                entities = Actions.entityFilter(e);
            } else {
                blocks = Inv.blockFilter(q);
                if (blocks == null || !anyBlock(blocks)) return new Err("Unknown block or entity " + q + ". Check the id with search_registry.");
            }
        }
        return new Actions.Explore(Double.parseDouble(d[1]), Double.parseDouble(d[2]), d[0], dist, q.isEmpty() ? null : q, blocks, entities);
    }

    /** An entity type has this id or path. */
    private static boolean entityType(String q) {
        for (net.minecraft.resources.ResourceLocation rl : net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.keySet()) {
            if (rl.toString().equals(q) || rl.getPath().equals(q)) return true;
        }
        return false;
    }

    private static boolean anyBlock(Predicate<BlockState> f) {
        for (net.minecraft.world.level.block.Block bl : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            if (f.test(bl.defaultBlockState())) return true;
        }
        return false;
    }

    private static Object equip(ServerPlayer p, String q, String slot) {
        Predicate<ItemStack> f = Inv.itemFilter(q);
        int i = Inv.find(p, f);
        if (i < 0) return new Err("You have no " + q + ".");
        ItemStack s = p.getInventory().getItem(i);
        switch (slot) {
            case "offhand" -> {
                ItemStack off = p.getItemBySlot(EquipmentSlot.OFFHAND).copy();
                p.setItemSlot(EquipmentSlot.OFFHAND, s.copy());
                p.getInventory().setItem(i, off);
                return "Holding " + Inv.id(s.getItem()) + " in the offhand.";
            }
            case "armor", "head", "chest", "legs", "feet" -> {
                if (!(s.getItem() instanceof ArmorItem ai)) return new Err(Inv.id(s.getItem()) + " is not armor.");
                EquipmentSlot es = ai.getEquipmentSlot();
                ItemStack worn = p.getItemBySlot(es).copy();
                p.setItemSlot(es, s.copy());
                p.getInventory().setItem(i, worn);
                return "Wearing " + Inv.id(s.getItem()) + ".";
            }
            default -> {
                Inv.select(p, i);
                return "Holding " + Inv.id(p.getMainHandItem().getItem()) + ".";
            }
        }
    }

    private static JsonObject status(Bot b, ServerPlayer p) {
        JsonObject o = new JsonObject();
        o.addProperty("summary", b.statusLine());
        JsonObject armor = new JsonObject();
        for (EquipmentSlot s : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND}) {
            ItemStack st = p.getItemBySlot(s);
            armor.addProperty(s.getName(), st.isEmpty() ? "empty" : Inv.id(st.getItem()));
        }
        o.add("equipment", armor);
        JsonArray eff = new JsonArray();
        for (MobEffectInstance e : p.getActiveEffects()) eff.add(e.getDescriptionId().replace("effect.", "") + " " + (e.getAmplifier() + 1) + " " + e.getDuration() / 20 + "s");
        o.add("effects", eff);
        JsonObject inv = new JsonObject();
        Inv.summary(p).forEach((k, v) -> inv.addProperty(k.replace("minecraft:", ""), v));
        o.add("inventory", inv);
        o.addProperty("air", p.getAirSupply() + "/" + p.getMaxAirSupply());
        o.addProperty("on_fire", p.isOnFire());
        o.addProperty("in_water", p.isInWater());
        o.addProperty("light", p.serverLevel().getMaxLocalRawBrightness(p.blockPosition()));
        o.addProperty("biome", p.serverLevel().getBiome(p.blockPosition()).unwrapKey().map(k -> k.location().toString()).orElse("?"));
        BlockPos spawn = p.getRespawnPosition();
        o.addProperty("spawn_point", spawn == null ? "world spawn" : Actions.fmt(spawn) + " in " + p.getRespawnDimension().location());
        o.addProperty("goal", b.rec.goal.isBlank() ? "none" : b.rec.goal + (b.rec.goalActive ? "" : " (paused)"));
        o.addProperty("notes", b.rec.notes);
        if (!b.lastDeath.isEmpty()) o.addProperty("last_death", b.lastDeath);
        return o;
    }

    // JSON helpers

    private static JsonObject text(String t, boolean error) {
        JsonObject c = new JsonObject();
        c.addProperty("type", "text");
        c.addProperty("text", t);
        JsonArray arr = new JsonArray();
        arr.add(c);
        JsonObject out = new JsonObject();
        out.add("content", arr);
        out.addProperty("isError", error);
        return out;
    }

    private static JsonObject tool(String name, String desc, JsonObject properties, String... required) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", properties);
        if (required.length > 0) {
            JsonArray req = new JsonArray();
            for (String r : required) req.add(r);
            schema.add("required", req);
        }
        JsonObject t = new JsonObject();
        t.addProperty("name", name);
        t.addProperty("description", desc);
        t.add("inputSchema", schema);
        return t;
    }

    /** props("name", "type", "description", ...) */
    private static JsonObject props(String... triples) {
        JsonObject p = new JsonObject();
        for (int i = 0; i + 2 < triples.length; i += 3) {
            JsonObject o = new JsonObject();
            o.addProperty("type", triples[i + 1]);
            o.addProperty("description", triples[i + 2]);
            p.add(triples[i], o);
        }
        return p;
    }

    private static String str(JsonObject a, String k, String d) {
        return a.has(k) && a.get(k).isJsonPrimitive() ? a.get(k).getAsString() : d;
    }

    private static int integer(JsonObject a, String k, int d) {
        try {
            return a.has(k) && a.get(k).isJsonPrimitive() ? (int) Math.floor(a.get(k).getAsDouble()) : d;
        } catch (NumberFormatException e) {
            return d;
        }
    }

    private static double dbl(JsonObject a, String k, double d) {
        try {
            return a.has(k) && a.get(k).isJsonPrimitive() ? a.get(k).getAsDouble() : d;
        } catch (NumberFormatException e) {
            return d;
        }
    }

    private static boolean bool(JsonObject a, String k, boolean d) {
        return a.has(k) && a.get(k).isJsonPrimitive() ? a.get(k).getAsBoolean() : d;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
