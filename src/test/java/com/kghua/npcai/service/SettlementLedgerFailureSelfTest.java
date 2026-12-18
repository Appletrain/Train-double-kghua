package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.WebException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicInteger;

/** Drives the production ledger/transaction and real temp-file failures, not a duplicate state model. */
public final class SettlementLedgerFailureSelfTest {
    private static final String OP = "skin.burn";
    private static final String PARAMS = "burn|synthetic-player|knife|synthetic_skin|1";
    private static final String DIGEST = SettlementLedger.sha256(PARAMS);

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("settlement-failure-test-");
        try {
            corruptionClosesWrites(root);
            candidatePublication(root);
            transactionFailures(root);
            crateDeliveryRequiresDebit(root);
            commitFailureSurvivesReload(root);
            checkpointFailureRunsNoApi(root);
            interruptedAndCommittedCannotAbort(root);
            retainsOldKeys(root);
            missingExternalIds(root);
            invalidMutationNumbers(root);
            pendingCumulativeRepair(root);
            legacyQueueEvidence(root);
            corruptHistoryCannotErasePendingEvidence(root);
            cumulativeStoreFailures(root);
            oldWorldTransactionCannotTouchNewWorld(root);
        } finally {
            NpcAiPaths.setTestRoot(null);
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void crateDeliveryRequiresDebit(Path base) throws Exception {
        bind(base, "crate-delivery");
        var buyer = java.util.UUID.randomUUID();
        var seller = java.util.UUID.randomUUID();
        var item = net.minecraft.resources.ResourceLocation.parse("habitrain_lottery:crate_test");
        var changes = new java.util.ArrayList<>(java.util.List.of(
                new CrateTradeService.Mutation(buyer, item, 1),
                new CrateTradeService.Mutation(seller, item, -1)));
        AtomicInteger grants = new AtomicInteger();
        for (String scenario : java.util.List.of("unreadable", "empty", "failed", "success")) {
            var tx = SettlementLedger.start("crate.transfer", scenario, scenario);
            CheckedAction transfer = () -> tx.execute(() -> {
                CrateTradeService.apply(tx, changes, uuid -> {
                    if (uuid.equals(seller) && scenario.equals("unreadable")) return java.util.Optional.empty();
                    return java.util.Optional.of(uuid.equals(buyer) || scenario.equals("empty")
                            ? java.util.Map.of() : java.util.Map.of(item.toString(), 1));
                }, change -> {
                    if (change.delta() > 0) return grants.incrementAndGet();
                    if (scenario.equals("failed")) throw new WebException("E_INTERNAL", "injected debit failure");
                    return 0;
                });
                tx.commit("ok");
                return true;
            });
            switch (scenario) {
                case "unreadable" -> expect("E_INTERNAL", transfer);
                case "empty" -> expect("E_NO_ITEM", transfer);
                case "failed" -> expect("E_RECONCILIATION", transfer);
                default -> transfer.run();
            }
            require(grants.get() == (scenario.equals("success") ? 1 : 0), "premature crate delivery");
        }
        System.out.println("T28 unavailable, empty, rejected debit and debit-before-grant passed");
    }

    private static void corruptionClosesWrites(Path base) throws Exception {
        String valid = entry("old", "COMMITTED", DIGEST).toString();
        String[] corrupt = {
            "{", "null", "[]", "{}", "{\"version\":1}",
            "{\"version\":3,\"entries\":[]}", "{\"version\":1.5,\"entries\":[]}",
            "{\"version\":1,\"entries\":[null]}",
            "{\"version\":1,\"entries\":[{}]}",
            "{\"version\":1,\"entries\":[" + valid + "," + valid + "]}",
            "{\"version\":1,\"entries\":[" + entry("bad-status", "UNKNOWN", DIGEST) + "]}",
            "{\"version\":1,\"entries\":[" + valid.replace("skin.burn:old", "wrong-key") + "]}"
        };
        for (int i = 0; i < corrupt.length; i++) {
            Path root = bind(base, "corrupt-" + i);
            Path file = root.resolve("settlement_ledger.json");
            Files.writeString(file, corrupt[i]);
            expect("E_INTERNAL", () -> SettlementLedger.begin(OP, "new", DIGEST));
            expect("E_INTERNAL", () -> SettlementLedger.begin(OP, "another", DIGEST));
            require(!SettlementLedger.abortCleanly(OP, "old"), "corrupt ledger must not be rewritten by abort");
            require(!SettlementLedger.markNeedsReconciliation(OP, "old", "test"), "corrupt ledger must not be rewritten by marker");
            require(Files.readString(file).equals(corrupt[i]), "corrupt file must be preserved byte-for-byte");
        }
        Path root = bind(base, "unreadable-file");
        Files.createDirectory(root.resolve("settlement_ledger.json"));
        expect("E_INTERNAL", () -> SettlementLedger.begin(OP, "new", DIGEST));
        require(Files.isDirectory(root.resolve("settlement_ledger.json")), "unreadable path must not be replaced");
        root = bind(base, "dangling-ledger");
        Path link = root.resolve("settlement_ledger.json");
        Files.createSymbolicLink(link, Path.of("missing-ledger-target"));
        expect("E_INTERNAL", () -> SettlementLedger.begin(OP, "new", DIGEST));
        require(Files.isSymbolicLink(link), "Dangling ledger link must not be replaced as if absent");
    }

    private static void candidatePublication(Path base) throws Exception {
        Path root = bind(base, "begin-write-failure");
        require(SettlementLedger.getEntry(OP, "new") == null, "load empty ledger first");
        Path file = root.resolve("settlement_ledger.json");
        Files.createDirectory(file);
        expect("E_INTERNAL", () -> SettlementLedger.begin(OP, "new", DIGEST));
        require(SettlementLedger.getEntry(OP, "new") == null, "failed begin must not publish an in-memory entry");
        Files.delete(file);
        expect("E_INTERNAL", () -> SettlementLedger.begin(OP, "new", DIGEST));
        NpcAiPaths.resetCaches();
        SettlementLedger.begin(OP, "new", DIGEST);
        try (BlockedFile ignored = new BlockedFile(file)) {
            require(!SettlementLedger.abortCleanly(OP, "new"), "failed abort must be reported");
            require(SettlementLedger.getEntry(OP, "new") != null, "failed abort must keep memory intent");
        }
        NpcAiPaths.resetCaches();
        expect("E_CONFLICT", () -> SettlementLedger.begin(OP, "new", DIGEST));
    }

    private static void transactionFailures(Path base) throws Exception {
        bind(base, "transaction-failures");
        SettlementLedger.Transaction preflight = SettlementLedger.start(OP, "preflight", PARAMS);
        expect("E_NOT_FOUND", () -> preflight.execute(() -> { throw new WebException("E_NOT_FOUND", "no asset"); }));
        require(SettlementLedger.getEntry(OP, "preflight") == null, "read-only preflight may be aborted");
        SettlementLedger.Transaction runtime = SettlementLedger.start(OP, "runtime-preflight", PARAMS);
        expect("E_INTERNAL", () -> runtime.execute(() -> { throw new IllegalStateException("read failed"); }));
        require(SettlementLedger.getEntry(OP, "runtime-preflight") == null, "unexpected preflight exception is still read-only");

        AtomicInteger writes = new AtomicInteger();
        String[] operations = {"skin.burn", "skin.gift", "trade.buy", "skin.purchase", "cards.transfer", "crate.transfer", "skin.grant"};
        for (String operation : operations) {
            String id = operation + "-failed";
            SettlementLedger.Transaction tx = SettlementLedger.start(operation, id, PARAMS);
            expect("E_RECONCILIATION", () -> tx.execute(() -> {
                tx.checkpoint("plan:before=3;receiverBefore=0");
                tx.mutate("first.write", () -> { writes.incrementAndGet(); return 1; });
                tx.mutate("second.write", () -> {
                    writes.incrementAndGet();
                    throw new WebException("E_INTERNAL", "API failed after writing");
                });
                tx.commit("unreachable");
                return null;
            }));
            SettlementLedger.Entry saved = SettlementLedger.getEntry(operation, id);
            require("NEEDS_RECONCILIATION".equals(saved.status), "WebException after attempted write must be retained");
            require(saved.parameters.equals(PARAMS), "retain canonical parameters, not just a hash");
            require(saved.phase.equals("attempt:second.write"), "retain failing stage");
            require(saved.progress.contains("returned:first.write") && saved.progress.contains("plan:before=3"), "retain complete progress/before values");
            require(saved.note.contains("API failed after writing"), "retain failure detail");
            require(!SettlementLedger.abortCleanly(operation, id), "cannot clean-abort uncertain writes");
            expect("E_CONFLICT", () -> SettlementLedger.start(operation, id, PARAMS));
        }
        require(writes.get() == operations.length * 2, "no inverse/repeated writes during error cleanup");

        SettlementLedger.Transaction thrown = SettlementLedger.start(OP, "unchecked-write", PARAMS);
        expect("E_RECONCILIATION", () -> thrown.execute(() -> {
            thrown.mutate("unchecked", () -> { throw new IllegalStateException("unknown write outcome"); });
            return null;
        }));
        SettlementLedger.Transaction success = SettlementLedger.start(OP, "success", PARAMS);
        int value = success.execute(() -> {
            int result = success.mutate("verified-intent", () -> {
                SettlementLedger.Entry intent = SettlementLedger.getEntry(OP, "success");
                require(intent.mutationAttempted && "attempt:verified-intent".equals(intent.phase), "intent must precede API");
                JsonObject persisted = JsonParser.parseString(Files.readString(
                    NpcAiPaths.resolve("settlement_ledger.json"))).getAsJsonObject();
                require(persisted.toString().contains("attempt:verified-intent"), "intent must be durable before API");
                return 7;
            });
            success.commit("result=" + result);
            success.afterCommit("broken-notice", () -> { throw new IllegalStateException("notification failed"); });
            return result;
        });
        require(value == 7, "post-commit notification failure cannot change transaction result");
        expect("E_CONFLICT", () -> success.mutate("late-write", () -> writes.incrementAndGet()));
        require(SettlementLedger.start(OP, "success", PARAMS).duplicate(), "committed result must deduplicate");
        SettlementLedger.Entry detached = SettlementLedger.getEntry(OP, "success");
        detached.status = "IN_PROGRESS";
        require("COMMITTED".equals(SettlementLedger.getEntry(OP, "success").status), "getEntry must be a defensive copy");
    }

    private static void commitFailureSurvivesReload(Path base) throws Exception {
        Path root = bind(base, "commit-write-failure");
        SettlementLedger.Transaction tx = SettlementLedger.start(OP, "commit-failed", PARAMS);
        AtomicInteger writes = new AtomicInteger();
        expect("E_RECONCILIATION", () -> tx.execute(() -> {
            tx.mutate("asset.release", () -> writes.incrementAndGet());
            try (BlockedFile ignored = new BlockedFile(root.resolve("settlement_ledger.json"))) {
                tx.commit("remaining=0");
            }
            return null;
        }));
        require(writes.get() == 1, "commit failure cannot retry or undo asset write");
        require(!"COMMITTED".equals(SettlementLedger.getEntry(OP, "commit-failed").status), "failed commit must never publish COMMITTED");
        require(!SettlementLedger.abortCleanly(OP, "commit-failed"), "failed commit cannot be aborted");
        NpcAiPaths.resetCaches();
        require("NEEDS_RECONCILIATION".equals(SettlementLedger.getEntry(OP, "commit-failed").status), "reload must retain reconciliation marker");
        expect("E_CONFLICT", () -> SettlementLedger.start(OP, "commit-failed", PARAMS));
        expect("E_VALIDATION", () -> SettlementLedger.start(OP, "commit-failed", "different parameters"));
    }

    private static void checkpointFailureRunsNoApi(Path base) throws Exception {
        Path root = bind(base, "checkpoint-write-failure");
        SettlementLedger.Transaction tx = SettlementLedger.start(OP, "checkpoint-failed", PARAMS);
        AtomicInteger writes = new AtomicInteger();
        try (BlockedFile ignored = new BlockedFile(root.resolve("settlement_ledger.json"))) {
            expect("E_RECONCILIATION", () -> tx.execute(() -> {
                tx.mutate("must-not-run", () -> writes.incrementAndGet());
                return null;
            }));
        }
        require(writes.get() == 0, "failed write-ahead checkpoint must not call asset API");
        require("IN_PROGRESS".equals(SettlementLedger.getEntry(OP, "checkpoint-failed").status), "failed marker leaves last durable intent intact");
        NpcAiPaths.resetCaches();
        expect("E_CONFLICT", () -> SettlementLedger.start(OP, "checkpoint-failed", PARAMS));
    }

    private static void interruptedAndCommittedCannotAbort(Path base) throws Exception {
        Path root = bind(base, "restart");
        SettlementLedger.begin(OP, "crashed", DIGEST);
        NpcAiPaths.resetCaches();
        require("NEEDS_RECONCILIATION".equals(SettlementLedger.getEntry(OP, "crashed").status), "restart must convert unfinished intent");
        require(!SettlementLedger.abortCleanly(OP, "crashed"), "cannot delete recovered uncertainty");
        SettlementLedger.begin(OP, "done", DIGEST);
        SettlementLedger.commit(OP, "done", "completed");
        require(!SettlementLedger.abortCleanly(OP, "done"), "cannot abort committed dedup key");
        require(!SettlementLedger.markNeedsReconciliation(OP, "done", "late notice failure"), "cannot downgrade committed result");
        NpcAiPaths.resetCaches();
        require(SettlementLedger.begin(OP, "done", DIGEST) == SettlementLedger.BeginOutcome.DUPLICATE, "commit persists across reload");
        // Recovery persistence must fail closed too, not authorize writes with an unpersisted recovered map.
        Path recovery = bind(base, "recovery-failure");
        SettlementLedger.begin(OP, "pending", DIGEST);
        try (BlockedFile ignored = new BlockedFile(recovery.resolve("settlement_ledger.json"))) {
            NpcAiPaths.resetCaches();
            expect("E_INTERNAL", () -> SettlementLedger.begin(OP, "new", DIGEST));
        }
        expect("E_INTERNAL", () -> SettlementLedger.begin(OP, "new", DIGEST));
        require(Files.isRegularFile(root.resolve("settlement_ledger.json")), "other world's file remains intact");
    }

    private static void retainsOldKeys(Path base) throws Exception {
        Path root = bind(base, "retention");
        JsonObject ledger = new JsonObject();
        ledger.addProperty("version", 1);
        JsonArray entries = new JsonArray();
        for (int i = 0; i < 10_001; i++) entries.add(entry("old-" + i, "COMMITTED", DIGEST));
        ledger.add("entries", entries);
        Files.writeString(root.resolve("settlement_ledger.json"), ledger.toString());
        SettlementLedger.begin(OP, "newest", DIGEST);
        SettlementLedger.commit(OP, "newest", "done");
        NpcAiPaths.resetCaches();
        require(SettlementLedger.begin(OP, "old-0", DIGEST) == SettlementLedger.BeginOutcome.DUPLICATE, "oldest key must survive old 10,000 threshold");
        require(SettlementLedger.begin(OP, "old-10000", DIGEST) == SettlementLedger.BeginOutcome.DUPLICATE, "newest fixture key also retained");
        JsonObject persisted = JsonParser.parseString(Files.readString(root.resolve("settlement_ledger.json"))).getAsJsonObject();
        require(persisted.getAsJsonArray("entries").size() == 10_002, "no count based eviction");
    }

    private static void missingExternalIds(Path base) throws Exception {
        Path root = bind(base, "missing-identities");
        JsonObject empty = new JsonObject();
        expect("E_VALIDATION", () -> SkinBurnService.burn(null, empty));
        expect("E_VALIDATION", () -> SkinGiftService.gift(null, empty));
        expect("E_VALIDATION", () -> SkinPurchaseService.purchase(null, empty));
        expect("E_VALIDATION", () -> SkinGrantService.grant(null, empty));
        expect("E_VALIDATION", () -> CardTradeService.transfer(null, empty));
        expect("E_VALIDATION", () -> CrateTradeService.transfer(null, empty));
        expect("E_VALIDATION", () -> TradeService.buy(null, "SyntheticBuyer", "SyntheticSeller", "knife", "skin", 1, true, null, 1));
        expect("E_VALIDATION", () -> TradeService.repair(empty));
        JsonObject legacy = TradeService.buyForQueue(null, null, "SyntheticSeller", "knife", "skin", 1, true, 1);
        require(legacy.get("queued").getAsBoolean() && legacy.get("needsReconciliation").getAsBoolean(),
            "legacy queue must preserve evidence without applying or marking settled");
        require(Files.notExists(root.resolve("settlement_ledger.json")), "missing identities must be rejected before storage/assets");
    }

    private static void invalidMutationNumbers(Path base) throws Exception {
        Path root = bind(base, "invalid-mutation-numbers");
        String[] invalid = {"null", "true", "\"2\"", "[]", "{}", "1.5", "4294967297", "9223372036854775808"};
        for (String raw : invalid) {
            JsonObject args = JsonParser.parseString("{\"quantity\":" + raw + "}").getAsJsonObject();
            expect("E_VALIDATION", () -> SettlementArguments.integer(args, "quantity", 1));
            args.addProperty("settleId", "invalid-number");
            args.addProperty("gameId", "SyntheticSeller");
            args.addProperty("fromGameId", "SyntheticSeller");
            args.addProperty("toGameId", "SyntheticBuyer");
            args.addProperty("sellerGameId", "SyntheticSeller");
            args.addProperty("type", "knife");
            args.addProperty("skin", "synthetic_skin");
            args.addProperty("price", 1);
            expect("E_VALIDATION", () -> SkinBurnService.burn(null, args));
            expect("E_VALIDATION", () -> SkinGiftService.gift(null, args));
            expect("E_VALIDATION", () -> new com.kghua.npcai.webbridge.handlers.TradeHandler().handle(null, "trade.buy", args));
        }
        JsonObject args = JsonParser.parseString("{\"price\":1.25}").getAsJsonObject();
        args.addProperty("gameId", "SyntheticBuyer");
        expect("E_VALIDATION", () -> new com.kghua.npcai.webbridge.handlers.TradeHandler().handle(null, "trade.buy", args));
        require(SettlementArguments.integer(new JsonObject(), "quantity", 1) == 1, "Absent optional quantity still defaults to one");
        require(Files.notExists(root.resolve("settlement_ledger.json")), "Bad numeric requests must not reach asset intents");
    }

    private static void pendingCumulativeRepair(Path base) throws Exception {
        bind(base, "repair-pending");
        String prefix = "repair|synthetic-uuid|knife|synthetic_skin|";
        SettlementLedger.Transaction tx = SettlementLedger.start("trade.repair", "checkpoint-1", prefix + "1");
        expect("E_RECONCILIATION", () -> tx.execute(() -> {
            tx.mutate("copies", () -> { throw new WebException("E_INTERNAL", "uncertain"); });
            return null;
        }));
        expect("E_RECONCILIATION", () -> SettlementLedger.requireNoPending("trade.repair", prefix));
        SettlementLedger.requireNoPending("trade.repair", "repair|other-player|");
    }

    private static void legacyQueueEvidence(Path base) throws Exception {
        Path root = bind(base, "legacy-queue");
        JsonArray queued = new JsonArray();
        for (int i = 0; i < 501; i++) {
            JsonObject entry = new JsonObject();
            entry.addProperty("buyerGameId", "SyntheticBuyer");
            entry.addProperty("sellerGameId", "SyntheticSeller");
            entry.addProperty("type", "knife");
            entry.addProperty("skin", "synthetic_skin");
            entry.addProperty("price", 1);
            entry.addProperty("ts", i + 1);
            entry.addProperty("status", "queued");
            queued.add(entry);
        }
        Files.writeString(root.resolve("pending_trades.json"), queued.toString());
        PendingTradeQueue.recordDone("SyntheticBuyer", "SyntheticSeller", "knife", "synthetic_skin", 1, "history-only", 1);
        require(PendingTradeQueue.audit().get("count").getAsInt() == 501, "capacity trimming must not evict unresolved legacy evidence");
        JsonObject reset = PendingTradeQueue.reset();
        require(reset.get("preservedPending").getAsInt() == 501, "admin reset must preserve unresolved legacy evidence");
        NpcAiPaths.resetCaches();
        require(PendingTradeQueue.audit().get("count").getAsInt() == 501, "pending evidence must survive reload");
    }

    private static void corruptHistoryCannotErasePendingEvidence(Path base) throws Exception {
        String[] corrupt = {"{", "null", "[null]", "[{}]", "[{\"buyerGameId\":\"SyntheticBuyer\"}]"};
        for (int i = 0; i < corrupt.length; i++) {
            Path root = bind(base, "history-corrupt-" + i);
            Path file = root.resolve("pending_trades.json");
            Files.writeString(file, corrupt[i]);
            expectStorageFailure(() -> PendingTradeQueue.recordDone(
                "SyntheticBuyer", "SyntheticSeller", "knife", "synthetic_skin", 1, "new-history", 1));
            expectStorageFailure(PendingTradeQueue::reset);
            require(Files.readString(file).equals(corrupt[i]), "History append/reset must not replace corrupt pending evidence");
        }
        Path root = bind(base, "history-write-failure");
        Path file = root.resolve("pending_trades.json");
        PendingTradeQueue.recordDone("SyntheticBuyer", "SyntheticSeller", "knife", "synthetic_skin", 1, "old-history", 1);
        String before = Files.readString(file);
        try (BlockedFile ignored = new BlockedFile(file)) {
            expectStorageFailure(() -> PendingTradeQueue.recordDone(
                "SyntheticBuyer", "SyntheticSeller", "knife", "synthetic_skin", 1, "failed-history", 1));
        }
        expectStorageFailure(PendingTradeQueue::audit);
        require(Files.readString(file).equals(before), "Failed history write must preserve original file");
        NpcAiPaths.resetCaches();
        require(PendingTradeQueue.audit().get("count").getAsInt() == 1, "Failed candidate must not appear after reload");
    }

    private static void expectStorageFailure(CheckedAction action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected unavailable history");
        } catch (IllegalStateException expected) {
            // File evidence is locked until an explicit reload/reconciliation.
        }
    }

