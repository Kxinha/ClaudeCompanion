package com.kxinha.claudecompanion;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Updates the mod from its own releases. /claude update downloads the jar for this loader and Minecraft version,
 * checks it against the release's SHA256SUMS.txt and swaps it in when the game closes.
 * The jar in use is never touched while the game runs, because classes are still loaded from it.
 */
public final class Updater {
    private static final String GITHUB = "https://api.github.com/repos/Kxinha/ClaudeCompanion/releases/latest";
    private static final String GITLAB = "https://gitlab.com/api/v4/projects/kxinha%2FClaudeCompanion/releases/permalink/latest";
    private static final String SUMS = "SHA256SUMS.txt";
    private static final long DAY = 24L * 3600 * 1000;

    private record Release(String version, Map<String, String> assets) {}

    private static final AtomicBoolean busy = new AtomicBoolean();
    private static final AtomicBoolean hooked = new AtomicBoolean();
    private static final Set<UUID> told = new HashSet<>();
    private static volatile String available;
    private static volatile Path staged;
    private static volatile Path current;
    private static int ticks;

    private Updater() {}

    private static Path folder() {
        return ClaudeCompanion.platform().configDir().resolve("claudecompanion-update");
    }

    /** Picks up a download left behind when the last game did not close normally. */
    static void init() {
        try {
            Path dir = folder();
            if (!Files.isDirectory(dir)) return;
            Path keep = null;
            try (var list = Files.list(dir)) {
                for (Path p : list.toList()) {
                    String n = p.getFileName().toString();
                    if (!n.endsWith(".jar") && !n.endsWith(".part")) continue;
                    String v = versionOf(n);
                    if (n.endsWith(".jar") && keep == null && v != null && newer(v, ClaudeCompanion.platform().modVersion())
                            && n.equals(jarName(v))) keep = p;
                    else Files.deleteIfExists(p);
                }
            }
            if (keep != null) arm(keep);
        } catch (IOException | RuntimeException e) {
            ClaudeCompanion.LOG.warn("Claude Companion could not look at its pending update", e);
        }
    }

    /** Quiet check, at most once a day. */
    static void dailyCheck() {
        told.clear();
        Config.reloadIfChanged();
        if (!Config.checkUpdates || staged != null) return;
        Path stamp = folder().resolve("last-check");
        try {
            String mine = ClaudeCompanion.platform().modVersion();
            if (Files.exists(stamp)) {
                String seen = Files.readString(stamp).trim();
                if (!seen.isEmpty() && newer(seen, mine)) available = seen;
                if (System.currentTimeMillis() - Files.getLastModifiedTime(stamp).toMillis() < DAY) return;
            }
        } catch (IOException e) {
            return;
        }
        start(() -> {
            try {
                String v = latest().version();
                Files.createDirectories(stamp.getParent());
                Files.writeString(stamp, v);
                available = newer(v, ClaudeCompanion.platform().modVersion()) ? v : null;
            } catch (Exception e) {
                ClaudeCompanion.LOG.debug("Claude Companion update check failed", e);
            }
        });
    }

    /** Tells each player who may run the update once per session. */
    static void tick(MinecraftServer server, SessionManager sessions) {
        if (++ticks % 100 != 0 || available == null || staged != null || sessions == null) return;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (com.kxinha.claudecompanion.bot.BotManager.isBot(p.getUUID()) || p.tickCount < 100) continue;
            if (!sessions.allowed(p.createCommandSourceStack(), p) || !told.add(p.getUUID())) continue;
            Component button = Component.literal("[Update now]").withStyle(s -> s.withBold(false).withUnderlined(true)
                    .withColor(net.minecraft.ChatFormatting.GREEN)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/claude update")));
            p.sendSystemMessage(Component.empty().append(Msg.info("Claude Companion " + available + " is out, you have "
                    + ClaudeCompanion.platform().modVersion() + ". ")).append(button));
        }
    }

    /** /claude update */
    static void update(Consumer<Component> out) {
        if (!start(() -> {
            try {
                out.accept(Msg.info(download(out)));
            } catch (Exception e) {
                ClaudeCompanion.LOG.warn("Claude Companion update failed", e);
                String m = e.getMessage();
                out.accept(Msg.error("The update failed and nothing was changed. " + (m == null ? e.getClass().getSimpleName() : m)));
            }
        })) out.accept(Msg.info("An update is already running."));
    }

    private static boolean start(Runnable job) {
        if (!busy.compareAndSet(false, true)) return false;
        Thread t = new Thread(() -> {
            try {
                job.run();
            } finally {
                busy.set(false);
            }
        }, "ClaudeCompanion-update");
        t.setDaemon(true);
        t.start();
        return true;
    }

