package com.kxinha.claudecompanion.bot;

import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.server.level.ServerPlayer;

/** Something the bot does over several ticks. Ticked on the server thread only. */
abstract class Action {
    final String kind;
    volatile String status = "";
    private volatile String result;
    volatile boolean failed;
    /** A tool call is waiting for this action and will report the result itself. */
    volatile boolean awaited;
    /** Set once the result was handed to Claude, by the waiting tool call or as an event. */
    final java.util.concurrent.atomic.AtomicBoolean reported = new java.util.concurrent.atomic.AtomicBoolean();
    int ticks;
    private Map<String, Integer> before;
    /** Watchdog state: ticks without progress, and what it looked like at the last progress. */
    private int stale;
    private String lastStatus = "";
    private int lastInv;
    private double wx = Double.NaN, wy, wz;

    Action(String kind) {
        this.kind = kind;
    }

    final boolean done() {
        return result != null;
    }

    final String result() {
        return result;
    }

    abstract void tick(Bot b, ServerPlayer p);

    /** Follow and similar never end by themselves. */
    boolean endless() {
        return false;
    }

    /** May the bot stop to eat or fight while doing this. */
    boolean interruptible() {
        return true;
    }

    /** A long job that picks up again by itself after the bot pillars up out of a crowd and comes back down. */
    boolean resumesAfterPillar() {
        return false;
    }

    /** It fights from a fixed spot by itself (a shelter): the defend reflex stays out of it. */
    boolean ownsCombat() {
        return false;
    }

    /** Fails by itself after a long time without progress. Off for things that wait on purpose (fishing, smelting). */
    boolean watched() {
        return !endless();
    }

    /**
     * Called once a second while the action runs. Progress is a new status, any inventory change (also tool wear, so
     * slow digging counts) or walking 2 blocks. True once nothing of that happened for limit ticks.
     */
    boolean stalled(ServerPlayer p, int step, int limit) {
        int inv = Inv.fingerprint(p);
        String st = status;
        if (Double.isNaN(wx) || p.distanceToSqr(wx, wy, wz) > 4.0 || inv != lastInv || !st.equals(lastStatus)) {
            stale = 0;
            lastInv = inv;
            lastStatus = st;
            wx = p.getX();
            wy = p.getY();
            wz = p.getZ();
            return false;
        }
        return (stale += step) >= limit;
    }

    void cleanup(Bot b, ServerPlayer p) {
        b.nav.stop(p);
    }

    void ok(String r) {
        if (result == null) result = r;
    }

    void fail(String r) {
        if (result == null) {
            failed = true;
            result = r;
        }
    }

    String describe() {
        return kind + (status.isEmpty() ? "" : " (" + status + ")");
    }

    void snapshot(ServerPlayer p) {
        if (before == null) before = Inv.summary(p);
    }

    /** What changed in the inventory since snapshot, like "+3 raw_iron, -1 bread". */
    String gained(ServerPlayer p) {
        if (before == null) return "";
        Map<String, Integer> now = Inv.summary(p);
        Map<String, Integer> diff = new LinkedHashMap<>();
        for (var e : now.entrySet()) {
            int d = e.getValue() - before.getOrDefault(e.getKey(), 0);
            if (d != 0) diff.put(e.getKey(), d);
        }
        for (var e : before.entrySet()) if (!now.containsKey(e.getKey())) diff.put(e.getKey(), -e.getValue());
        if (diff.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(" Inventory change: ");
        int n = 0;
        for (var e : diff.entrySet()) {
            if (n++ > 0) sb.append(", ");
            sb.append(e.getValue() > 0 ? "+" : "").append(e.getValue()).append(' ').append(e.getKey().replace("minecraft:", ""));
        }
        return sb.append('.').toString();
    }
}
