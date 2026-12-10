package com.battlenexus.fabric.practice;

import com.cobblemon.mod.common.api.battles.model.ai.BattleAI;
import com.cobblemon.mod.common.api.moves.MoveTemplate;
import com.cobblemon.mod.common.api.moves.Moves;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.api.pokemon.stats.Stat;
import com.cobblemon.mod.common.api.pokemon.stats.Stats;
import com.cobblemon.mod.common.battles.ai.RandomBattleAI;
import com.cobblemon.mod.common.battles.ai.StrongBattleAI;
import com.cobblemon.mod.common.pokemon.Pokemon;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Premade AI opponents for practice battles: four difficulties, three trainers each.
 *
 * Difficulty sets the battle AI (Cobblemon's own: random moves for Rookie, {@link StrongBattleAI}
 * at rising skill above it), the team size, investment (IVs/EVs) and held items. Levels follow the
 * chosen format's level rule like any Nexus battle; "any level" uses each difficulty's own level.
 */
public final class PracticeTeams {
    private PracticeTeams() {}

    public enum Difficulty {
        ROOKIE("Rookie", "Random moves, three unevolved Pokémon.", -1, 30, -1, 0),
        ACE("Ace Trainer", "Thinks about its moves. Four evolved Pokémon.", 2, 50, 20, 85),
        LEADER("Gym Leader", "Plays well and switches. Six trained Pokémon with items.", 4, 75, 31, -1),
        CHAMPION("Champion", "Cobblemon's strongest AI. Competitive teams.", 5, 100, 31, -1);

        public final String display;
        public final String blurb;
        /** {@link StrongBattleAI} skill 0–5, or -1 for random moves. */
        public final int skill;
        /** Level when the format keeps levels as they are. */
        public final int level;
        /** IVs for every stat, or -1 to leave Cobblemon's random IVs. */
        public final int ivs;
        /** EVs for every stat, or -1 to use each set's own spread. */
        public final int evs;

        Difficulty(String display, String blurb, int skill, int level, int ivs, int evs) {
            this.display = display;
            this.blurb = blurb;
            this.skill = skill;
            this.level = level;
            this.ivs = ivs;
            this.evs = evs;
        }

        public BattleAI ai() {
            return skill < 0 ? new RandomBattleAI() : new StrongBattleAI(skill);
        }
    }

    /**
     * One Pokémon: Cobblemon properties (species, nature, ability), held item id or null, four moves
     * (Showdown ids) and an EV spread HP/Atk/Def/SpA/SpD/Spe (used when the difficulty has no fixed EVs).
     */
    public record Mon(String props, String item, List<String> moves, int[] evs) {
        public String species() {
            return props.split(" ")[0];
        }
    }

    public record Trainer(String id, String name, Difficulty difficulty, List<Mon> team) {}

    private static final int[] NONE = {0, 0, 0, 0, 0, 0};
    private static final int[] PHYS = {4, 252, 0, 0, 0, 252};
    private static final int[] SPEC = {4, 0, 0, 252, 0, 252};
    private static final int[] BULK = {252, 0, 128, 0, 128, 0};
    private static final int[] TANKY_PHYS = {252, 252, 0, 0, 4, 0};

    private static Mon mon(String props, String item, int[] evs, String... moves) {
        return new Mon(props, item, List.of(moves), evs);
    }

