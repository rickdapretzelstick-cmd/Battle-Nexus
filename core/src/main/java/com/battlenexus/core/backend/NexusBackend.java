package com.battlenexus.core.backend;

import com.battlenexus.core.model.Registration;

import java.util.List;
import java.util.UUID;

/**
 * Everything the mod needs from the Nexus Backend. Phase 1 uses a local file-backed
 * implementation (a clearly-labelled stand-in); Phase 3 adds the real HTTP backend.
 * Callers must not care which one they talk to.
 */
public interface NexusBackend {

    /** Human-readable description shown in menus, e.g. "Local (offline stand-in)". */
    String describe();

    /**
     * Adds or replaces a registration. Re-registering the same Pokémon from the same origin
     * replaces the old snapshot (for example after more training).
     */
    void putRegistration(UUID owner, Registration registration);

    List<Registration> registrations(UUID owner);

    /** @return true if a registration with this key existed and was removed */
    boolean removeRegistration(UUID owner, String registrationKey);

    /** Maximum number of registrations per player. */
    default int maxRegistrations() {
        return 30;
    }
}
