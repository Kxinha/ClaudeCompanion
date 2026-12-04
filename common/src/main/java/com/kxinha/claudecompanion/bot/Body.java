package com.kxinha.claudecompanion.bot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Low level body control: looking, digging one block, clicking blocks. All on the server thread. */
final class Body {
    private Body() {}

    static void lookAt(ServerPlayer p, Vec3 t) {
        Vec3 eye = p.getEyePosition();
        double dx = t.x - eye.x, dy = t.y - eye.y, dz = t.z - eye.z;
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        setRot(p, yaw, pitch);
    }

    static void lookAt(ServerPlayer p, Entity e) {
        lookAt(p, new Vec3(e.getX(), e.getY() + e.getBbHeight() * 0.8, e.getZ()));
    }

    static void face(ServerPlayer p, double x, double z) {
        float yaw = (float) (Math.toDegrees(Math.atan2(z - p.getZ(), x - p.getX())) - 90.0);
        setRot(p, yaw, 10f);
    }

    static void setRot(ServerPlayer p, float yaw, float pitch) {
        p.setYRot(yaw);
        p.setXRot(Math.max(-90f, Math.min(90f, pitch)));
        p.setYHeadRot(yaw);
        p.yBodyRot = yaw;
    }

    static double eyeDist(ServerPlayer p, BlockPos b) {
        return p.getEyePosition().distanceTo(Vec3.atCenterOf(b));
    }

    /** Breaks one block over time like a player holding the mouse button. */
    static final class Digger {
        final BlockPos pos;
        private float progress;
        private int ticks;
        private boolean started;

        Digger(BlockPos pos) {
            this.pos = pos;
        }

        /** 1 done, 0 working, -1 failed. */
        int tick(ServerPlayer p, StringBuilder why) {
            ServerLevel lvl = p.serverLevel();
            BlockState s = lvl.getBlockState(pos);
            if (s.isAir() || s.getCollisionShape(lvl, pos).isEmpty() && !s.getFluidState().isEmpty()) return 1;
            if (s.getDestroySpeed(lvl, pos) < 0) {
                why.append("that block cannot be broken");
                return -1;
            }
            if (eyeDist(p, pos) > 5.5) {
                why.append("block out of reach");
                return -1;
            }
            if (!started) {
                started = true;
                Inv.select(p, Inv.bestTool(p, s));
            }
            lookAt(p, Vec3.atCenterOf(pos));
            p.zza = 0;
            p.xxa = 0;
            progress += s.getDestroyProgress(p, lvl, pos);
            if (ticks++ % 4 == 0) p.swing(InteractionHand.MAIN_HAND, true);
            if (progress >= 1.0f) {
                lvl.destroyBlockProgress(p.getId(), pos, -1);
                boolean ok = p.gameMode.destroyBlock(pos);
                if (!ok && !lvl.getBlockState(pos).isAir()) {
                    why.append("could not break ").append(Inv.id(s.getBlock())).append(" (protected or not allowed)");
                    return -1;
                }
                remember(p, s);
                return 1;
            }
            lvl.destroyBlockProgress(p.getId(), pos, (int) (progress * 10f));
            if (ticks > 20 * 60) {
                why.append("breaking took too long");
                lvl.destroyBlockProgress(p.getId(), pos, -1);
                return -1;
            }
            return 0;
        }

        /** Ground it digs out is remembered so fill_holes can put it back later. Trees and plants are not holes. */
        private void remember(ServerPlayer p, BlockState s) {
            if (s.is(net.minecraft.tags.BlockTags.LOGS) || s.is(net.minecraft.tags.BlockTags.LEAVES) || s.getCollisionShape(p.serverLevel(), pos).isEmpty()) return;
            if (!new World(p.serverLevel()).natural(s)) return;
            BotManager m = BotManager.get();
            Bot b = m == null ? null : m.byPlayer(p.getUUID());
            if (b == null) return;
            b.dug.remove(pos.asLong());
            b.dug.add(pos.asLong());
            if (b.dug.size() > 4000) b.dug.remove(b.dug.iterator().next());
        }

        void cancel(ServerPlayer p) {
            if (started) p.serverLevel().destroyBlockProgress(p.getId(), pos, -1);
        }
    }

    /** Right clicks a block face, optionally sneaking so the held block is placed instead of opening the target. */
    static InteractionResult useOn(ServerPlayer p, BlockPos target, Direction face, boolean sneak) {
        Vec3 hit = Vec3.atCenterOf(target).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
        lookAt(p, hit);
        boolean was = p.isShiftKeyDown();
        p.setShiftKeyDown(sneak);
        try {
            ItemStack held = p.getMainHandItem();
            InteractionResult r = p.gameMode.useItemOn(p, p.serverLevel(), held, InteractionHand.MAIN_HAND,
                    new BlockHitResult(hit, face, target, false));
            p.swing(InteractionHand.MAIN_HAND, true);
            return r;
        } finally {
            p.setShiftKeyDown(was);
        }
    }

    /** The face of the block that points most towards the bot's eyes. */
    static Direction faceToward(ServerPlayer p, BlockPos b) {
        Vec3 d = p.getEyePosition().subtract(Vec3.atCenterOf(b));
        return Direction.getNearest(d.x, d.y, d.z);
    }

    /** Places the held block at pos by clicking a solid neighbour. Returns an error or null. */
    static String place(ServerPlayer p, BlockPos pos) {
        ServerLevel lvl = p.serverLevel();
        if (!lvl.getBlockState(pos).canBeReplaced()) return "something is already there";
        if (p.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(pos))) return "I am standing there";
        Direction bestFace = null;
        BlockPos support = null;
        double bestDot = -2;
        Vec3 look = p.getEyePosition().subtract(Vec3.atCenterOf(pos)).normalize();
        for (Direction d : Direction.values()) {
            BlockPos n = pos.relative(d);
            BlockState ns = lvl.getBlockState(n);
            if (ns.canBeReplaced() || ns.getCollisionShape(lvl, n).isEmpty()) continue;
            // The face we click is on the neighbour, pointing back at pos
            double dot = -(d.getStepX() * look.x + d.getStepY() * look.y + d.getStepZ() * look.z);
            if (dot > bestDot) {
                bestDot = dot;
                bestFace = d.getOpposite();
                support = n;
            }
        }
        if (support == null) return "nothing solid next to it to place against";
        ItemStack before = p.getMainHandItem().copy();
        InteractionResult r = useOn(p, support, bestFace, true);
        if (lvl.getBlockState(pos).canBeReplaced()) {
            return "placing failed (" + r + ")" + (before.isEmpty() ? ", my hand is empty" : "");
        }
        return null;
    }
}
