package com.battlenexus.fabric.client.cine;

import com.battlenexus.fabric.arena.ArenaManager;
import com.cobblemon.mod.common.client.CobblemonClient;
import com.cobblemon.mod.common.client.battle.ActiveClientBattlePokemon;
import com.cobblemon.mod.common.client.battle.ClientBattle;
import com.cobblemon.mod.common.client.battle.ClientBattleActor;
import com.cobblemon.mod.common.client.battle.ClientBattlePokemon;
import com.cobblemon.mod.common.client.battle.ClientBattleSide;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import kotlin.Unit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Who is on the field in the current Nexus battle, and what just happened (docs/BATTLE_CINEMATICS.md).
 * Read from Cobblemon's client battle state every tick; nothing is sent over the network.
 */
public final class BattleScene {
    private BattleScene() {}

    public enum Kind { CHOOSE, ATTACK, HIT, FAINT, SEND_OUT }

    /** {@code mine}: whether it happened to/by the local player's side. {@code amount}: HP fraction lost (HIT). */
    public record Event(Kind kind, boolean mine, float amount, long at) { }

    /** Stadium geometry: field centre, and the unit vector from my pad toward theirs. */
    public record Field(Vec3 center, Vec3 toThem, Vec3 myPad, Vec3 theirPad) { }

    private static final ConcurrentLinkedQueue<Event> EVENTS = new ConcurrentLinkedQueue<>();
    private static UUID battleId;
    private static boolean wasChoosing;
    private static final Map<String, Float> HP = new HashMap<>();
    private static final Map<String, UUID> WHO = new HashMap<>();

