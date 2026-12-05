package com.kxinha.claudecompanion.bot;

import java.util.Map;

import net.minecraft.server.level.ServerPlayer;

/**
 * Fixes for mods that expect every player to have a real game client. The bot has none, so settings a client would
 * send on join are filled in with the mod's defaults. All by reflection, nothing here is needed to load.
 */
final class ModCompat {
    private ModCompat() {}

    static void joined(ServerPlayer p) {
        pandaLibClientConfigs(p);
    }

    /**
     * PandaLib mods (Falling Trees and others) keep a client config per player, sent by the client on join. Without
     * one, cutting a tree crashes with a NullPointerException, so the bot gets each config's defaults.
     */
    private static void pandaLibClientConfigs(ServerPlayer p) {
        try {
            Class<?> c = Class.forName("me.pandamods.pandalib.api.config.PandaLibConfig");
            Map<?, ?> holders = (Map<?, ?>) c.getField("holders").get(null);
            for (Object h : holders.values()) {
                if (!h.getClass().getSimpleName().equals("ClientConfigHolder")) continue;
                try {
                    if (h.getClass().getMethod("getConfig", net.minecraft.world.entity.player.Player.class).invoke(h, p) != null) continue;
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
                Object def = h.getClass().getMethod("getNewDefault").invoke(h);
                for (var m : h.getClass().getMethods()) {
                    if (m.getName().equals("putConfig") && m.getParameterCount() == 2) {
                        m.invoke(h, p, def);
                        break;
                    }
                }
            }
        } catch (ClassNotFoundException ignored) {
        } catch (ReflectiveOperationException | RuntimeException e) {
            com.kxinha.claudecompanion.ClaudeCompanion.LOG.warn("Could not give the bot PandaLib client configs: {}", e.toString());
        }
    }
}
