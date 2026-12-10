package com.battlenexus.backend;

import com.battlenexus.core.api.NexusApi;
import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.match.SeedProtocol;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.rating.Glicko2;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Everything the Nexus Backend does, independent of how requests arrive (HTTP server, serverless
 * function, tests). Every public method is one API call: the caller's identity (from the session
 * token) plus a JSON body in, JSON out, {@link ApiException} on refusal.
 *
 * The backend never runs battles. It knows who people are, who is friends with whom, which Pokémon
 * they registered, introduces players to each other, and confirms results that both sides report
 * identically (with a verified replay) before they count for ratings.
 */
public final class BackendService {
    public static final Duration SESSION_TTL = Duration.ofHours(12);
    public static final Duration AUTH_CHALLENGE_TTL = Duration.ofMinutes(2);
    public static final Duration CHALLENGE_TTL = Duration.ofMinutes(2);
    public static final Duration ACTIVE_TTL = Duration.ofMinutes(45);
    public static final Duration ONLINE_WINDOW = Duration.ofSeconds(90);
    public static final int MAX_REGISTRATIONS = 30;
    public static final int MAX_SIGNAL_BYTES = 16_384;
    public static final int MAX_FRIENDS = 200;
    /** Glicko-2 rating period: each full period without a game widens a player's deviation once. */
    public static final Duration RATING_PERIOD = Duration.ofDays(7);
    /** Ranked: the host has this long to open their world, then the guest this long to arrive through the relay. */
    public static final Duration ARRIVAL_LIMIT = Duration.ofSeconds(90);
    /** The same two players are not paired twice in a row unless one of them has waited this long. */
    public static final Duration REMATCH_GAP = Duration.ofSeconds(60);
    /** Queue cooldown after the 1st, 2nd and 3rd+ missed ranked match within a day; the 3rd+ also counts as a loss. */
    public static final List<Duration> NO_SHOW_COOLDOWNS = List.of(Duration.ofMinutes(2), Duration.ofMinutes(5), Duration.ofMinutes(15));
    public static final int NO_SHOWS_FOR_A_LOSS = 3;

    public record Caller(UUID uuid, String name) {}

    private final BackendStore store;
    private final RankBook ranks;
    private final IdentityVerifier verifier;
    private final ReceiptSigner signer;
    private final Clock clock;
    private final Glicko2 glicko = new Glicko2();
    private final SecureRandom random = new SecureRandom();

    // Short-lived state, deliberately not persisted.
    private final Map<String, Instant> authChallenges = new LinkedHashMap<>(); // serverId → expiry
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final Map<UUID, Instant> lastSeen = new LinkedHashMap<>();
    private final Map<String, Challenge> challenges = new LinkedHashMap<>();
    private final Map<UUID, QueueEntry> queue = new LinkedHashMap<>();
    private final Map<UUID, JsonObject> queueMatches = new LinkedHashMap<>();
    /** Where each player is, from presence: "singleplayer" (can host), "server" or "menu". */
    private final Map<UUID, String> worlds = new LinkedHashMap<>();
    private final Map<UUID, Instant> lastHosted = new LinkedHashMap<>();
    private final Map<UUID, UUID> lastOpponent = new LinkedHashMap<>();
    /** Called (inside the lock) when a match is confirmed; tournaments use it to advance winners. */
    private final List<java.util.function.Consumer<MatchRecord>> confirmedListeners = new ArrayList<>();
    private java.util.function.Consumer<Registration> registrationGuard = r -> { };
    private java.util.function.Function<Registration, List<String>> originLookup = r -> List.of();

    private record Session(UUID uuid, String name, Instant expires) {}
    private record QueueEntry(UUID uuid, String format, double rating, double deviation, Instant since, boolean canHostAtJoin) {}

    static final class Challenge {
        final String id;
        final UUID from, to;
        final String fromName, toName;
        final MatchRules rules;
        final boolean ranked;
        final Instant created;
        String state = "PENDING"; // PENDING, ACCEPTED, DECLINED, CANCELLED
        final List<JsonObject> signals = new ArrayList<>();
        String tournament; // tournament id when the backend arranged this match for a bracket
        String relayToken; // issued when the host asks for a relay pipe
        Instant relayOpenedAt; // the host's world became reachable
        boolean guestTried, guestArrived; // seen by the relay itself
        final java.util.Set<UUID> penalized = new java.util.HashSet<>();
        final Map<UUID, UUID> noPickClaims = new LinkedHashMap<>(); // reporter → player who did not pick

        Challenge(String id, UUID from, String fromName, UUID to, String toName, MatchRules rules, boolean ranked, Instant created) {
            this.id = id; this.from = from; this.fromName = fromName; this.to = to; this.toName = toName;
            this.rules = rules; this.ranked = ranked; this.created = created;
        }

        boolean involves(UUID u) { return from.equals(u) || to.equals(u); }
    }

    public BackendService(BackendStore store, IdentityVerifier verifier, ReceiptSigner signer, Clock clock) {
        this.store = store;
        this.ranks = new RankBook(store);
        this.verifier = verifier;
        this.signer = signer;
        this.clock = clock;
    }

