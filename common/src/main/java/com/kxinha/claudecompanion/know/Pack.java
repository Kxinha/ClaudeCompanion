package com.kxinha.claudecompanion.know;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kxinha.claudecompanion.ClaudeCompanion;

/**
 * What is installed, read from the files like a player reading the pack: mod jars with their descriptions,
 * English names of things, and the pack's own folders (config, kubejs). Loaded once in the background and cached.
 */
public final class Pack {
    private Pack() {}

    public record Mod(String id, String name, String version, String description, String authors, String url, Path jar) {}

    private static volatile Map<String, Mod> mods;
    private static volatile Map<String, String> lang;
    private static final Object LOCK = new Object();

    /** The game folder: the instance's minecraft folder or the server folder. */
    public static Path gameDir() {
        Path c = ClaudeCompanion.platform().configDir().toAbsolutePath();
        Path p = c.getParent();
        return p == null ? c : p;
    }

    public static Path configDir() {
        return ClaudeCompanion.platform().configDir().toAbsolutePath();
    }

    public static Map<String, Mod> mods() {
        if (mods == null) load();
        return mods;
    }

    /** English text for a translation key, or null. */
    public static String tr(String key) {
        if (lang == null) load();
        String v = lang.get(key);
        if (v != null) return v;
        // Vanilla names live in the game's own language table, not in the mods folder.
        net.minecraft.locale.Language l = net.minecraft.locale.Language.getInstance();
        return l.has(key) ? l.getOrDefault(key) : null;
    }

    /** English name of an item, block, fluid or entity id, falling back to the id. */
    public static String name(String id) {
        if (id == null || id.isEmpty()) return "";
        int c = id.indexOf(':');
        String ns = c < 0 ? "minecraft" : id.substring(0, c), path = c < 0 ? id : id.substring(c + 1);
        for (String kind : new String[]{"item", "block", "entity", "fluid", "fluid_type", "effect", "biome"}) {
            String t = tr(kind + "." + ns + "." + path);
            if (t != null) return t;
        }
        return id;
    }

    /** Name plus id, like "Iron Ingot (minecraft:iron_ingot)". */
    public static String named(String id) {
        String n = name(id);
        return n.equals(id) ? id : n + " (" + id + ")";
    }

