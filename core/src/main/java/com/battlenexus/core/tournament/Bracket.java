package com.battlenexus.core.tournament;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A single-elimination bracket. Players are seeded best-first; the bracket is padded to a power of
 * two with byes, placed so the top seeds get them, and seed 1 can only meet seed 2 in the final.
 *
 * Matches are numbered round by round: round 0 holds {@code size/2} matches, round 1 half as many,
 * and so on. A bye advances its player at once. Mutable; not thread-safe.
 */
public final class Bracket {
    public static final int MIN_PLAYERS = 2;
    public static final int MAX_PLAYERS = 64;

    /** One match. {@code a}/{@code b} are null until filled; a bye has exactly one player and a null opponent forever. */
    public static final class Match {
        public final int round;
        public final int index;
        UUID a, b, winner;
        boolean bye;

        Match(int round, int index) {
            this.round = round;
            this.index = index;
        }

        public UUID a() { return a; }
        public UUID b() { return b; }
        public UUID winner() { return winner; }
        public boolean bye() { return bye; }
        /** Both players known and no winner yet. */
        public boolean ready() { return a != null && b != null && winner == null; }
        public boolean involves(UUID p) { return p.equals(a) || p.equals(b); }
    }

    private final List<List<Match>> rounds = new ArrayList<>();

    /** @param seeded players, best first */
    public Bracket(List<UUID> seeded) {
        if (seeded.size() < MIN_PLAYERS || seeded.size() > MAX_PLAYERS) {
            throw new IllegalArgumentException("a bracket needs " + MIN_PLAYERS + "–" + MAX_PLAYERS + " players");
        }
        if (seeded.stream().distinct().count() != seeded.size()) throw new IllegalArgumentException("a player is entered twice");
        int size = Integer.highestOneBit(seeded.size() - 1) << 1;
        if (size < 2) size = 2;
        List<Integer> order = seedOrder(size);
        int r = 0;
        for (int n = size / 2; n >= 1; n /= 2, r++) {
            List<Match> round = new ArrayList<>();
            for (int i = 0; i < n; i++) round.add(new Match(r, i));
            rounds.add(round);
        }
        List<Match> first = rounds.get(0);
        for (int i = 0; i < size / 2; i++) {
            int s1 = order.get(2 * i), s2 = order.get(2 * i + 1);
            Match m = first.get(i);
            m.a = s1 <= seeded.size() ? seeded.get(s1 - 1) : null;
            m.b = s2 <= seeded.size() ? seeded.get(s2 - 1) : null;
            if (m.a == null || m.b == null) {
                m.bye = true;
                advance(m, m.a != null ? m.a : m.b);
            }
        }
    }

    /** Standard bracket positions: [1, 2] → [1, 4, 2, 3] → [1, 8, 4, 5, 2, 7, 3, 6] … */
    static List<Integer> seedOrder(int size) {
        List<Integer> order = new ArrayList<>(List.of(1, 2));
        while (order.size() < size) {
            int n = order.size() * 2;
            List<Integer> next = new ArrayList<>();
            for (int s : order) {
                next.add(s);
                next.add(n + 1 - s);
            }
            order = next;
        }
        return order;
    }

    public int roundCount() { return rounds.size(); }

    public List<Match> round(int r) { return Collections.unmodifiableList(rounds.get(r)); }

    public Match match(int round, int index) { return rounds.get(round).get(index); }

    /** Matches whose two players are known and still to be played. */
    public List<Match> ready() {
        List<Match> out = new ArrayList<>();
        for (List<Match> round : rounds) for (Match m : round) if (m.ready()) out.add(m);
        return out;
    }

    public Optional<UUID> champion() {
        return Optional.ofNullable(rounds.get(rounds.size() - 1).get(0).winner);
    }

    /** Records the winner of a ready match and moves them on. */
    public void recordWinner(int round, int index, UUID winner) {
        Match m = match(round, index);
        if (!m.ready()) throw new IllegalStateException("match " + round + "/" + index + " is not ready to be decided");
        if (!m.involves(winner)) throw new IllegalArgumentException("the winner did not play in this match");
        advance(m, winner);
    }

    private void advance(Match m, UUID winner) {
        m.winner = winner;
        if (m.round + 1 >= rounds.size() || winner == null) return;
        Match next = rounds.get(m.round + 1).get(m.index / 2);
        if (m.index % 2 == 0) next.a = winner; else next.b = winner;
    }

    /** Restores a bracket from stored winners (round by round, in match order; null for undecided). */
    public static Bracket restore(List<UUID> seeded, List<List<UUID>> winners) {
        Bracket b = new Bracket(seeded);
        for (int r = 0; r < winners.size() && r < b.rounds.size(); r++) {
            for (int i = 0; i < winners.get(r).size(); i++) {
                UUID w = winners.get(r).get(i);
                Match m = b.match(r, i);
                if (w != null && m.winner == null) b.recordWinner(r, i, w);
            }
        }
        return b;
    }

    /** Winners per round, for storage. */
    public List<List<UUID>> winners() {
        List<List<UUID>> out = new ArrayList<>();
        for (List<Match> round : rounds) {
            List<UUID> w = new ArrayList<>();
            for (Match m : round) w.add(m.winner);
            out.add(w);
        }
        return out;
    }
}
