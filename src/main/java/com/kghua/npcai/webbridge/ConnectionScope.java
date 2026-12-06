package com.kghua.npcai.webbridge;

import java.util.concurrent.Executor;
import java.util.function.Supplier;

/** Immutable callback ownership; object identity matters even when connection counters repeat. */
final class ConnectionScope {
    private final Object server;
    private final Object client;
    private final long epoch;
    private final long generation;

    ConnectionScope(Object server, Object client, long epoch, long generation) {
        this.server = server;
        this.client = client;
        this.epoch = epoch;
        this.generation = generation;
    }

    boolean matches(ConnectionScope current) {
        return current != null && server != null && client != null
            && server == current.server && client == current.client
            && epoch == current.epoch && generation == current.generation;
    }

    /** Checks both before queueing and on execution; queued old-world work is inert. */
    void dispatch(Executor executor, Supplier<ConnectionScope> current, Runnable task) {
        if (executor == null || task == null || !matches(current.get())) return;
        executor.execute(() -> {
            if (matches(current.get())) task.run();
        });
    }
}
