package com.battlenexus.backend;

/** All backend services over one {@link BackendService} (one store, one lock). */
public final class Backend {
    public final BackendService core;
    public final IntegrityService integrity;
    public final CompetitionService competition;
    public final AdminService admin;

    public Backend(BackendService core, String adminToken) {
        this.core = core;
        this.integrity = new IntegrityService(core);
        this.competition = new CompetitionService(core);
        this.admin = new AdminService(core, integrity, competition, adminToken);
    }
}
