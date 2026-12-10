package com.battlenexus.core.model;

import java.util.Objects;

/** Where a snapshot was exported from. {@code originId} is stable per world or server. */
public record Origin(Type type, String originId, String displayName) {
    public enum Type { SERVER, SINGLEPLAYER }

    public Origin {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(originId, "originId");
        Objects.requireNonNull(displayName, "displayName");
    }
}
