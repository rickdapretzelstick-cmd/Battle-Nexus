package com.battlenexus.fabric.match;

import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.util.Hashing;
import com.battlenexus.fabric.BattleNexusMod;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Talks to Cobblemon's embedded Showdown (GraalJS) for two things Cobblemon does not do itself:
 *
 * 1. Seed: Cobblemon starts battles without a seed, so Showdown picks a random one nobody can
 *    check. For Nexus matches the seed comes from the commit–reveal protocol and is written into
 *    the {@code >start} command before the battle begins.
 * 2. Replay check: when the battle closes, the full Showdown input log (start options, seed, teams
 *    and every choice) is captured and run again in a fresh simulator. If the replay produces the
 *    same log, winner and turn count, the result is VERIFIED.
 *
 * Both run inside {@code GraalShowdownService} calls (see the mixin), on the thread Cobblemon is
 * already using the JS context from, because a Graal context may not be entered by two threads.
 */
public final class ShowdownBridge {
    private ShowdownBridge() {}

    private static final Map<Set<UUID>, int[]> PENDING_SEEDS = new ConcurrentHashMap<>();
    private static final Map<UUID, int[]> BATTLE_SEEDS = new ConcurrentHashMap<>();
    private static final Map<UUID, MatchRecord.Replay> CAPTURES = new ConcurrentHashMap<>();
    /** Showdown's full battle log (timestamps removed) of seeded battles, kept until taken. */
    private static final Map<UUID, List<String>> LOGS = new ConcurrentHashMap<>();
    /**
     * The exact {@code >start} line sent to Showdown (seed included). Showdown's own input log keeps only
     * the format id, not the format object Cobblemon sends with its rules, so a replay must use this line.
     */
    private static final Map<UUID, String> START_LINES = new ConcurrentHashMap<>();
    private static volatile boolean helpersInstalled;

    private static final String HELPERS = """
            (function () {
              const strip = (log) => log.filter(l => !l.startsWith('|t:|'));
              globalThis.__bnCapture = function (id) {
                const s = battleMap.get(id);
                if (!s || !s.battle) return null;
                const b = s.battle;
                return JSON.stringify({ inputLog: b.inputLog, log: strip(b.log), winner: b.winner || '', turn: b.turn, ended: !!b.ended });
              };
              globalThis.__bnReplay = function (inputLogJson) {
                const BSR = require('./sim/battle-stream');
                const st = new BSR.BattleStream();
                for (const line of JSON.parse(inputLogJson)) st.write(line);
                const b = st.battle;
                const out = JSON.stringify({ log: strip(b.log), winner: b.winner || '', turn: b.turn, ended: !!b.ended });
                try { st._writeEnd(); } catch (e) {}
                return out;
              };
              return true;
            })()
            """;

    /** Registers the seed for the next battle between exactly these players. */
    public static void expectSeed(Set<UUID> players, int[] seed) {
        PENDING_SEEDS.put(Set.copyOf(players), seed.clone());
    }

    public static void cancelSeed(Set<UUID> players) {
        PENDING_SEEDS.remove(Set.copyOf(players));
    }

    /** The replay result captured when this battle closed, or null if none (yet). */
    public static MatchRecord.Replay takeCapture(UUID battleId) {
        BATTLE_SEEDS.remove(battleId);
        START_LINES.remove(battleId);
        return CAPTURES.remove(battleId);
    }

    /** Showdown's log of a seeded battle that has ended (for comparing two lockstep copies), or null. */
    public static List<String> takeLog(UUID battleId) {
        return LOGS.remove(battleId);
    }

    public static boolean hasCapture(UUID battleId) {
        return CAPTURES.containsKey(battleId);
    }

    // ---- called from GraalShowdownServiceMixin ----