    private Instant now() { return clock.instant(); }

    private String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    // ------------------------------------------------------------------ auth

    public synchronized JsonObject authChallenge(JsonObject body) {
        authChallenges.values().removeIf(exp -> exp.isBefore(now()));
        String serverId = randomHex(16);
        authChallenges.put(serverId, now().plus(AUTH_CHALLENGE_TTL));
        JsonObject o = new JsonObject();
        o.addProperty("serverId", serverId);
        return o;
    }

    public JsonObject authVerify(JsonObject body) {
        String name = str(body, "name");
        String serverId = str(body, "serverId");
        synchronized (this) {
            Instant exp = authChallenges.remove(serverId);
            if (exp == null || exp.isBefore(now())) throw ApiException.unauthorized("unknown or expired serverId");
        }
        // Outside the lock: this may be a network call to Mojang.
        IdentityVerifier.Identity id = verifier.hasJoined(name, serverId)
                .orElseThrow(() -> ApiException.unauthorized("Mojang did not confirm this login"));
        synchronized (this) {
            String token = randomHex(32);
            Instant expires = now().plus(SESSION_TTL);
            sessions.put(token, new Session(id.uuid(), id.name(), expires));
            store.setName(id.uuid(), id.name());
            lastSeen.put(id.uuid(), now());
            JsonObject o = new JsonObject();
            o.addProperty("token", token);
            o.addProperty("uuid", id.uuid().toString());
            o.addProperty("name", id.name());
            o.addProperty("expiresAt", expires.toString());
            return o;
        }
    }

    /** Resolves a bearer token, or throws 401. */
    public synchronized Caller authenticate(String token) {
        if (token == null) throw ApiException.unauthorized("missing token");
        Session s = sessions.get(token);
        if (s == null || s.expires().isBefore(now())) {
            sessions.remove(token);
            throw ApiException.unauthorized("session expired, log in again");
        }
        lastSeen.put(s.uuid(), now());
        return new Caller(s.uuid(), s.name());
    }

    public synchronized JsonObject me(Caller c) {
        JsonObject o = new JsonObject();
        o.addProperty("uuid", c.uuid().toString());
        o.addProperty("name", c.name());
        JsonObject ratings = new JsonObject();
        store.ratingsOf(c.uuid()).forEach((format, r) -> ratings.add(format, ratingJson(effective(r))));
        o.add("ratings", ratings);
        JsonObject rankMap = new JsonObject();
        for (String format : NexusApi.FORMATS) rankMap.add(format, rank(c.uuid(), format));
        o.add("ranks", rankMap);
        o.add("badges", ranks.badges(c.uuid()));
        Instant until = cooldownUntil(c.uuid());
        if (until != null) o.addProperty("cooldownUntil", until.toString());
        return o;
    }

    public synchronized JsonObject presence(Caller c, JsonObject body) {
        lastSeen.put(c.uuid(), now());
        if (body != null && body.has("world") && !body.get("world").isJsonNull()) worlds.put(c.uuid(), body.get("world").getAsString());
        return new JsonObject();
    }

    /** The player's rank in a format, as clients draw it. */
    private JsonObject rank(UUID u, String format) {
        return ranks.json(u, format, current(u, format));
    }

    private Glicko2.Rating current(UUID u, String format) {
        return store.rating(u, format).map(this::effective).map(BackendStore.StoredRating::rating).orElse(Glicko2.Rating.initial());
    }

    private boolean online(UUID u) {
        Instant t = lastSeen.get(u);
        return t != null && t.isAfter(now().minus(ONLINE_WINDOW));
    }

    // ------------------------------------------------------------------ registrations

    public synchronized JsonObject registrations(Caller c) {
        return registrationList(c.uuid());
    }

    public synchronized JsonObject putRegistration(Caller c, JsonObject body) {
        Registration r;
        try {
            r = NexusJson.registration(body); // checks the payload hash; a tampered record never parses
        } catch (RuntimeException e) {
            throw ApiException.badRequest("registration rejected: " + e.getMessage());
        }
        if (!r.snapshot().ownerUuid().equals(c.uuid())) throw ApiException.forbidden("you can only register your own Pokémon");
        Map<String, String> mine = store.registrations(c.uuid());
        boolean replaced = mine.containsKey(r.key());
        if (!replaced && mine.size() >= MAX_REGISTRATIONS) throw ApiException.conflict("roster is full (" + MAX_REGISTRATIONS + ")");
        registrationGuard.accept(r); // anchoring: refuses duplicated, rewritten or outdated histories
        store.putRegistration(c.uuid(), r.key(), NexusJson.registration(r).toString());
        JsonObject o = new JsonObject();
        o.addProperty("replaced", replaced);
        return o;
    }

    public synchronized JsonObject removeRegistration(Caller c, String key) {
        JsonObject o = new JsonObject();
        o.addProperty("removed", store.removeRegistration(c.uuid(), key));
        return o;
    }

