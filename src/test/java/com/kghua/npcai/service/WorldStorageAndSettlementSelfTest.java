package com.kghua.npcai.service;

import com.cowboymod.game.KRewardQueue;
import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.data.PlayerNameIndex;
import com.kghua.npcai.data.Questionnaire;
import com.kghua.npcai.data.QuestionnaireStorage;
import com.kghua.npcai.data.TeleportPoint;
import com.kghua.npcai.data.TeleportPointStorage;
import com.kghua.npcai.data.TitleStorage;
import com.kghua.npcai.webbridge.WebException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public final class WorldStorageAndSettlementSelfTest {
    public static void main(String[] args) throws Exception {
        Path world1 = Files.createTempDirectory("npcai-world1-");
        Path world2 = Files.createTempDirectory("npcai-world2-");
        try {
            com.kghua.npcai.data.LegacyMigrationSelfTest.run(world1.resolve("migration"));

            // 1) World save isolation across two singleplayer worlds
            NpcAiPaths.setTestRoot(world1);
            UUID alice = UUID.randomUUID();
            PlayerNameIndex.remember("AliceCase", alice);
            TitleStorage.TitleSetting ts = new TitleStorage.TitleSetting();
            ts.simpleTitle = "VIP";
            ts.appliedTeamName = "AliceCase";
            TitleStorage.put(alice, ts);

            TeleportPointStorage.addPoint(new TeleportPoint("bridge", 10, 64, 10, System.currentTimeMillis(), "其他"));

            Questionnaire q = new Questionnaire(UUID.randomUUID());
            q.setTitle("World 1 Survey");
            q.setQuestions(List.of("Q1"));
            q.setCreatedAt(System.currentTimeMillis());
            require(QuestionnaireStorage.save(q), "World1 questionnaire save should succeed");
            KRewardQueue.enqueue("round-w1", "good", List.of("AliceCase"));
            AtomicFiles.flushAsync();

            require(Files.isRegularFile(world1.resolve("players_index.json")), "World1 player index missing");
            require(Files.isRegularFile(world1.resolve("player_titles.json")), "World1 title file missing");
            require(Files.isRegularFile(world1.resolve("teleport_points.json")), "World1 teleport file missing");
            require(Files.isRegularFile(world1.resolve("kreward_pending.json")), "World1 kreward queue missing");

            // Switch to world2 -> caches must clear and see zero entries from world1
            NpcAiPaths.setTestRoot(world2);
            require(PlayerNameIndex.lookup("alicecase") == null, "World2 leaked player index from World1");
            require(TitleStorage.get(alice) == null, "World2 leaked titles from World1");
            require(TeleportPointStorage.getPoints().isEmpty(), "World2 leaked teleport points from World1");
            require(QuestionnaireStorage.loadAll().isEmpty(), "World2 leaked questionnaires from World1");
            require(KRewardQueue.pendingCount() == 0, "World2 leaked kreward queue from World1");

            // Switch back to world1 -> persisted data reloads cleanly
            NpcAiPaths.setTestRoot(world1);
            require(PlayerNameIndex.lookup("ALICECASE") != null
                && PlayerNameIndex.lookup("ALICECASE").uuid().equals(alice), "World1 index failed reload");
            require(TitleStorage.get(alice) != null && "VIP".equals(TitleStorage.get(alice).simpleTitle),
                "World1 title failed reload");
            require(KRewardQueue.pendingCount() == 1, "World1 kreward queue failed reload");
            require(KRewardQueue.ack("round-w1") && KRewardQueue.pendingCount() == 0, "KRewardQueue ack failed");

            // 2) SettlementLedger durability, replay dedup, digest guard, abort, and crash recovery
            String op = "trade.buy";
            String settleId = "settle-001";
            String digest = SettlementLedger.sha256("buy|alice|bob|knife|yiyi|100|1");
            require(SettlementLedger.begin(op, settleId, digest) == SettlementLedger.BeginOutcome.PROCEED,
                "First begin must proceed");
            SettlementLedger.commit(op, settleId, "done");
            require(SettlementLedger.begin(op, settleId, digest) == SettlementLedger.BeginOutcome.DUPLICATE,
                "Second begin with same digest must return DUPLICATE");

            boolean digestRejected = false;
            try {
                SettlementLedger.begin(op, settleId, SettlementLedger.sha256("tampered"));
            } catch (WebException expected) {
                digestRejected = "E_VALIDATION".equals(expected.code);
            }
            require(digestRejected, "Mismatched request digest must be rejected");

            // Replay a committed transfer with no live catalog or server. Never touch inventory.
            var order = com.google.gson.JsonParser.parseString("""
                {"settleId":"retired-order","items":[{"gameId":"Alice","kind":"crate","crateId":"retired","delta":-1}]}
                """).getAsJsonObject();
            var completed = SettlementLedger.start("crate.transfer", "retired-order", "crates|Alice:crate:retired:-1");
            completed.commit("items=1");
            NpcAiPaths.resetCaches();
            var replay = CrateTradeService.transfer(null, order);
            require(replay.get("duplicate").getAsBoolean() && !replay.get("applied").getAsBoolean(),
                    "A committed order must be recognized without a live crate catalog");
            order.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("delta", -2);
            try {
                CrateTradeService.transfer(null, order);
                throw new AssertionError("Different transfer accepted against a completed order");
            } catch (WebException expected) {
                require("E_VALIDATION".equals(expected.code), "Digest mismatch must precede catalog lookup");
            }

            // Simulate clean abort after preflight error -> allows retry
            String retryId = "settle-retry";
            String retryDigest = SettlementLedger.sha256("burn|alice|revolver|kg|1");
            require(SettlementLedger.begin("skin.burn", retryId, retryDigest) == SettlementLedger.BeginOutcome.PROCEED,
                "Retry id should start clean");
            SettlementLedger.abortCleanly("skin.burn", retryId);
            require(SettlementLedger.begin("skin.burn", retryId, retryDigest) == SettlementLedger.BeginOutcome.PROCEED,
                "Cleanly aborted settleId must remain retryable");
            SettlementLedger.commit("skin.burn", retryId, "ok");

            // Simulate crash mid-IN_PROGRESS across reload -> becomes NEEDS_RECONCILIATION and blocks replay
            String crashedId = "settle-crash";
            String crashedDigest = SettlementLedger.sha256("cards|crashed");
            require(SettlementLedger.begin("cards.transfer", crashedId, crashedDigest) == SettlementLedger.BeginOutcome.PROCEED,
                "Crashed begin should proceed initially");
            NpcAiPaths.resetCaches();
            SettlementLedger.Entry recovered = SettlementLedger.getEntry("cards.transfer", crashedId);
            require(recovered != null && SettlementLedger.Status.NEEDS_RECONCILIATION.name().equals(recovered.status),
                "Interrupted IN_PROGRESS must transition to NEEDS_RECONCILIATION on reload");
            boolean blockedReplay = false;
            try {
                SettlementLedger.begin("cards.transfer", crashedId, crashedDigest);
            } catch (WebException expected) {
                blockedReplay = "E_CONFLICT".equals(expected.code);
            }
            require(blockedReplay, "NEEDS_RECONCILIATION must reject blind replay");

            Path shared = world2.resolve("npctalltome");
            NpcAiPaths.setTestRoot(shared);
            var titles = com.kghua.npcai.data.NpcPlayerSync.TITLES;
            UUID other = UUID.randomUUID();
            TitleStorage.put(other, ts);
            titles.write(world2, alice, """
                {"simpleTitle":"Crew","appliedTeamName":"foreign"}
                """);
            require(TitleStorage.get(alice).appliedTeamName == null, "Imported foreign team ownership");
            require(titles.discover(world2).size() == 2, "Lost another player's title");
            require(titles.read(world2, alice).json().contains("Crew"), "Title cache not refreshed");
            titles.write(world2, alice, "{}");
            require(TitleStorage.get(alice) == null && TitleStorage.get(other) != null, "Title reset leaked");
            require(titles.reset(world2, alice) != null, "Missing reset marker");
        } finally {
            AtomicFiles.flushAsync();
            NpcAiPaths.setTestRoot(null);
            deleteRecursive(world1);
            deleteRecursive(world2);
        }
    }

    private static void deleteRecursive(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void require(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
