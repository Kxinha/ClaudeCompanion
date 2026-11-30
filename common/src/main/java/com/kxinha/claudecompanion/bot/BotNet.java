package com.kxinha.claudecompanion.bot;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.AbstractSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.Set;

import com.kxinha.claudecompanion.ClaudeCompanion;

import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.AttributeKey;
import net.minecraft.network.Connection;

/** Netty setup shared by the fake connection of every Minecraft version. */
final class BotNet {
    private BotNet() {}

    /**
     * Gives the connection an open in memory channel and a loopback address. Vanilla, Forge and NeoForge code read
     * both (isConnected, channel attributes, IP address); every packet is dropped by the connection subclass anyway.
     */
    static void prepare(Connection c) {
        EmbeddedChannel ch = new EmbeddedChannel();
        // NeoForge refuses mod payloads for channels the client never negotiated. The bot has no client, accept all.
        ch.attr(AttributeKey.<Set<Object>>valueOf("neoforge:adhoc_channels")).set(new AcceptAll());
        boolean channelSet = false;
        for (Class<?> k = Connection.class; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    if (f.getType() == Channel.class) {
                        f.setAccessible(true);
                        f.set(c, ch);
                        channelSet = true;
                    } else if (f.getType() == SocketAddress.class) {
                        f.setAccessible(true);
                        f.set(c, new InetSocketAddress(InetAddress.getLoopbackAddress(), 25565));
                    }
                } catch (Exception e) {
                    ClaudeCompanion.LOG.warn("Claude Companion bot: could not set connection field {}", f.getName(), e);
                }
            }
        }
        if (!channelSet) ClaudeCompanion.LOG.warn("Claude Companion bot: no netty channel field found on Connection");
    }

    /** A set that claims to contain everything. */
    private static final class AcceptAll extends AbstractSet<Object> {
        @Override public boolean contains(Object o) { return true; }
        @Override public boolean add(Object o) { return false; }
        @Override public boolean remove(Object o) { return false; }
        @Override public Iterator<Object> iterator() { return Collections.emptyIterator(); }
        @Override public int size() { return 0; }
    }
}
