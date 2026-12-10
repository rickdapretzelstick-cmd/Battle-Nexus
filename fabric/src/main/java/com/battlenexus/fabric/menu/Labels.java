package com.battlenexus.fabric.menu;

import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.Verdict;
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.item.PokemonItem;
import com.cobblemon.mod.common.pokemon.Species;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Shared text and icons for Pokémon, verdicts and registrations. */
public final class Labels {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private Labels() {}

    public static Component verdict(Verdict v) {
        return switch (v.status()) {
            case LEGITIMATE -> MenuScreen.line("✔ " + method(v.method()) + " — eligible for ranked", ChatFormatting.GREEN);
            case LEGACY -> MenuScreen.line("◆ Legacy (caught before Battle Nexus) — ranked depends on format", ChatFormatting.YELLOW);
            case UNKNOWN -> MenuScreen.line("? Unknown origin — casual & private only", ChatFormatting.GOLD);
            case ADMIN_CREATED -> MenuScreen.line("✖ Command-created — private matches only", ChatFormatting.RED);
            case TAMPERED -> MenuScreen.line("✖ Tampered history — not allowed", ChatFormatting.DARK_RED);
        };
    }

    public static String method(AcquisitionMethod m) {
        if (m == null) return "Unknown";
        return switch (m) {
            case CAPTURE -> "Caught";
            case STARTER -> "Starter";
            case HATCH -> "Hatched";
            case FOSSIL -> "Revived fossil";
            case LEGACY -> "Legacy";
            case ADMIN_CREATED -> "Command-created";
            case UNKNOWN -> "Unknown";
        };
    }

    /** "cobblemon:garchomp" → "Garchomp" (uses Cobblemon's species name when available). */
    public static String speciesName(String speciesId) {
        Species s = species(speciesId);
        if (s != null) return s.getName();
        String path = speciesId.contains(":") ? speciesId.substring(speciesId.indexOf(':') + 1) : speciesId;
        return path.isEmpty() ? speciesId : Character.toUpperCase(path.charAt(0)) + path.substring(1);
    }

    public static Species species(String speciesId) {
        ResourceLocation id = ResourceLocation.tryParse(speciesId);
        return id == null ? null : PokemonSpecies.getByIdentifier(id);
    }

    /** A Cobblemon Pokémon model icon for the profile, or paper if the species is unknown here. */
    public static ItemStack pokemonIcon(BattleProfile p) {
        Species s = species(p.species());
        return s == null ? new ItemStack(Items.PAPER) : PokemonItem.from(s, p.aspects().toArray(String[]::new), 1);
    }

    public static List<Component> profileLines(BattleProfile p) {
        List<Component> lines = new ArrayList<>();
        lines.add(MenuScreen.line("Lv. " + p.level() + "  ·  " + pretty(p.nature()) + "  ·  " + pretty(p.ability()), ChatFormatting.GRAY));
        lines.add(MenuScreen.line("Moves: " + String.join(", ", p.moves().stream().map(Labels::pretty).toList()), ChatFormatting.GRAY));
        lines.add(MenuScreen.line("Item: " + (p.heldItem() == null ? "none" : pretty(p.heldItem())), ChatFormatting.GRAY));
        lines.add(MenuScreen.line("IVs " + p.ivs().canonical().replace(",", "/") + "  EVs " + p.evs().canonical().replace(",", "/"), ChatFormatting.DARK_GRAY));
        return lines;
    }

    public static List<Component> registrationLines(Registration r) {
        List<Component> lines = new ArrayList<>(profileLines(r.snapshot().profile()));
        lines.add(Component.empty());
        lines.add(verdict(r.verdict()));
        lines.add(MenuScreen.line("From: " + r.snapshot().origin().displayName()
                + " (" + r.snapshot().origin().type().name().toLowerCase(Locale.ROOT) + ")", ChatFormatting.DARK_AQUA));
        lines.add(MenuScreen.line("Registered " + DATE.format(r.registeredAt()), ChatFormatting.DARK_GRAY));
        return lines;
    }

    /** "cobblemon:life_orb" / "roughskin" → "Life Orb" / "Roughskin". */
    public static String pretty(String id) {
        String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        StringBuilder sb = new StringBuilder();
        for (String part : path.split("_")) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }
}
