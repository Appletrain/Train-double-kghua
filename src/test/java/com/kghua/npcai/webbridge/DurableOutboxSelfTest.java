package com.kghua.npcai.webbridge;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DurableOutboxSelfTest {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("cowboy-outbox-test-");
        try {
            Path file = dir.resolve("outbox.json");
            AtomicBoolean fail = new AtomicBoolean();
            DurableOutbox box = new DurableOutbox(file, o -> o.get("id").getAsString(), (p, text) -> {
                if (fail.get()) throw new IOException("injected disk failure");
                Files.writeString(p, text);
            });
            fail.set(true);
            expectFailure(() -> box.enqueue(item("one", 1)));
            check(box.pendingCount() == 0, "failed enqueue published memory state");
            fail.set(false);
            box.enqueue(item("one", 1));
            java.util.concurrent.atomic.AtomicInteger sends = new java.util.concurrent.atomic.AtomicInteger();
            java.util.List<Runnable> sentCallbacks = new java.util.ArrayList<>();
            java.util.List<java.util.function.Consumer<Throwable>> failedCallbacks = new java.util.ArrayList<>();
            DurableOutbox.Transport transport = (data, sent, failed) -> {
                sends.incrementAndGet();
                sentCallbacks.add(sent);
                failedCallbacks.add(failed);
                return true;
            };
            check(box.dispatchDue(false, true, 0, 4, transport, err -> { }) == 0,
                "disconnected transport dispatched");
            check(box.dispatchDue(true, false, 0, 4, transport, err -> { }) == 0,
                "missing ACK capability dispatched");
            check(sends.get() == 0 && box.pendingCount() == 1, "missing ACK lost pending event");
            check(box.dispatchDue(true, true, 0, 4, transport, err -> { }) == 1, "first send missing");
            failedCallbacks.get(0).accept(new IOException("injected async send failure"));
            check(box.pendingCount() == 1, "async transport failure cleared event");
            check(box.due(1000, 4).isEmpty(), "retry is not rate limited");
            check(box.dispatchDue(true, true, 2000, 4, transport, err -> { }) == 1,
                "lost ACK not retried on healthy connection");
            sentCallbacks.get(1).run();
            check(box.pendingCount() == 1, "successful transport without business ACK cleared event");
            check(box.dispatchDue(true, true, 6000, 4, (data, sent, failed) -> false, err -> { }) == 1,
                "immediate send rejection not attempted");
            check(box.pendingCount() == 1, "immediate send rejection cleared pending");
            fail.set(true);
            expectFailure(() -> box.acknowledge("one"));
            check(box.pendingCount() == 1, "failed ACK persistence dropped event");
            fail.set(false);
            check(box.acknowledge("one"), "ACK did not clear pending");
            check(!box.acknowledge("one"), "duplicate ACK changed state");
            DurableOutbox reloaded = new DurableOutbox(file, o -> o.get("id").getAsString());
            check(!reloaded.enqueue(item("one", 1)), "confirmed key lost across restart");
            check(reloaded.pendingCount() == 0, "duplicate producer replay re-enqueued confirmed event");
            expectFailure(() -> reloaded.enqueue(item("one", 2)));
            for (int i = 0; i < 513; i++) reloaded.enqueue(item("pending-" + i, 1));
            check(reloaded.pendingCount() == 513, "old capacity threshold silently dropped events");
            DurableOutbox pendingRestart = new DurableOutbox(file, o -> o.get("id").getAsString());
            check(pendingRestart.pendingCount() == 513, "unacknowledged items lost on restart");
            check(pendingRestart.due(0, 4).size() == 4, "restart did not resend pending");
            check(!pendingRestart.acknowledge("unknown"), "unknown ACK cleared a pending event");
            check(pendingRestart.pendingCount() == 513, "send failure/no ACK dropped pending");

            Path legacyFile = dir.resolve("legacy.json");
            Files.writeString(legacyFile, "{\"items\":[{\"id\":\"legacy\",\"value\":1}]}");
            DurableOutbox legacy = new DurableOutbox(legacyFile, o -> o.get("id").getAsString());
            check(legacy.pendingCount() == 1 && legacy.acknowledge("legacy"), "legacy queue migration failed");
            check(!new DurableOutbox(legacyFile, o -> o.get("id").getAsString()).enqueue(item("legacy", 1)),
                "migrated completion lost across restart");

            // Warm a small unacknowledged prefix to the retry cap, then append enough new
            // work that fixed insertion-order retry would starve its tail indefinitely.
            DurableOutbox fair = new DurableOutbox(dir.resolve("fair.json"), o -> o.get("id").getAsString(),
                (p, text) -> { });
            fair.enqueue(item("stuck", 1));
            for (long t : new long[] {0, 2000, 6000, 14000, 30000, 62000}) fair.due(t, 4);
            for (int i = 0; i < 300; i++) fair.enqueue(item("fresh-" + i, 1));
            java.util.Set<String> sent = new java.util.HashSet<>();
            for (long t = 122000; t < 222000; t += 1000)
                for (JsonObject data : fair.due(t, 4)) sent.add(data.get("id").getAsString());
            check(sent.contains("fresh-299"), "lost ACK prefix starved newer events");

            Path uncertainFile = dir.resolve("uncertain.json");
            DurableOutbox uncertain = new DurableOutbox(uncertainFile, o -> o.get("id").getAsString(), (p, text) -> {
                Files.writeString(p, text);
                throw new IOException("replacement succeeded but cleanup failed");
            });
            expectFailure(() -> uncertain.enqueue(item("saved", 1)));
            check(uncertain.pendingCount() == 1, "uncertain enqueue overwrote actual disk result");
            expectFailure(() -> uncertain.acknowledge("saved"));
            check(uncertain.pendingCount() == 0, "uncertain ACK replayed a persisted completion");
            check(!uncertain.enqueue(item("saved", 1)), "uncertain completion dedup lost");

            for (String invalid : new String[] {
                    "{\"format\":2,\"items\":[]}",
                    "{\"format\":3,\"items\":[],\"completed\":[]}",
                    "{\"items\":[],\"completed\":[{\"id\":\"one\",\"value\":1}]}",
                    "{\"format\":2,\"items\":[{\"id\":\"same\"}],\"completed\":[{\"id\":\"same\"}]}" }) {
                Path invalidFile = dir.resolve("invalid.json");
                Files.writeString(invalidFile, invalid);
                DurableOutbox invalidBox = new DurableOutbox(invalidFile, o -> o.get("id").getAsString());
                expectFailure(() -> invalidBox.enqueue(item("new", 1)));
                check(Files.readString(invalidFile).equals(invalid), "invalid format overwritten");
            }
            Files.writeString(file, "{broken");
            DurableOutbox corrupt = new DurableOutbox(file, o -> o.get("id").getAsString());
            expectFailure(() -> corrupt.enqueue(item("new", 1)));
            check(Files.readString(file).equals("{broken"), "corrupt queue was overwritten");
            // Exercise both actual queue adapters and their world-reset hooks, not a parallel model.
            Path worldA = dir.resolve("world-a"), worldB = dir.resolve("world-b");
            com.kghua.npcai.data.NpcAiPaths.setTestRoot(worldA);
            check(com.cowboymod.game.KRewardQueue.enqueue("round", "innocent", java.util.List.of("Tester")),
                "production round enqueue failed");
            check(com.kghua.npcai.mailbridge.MailRewardQueue.enqueueAndSend("Tester", "mail", 5),
                "production mail enqueue failed");
            var ackHandler = new com.kghua.npcai.webbridge.handlers.GameEndAckHandler();
            for (com.google.gson.JsonElement invalid : java.util.List.of(
                    com.google.gson.JsonNull.INSTANCE, new com.google.gson.JsonPrimitive(1),
                    new com.google.gson.JsonPrimitive(true), new com.google.gson.JsonPrimitive(" \t"),
                    new com.google.gson.JsonArray(), new JsonObject())) {
                JsonObject ackArgs = new JsonObject();
                ackArgs.add("roundId", invalid);
                try {
                    ackHandler.handle(null, "game.endAck", ackArgs);
                    throw new AssertionError("non-string/blank round ACK accepted");
                } catch (WebException expected) {
                    check(com.cowboymod.game.KRewardQueue.pendingCount() == 1,
                        "invalid ACK changed the actual round queue");
                }
            }
            check(!com.kghua.npcai.mailbridge.MailRewardQueue.ack("mail", ""), "broad mail ACK accepted");
            check(!com.kghua.npcai.mailbridge.MailRewardQueue.ack("mail", "Other"), "wrong recipient ACK accepted");
            com.kghua.npcai.data.NpcAiPaths.setTestRoot(worldB);
            check(com.cowboymod.game.KRewardQueue.pendingCount() == 0, "old world's queue leaked");
            check(!com.kghua.npcai.mailbridge.MailRewardQueue.ack("mail", "Tester"), "other world consumed ACK");
            com.kghua.npcai.data.NpcAiPaths.setTestRoot(worldA);
            check(com.cowboymod.game.KRewardQueue.pendingCount() == 1, "world reset lost round intent");
            check(com.cowboymod.game.KRewardQueue.ack("round"), "round business ACK failed");
            check(com.kghua.npcai.mailbridge.MailRewardQueue.ack("mail", "Tester"), "exact mail business ACK failed");
            com.kghua.npcai.data.NpcAiPaths.setTestRoot(worldA);
            check(com.cowboymod.game.KRewardQueue.enqueue("round", "innocent", java.util.List.of("Tester")),
                "completed round dedup failed after reset");
            check(com.cowboymod.game.KRewardQueue.pendingCount() == 0, "confirmed round re-enqueued");
            check(!com.kghua.npcai.mailbridge.MailRewardQueue.enqueueAndSend("Tester", "mail", 6),
                "confirmed reward allowed conflicting amount");
            System.out.println("DurableOutboxSelfTest passed");
        } finally {
            com.kghua.npcai.data.NpcAiPaths.setTestRoot(null);
            try (var files = Files.walk(dir)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }
    private static JsonObject item(String id, int value) {
        JsonObject item = new JsonObject(); item.addProperty("id", id); item.addProperty("value", value); return item;
    }
    @FunctionalInterface private interface Action { void run() throws Exception; }
    private static void expectFailure(Action action) throws Exception {
        try { action.run(); throw new AssertionError("expected IOException"); }
        catch (IOException expected) { }
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
