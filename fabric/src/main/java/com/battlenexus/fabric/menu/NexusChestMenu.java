package com.battlenexus.fabric.menu;

import com.battlenexus.fabric.BattleNexusMod;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;

/**
 * Chest menu whose slots are buttons. All item movement is blocked: clicks are routed to the
 * page's handlers and the client is resynced, so icons can never be taken out.
 */
public final class NexusChestMenu extends ChestMenu {
    private final MenuScreen screen;
    private final SimpleContainer container;

    NexusChestMenu(int id, Inventory inventory, MenuScreen screen) {
        this(id, inventory, screen, new SimpleContainer(screen.rows() * 9));
    }

    private NexusChestMenu(int id, Inventory inventory, MenuScreen screen, SimpleContainer container) {
        super(typeFor(screen.rows()), id, inventory, container, screen.rows());
        this.screen = screen;
        this.container = container;
        refresh();
    }

    /** Rebuilds the page from current data and pushes it to the client. */
    public void refresh() {
        screen.rebuild();
        for (int i = 0; i < container.getContainerSize(); i++) {
            container.setItem(i, screen.icons().getOrDefault(i, ItemStack.EMPTY).copy());
        }
        broadcastFullState();
    }

    @Override
    public void clicked(int slotId, int button, ClickType clickType, Player player) {
        // Never call super: that would move items.
        if (slotId >= 0 && slotId < container.getContainerSize()) {
            MenuScreen.ClickHandler handler = screen.handler(slotId);
            if (handler != null) {
                try {
                    handler.onClick(clickType, button);
                } catch (RuntimeException e) {
                    BattleNexusMod.LOG.error("[Battle Nexus] menu action failed", e);
                }
            }
        }
        // The page may have opened another menu; only resync if this one is still open.
        if (player.containerMenu == this) {
            refresh();
        }
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        return true;
    }

    private static MenuType<ChestMenu> typeFor(int rows) {
        return switch (rows) {
            case 1 -> MenuType.GENERIC_9x1;
            case 2 -> MenuType.GENERIC_9x2;
            case 3 -> MenuType.GENERIC_9x3;
            case 4 -> MenuType.GENERIC_9x4;
            case 5 -> MenuType.GENERIC_9x5;
            case 6 -> MenuType.GENERIC_9x6;
            default -> throw new IllegalArgumentException("rows must be 1-6");
        };
    }
}
