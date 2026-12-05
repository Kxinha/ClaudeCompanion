package com.kxinha.claudecompanion.bot;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.kxinha.claudecompanion.ClaudeCompanion;
import com.kxinha.claudecompanion.Config;
import com.kxinha.claudecompanion.Msg;
import com.kxinha.claudecompanion.SessionManager;
import com.mojang.authlib.GameProfile;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;

/** Owns every companion bot in the world: spawning, saving, chat routing and the in game commands. */
public final class BotManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static volatile BotManager instance;

    /** What is saved per bot in world/claudecompanion/bots.json. */
    static final class Record {
        UUID owner;
        String ownerName = "";
        String name = "Claude";
        UUID uuid;
        String goal = "";
        boolean goalActive;
        String notes = "";
        boolean active = true;
        boolean follow = true;
        /** claude, none, or the player name the skin was copied from. */
        String skin = "claude";
        String skinValue = "";
        String skinSignature = "";
        /** Most recent last. */
        List<String> deaths = new ArrayList<>();
        /** Bodyguard mode: stays with the owner and fights monsters that come near them. */
        boolean guard;
        /** Useful blocks it has seen (crafting tables, furnaces, chests, beds...), kept up to date as it walks by. */
        List<Place> places = new ArrayList<>();
    }

    /** A remembered useful block. */
    static final class Place {
        String kind = "";
        String dim = "";
        int x, y, z;
        /** What was inside last time, for containers. */
        String note = "";
    }

    static int maxDeaths() {
        return Math.max(1, Config.botDeathMemory);
    }

    private final MinecraftServer server;
    private final SessionManager sessions;
    private final Path file;
    private final List<Record> records = new ArrayList<>();
    /** Live brains by owner. */
    private final Map<UUID, Bot> bots = new ConcurrentHashMap<>();
    /** Bots taken out of the world so the humans can skip the night, by owner, with the level they napped in. */
    private final Map<UUID, ServerLevel> napping = new ConcurrentHashMap<>();
    private int ticks;
    final Watch watch;

    public BotManager(MinecraftServer server, SessionManager sessions) {
        this.server = server;
        this.sessions = sessions;
        this.file = server.getWorldPath(LevelResource.ROOT).resolve("claudecompanion").resolve("bots.json");
        load();
        watch = new Watch(server);
        instance = this;
    }

    public static boolean isBot(UUID id) {
        BotManager m = instance;
        if (m == null || id == null) return false;
        synchronized (m.records) {
            for (Record r : m.records) if (id.equals(r.uuid)) return true;
        }
        return false;
    }

    /** Owner uuid and name of a bot, or null when the id is not a bot. */
    public static Map.Entry<UUID, String> ownerOf(UUID id) {
        BotManager m = instance;
        if (m == null || id == null) return null;
        synchronized (m.records) {
            for (Record r : m.records) if (id.equals(r.uuid)) return Map.entry(r.owner, r.ownerName);
        }
        return null;
    }

    static BotManager get() {
        return instance;
    }

    MinecraftServer server() {
        return server;
    }

    SessionManager sessions() {
        return sessions;
    }

    /** The live bot whose fake player has this UUID. */
    Bot byPlayer(UUID id) {
        for (Bot b : bots.values()) if (b.id().equals(id)) return b;
        return null;
    }

    // Persistence

    private void load() {
        if (!Files.exists(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            List<Record> l = GSON.fromJson(r, new TypeToken<List<Record>>() {}.getType());
            if (l != null) {
                for (Record rec : l) if (rec != null && rec.owner != null && rec.uuid != null && rec.name != null) records.add(rec);
            }
        } catch (IOException | RuntimeException e) {
            ClaudeCompanion.LOG.warn("Could not read {}", file, e);
        }
    }

    void save() {
        List<Record> copy;
        synchronized (records) {
            copy = new ArrayList<>(records);
        }
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("bots.json.tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(copy, w);
            }
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            ClaudeCompanion.LOG.warn("Could not save {}", file, e);
        }
    }

    private Record record(UUID owner) {
        synchronized (records) {
            for (Record r : records) if (r.owner.equals(owner)) return r;
        }
        return null;
    }

    // Ticking

    public void tick() {
        ticks++;
        for (Bot b : bots.values()) {
            try {
                b.tick();
            } catch (RuntimeException e) {
                ClaudeCompanion.LOG.warn("Claude Companion bot failed to tick", e);
            }
        }
        try {
            watch.tick(this);
        } catch (RuntimeException e) {
            ClaudeCompanion.LOG.warn("Claude Companion watch camera failed to tick", e);
        }
        if (ticks % 20 == 0) presence();
    }

    /** Spawns bots when their owner is online, removes them when the owner leaves, naps while humans sleep. */
    private void presence() {
        List<Record> copy;
        synchronized (records) {
            copy = new ArrayList<>(records);
        }
        for (Record r : copy) {
            if (!r.active) continue;
            ServerPlayer owner = server.getPlayerList().getPlayer(r.owner);
            ServerPlayer bot = server.getPlayerList().getPlayer(r.uuid);
            ServerLevel napLevel = napping.get(r.owner);
            if (owner == null) {
                napping.remove(r.owner);
                if (bot != null) {
                    Bot b = bots.get(r.owner);
                    if (b != null) b.session.cancel();
                    removePlayer(bot, "owner left");
                }
                continue;
            }
            if (napLevel != null) {
                if (!humansAsleep(napLevel)) {
                    napping.remove(r.owner);
                    placeInWorld(r, owner, false);
                }
                continue;
            }
            if (bot == null) {
                placeInWorld(r, owner, false);
                continue;
            }
            if (!bot.isSleeping() && !bot.isDeadOrDying() && humansAsleep(bot.serverLevel())) {
                Bot b = bots.get(r.owner);
                if (b != null) b.stopCurrent(bot, "napping while everyone sleeps");
                napping.put(r.owner, bot.serverLevel());
                removePlayer(bot, "napping");
            }
        }
    }

    private boolean humansAsleep(ServerLevel lvl) {
        int humans = 0;
        for (ServerPlayer p : lvl.players()) {
            if (isBot(p.getUUID()) || p.isSpectator()) continue;
            humans++;
            if (!p.isSleeping()) return false;
        }
        return humans > 0;
    }

    /** bring: put it next to the owner (on /claude spawn or the first time). Otherwise it comes back where it was. */
    private void placeInWorld(Record r, ServerPlayer owner, boolean bring) {
        if (server.getPlayerList().getPlayer(r.uuid) != null) return;
        try {
            boolean known = Files.exists(server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(r.uuid + ".dat"));
            ServerPlayer p = BotCompat.spawn(server, owner.serverLevel(), Skins.profile(r));
            p.setGameMode(GameType.SURVIVAL);
            ModCompat.joined(p);
            if (bring || !known) Actions.teleportNear(p, owner);
            bots.computeIfAbsent(r.owner, k -> new Bot(server, this, r));
        } catch (Exception e) {
            ClaudeCompanion.LOG.error("Claude Companion could not spawn the bot", e);
            r.active = false;
            save();
            owner.sendSystemMessage(Msg.error("Could not spawn " + r.name + ": " + e + ". Check latest.log."));
        }
    }

    private void removePlayer(ServerPlayer bot, String reason) {
        Bot b = byPlayer(bot.getUUID());
        if (b != null) b.nav.stop(bot);
        try {
            BotCompat.disconnect(bot, reason);
        } catch (RuntimeException e) {
            ClaudeCompanion.LOG.warn("Claude Companion could not remove the bot cleanly", e);
        }
        ServerPlayer still = server.getPlayerList().getPlayer(bot.getUUID());
        if (still != null) {
            ClaudeCompanion.LOG.warn("Claude Companion bot was still listed after disconnecting, removing it directly");
            server.getPlayerList().remove(still);
        }
    }

    public void shutdown() {
        watch.shutdown();
        for (Bot b : bots.values()) {
            b.session.close();
            ServerPlayer p = b.player();
            if (p != null) removePlayer(p, "server stopping");
        }
        bots.clear();
        napping.clear();
        save();
        if (instance == this) instance = null;
    }

    // Chat

    /** A public chat message. Routed to bots that should hear it. Server thread. */
    public void onChat(ServerPlayer sender, String text) {
        if (sender == null || text == null || text.isBlank() || isBot(sender.getUUID())) return;
        int humans = 0;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) if (!isBot(p.getUUID())) humans++;
        String lower = text.toLowerCase(Locale.ROOT);
        for (Bot b : bots.values()) {
            if (b.player() == null) continue;
            boolean owner = sender.getUUID().equals(b.rec.owner);
            if (!owner && !sessions.allowed(sender.createCommandSourceStack(), sender)) continue;
            boolean mention = lower.startsWith("@bot") || mentions(lower, b.name().toLowerCase(Locale.ROOT));
            if (mention || owner && humans == 1) b.session.chat(sender.getGameProfile().getName(), text.trim());
        }
    }

    private static boolean mentions(String text, String name) {
        int i = text.indexOf(name);
        while (i >= 0) {
            boolean startOk = i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1));
            int e = i + name.length();
            boolean endOk = e >= text.length() || !Character.isLetterOrDigit(text.charAt(e));
            if (startOk && endOk) return true;
            i = text.indexOf(name, i + 1);
        }
        return false;
    }

    /** A fake, invisible stand in player for console driven tests (see ClaudeCompanion.handle). */
    public static ServerPlayer testOwner(net.minecraft.server.MinecraftServer server, String name) {
        ServerPlayer p = server.getPlayerList().getPlayerByName(name);
        if (p != null) return p;
        p = BotCompat.spawn(server, server.overworld(), new GameProfile(net.minecraft.core.UUIDUtil.createOfflinePlayerUUID(name), name));
        p.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
        return p;
    }

    // Commands

    public static final List<String> COMMANDS = List.of("spawn", "despawn", "goal", "bot");
    public static final List<String> BOT_SUBS = List.of("help", "status", "stop", "new", "follow", "stay", "guard", "watch", "model", "effort", "skin");

    public static boolean isCommand(String first) {
        return COMMANDS.contains(first);
    }

    /** /claude spawn|despawn|goal|bot ... Server thread. */
    public void command(CommandSourceStack src, ServerPlayer player, String text) {
        String[] parts = text.trim().split("\\s+", 2);
        String cmd = parts[0].toLowerCase(Locale.ROOT);
        String rest = parts.length > 1 ? parts[1].trim() : "";
        if (player == null) {
            src.sendFailure(Msg.error("Only a player can have a companion bot."));
            return;
        }
        Record r = record(player.getUUID());
        Bot b = bots.get(player.getUUID());
        switch (cmd) {
            case "spawn" -> spawn(player, r, rest);
            case "despawn" -> {
                if (r == null || !r.active) {
                    info(player, "You have no companion in the world.");
                    return;
                }
                r.active = false;
                save();
                if (b != null) {
                    b.session.close();
                    bots.remove(player.getUUID());
                }
                napping.remove(player.getUUID());
                watch.botGone(r.uuid, r.name + " left, back to your own view.");
                ServerPlayer p = server.getPlayerList().getPlayer(r.uuid);
                if (p != null) removePlayer(p, "dismissed");
                info(player, r.name + " left. Their items and memory are kept, /claude spawn brings them back.");
            }
            case "goal" -> goal(player, r, b, rest);
            case "bot" -> bot(player, r, b, rest);
            default -> help(player);
        }
    }

    private void spawn(ServerPlayer player, Record r, String nameArg) {
        String name = nameArg.isEmpty() ? (r != null ? r.name : Config.botName) : nameArg;
        if (!name.matches("[A-Za-z0-9_]{3,16}")) {
            info(player, "The name must be 3 to 16 letters, digits or underscores.");
            return;
        }
        if (name.equalsIgnoreCase(player.getGameProfile().getName())) {
            info(player, "Pick a name different from yours.");
            return;
        }
        ServerPlayer clash = server.getPlayerList().getPlayerByName(name);
        if (clash != null && (r == null || !clash.getUUID().equals(r.uuid))) {
            info(player, "A player called " + name + " is already online.");
            return;
        }
        if (r != null && r.active && server.getPlayerList().getPlayer(r.uuid) != null) {
            if (r.name.equalsIgnoreCase(name)) {
                Actions.teleportNear(server.getPlayerList().getPlayer(r.uuid), player);
                info(player, r.name + " is already here, I brought them next to you.");
                return;
            }
            info(player, "You already have " + r.name + ". Use /claude despawn first to swap companions.");
            return;
        }
        if (r != null && !r.name.equalsIgnoreCase(name)) {
            synchronized (records) {
                records.remove(r);
            }
            Bot old = bots.remove(player.getUUID());
            if (old != null) old.session.close();
            r = null;
        }
        boolean created = r == null;
        if (r == null) {
            r = new Record();
            r.owner = player.getUUID();
            r.name = name;
            r.uuid = UUID.nameUUIDFromBytes(("ClaudeCompanionBot:" + player.getUUID() + ":" + name.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
            r.skin = Skins.isPlayerName(Config.botSkin) ? "claude" : Config.botSkin.toLowerCase(Locale.ROOT);
            synchronized (records) {
                records.add(r);
            }
        }
        r.ownerName = player.getGameProfile().getName();
        r.active = true;
        save();
        boolean fresh = created && Skins.isPlayerName(Config.botSkin);
        placeInWorld(r, player, true);
        if (fresh) setSkin(player, r, Config.botSkin);
        Bot b = bots.get(player.getUUID());
        if (b != null) {
            info(player, r.name + " joined, playing in survival with model " + show(Config.botModel) + " and effort " + show(Config.botEffort) + ".");
            info(player, "Talk in normal chat" + " (when others are online, say their name). /claude goal <text> gives a goal, /claude bot help lists the rest.");
            b.session.urgent(r.ownerName + " just called you into the world. Say hi briefly in chat"
                    + (r.goalActive && !r.goal.isBlank() ? " and keep going with your goal." : " and follow them."));
        }
    }

    private void goal(ServerPlayer player, Record r, Bot b, String text) {
        if (r == null || !r.active || b == null) {
            info(player, "Spawn a companion first with /claude spawn.");
            return;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            info(player, r.goal.isBlank() ? "No goal set. Use /claude goal <what to do>." : "Goal" + (r.goalActive ? "" : " (paused)") + ": " + r.goal);
            return;
        }
        if (lower.equals("clear") || lower.equals("none")) {
            r.goal = "";
            r.goalActive = false;
            save();
            b.session.event(r.ownerName + " cleared your goal. Go back to following them and helping when asked.", false);
            info(player, "Goal cleared.");
            return;
        }
        if (lower.equals("resume") || lower.equals("continue")) {
            if (r.goal.isBlank()) {
                info(player, "There is no goal to resume.");
                return;
            }
            r.goalActive = true;
            save();
            b.session.urgent("Goal resumed by " + r.ownerName + ".");
            info(player, "Goal resumed: " + r.goal);
            return;
        }
        if (lower.equals("pause")) {
            r.goalActive = false;
            save();
            b.session.event("Goal paused by " + r.ownerName + ". Stop working on it until told otherwise.", false);
            info(player, "Goal paused.");
            return;
        }
        r.goal = text;
        r.goalActive = true;
        save();
        b.session.urgent("New goal from " + r.ownerName + ": " + text);
        info(player, "Goal set: " + text);
    }

    private void bot(ServerPlayer player, Record r, Bot b, String text) {
        String[] raw = text.trim().split("\\s+");
        String[] parts = text.toLowerCase(Locale.ROOT).split("\\s+");
        String sub = parts[0];
        String arg = parts.length > 1 ? parts[1] : null;
        switch (sub) {
            case "model" -> {
                if (arg == null) {
                    info(player, "Bot model " + show(Config.botModel) + ". Use /claude bot model <" + String.join("|", SessionManager.MODELS) + ">.");
                    return;
                }
                String v = arg.equals("default") ? "" : arg;
                if (!v.isEmpty() && !v.matches("[a-z0-9.\\[\\]_-]+")) {
                    info(player, "Invalid model name.");
                    return;
                }
                Config.botModel = v;
                Config.save();
                info(player, "Bot model set to " + show(v) + ", used from its next turn.");
                return;
            }
            case "effort", "reasoning" -> {
                if (arg == null) {
                    info(player, "Bot effort " + show(Config.botEffort) + ". Use /claude bot effort <" + String.join("|", SessionManager.EFFORTS) + ">.");
                    return;
                }
                if (!SessionManager.EFFORTS.contains(arg)) {
                    info(player, "Effort options are " + String.join(", ", SessionManager.EFFORTS) + ".");
                    return;
                }
                Config.botEffort = arg.equals("default") ? "" : arg;
                Config.save();
                info(player, "Bot effort set to " + show(Config.botEffort) + ", used from its next turn.");
                return;
            }
            case "", "help" -> {
                help(player);
                return;
            }
            case "watch", "pov", "view", "spectate" -> {
                watch(player, r, raw.length > 1 ? raw[1] : null);
                return;
            }
            case "skin" -> {
                if (r == null) {
                    info(player, "Spawn a companion first with /claude spawn.");
                    return;
                }
                if (arg == null) {
                    info(player, r.name + " uses the " + (r.skin.equals("claude") || r.skin.equals("none") ? r.skin : r.skin + " player") + " skin. Use /claude bot skin <claude|none|player name>.");
                    return;
                }
                String v = raw.length > 1 ? raw[1] : arg;
                if (!v.equalsIgnoreCase("claude") && !v.equalsIgnoreCase("none") && !Skins.isPlayerName(v)) {
                    info(player, "Use claude, none, or a Minecraft player name (3 to 16 letters, digits or underscores).");
                    return;
                }
                setSkin(player, r, v);
                return;
            }
            default -> { }
        }
        if (r == null || !r.active || b == null) {
            info(player, "Spawn a companion first with /claude spawn.");
            return;
        }
        ServerPlayer p = b.player();
        switch (sub) {
            case "status" -> {
                info(player, b.statusLine().replaceAll("^\\[|\\]$", ""));
                info(player, "Goal: " + (r.goal.isBlank() ? "none" : r.goal + (r.goalActive ? "" : " (paused)")) + ". Brain: " + b.session.state()
                        + ", model " + show(Config.botModel) + ", effort " + show(Config.botEffort) + ".");
            }
            case "stop" -> {
                b.stopCurrent(p, "stopped by " + r.ownerName);
                b.session.cancel();
                r.goalActive = false;
                save();
                info(player, r.name + " stopped. The goal is paused, /claude goal resume continues it.");
            }
            case "new", "reset" -> {
                b.session.cancel();
                sessions.saveSessionId(r.uuid, null);
                info(player, r.name + " starts a fresh conversation. Notes and memory files are kept.");
            }
            case "follow" -> {
                b.setFollow(true);
                b.start(new Actions.Follow(r.owner, Config.botFollowDistance));
                b.session.event(r.ownerName + " told you to follow them. You are walking behind them now.", false);
                info(player, r.name + " follows you, walking.");
            }
            case "guard" -> {
                boolean on = arg == null || !java.util.Set.of("off", "stop", "no", "false").contains(arg);
                b.setGuard(on);
                if (on) {
                    b.start(new Actions.Follow(r.owner, Config.botFollowDistance));
                    b.session.event(r.ownerName + " made you their bodyguard. Stay close to them and you fight any monster that comes near them by yourself.", false);
                    info(player, r.name + " guards you now. /claude bot guard off to stop.");
                } else {
                    b.session.event(r.ownerName + " ended bodyguard mode.", false);
                    info(player, r.name + " stops guarding.");
                }
            }
            case "stay" -> {
                b.stopCurrent(p, "told to stay");
                b.setGuard(false);
                b.setFollow(false);
                b.session.event(r.ownerName + " told you to stay where you are.", false);
                info(player, r.name + " stays here.");
            }
            default -> help(player);
        }
    }

    /**
     * /claude bot watch [name|off]: the player sees through a companion's eyes in spectator mode. Without a name it is
     * their own companion; any allowed player may name another one.
     */
    private void watch(ServerPlayer player, Record own, String arg) {
        Watch.Saved now = watch.of(player.getUUID());
        if (arg != null && java.util.Set.of("off", "stop", "no", "false", "back").contains(arg.toLowerCase(Locale.ROOT))) {
            if (now == null) info(player, "You are not watching anyone.");
            else watch.stop(player, "Back to your own view.");
            return;
        }
        Record r = own;
        if (arg != null) {
            r = null;
            synchronized (records) {
                for (Record x : records) if (x.active && x.name.equalsIgnoreCase(arg)) r = x;
            }
            if (r == null) {
                info(player, "No companion called " + arg + " is in this world.");
                return;
            }
        }
        if (r == null || !r.active) {
            info(player, "Spawn a companion first with /claude spawn.");
            return;
        }
        if (now != null && now.bot.equals(r.uuid)) {
            watch.stop(player, "Back to your own view.");
            return;
        }
        ServerPlayer p = server.getPlayerList().getPlayer(r.uuid);
        if (p == null || !p.isAlive()) {
            info(player, r.name + " is not in the world right now, try again in a moment.");
            return;
        }
        if (player.isSleeping()) {
            info(player, "Wake up first.");
            return;
        }
        watch.start(player, p);
        info(player, "Watching through " + r.name + "'s eyes. Sneak or /claude bot watch off to come back where you were.");
        Bot b = byPlayer(r.uuid);
        if (b != null) b.session.event(player.getGameProfile().getName() + " is now watching you play through your eyes (spectator camera, they see what you see). "
                + "Keep doing what you were doing.", false);
    }

    /** Changes the companion's skin and brings it back in so every client sees it. Player names are looked up at Mojang first. */
    private void setSkin(ServerPlayer player, Record r, String skin) {
        if (!Skins.isPlayerName(skin)) {
            r.skin = skin.toLowerCase(Locale.ROOT);
            r.skinValue = "";
            r.skinSignature = "";
            save();
            reloadSkin(r);
            info(player, r.name + " now uses the " + (r.skin.equals("none") ? "default" : "Claude") + " skin.");
            return;
        }
        info(player, "Looking up " + skin + "'s skin at Mojang...");
        UUID owner = player.getUUID();
        Thread t = new Thread(() -> {
            String[] got;
            String err;
            try {
                got = Skins.fetch(skin);
                err = null;
            } catch (Exception e) {
                got = null;
                err = e.getMessage();
            }
            String[] res = got;
            String why = err;
            server.execute(() -> {
                ServerPlayer o = server.getPlayerList().getPlayer(owner);
                if (res == null) {
                    if (o != null) o.sendSystemMessage(Msg.error("Could not get the skin of " + skin + ": " + why));
                    return;
                }
                r.skin = res[0];
                r.skinValue = res[1];
                r.skinSignature = res[2];
                save();
                reloadSkin(r);
                if (o != null) info(o, r.name + " now wears " + res[0] + "'s skin.");
            });
        }, "claudecompanion-skin");
        t.setDaemon(true);
        t.start();
    }

    /** Clients keep the skin from when the player joined, so the bot leaves and comes back in at the same spot. */
    private void reloadSkin(Record r) {
        ServerPlayer p = server.getPlayerList().getPlayer(r.uuid);
        ServerPlayer owner = server.getPlayerList().getPlayer(r.owner);
        if (p == null || owner == null || !r.active || p.isDeadOrDying()) return;
        Bot b = bots.get(r.owner);
        if (b != null) b.stopCurrent(p, "changing skin");
        removePlayer(p, "changing skin");
        placeInWorld(r, owner, false);
    }

    private void help(ServerPlayer player) {
        info(player, "/claude spawn [name] calls your companion, /claude despawn sends them away.");
        info(player, "Chat normally to talk to them. With other people online, start with their name or @bot.");
        info(player, "/claude goal <text> gives a goal (for example get every advancement), /claude goal pause|resume|clear.");
        info(player, "/claude bot model <sonnet|haiku|...> and /claude bot effort <low|medium|...> pick their brain.");
        info(player, "/claude bot skin <claude|none|player name> changes their skin.");
        info(player, "/claude bot status|stop|follow|stay|new, and /claude bot guard [off] to make them your bodyguard.");
        info(player, "/claude bot watch shows the game through their eyes, sneak or /claude bot watch off to come back.");
    }

    private static void info(ServerPlayer p, String text) {
        p.sendSystemMessage(Msg.info(text));
    }

    static String show(String v) {
        return v == null || v.isBlank() ? "default" : v;
    }
}