    public static final List<Trainer> TRAINERS = List.of(
            // ---- Rookie: random moves, three unevolved Pokémon, no items
            new Trainer("rookie_pip", "Youngster Pip", Difficulty.ROOKIE, List.of(
                    mon("pikachu", null, NONE, "thunderbolt", "quickattack", "irontail", "thunderwave"),
                    mon("eevee", null, NONE, "quickattack", "bite", "swift", "sandattack"),
                    mon("bulbasaur", null, NONE, "vinewhip", "razorleaf", "poisonpowder", "tackle"))),
            new Trainer("rookie_rowan", "Camper Rowan", Difficulty.ROOKIE, List.of(
                    mon("growlithe", null, NONE, "ember", "bite", "flamewheel", "roar"),
                    mon("machop", null, NONE, "karatechop", "lowkick", "leer", "focusenergy"),
                    mon("geodude", null, NONE, "rockthrow", "tackle", "defensecurl", "magnitude"))),
            new Trainer("rookie_mae", "Picnicker Mae", Difficulty.ROOKIE, List.of(
                    mon("oddish", null, NONE, "absorb", "acid", "sleeppowder", "poisonpowder"),
                    mon("psyduck", null, NONE, "watergun", "confusion", "scratch", "disable"),
                    mon("clefairy", null, NONE, "pound", "sing", "doubleslap", "metronome"))),

            // ---- Ace Trainer: skill 2, four evolved Pokémon, a few items
            new Trainer("ace_lena", "Ace Trainer Lena", Difficulty.ACE, List.of(
                    mon("arcanine nature=adamant", null, NONE, "flareblitz", "extremespeed", "wildcharge", "crunch"),
                    mon("starmie nature=timid", null, NONE, "surf", "psychic", "thunderbolt", "recover"),
                    mon("jolteon nature=timid", null, NONE, "thunderbolt", "shadowball", "voltswitch", "thunderwave"),
                    mon("venusaur nature=modest", "cobblemon:leftovers", NONE, "gigadrain", "sludgebomb", "sleeppowder", "synthesis"))),
            new Trainer("ace_brick", "Ace Trainer Brick", Difficulty.ACE, List.of(
                    mon("machamp nature=adamant", null, NONE, "crosschop", "knockoff", "stoneedge", "bulletpunch"),
                    mon("golem nature=adamant", null, NONE, "earthquake", "stoneedge", "explosion", "rockpolish"),
                    mon("gyarados nature=adamant ability=intimidate", "cobblemon:leftovers", NONE, "waterfall", "dragondance", "icefang", "earthquake"),
                    mon("alakazam nature=timid", null, NONE, "psychic", "shadowball", "focusblast", "calmmind"))),
            new Trainer("ace_iris", "Ace Trainer Iris", Difficulty.ACE, List.of(
                    mon("lucario nature=timid", null, NONE, "aurasphere", "flashcannon", "darkpulse", "nastyplot"),
                    mon("roserade nature=timid", null, NONE, "gigadrain", "sludgebomb", "shadowball", "spikes"),
                    mon("togekiss nature=calm ability=serenegrace", "cobblemon:leftovers", NONE, "airslash", "dazzlinggleam", "roost", "thunderwave"),
                    mon("flygon nature=jolly", null, NONE, "earthquake", "dragonclaw", "uturn", "fireblast"))),

            // ---- Gym Leader: skill 4, six trained Pokémon with items
            new Trainer("leader_cinder", "Leader Cinder (Fire)", Difficulty.LEADER, List.of(
                    mon("charizard nature=timid", "cobblemon:life_orb", SPEC, "flamethrower", "airslash", "focusblast", "roost"),
                    mon("arcanine nature=adamant ability=intimidate", "cobblemon:leftovers", PHYS, "flareblitz", "extremespeed", "wildcharge", "closecombat"),
                    mon("volcarona nature=timid", "cobblemon:lum_berry", SPEC, "quiverdance", "fierydance", "bugbuzz", "gigadrain"),
                    mon("chandelure nature=timid", "cobblemon:choice_scarf", SPEC, "shadowball", "flamethrower", "energyball", "trick"),
                    mon("ninetales nature=timid", "cobblemon:sitrus_berry", SPEC, "nastyplot", "flamethrower", "solarbeam", "willowisp"),
                    mon("magmortar nature=modest", "cobblemon:life_orb", SPEC, "fireblast", "thunderbolt", "focusblast", "psychic"))),
            new Trainer("leader_tide", "Leader Tide (Water)", Difficulty.LEADER, List.of(
                    mon("gyarados nature=jolly ability=intimidate", "cobblemon:leftovers", PHYS, "waterfall", "dragondance", "earthquake", "icefang"),
                    mon("swampert nature=relaxed", "cobblemon:leftovers", BULK, "earthquake", "waterfall", "stealthrock", "icebeam"),
                    mon("starmie nature=timid", "cobblemon:life_orb", SPEC, "hydropump", "psychic", "icebeam", "rapidspin"),
                    mon("milotic nature=bold", "cobblemon:leftovers", BULK, "scald", "icebeam", "recover", "haze"),
                    mon("kingdra nature=modest", "cobblemon:life_orb", SPEC, "dracometeor", "surf", "icebeam", "raindance"),
                    mon("ludicolo nature=modest", "cobblemon:sitrus_berry", SPEC, "raindance", "hydropump", "gigadrain", "icebeam"))),
            new Trainer("leader_ferrum", "Leader Ferrum (Steel)", Difficulty.LEADER, List.of(
                    mon("metagross nature=adamant ability=clearbody", "cobblemon:lum_berry", TANKY_PHYS, "meteormash", "zenheadbutt", "earthquake", "bulletpunch"),
                    mon("scizor nature=adamant ability=technician", "cobblemon:life_orb", TANKY_PHYS, "bulletpunch", "uturn", "swordsdance", "knockoff"),
                    mon("excadrill nature=jolly", "cobblemon:focus_sash", PHYS, "earthquake", "ironhead", "rapidspin", "swordsdance"),
                    mon("skarmory nature=impish", "cobblemon:leftovers", BULK, "bravebird", "roost", "spikes", "whirlwind"),
                    mon("lucario nature=adamant", "cobblemon:life_orb", PHYS, "closecombat", "extremespeed", "swordsdance", "meteormash"),
                    mon("magnezone nature=modest", "cobblemon:leftovers", SPEC, "thunderbolt", "flashcannon", "voltswitch", "thunderwave"))),

            // ---- Champion: skill 5, competitive teams
            new Trainer("champion_aurelia", "Champion Aurelia", Difficulty.CHAMPION, List.of(
                    mon("garchomp nature=jolly ability=roughskin", "cobblemon:life_orb", PHYS, "swordsdance", "earthquake", "dragonclaw", "stoneedge"),
                    mon("metagross nature=adamant ability=clearbody", "cobblemon:lum_berry", TANKY_PHYS, "meteormash", "zenheadbutt", "earthquake", "bulletpunch"),
                    mon("tyranitar nature=adamant", "cobblemon:leftovers", TANKY_PHYS, "stoneedge", "crunch", "earthquake", "dragondance"),
                    mon("salamence nature=naive", "cobblemon:life_orb", PHYS, "dragondance", "outrage", "earthquake", "fireblast"),
                    mon("gengar nature=timid", "cobblemon:focus_sash", SPEC, "shadowball", "sludgebomb", "focusblast", "nastyplot"),
                    mon("togekiss nature=calm ability=serenegrace", "cobblemon:leftovers", BULK, "airslash", "dazzlinggleam", "nastyplot", "roost"))),
            new Trainer("champion_kael", "Champion Kael", Difficulty.CHAMPION, List.of(
                    mon("dragonite nature=adamant ability=multiscale", "cobblemon:lum_berry", PHYS, "dragondance", "extremespeed", "earthquake", "firepunch"),
                    mon("volcarona nature=timid", "cobblemon:leftovers", SPEC, "quiverdance", "fierydance", "bugbuzz", "gigadrain"),
                    mon("ferrothorn nature=relaxed", "cobblemon:leftovers", BULK, "stealthrock", "leechseed", "powerwhip", "gyroball"),
                    mon("toxapex nature=bold", "cobblemon:leftovers", BULK, "scald", "toxic", "recover", "haze"),
                    mon("azumarill nature=adamant ability=hugepower", "cobblemon:sitrus_berry", TANKY_PHYS, "aquajet", "playrough", "bellydrum", "knockoff"),
                    mon("weavile nature=jolly", "cobblemon:life_orb", PHYS, "iciclecrash", "knockoff", "iceshard", "lowkick"))),
            new Trainer("champion_nyx", "Champion Nyx", Difficulty.CHAMPION, List.of(
                    mon("hydreigon nature=timid", "cobblemon:choice_scarf", SPEC, "dracometeor", "darkpulse", "flamethrower", "uturn"),
                    mon("excadrill nature=jolly", "cobblemon:focus_sash", PHYS, "earthquake", "ironhead", "rapidspin", "swordsdance"),
                    mon("mimikyu nature=jolly", "cobblemon:life_orb", PHYS, "swordsdance", "shadowclaw", "playrough", "shadowsneak"),
                    mon("scizor nature=adamant ability=technician", "cobblemon:life_orb", TANKY_PHYS, "bulletpunch", "uturn", "swordsdance", "knockoff"),
                    mon("gastrodon nature=bold", "cobblemon:leftovers", BULK, "scald", "earthquake", "recover", "icebeam"),
                    mon("bisharp nature=adamant", "cobblemon:focus_sash", PHYS, "suckerpunch", "ironhead", "knockoff", "swordsdance"))));

