package com.kxinha.claudecompanion.know;

import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kxinha.claudecompanion.ClaudeCompanion;

/**
 * The official page of an installed mod, found on Modrinth by the SHA-1 of its jar, so the description and changelog
 * are those of the exact file in the mods folder. Only the hash is sent; Modrinth's public API needs no account.
 */
final class ModPage {
    private ModPage() {}

    private static final String API = "https://api.modrinth.com/v2/";
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NORMAL).build();

    static String page(String key, boolean full) throws Exception {
        String k = key.strip();
        String ns = k.contains(":") ? k.substring(0, k.indexOf(':')) : k;
        Map<String, Pack.Mod> mods = Pack.mods();
        Pack.Mod m = mods.get(ns);
        if (m == null) for (Pack.Mod x : mods.values()) if (x.name().equalsIgnoreCase(k)) m = x;
        if (m == null) {
            var near = mods.values().stream().filter(x -> Pack.lower(x.name()).contains(Pack.lower(k)) || x.id().contains(Pack.lower(k))).toList();
            if (near.size() == 1) m = near.get(0);
            else if (!near.isEmpty()) return "Several mods match: " + String.join(", ", near.stream().limit(30).map(x -> x.name() + " (" + x.id() + ")").toList());
            else return "No mod \"" + key + "\" is installed.";
        }
        if (m.jar() == null || !Files.isRegularFile(m.jar())) return m.name() + " has no jar of its own in the mods folder (built in or bundled), so it cannot be looked up by file."
                + (m.url().isEmpty() ? "" : " Its own page link: " + m.url());
        String cacheKey = m.jar() + "|" + full;
        String hit = CACHE.get(cacheKey);
        if (hit != null) return hit;
        String sha1 = sha1(m);
        JsonObject ver = get("version_file/" + sha1 + "?algorithm=sha1");
        if (ver == null) {
            String r = m.name() + " (" + m.jar().getFileName() + ") is not on Modrinth, so it is probably published only on CurseForge or its own site."
                    + (m.url().isEmpty() ? " The jar names no page." : " The page named in the jar: " + m.url())
                    + "\nSearch the web for its wiki if allowed, and say so to the player.";
            CACHE.put(cacheKey, r);
            return r;
        }
        String pid = s(ver, "project_id");
        JsonObject proj = get("project/" + pid);
        StringBuilder o = new StringBuilder();
        String title = proj == null ? m.name() : s(proj, "title");
        o.append(title).append(" on Modrinth, matched by the SHA-1 of mods/").append(m.jar().getFileName()).append('\n');
        if (proj != null) {
            o.append("Page: https://modrinth.com/mod/").append(s(proj, "slug")).append('\n');
            for (String f : new String[]{"wiki_url", "source_url", "issues_url", "discord_url"}) {
                String v = s(proj, f);
                if (!v.isEmpty()) o.append(f.replace("_url", "").replace("wiki", "Wiki").replace("source", "Source").replace("issues", "Issues").replace("discord", "Discord")).append(": ").append(v).append('\n');
            }
            String sum = s(proj, "description");
            if (!sum.isEmpty()) o.append("Summary: ").append(sum).append('\n');
        }
        o.append("Installed file: version ").append(s(ver, "version_number")).append(", published ").append(day(s(ver, "date_published"))).append('\n');
        String newer = newer(pid, s(ver, "id"), s(ver, "date_published"));
        if (!newer.isEmpty()) o.append(newer).append('\n');
        String log = s(ver, "changelog").strip();
        if (!log.isEmpty()) o.append("\nChangelog of the installed version:\n").append(cut(clean(log), full ? 8000 : 2500)).append('\n');
        if (proj != null) {
            String body = s(proj, "body").strip();
            if (!body.isEmpty()) o.append("\nDescription page (").append(body.length()).append(" chars").append(full || body.length() <= 6000 ? "" : ", first 6000, call with full true for all").append("):\n")
                    .append(cut(clean(body), full ? 30000 : 6000)).append('\n');
        }
        String r = o.toString();
        CACHE.put(cacheKey, r);
        return r;
    }

    /** The newest version for this Minecraft version and loader, when it is newer than the installed one. */
    private static String newer(String pid, String installed, String date) {
        try {
            String mc = net.minecraft.SharedConstants.getCurrentVersion().getName();
            String loader = ClaudeCompanion.platform().loaderName().split(" ")[0].toLowerCase(Locale.ROOT);
            String q = "project/" + pid + "/version?game_versions=" + enc("[\"" + mc + "\"]") + "&loaders=" + enc("[\"" + loader + "\"]");
            JsonElement e = getAny(q);
            if (e == null || !e.isJsonArray() || e.getAsJsonArray().isEmpty()) return "";
            JsonArray a = e.getAsJsonArray();
            JsonObject top = a.get(0).getAsJsonObject();
            if (s(top, "id").equals(installed)) return "This is the newest version for Minecraft " + mc + " on " + loader + ".";
            if (s(top, "date_published").compareTo(date) <= 0) return "";
            return "Newer version on Modrinth for Minecraft " + mc + " on " + loader + ": " + s(top, "version_number") + " (" + day(s(top, "date_published"))
                    + "). The pack may pin the installed one on purpose.";
        } catch (Exception ex) {
            return "";
        }
    }

    private static String sha1(Pack.Mod m) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-1");
        try (InputStream in = Files.newInputStream(m.jar())) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) d.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(d.digest());
    }

    private static JsonObject get(String path) throws Exception {
        JsonElement e = getAny(path);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static JsonElement getAny(String path) throws Exception {
        String version = ClaudeCompanion.platform().modVersion();
        HttpRequest req = HttpRequest.newBuilder(URI.create(API + path)).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "ClaudeCompanion/" + version + " (github.com/Kxinha/ClaudeCompanion)").GET().build();
        HttpResponse<String> r = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (r.statusCode() == 404) return null;
        if (r.statusCode() != 200) throw new IllegalStateException("Modrinth answered HTTP " + r.statusCode());
        return JsonParser.parseString(r.body());
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Drops images and HTML tags from the description, keeps markdown text and links. */
    private static String clean(String md) {
        md = md.replaceAll("(?i)<br\\s*/?>", "\n").replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("&#(\\d+);").matcher(md);
        StringBuilder sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(new String(Character.toChars(Integer.parseInt(m.group(1))))));
        m.appendTail(sb);
        md = sb.toString().replaceAll("(?m)^[ \t]+$", "");
        return md.replaceAll("!\\[[^]]*]\\([^)]*\\)", "").replaceAll("<img[^>]*>", "").replaceAll("</?(p|div|center|br|span|a|b|i|strong|em|h[1-6]|details|summary)[^>]*>", "")
                .replaceAll("\n{3,}", "\n\n").strip();
    }

    private static String day(String iso) {
        return iso.length() > 10 ? iso.substring(0, 10) : iso;
    }

    private static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    private static String s(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }
}
