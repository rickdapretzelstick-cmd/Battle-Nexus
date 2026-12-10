package com.battlenexus.fabric.menu;

import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Unit;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A server-side menu page shown in a vanilla chest screen, so players need no client mod
 * for it. Subclasses fill slots with icons and click handlers in {@link #build()}.
 */
public abstract class MenuScreen {
    @FunctionalInterface
    public interface ClickHandler {
        void onClick(ClickType type, int button);
    }

    protected final ServerPlayer player;
    private final Map<Integer, ItemStack> icons = new HashMap<>();
    private final Map<Integer, ClickHandler> handlers = new HashMap<>();

    protected MenuScreen(ServerPlayer player) {
        this.player = player;
    }

    public abstract Component title();

    /** Number of chest rows, 1–6. */
    public abstract int rows();

    /** Fills icons and handlers. Called on open and on every {@link NexusChestMenu#refresh()}. */
    protected abstract void build();

    public final void open() {
        player.openMenu(new SimpleMenuProvider((id, inv, p) -> new NexusChestMenu(id, inv, this), title()));
    }

    final void rebuild() {
        icons.clear();
        handlers.clear();
        build();
    }

    final Map<Integer, ItemStack> icons() { return icons; }

    final ClickHandler handler(int slot) { return handlers.get(slot); }

    protected final void set(int slot, ItemStack icon, ClickHandler handler) {
        icons.put(slot, icon);
        if (handler != null) handlers.put(slot, handler);
    }

    protected final void set(int slot, ItemStack icon) {
        set(slot, icon, null);
    }

    // ---- icon helpers ----

    /** Names an item and sets its tooltip lines, with vanilla italics removed. */
    public static ItemStack icon(ItemStack stack, Component name, List<Component> lore) {
        stack.set(DataComponents.CUSTOM_NAME, plain(name));
        List<Component> lines = new ArrayList<>();
        for (Component c : lore) lines.add(plain(c));
        stack.set(DataComponents.LORE, new ItemLore(lines));
        // Icons are buttons, not gear: hide "When in Main Hand: 8 Attack Damage" and similar extras.
        stack.set(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY.withTooltip(false));
        stack.set(DataComponents.HIDE_ADDITIONAL_TOOLTIP, Unit.INSTANCE);
        return stack;
    }

    public static Component line(String text, ChatFormatting... formats) {
        return Component.literal(text).withStyle(formats);
    }

    private static Component plain(Component c) {
        return c.copy().withStyle(s -> s.withItalic(false));
    }

    protected final void message(Component text) {
        player.sendSystemMessage(text);
    }
}
