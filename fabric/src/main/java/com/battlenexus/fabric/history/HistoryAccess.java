package com.battlenexus.fabric.history;

import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.fabric.NexusServices;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * History as the world host can see it. The host's own player reads the store on this computer.
 * A guest's full history lives on the guest's computer, so the host only knows the matches played
 * on this world during this session (the guest's client command {@code /nexuslog} shows all of it).
 */
public final class HistoryAccess {
    private static final List<MatchRecord> SESSION = new CopyOnWriteArrayList<>();

    private HistoryAccess() {}

    public static boolean isFull(ServerPlayer p) {
        return NexusServices.roster().isLocal(p.getUUID());
    }

    public static List<MatchRecord> history(ServerPlayer p) {
        UUID id = p.getUUID();
        if (isFull(p)) return NexusServices.history().history(id);
        List<MatchRecord> out = new ArrayList<>();
        for (MatchRecord r : SESSION) if (r.participant(id).isPresent()) out.add(r);
        out.sort(Comparator.comparing(MatchRecord::endedAt).reversed());
        return out;
    }

    public static void rememberForSession(MatchRecord r) {
        SESSION.add(r);
        if (SESSION.size() > 500) SESSION.remove(0);
    }

    public static void clearSession() {
        SESSION.clear();
    }
}
