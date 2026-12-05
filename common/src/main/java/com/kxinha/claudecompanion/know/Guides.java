package com.kxinha.claudecompanion.know;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** In game guide books: Patchouli entries and markdown guides (GuideME, AE2) found in mod jars and pack folders. */
public final class Guides {
    private Guides() {}

    /** One page or entry. where is a jar path or a folder, path the file inside it. */
    public record Entry(String ns, String book, String id, String title, String category, Path where, String path) {}

    private static volatile List<Entry> index;

    private static final Pattern PATCHOULI = Pattern.compile("assets/([^/]+)/patchouli_books/([^/]+)/en_us/entries/(.+)\\.json");
    private static final Pattern MARKDOWN = Pattern.compile("assets/([^/]+)/([^/]*guide[^/]*)/(?:en_us/)?(.+)\\.md");

    public static List<Entry> all() {
        if (index == null) {
            synchronized (Guides.class) {
                if (index == null) index = build();
            }
        }
        return index;
    }

    private static List<Entry> build() {
        List<Entry> out = new ArrayList<>();
        List<Path> jars = new ArrayList<>();
        try (Stream<Path> st = Files.list(Pack.gameDir().resolve("mods"))) {
            st.filter(p -> p.toString().endsWith(".jar")).sorted().forEach(jars::add);
        } catch (IOException ignored) {
        }
        for (Path jar : jars) {
            try (ZipFile z = new ZipFile(jar.toFile())) {
                var en = z.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    add(out, e.getName(), jar, () -> new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {
            }
        }
        // Books a pack ships outside jars (Patchouli folder, KubeJS assets).
        for (Path root : new Path[]{Pack.gameDir().resolve("patchouli_books"), Pack.gameDir().resolve("kubejs")}) {
            if (!Files.isDirectory(root)) continue;
            String prefix = root.getFileName().toString().equals("patchouli_books") ? "assets/patchouli/patchouli_books/" : "";
            try (Stream<Path> st = Files.walk(root, 9)) {
                for (Path p : st.filter(Files::isRegularFile).toList()) {
                    String rel = prefix + root.relativize(p).toString().replace('\\', '/');
                    add(out, rel, root, () -> Files.readString(p));
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    private interface Text {
        String get() throws IOException;
    }

    private static void add(List<Entry> out, String name, Path where, Text text) {
        Matcher m = PATCHOULI.matcher(name);
        if (m.matches()) {
            try {
                JsonObject o = JsonParser.parseString(text.get()).getAsJsonObject();
                String title = Pack.text(trOr(str(o, "name")));
                String cat = str(o, "category");
                int c = Math.max(cat.lastIndexOf('/'), cat.lastIndexOf(':'));
                out.add(new Entry(m.group(1), m.group(2), m.group(1) + ":" + m.group(2) + "/" + m.group(3), title, c >= 0 ? cat.substring(c + 1) : cat, where, name));
            } catch (Exception ignored) {
            }
            return;
        }
        m = MARKDOWN.matcher(name);
        if (m.matches() && !m.group(3).startsWith("_") && !m.group(3).contains("/_")) {
            try {
                String t = text.get();
                Matcher tm = Pattern.compile("(?m)^title:\\s*(.+)$|^#\\s+(.+)$").matcher(t);
                String title = tm.find() ? (tm.group(1) != null ? tm.group(1) : tm.group(2)).replace("\"", "").strip() : m.group(3);
                Matcher cm = Pattern.compile("(?m)^\\s*parent:\\s*(.+)$").matcher(t);
                out.add(new Entry(m.group(1), m.group(2), m.group(1) + ":" + m.group(2) + "/" + m.group(3), title, cm.find() ? cm.group(1).strip() : "", where, name));
            } catch (Exception ignored) {
            }
        }
    }

    private static String trOr(String s) {
        String t = Pack.tr(s);
        return t != null ? t : s;
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    /** The full readable text of an entry. */
    public static String read(Entry e) throws IOException {
        String raw;
        if (Files.isDirectory(e.where())) {
            String rel = e.path().startsWith("assets/patchouli/patchouli_books/") && e.where().getFileName().toString().equals("patchouli_books")
                    ? e.path().substring("assets/patchouli/patchouli_books/".length()) : e.path();
            raw = Files.readString(e.where().resolve(rel));
        } else {
            try (ZipFile z = new ZipFile(e.where().toFile())) {
                ZipEntry ze = z.getEntry(e.path());
                if (ze == null) return "";
                raw = new String(z.getInputStream(ze).readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        if (e.path().endsWith(".md")) return markdown(raw);
        StringBuilder b = new StringBuilder();
        JsonObject o = JsonParser.parseString(raw).getAsJsonObject();
        if (o.has("pages") && o.get("pages").isJsonArray()) {
            int n = 0;
            for (JsonElement pe : o.getAsJsonArray("pages")) {
                n++;
                if (pe.isJsonPrimitive()) {
                    b.append(patchouli(trOr(pe.getAsString()))).append("\n\n");
                    continue;
                }
                if (!pe.isJsonObject()) continue;
                JsonObject p = pe.getAsJsonObject();
                String type = str(p, "type").replace("patchouli:", "");
                String title = str(p, "title");
                StringBuilder line = new StringBuilder();
                switch (type) {
                    case "crafting", "smelting", "blasting", "smoking", "campfire_cooking", "stonecutting", "smithing" -> {
                        line.append("[").append(type).append(" recipe ").append(str(p, "recipe"));
                        if (p.has("recipe2")) line.append(" and ").append(str(p, "recipe2"));
                        line.append("]");
                    }
                    case "spotlight" -> line.append("[item ").append(p.has("item") && p.get("item").isJsonPrimitive() ? Pack.named(p.get("item").getAsString().split("[{#]")[0]) : "").append("]");
                    case "multiblock" -> line.append("[multiblock ").append(trOr(str(p, "name"))).append("]");
                    case "entity" -> line.append("[entity ").append(Pack.named(str(p, "entity").split("\\{")[0])).append("]");
                    case "image" -> line.append("[image]");
                    case "link" -> line.append("[link ").append(str(p, "url")).append("]");
                    case "text", "" -> { }
                    default -> line.append("[").append(type).append("]");
                }
                if (!title.isEmpty()) b.append("== ").append(Pack.text(trOr(title))).append(" ==\n");
                if (line.length() > 0) b.append(line).append('\n');
                String text = str(p, "text");
                if (!text.isEmpty()) b.append(patchouli(trOr(text))).append('\n');
                b.append('\n');
                if (n > 60) break;
            }
        }
        return b.toString().strip();
    }

    /** Patchouli formatting codes to plain text. */
    static String patchouli(String t) {
        String s = t.replace("$(br2)", "\n\n").replace("$(br)", "\n").replace("$(li)", "\n• ").replace("$(li2)", "\n  • ");
        s = s.replaceAll("\\$\\(\\d+\\)", "").replaceAll("\\$\\([^)]*\\)", "");
        return Pack.plain(s).replaceAll("[ \\t]+\\n", "\n").strip();
    }

    static String markdown(String t) {
        String s = t.replaceAll("(?s)^---.*?---\\s*", "");
        s = s.replaceAll("<ItemImage id=\"([^\"]+)\"[^>]*/>", "[item $1]").replaceAll("<RecipeFor id=\"([^\"]+)\"[^>]*/>", "[recipe for $1]");
        s = s.replaceAll("<ItemLink id=\"([^\"]+)\"\\s*/>", "$1").replaceAll("</?[A-Z][^>]*>", "");
        s = s.replaceAll("!\\[[^]]*]\\([^)]*\\)", "[image]").replaceAll("\\[([^]]+)]\\([^)]*\\)", "$1");
        return s.replaceAll("(?m)^[ \\t]+$", "").replaceAll("\\n{3,}", "\n\n").strip();
    }

    public static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
