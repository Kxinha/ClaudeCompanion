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
        /** Breaking it would drop the bot: it stands on it and below is lava or more than 3 blocks of air. */
        private boolean underFeetOverDrop(ServerPlayer p, ServerLevel lvl) {
            if (pos.getY() != (int) Math.floor(p.getY() - 0.01)) return false;
            if (!p.getBoundingBox().deflate(0.001).move(0, -0.5, 0).intersects(new net.minecraft.world.phys.AABB(pos))) return false;
            BlockPos.MutableBlockPos c = pos.mutable();
            for (int i = 0; i < 4; i++) {
                c.move(0, -1, 0);
                BlockState b = lvl.getBlockState(c);
                if (b.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) return true;
                if (!b.getCollisionShape(lvl, c).isEmpty() || b.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) return false;
            }
            return true;
        }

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
            if (!started && underFeetOverDrop(p, lvl)) {
                why.append("that block holds me up over a deep drop or lava");
                return -1;
            }
            started = true;
            holdTool(p, s);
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

        /**
         * The best tool for the block, every tick: a fight in between puts the sword in the hand, and digging on with
         * it is slow and wears it down. With no fitting tool it digs with something that does not wear.
         */
        private static void holdTool(ServerPlayer p, BlockState s) {
            var inv = p.getInventory();
            int best = Inv.bestTool(p, s);
            if (best >= 0) {
                if (best != inv.selected) Inv.select(p, best);
                return;
            }
            if (!inv.getItem(inv.selected).isDamageableItem()) return;
            for (int i = 0; i < 9; i++) {
                if (!inv.getItem(i).isDamageableItem()) {
                    inv.selected = i;
                    return;
                }
            }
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
        return useOn(p, target, face, sneak, null);
    }

    /** Same, turned to the given compass direction while clicking, which is how stairs and doors get their facing. */
    static InteractionResult useOn(ServerPlayer p, BlockPos target, Direction face, boolean sneak, Direction turn) {
        Vec3 hit = Vec3.atCenterOf(target).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
        lookAt(p, hit);
        if (turn != null) setRot(p, turn.toYRot(), p.getXRot());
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
        return place(p, pos, null, false);
    }

    /**
     * Places the held block, facing turn (stairs climb that way) when not null. Upright clicks the block below when
     * there is one, so logs stand like posts instead of lying on their side.
     */
    static String place(ServerPlayer p, BlockPos pos, Direction turn, boolean upright) {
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
        if (upright) {
            BlockPos n = pos.below();
            BlockState ns = lvl.getBlockState(n);
            if (!ns.canBeReplaced() && !ns.getCollisionShape(lvl, n).isEmpty()) {
                support = n;
                bestFace = Direction.UP;
            }
        }
        ItemStack before = p.getMainHandItem().copy();
        InteractionResult r = useOn(p, support, bestFace, true, turn);
        if (lvl.getBlockState(pos).canBeReplaced()) {
            com.kxinha.claudecompanion.ClaudeCompanion.LOG.info("place {} failed: clicked {} {} face {} holding {} -> {}", pos, support, Inv.id(lvl.getBlockState(support).getBlock()), bestFace, before, r);
            return "placing failed (" + r + ")" + (before.isEmpty() ? ", my hand is empty" : "");
        }
        return null;
    }
}
