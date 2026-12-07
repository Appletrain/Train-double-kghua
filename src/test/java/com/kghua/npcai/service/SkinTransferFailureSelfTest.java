package com.kghua.npcai.service;

import com.google.gson.JsonObject;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.WebException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Exercises the exact transfer pipeline shared by skin.gift and trade.buy with failing API substitutes. */
public final class SkinTransferFailureSelfTest {
    private static final UUID GIVER = new UUID(0, 1);
    private static final UUID RECEIVER = new UUID(0, 2);

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("skin-transfer-test-");
        try {
            NpcAiPaths.setTestRoot(root);
            String[] operations = {"skin.gift", "trade.buy"};
            for (String operation : operations) {
                for (int failAt = 0; failAt < 5; failAt++) {
                    String id = operation + "-failure-" + failAt;
                    FakeWrites writes = new FakeWrites(failAt);
                    SettlementLedger.Transaction tx = SettlementLedger.start(operation, id, "synthetic-transfer|" + failAt);
                    try {
                        tx.execute(() -> {
                            SkinGiftService.transferSkins(GIVER, RECEIVER, "knife", "test_skin",
                                new SkinGiftService.TransferPlan(true, 1, false, 0, "test_skin", 1), tx, writes);
                            tx.commit("done");
                            return null;
                        });
                        throw new AssertionError("Expected uncertain failure at " + failAt);
                    } catch (WebException expected) {
                        require("E_RECONCILIATION".equals(expected.code), "failed side effect must be reconciliation, not clean retry");
                    }
                    SettlementLedger.Entry entry = SettlementLedger.getEntry(operation, id);
                    require("NEEDS_RECONCILIATION".equals(entry.status), "failure cannot erase key");
                    require(writes.calls.size() == failAt + 1, "no compensation guesses or subsequent mutations after failure");
                    require(entry.progress.contains("giverCopies=1") && entry.progress.contains("receiverCopies=0"), "retain both before states");
                    require(entry.phase.startsWith("attempt:"), "retain exact failed API phase");
                    if (failAt >= 2) require(writes.receiverUnlocked, "successful receiver grant must not be blindly reversed");
                    if (failAt >= 3) require(!writes.giverEquipped, "partial giver unequip retained for review");
                    if (failAt >= 4) require(!writes.giverUnlocked, "partial giver lock retained for review");
                    NpcAiPaths.resetCaches();
                    try {
                        SettlementLedger.start(operation, id, "synthetic-transfer|" + failAt);
                        throw new AssertionError("Reload must reject blind replay");
                    } catch (WebException expected) {
                        require("E_CONFLICT".equals(expected.code), "reloaded uncertain state must block replay");
                    }
                }
                FakeWrites success = new FakeWrites(-1);
                SettlementLedger.Transaction tx = SettlementLedger.start(operation, operation + "-success", "synthetic-success");
                JsonObject result = tx.execute(() -> {
                    JsonObject applied = SkinGiftService.transferSkins(GIVER, RECEIVER, "knife", "test_skin",
                        new SkinGiftService.TransferPlan(true, 1, false, 0, "test_skin", 1), tx, success);
                    tx.commit("done");
                    return applied;
                });
                require(result.get("remaining").getAsInt() == 0 && result.get("applied").getAsBoolean(), "successful zero-remaining path");
                require(success.calls.equals(List.of("receiver.unlock", "receiver.copies=1", "giver.unequip", "giver.lock", "giver.copies=0")), "production transfer order");
                require(success.receiverCopies == 1 && success.giverCopies == 0, "successful before/after counts");
                require(SettlementLedger.start(operation, operation + "-success", "synthetic-success").duplicate(), "successful dedup");
            }
            for (int failAt = 0; failAt < 3; failAt++) {
                FakeWrites burnWrites = new FakeWrites(failAt);
                String id = "burn-failure-" + failAt;
                SettlementLedger.Transaction burn = SettlementLedger.start("skin.burn", id, "synthetic-burn|" + failAt);
                try {
                    burn.execute(() -> {
                        SkinBurnService.release(GIVER, "knife", "test_skin", new SkinBurnService.Plan(true, 1, 1),
                            burn, burnWrites, true);
                        burn.commit("done");
                        return null;
                    });
                    throw new AssertionError("Expected ambiguous burn failure");
                } catch (WebException expected) {
                    require("E_RECONCILIATION".equals(expected.code), "burn release WebException cannot abort partial state");
                }
                require("NEEDS_RECONCILIATION".equals(SettlementLedger.getEntry("skin.burn", id).status), "burn retained");
                require(burnWrites.calls.size() == failAt + 1, "burn stops after failed stage");
            }
            FakeWrites partial = new FakeWrites(-1);
            SettlementLedger.Transaction tx = SettlementLedger.start("skin.gift", "partial-batch", "synthetic-partial");
            JsonObject result = tx.execute(() -> {
                JsonObject applied = SkinGiftService.transferSkins(GIVER, RECEIVER, "knife", "test_skin",
                    new SkinGiftService.TransferPlan(true, 5, true, 2, "test_skin", 2), tx, partial);
                tx.commit("done");
                return applied;
            });
            require(partial.calls.equals(List.of("receiver.copies=4", "giver.copies=3")), "partial batch must retain locks/equipment");
            require(result.get("remaining").getAsInt() == 3, "partial quantity result");
        } finally {
            NpcAiPaths.setTestRoot(null);
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static final class FakeWrites implements SkinGiftService.SkinWrites {
        private final int failAt;
        private final List<String> calls = new ArrayList<>();
        private boolean giverUnlocked = true;
        private boolean giverEquipped = true;
        private boolean receiverUnlocked;
        private int giverCopies = 1;
        private int receiverCopies;

        private FakeWrites(int failAt) { this.failAt = failAt; }

        private void returned(String stage) throws WebException {
            calls.add(stage);
            // Deliberately fail AFTER changing state: a false/error result is not proof of no write.
            if (calls.size() - 1 == failAt) throw new WebException("E_INTERNAL", "injected ambiguous API result");
        }
        public void unlock(UUID player, String type, String skin) throws WebException {
            require(player.equals(RECEIVER), "only receiver unlocks");
            receiverUnlocked = true;
            returned("receiver.unlock");
        }
        public void equipDefault(UUID player, String type) throws WebException {
            giverEquipped = false;
            returned("giver.unequip");
        }
        public void lock(UUID player, String type, String skin) throws WebException {
            giverUnlocked = false;
            returned("giver.lock");
        }
        public void setCopies(UUID player, String type, String skin, int count) throws WebException {
            if (player.equals(RECEIVER)) {
                receiverCopies = count;
                returned("receiver.copies=" + count);
            } else {
                giverCopies = count;
                returned("giver.copies=" + count);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
