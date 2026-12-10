package com.battlenexus.core.api;

import com.battlenexus.core.match.MatchRules;

/**
 * The Nexus Backend HTTP API (v1), shared by the mod's client and the backend so both agree.
 * All bodies are JSON. Authenticated calls send {@code Authorization: Bearer <token>}.
 *
 * <pre>
 * POST /v1/auth/challenge        {name}                    → {serverId}
 *      (client then calls Mojang joinServer with that serverId)
 * POST /v1/auth/verify           {name, serverId}          → {token, uuid, name, expiresAt}
 * GET  /v1/me                                              → {uuid, name, ratings{format: {rating, deviation, volatility, games}},
 *                                                             ranks{format: rank}, badges: [{season, format, best, icon, netherStar, place?}],
 *                                                             cooldownUntil?}
 *      rank = {tier, division, label, icon, points, games, placementLeft?, netherStars}  (see RankTiers)
 * POST /v1/presence              {world: singleplayer|server|menu} → {}   (singleplayer = can host a ranked match)
 *
 * GET    /v1/registrations                                 → {registrations: [...]}
 * PUT    /v1/registrations       registration JSON         → {replaced}
 * DELETE /v1/registrations?key=K                           → {removed}
 * GET    /v1/registrations/of?uuid=U                       → {registrations: [...]}  (friends or challenge partners only)
 *
 * GET  /v1/friends                                         → {friends: [{uuid,name,online}], incoming: [...], outgoing: [...]}
 * POST /v1/friends/request       {name}
 * POST /v1/friends/accept        {uuid}
 * POST /v1/friends/remove        {uuid}                    (also declines or cancels a request)
 *
 * POST /v1/challenges            {to, rules}               → {id}
 * GET  /v1/challenges                                      → {incoming: [...], outgoing: [...], active: [...]}
 * POST /v1/challenges/answer     {id, accept}
 * POST /v1/challenges/cancel     {id, reason?}             (reason "nopick:UUID": that player did not pick a team in time)
 *      Challenge JSON carries fromRank / toRank for its format.
 * POST /v1/signal                {id, payload}             (connection setup messages between host and guest)
 * GET  /v1/signal?id=I&after=N                             → {messages: [{seq, from, payload}]}
 *
 * POST /v1/queue/join            {format, canHost}         → queue status (409 with the wait while a no-show cooldown runs)
 * POST /v1/queue/leave                                     → {}
 * GET  /v1/queue                                           → {state: idle|searching|matched, ticket?}
 *
 * POST /v1/matches/report        {record}                  → {status: PENDING|CONFIRMED|DISPUTED}
 * GET  /v1/ratings?format=F&top=N                          → {format, entries: [{uuid,name,rating,deviation,games,rank}]}
 * GET  /v1/keys                                            → {algorithm, publicKey}  (verifies signed match receipts)
 * GET  /v1/matches/mine                                    → {matches: [{matchId, status, reason?, receipt?}]}
 *
 * GET  /v1/registrations/export?key=K                      → {registration, anchoredAt, originVerified, signature, publicKey}
 * POST /v1/public/verify-registration   export             → {valid, problems, superseded?, species, owner, verdict}
 * GET  /v1/public/player?name=N                            → {uuid, name, ratings}
 * GET  /v1/public/match?id=I                               → {status, receipt, receiptText, summary}  (confirmed matches)
 * GET  /v1/origins                                         → {origins: [{keyId, name, publicKey}]}   (trusted ORIGIN servers)
 *
 * POST /v1/tournaments           {name, format, maxPlayers} → tournament
 * POST /v1/tournaments/join|leave|start  {id}               → tournament
 * GET  /v1/tournaments[?id=I]                              → list or one tournament with its bracket
 * GET  /v1/seasons[?n=N]                                   → {current, past} or one archived season
 *
 * Admin (header X-Admin-Token): GET /v1/admin/disputes · POST /v1/admin/resolve {matchId, decision, acceptReportOf, note}
 *   · POST /v1/admin/season/roll · POST /v1/admin/origins/trust {name, publicKey} · POST /v1/admin/origins/revoke {keyId}
 * </pre>
 */
public final class NexusApi {
    private NexusApi() {}

    public static final String VERSION = "v1";

    /** Every format that has a ladder, in the order screens list them. */
    public static final java.util.List<String> FORMATS =
            java.util.List.of("singles-50", "singles-100", "singles-open", "doubles-50", "doubles-100", "doubles-open");

    /** Rating ladders are per format: game type and level rule ("singles-50", "doubles-100", …). */
    public static String formatKey(MatchRules rules) {
        return rules.gameType().name().toLowerCase() + "-" + switch (rules.levelRule()) {
            case AS_IS -> "open";
            case LEVEL_50 -> "50";
            case LEVEL_100 -> "100";
        };
    }

    public static MatchRules parseFormatKey(String key) {
        String[] parts = key.split("-", 2);
        if (parts.length != 2) throw new IllegalArgumentException("bad format key " + key);
        MatchRules.GameType type = MatchRules.GameType.valueOf(parts[0].toUpperCase());
        MatchRules.LevelRule level = switch (parts[1]) {
            case "open" -> MatchRules.LevelRule.AS_IS;
            case "50" -> MatchRules.LevelRule.LEVEL_50;
            case "100" -> MatchRules.LevelRule.LEVEL_100;
            default -> throw new IllegalArgumentException("bad format key " + key);
        };
        return new MatchRules(type, level);
    }
}
