package com.battlenexus.fabric;

import com.battlenexus.core.backend.NexusBackend;
import com.battlenexus.core.legality.SpeciesData;
import com.battlenexus.fabric.backend.LocalFileBackend;
import com.battlenexus.fabric.backend.LocalHistoryStore;
import com.battlenexus.fabric.backend.RosterRouter;
import com.battlenexus.fabric.cobblemon.CobblemonSpeciesData;
import com.battlenexus.fabric.registration.RegistrationService;
import com.battlenexus.fabric.registration.TeamVerifier;
import net.fabricmc.loader.api.FabricLoader;

/** Service wiring. One place to swap the local stand-in backend for the real one in Phase 3. */
public final class NexusServices {
    private static LocalFileBackend localBackend;
    private static RosterRouter roster;
    private static SpeciesData speciesData;
    private static RegistrationService registration;
    private static TeamVerifier teamVerifier;
    private static LocalHistoryStore history;

    private NexusServices() {}

    static void init() {
        localBackend = new LocalFileBackend(FabricLoader.getInstance().getGameDir());
        roster = new RosterRouter(localBackend);
        speciesData = new CobblemonSpeciesData();
        registration = new RegistrationService(roster, speciesData);
        teamVerifier = new TeamVerifier(speciesData);
        history = new LocalHistoryStore(FabricLoader.getInstance().getGameDir());
    }

    /** The roster store as the running world sees it (routes guests to their own clients). */
    public static NexusBackend backend() { return roster; }
    public static RosterRouter roster() { return roster; }
    /** This computer's own store (the player's registrations, wherever they play). */
    public static LocalFileBackend localBackend() { return localBackend; }
    public static SpeciesData speciesData() { return speciesData; }
    public static RegistrationService registration() { return registration; }
    public static TeamVerifier teamVerifier() { return teamVerifier; }
    public static LocalHistoryStore history() { return history; }
}