    private static String download(Consumer<Component> out) throws Exception {
        String mine = ClaudeCompanion.platform().modVersion();
        Release r = latest();
        if (!newer(r.version(), mine)) {
            available = null;
            return "You already have the latest version (" + mine + ").";
        }
        if (staged != null && r.version().equals(versionOf(staged.getFileName().toString())))
            return "Version " + r.version() + " is ready. Close the game and open it again to use it.";
        Path jar = ClaudeCompanion.platform().modJar();
        if (jar == null || !Files.isRegularFile(jar) || !jar.getFileName().toString().endsWith(".jar"))
            throw new IOException("The mod is not running from a jar in the mods folder.");
        if (!Files.isWritable(jar.getParent())) throw new IOException("The mods folder is read only.");
        String name = jarName(r.version());
        String url = r.assets().get(name);
        String sumsUrl = r.assets().get(SUMS);
        if (url == null) throw new IOException("Version " + r.version() + " has no jar for this loader and Minecraft version.");
        if (sumsUrl == null) throw new IOException("The release has no checksum file.");
        out.accept(Msg.info("Downloading version " + r.version() + "."));
        String want = null;
        for (String line : new String(get(sumsUrl), StandardCharsets.UTF_8).split("\n")) {
            String[] f = line.trim().split("\\s+");
            if (f.length == 2 && f[1].replaceFirst("^\\*", "").equals(name)) want = f[0].toLowerCase(Locale.ROOT);
        }
        if (want == null) throw new IOException("The checksum file does not list " + name + ".");
        byte[] data = get(url);
        String got = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        if (!got.equals(want)) throw new IOException("The downloaded file does not match its checksum.");
        Path dir = folder();
        Files.createDirectories(dir);
        Path part = dir.resolve(name + ".part");
        Files.write(part, data);
        Path done = dir.resolve(name);
        Files.move(part, done, StandardCopyOption.REPLACE_EXISTING);
        Path older = staged;
        if (older != null && !older.equals(done)) Files.deleteIfExists(older);
        available = null;
        arm(done);
        return "Version " + r.version() + " downloaded and checked. Close the game and open it again to use it.";
    }

    /** Swaps the jar when the game exits. */
    private static void arm(Path jar) {
        Path cur = ClaudeCompanion.platform().modJar();
        if (cur == null || !Files.isRegularFile(cur) || !cur.getFileName().toString().endsWith(".jar")) return;
        current = cur.toAbsolutePath();
        staged = jar.toAbsolutePath();
        if (hooked.compareAndSet(false, true))
            Runtime.getRuntime().addShutdownHook(new Thread(Updater::swap, "ClaudeCompanion-swap"));
    }

    private static void swap() {
        Path from = staged;
        Path old = current;
        if (from == null || old == null || !Files.isRegularFile(from)) return;
        Path target = old.resolveSibling(from.getFileName());
        if (System.getProperty("os.name", "").startsWith("Windows")) {
            // Windows keeps the running jar locked, so a hidden helper waits for this process to end.
            try {
                String script = "Wait-Process -Id " + ProcessHandle.current().pid() + " -ErrorAction SilentlyContinue;"
                        + "Start-Sleep -Milliseconds 500;"
                        + "Remove-Item -LiteralPath " + ps(old) + " -ErrorAction Stop;"
                        + "Move-Item -LiteralPath " + ps(from) + " -Destination " + ps(target) + " -Force";
                new ProcessBuilder("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-EncodedCommand",
                        java.util.Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE)))
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            } catch (IOException e) {
                System.err.println("Claude Companion update was not installed. " + e);
            }
            return;
        }
        Path tmp = old.resolveSibling(from.getFileName() + ".part");
        try {
            // The copy ends in .part until the old jar is gone, so the loader never sees the mod twice.
            Files.copy(from, tmp, StandardCopyOption.REPLACE_EXISTING);
            if (!old.equals(target)) Files.deleteIfExists(old);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(from);
            System.out.println("Claude Companion updated to " + target.getFileName());
        } catch (IOException e) {
            System.err.println("Claude Companion update was not installed. " + e);
        }
    }

    private static String ps(Path p) {
        return "'" + p.toString().replaceAll("(['‘’‚‛])", "$1$1") + "'";
    }

    private static String jarName(String version) {
        String loader = ClaudeCompanion.platform().loaderName().split(" ")[0].toLowerCase(Locale.ROOT);
        String mc = SharedConstants.getCurrentVersion().getName();
        if (loader.equals("quilt")) loader = "fabric";
        if (loader.equals("neoforge") && mc.equals("1.20.1")) loader = "forge";
        return "claudecompanion-" + loader + "-" + mc + "-" + version + ".jar";
    }

    private static String versionOf(String jar) {
        var m = java.util.regex.Pattern.compile("-(\\d+(?:\\.\\d+)+)\\.jar$").matcher(jar);
        return m.find() ? m.group(1) : null;
    }

    private static boolean newer(String a, String b) {
        if (!a.matches("\\d{1,6}(\\.\\d{1,6})*") || !b.matches("\\d{1,6}(\\.\\d{1,6})*")) return false;
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length ? Integer.parseInt(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    private static Release latest() throws Exception {
        try {
            JsonObject o = JsonParser.parseString(new String(get(GITHUB), StandardCharsets.UTF_8)).getAsJsonObject();
            return release(o, o.getAsJsonArray("assets"), "browser_download_url");
        } catch (IOException | RuntimeException e) {
            JsonObject o = JsonParser.parseString(new String(get(GITLAB), StandardCharsets.UTF_8)).getAsJsonObject();
            return release(o, o.getAsJsonObject("assets").getAsJsonArray("links"), "url");
        }
    }

    private static Release release(JsonObject o, Iterable<JsonElement> list, String key) throws IOException {
        String v = o.get("tag_name").getAsString().replaceFirst("^v", "");
        if (!v.matches("\\d{1,6}(\\.\\d{1,6})*")) throw new IOException("Unexpected release name.");
        Map<String, String> assets = new HashMap<>();
        for (JsonElement e : list) {
            JsonObject a = e.getAsJsonObject();
            String url = a.get(key).getAsString();
            if (url.startsWith("https://github.com/Kxinha/") || url.startsWith("https://gitlab.com/"))
                assets.put(a.get("name").getAsString(), url);
        }
        return new Release(v, assets);
    }

    private static byte[] get(String url) throws IOException, InterruptedException {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(120))
                .header("User-Agent", "ClaudeCompanion-updater").build(), HttpResponse.BodyHandlers.ofByteArray());
        if (r.statusCode() != 200) throw new IOException("The server answered " + r.statusCode() + ".");
        return r.body();
    }
}
