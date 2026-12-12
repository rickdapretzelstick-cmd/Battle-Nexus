package com.battlenexus.core.aura;

import java.util.Locale;

/** A cosmetic aura shown around a player. Who has which is decided only by the creator's signed list ({@link AuraList}). */
public enum Aura {
    CREATOR("creator", "Creator", 0xE5484D, 0xECEFF3),
    ALPHA_TESTER("alpha", "Alpha Tester", 0x8B5CF6, 0x22D3EE),
    SUPPORTER("supporter", "Supporter", 0xF5B83D, 0xFFF1C1),
    BUILDER("builder", "Builder", 0x22C55E, 0xA7F3D0);

    public final String id;
    public final String title;
    /** The aura's two colours (0xRRGGBB): its particles alternate between them, and its badge uses the first. */
    public final int primary, secondary;

    Aura(String id, String title, int primary, int secondary) {
        this.id = id;
        this.title = title;
        this.primary = primary;
        this.secondary = secondary;
    }

    /** By id ("creator", "alpha", "supporter"), or null. */
    public static Aura byId(String id) {
        if (id == null) return null;
        String k = id.trim().toLowerCase(Locale.ROOT);
        for (Aura a : values()) if (a.id.equals(k) || a.name().toLowerCase(Locale.ROOT).equals(k)) return a;
        return null;
    }
}