    private static void cumulativeStoreFailures(Path base) throws Exception {
        Path root = bind(base, "cumulative-store");
        require(TradeRepairStore.ready(), "initial cumulative credentials ready");
        java.util.UUID account = new java.util.UUID(0, 17);
        com.kghua.npcai.data.PlayerNameIndex.remember("SyntheticCase", account);
        require(TradeRepairStore.record("SyntheticCase|knife|skin", 4), "Legacy display-name checkpoint persists");
        require(TradeRepairStore.appliedSold(com.kghua.npcai.webbridge.OfflineUuid.of("syntheticcase"), "knife", "skin") == 4,
            "Casing/aliases resolving to the same account must retain legacy cumulative checkpoint");
        require(TradeRepairStore.record("synthetic|knife|skin", 1), "initial cumulative record persists");
        try (BlockedFile ignored = new BlockedFile(root.resolve("trade_repair.json"))) {
            require(!TradeRepairStore.record("synthetic|knife|skin", 2), "failed cumulative write reported");
            require(TradeRepairStore.appliedSold("synthetic|knife|skin") == 1, "failed cumulative write must not publish memory");
            require(!TradeRepairStore.ready(), "failed cumulative store must close writes");
        }
        NpcAiPaths.resetCaches();
        require(TradeRepairStore.appliedSold("synthetic|knife|skin") == 1, "disk retains original cumulative value");
        for (String invalid : new String[]{"null", "{\"synthetic|knife|skin\":1.5}",
                "{\"synthetic|knife|skin\":\"1\"}", "{\"synthetic|knife|skin\":4294967297}"}) {
            Files.writeString(root.resolve("trade_repair.json"), invalid);
            NpcAiPaths.resetCaches();
            require(!TradeRepairStore.ready(), "Malformed cumulative credentials must not be rounded or treated as empty");
            require(Files.readString(root.resolve("trade_repair.json")).equals(invalid), "Invalid cumulative credentials must remain untouched");
        }
    }

