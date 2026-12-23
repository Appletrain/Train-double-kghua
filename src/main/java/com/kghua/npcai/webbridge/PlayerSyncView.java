package com.kghua.npcai.webbridge;

import com.google.gson.JsonObject;
import com.habitrain.core.api.CoreApi;
import com.habitrain.core.api.PlayerSyncApi;
import net.minecraft.server.MinecraftServer;

/** Website projection of this connection's server only. No player lookup or sync control. */
public final class PlayerSyncView {
    static final String COMMAND = "playerSync.status";

    private PlayerSyncView() {}

    public static JsonObject read(MinecraftServer server) {
        try {
            if (CoreApi.supports("player.sync.status")) {
                var snapshot = PlayerSyncApi.snapshot(server);
                if (snapshot.isPresent()) return encode(snapshot.get());
            }
        } catch (LinkageError | RuntimeException unavailable) {
            // Same-version older Core builds must not interrupt the existing heartbeat.
        }
        JsonObject missing = new JsonObject();
        missing.addProperty("available", false);
        return missing;
    }

    static JsonObject encode(PlayerSyncApi.Snapshot snapshot) {
        JsonObject out = new JsonObject();
        out.addProperty("available", true);
        out.addProperty("mode", snapshot.mode().name());
        out.addProperty("status", snapshot.status().name());
        out.addProperty("intervalSeconds", snapshot.intervalSeconds());
        var switches = snapshot.groups();
        JsonObject groups = new JsonObject();
        groups.addProperty("vanilla", switches.vanilla());
        groups.addProperty("sre", switches.sre());
        groups.addProperty("lottery", switches.lottery());
        groups.addProperty("matches", switches.matches());
        groups.addProperty("extras", switches.extras());
        out.add("groups", groups);
        snapshot.lastExchange().ifPresent(exchange -> {
            JsonObject last = new JsonObject();
            last.addProperty("route", exchange.route().name());
            last.addProperty("completedAtEpochMs", exchange.completedAtEpochMs());
            last.addProperty("uploaded", exchange.uploaded());
            last.addProperty("applied", exchange.applied());
            last.addProperty("deferred", exchange.deferred());
            last.addProperty("errors", exchange.errors());
            out.add("lastExchange", last);
        });
        return out;
    }
}