    /** HEAD of startBattle: rewrites the {@code >start} line in place when this battle has a Nexus seed. */
    public static void onStartBattle(PokemonBattle battle, String[] messages) {
        if (PENDING_SEEDS.isEmpty()) return;
        Set<UUID> players = new java.util.HashSet<>();
        battle.getPlayerUUIDs().forEach(players::add);
        int[] seed = PENDING_SEEDS.remove(Set.copyOf(players));
        if (seed == null) return;
        boolean injected = false;
        for (int i = 0; i < messages.length; i++) {
            String[] lines = messages[i].split("\n", -1);
            for (int j = 0; j < lines.length; j++) {
                if (!lines[j].startsWith(">start ")) continue;
                JsonObject opts = JsonParser.parseString(lines[j].substring(">start ".length())).getAsJsonObject();
                JsonArray arr = new JsonArray();
                for (int v : seed) arr.add(v);
                opts.add("seed", arr);
                lines[j] = ">start " + opts;
                START_LINES.put(battle.getBattleId(), lines[j]);
                injected = true;
            }
            messages[i] = String.join("\n", lines);
        }
        if (injected) {
            BATTLE_SEEDS.put(battle.getBattleId(), seed);
        } else {
            BattleNexusMod.LOG.error("[Battle Nexus] battle {} had no >start command; seed not applied", battle.getBattleId());
        }
    }

    /** HEAD of endBattle: the stream still exists here (Showdown deletes it right after). */
    public static void onEndBattle(Object graalService, PokemonBattle battle) {
        int[] seed = BATTLE_SEEDS.get(battle.getBattleId());
        if (seed == null) return; // not a Nexus match
        MatchRecord.Replay replay;
        try {
            replay = captureAndReplay(graalService, battle.getBattleId().toString(), seed, START_LINES.get(battle.getBattleId()));
        } catch (Throwable t) {
            BattleNexusMod.LOG.error("[Battle Nexus] replay check failed for battle {}", battle.getBattleId(), t);
            replay = new MatchRecord.Replay(MatchRecord.ReplayStatus.UNAVAILABLE, "replay check failed: " + t, null, List.of());
        }
        CAPTURES.put(battle.getBattleId(), replay);
    }

    /** Diagnostics: Showdown's own view of a running battle (input log, turn, winner) as JSON, or null. */
    public static String debugState(UUID battleId) {
        try {
            Object service = com.cobblemon.mod.common.battles.runner.ShowdownService.Companion.getService();
            Object context = service.getClass().getMethod("getContext").invoke(service);
            Method eval = context.getClass().getMethod("eval", String.class, CharSequence.class);
            if (!helpersInstalled) {
                eval.invoke(context, "js", HELPERS);
                helpersInstalled = true;
            }
            Object v = eval.invoke(context, "js", "(function(){ const s = battleMap.get('" + battleId + "'); if (!s || !s.battle) return null;"
                    + " const b = s.battle; return JSON.stringify({ turn: b.turn, ended: b.ended, inputLog: b.inputLog.slice(3),"
                    + " sides: b.sides.map(x => ({ rs: x.requestState, done: x.isChoiceDone(), err: x.choice.error })) }); })()");
            return (boolean) v.getClass().getMethod("isNull").invoke(v) ? null : (String) v.getClass().getMethod("asString").invoke(v);
        } catch (Throwable t) {
            return "unavailable: " + t;
        }
    }