    private static void load() {
        synchronized (LOCK) {
            if (mods != null && lang != null) return;
            Map<String, Mod> m = new LinkedHashMap<>();
            Map<String, String> l = new HashMap<>();
            List<Path> jars = new ArrayList<>();
            try (Stream<Path> st = Files.list(gameDir().resolve("mods"))) {
                st.filter(p -> p.toString().endsWith(".jar")).sorted().forEach(jars::add);
            } catch (IOException ignored) {
            }
            for (Path jar : jars) {
                try (ZipFile z = new ZipFile(jar.toFile())) {
                    for (Mod md : meta(z, jar)) m.putIfAbsent(md.id, md);
                    var en = z.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        String n = e.getName();
                        if (n.startsWith("assets/") && n.endsWith("/lang/en_us.json")) readLang(z.getInputStream(e), l, true);
                    }
                } catch (Exception ignored) {
                    // A broken jar is skipped, the rest still loads.
                }
            }
            // The pack's own texts (quest books written with KubeJS lang keys) win over the mods'.
            Path kube = gameDir().resolve("kubejs").resolve("assets");
            if (Files.isDirectory(kube)) {
                try (Stream<Path> st = Files.walk(kube, 3)) {
                    st.filter(p -> p.getFileName().toString().equals("en_us.json") && p.getParent().getFileName().toString().equals("lang"))
                            .forEach(p -> {
                                try (InputStream in = Files.newInputStream(p)) {
                                    readLang(in, l, false);
                                } catch (IOException ignored) {
                                }
                            });
                } catch (IOException ignored) {
                }
            }
            Path fq = configDir().resolve("ftbquests/quests/lang/en_us.snbt");
            if (Files.isRegularFile(fq)) {
                try {
                    for (var e : Snbt.map(Snbt.parse(Files.readString(fq))).entrySet()) {
                        Object v = e.getValue();
                        l.put(e.getKey(), v instanceof List<?> li ? String.join("\n", li.stream().map(Snbt::str).toList()) : Snbt.str(v));
                    }
                } catch (Exception ignored) {
                }
            }
            for (var info : ClaudeCompanion.platform().mods()) {
                m.putIfAbsent(info.id(), new Mod(info.id(), info.name(), info.version(), "", "", "", null));
            }
            mods = m;
            lang = l;
        }
    }

    private static final Pattern DESCRIBES = Pattern.compile("tooltip|desc|info|jei|ponder|lore|hint|guide|manual|book|quest|patchouli|modonomicon|tip|help|usage|explain|summary|condition|behaviour|control|action");

    /**
     * Mod jars keep names of things and every text that explains something (tooltips, descriptions, Ponder scenes,
     * JEI info, guide and quest texts), and drop menus, key binds, chat messages and the like.
     */
    private static boolean keep(String k) {
        if (k.startsWith("item.") || k.startsWith("block.") || k.startsWith("entity.") || k.startsWith("fluid") || k.startsWith("effect.")
                || k.startsWith("biome.") || k.startsWith("advancements.") || k.startsWith("dimension.") || k.startsWith("enchantment.")) return true;
        if (k.startsWith("key.") || k.startsWith("options.") || k.startsWith("subtitles.") || k.startsWith("death.") || k.startsWith("commands.")
                || k.startsWith("config.") || k.contains(".config.") || k.contains("configuration")) return false;
        return DESCRIBES.matcher(lower(k)).find();
    }

    /** Every kept translation, for searches. */
    public static Map<String, String> langMap() {
        if (lang == null) load();
        return lang;
    }

    private static void readLang(InputStream in, Map<String, String> l, boolean filter) {
        try (InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            JsonElement el = JsonParser.parseReader(r);
            if (!el.isJsonObject()) return;
            for (var e : el.getAsJsonObject().entrySet()) {
                if (filter && !keep(e.getKey())) continue;
                if (e.getValue().isJsonPrimitive()) l.put(e.getKey(), e.getValue().getAsString());
            }
        } catch (Exception ignored) {
        }
    }

    private static final Pattern TOML_STR = Pattern.compile("(\\w+)\\s*=\\s*(?:'''(.*?)'''|\"\"\"(.*?)\"\"\"|\"((?:[^\"\\\\]|\\\\.)*)\"|'([^']*)')", Pattern.DOTALL);

    private static List<Mod> meta(ZipFile z, Path jar) throws IOException {
        List<Mod> out = new ArrayList<>();
        for (String toml : new String[]{"META-INF/mods.toml", "META-INF/neoforge.mods.toml"}) {
            ZipEntry e = z.getEntry(toml);
            if (e == null) continue;
            String t = new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
            String global = t.split("\\[\\[mods]]", 2)[0];
            Map<String, String> g = fields(global);
            String[] parts = t.split("\\[\\[mods]]");
            for (int i = 1; i < parts.length; i++) {
                String body = parts[i].split("\\n\\s*\\[", 2)[0];
                Map<String, String> f = fields(body);
                String id = f.getOrDefault("modId", "");
                if (id.isEmpty()) continue;
                String ver = f.getOrDefault("version", "");
                if (ver.contains("${")) ver = "";
                out.add(new Mod(id, f.getOrDefault("displayName", id), ver, f.getOrDefault("description", "").strip(),
                        f.getOrDefault("authors", g.getOrDefault("authors", "")), f.getOrDefault("displayURL", g.getOrDefault("displayURL", "")), jar));
            }
            return out;
        }
        for (String js : new String[]{"fabric.mod.json", "quilt.mod.json"}) {
            ZipEntry e = z.getEntry(js);
            if (e == null) continue;
            try (InputStreamReader r = new InputStreamReader(z.getInputStream(e), StandardCharsets.UTF_8)) {
                JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
                if (o.has("quilt_loader")) {
                    JsonObject q = o.getAsJsonObject("quilt_loader");
                    JsonObject md = q.has("metadata") ? q.getAsJsonObject("metadata") : new JsonObject();
                    out.add(new Mod(s(q, "id"), md.has("name") ? s(md, "name") : s(q, "id"), s(q, "version"), s(md, "description"), "", "", jar));
                } else {
                    String authors = "";
                    if (o.has("authors") && o.get("authors").isJsonArray()) {
                        List<String> a = new ArrayList<>();
                        for (JsonElement x : o.getAsJsonArray("authors")) a.add(x.isJsonObject() ? s(x.getAsJsonObject(), "name") : x.getAsString());
                        authors = String.join(", ", a);
                    }
                    String url = o.has("contact") && o.getAsJsonObject("contact").has("homepage") ? s(o.getAsJsonObject("contact"), "homepage") : "";
                    out.add(new Mod(s(o, "id"), o.has("name") ? s(o, "name") : s(o, "id"), s(o, "version"), s(o, "description"), authors, url, jar));
                }
            } catch (Exception ignored) {
            }
            return out;
        }
        return out;
    }

    private static String s(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    private static Map<String, String> fields(String t) {
        Map<String, String> f = new HashMap<>();
        Matcher m = TOML_STR.matcher(t);
        while (m.find()) {
            String v = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4) != null ? m.group(4).replace("\\\"", "\"").replace("\\n", "\n") : m.group(5);
            f.putIfAbsent(m.group(1), v);
        }
        return f;
    }

    /** Minecraft text: drops color codes and turns a JSON text component into its plain words. */
    public static String plain(String t) {
        if (t == null) return "";
        String s = t.strip();
        if ((s.startsWith("{\"") || s.startsWith("[\"") || s.startsWith("[{")) && (s.endsWith("}") || s.endsWith("]"))) {
            try {
                StringBuilder b = new StringBuilder();
                walk(JsonParser.parseString(s), b);
                s = b.toString();
            } catch (Exception ignored) {
            }
        }
        s = s.replaceAll("[&§][0-9a-fk-orA-FK-OR]", "").replace("{@pagebreak}", "").replaceAll("\\{image:[^}]*}", "");
        return s;
    }

    private static void walk(JsonElement e, StringBuilder b) {
        if (e.isJsonPrimitive()) {
            b.append(e.getAsString());
        } else if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) walk(x, b);
        } else if (e.isJsonObject()) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("text")) b.append(o.get("text").getAsString());
            if (o.has("translate")) {
                String k = o.get("translate").getAsString();
                String v = tr(k);
                b.append(v != null ? v : k);
            }
            if (o.has("extra")) walk(o.get("extra"), b);
        }
    }

    /** Fills {lang.key} references the way FTB Quests does, then cleans the text. */
    public static String text(String raw) {
        if (raw == null) return "";
        String s = raw;
        Matcher m = Pattern.compile("\\{([a-zA-Z0-9_.\\-]+)}").matcher(s);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            String v = tr(m.group(1));
            m.appendReplacement(b, Matcher.quoteReplacement(v != null ? v : m.group(0)));
        }
        m.appendTail(b);
        return plain(b.toString());
    }

    public static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
