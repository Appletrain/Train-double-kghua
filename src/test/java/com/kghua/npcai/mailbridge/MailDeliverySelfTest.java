package com.kghua.npcai.mailbridge;

import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.MailBindingStorage;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.data.Questionnaire;
import com.kghua.npcai.data.QuestionnaireStorage;
import com.kghua.npcai.service.QuestionnaireService;
import com.kghua.npcai.webbridge.WebException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** No real mailbox, website or server. Drives the same durable store and questionnaire service as production. */
public final class MailDeliverySelfTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000011");

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("mail-intents-selftest-");
        try {
            writeAheadAndRestart(root.resolve("write-ahead"));
            writeAfterFailure(root.resolve("write-after"));
            uncertainSendAndExpiry(root.resolve("uncertain"));
            rewardQueueFailure(root.resolve("coins"));
            responseGateIndependence(root.resolve("response-gate"));
            durableAnswerProof(root.resolve("answer-proof"));
            corruptedStoreAndConflict(root.resolve("corrupt"));
            danglingStorageLinks(root.resolve("dangling-links"));
            legacyAndUnavailableBridge(root.resolve("legacy"));
            attachmentLimits();
            handlerValidation(root.resolve("handlers"));
            questionnaireRecovery(root.resolve("questionnaire"));
            bindingProjectionFailure(root.resolve("binding-failure"));
            publicationProjectionFailure(root.resolve("publication-failure"));
            worldReset(root.resolve("world-reset"));
            System.out.println("MailDeliverySelfTest passed");
        } finally {
            NpcAiPaths.setTestRoot(null);
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static MailDeliveryStore.Payload payload(String operation, long expires, int coins) {
        return new MailDeliveryStore.Payload(operation, PLAYER, "SyntheticPlayer", "系统", "Test", "Body",
            0, expires, new int[]{2, 0, 0, 0}, 0, coins, "");
    }

    private static void writeAheadAndRestart(Path root) throws Exception {
        Files.createDirectories(root);
        Path file = root.resolve("intents.json");
        AtomicBoolean fail = new AtomicBoolean(true);
        AtomicInteger sends = new AtomicInteger();
        MailDeliveryStore store = new MailDeliveryStore(file, (path, json) -> {
            if (fail.get()) throw new IOException("injected write failure");
            AtomicFiles.writeString(path, json);
        }, () -> 10L);
        expectIo(() -> store.prepare(payload("new", 1000, 0)));
        require(store.snapshot().isEmpty(), "failed prepare must not publish in memory");
        require(!store.process("new", PLAYER, p -> true, (p, key) -> { sends.incrementAndGet(); return true; },
            (name, key, coins) -> true), "unpersisted intent cannot send");
        fail.set(false);
        store.prepare(payload("new", 1000, 0));
        Set<String> mailbox = new HashSet<>();
        require(store.process("new", PLAYER, p -> true, (p, key) -> {
            require(Files.readString(file).contains("Mailbox attempt prepared"), "attempt must persist before send");
            if (mailbox.add(key)) sends.incrementAndGet();
            return true;
        }, (name, key, coins) -> true), "first send completes");
        MailDeliveryStore restarted = new MailDeliveryStore(file, AtomicFiles::writeString, () -> 2000L);
        require(restarted.process("new", PLAYER, p -> true, (p, key) -> {
            throw new AssertionError("completed intent replayed after expiry");
        }, (name, key, coins) -> true), "durable completion survives expiry and restart");
        require(sends.get() == 1, "exactly one mailbox attachment insertion");
    }

    private static void writeAfterFailure(Path root) throws Exception {
        Files.createDirectories(root);
        Path file = root.resolve("intents.json");
        MailDeliveryStore store = new MailDeliveryStore(file, (path, json) -> {
            AtomicFiles.writeString(path, json);
            throw new IOException("replacement committed before cleanup failure");
        }, () -> 10L);
        expectIo(() -> store.prepare(payload("saved", 0, 0)));
        require(store.find("saved", PLAYER) != null, "write-after exception must reload persisted prepare");
        expectIo(() -> store.process("saved", PLAYER, p -> true, (p, key) -> {
            throw new AssertionError("attempt write exception must not dispatch");
        }, (name, key, coins) -> true));
        require(store.find("saved", PLAYER).attempted(), "attempt receipt must reload after write-after failure");
        expectIo(() -> store.process("saved", PLAYER, p -> true, (p, key) -> true, (name, key, coins) -> true));
        require(store.find("saved", PLAYER).state() == MailDeliveryStore.State.MAIL_CONFIRMED,
            "confirmed mailbox cannot be forgotten after write-after failure");
        expectIo(() -> store.process("saved", PLAYER, p -> true, (p, key) -> {
            throw new AssertionError("confirmed mailbox replayed after write-after failure");
        }, (name, key, coins) -> true));
        require(store.find("saved", PLAYER).state() == MailDeliveryStore.State.COMPLETE,
            "durable completion must reload after cleanup failure");
    }

    private static void uncertainSendAndExpiry(Path root) throws Exception {
        Files.createDirectories(root);
        Path file = root.resolve("intents.json");
        AtomicLong now = new AtomicLong(10L);
        AtomicBoolean failConfirmation = new AtomicBoolean(false);
        Set<String> mailbox = new HashSet<>();
        AtomicInteger attachments = new AtomicInteger();
        MailDeliveryStore store = new MailDeliveryStore(file, (path, json) -> {
            if (failConfirmation.get() && json.contains("MAIL_CONFIRMED")) throw new IOException("confirmation disk failure");
            AtomicFiles.writeString(path, json);
        }, now::get);
        MailDeliveryStore.Sender sender = (p, key) -> { if (mailbox.add(key)) attachments.incrementAndGet(); return true; };
        store.prepare(payload("uncertain", 1000, 0));
        failConfirmation.set(true);
        expectIo(() -> store.process("uncertain", PLAYER, p -> true, sender, (name, key, coins) -> true));
        require(store.find("uncertain", PLAYER).state() == MailDeliveryStore.State.PENDING,
            "failed confirmation must not publish success");
        MailDeliveryStore restarted = new MailDeliveryStore(file, AtomicFiles::writeString, now::get);
        require(restarted.process("uncertain", PLAYER, p -> true, sender, (name, key, coins) -> true),
            "in-window restart uses sendOnce to resolve uncertain send");
        require(attachments.get() == 1, "marker failure must not duplicate attachment");

        Path expired = root.resolve("expired.json");
        MailDeliveryStore uncertain = new MailDeliveryStore(expired, (path, json) -> {
            if (json.contains("MAIL_CONFIRMED")) throw new IOException("after-mail crash");
            AtomicFiles.writeString(path, json);
        }, now::get);
        uncertain.prepare(payload("expired", 1000, 0));
        expectIo(() -> uncertain.process("expired", PLAYER, p -> true, sender, (name, key, coins) -> true));
        now.set(1001L);
        mailbox.clear(); // Simulate Lottery later pruning its deduplication record.
        MailDeliveryStore expiredRestart = new MailDeliveryStore(expired, AtomicFiles::writeString, now::get);
        require(!expiredRestart.process("expired", PLAYER, p -> true, (p, key) -> {
            throw new AssertionError("expired uncertain operation replayed after dedup prune");
        }, (name, key, coins) -> true), "expired uncertain send must not replay");
        require(expiredRestart.find("expired", PLAYER).state() == MailDeliveryStore.State.NEEDS_RECONCILIATION,
            "expired evidence must remain durable for reconciliation");
    }

    private static void rewardQueueFailure(Path root) throws Exception {
        Files.createDirectories(root);
        Path file = root.resolve("intents.json");
        MailDeliveryStore store = new MailDeliveryStore(file, AtomicFiles::writeString, () -> 10L);
        store.prepare(payload("coins", 1000, 15));
        AtomicInteger mails = new AtomicInteger();
        require(!store.process("coins", PLAYER, p -> true, (p, key) -> { mails.incrementAndGet(); return true; },
            (name, key, coins) -> false), "failed reward queue persistence cannot complete delivery");
        require(store.find("coins", PLAYER).state() == MailDeliveryStore.State.MAIL_CONFIRMED,
            "mail confirmation survives reward enqueue failure");
        MailDeliveryStore restarted = new MailDeliveryStore(file, AtomicFiles::writeString, () -> 2000L);
        require(restarted.process("coins", PLAYER, p -> true, (p, key) -> {
            throw new AssertionError("confirmed mailbox must never replay for K-coin retry");
        }, (name, key, coins) -> {
            require(key.equals(MailDeliveryStore.keyFor("coins", PLAYER)) && coins == 15,
                "reward event must derive stable key and amount from persisted mail payload");
            return true;
        }), "reward retry succeeds independently, even after expiry");
        require(mails.get() == 1, "mail was sent exactly once");

        Path ambiguous = root.resolve("enqueue-mark-failure.json");
        AtomicBoolean fail = new AtomicBoolean(true);
        Set<String> rewardKeys = new HashSet<>();
        MailDeliveryStore ambiguousStore = new MailDeliveryStore(ambiguous, (path, json) -> {
            if (fail.get() && json.contains("\"state\":\"COMPLETE\"")) throw new IOException("queue marker write failed");
            AtomicFiles.writeString(path, json);
        }, () -> 10L);
        ambiguousStore.prepare(payload("queue-mark", 1000, 7));
        MailDeliveryStore.RewardSink queue = (name, key, coins) -> { rewardKeys.add(name + ":" + key); return true; };
        expectIo(() -> ambiguousStore.process("queue-mark", PLAYER, p -> true, (p, key) -> true, queue));
        fail.set(false);
        MailDeliveryStore reload = new MailDeliveryStore(ambiguous, AtomicFiles::writeString, () -> 10L);
        require(reload.process("queue-mark", PLAYER, p -> true, (p, key) -> {
            throw new AssertionError("mail repeated after durable queue marker failure");
        }, queue), "queue marker retry completes");
        require(rewardKeys.size() == 1, "reward retry must reuse exact same identity");
    }

    private static void responseGateIndependence(Path root) throws Exception {
        Files.createDirectories(root);
        Path file = root.resolve("intents.json");
        MailDeliveryStore store = new MailDeliveryStore(file, AtomicFiles::writeString, () -> 10L);
        String qid = "00000000-0000-0000-0000-000000000031";
        MailDeliveryStore.Payload p = new MailDeliveryStore.Payload("questionnaire:gate", PLAYER,
            "SyntheticPlayer", "系统", "Reward", "Body", 0, 1000, new int[4], 0, 0, qid);
        store.prepare(p);
        require(!store.process(p.operationId(), PLAYER, payload -> false, (payload, key) -> {
            throw new AssertionError("mail sent before answer commit");
        }, (name, key, coins) -> true), "answer gate blocks prepared intent");
        require(store.find(p.operationId(), PLAYER).state() == MailDeliveryStore.State.WAITING_RESPONSE,
            "uncommitted response remains waiting");
        require(!store.process(p.operationId(), PLAYER, payload -> true, (payload, key) -> false,
            (name, key, coins) -> true), "mailbox failure retains accepted answer reward");
        MailDeliveryStore reload = new MailDeliveryStore(file, AtomicFiles::writeString, () -> 20L);
        require(reload.process(p.operationId(), PLAYER, payload -> false, (payload, key) -> true,
            (name, key, coins) -> true), "accepted answer reward survives deleted/unbound questionnaire");
    }

    private static void durableAnswerProof(Path root) throws Exception {
        Files.createDirectories(root);
        NpcAiPaths.setTestRoot(root);
        UUID qid = UUID.fromString("00000000-0000-0000-0000-000000000051");
        Questionnaire q = new Questionnaire(qid);
        q.setQuestions(List.of("Q1"));
        require(QuestionnaireStorage.save(q), "answer proof fixture persisted");
        MailDeliveryStore.Payload intent = new MailDeliveryStore.Payload("questionnaire:" + qid, PLAYER,
            "SyntheticPlayer", "系统", "Reward", "Body", 0, 0, new int[4], 0, 0, qid.toString());
        q.getResponses().add(new Questionnaire.Response(PLAYER, "SyntheticPlayer", 1, List.of("answer")));
        require(!MailBridge.eligible(intent), "mutable cached answer must not authorize a reward");
        require(QuestionnaireStorage.save(q) && MailBridge.eligible(intent), "durable answer unlocks reward");
        Path answerFile = root.resolve("diaocha").resolve(qid + ".json");
        Files.writeString(answerFile, "{broken");
        require(!MailBridge.eligible(intent), "corrupt disk proof must not reuse a cached answer");
        q.getResponses().clear();
        q.getResponses().add(new Questionnaire.Response(UUID.randomUUID(), "SyntheticPlayer", 1, List.of("answer")));
        require(QuestionnaireStorage.save(q) && !MailBridge.eligible(intent),
            "same name with another explicit UUID cannot prove this recipient answered");
    }

    private static void corruptedStoreAndConflict(Path root) throws Exception {
        Files.createDirectories(root);
        Path file = root.resolve("intents.json");
        Files.writeString(file, "{broken");
        MailDeliveryStore broken = new MailDeliveryStore(file);
        expectIo(() -> broken.prepare(payload("blocked", 0, 0)));
        require(Files.readString(file).equals("{broken"), "corrupt store cannot be overwritten");
        Path valid = root.resolve("valid.json");
        MailDeliveryStore store = new MailDeliveryStore(valid);
        store.prepare(payload("conflict", 1000, 0));
        expectIo(() -> store.prepare(payload("conflict", 1000, 1)));
        require(store.find("conflict", PLAYER).payload().coins() == 0, "conflicting parameters cannot replace intent");
        UUID other = UUID.fromString("00000000-0000-0000-0000-000000000012");
        require(!MailDeliveryStore.keyFor("conflict", PLAYER).equals(MailDeliveryStore.keyFor("conflict", other)),
            "operation ID must be scoped by actual recipient UUID");
        String validJson = Files.readString(valid);
        for (String invalid : List.of(validJson.replace("\"version\":1", "\"version\":1.5"),
                validJson.replace("\"attempted\":false,", ""))) {
            Files.writeString(file, invalid);
            expectIo(() -> new MailDeliveryStore(file).prepare(payload("blocked", 0, 0)));
            require(Files.readString(file).equals(invalid), "invalid receipt cannot be overwritten");
        }
        Path inaccessible = root.resolve("not-a-file");
        Files.createDirectory(inaccessible);
        expectIo(() -> new MailDeliveryStore(inaccessible).prepare(payload("blocked", 0, 0)));
    }

    private static void danglingStorageLinks(Path root) throws Exception {
        Files.createDirectories(root);
        NpcAiPaths.setTestRoot(root);
        Path absent = root.resolve("absent-target.json");
        Path intent = root.resolve("intents.json");
        Files.createSymbolicLink(intent, absent);
        expectIo(() -> new MailDeliveryStore(intent).prepare(payload("blocked-link", 0, 0)));
        require(Files.isSymbolicLink(intent), "dangling intent link must not be replaced by an empty store");

        Path binding = root.resolve("mail_binding.json");
        Files.createSymbolicLink(binding, absent);
        boolean bindingBlocked = false;
        try { MailBindingStorage.get(); } catch (IllegalStateException expected) { bindingBlocked = true; }
        require(bindingBlocked, "dangling binding link must fail closed");
        require(!MailBindingStorage.replace(new MailBindingStorage.Binding()) && Files.isSymbolicLink(binding),
            "binding write cannot replace dangling evidence");

        var record = new com.kghua.npcai.data.MailRecord(UUID.randomUUID());
        Path publication = root.resolve("mails").resolve(record.getId() + ".json");
        Files.createDirectories(publication.getParent());
        Files.createSymbolicLink(publication, absent);
        require(!com.kghua.npcai.data.MailStorage.savePublication(record, "System", "digest")
                && !com.kghua.npcai.data.MailStorage.save(record), "dangling publication link must block writes");
        boolean publicationBlocked = false;
        try { com.kghua.npcai.data.MailStorage.get(record.getId()); }
        catch (IllegalStateException expected) { publicationBlocked = true; }
        require(publicationBlocked && Files.isSymbolicLink(publication), "publication link must remain for reconciliation");
        require(Files.notExists(absent), "failed reads must not create a replacement target");
    }

    private static void legacyAndUnavailableBridge(Path root) throws Exception {
        Files.createDirectories(root);
        Path file = root.resolve("intents.json");
        MailDeliveryStore store = new MailDeliveryStore(file, AtomicFiles::writeString, () -> 10L);
        store.reconcile(payload("legacy", 0, 0), "Pre-upgrade uncertain mail");
        require(!store.process("legacy", PLAYER, p -> true, (p, key) -> {
            throw new AssertionError("legacy uncertain mail replayed");
        }, (name, key, coins) -> true), "legacy uncertain intent cannot send");
        store.prepare(payload("unsupported", 1000, 0));
        require(!store.process("unsupported", PLAYER, p -> true, (p, key) -> {
            throw new NoSuchMethodError("sendOnce unavailable");
        }, (name, key, coins) -> true), "missing pinned bridge must not fallback to ordinary send");
        MailDeliveryStore reload = new MailDeliveryStore(file, AtomicFiles::writeString, () -> 10L);
        require(reload.find("unsupported", PLAYER).reason().contains("NoSuchMethodError"),
            "missing bridge evidence retained for upgrade");
    }

    private static void attachmentLimits() {
        MailBridge.validateAttachments(new int[]{3_200_000, 0, 0, 0});
        expectArgument(() -> MailBridge.validateAttachments(new int[]{3_200_001, 0, 0, 0}));
        expectArgument(() -> MailBridge.validateAttachments(new int[]{Integer.MAX_VALUE, 0, 0, 0}));
        expectArgument(() -> MailBridge.validateAttachments(new int[]{-1, 0, 0, 0}));
    }

    private static void handlerValidation(Path root) throws Exception {
        Files.createDirectories(root);
        NpcAiPaths.setTestRoot(root);
        com.kghua.npcai.data.NpcAdminStorage.addAdmin(com.kghua.npcai.webbridge.OfflineUuid.of("SyntheticAdmin"));
        var mail = new com.kghua.npcai.webbridge.handlers.MailHandler();
        var compensation = new com.kghua.npcai.webbridge.handlers.CompensationHandler();
        for (String patch : List.of("\"operationId\":5", "\"operationId\":false", "\"operationId\":[]",
                "\"operationId\":\" \"", "\"operationId\":\"" + "a".repeat(257) + "\"",
                "\"kcoins\":4294967297", "\"kcoins\":1.5", "\"cards\":[4294967297,0,0,0]",
                "\"cards\":[1,0,0,0,1]", "\"endAt\":9223372036854775808")) {
            var args = com.google.gson.JsonParser.parseString(
                "{\"gameId\":\"SyntheticAdmin\",\"operationId\":\"stable\",\"title\":\"Test\","
                    + "\"uuid\":\"" + PLAYER + "\"," + patch + "}").getAsJsonObject();
            expectWeb(() -> mail.handle(null, "mail.publish", args));
            if (patch.startsWith("\"operationId\""))
                expectWeb(() -> compensation.handle(null, "compensation.send", args));
        }
        require(MailBridge.deliveryStore().snapshot().isEmpty(), "invalid web parameters created a delivery intent");
    }

    private static void worldReset(Path root) throws Exception {
        Path worldA = root.resolve("a"), worldB = root.resolve("b");
        Files.createDirectories(worldA);
        Files.createDirectories(worldB);
        NpcAiPaths.setTestRoot(worldA);
        MailBridge.deliveryStore().prepare(payload("world", 0, 0));
        MailBindingStorage.Binding binding = new MailBindingStorage.Binding();
        binding.title = "World A";
        require(MailBindingStorage.replace(binding), "world A binding saved");
        NpcAiPaths.setTestRoot(worldB);
        require(MailBridge.deliveryStore().snapshot().isEmpty() && MailBindingStorage.get().title.isEmpty(),
            "mail intents/binding leaked into world B");
        NpcAiPaths.setTestRoot(worldA);
        require(MailBridge.deliveryStore().find("world", PLAYER) != null
                && MailBindingStorage.get().title.equals("World A"), "world A state lost on rebind");
    }

    private static void questionnaireRecovery(Path root) throws Exception {
        Files.createDirectories(root);
        NpcAiPaths.setTestRoot(root);
        Questionnaire q = new Questionnaire(UUID.fromString("00000000-0000-0000-0000-000000000021"));
        q.setTitle("Synthetic questionnaire");
        q.setQuestions(List.of("Q1"));
        require(QuestionnaireStorage.save(q), "questionnaire fixture saved");
        MailBindingStorage.Binding binding = new MailBindingStorage.Binding();
        binding.questionnaireId = q.getId().toString();
        binding.title = "Reward";
        binding.cards = new int[]{1, 0, 0, 0};
        binding.deliveryVersion = 1;
        require(MailBindingStorage.replace(binding), "binding fixture saved");
        // No Lottery server is installed. Submission must keep its answer and durable reward intent.
        QuestionnaireService.submitValidated(null, PLAYER, "SyntheticPlayer", q.getId(), List.of("answer"));
        require(QuestionnaireStorage.get(q.getId()).hasResponded(PLAYER, "SyntheticPlayer"), "answer committed");
        String operation = "questionnaire:" + q.getId();
        require(MailBridge.deliveryStore().find(operation, PLAYER) != null, "independent reward intent persisted");
        NpcAiPaths.setTestRoot(root); // Production reset/reload path.
        AtomicInteger mails = new AtomicInteger();
        MailDeliveryStore reloaded = MailBridge.deliveryStore();
        require(reloaded.process(operation, PLAYER,
            p -> QuestionnaireStorage.get(q.getId()).hasResponded(p.recipient(), p.gameId()),
            (p, key) -> { mails.incrementAndGet(); return true; }, (name, key, coins) -> true),
            "reward retry succeeds without submitting answers again");
        try {
            QuestionnaireService.submitValidated(null, PLAYER, "SyntheticPlayer", q.getId(), List.of("answer"));
            throw new AssertionError("duplicate answer accepted");
        } catch (WebException expected) { /* UUID dedup is independent from reward completion. */ }
        require(QuestionnaireStorage.get(q.getId()).getResponses().size() == 1 && mails.get() == 1,
            "reward recovery neither resubmits answer nor duplicates mail");

        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000013");
        Path answerPath;
        // Derive actual storage directory, then fail the file replacement.
        try (var paths = Files.walk(root)) {
            answerPath = paths.filter(p -> p.getFileName().toString().equals(q.getId() + ".json")).findFirst().orElseThrow();
        }
        Files.delete(answerPath);
        Files.createDirectory(answerPath);
        Files.writeString(answerPath.resolve("block"), "injected failure");
        try {
            QuestionnaireService.submitValidated(null, second, "SyntheticSecond", q.getId(), List.of("answer"));
            throw new AssertionError("answer persistence failure accepted");
        } catch (WebException expected) { /* Intent remains but answer gate must block delivery. */ }
        require(!QuestionnaireStorage.get(q.getId()).hasResponded(second, "SyntheticSecond"), "failed answer rolled back");
        require(!reloaded.process(operation, second,
            p -> QuestionnaireStorage.get(q.getId()).hasResponded(p.recipient(), p.gameId()),
            (p, key) -> { throw new AssertionError("reward sent before successful answer commit"); },
            (name, key, coins) -> true), "uncommitted answer cannot unlock reward");
    }

    private static void bindingProjectionFailure(Path root) throws Exception {
        Files.createDirectories(root);
        NpcAiPaths.setTestRoot(root);
        MailBindingStorage.Binding b = new MailBindingStorage.Binding();
        b.questionnaireId = "00000000-0000-0000-0000-000000000041";
        b.deliveryVersion = 1;
        require(MailBindingStorage.replace(b), "initial binding persisted");
        Path path = root.resolve("mail_binding.json");
        String original = Files.readString(path);
        Files.delete(path);
        Files.createDirectory(path);
        Files.writeString(path.resolve("block"), "injected marker failure");
        MailBindingStorage.Binding candidate = MailBindingStorage.get().copy();
        candidate.markMailed(PLAYER, "SyntheticPlayer");
        require(!MailBindingStorage.replace(candidate), "binding marker write failure reported");
        try {
            MailBindingStorage.get();
            throw new AssertionError("unreadable binding reused cached success after failed write");
        } catch (IllegalStateException expected) { /* Disk result must be reloaded or fail closed. */ }
        Files.delete(path.resolve("block"));
        Files.delete(path);
        Files.writeString(path, original);
        NpcAiPaths.setTestRoot(root);
        require(!MailBindingStorage.get().hasMailed(PLAYER, "SyntheticPlayer"),
            "failed binding marker must not publish mailed state after recovery");
    }

    private static void publicationProjectionFailure(Path root) throws Exception {
        Files.createDirectories(root);
        NpcAiPaths.setTestRoot(root);
        var record = new com.kghua.npcai.data.MailRecord(UUID.fromString("00000000-0000-0000-0000-000000000061"));
        record.setTitle("Test");
        record.setContent("Body");
        record.setCards(new int[]{2, 0, 0, 0});
        require(com.kghua.npcai.data.MailStorage.savePublication(record, "系统", "synthetic-digest"),
            "publication fixture persisted");
        String operation = record.getId().toString();
        MailBridge.deliveryStore().prepare(payload(operation, 0, 0));
        require(MailBridge.deliveryStore().process(operation, PLAYER, p -> true, (p, key) -> true,
            (name, key, coins) -> true), "fixture delivery completed through durable store");
        Path file = root.resolve("mails").resolve(operation + ".json");
        Files.delete(file);
        Files.createDirectory(file);
        Files.writeString(file.resolve("block"), "injected projection failure");
        require(com.kghua.npcai.service.MailService.deliverRecord(record, PLAYER, "SyntheticPlayer"),
            "projection failure must not undo locally completed delivery");
        require(!record.hasDeliveredPlayer(PLAYER, "SyntheticPlayer"), "failed projection retained in-memory mark");
        UUID indexed = UUID.fromString("00000000-0000-0000-0000-000000000062");
        require(com.kghua.npcai.service.MailService.deliverRecord(record, indexed, "SyntheticPlayer"),
            "later online index must reuse frozen completed recipient despite projection failure");
        require(MailBridge.deliveryStore().snapshot().size() == 1
                && MailBridge.deliveryStore().find(operation, indexed) == null,
            "projection/index change created a second recipient intent");
    }

    private static void expectWeb(IoAction action) throws Exception {
        try { action.run(); throw new AssertionError("expected validation failure"); }
        catch (WebException expected) {
            require("E_VALIDATION".equals(expected.code), "invalid input returned wrong error category");
        }
    }
    @FunctionalInterface private interface IoAction { void run() throws Exception; }
    private static void expectIo(IoAction action) throws Exception {
        try { action.run(); throw new AssertionError("expected IOException"); }
        catch (IOException expected) { }
    }
    private static void expectArgument(Runnable action) {
        try { action.run(); throw new AssertionError("expected attachment rejection"); }
        catch (IllegalArgumentException expected) { }
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