    static MatchRecord.Replay captureAndReplay(Object graalService, String battleId, int[] seed, String startLine) throws Exception {
        Object context = graalService.getClass().getMethod("getContext").invoke(graalService);
        Method eval = context.getClass().getMethod("eval", String.class, CharSequence.class);
        if (!helpersInstalled) {
            eval.invoke(context, "js", HELPERS);
            helpersInstalled = true;
        }
        Object bindings = context.getClass().getMethod("getBindings", String.class).invoke(context, "js");
        Method getMember = bindings.getClass().getMethod("getMember", String.class);
        Object capture = getMember.invoke(bindings, "__bnCapture");
        Method execute = capture.getClass().getMethod("execute", Object[].class);
        Object captured = execute.invoke(capture, (Object) new Object[]{battleId});
        if ((boolean) captured.getClass().getMethod("isNull").invoke(captured)) {
            return new MatchRecord.Replay(MatchRecord.ReplayStatus.UNAVAILABLE, "battle stream was already gone", null, List.of());
        }
        String capturedJson = (String) captured.getClass().getMethod("asString").invoke(captured);
        JsonObject original = JsonParser.parseString(capturedJson).getAsJsonObject();
        List<String> inputLog = new ArrayList<>(strings(original.getAsJsonArray("inputLog")));
        if (startLine != null) {
            // Put back the full format (with its rules) that Showdown's own log leaves out.
            for (int i = 0; i < inputLog.size(); i++) {
                if (inputLog.get(i).startsWith(">start ")) {
                    inputLog.set(i, startLine);
                    break;
                }
            }
        }
        String originalLogHash = logHash(original.getAsJsonArray("log"));
        try {
            LOGS.put(UUID.fromString(battleId), strings(original.getAsJsonArray("log")));
        } catch (IllegalArgumentException ignored) { }

        List<String> problems = new ArrayList<>();
        // Checked against Showdown's own log line: proves the battle really ran on the agreed seed.
        if (!seedInInputLog(strings(original.getAsJsonArray("inputLog")), seed)) problems.add("the input log does not start with the agreed seed");

        Object replayFn = getMember.invoke(bindings, "__bnReplay");
        JsonArray replayInput = new JsonArray();
        inputLog.forEach(replayInput::add);
        Object replayed = execute.invoke(replayFn, (Object) new Object[]{replayInput.toString()});
        JsonObject again = JsonParser.parseString((String) replayed.getClass().getMethod("asString").invoke(replayed)).getAsJsonObject();

        if (!logHash(again.getAsJsonArray("log")).equals(originalLogHash)) {
            problems.add("replayed battle log differs" + firstDifference(strings(original.getAsJsonArray("log")), strings(again.getAsJsonArray("log"))));
        }
        if (!again.get("winner").getAsString().equals(original.get("winner").getAsString())) {
            problems.add("replayed winner differs ('" + again.get("winner").getAsString() + "' vs '" + original.get("winner").getAsString() + "')");
        }
        if (again.get("turn").getAsInt() != original.get("turn").getAsInt()) problems.add("replayed turn count differs");

        MatchRecord.ReplayStatus status = problems.isEmpty() ? MatchRecord.ReplayStatus.VERIFIED : MatchRecord.ReplayStatus.MISMATCH;
        String detail = problems.isEmpty()
                ? "re-simulated " + inputLog.size() + " inputs: same log, winner and " + original.get("turn").getAsInt() + " turns"
                : String.join("; ", problems);
        return new MatchRecord.Replay(status, detail, originalLogHash, inputLog);
    }

    static boolean seedInInputLog(List<String> inputLog, int[] seed) {
        for (String line : inputLog) {
            if (!line.startsWith(">start ")) continue;
            JsonObject opts = JsonParser.parseString(line.substring(">start ".length())).getAsJsonObject();
            if (!opts.has("seed")) return false;
            JsonElement s = opts.get("seed");
            if (s.isJsonArray()) {
                JsonArray a = s.getAsJsonArray();
                if (a.size() != seed.length) return false;
                for (int i = 0; i < seed.length; i++) if (a.get(i).getAsInt() != seed[i]) return false;
                return true;
            }
            // Showdown may normalise the seed to a string such as "sodium,..." or "1,2,3,4".
            return s.getAsString().endsWith(com.battlenexus.core.match.SeedProtocol.seedString(seed));
        }
        return false;
    }

    private static String logHash(JsonArray log) {
        return Hashing.sha256Hex(String.join("\n", strings(log)));
    }

    private static List<String> strings(JsonArray arr) {
        List<String> out = new ArrayList<>(arr.size());
        for (JsonElement e : arr) out.add(e.getAsString());
        return out;
    }

    /** " at line N: 'original' vs 'replayed'", to make a mismatch diagnosable. */
    static String firstDifference(List<String> a, List<String> b) {
        int n = Math.min(a.size(), b.size());
        for (int i = 0; i < n; i++) {
            if (!a.get(i).equals(b.get(i))) return " at line " + i + ": '" + cut(a.get(i)) + "' vs '" + cut(b.get(i)) + "'";
        }
        return " (lengths " + a.size() + " vs " + b.size() + (a.size() > n ? ", original continues '" + cut(a.get(n)) + "'"
                : b.size() > n ? ", replay continues '" + cut(b.get(n)) + "'" : "") + ")";
    }

    private static String cut(String s) {
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }
}
