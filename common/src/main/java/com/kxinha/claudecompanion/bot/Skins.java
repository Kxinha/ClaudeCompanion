package com.kxinha.claudecompanion.bot;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;

/**
 * Skins for the companion. Clients only draw skins whose textures property is signed by Mojang, so the mod ships the
 * signed property of the Claude skin (classic arms) instead of the picture, and copies other skins from Mojang profiles.
 */
final class Skins {
    private Skins() {}

    /** The Claude skin, uploaded to textures.minecraft.net through MineSkin, signed by Mojang. */
    static final String CLAUDE_VALUE = "ewogICJ0aW1lc3RhbXAiIDogMTc5NTU0OTg2NTgwNywKICAicHJvZmlsZUlkIiA6ICJlZmI1ZWQ2YjVjOTU0ODBlYWFmMjAyZDIxOWVmNjBjNSIsCiAgInByb2ZpbGVOYW1lIiA6ICJNaWtlSHdhazAwMSIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS9lY2E2YzYwNTI3MjczNWRkYTYwYWYzMjlkZjlmYTRlY2M3ZTk2ZDBlYWRiMDFkMDkwODk0M2U5MmE0YTJhOWQ3IgogICAgfQogIH0KfQ==";
    static final String CLAUDE_SIGNATURE = "PeDWEH1fb77RR9SNdDT0nfDjaursPjx/TYWAhkXNQrEDNYvn9qkOoSKiaGhn9WbJmHg6cqZtW2GnyUVl3eyNVs52Tw9TR7m+7eWNd5qZMNds2EP790i2ITppeQPuTdW8ej7G0Rtumz4l19LEUKJ09QFFfJKABbnnUTFQNX6f7GCw8elebMlMIxZcGRbCQq6ywCFndHuHqVZKDFQaPh815Trr5k2bgeXT/76Ohguh9gFGpN7DgC0AN76+0hZ85Lp4j4rkvbuEeLQQUEKxEudyCZTtJymLABNIL2hH5wGn+SvGmmxJ6BRqMUjooamb2KF7Xrb4aVw91eeYP1KaH5nWygBs8UhUuikGz556OcCH68IMHv0Di3F8HheitDgEdWbiFq+3FJg4z1uMuQlOyyT5B+TJqXMgQAv0swoufRbXAXju5KL7JMHCCTqn1lnn22XZW37u+TrmlsjIeoLkeJz59CZYqznR/NAZaSL9jWFfsrSWaVfSM9xKloSrxAiANoNaMQ2SuVW23Ykw/yIEaicGl8oUxD4BQZuYUBi8ltRSzRTaC7Ux+dFSKRMm1Il72Pa/ZYutG1AS4UUmFKsPgpyptJa20xAieqSSIx9hVpl8HLezDS609js1xHFucYXWyF+kz7CVIWodaKl5y5QeJftDD17kYUpX9S9bWAMEtUX+tOc=";

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    static boolean isPlayerName(String s) {
        return s != null && s.matches("[A-Za-z0-9_]{3,16}") && !s.equalsIgnoreCase("claude") && !s.equalsIgnoreCase("none");
    }

    /** The bot's profile with its skin attached. */
    static GameProfile profile(BotManager.Record r) {
        GameProfile g = new GameProfile(r.uuid, r.name);
        String[] t = textures(r);
        if (t != null) g.getProperties().put("textures", new Property("textures", t[0], t[1]));
        return g;
    }

    /** Value and signature of the textures property, or null for the default Steve or Alex look. */
    static String[] textures(BotManager.Record r) {
        String s = r.skin == null || r.skin.isBlank() ? "claude" : r.skin;
        if (s.equalsIgnoreCase("none")) return null;
        if (s.equalsIgnoreCase("claude")) return new String[]{CLAUDE_VALUE, CLAUDE_SIGNATURE};
        if (r.skinValue != null && !r.skinValue.isBlank() && r.skinSignature != null && !r.skinSignature.isBlank()) {
            return new String[]{r.skinValue, r.skinSignature};
        }
        return null;
    }

    /** Looks up a player's current skin at Mojang: {exact name, value, signature}. Blocking, never on the server thread. */
    static String[] fetch(String name) throws IOException, InterruptedException {
        JsonObject id = get("https://api.minecraftservices.com/minecraft/profile/lookup/name/" + name.toLowerCase(Locale.ROOT));
        if (id == null || !id.has("id")) throw new IOException("no Minecraft account is called " + name);
        JsonObject prof = get("https://sessionserver.mojang.com/session/minecraft/profile/" + id.get("id").getAsString() + "?unsigned=false");
        if (prof == null || !prof.has("properties")) throw new IOException("Mojang returned no profile for " + name);
        for (JsonElement e : prof.getAsJsonArray("properties")) {
            JsonObject o = e.getAsJsonObject();
            if ("textures".equals(o.get("name").getAsString()) && o.has("signature")) {
                return new String[]{prof.get("name").getAsString(), o.get("value").getAsString(), o.get("signature").getAsString()};
            }
        }
        throw new IOException(name + " has no signed skin");
    }

    private static JsonObject get(String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "ClaudeCompanion").GET().build();
        HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() == 404 || res.statusCode() == 204) return null;
        if (res.statusCode() != 200) throw new IOException("Mojang answered HTTP " + res.statusCode());
        return JsonParser.parseString(res.body()).getAsJsonObject();
    }
}
