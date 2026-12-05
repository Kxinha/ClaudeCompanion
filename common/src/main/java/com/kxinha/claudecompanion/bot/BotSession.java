package com.kxinha.claudecompanion.bot;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kxinha.claudecompanion.ClaudeCompanion;
import com.kxinha.claudecompanion.ClaudeSession;
import com.kxinha.claudecompanion.Config;
import com.kxinha.claudecompanion.McpBridge;
import com.kxinha.claudecompanion.Msg;

import net.minecraft.server.level.ServerPlayer;

/**
 * The bot's own claude -p conversation. A turn starts when a player talks to the bot (chat turn) or,
 * while a goal is active, when the bot has nothing running or something important happened (auto turn).
 * There is no turn limit: the loop only rests while an action runs, while waiting for news, or after errors.
 */
final class BotSession {
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "claudecompanion-bot-timer");
        t.setDaemon(true);
        return t;
    });
    /** Tool names that make the bot do something in the world. An auto turn without any of them waits for news. */
    static final java.util.Set<String> ACTIONS = java.util.Set.of("go_to", "follow", "mine", "collect_items", "craft", "smelt",
            "place_block", "break_block", "attack", "eat", "equip", "give", "use_item", "use_block", "use_entity", "container", "wait",
            "set_goal", "finish_goal");
    private static final long HEARTBEAT_MS = 10 * 60_000;

    private final Bot bot;
    private final Object lock = new Object();
    private final List<String> inbox = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private boolean importantPending;
    private boolean urgentPending;
    private boolean needNews;
    private long lastTurnEnd;
    private long backoffUntil;
    private int fastFails;
    private final Thread worker;

    private volatile Process process;
    private volatile boolean closed;
    private volatile boolean cancelled;
    private volatile long turnStart;
    private volatile boolean inTurn;
    /** A player message reached the model during this turn. */
    private volatile boolean heardChat;
    /** The model used the chat tool during this turn. */
    volatile boolean spoke;

    BotSession(Bot bot) {
        this.bot = bot;
        worker = new Thread(this::loop, "claudecompanion-bot");
        worker.setDaemon(true);
        worker.start();
    }

    // Input

    void chat(String from, String text) {
        synchronized (lock) {
            inbox.add("<" + from + "> " + text);
            needNews = false;
            lock.notifyAll();
        }
    }

    /** Something that happened. Important events wake the bot while it has an active goal. */
    void event(String text, boolean important) {
        synchronized (lock) {
            events.add(text);
            if (events.size() > 40) events.remove(0);
            if (important) {
                importantPending = true;
                needNews = false;
            }
            lock.notifyAll();
        }
    }

    /** Always wakes the bot, goal or not. */
    void urgent(String text) {
        synchronized (lock) {
            events.add(text);
            urgentPending = true;
            needNews = false;
            lock.notifyAll();
        }
    }

    boolean hasChat() {
        synchronized (lock) {
            return !inbox.isEmpty();
        }
    }

    boolean hasUrgent() {
        synchronized (lock) {
            return !inbox.isEmpty() || urgentPending;
        }
    }

    /** New messages and events for a tool result in the middle of a turn. Empty when there is nothing new. */
    String drainNews() {
        if (!inTurn) return "";
        synchronized (lock) {
            if (inbox.isEmpty() && events.isEmpty()) return "";
            StringBuilder b = new StringBuilder();
            if (!inbox.isEmpty()) {
                heardChat = true;
                b.append("\n\nNew chat messages (answer them with the chat tool):");
                for (String m : inbox) b.append("\n").append(m);
            }
            if (!events.isEmpty()) {
                b.append("\n\nNew events:");
                for (String e : events) b.append("\n").append(e);
            }
            inbox.clear();
            events.clear();
            importantPending = false;
            urgentPending = false;
            return b.toString();
        }
    }

    void cancel() {
        synchronized (lock) {
            inbox.clear();
            events.clear();
            importantPending = false;
            urgentPending = false;
        }
        Process p = process;
        if (p != null) {
            cancelled = true;
            ClaudeSession.kill(p);
        }
    }

    void close() {
        closed = true;
        cancel();
        worker.interrupt();
    }

    /** Start time of the running turn, or 0 when no turn runs. */
    long turnStartedAt() {
        return inTurn ? turnStart : 0;
    }

    String state() {
        if (inTurn) return "thinking for " + (System.currentTimeMillis() - turnStart) / 1000 + "s";
        long now = System.currentTimeMillis();
        if (backoffUntil > now) return "resting " + (backoffUntil - now) / 1000 + "s after errors";
        if (!bot.idle()) return "waiting for its action to finish";
        return "idle";
    }

    // Loop

    private boolean ready() {
        if (!bot.online) return false;
        long now = System.currentTimeMillis();
        if (now < backoffUntil) return false;
        if (!inbox.isEmpty() || urgentPending) return true;
        BotManager.Record r = bot.rec;
        if (!r.goalActive || r.goal.isBlank()) return false;
        if (importantPending) return true;
        if (!bot.idle()) return false;
        if (needNews) return now - lastTurnEnd > HEARTBEAT_MS;
        return true;
    }

    private void loop() {
        while (!closed) {
            synchronized (lock) {
                try {
                    while (!closed && !ready()) lock.wait(1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
            if (closed) return;
            try {
                turn(true);
            } catch (Exception e) {
                if (cancelled || closed) {
                    ClaudeCompanion.LOG.debug("Bot turn cancelled", e);
                } else {
                    ClaudeCompanion.LOG.error("Claude Companion bot turn failed", e);
                    failed("Failed: " + e.getMessage(), false);
                }
            } finally {
                process = null;
                inTurn = false;
                lastTurnEnd = System.currentTimeMillis();
            }
        }
    }

    private void turn(boolean allowRetry) throws Exception {
        String claude = ClaudeSession.findClaude();
        if (claude == null) {
            failed("Could not find the claude executable. Set claudeCommand in config/claudecompanion.properties.", true);
            return;
        }
        boolean chatTurn;
        String messages;
        String news;
        synchronized (lock) {
            chatTurn = !inbox.isEmpty();
            messages = String.join("\n", inbox);
            news = String.join("\n", events);
            inbox.clear();
            events.clear();
            importantPending = false;
            urgentPending = false;
        }
        heardChat = chatTurn;
        spoke = false;
        cancelled = false;
        inTurn = true;
        turnStart = System.currentTimeMillis();

        Path workDir = workingDir();
        String sid = bot.manager.sessions().sessionId(bot.id());
        boolean resume = sid != null;
        if (!resume) sid = UUID.randomUUID().toString();

        McpBridge bridge = bot.manager.sessions().bridge();
        String key = UUID.randomUUID().toString().replace("-", "");
        bridge.bindBot(key, bot.id());

        String mem = "//" + ClaudeSession.memoryDir(workDir).toString().replaceFirst("^/+", "") + "/**";
        List<String> tools = new ArrayList<>(List.of("Read", "Edit", "Write"));
        List<String> allow = new ArrayList<>(List.of("mcp__minecraft", "Read(" + mem + ")", "Edit(" + mem + ")", "Write(" + mem + ")"));
        if (Config.botAllowWeb) {
            tools.add("WebSearch");
            tools.add("WebFetch");
            allow.add("WebSearch");
            allow.add("WebFetch");
        }
        List<String> args = new ArrayList<>(List.of(claude, "-p", "--output-format", "stream-json", "--verbose",
                resume ? "--resume" : "--session-id", sid,
                "--mcp-config", bridge.mcpConfig(key), "--strict-mcp-config",
                "--permission-prompts", "none", "--permission-mode", "dontAsk",
                "--tools", String.join(",", tools), "--allowedTools", String.join(",", allow)));
        if (!Config.botModel.isBlank()) {
            args.add("--model");
            args.add(Config.botModel.trim());
        }
        if (!Config.botEffort.isBlank()) {
            args.add("--effort");
            args.add(Config.botEffort.trim());
        }
        args.add("--append-system-prompt");
        args.add(BotPrompt.system(bot));

        String prompt = prompt(chatTurn, messages, news);
        ProcessBuilder pb = new ProcessBuilder(args).directory(workDir.toFile());
        Map<String, String> env = pb.environment();
        env.remove("LD_PRELOAD");
        env.remove("LD_LIBRARY_PATH");
        env.remove("CLAUDECODE");
        env.put("CLAUDE_COMPANION", "bot");

        Process p = pb.start();
        process = p;
        if (cancelled) ClaudeSession.kill(p);
        StringBuilder stderr = new StringBuilder();
        Thread errReader = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) {
                    synchronized (stderr) {
                        stderr.append(l).append('\n');
                        if (stderr.length() > 4000) stderr.delete(0, stderr.length() - 4000);
                    }
                }
            } catch (IOException ignored) {
            }
        }, "claudecompanion-bot-stderr");
        errReader.setDaemon(true);
        errReader.start();
        try (OutputStream os = p.getOutputStream()) {
            os.write(prompt.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }

        int timeout = Config.botTurnTimeoutSeconds;
        AtomicBoolean timedOut = new AtomicBoolean(false);
        ScheduledFuture<?> watchdog = TIMER.schedule(() -> {
            timedOut.set(true);
            ClaudeSession.kill(p);
        }, timeout, TimeUnit.SECONDS);

        boolean gotResult = false;
        String pendingError = null;
        String finalText = "";
        int actionTools = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                JsonObject ev;
                try {
                    JsonElement el = JsonParser.parseString(line);
                    if (!el.isJsonObject()) continue;
                    ev = el.getAsJsonObject();
                } catch (RuntimeException e) {
                    continue;
                }
                String type = s(ev, "type");
                if ("assistant".equals(type) && ev.has("message")) {
                    if (ev.has("parent_tool_use_id") && !ev.get("parent_tool_use_id").isJsonNull()) continue;
                    JsonObject msg = ev.getAsJsonObject("message");
                    if (!msg.has("content") || !msg.get("content").isJsonArray()) continue;
                    for (JsonElement c : msg.getAsJsonArray("content")) {
                        if (!c.isJsonObject()) continue;
                        JsonObject co = c.getAsJsonObject();
                        if ("tool_use".equals(s(co, "type"))) {
                            String name = s(co, "name").replaceFirst("^mcp__minecraft__", "");
                            if (ACTIONS.contains(name)) actionTools++;
                            ClaudeCompanion.LOG.debug("[{}] tool {} {}", bot.name(), name, co.get("input"));
                        }
                    }
                } else if ("result".equals(type)) {
                    gotResult = true;
                    boolean isError = ev.has("is_error") && ev.get("is_error").getAsBoolean();
                    if (!isError) {
                        String newSid = s(ev, "session_id");
                        bot.manager.sessions().saveSessionId(bot.id(), newSid.isEmpty() ? sid : newSid);
                        finalText = s(ev, "result");
                    } else {
                        String res = s(ev, "result");
                        pendingError = res.isEmpty() ? s(ev, "subtype") : res;
                    }
                }
            }
        } finally {
            watchdog.cancel(false);
            p.waitFor(5, TimeUnit.SECONDS);
            errReader.join(2000);
            bridge.unbind(key);
        }

        String err;
        synchronized (stderr) {
            err = stderr.toString();
        }
        long took = System.currentTimeMillis() - turnStart;
        if (resume && allowRetry && err.contains("No conversation found")) {
            bot.manager.sessions().saveSessionId(bot.id(), null);
            synchronized (lock) {
                if (!messages.isEmpty()) inbox.add(0, messages);
                if (!news.isEmpty()) events.add(0, news);
            }
            turn(false);
            return;
        }
        if (cancelled) return;
        if (timedOut.get()) {
            failed("My turn took longer than " + timeout + "s and was cancelled.", false);
            return;
        }
        if (pendingError != null || !gotResult) {
            String why = pendingError != null ? pendingError : err.isBlank() ? "exit code " + p.exitValue() : lastLine(err);
            if (took < 30_000) {
                fastFails++;
                backoffUntil = System.currentTimeMillis() + Math.min(300_000L, 5_000L << Math.min(fastFails, 6));
            }
            failed("Claude error: " + why, chatTurn || heardChat || fastFails == 1 || fastFails % 5 == 0);
            return;
        }
        fastFails = 0;
        if ((chatTurn || heardChat) && !spoke && !finalText.isBlank()) bot.say(finalText);
        if (!chatTurn && !heardChat && actionTools == 0) {
            synchronized (lock) {
                if (inbox.isEmpty() && !importantPending && !urgentPending) needNews = true;
            }
        }
        ClaudeCompanion.LOG.debug("[{}] turn done in {}s, {} action tools", bot.name(), took / 1000, actionTools);
    }

    private String prompt(boolean chatTurn, String messages, String news) {
        String status;
        try {
            status = bot.server.submit(() -> bot.statusLine() + bot.inventoryLine()).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            status = "[status unavailable]";
        }
        BotManager.Record r = bot.rec;
        StringBuilder b = new StringBuilder(status);
        if (!r.goal.isBlank()) b.append("\n[Goal").append(r.goalActive ? "" : ", paused").append(": ").append(r.goal).append(']');
        else b.append("\n[No goal right now. Stay with ").append(r.ownerName).append(", chat, and help when asked.]");
        if (!r.notes.isBlank()) b.append("\n[Your notes: ").append(r.notes).append(']');
        List<String> deaths;
        synchronized (r) {
            deaths = r.deaths == null || Config.botDeathMemory <= 0 ? List.of()
                    : new ArrayList<>(r.deaths.subList(Math.max(0, r.deaths.size() - Config.botDeathMemory), r.deaths.size()));
        }
        if (!deaths.isEmpty()) {
            b.append("\n[Your recent deaths, oldest first. Learn from them and do not repeat the mistake: ");
            for (int i = 0; i < deaths.size(); i++) b.append(i == 0 ? "" : "; ").append(i + 1).append(") ").append(deaths.get(i));
            b.append(']');
        }
        if (!messages.isEmpty()) b.append("\n\nChat messages:\n").append(messages);
        if (!news.isEmpty()) b.append("\n\nEvents:\n").append(news);
        b.append("\n\n");
        if (chatTurn) {
            b.append("Answer the chat. Do what you are asked if it makes sense. Your final text is said in public chat unless you used the chat tool.");
        } else if (r.goalActive && !r.goal.isBlank()) {
            b.append("Keep working toward your goal. Your status and inventory are above, so pick the next concrete step and do it right away. "
                    + "Update your notes when you finish a milestone. Your final text here is private, use the chat tool to talk.");
        } else {
            b.append("React to the events if needed. Your final text here is private, use the chat tool to talk.");
        }
        return b.toString();
    }

    private void failed(String text, boolean tellOwner) {
        ClaudeCompanion.LOG.warn("[{}] {}", bot.name(), text);
        if (!tellOwner) return;
        bot.server.execute(() -> {
            ServerPlayer o = bot.owner();
            if (o != null) o.sendSystemMessage(Msg.error(bot.name() + ": " + text));
        });
    }

    static Path workingDir() {
        String w = Config.botWorkingDir;
        Path p;
        if (w.isBlank()) {
            Path cfg = ClaudeCompanion.platform().configDir().toAbsolutePath();
            Path game = cfg.getParent() != null ? cfg.getParent() : Path.of("").toAbsolutePath();
            p = game.resolve("claudecompanion").resolve("bot");
        } else {
            p = Path.of(w.replaceFirst("^~", System.getProperty("user.home")));
        }
        try {
            Files.createDirectories(p);
        } catch (IOException e) {
            ClaudeCompanion.LOG.warn("Could not create {}", p, e);
        }
        return p;
    }

    private static String s(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    private static String lastLine(String s) {
        String[] lines = s.strip().split("\n");
        return lines[lines.length - 1].strip();
    }
}
