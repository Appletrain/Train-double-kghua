package com.kghua.npcai.match;

import com.kghua.npcai.server.config.ConfigFileManager;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

/** Shared round identity must be stable within a round and distinct across worlds and resets. */
public final class RoundIdsSelfTest {
    public static void main(String[] args) throws Exception {
        // RoundIds reads WebConfig; isolate that production read from any real client config.
        var setRoot = ConfigFileManager.class.getDeclaredMethod("setConfigDirForTest", java.nio.file.Path.class);
        var reset = ConfigFileManager.class.getDeclaredMethod("resetForTest");
        setRoot.setAccessible(true);
        reset.setAccessible(true);
        setRoot.invoke(null, Files.createTempDirectory("round-ids-config-"));
        try {
            verifyRoundIds();
        } finally {
            reset.invoke(null);
        }
        System.out.println("RoundIdsSelfTest passed");
    }
    private static void verifyRoundIds() {
        Object worldA = new Object(), worldB = new Object();
        String rewardId = RoundIds.forRound(worldA);
        String matchId = RoundIds.forRound(worldA);
        require(rewardId.equals(matchId), "reward/match channels allocated different IDs");
        String other = RoundIds.forRound(worldB);
        require(!rewardId.equals(other), "worlds shared one round ID");
        RoundIds.resetRound(worldA);
        require(!rewardId.equals(RoundIds.forRound(worldA)), "next round reused ID");
        require(other.equals(RoundIds.forRound(worldB)), "world A reset changed world B ID");
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 1000; i++) require(ids.add(RoundIds.next()), "fresh allocator collided");
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