    public static Trainer byId(String id) {
        for (Trainer t : TRAINERS) if (t.id().equals(id)) return t;
        return null;
    }

    public static List<Trainer> of(Difficulty d) {
        return TRAINERS.stream().filter(t -> t.difficulty() == d).toList();
    }

    private static final List<Stat> STAT_ORDER = List.of(Stats.HP, Stats.ATTACK, Stats.DEFENCE, Stats.SPECIAL_ATTACK, Stats.SPECIAL_DEFENCE, Stats.SPEED);

    /** Builds a fresh, healed copy of the trainer's team. Problems (unknown move or item) are added to {@code problems}. */
    public static List<Pokemon> build(Trainer t, List<String> problems) {
        Difficulty d = t.difficulty();
        List<Pokemon> out = new ArrayList<>();
        for (Mon m : t.team()) {
            Pokemon p = PokemonProperties.Companion.parse(m.props() + " level=" + d.level).create();
            p.getMoveSet().clear();
            int slot = 0;
            for (String move : m.moves()) {
                MoveTemplate template = Moves.INSTANCE.getByName(move.toLowerCase(Locale.ROOT));
                if (template == null) {
                    problems.add(t.name() + "'s " + m.species() + ": unknown move " + move);
                    continue;
                }
                p.getMoveSet().setMove(slot++, template.create());
            }
            for (int i = 0; i < STAT_ORDER.size(); i++) {
                if (d.ivs >= 0) p.setIV(STAT_ORDER.get(i), d.ivs);
                p.setEV(STAT_ORDER.get(i), d.evs >= 0 ? d.evs : m.evs()[i]);
            }
            if (m.item() != null) {
                var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(m.item()));
                if (item == Items.AIR) problems.add(t.name() + "'s " + m.species() + ": unknown item " + m.item());
                else p.swapHeldItem(new ItemStack(item), false, false);
            }
            p.heal();
            out.add(p);
        }
        return out;
    }
}