    /** Another player's roster: only for friends and current challenge partners (the host must check teams). */
    public synchronized JsonObject registrationsOf(Caller c, UUID other) {
        boolean partner = challenges.values().stream().anyMatch(ch -> ch.involves(c.uuid()) && ch.involves(other)
                && !ch.state.equals("DECLINED") && !ch.state.equals("CANCELLED"));
        if (!partner && !store.areFriends(c.uuid(), other)) throw ApiException.forbidden("not a friend or challenge partner");
        return registrationList(other);
    }

    private JsonObject registrationList(UUID owner) {
        JsonArray arr = new JsonArray();
        for (String json : store.registrations(owner).values()) {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            JsonArray origins = new JsonArray();
            originLookup.apply(NexusJson.registration(o)).forEach(origins::add);
            o.add("originVerified", origins);
            arr.add(o);
        }
        JsonObject o = new JsonObject();
        o.add("registrations", arr);
        return o;
    }

    // ------------------------------------------------------------------ friends

    public synchronized JsonObject friends(Caller c) {
        JsonObject o = new JsonObject();
        o.add("friends", people(store.friendsOf(c.uuid())));
        o.add("incoming", people(store.incomingRequests(c.uuid())));
        o.add("outgoing", people(store.outgoingRequests(c.uuid())));
        return o;
    }

    private JsonArray people(List<UUID> ids) {
        JsonArray arr = new JsonArray();
        for (UUID u : ids) {
            JsonObject p = new JsonObject();
            p.addProperty("uuid", u.toString());
            p.addProperty("name", store.name(u));
            p.addProperty("online", online(u));
            arr.add(p);
        }
        return arr;
    }

    public synchronized JsonObject friendRequest(Caller c, JsonObject body) {
        String name = str(body, "name");
        UUID target = store.findByName(name).orElseThrow(() ->
                ApiException.notFound(name + " has never logged in to Battle Nexus"));
        if (target.equals(c.uuid())) throw ApiException.badRequest("you cannot add yourself");
        if (store.areFriends(c.uuid(), target)) throw ApiException.conflict("already friends");
        if (store.friendsOf(c.uuid()).size() >= MAX_FRIENDS) throw ApiException.conflict("friend list is full");
        if (store.hasRequest(target, c.uuid())) {
            // They already asked us: asking back means yes.
            store.removeRequest(target, c.uuid());
            store.addFriends(c.uuid(), target);
        } else {
            store.addRequest(c.uuid(), target);
        }
        return friends(c);
    }

    public synchronized JsonObject friendAccept(Caller c, JsonObject body) {
        UUID from = uuid(body, "uuid");
        if (!store.hasRequest(from, c.uuid())) throw ApiException.notFound("no friend request from that player");
        store.removeRequest(from, c.uuid());
        store.addFriends(c.uuid(), from);
        return friends(c);
    }

    public synchronized JsonObject friendRemove(Caller c, JsonObject body) {
        UUID other = uuid(body, "uuid");
        store.removeFriends(c.uuid(), other);
        store.removeRequest(c.uuid(), other);
        store.removeRequest(other, c.uuid());
        return friends(c);
    }

    // ------------------------------------------------------------------ challenges & signaling

    public synchronized JsonObject challenge(Caller c, JsonObject body) {
        UUID to = uuid(body, "to");
        if (to.equals(c.uuid())) throw ApiException.badRequest("you cannot challenge yourself");
        if (!store.areFriends(c.uuid(), to)) throw ApiException.forbidden("you can only challenge friends");
        MatchRules rules = rules(body);
        expireChallenges();
        challenges.values().removeIf(ch -> ch.from.equals(c.uuid()) && ch.state.equals("PENDING"));
        Challenge ch = new Challenge(UUID.randomUUID().toString(), c.uuid(), c.name(), to, store.name(to), rules, false, now());
        challenges.put(ch.id, ch);
        JsonObject o = new JsonObject();
        o.addProperty("id", ch.id);
        return o;
    }

    public synchronized JsonObject challenges(Caller c) {
        expireChallenges();
        JsonArray in = new JsonArray(), out = new JsonArray(), active = new JsonArray();
        for (Challenge ch : challenges.values()) {
            if (!ch.involves(c.uuid())) continue;
            JsonObject j = challengeJson(ch, c.uuid());
            if (ch.state.equals("ACCEPTED")) active.add(j);
            else if (ch.state.equals("PENDING")) (ch.to.equals(c.uuid()) ? in : out).add(j);
        }
        JsonObject o = new JsonObject();
        o.add("incoming", in);
        o.add("outgoing", out);
        o.add("active", active);
        return o;
    }

    public synchronized JsonObject answerChallenge(Caller c, JsonObject body) {
        Challenge ch = challengeFor(c, str(body, "id"));
        if (!ch.to.equals(c.uuid())) throw ApiException.forbidden("only the challenged player can answer");
        if (!ch.state.equals("PENDING")) throw ApiException.conflict("challenge is " + ch.state.toLowerCase());
        ch.state = body.get("accept").getAsBoolean() ? "ACCEPTED" : "DECLINED";
        return challengeJson(ch, c.uuid());
    }

