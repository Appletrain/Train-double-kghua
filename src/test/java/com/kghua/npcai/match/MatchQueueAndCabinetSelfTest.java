package com.kghua.npcai.match;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.kghua.npcai.block.CabinetBreakReporter;
import com.kghua.npcai.data.CompensationSettings;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.WebException;
import com.kghua.npcai.webbridge.handlers.CompensationHandler;
import com.kghua.npcai.webbridge.handlers.MatchHandler;
import net.minecraft.core.BlockPos;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

public final class MatchQueueAndCabinetSelfTest {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("npcai-match-cabinet-test-");
        try {
            testMatchUploadQueue(dir);
            testCabinetBreakReporter(dir);
            testCompensationValidation();
            System.out.println("MatchQueueAndCabinetSelfTest passed");
        } finally {
            NpcAiPaths.setTestRoot(null);
            try (var files = Files.walk(dir)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    private static void testMatchUploadQueue(Path base) throws Exception {
        // 1) Legacy v1 match_pending.json compatibility + no 128-item eviction + strict ACK
        Path world1 = base.resolve("match-world-1");
        Files.createDirectories(world1);
        JsonObject legacyRoot = new JsonObject();
        JsonArray legacyItems = new JsonArray();
        JsonObject legacyEntry = new JsonObject();
        legacyEntry.addProperty("roundId", "r-legacy");
        legacyEntry.add("round", sampleRound("r-legacy"));
        legacyItems.add(legacyEntry);
        legacyRoot.add("items", legacyItems);
        Files.writeString(world1.resolve("match_pending.json"), legacyRoot.toString());

        NpcAiPaths.setTestRoot(world1);
        check(MatchUploadQueue.pendingCount() == 1, "Legacy match_pending.json must load cleanly");
        check(MatchUploadQueue.ack("r-legacy"), "Legacy round should ACK");
        check(MatchUploadQueue.pendingCount() == 0, "ACKed legacy round should be removed");

        for (int i = 0; i < 140; i++) {
            check(MatchUploadQueue.enqueue(sampleRound("r-" + i)), "Enqueue failed at " + i);
        }
        check(MatchUploadQueue.pendingCount() == 140, "Must retain all 140 pending matches without 128 eviction");

        MatchHandler matchHandler = new MatchHandler();
        for (var invalid : List.of(JsonNull.INSTANCE, new JsonPrimitive(123), new JsonPrimitive(true),
                new JsonPrimitive(" \t"), new JsonArray(), new JsonObject())) {
            JsonObject ackArgs = new JsonObject();
            ackArgs.add("roundId", invalid);
            try {
                matchHandler.handle(null, "game.matchAck", ackArgs);
                throw new AssertionError("Invalid roundId ACK accepted: " + invalid);
            } catch (WebException expected) {
                check("E_VALIDATION".equals(expected.code), "Expected E_VALIDATION");
            }
        }
        check(MatchUploadQueue.pendingCount() == 140, "Invalid ACKs must not change queue");

        JsonObject validAck = new JsonObject();
        validAck.addProperty("roundId", "r-0");
        JsonObject ackResp = matchHandler.handle(null, "game.matchAck", validAck);
        check(ackResp.get("removed").getAsBoolean(), "Valid game.matchAck must remove r-0");
        check(MatchUploadQueue.pendingCount() == 139, "Oldest round r-0 should now be confirmed");

        // Completed dedup: identical replay does not re-queue; conflicting parameters rejected
        check(MatchUploadQueue.enqueue(sampleRound("r-0")), "Identical replay after ACK should be benign");
        check(MatchUploadQueue.pendingCount() == 139, "Confirmed round must not re-enter pending");
        JsonObject modified = sampleRound("r-0");
        modified.addProperty("winnerSide", "killer");
        check(!MatchUploadQueue.enqueue(modified), "Conflicting replay for same roundId must be rejected");

        // 2) Corrupt JSON fails closed and preserves original bytes
        Path corruptWorld = base.resolve("match-corrupt");
        Files.createDirectories(corruptWorld);
        Path corruptFile = corruptWorld.resolve("match_pending.json");
        Files.writeString(corruptFile, "{broken-match");
        NpcAiPaths.setTestRoot(corruptWorld);
        check(MatchUploadQueue.pendingCount() == -1, "Corrupt match queue must report closed");
        check(!MatchUploadQueue.enqueue(sampleRound("r-new")), "Corrupt match queue must reject enqueue");
        check(Files.readString(corruptFile).equals("{broken-match"), "Corrupt match file must not be overwritten");

        // 3) Dangling symlink fails closed
        Path symlinkWorld = base.resolve("match-symlink");
        Files.createDirectories(symlinkWorld);
        Path link = symlinkWorld.resolve("match_pending.json");
        Files.createSymbolicLink(link, symlinkWorld.resolve("missing-target.json"));
        NpcAiPaths.setTestRoot(symlinkWorld);
        check(MatchUploadQueue.pendingCount() == -1, "Dangling match symlink must fail closed");
        check(!MatchUploadQueue.enqueue(sampleRound("r-new")), "Dangling symlink must reject enqueue");
        check(Files.isSymbolicLink(link), "Dangling symlink must be preserved");
    }

    private static void testCabinetBreakReporter(Path base) throws Exception {
        Path world = base.resolve("cabinet-world");
        Files.createDirectories(world);
        NpcAiPaths.setTestRoot(world);

        for (int i = 0; i < 270; i++) {
            CabinetBreakReporter.enqueue("minecraft:overworld", new BlockPos(i, 64, 0), "Admin");
        }
        check(CabinetBreakReporter.pendingCount() == 270, "Must retain all 270 cabinet break refunds without 256 eviction");

        String rootText = Files.readString(world.resolve("cabinet_broken.json"));
        String firstRid = JsonParser.parseString(rootText).getAsJsonObject()
            .getAsJsonArray("items").get(0).getAsJsonObject().get("rid").getAsString();
        CabinetBreakReporter.Entry taken = CabinetBreakReporter.take(firstRid);
        check(taken != null && firstRid.equals(taken.rid()), "Exact rid take must succeed");
        check(CabinetBreakReporter.take(firstRid) == null, "Duplicate take must return null");
        check(CabinetBreakReporter.pendingCount() == 269, "Count after take mismatch");

        // Corrupt cabinet_broken.json fails closed
        Path corruptWorld = base.resolve("cabinet-corrupt");
        Files.createDirectories(corruptWorld);
        Path corruptFile = corruptWorld.resolve("cabinet_broken.json");
        Files.writeString(corruptFile, "{broken-cabinet");
        NpcAiPaths.setTestRoot(corruptWorld);
        check(CabinetBreakReporter.pendingCount() == -1, "Corrupt cabinet queue must fail closed");
        CabinetBreakReporter.enqueue("minecraft:overworld", new BlockPos(1, 2, 3), "Admin");
        check(Files.readString(corruptFile).equals("{broken-cabinet"), "Corrupt cabinet file must be preserved");

        // Dangling symlink fails closed
        Path symlinkWorld = base.resolve("cabinet-symlink");
        Files.createDirectories(symlinkWorld);
        Path link = symlinkWorld.resolve("cabinet_broken.json");
        Files.createSymbolicLink(link, symlinkWorld.resolve("missing-target.json"));
        NpcAiPaths.setTestRoot(symlinkWorld);
        check(CabinetBreakReporter.pendingCount() == -1, "Dangling cabinet symlink must fail closed");
        CabinetBreakReporter.enqueue("minecraft:overworld", new BlockPos(1, 2, 3), "Admin");
        check(Files.isSymbolicLink(link), "Dangling cabinet symlink must be preserved");
    }

    private static void testCompensationValidation() throws Exception {
        CompensationSettings base = new CompensationSettings();
        base.setKillerCards(2);
        base.setAutoThreshold(3);

        JsonObject valid = new JsonObject();
        valid.addProperty("civilianCards", 5);
        CompensationSettings updated = CompensationHandler.applySettingsPatch(valid, base);
        check(updated.getKillerCards() == 2 && updated.getCivilianCards() == 5 && updated.getAutoThreshold() == 3,
            "Valid partial compensation patch failed");

        for (String key : List.of("killerCards", "civilianCards", "neutralCards", "neutralForKillerCards",
                "lottery", "autoThreshold")) {
            JsonObject neg = new JsonObject();
            neg.addProperty(key, -1);
            expectValidation(() -> CompensationHandler.applySettingsPatch(neg, base), "Negative " + key);

            JsonObject frac = new JsonObject();
            frac.addProperty(key, 1.5);
            expectValidation(() -> CompensationHandler.applySettingsPatch(frac, base), "Decimal " + key);

            JsonObject str = new JsonObject();
            str.addProperty(key, "2");
            expectValidation(() -> CompensationHandler.applySettingsPatch(str, base), "String " + key);

            JsonObject nul = new JsonObject();
            nul.add(key, JsonNull.INSTANCE);
            expectValidation(() -> CompensationHandler.applySettingsPatch(nul, base), "Null " + key);
        }

        JsonObject overLimit = new JsonObject();
        overLimit.addProperty("killerCards", 3_200_001);
        expectValidation(() -> CompensationHandler.applySettingsPatch(overLimit, base),
            "Over-attachment-limit killerCards must be rejected");
    }

    private static JsonObject sampleRound(String roundId) {
        JsonObject o = new JsonObject();
        o.addProperty("roundId", roundId);
        o.addProperty("winnerSide", "good");
        o.add("players", new JsonArray());
        return o;
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void expectValidation(Action action, String message) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected E_VALIDATION: " + message);
        } catch (WebException expected) {
            check("E_VALIDATION".equals(expected.code), message + " -> got " + expected.code);
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
