package com.kghua.npcai.webbridge;

import com.google.gson.JsonParser;
import com.habitrain.core.api.PlayerSyncApi.*;
import java.util.Optional;

public final class PlayerSyncViewSelfTest {
    public static void main(String[] args) {
        var missing = PlayerSyncView.read(null);
        if (!missing.equals(JsonParser.parseString("{\"available\":false}"))) throw new AssertionError(missing);
        var groups = new Groups(true, false, true, false, true);
        var off = PlayerSyncView.encode(new Snapshot(Mode.OFF, Status.OFF, 30, groups, Optional.empty()));
        if (!off.get("available").getAsBoolean() || off.has("lastExchange")) throw new AssertionError(off);
        var last = new Exchange(Route.PEER, 1800000000000L, 0, 7, 2, 1);
        var failed = PlayerSyncView.encode(new Snapshot(Mode.AUTO, Status.ERROR, 5, groups, Optional.of(last)));
        // Strict allowlist, including no endpoint, token, revision, player data or raw errors.
        var expected = JsonParser.parseString("""
                {"available":true,"mode":"AUTO","status":"ERROR","intervalSeconds":5,
                 "groups":{"vanilla":true,"sre":false,"lottery":true,"matches":false,"extras":true},
                 "lastExchange":{"route":"PEER","completedAtEpochMs":1800000000000,
                                 "uploaded":0,"applied":7,"deferred":2,"errors":1}}
                """);
        if (!failed.equals(expected)) throw new AssertionError(failed);
    }
}