    /**
     * Calls a challenge off. In a live ranked match that costs the caller a no-show, unless the relay
     * already shows the other player missed it. With {@code reason "nopick:<uuid>"} the host world
     * timed out a player who did not pick a team: that counts when the player's own game reports it
     * or both games agree.
     */
    public synchronized JsonObject cancelChallenge(Caller c, JsonObject body) {
        Challenge ch = challengeFor(c, str(body, "id"));
        boolean live = ch.ranked && ch.tournament == null && store.match(ch.id) == null;
        String reason = body.has("reason") && !body.get("reason").isJsonNull() ? body.get("reason").getAsString() : null;
        if (reason != null && reason.startsWith("nopick:")) {
            UUID who;
            try {
                who = UUID.fromString(reason.substring("nopick:".length()));
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("bad reason");
            }
            if (!ch.involves(who)) throw ApiException.badRequest("that player is not in this match");
            ch.noPickClaims.put(c.uuid(), who);
            boolean agreed = ch.noPickClaims.size() == 2 && ch.noPickClaims.values().stream().distinct().count() == 1;
            if (live && (who.equals(c.uuid()) || agreed)) noShow(ch, who);
        } else if (live && ch.state.equals("ACCEPTED")) {
            UUID blame = arrivalBlame(ch);
            noShow(ch, blame != null ? blame : c.uuid());
        }
        ch.state = "CANCELLED";
        queueMatches.remove(ch.from);
        queueMatches.remove(ch.to);
        return challengeJson(ch, c.uuid());
    }

    // ------------------------------------------------------------------ no-shows

    /** Who missed a ranked match by the relay's own observations, once their time is up; null if nobody yet. */
    private UUID arrivalBlame(Challenge ch) {
        if (ch.guestArrived) return null;
        Instant t = now();
        if (ch.relayOpenedAt == null) return ch.created.plus(ARRIVAL_LIMIT).isBefore(t) ? ch.from : null;
        if (!ch.relayOpenedAt.plus(ARRIVAL_LIMIT).isBefore(t)) return null;
        // The guest came but no live host answered: the host's world was gone. Otherwise the guest never came.
        return ch.guestTried ? ch.from : ch.to;
    }

    /** Ends ranked matches where someone did not show up in time. */
    private void enforceArrival() {
        for (Challenge ch : challenges.values()) {
            if (!ch.state.equals("ACCEPTED") || !ch.ranked || ch.tournament != null) continue;
            UUID blame = arrivalBlame(ch);
            if (blame == null) continue;
            noShow(ch, blame);
            ch.state = "CANCELLED";
            queueMatches.remove(ch.from);
            queueMatches.remove(ch.to);
        }
    }

    private void noShow(Challenge ch, UUID who) {
        if (!ch.penalized.add(who)) return;
        Instant t = now();
        JsonObject doc = store.doc("conduct/" + who);
        JsonArray recent = new JsonArray();
        if (doc != null) {
            for (JsonElement e : doc.getAsJsonArray("noShows")) {
                if (Instant.parse(e.getAsString()).isAfter(t.minus(Duration.ofDays(1)))) recent.add(e);
            }
        }
        recent.add(t.toString());
        int n = recent.size();
        JsonObject next = new JsonObject();
        next.add("noShows", recent);
        next.addProperty("cooldownUntil", t.plus(NO_SHOW_COOLDOWNS.get(Math.min(n, NO_SHOW_COOLDOWNS.size()) - 1)).toString());
        store.putDoc("conduct/" + who, next);
        queue.remove(who);
        if (n >= NO_SHOWS_FOR_A_LOSS) {
            // Counted as a loss for them only; the other player's rating is untouched.
            String format = NexusApi.formatKey(ch.rules);
            UUID other = ch.from.equals(who) ? ch.to : ch.from;
            Glicko2.Rating lost = glicko.update(current(who, format), List.of(new Glicko2.Result(current(other, format), 0.0)));
            ranks.afterGame(who, format, lost);
            store.putRating(who, format, lost, t);
        }
    }

    /** When a no-show cooldown ends, or null when there is none. */
    private Instant cooldownUntil(UUID u) {
        JsonObject doc = store.doc("conduct/" + u);
        if (doc == null || !doc.has("cooldownUntil")) return null;
        Instant until = Instant.parse(doc.get("cooldownUntil").getAsString());
        return until.isAfter(now()) ? until : null;
    }

    /** The relay's observations, fed back in by {@link RelayServer}. */
    public RelayServer.Events relayEvents() {
        return new RelayServer.Events() {
            public void guestTried(String token) { onRelay(token, false); }
            public void guestConnected(String token) { onRelay(token, true); }
        };
    }

    private synchronized void onRelay(String token, boolean connected) {
        for (Challenge ch : challenges.values()) {
            if (!token.equals(ch.relayToken)) continue;
            ch.guestTried = true;
            if (connected) ch.guestArrived = true;
        }
    }

