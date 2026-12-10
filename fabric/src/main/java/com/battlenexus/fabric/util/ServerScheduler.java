package com.battlenexus.fabric.util;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;

/** Runs work on the server thread after a number of ticks. */
public final class ServerScheduler {
    private record Task(long dueTick, Consumer<MinecraftServer> work) {}

    private static final List<Task> TASKS = new ArrayList<>();
    private static long tick;

    private ServerScheduler() {}

    public static void init() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            tick++;
            List<Task> due = new ArrayList<>();
            synchronized (TASKS) {
                for (Iterator<Task> it = TASKS.iterator(); it.hasNext(); ) {
                    Task t = it.next();
                    if (t.dueTick() <= tick) {
                        due.add(t);
                        it.remove();
                    }
                }
            }
            for (Task t : due) t.work().accept(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            synchronized (TASKS) {
                TASKS.clear();
            }
        });
    }

    public static void later(int ticks, Consumer<MinecraftServer> work) {
        synchronized (TASKS) {
            TASKS.add(new Task(tick + Math.max(1, ticks), work));
        }
    }

    public static long now() {
        return tick;
    }
}
