package com.kxinha.claudecompanion.bot;

import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;

/** Connection with no client behind it. Packets are dropped, disconnects remove the bot cleanly. */
final class BotConnection extends Connection {
    private volatile ServerPlayer player;
    private volatile boolean handled;

    BotConnection() {
        super(PacketFlow.SERVERBOUND);
        BotNet.prepare(this);
    }

    void attach(ServerPlayer p) {
        player = p;
    }

    @Override
    public void send(Packet<?> packet) {
    }

    @Override
    public void send(Packet<?> packet, PacketSendListener listener) {
        if (listener != null) {
            try {
                listener.onSuccess();
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void setReadOnly() {
    }

    @Override
    public void handleDisconnection() {
        if (handled) return;
        handled = true;
        ServerPlayer p = player;
        if (p != null && p.connection != null) p.connection.onDisconnect(Component.literal("Disconnected"));
    }

    void markHandled() {
        handled = true;
    }
}