    /** A connection-setup message from one side of an accepted challenge to the other (opaque to the backend). */
    public synchronized JsonObject signal(Caller c, JsonObject body) {
        Challenge ch = challengeFor(c, str(body, "id"));
        if (!ch.state.equals("ACCEPTED")) throw ApiException.conflict("challenge is not accepted");
        String payload = str(body, "payload");
        if (payload.length() > MAX_SIGNAL_BYTES) throw ApiException.badRequest("signal too large");
        if (ch.signals.size() >= 200) throw ApiException.conflict("too many signals");
        JsonObject m = new JsonObject();
        m.addProperty("seq", ch.signals.size() + 1);
        m.addProperty("from", c.uuid().toString());
        m.addProperty("payload", payload);
        ch.signals.add(m);
        return new JsonObject();
    }

    public synchronized JsonObject signals(Caller c, String id, int after) {
        Challenge ch = challengeFor(c, id);
        JsonArray arr = new JsonArray();
        for (JsonObject m : ch.signals) {
            if (m.get("seq").getAsInt() > after && !m.get("from").getAsString().equals(c.uuid().toString())) arr.add(m);
        }
        JsonObject o = new JsonObject();
        o.add("messages", arr);
        return o;
    }

    /** Port of the TCP relay, or 0 when this backend runs none. Set by whoever starts the {@link RelayServer}. */
    private volatile int relayPort;

    public void setRelayPort(int port) { this.relayPort = port; }

    /**
     * The host asks for a relay pipe for an accepted match. The token is handed to the guest through
     * signaling; the relay serves it only while the match stays accepted.
     */
    public synchronized JsonObject relayOpen(Caller c, JsonObject body) {
        if (relayPort == 0) throw ApiException.conflict("this backend runs no relay");
        expireChallenges();
        Challenge ch = challengeFor(c, str(body, "id"));
        if (!ch.state.equals("ACCEPTED")) throw ApiException.conflict("challenge is not accepted");
        if (!ch.from.equals(c.uuid())) throw ApiException.forbidden("only the host opens the relay");
        if (ch.relayToken == null) ch.relayToken = randomHex(16);
        if (ch.relayOpenedAt == null) ch.relayOpenedAt = now();
        JsonObject o = new JsonObject();
        o.addProperty("token", ch.relayToken);
        o.addProperty("port", relayPort);
        return o;
    }

    /** Whether the relay may serve this token: it belongs to a match that is still accepted. */
    public synchronized boolean relayTokenValid(String token) {
        expireChallenges();
        for (Challenge ch : challenges.values()) {
            if (token.equals(ch.relayToken) && ch.state.equals("ACCEPTED")) return true;
        }
        return false;
    }

    private Challenge challengeFor(Caller c, String id) {
        Challenge ch = challenges.get(id);
        if (ch == null || !ch.involves(c.uuid())) throw ApiException.notFound("no such challenge");
        return ch;
    }

    private void expireChallenges() {
        Instant t = now();
        challenges.values().removeIf(ch ->
                (ch.state.equals("PENDING") && ch.created.plus(CHALLENGE_TTL).isBefore(t))
                        || ch.created.plus(ACTIVE_TTL).isBefore(t));
    }

    private JsonObject challengeJson(Challenge ch, UUID viewer) {
        JsonObject j = new JsonObject();
        j.addProperty("id", ch.id);
        j.addProperty("from", ch.from.toString());
        j.addProperty("fromName", ch.fromName);
        j.addProperty("to", ch.to.toString());
        j.addProperty("toName", ch.toName);
        j.add("rules", MatchJson.rules(ch.rules));
        j.addProperty("format", NexusApi.formatKey(ch.rules));
        j.addProperty("ranked", ch.ranked);
        j.addProperty("state", ch.state);
        // The challenger hosts: their game opens the arena and the other player joins it.
        j.addProperty("host", ch.from.toString());
        j.addProperty("youHost", ch.from.equals(viewer));
        if (ch.tournament != null) j.addProperty("tournament", ch.tournament);
        String format = NexusApi.formatKey(ch.rules);
        j.add("fromRank", rank(ch.from, format));
        j.add("toRank", rank(ch.to, format));
        return j;
    }

    // ------------------------------------------------------------------ ranked queue

    public synchronized JsonObject queueJoin(Caller c, JsonObject body) {
        String format = str(body, "format");
        try {
            NexusApi.parseFormatKey(format);
        } catch (RuntimeException e) {
            throw ApiException.badRequest("unknown format " + format);
        }
        Instant until = cooldownUntil(c.uuid());
        if (until != null) {
            long minutes = Math.max(1, (Duration.between(now(), until).toSeconds() + 59) / 60);
            throw ApiException.conflict("you missed a ranked match: you can search again in " + minutes + " min");
        }
        queueMatches.remove(c.uuid()); // joining again starts a new search; any old pairing is finished
        Glicko2.Rating r = current(c.uuid(), format);
        boolean canHost = !body.has("canHost") || body.get("canHost").getAsBoolean();
        if (body.has("canHost")) worlds.put(c.uuid(), canHost ? "singleplayer" : "server");
        queue.put(c.uuid(), new QueueEntry(c.uuid(), format, r.rating(), r.deviation(), now(), canHost));
        matchmake();
        return queueStatus(c);
    }

    public synchronized JsonObject queueLeave(Caller c) {
        queue.remove(c.uuid());
        queueMatches.remove(c.uuid());
        return queueStatus(c);
    }

