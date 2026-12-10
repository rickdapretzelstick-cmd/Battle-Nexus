package com.battlenexus.core.match;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The permanent record of one finished match. Teams are referenced by snapshot hash, so a record
 * proves which registered Pokémon were used without copying them.
 */
public record MatchRecord(
        UUID matchId,
        String hostOriginId,
        Instant startedAt,
        Instant endedAt,
        MatchRules rules,
        List<Participant> participants,
        UUID winner,
        EndReason endReason,
        int turns,
        SeedInfo seed,
        Replay replay
) {
    public enum EndReason { VICTORY, FORFEIT, DISCONNECT, TIE, STOPPED, ERROR }

    public enum ReplayStatus {
        /** Re-simulating the input log reproduced the same battle log, winner and turn count. */
        VERIFIED,
        /** Re-simulation produced a different result: the record must not be trusted. */
        MISMATCH,
        /** The input log could not be captured or replayed (detail says why). */
        UNAVAILABLE
    }

    public record Participant(UUID uuid, String name, String side, List<String> teamSnapshotHashes, List<String> teamSpecies) {
        public Participant {
            Objects.requireNonNull(uuid);
            teamSnapshotHashes = List.copyOf(teamSnapshotHashes);
            teamSpecies = List.copyOf(teamSpecies);
        }
    }

    /** Commit–reveal seed data (see {@link SeedProtocol}). */
    public record SeedInfo(String serverCommitment, String serverNonce, Map<UUID, String> clientNonces, int[] seed) {
        public SeedInfo {
            clientNonces = Map.copyOf(clientNonces);
            seed = seed.clone();
        }

        @Override
        public int[] seed() {
            return seed.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof SeedInfo s && serverCommitment.equals(s.serverCommitment) && serverNonce.equals(s.serverNonce)
                    && clientNonces.equals(s.clientNonces) && java.util.Arrays.equals(seed, s.seed);
        }

        @Override
        public int hashCode() {
            return Objects.hash(serverCommitment, serverNonce, clientNonces, java.util.Arrays.hashCode(seed));
        }
    }

    public record Replay(ReplayStatus status, String detail, String battleLogSha256, List<String> inputLog) {
        public Replay {
            inputLog = List.copyOf(inputLog);
        }
    }

    public MatchRecord {
        Objects.requireNonNull(matchId);
        Objects.requireNonNull(rules);
        Objects.requireNonNull(endReason);
        participants = List.copyOf(participants);
        if (participants.size() != 2) throw new IllegalArgumentException("a match has exactly 2 participants");
    }

    public Optional<Participant> participant(UUID uuid) {
        return participants.stream().filter(p -> p.uuid().equals(uuid)).findFirst();
    }

    public Optional<Participant> opponentOf(UUID uuid) {
        return participants.stream().filter(p -> !p.uuid().equals(uuid)).findFirst();
    }

    /** "WIN", "LOSS" or "DRAW" from the point of view of {@code uuid}. */
    public String outcomeFor(UUID uuid) {
        if (winner == null) return "DRAW";
        return winner.equals(uuid) ? "WIN" : "LOSS";
    }
}