    private static void oldWorldTransactionCannotTouchNewWorld(Path base) throws Exception {
        Path oldWorld = bind(base, "transaction-old-world");
        SettlementLedger.Transaction old = SettlementLedger.start(OP, "same-id", PARAMS);
        bind(base, "transaction-new-world");
        SettlementLedger.Transaction current = SettlementLedger.start(OP, "same-id", PARAMS);
        AtomicInteger writes = new AtomicInteger();
        expect("E_CONFLICT", () -> old.execute(() -> {
            old.mutate("stale", () -> writes.incrementAndGet());
            old.commit("stale");
            return null;
        }));
        require(writes.get() == 0, "stale world transaction cannot invoke assets");
        require("IN_PROGRESS".equals(SettlementLedger.getEntry(OP, "same-id").status), "stale transaction cannot abort or mark new world key");
        current.execute(() -> { current.commit("new-world"); return null; });
        NpcAiPaths.setTestRoot(oldWorld);
        require("NEEDS_RECONCILIATION".equals(SettlementLedger.getEntry(OP, "same-id").status), "old world's only intent stays intact");
    }

    private static JsonObject entry(String id, String status, String digest) {
        JsonObject entry = new JsonObject();
        entry.addProperty("key", OP + ":" + id);
        entry.addProperty("operation", OP);
        entry.addProperty("settleId", id);
        entry.addProperty("digest", digest);
        entry.addProperty("status", status);
        entry.addProperty("createdAt", 1L);
        entry.addProperty("updatedAt", 1L);
        entry.addProperty("note", "legacy fixture");
        return entry;
    }

    private static Path bind(Path base, String name) throws Exception {
        Path root = Files.createDirectory(base.resolve(name));
        NpcAiPaths.setTestRoot(root);
        return root;
    }

    /** Deterministically fail atomic replacement without permissions/OS-specific read-only bits. */
    private static final class BlockedFile implements AutoCloseable {
        private final Path file;
        private final Path held;
        BlockedFile(Path file) throws Exception {
            this.file = file;
            this.held = file.resolveSibling(file.getFileName() + ".held");
            Files.move(file, held);
            Files.createDirectory(file);
            Files.writeString(file.resolve("blocker"), "test-only");
        }
        public void close() throws Exception {
            Files.delete(file.resolve("blocker"));
            Files.delete(file);
            Files.move(held, file);
        }
    }

    @FunctionalInterface
    private interface CheckedAction { void run() throws Exception; }

    private static void expect(String code, CheckedAction action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected " + code);
        } catch (WebException expected) {
            require(code.equals(expected.code), "Expected " + code + " but got " + expected.code);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