    public synchronized JsonObject queueStatus(Caller c) {
        JsonObject o = new JsonObject();
        JsonObject ticket = queueMatches.get(c.uuid());
        if (ticket != null) {
            o.addProperty("state", "matched");
            o.add("ticket", ticket);
        } else if (queue.containsKey(c.uuid())) {
            matchmake();
            JsonObject t2 = queueMatches.get(c.uuid());
            o.addProperty("state", t2 != null ? "matched" : "searching");
            if (t2 != null) o.add("ticket", t2);
        } else {
            o.addProperty("state", "idle");
        }
        Instant until = cooldownUntil(c.uuid());
        if (until != null) o.addProperty("cooldownUntil", until.toString());
        return o;
    }

    /**
     * One matchmaking pass, run every second by the server (and on queue calls): ends ranked matches
     * someone missed, then pairs searchers, longest wait first, each with the closest rating in reach.
     */
    public synchronized void matchmake() {
        expireChallenges();
        enforceArrival();
        List<QueueEntry> waiting = new ArrayList<>(queue.values());
        waiting.sort(Comparator.comparing(QueueEntry::since));
        for (QueueEntry me : waiting) {
            if (!queue.containsKey(me.uuid())) continue;
            QueueEntry best = null;
            for (QueueEntry other : queue.values()) {
                if (other.uuid().equals(me.uuid()) || !other.format().equals(me.format())) continue;
                if (!canHost(me) && !canHost(other)) continue; // somebody has to open their world
                double waited = Math.max(Duration.between(me.since(), now()).toSeconds(), Duration.between(other.since(), now()).toSeconds());
                boolean rematch = other.uuid().equals(lastOpponent.get(me.uuid())) || me.uuid().equals(lastOpponent.get(other.uuid()));
                if (rematch && waited < REMATCH_GAP.toSeconds()) continue;
                double gap = Math.abs(other.rating() - me.rating());
                if (gap <= window(waited, me.deviation(), other.deviation())
                        && (best == null || gap < Math.abs(best.rating() - me.rating()))) best = other;
            }
            if (best != null) pair(me, best);
        }
    }

    /**
     * How far apart two ratings may be: 100, plus 10 per second the longer-waiting player has waited,
     * plus half of how far the less certain player's deviation is above 100 (new players match wider).
     */
    static double window(double waitedSeconds, double deviationA, double deviationB) {
        return 100 + 10 * waitedSeconds + 0.5 * Math.max(0, Math.max(deviationA, deviationB) - 100);
    }

    private boolean canHost(QueueEntry e) {
        String w = worlds.get(e.uuid());
        return w == null ? e.canHostAtJoin() : w.equals("singleplayer");
    }

    private void pair(QueueEntry me, QueueEntry best) {
        queue.remove(me.uuid());
        queue.remove(best.uuid());
        // Host: whoever can; if both can, whoever hosted less recently; then whoever waited longer.
        QueueEntry host;
        if (canHost(me) != canHost(best)) {
            host = canHost(me) ? me : best;
        } else {
            Instant hm = lastHosted.getOrDefault(me.uuid(), Instant.EPOCH), hb = lastHosted.getOrDefault(best.uuid(), Instant.EPOCH);
            host = !hm.equals(hb) ? (hm.isBefore(hb) ? me : best) : (best.since().isBefore(me.since()) ? best : me);
        }
        QueueEntry guest = host == me ? best : me;
        lastHosted.put(host.uuid(), now());
        lastOpponent.put(host.uuid(), guest.uuid());
        lastOpponent.put(guest.uuid(), host.uuid());
        MatchRules rules = NexusApi.parseFormatKey(me.format());
        Challenge ch = new Challenge(UUID.randomUUID().toString(), host.uuid(), store.name(host.uuid()), guest.uuid(),
                store.name(guest.uuid()), rules, true, now());
        ch.state = "ACCEPTED";
        challenges.put(ch.id, ch);
        store.issueRankedTicket(ch.id, host.uuid(), guest.uuid(), me.format(), now());
        queueMatches.put(host.uuid(), challengeJson(ch, host.uuid()));
        queueMatches.put(guest.uuid(), challengeJson(ch, guest.uuid()));
    }

    // ------------------------------------------------------------------ results & ratings

