package com.battlenexus.core.match;

import java.util.Locale;

/** The format of one match: singles or doubles, and how levels are treated. */
public record MatchRules(GameType gameType, LevelRule levelRule) {

    public enum GameType {
        SINGLES("Singles", 1, 6),
        DOUBLES("Doubles", 2, 6);

        public final String displayName;
        public final int minTeam;
        public final int maxTeam;

        GameType(String displayName, int minTeam, int maxTeam) {
            this.displayName = displayName;
            this.minTeam = minTeam;
            this.maxTeam = maxTeam;
        }
    }

    public enum LevelRule {
        AS_IS("Levels as registered", 0),
        LEVEL_50("Level 50", 50),
        LEVEL_100("Level 100", 100);

        public final String displayName;
        /** Cobblemon's BattleFormat.adjustLevel; 0 keeps each Pokémon's own level. */
        public final int adjustLevel;

        LevelRule(String displayName, int adjustLevel) {
            this.displayName = displayName;
            this.adjustLevel = adjustLevel;
        }
    }

    public static final MatchRules DEFAULT = new MatchRules(GameType.SINGLES, LevelRule.LEVEL_50);

    public MatchRules {
        if (gameType == null || levelRule == null) throw new IllegalArgumentException("rules need a game type and level rule");
    }

    public String displayName() {
        return gameType.displayName + " · " + levelRule.displayName;
    }

    /** Empty if a team of {@code size} is allowed, otherwise the reason. */
    /** Why a team of this size is not allowed, or null when it is. */
    public String teamSizeProblem(int size) {
        if (size < gameType.minTeam) return gameType.displayName + " needs at least " + gameType.minTeam + " Pokémon.";
        if (size > gameType.maxTeam) return "At most " + gameType.maxTeam + " Pokémon.";
        return null;
    }

    public static GameType parseGameType(String s) {
        return GameType.valueOf(s.trim().toUpperCase(Locale.ROOT));
    }

    public static LevelRule parseLevelRule(String s) {
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "50", "level50", "level_50" -> LevelRule.LEVEL_50;
            case "100", "level100", "level_100" -> LevelRule.LEVEL_100;
            case "asis", "as_is", "none", "any" -> LevelRule.AS_IS;
            default -> throw new IllegalArgumentException("unknown level rule: " + s);
        };
    }
}
