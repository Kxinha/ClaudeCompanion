package com.kxinha.claudecompanion.bot;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Any block screen of any mod, through the real server side menu: the same slot clicks and buttons a player's client
 * sends, so every rule of the mod (what a slot accepts, recipes, progress) applies.
 */
final class Screens {
    private Screens() {}

    static AbstractContainerMenu open(ServerPlayer p) {
        AbstractContainerMenu m = p.containerMenu;
        return m == null || m == p.inventoryMenu || m instanceof InventoryMenu ? null : m;
    }

    static boolean playerSlot(ServerPlayer p, Slot s) {
        return s.container instanceof Inventory inv && inv.player == p;
    }

    static String menuName(AbstractContainerMenu m) {
        String type = "";
        try {
            var key = BuiltInRegistries.MENU.getKey(m.getType());
            if (key != null) type = key.toString();
        } catch (RuntimeException e) {
            // menus without a type
        }
        return (type.isEmpty() ? "" : type + " ") + "(" + m.getClass().getSimpleName() + ")";
    }

    /** The menu's synced numbers (progress, temperature, fuel...), found by type since the field names are obfuscated. */
    static List<Integer> data(AbstractContainerMenu m) {
        List<Integer> out = new ArrayList<>();
        for (Field f : AbstractContainerMenu.class.getDeclaredFields()) {
            if (!List.class.isAssignableFrom(f.getType())) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(m);
                if (!(v instanceof List<?> l) || l.isEmpty() || !(l.get(0) instanceof DataSlot)) continue;
                for (Object o : l) out.add(((DataSlot) o).get());
            } catch (ReflectiveOperationException | RuntimeException e) {
                // not this one
            }
        }
        return out;
    }

    static String describe(ServerPlayer p, AbstractContainerMenu m) {
        StringBuilder sb = new StringBuilder("Open screen: ").append(menuName(m)).append(". Its slots (index: content):");
        int firstInv = -1, lastInv = -1, shown = 0;
        for (Slot s : m.slots) {
            if (playerSlot(p, s)) {
                if (firstInv < 0) firstInv = s.index;
                lastInv = s.index;
                continue;
            }
            if (shown++ > 80) {
                sb.append(" ...");
                break;
            }
            ItemStack st = s.getItem();
            sb.append("\n  ").append(s.index).append(": ").append(slotText(s));
            if (!st.isEmpty() && !s.mayPickup(p)) sb.append(" (locked)");
        }
        if (firstInv >= 0) {
            sb.append("\nYour own inventory is slots ").append(firstInv).append(" to ").append(lastInv).append(" of this screen. Items with contents or heat there:");
            int n = 0;
            for (Slot s : m.slots) {
                if (!playerSlot(p, s) || s.getItem().isEmpty() || Tfc.itemInfo(s.getItem()).isEmpty()) continue;
                sb.append(n++ == 0 ? " " : ", ").append(s.index).append(": ").append(slotText(s));
            }
            if (n == 0) sb.append(" none");
        }
        if (!m.getCarried().isEmpty()) sb.append("\nOn the cursor: ").append(m.getCarried().getCount()).append(' ').append(Inv.id(m.getCarried().getItem())).append(Tfc.itemInfo(m.getCarried()));
        List<Integer> d = data(m);
        if (!d.isEmpty()) sb.append("\nScreen values (progress, heat, fuel and so on, in the mod's own units): ").append(d);
        if (buttonHandler(m) != null) sb.append("\nThis screen has buttons (screen action button with an id).");
        return sb.toString();
    }

    private static Method buttonHandler(AbstractContainerMenu m) {
        for (Method x : m.getClass().getMethods()) {
            if (x.getName().equals("onButtonPress") && x.getParameterCount() == 2 && x.getParameterTypes()[0] == int.class) return x;
        }
        return null;
    }

    static void click(ServerPlayer p, AbstractContainerMenu m, int slot, int button, ClickType type) {
        m.clicked(slot, button, type, p);
        // Some mods (FastWorkbench) only work out a crafting result when told the grid changed.
        if (slot >= 0 && slot < m.slots.size() && !playerSlot(p, m.slots.get(slot))) m.slotsChanged(m.slots.get(slot).container);
        BotCompat.fillCraftResult(p, m);
        m.broadcastChanges();
    }

    /** Puts count matching items from the bot's inventory into one slot of the screen, with real cursor clicks. */
    static String put(ServerPlayer p, AbstractContainerMenu m, int target, Predicate<ItemStack> what, int count) {
        return put(p, m, target, what, count, what);
    }

    /** landed tells what counts as ours once in the slot, for items that change right away (a mold starts filling). */
    static String put(ServerPlayer p, AbstractContainerMenu m, int target, Predicate<ItemStack> what, int count, Predicate<ItemStack> landed) {
        if (target < 0 || target >= m.slots.size()) return "Failed: no slot " + target + " on this screen (0 to " + (m.slots.size() - 1) + ")";
        Slot dst = m.slots.get(target);
        int moved = 0;
        String name = null;
        while (moved < count) {
            Slot src = null;
            for (Slot s : m.slots) {
                if (playerSlot(p, s) && s.index != target && !s.getItem().isEmpty() && what.test(s.getItem())) {
                    src = s;
                    break;
                }
            }
            if (src == null) break;
            name = Inv.id(src.getItem().getItem());
            int before = dst.getItem().getCount();
            boolean wasEmpty = dst.getItem().isEmpty();
            click(p, m, src.index, 0, ClickType.PICKUP);
            int want = count - moved;
            if (m.getCarried().getCount() <= want) click(p, m, target, 0, ClickType.PICKUP);
            else for (int i = 0; i < want && !m.getCarried().isEmpty(); i++) click(p, m, target, 1, ClickType.PICKUP);
            int now = dst.getItem().getCount();
            int got = wasEmpty ? now : now - before;
            if (!dst.getItem().isEmpty() && !landed.test(dst.getItem())) got = 0; // swapped with something else
            if (!m.getCarried().isEmpty()) click(p, m, src.index, 0, ClickType.PICKUP);
            if (!m.getCarried().isEmpty()) Inv.give(p, m.getCarried().copy());
            m.setCarried(ItemStack.EMPTY);
            if (got <= 0) break;
            moved += got;
        }
        if (moved == 0) return name == null ? "Failed: I have nothing like that to put in" : "Failed: slot " + target + " does not take " + name + " (full or not allowed)";
        return "Put " + moved + " " + name + " into slot " + target + ". Now: " + slotText(dst);
    }

    static String take(ServerPlayer p, AbstractContainerMenu m, int slot) {
        if (slot < 0 || slot >= m.slots.size()) return "Failed: no slot " + slot;
        Slot s = m.slots.get(slot);
        if (s.getItem().isEmpty()) return "Failed: slot " + slot + " is empty";
        String what = s.getItem().getCount() + " " + Inv.id(s.getItem().getItem());
        int before = Inv.count(p, x -> true);
        click(p, m, slot, 0, ClickType.QUICK_MOVE);
        if (Inv.count(p, x -> true) == before && !s.getItem().isEmpty() && s.mayPickup(p)) {
            click(p, m, slot, 0, ClickType.PICKUP);
            if (!m.getCarried().isEmpty()) {
                Inv.give(p, m.getCarried().copy());
                m.setCarried(ItemStack.EMPTY);
            }
        }
        int got = Inv.count(p, x -> true) - before;
        return got > 0 ? "Took " + got + " of " + what + " from slot " + slot + ". Slot now: " + slotText(s) : "Failed: could not take from slot " + slot + " (locked or my inventory is full)";
    }

    static String button(ServerPlayer p, AbstractContainerMenu m, int id) {
        boolean vanilla = m.clickMenuButton(p, id);
        Method h = buttonHandler(m);
        if (!vanilla && h != null) {
            try {
                h.invoke(m, id, (CompoundTag) null);
                m.broadcastChanges();
                return "Pressed button " + id + ".";
            } catch (ReflectiveOperationException | RuntimeException e) {
                return "Failed: button " + id + " threw " + e;
            }
        }
        m.broadcastChanges();
        return vanilla ? "Pressed button " + id + "." : "Failed: this screen has no button " + id;
    }

    static String slotText(Slot s) {
        return s.getItem().isEmpty() ? "empty" : s.getItem().getCount() + " " + Inv.id(s.getItem().getItem()) + Tfc.itemInfo(s.getItem());
    }

    /** Right clicks a held item in the air (TFC vessels, bags, molten vessel casting) and describes the screen it opens. */
    static Object openItem(ServerPlayer p, Predicate<ItemStack> item) {
        if (open(p) != null) p.closeContainer();
        if (!Inv.hold(p, item)) return "Failed: I do not have that item";
        ItemStack held = p.getMainHandItem();
        String name = Inv.id(held.getItem()) + Tfc.itemInfo(held);
        p.gameMode.useItem(p, p.serverLevel(), held, net.minecraft.world.InteractionHand.MAIN_HAND);
        AbstractContainerMenu m = open(p);
        if (m == null) return "Failed: using " + name + " opened no screen" + (p.isUsingItem() ? " (it started being used instead, like food or a bow)" : name.contains("olid") ? ". Solid metal in a TFC vessel or mold has to be melted again first (pit kiln or forge)" : "");
        return describe(p, m) + "\nUse screen with action put, take, click or button, and close when done.";
    }

    /** Walks to a block, right clicks it (empty hand unless an item is given) and describes the screen it opens. */
    static final class Open extends Actions.AtBlock {
        private final Predicate<ItemStack> item;
        private int wait = -1;

        Open(BlockPos pos, Predicate<ItemStack> item) {
            super("screen", pos);
            this.item = item;
        }

        @Override
        void act(Bot b, ServerPlayer p) {
            if (wait < 0) {
                if (open(p) != null) p.closeContainer();
                if (!Inv.hold(p, item == null ? ItemStack::isEmpty : item)) {
                    fail(item == null ? "no free hand slot" : "I do not have that item");
                    return;
                }
                Body.lookAt(p, Vec3.atCenterOf(pos));
                Body.useOn(p, pos, Body.faceToward(p, pos), false);
                wait = 0;
            }
            AbstractContainerMenu m = open(p);
            if (m != null) {
                ok(Screens.describe(p, m) + "\nUse screen with action put, take, click or button, and close when done.");
                return;
            }
            if (++wait > 10) fail("right clicking " + Inv.id(p.serverLevel().getBlockState(pos).getBlock()) + " at " + Actions.fmt(pos) + " opened no screen");
        }
    }

    static Map<String, String> clickTypes() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("pickup", "PICKUP");
        m.put("quick_move", "QUICK_MOVE");
        m.put("shift", "QUICK_MOVE");
        m.put("swap", "SWAP");
        m.put("throw", "THROW");
        m.put("pickup_all", "PICKUP_ALL");
        return m;
    }
}