    /**
     * Both players report the record their game produced. A match counts only when both reports
     * agree on everything that matters, the replay was verified and the seed reveal checks out.
     */
    public synchronized JsonObject reportMatch(Caller c, JsonObject body) {
        MatchRecord r;
        try {
            r = MatchJson.record(body.getAsJsonObject("record"));
        } catch (RuntimeException e) {
            throw ApiException.badRequest("unreadable record: " + e.getMessage());
        }
        if (r.participant(c.uuid()).isEmpty()) throw ApiException.forbidden("you did not play in this match");
        String matchId = r.matchId().toString();
        BackendStore.MatchEntry entry = store.match(matchId);
        if (entry != null && !entry.status().equals("PENDING")) return matchStatus(entry);
        // Keep each side's full record: an admin reviewing a dispute needs to see what each game claimed.
        store.putDoc("records/" + matchId + "/" + c.uuid(), MatchJson.record(r));

        String summary = summary(r);
        Map<String, String> reports = new LinkedHashMap<>(entry == null ? Map.of() : entry.reports());
        reports.put(c.uuid().toString(), summary);
        String status = "PENDING";
        String reason = null;
        if (reports.size() == 2) {
            List<String> distinct = reports.values().stream().distinct().toList();
            List<String> problems = new ArrayList<>();
            if (distinct.size() != 1) problems.add("the two reports disagree");
            if (r.replay().status() != MatchRecord.ReplayStatus.VERIFIED) problems.add("replay was not verified: " + r.replay().detail());
            if (!SeedProtocol.commitment(r.seed().serverNonce()).equals(r.seed().serverCommitment())) problems.add("seed reveal does not match commitment");
            else if (!java.util.Arrays.equals(SeedProtocol.deriveSeed(r.matchId(), r.seed().serverNonce(), r.seed().clientNonces()), r.seed().seed()))
                problems.add("seed was not derived from the revealed nonces");
            status = problems.isEmpty() ? "CONFIRMED" : "DISPUTED";
            reason = problems.isEmpty() ? null : String.join("; ", problems);
        }
        String receipt = null;
        if (status.equals("CONFIRMED")) {
            BackendStore.RankedTicket ticket = store.rankedTicket(matchId);
            if (ticket != null && !ticket.used() && ticket.format().equals(NexusApi.formatKey(r.rules()))
                    && r.participant(ticket.host()).isPresent() && r.participant(ticket.guest()).isPresent()) {
                applyRating(r, ticket.format());
                store.useTicket(matchId);
            }
            receipt = signer.sign(receiptText(r));
        }
        BackendStore.MatchEntry updated = new BackendStore.MatchEntry(matchId, status, reason, reports, receipt, now());
        store.putMatch(updated);
        if (status.equals("CONFIRMED")) confirmedListeners.forEach(l -> l.accept(r));
        return matchStatus(updated);
    }

    /** Matches the caller reported, newest first: status, reason and receipt. */
    public synchronized JsonObject myMatches(Caller c) {
        JsonArray arr = new JsonArray();
        store.matchesReportedBy(c.uuid().toString()).forEach(e -> arr.add(matchStatus(e)));
        JsonObject o = new JsonObject();
        o.add("matches", arr);
        return o;
    }

    // ---- used by the admin, competition and integrity services (same lock)

    synchronized void registrationHooks(java.util.function.Consumer<Registration> guard,
                                        java.util.function.Function<Registration, List<String>> origins) {
        this.registrationGuard = guard;
        this.originLookup = origins;
    }

    synchronized void onConfirmed(java.util.function.Consumer<MatchRecord> listener) { confirmedListeners.add(listener); }
    BackendStore store() { return store; }
    ReceiptSigner signer() { return signer; }
    Instant clockNow() { return now(); }

    /** Marks a match confirmed or void after an admin review; a confirmed ranked match is rated once. */
    synchronized JsonObject resolveMatch(String matchId, MatchRecord accepted, String note) {
        BackendStore.MatchEntry entry = store.match(matchId);
        if (entry == null) throw ApiException.notFound("no reports for match " + matchId);
        if (!entry.status().equals("DISPUTED") && !entry.status().equals("PENDING")) throw ApiException.conflict("match is already " + entry.status());
        String status;
        String receipt = null;
        if (accepted == null) {
            status = "VOID";
        } else {
            status = "CONFIRMED";
            BackendStore.RankedTicket ticket = store.rankedTicket(matchId);
            if (ticket != null && !ticket.used() && ticket.format().equals(NexusApi.formatKey(accepted.rules()))
                    && accepted.participant(ticket.host()).isPresent() && accepted.participant(ticket.guest()).isPresent()) {
                applyRating(accepted, ticket.format());
                store.useTicket(matchId);
            }
            receipt = signer.sign(receiptText(accepted));
        }
        BackendStore.MatchEntry updated = new BackendStore.MatchEntry(matchId, status, note, entry.reports(), receipt, now());
        store.putMatch(updated);
        if (accepted != null) confirmedListeners.forEach(l -> l.accept(accepted));
        return matchStatus(updated);
    }

    /** A match the backend arranged itself (tournament round): accepted from the start, no friendship needed. */
    synchronized String arrangeMatch(UUID host, UUID guest, MatchRules rules, String tournamentId) {
        Challenge ch = new Challenge(UUID.randomUUID().toString(), host, store.name(host), guest, store.name(guest), rules, false, now());
        ch.state = "ACCEPTED";
        ch.tournament = tournamentId;
        challenges.put(ch.id, ch);
        return ch.id;
    }

    /**
     * The rating as of now: Glicko-2 widens the deviation for every full rating period without a game,
     * so a player who stopped playing is shown (and matched) with more uncertainty.
     */
    BackendStore.StoredRating effective(BackendStore.StoredRating r) {
        if (r.lastPlayed() == null) return r;
        long periods = Math.min(52, Duration.between(r.lastPlayed(), now()).toMillis() / RATING_PERIOD.toMillis());
        Glicko2.Rating g = r.rating();
        for (long i = 0; i < periods; i++) g = glicko.update(g, List.of());
        return new BackendStore.StoredRating(g, r.games(), r.lastPlayed());
    }

