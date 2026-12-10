package com.battlenexus.core.model;

/** IVs or EVs for all six stats. Range validation is done by the legality checker, not here. */
public record StatSpread(int hp, int attack, int defence, int specialAttack, int specialDefence, int speed) {

    public int get(Stat stat) {
        return switch (stat) {
            case HP -> hp;
            case ATTACK -> attack;
            case DEFENCE -> defence;
            case SPECIAL_ATTACK -> specialAttack;
            case SPECIAL_DEFENCE -> specialDefence;
            case SPEED -> speed;
        };
    }

    public int total() {
        return hp + attack + defence + specialAttack + specialDefence + speed;
    }

    public static StatSpread uniform(int value) {
        return new StatSpread(value, value, value, value, value, value);
    }

    /** Stable text form used for hashing: "hp,atk,def,spa,spd,spe". */
    public String canonical() {
        return hp + "," + attack + "," + defence + "," + specialAttack + "," + specialDefence + "," + speed;
    }
}
