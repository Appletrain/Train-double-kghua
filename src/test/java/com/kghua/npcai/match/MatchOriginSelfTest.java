package com.kghua.npcai.match;

import io.wifi.starrailexpress.contract.record.MatchRecordStorageSpi;

import java.util.UUID;

/** Verifies MatchOrigin UUID tagging preserves low 96 bits and integrates with SRE ALLOCATE_ID without mutating BEFORE_STORE. */
public final class MatchOriginSelfTest {
    public static void main(String[] args) {
        String raw = "b344579e-1d6d-4378-b681-c041a7efa2fb";
        String red = MatchOrigin.tagMatchId("habitatrain", raw);
        String green = MatchOrigin.tagMatchId("habitatrain_new", raw);
        require("ac01c0de-1d6d-4378-b681-c041a7efa2fb".equals(red), "unexpected red tag: " + red);
        require("ac02c0de-1d6d-4378-b681-c041a7efa2fb".equals(green), "unexpected green tag: " + green);
        require(MatchOrigin.originOf(red) == 'R', "expected R origin");
        require(MatchOrigin.originOf(green) == 'G', "expected G origin");
        require(MatchOrigin.originOf(raw) == 0, "expected untagged origin");
        require("not-a-uuid".equals(MatchOrigin.tagMatchId("habitatrain", "not-a-uuid")), "non-uuid changed");

        // Idempotence: tagging an already-tagged UUID keeps the exact same value.
        require(red.equals(MatchOrigin.tagMatchId("habitatrain", red)), "red tag not idempotent");
        require(green.equals(MatchOrigin.tagMatchId("habitatrain_new", green)), "green tag not idempotent");

        // Registering on ALLOCATE_ID causes MatchRecordStorageSpi.allocateMatchId to emit tagged UUIDs directly.
        MatchRecordStorageSpi.ALLOCATE_ID.register((world, fallback) -> MatchOrigin.tagMatchId("habitatrain_new", fallback));
        UUID allocated = MatchRecordStorageSpi.allocateMatchId(null);
        require(MatchOrigin.originOf(allocated.toString()) == 'G', "ALLOCATE_ID did not produce green-tagged UUID: " + allocated);

        // BEFORE_STORE must keep the replay-allocated UUID intact.
        String resolved = MatchRecordStorageSpi.BEFORE_STORE.invoker().resolveMatchId(null, allocated.toString());
        require(allocated.toString().equals(resolved), "BEFORE_STORE mutated allocated UUID: " + resolved);

        System.out.println("MatchOriginSelfTest passed");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
