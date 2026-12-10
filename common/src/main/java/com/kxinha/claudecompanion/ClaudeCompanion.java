package com.kxinha.claudecompanion;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.logging.LogUtils;

import com.kxinha.claudecompanion.bot.BotManager;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

/** Loader independent entry point. Each loader module forwards its events here. */
public final class ClaudeCompanion {
    public static final String MOD_ID = "claudecompanion";
    public static final Logger LOG = LogUtils.getLogger();

    private static Platform platform;
    private static McpBridge bridge;
    private static SessionManager sessions;
    private static BotManager bots;

    private ClaudeCompanion() {}

    public static void init(Platform p) {
        platform = p;
        Config.init(p.configDir());
        Updater.init();
        LOG.info("Claude Companion {} on {}", p.modVersion(), p.loaderName());
    }

    public static Platform platform() {
        return platform;
    }

    public static void serverStarted(MinecraftServer server) {
        try {
            bridge = new McpBridge(server);
            bridge.start();
            sessions = new SessionManager(server, bridge);
            bots = new BotManager(server, sessions);
            sessions.setBots(bots);
            Updater.dailyCheck();
            LOG.info("Claude Companion bridge listening on 127.0.0.1:{}", bridge.port());
        } catch (Exception e) {
            LOG.error("Claude Companion could not start its MCP bridge", e);
            bridge = null;
            sessions = null;
            bots = null;
        }
    }

    /** Called by every loader at the end of each server tick. */
    public static void serverTick(MinecraftServer server) {
        BotManager b = bots;
        if (b == null) return;
        Updater.tick(server, sessions);
        try {
            b.tick();
        } catch (RuntimeException e) {
            LOG.warn("Claude Companion bot tick failed", e);
        }
    }

    public static void serverStopping() {
        if (bots != null) {
            bots.shutdown();
            bots = null;
        }
        if (sessions != null) {
            sessions.shutdown();
            sessions = null;
        }
        if (bridge != null) {
            bridge.stop();
            bridge = null;
        }
    }

    /** @return true when the message was meant for Claude and must not reach the public chat. */
    public static boolean onChat(ServerPlayer player, String raw) {
        if (raw == null || player == null) return false;
        Config.reloadIfChanged();
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String prefix : Config.chatPrefixes) {
            String p = prefix.toLowerCase(Locale.ROOT);
            if (lower.equals(p) || lower.startsWith(p + " ") || lower.startsWith(p + ",") || lower.startsWith(p + ":")) {
                String text = trimmed.substring(p.length()).replaceFirst("^[\\s,:]+", "");
                MinecraftServer server = player.getServer();
                if (server != null) server.execute(() -> handle(player.createCommandSourceStack(), player, text));
                return true;
            }
        }
        BotManager b = bots;
        if (b != null && !BotManager.isBot(player.getUUID())) {
            MinecraftServer server = player.getServer();
            if (server != null) server.execute(() -> b.onChat(player, trimmed));
        }
        return false;
    }

    public static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("claude")
                .executes(ctx -> run(ctx, ""))
                .then(Commands.argument("message", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
                            List<String> opts = new ArrayList<>(List.of("help", "new", "stop", "status", "update", "model", "effort",
                                    "spawn", "despawn", "goal", "bot"));
                            for (String m : SessionManager.MODELS) opts.add("model " + m);
                            for (String e : SessionManager.EFFORTS) opts.add("effort " + e);
                            for (String g : List.of("pause", "resume", "clear", "get every advancement")) opts.add("goal " + g);
                            for (String s : BotManager.BOT_SUBS) opts.add("bot " + s);
                            for (String m : SessionManager.MODELS) opts.add("bot model " + m);
                            for (String e : SessionManager.EFFORTS) opts.add("bot effort " + e);
                            for (String k : List.of("claude", "none")) opts.add("bot skin " + k);
                            for (String s : opts) {
                                int rs = spaces(rem);
                                if (s.startsWith(rem) && (spaces(s) == rs || s.startsWith("goal ") && rs >= 1)) builder.suggest(s);
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> run(ctx, StringArgumentType.getString(ctx, "message")))));
    }

    private static int spaces(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == ' ') n++;
        return n;
    }

    private static int run(CommandContext<CommandSourceStack> ctx, String text) {
        CommandSourceStack src = ctx.getSource();
        handle(src, src.getPlayer(), text);
        return 1;
    }

    private static void handle(CommandSourceStack src, ServerPlayer player, String text) {
        Config.reloadIfChanged();
        if (sessions == null) {
            src.sendFailure(Msg.error("Claude Companion failed to start. Check latest.log."));
            return;
        }
        if (player == null) {
            // Headless tests: -Dclaudecompanion.testOwner=Name lets the server console act as a stand in player.
            String t = System.getProperty("claudecompanion.testOwner");
            if (t != null && !t.isBlank()) player = BotManager.testOwner(src.getServer(), t.trim());
        }
        sessions.handle(src, player, text.trim());
    }
}