    /** True while the local player is in a Nexus battle in the arena. */
    public static boolean inBattle() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return false;
        if (!mc.level.dimension().equals(ArenaManager.ARENA)) return false;
        ClientBattle b = CobblemonClient.INSTANCE.getBattle();
        return b != null && !b.getSpectating();
    }

    public static Field field() {
        LocalPlayer p = Minecraft.getInstance().player;
        double cx = Math.round(p.getX() / 512.0) * 512.0 + 0.5;
        Vec3 c = new Vec3(cx, ArenaManager.FLOOR_Y + 1, 0.5);
        double side = Math.signum(p.getX() - cx);
        if (side == 0) side = -1;
        Vec3 my = new Vec3(cx + side * 9, c.y, 0.5), their = new Vec3(cx - side * 9, c.y, 0.5);
        return new Field(c, new Vec3(-side, 0, 0), my, their);
    }

    private static volatile long lastEventAt;
    private static volatile Kind lastEventKind;

    private static void emit(Event e) {
        lastEventKind = e.kind();
        lastEventAt = System.nanoTime();
        EVENTS.add(e);
    }

    /** When the latest event happened (System.nanoTime), for watchers that don't consume the queue (the crowd). */
    public static long lastEventAt() { return lastEventAt; }

    public static Kind lastEventKind() { return lastEventKind; }

    public static Event poll() {
        return EVENTS.poll();
    }

    // ---- subjects

    /** Battling Pokémon in this stadium on my side ({@code mine}) or theirs, nearest the middle first. */
    public static List<PokemonEntity> pokemon(boolean mine) {
        Minecraft mc = Minecraft.getInstance();
        Field f = field();
        AABB box = new AABB(f.center().x - 18, f.center().y - 4, f.center().z - 14, f.center().x + 18, f.center().y + 12, f.center().z + 14);
        List<PokemonEntity> all = mc.level.getEntitiesOfClass(PokemonEntity.class, box);
        List<PokemonEntity> out = new ArrayList<>();
        for (PokemonEntity e : all) {
            if (!e.isAlive() || e.isRemoved()) continue;
            boolean isMine = e.position().subtract(f.center()).dot(f.toThem()) < 0;
            if (isMine == mine) out.add(e);
        }
        out.sort((a, b) -> Double.compare(Math.abs(a.getX() - f.center().x), Math.abs(b.getX() - f.center().x)));
        return out;
    }

    /** The opponent's stand-in: the living entity (not a Pokémon, not me) nearest their pad. */
    public static LivingEntity opponent() {
        Minecraft mc = Minecraft.getInstance();
        Vec3 pad = field().theirPad();
        LivingEntity best = null;
        double bestD = 16;
        for (Entity e : mc.level.getEntities((Entity) null, new AABB(pad, pad).inflate(4, 3, 4), x -> x instanceof LivingEntity)) {
            if (e instanceof PokemonEntity || e == mc.player) continue;
            if (e instanceof Player pl && pl.isSpectator()) continue;
            double d = e.position().distanceToSqr(pad);
            if (d < bestD) {
                bestD = d;
                best = (LivingEntity) e;
            }
        }
        return best;
    }

    // ---- events (client tick)

    public static void tick() {
        if (!inBattle()) {
            battleId = null;
            HP.clear();
            WHO.clear();
            EVENTS.clear();
            return;
        }
        ClientBattle b = CobblemonClient.INSTANCE.getBattle();
        long now = System.currentTimeMillis();
        if (!b.getBattleId().equals(battleId)) {
            battleId = b.getBattleId();
            usedWord = null; // the language may have changed since last battle
            HP.clear();
            WHO.clear();
            EVENTS.clear();
            UUID id = battleId;
            b.getMessages().subscribe(line -> {
                if (id.equals(battleId)) onLine(text(line));
                return Unit.INSTANCE;
            });
        }
        boolean choosing = b.getMustChoose();
        if (choosing && !wasChoosing) emit(new Event(Kind.CHOOSE, true, 0, now));
        wasChoosing = choosing;

        UUID me = Minecraft.getInstance().player.getUUID();
        ClientBattleSide[] sides = b.getSides();
        for (int s = 0; s < sides.length; s++) {
            boolean mine = isMine(sides[s], me);
            int slot = 0;
            for (ActiveClientBattlePokemon a : sides[s].getActiveClientBattlePokemon()) {
                String key = s + ":" + slot++;
                ClientBattlePokemon bp = a.getBattlePokemon();
                if (bp == null) continue;
                float frac = bp.isHpFlat() ? (bp.getMaxHp() <= 0 ? 0 : bp.getHpValue() / bp.getMaxHp()) : bp.getHpValue();
                UUID was = WHO.put(key, bp.getUuid());
                Float before = HP.put(key, frac);
                if (was != null && !was.equals(bp.getUuid())) {
                    emit(new Event(Kind.SEND_OUT, mine, 0, now));
                } else if (before != null && frac < before - 0.001f) {
                    emit(new Event(frac <= 0.0001f ? Kind.FAINT : Kind.HIT, mine, before - frac, now));
                }
            }
        }
    }

    private static boolean isMine(ClientBattleSide side, UUID me) {
        for (ClientBattleActor a : side.getActors()) if (me.equals(a.getUuid())) return true;
        return false;
    }

    /** A battle-log line: the first active Pokémon named in it is the one acting ("Pikachu used Thunderbolt!"). */
    private static void onLine(String line) {
        ClientBattle b = CobblemonClient.INSTANCE.getBattle();
        if (b == null || Minecraft.getInstance().player == null) return;
        UUID me = Minecraft.getInstance().player.getUUID();
        int best = Integer.MAX_VALUE;
        Boolean side = null;
        for (ClientBattleSide s : b.getSides()) {
            boolean mine = isMine(s, me);
            for (ActiveClientBattlePokemon a : s.getActiveClientBattlePokemon()) {
                ClientBattlePokemon bp = a.getBattlePokemon();
                if (bp == null) continue;
                String name = bp.getDisplayName().getString();
                int i = name.isEmpty() ? -1 : line.indexOf(name);
                if (i >= 0 && i < best) {
                    best = i;
                    side = mine;
                }
            }
        }
        // Only "X used Y!" lines, matched by the words around the names in the player's own language.
        if (side != null && usedWord().length() > 0 && line.indexOf(usedWord(), best) > best) {
            emit(new Event(Kind.ATTACK, side, 0, System.currentTimeMillis()));
        }
    }

    private static String usedWord;

    /** The text between the Pokémon and the move in "%1$s used %2$s!" (" used " in English). */
    private static String usedWord() {
        if (usedWord == null) {
            String pattern = net.minecraft.locale.Language.getInstance().getOrDefault("cobblemon.battle.used_move", "%1$s used %2$s!");
            int a = pattern.indexOf("%1$s"), b = pattern.indexOf("%2$s");
            usedWord = a >= 0 && b > a ? pattern.substring(a + 4, b) : " used ";
            if (usedWord.isBlank()) usedWord = " used ";
        }
        return usedWord;
    }

    private static String text(net.minecraft.util.FormattedCharSequence seq) {
        StringBuilder sb = new StringBuilder();
        seq.accept((index, style, cp) -> {
            sb.appendCodePoint(cp);
            return true;
        });
        return sb.toString();
    }
}