    static String receiptText(MatchRecord r) {
        return String.join("\n", "battle-nexus-receipt-v1", r.matchId().toString(),
                r.participants().get(0).uuid().toString(), r.participants().get(1).uuid().toString(),
                String.valueOf(r.winner()), r.endReason().name(), String.valueOf(r.turns()),
                String.valueOf(r.replay().battleLogSha256()));
    }

    private static String summary(MatchRecord r) {
        return String.join("|", r.matchId().toString(), String.valueOf(r.winner()), r.endReason().name(), String.valueOf(r.turns()),
                SeedProtocol.seedString(r.seed().seed()), r.seed().serverCommitment(), String.valueOf(r.replay().battleLogSha256()),
                NexusApi.formatKey(r.rules()),
                String.join(",", r.participants().stream().map(p -> p.uuid() + ":" + String.join("+", p.teamSnapshotHashes())).toList()));
    }

    private void applyRating(MatchRecord r, String format) {
        UUID a = r.participants().get(0).uuid(), b = r.participants().get(1).uuid();
        Glicko2.Rating ra = store.rating(a, format).map(this::effective).map(BackendStore.StoredRating::rating).orElse(Glicko2.Rating.initial());
        Glicko2.Rating rb = store.rating(b, format).map(this::effective).map(BackendStore.StoredRating::rating).orElse(Glicko2.Rating.initial());
        double scoreA = r.winner() == null ? 0.5 : r.winner().equals(a) ? 1.0 : 0.0;
        Glicko2.Rating na = glicko.update(ra, List.of(new Glicko2.Result(rb, scoreA)));
        Glicko2.Rating nb = glicko.update(rb, List.of(new Glicko2.Result(ra, 1.0 - scoreA)));
        // Ranks first: a player's first rank state is worked out from the stored rating as it was before this game.
        ranks.afterGame(a, format, na);
        ranks.afterGame(b, format, nb);
        store.putRating(a, format, na, now());
        store.putRating(b, format, nb, now());
    }

    RankBook ranks() { return ranks; }

    private JsonObject matchStatus(BackendStore.MatchEntry e) {
        JsonObject o = new JsonObject();
        o.addProperty("matchId", e.matchId());
        o.addProperty("status", e.status());
        if (e.reason() != null) o.addProperty("reason", e.reason());
        if (e.receipt() != null) o.addProperty("receipt", e.receipt());
        return o;
    }

    public synchronized JsonObject leaderboard(String format, int top) {
        List<Map.Entry<UUID, BackendStore.StoredRating>> entries = new ArrayList<>();
        store.ladder(format).forEach((u, r) -> entries.add(Map.entry(u, effective(r))));
        entries.sort(Comparator.comparingDouble((Map.Entry<UUID, BackendStore.StoredRating> e) -> -conservative(e.getValue().rating())));
        JsonArray arr = new JsonArray();
        for (var e : entries.subList(0, Math.min(Math.max(1, top), entries.size()))) {
            JsonObject j = ratingJson(e.getValue());
            j.addProperty("uuid", e.getKey().toString());
            j.addProperty("name", store.name(e.getKey()));
            j.add("rank", ranks.json(e.getKey(), format, e.getValue().rating()));
            arr.add(j);
        }
        JsonObject o = new JsonObject();
        o.addProperty("format", format);
        o.add("entries", arr);
        return o;
    }

    /** Leaderboards rank by rating − 2·RD, so a few lucky games do not top the ladder. */
    static double conservative(Glicko2.Rating r) {
        return r.rating() - 2 * r.deviation();
    }

    public JsonObject keys() {
        JsonObject o = new JsonObject();
        o.addProperty("algorithm", "Ed25519");
        o.addProperty("publicKey", signer.publicKeyBase64());
        return o;
    }

    private static JsonObject ratingJson(BackendStore.StoredRating r) {
        JsonObject j = new JsonObject();
        j.addProperty("rating", Math.round(r.rating().rating() * 10) / 10.0);
        j.addProperty("deviation", Math.round(r.rating().deviation() * 10) / 10.0);
        j.addProperty("volatility", r.rating().volatility());
        j.addProperty("games", r.games());
        return j;
    }

    // ------------------------------------------------------------------ helpers

    private static String str(JsonObject body, String key) {
        JsonElement e = body == null ? null : body.get(key);
        if (e == null || e.isJsonNull() || e.getAsString().isBlank()) throw ApiException.badRequest("missing " + key);
        return e.getAsString();
    }

    private static UUID uuid(JsonObject body, String key) {
        try {
            return UUID.fromString(str(body, key));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("bad " + key);
        }
    }

    private static MatchRules rules(JsonObject body) {
        try {
            return body.has("rules") ? MatchJson.rules(body.getAsJsonObject("rules")) : MatchRules.DEFAULT;
        } catch (RuntimeException e) {
            throw ApiException.badRequest("bad rules");
        }
    }

    static boolean same(Object a, Object b) { return Objects.equals(a, b); }
}
