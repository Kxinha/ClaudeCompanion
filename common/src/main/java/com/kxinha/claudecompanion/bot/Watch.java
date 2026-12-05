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
import com.kxinha.claudecompanion.Msg;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/**
 * Lets a player see through a companion's eyes with the vanilla spectator camera. The player's game mode and spot are
 * saved to world/claudecompanion/watch.json first, so they get them back when they stop, after a relog or a crash.
 * Sneaking leaves, like spectating any entity.
 */
final class Watch {
    /** One player watching a bot. Saved so the player gets their mode and spot back even after a crash. */
    static final class Saved {
        UUID viewer;
        UUID bot;
        String mode = "survival";
        String dim = "minecraft:overworld";
        double x, y, z;
        float yRot, xRot;
        transient ServerPlayer attachedTo;
        transient int lostTicks;
        transient Vec3 pin;
    }

    /** How long a player waits in place for a dead, napping or missing bot before getting their own view back. */
    private static final int LOST_LIMIT = 20 * 30;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final MinecraftServer server;
    private final Path file;
    private final Map<UUID, Saved> map = new ConcurrentHashMap<>();
    private int ticks;

    Watch(MinecraftServer server) {
        this.server = server;
        this.file = server.getWorldPath(LevelResource.ROOT).resolve("claudecompanion").resolve("watch.json");
        load();
    }

    Saved of(UUID viewer) {
        return viewer == null ? null : map.get(viewer);
    }

    /** Players watching this bot right now. */
    List<ServerPlayer> viewers(UUID bot) {
        List<ServerPlayer> out = new ArrayList<>();
        for (Saved s : map.values()) {
            if (!s.bot.equals(bot)) continue;
            ServerPlayer v = server.getPlayerList().getPlayer(s.viewer);
            if (v != null) out.add(v);
        }
        return out;
    }

    void start(ServerPlayer viewer, ServerPlayer bot) {
        Saved s = map.get(viewer.getUUID());
        if (s == null) {
            s = new Saved();
            s.viewer = viewer.getUUID();
            s.mode = viewer.gameMode.getGameModeForPlayer().getName();
            s.dim = viewer.serverLevel().dimension().location().toString();
            s.x = viewer.getX();
            s.y = viewer.getY();
            s.z = viewer.getZ();
            s.yRot = viewer.getYRot();
            s.xRot = viewer.getXRot();
        }
        s.bot = bot.getUUID();
        s.attachedTo = null;
        s.lostTicks = 0;
        s.pin = null;
        map.put(s.viewer, s);
        save();
        viewer.setGameMode(GameType.SPECTATOR);
        attach(viewer, bot, s);
    }

    private void attach(ServerPlayer viewer, ServerPlayer bot, Saved s) {
        if (viewer.level() != bot.level()) viewer.teleportTo(bot.serverLevel(), bot.getX(), bot.getY(), bot.getZ(), bot.getYRot(), bot.getXRot());
        viewer.setCamera(bot);
        s.attachedTo = bot;
        s.lostTicks = 0;
        s.pin = null;
    }

    /** Gives the player back their own view, game mode and spot. */
    void stop(ServerPlayer viewer, String why) {
        Saved s = map.remove(viewer.getUUID());
        if (s == null) return;
        save();
        restore(viewer, s);
        if (why != null) viewer.sendSystemMessage(Msg.info(why));
    }

    private void restore(ServerPlayer viewer, Saved s) {
        viewer.setCamera(viewer);
        ResourceLocation rl = ResourceLocation.tryParse(s.dim);
        ServerLevel lvl = rl == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, rl));
        if (lvl == null) lvl = server.overworld();
        // Back to the saved spot first, so the old game mode never starts out inside a wall where the bot was.
        viewer.teleportTo(lvl, s.x, s.y, s.z, s.yRot, s.xRot);
        viewer.setGameMode(GameType.byName(s.mode, GameType.SURVIVAL));
        viewer.fallDistance = 0;
    }

    /** Everyone watching this bot gets their view back, for example when it is sent away. */
    void botGone(UUID bot, String why) {
        for (ServerPlayer v : viewers(bot)) stop(v, why);
    }

    void tick(BotManager bots) {
        if (map.isEmpty()) return;
        ticks++;
        for (Saved s : new ArrayList<>(map.values())) {
            ServerPlayer v = server.getPlayerList().getPlayer(s.viewer);
            if (v == null) {
                // Offline: they come back in spectator where the camera was and are attached again or restored.
                s.attachedTo = null;
                continue;
            }
            Bot brain = bots.byPlayer(s.bot);
            String name = brain != null ? brain.name() : "the companion";
            if (!v.isSpectator()) {
                // Someone changed their game mode by hand, so they are no longer watching. Keep that mode.
                map.remove(s.viewer);
                save();
                v.setCamera(v);
                continue;
            }
            ServerPlayer b = server.getPlayerList().getPlayer(s.bot);
            if (b == null || !b.isAlive()) {
                if (s.pin == null) s.pin = v.position();
                else if (v.position().distanceToSqr(s.pin) > 1) v.teleportTo(v.serverLevel(), s.pin.x, s.pin.y, s.pin.z, v.getYRot(), v.getXRot());
                if (v.isShiftKeyDown()) {
                    stop(v, "Back to your own view.");
                    continue;
                }
                if (++s.lostTicks > LOST_LIMIT) {
                    stop(v, "Stopped watching, " + name + " did not come back in time.");
                    continue;
                }
                if (s.lostTicks % 20 == 1) {
                    String why = b == null ? "is not in the world right now" : "died, waiting for the respawn";
                    v.displayClientMessage(Msg.actionbar(cap(name) + " " + why + ". Sneak to leave."), true);
                }
                continue;
            }
            if (s.attachedTo != b || v.level() != b.level()) {
                // First tick, back from a relog, or the bot respawned or changed dimension: that resets the camera.
                attach(v, b, s);
                continue;
            }
            if (v.getCamera() != b) {
                // Vanilla drops the camera when the spectator sneaks.
                stop(v, "Back to your own view.");
                continue;
            }
            if (ticks % 20 == 0) v.displayClientMessage(Msg.actionbar(bar(name, b, brain)), true);
        }
    }

    private static String bar(String name, ServerPlayer b, Bot brain) {
        String doing = brain == null ? "" : brain.doing();
        return String.format(Locale.ROOT, "%s, health %.0f, food %d%s. Sneak to leave.", cap(name), b.getHealth(), b.getFoodData().getFoodLevel(),
                doing.isEmpty() ? "" : ", " + (doing.length() > 60 ? doing.substring(0, 60) + "…" : doing));
    }

    private static String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** At server stop the players still online get their own view back before they are saved. */
    void shutdown() {
        for (Saved s : new ArrayList<>(map.values())) {
            ServerPlayer v = server.getPlayerList().getPlayer(s.viewer);
            if (v == null) continue;
            try {
                restore(v, s);
                map.remove(s.viewer);
            } catch (RuntimeException e) {
                ClaudeCompanion.LOG.warn("Claude Companion could not give {} their view back", v.getGameProfile().getName(), e);
            }
        }
        save();
    }

    private void load() {
        if (!Files.exists(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            List<Saved> l = GSON.fromJson(r, new TypeToken<List<Saved>>() {}.getType());
            if (l != null) for (Saved s : l) if (s != null && s.viewer != null && s.bot != null) map.put(s.viewer, s);
        } catch (IOException | RuntimeException e) {
            ClaudeCompanion.LOG.warn("Could not read {}", file, e);
        }
    }

    private void save() {
        try {
            if (map.isEmpty()) {
                Files.deleteIfExists(file);
                return;
            }
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("watch.json.tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(new ArrayList<>(map.values()), w);
            }
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            ClaudeCompanion.LOG.warn("Could not save {}", file, e);
        }
    }
}
