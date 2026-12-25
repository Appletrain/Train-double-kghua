package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

import java.util.List;

/** Protocol/validation self-test for map.authors.get/set (no real ConfigManager required). */
public final class MapAuthorsHandlerSelfTest {
    public static void main(String[] args) throws Exception {
        testAuthorSetUpdatesOnlyTargetMaps();
        testNoChangeStillUsesProtocolAndDoesNotPublish();
        testUnknownMapRejectedWithoutSubmit();
        testInvalidArgumentsRejected();
        testBaseRevisionStrictAndConflict();
        testFailedSubmitBecomesInternal();
        testPublishFailureKeepsSaved();
        testPatchBudget();
        testSnapshotFields();
        testCoreNormalizeAuthorReflection();
        System.out.println("MapAuthorsHandlerSelfTest OK");
    }

    private static void testAuthorSetUpdatesOnlyTargetMaps() throws Exception {
        FakeBridge bridge = new FakeBridge(rootWithMaps());
        JsonObject args = parse("""
                {"gameId":"admin","baseRevision":3,"authors":{
                  "qunyuge":" 苹果团队：花导 ",
                  "codm":"",
                  "haohua":"",
                  "season/station":"设计组"
                }}
                """);
        JsonObject out = MapAuthorsHandler.setAuthors(dummyServer(), args, bridge);
        require("SAVED".equals(out.get("status").getAsString()), "status must be SAVED");
        require(out.get("saved").getAsBoolean(), "saved must be true");
        require(bridge.submitCalls == 1, "submitPatch must be called once");
        require(bridge.lastBaseRevision == 3L, "baseRevision must be forwarded");
        require(bridge.publishCalled, "publishAfterSave must run after SAVED");

        JsonObject set = bridge.lastPatch.getAsJsonObject("set");
        require(set.size() == 2, "set should contain qunyuge + season/station");
        require("苹果团队：花导".equals(set.get("/modeMapVote/maps/qunyuge/author").getAsString()), "trimmed author");
        require("设计组".equals(set.get("/modeMapVote/maps/season~1station/author").getAsString()),
                "map id slash must be JSON-pointer escaped");
        JsonArray remove = bridge.lastPatch.getAsJsonArray("remove");
        require(remove.size() == 1 && "/modeMapVote/maps/codm/author".equals(remove.get(0).getAsString()),
                "empty author clears with patch.remove");

        require(listContains(out.getAsJsonArray("changed"), "qunyuge")
                && listContains(out.getAsJsonArray("changed"), "codm")
                && listContains(out.getAsJsonArray("changed"), "season/station"), "changed list");
        require(listContains(out.getAsJsonArray("unchanged"), "haohua"), "haohua unchanged");
        require(out.get("revision").getAsLong() == 4L, "revision must advance after save");
        JsonObject qunyuge = findMap(out.getAsJsonArray("maps"), "qunyuge");
        require(qunyuge != null && "苹果团队：花导".equals(qunyuge.get("author").getAsString()),
                "snapshot returned after save must contain new author");
        require("".equals(findMap(out.getAsJsonArray("maps"), "codm").get("author").getAsString()),
                "cleared author snapshot must be empty");
        require(!mapsOf(bridge.root).getAsJsonObject("codm").has("author"),
                "patch.remove must delete the author key from config");
        require("设计组".equals(findMap(out.getAsJsonArray("maps"), "season/station").get("author").getAsString()),
                "escaped map id updated");
    }

    private static void testNoChangeStillUsesProtocolAndDoesNotPublish() throws Exception {
        JsonObject root = rootWithMaps();
        mapsOf(root).getAsJsonObject("qunyuge").addProperty("author", "苹果团队：花导");
        FakeBridge bridge = new FakeBridge(root);
        JsonObject out = MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"gameId\":\"admin\",\"authors\":{\"qunyuge\":\"苹果团队：花导\"}}"), bridge);
        require(bridge.submitCalls == 1, "empty delta still goes through submitPatch for revision check");
        require(bridge.lastPatch.getAsJsonObject("set").size() == 0
                && bridge.lastPatch.getAsJsonArray("remove").size() == 0, "delta must be empty");
        require("NO_CHANGE".equals(out.get("status").getAsString()), "status NO_CHANGE");
        require(!out.get("saved").getAsBoolean(), "saved false on NO_CHANGE");
        require(!bridge.publishCalled, "NO_CHANGE must not broadcast");
        require(out.get("revision").getAsLong() == 3L, "revision unchanged");
    }

    private static void testUnknownMapRejectedWithoutSubmit() throws Exception {
        FakeBridge bridge = new FakeBridge(rootWithMaps());
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"gameId\":\"admin\",\"authors\":{\"qunyuge\":\"甲\",\"yiyuan\":\"乙\"}}"), bridge));
        require(bridge.submitCalls == 0, "unknown map must reject whole batch before submit");
    }

    private static void testInvalidArgumentsRejected() throws Exception {
        FakeBridge bridge = new FakeBridge(rootWithMaps());
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(), parse("{}"), bridge));
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":[]}"), bridge));
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{}}"), bridge));
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{\"qunyuge\":123}}"), bridge));
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{\"qunyuge\":null}}"), bridge));
        StringBuilder many = new StringBuilder("{\"authors\":{");
        for (int i = 0; i < MapAuthorsHandler.MAX_BATCH + 1; i++) {
            if (i > 0) many.append(',');
            many.append("\"m").append(i).append("\":\"a\"");
        }
        many.append("}}");
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                JsonParser.parseString(many.toString()).getAsJsonObject(), bridge));
        require(bridge.submitCalls == 0, "invalid requests must not submit");
    }

    private static void testBaseRevisionStrictAndConflict() throws Exception {
        FakeBridge bridge = new FakeBridge(rootWithMaps());
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{\"qunyuge\":\"甲\"},\"baseRevision\":\"3\"}"), bridge));
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{\"qunyuge\":\"甲\"},\"baseRevision\":1.5}"), bridge));
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{\"qunyuge\":\"甲\"},\"baseRevision\":-1}"), bridge));

        bridge.forcedStatus = "CONFLICT";
        bridge.forcedMessage = "服务器配置已变化；草稿已保留";
        expectError("E_CONFLICT", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{\"qunyuge\":\"甲\"},\"baseRevision\":2}"), bridge));
        require(bridge.lastBaseRevision == 2L, "stale baseRevision forwarded to core");
        require(!bridge.publishCalled, "CONFLICT must not publish");
    }

    private static void testFailedSubmitBecomesInternal() throws Exception {
        FakeBridge bridge = new FakeBridge(rootWithMaps());
        bridge.forcedStatus = "FAILED";
        bridge.forcedMessage = "服务器配置写入失败";
        expectError("E_INTERNAL", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{\"qunyuge\":\"甲\"}}"), bridge));
        require(!bridge.publishCalled, "FAILED must not publish");
    }

    private static void testPublishFailureKeepsSaved() throws Exception {
        FakeBridge bridge = new FakeBridge(rootWithMaps());
        bridge.publishFailure = new IllegalStateException("广播失败");
        JsonObject out = MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{\"qunyuge\":\"甲\"}}"), bridge);
        require("SAVED".equals(out.get("status").getAsString()) && out.get("saved").getAsBoolean(),
                "config stays saved when publishing fails");
        require(out.get("message").getAsString().contains("发布失败"), "publish failure must be reported");
    }

    private static void testPatchBudget() throws Exception {
        FakeBridge bridge = new FakeBridge(rootWithMaps());
        bridge.maxBytes = 10;
        expectError("E_VALIDATION", () -> MapAuthorsHandler.setAuthors(dummyServer(),
                parse("{\"authors\":{\"qunyuge\":\"甲\"}}"), bridge));
        require(bridge.submitCalls == 0, "oversized patch must not submit");
    }

    private static void testSnapshotFields() {
        JsonObject out = MapAuthorsHandler.mapsSnapshot(rootWithMaps(), 9L);
        require(out.get("revision").getAsLong() == 9L, "revision echo");
        JsonObject qunyuge = findMap(out.getAsJsonArray("maps"), "qunyuge");
        require(qunyuge != null, "qunyuge present");
        require("群玉阁".equals(qunyuge.get("displayName").getAsString()), "displayName");
        require(qunyuge.get("author").getAsString().isEmpty(), "default empty author");
        require(qunyuge.get("enabled").getAsBoolean(), "enabled");
        require(qunyuge.get("minPlayers").getAsInt() == 15 && qunyuge.get("maxPlayers").getAsInt() == 99,
                "player counts");
        JsonObject empty = MapAuthorsHandler.mapsSnapshot(new JsonObject(), 1L);
        require(empty.getAsJsonArray("maps").size() == 0, "missing modeMapVote → empty array");
    }

    private static void testCoreNormalizeAuthorReflection() throws Exception {
        require("苹果团队：花导".equals(MapAuthorsHandler.normalizeAuthorWithCore(" 苹果团队：花导\u0000\n ")),
                "core normalizeAuthor must strip control chars and trim");
        require("苹果团队花导".equals(MapAuthorsHandler.normalizeAuthorWithCore("苹果§团队\t花导")),
                "core normalizeAuthor must strip § and control chars");
        String longAuthor = "A".repeat(70);
        require(MapAuthorsHandler.normalizeAuthorWithCore(longAuthor).length() == MapAuthorsHandler.MAX_AUTHOR_LENGTH,
                "core normalizeAuthor must cap at 64 chars");
    }

    private static JsonObject rootWithMaps() {
        return parse("""
                {"_habitrain_config_revision":3,"modeMapVote":{"enabled":true,"maps":{
                  "qunyuge":{"enabled":true,"displayName":"群玉阁","minPlayers":15,"maxPlayers":99},
                  "codm":{"enabled":true,"displayName":"codm","author":"长青"},
                  "haohua":{"enabled":true,"displayName":"豪华列车","minPlayers":0,"maxPlayers":24},
                  "season/station":{"displayName":"季站"}
                }}}
                """);
    }

    private static JsonObject mapsOf(JsonObject root) {
        return root.getAsJsonObject("modeMapVote").getAsJsonObject("maps");
    }

    private static JsonObject findMap(JsonArray maps, String id) {
        for (JsonElement element : maps) {
            if (element.isJsonObject() && id.equals(element.getAsJsonObject().get("id").getAsString())) {
                return element.getAsJsonObject();
            }
        }
        return null;
    }

    private static boolean listContains(JsonArray array, String value) {
        for (JsonElement element : array) {
            if (value.equals(element.getAsString())) return true;
        }
        return false;
    }

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    /** Server main thread is faked for the pure handler test; publishAfterSave is captured by FakeBridge. */
    private static MinecraftServer dummyServer() {
        return null;
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void expectError(String code, ThrowingRunnable task) throws Exception {
        try {
            task.run();
            throw new AssertionError("Expected " + code);
        } catch (WebException expected) {
            if (!code.equals(expected.code)) {
                throw new AssertionError("Expected " + code + ", got " + expected.code + ": " + expected.getMessage());
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeBridge implements MapAuthorsHandler.CoreBridge {
        private final JsonObject root;
        private long revision = 3L;
        private int submitCalls = 0;
        private JsonObject lastPatch;
        private long lastBaseRevision = -1L;
        private boolean publishCalled = false;
        private RuntimeException publishFailure;
        private String forcedStatus;
        private String forcedMessage = "";
        private int maxBytes = 30_000;

        FakeBridge(JsonObject root) {
            this.root = root;
        }

        @Override
        public long revision() {
            return revision;
        }

        @Override
        public JsonObject authoritativeConfig() {
            return root;
        }

        @Override
        public String normalizeAuthor(String raw) {
            return raw == null ? "" : raw.replace("§", "").replace("\u0000", "").strip();
        }

        @Override
        public int maxPatchBytes() {
            return maxBytes;
        }

        @Override
        public MapAuthorsHandler.SubmitResult submitPatch(JsonObject patch, long baseRevision) throws WebException {
            submitCalls++;
            lastBaseRevision = baseRevision;
            lastPatch = patch.deepCopy();
            if (forcedStatus != null) return new MapAuthorsHandler.SubmitResult(forcedStatus, forcedMessage);
            if (baseRevision != revision) {
                return new MapAuthorsHandler.SubmitResult("CONFLICT", "服务器配置已变化");
            }
            JsonObject set = patch.getAsJsonObject("set");
            JsonArray remove = patch.getAsJsonArray("remove");
            if (set.size() == 0 && remove.size() == 0) {
                return new MapAuthorsHandler.SubmitResult("NO_CHANGE", "配置没有变化");
            }
            JsonObject maps = mapsOf(root);
            for (var entry : set.entrySet()) {
                String[] parts = entry.getKey().split("/");
                // /modeMapVote/maps/<mapId>/author
                String mapId = parts[3].replace("~1", "/").replace("~0", "~");
                maps.getAsJsonObject(mapId).add("author", entry.getValue());
            }
            for (JsonElement entry : remove) {
                String[] parts = entry.getAsString().split("/");
                String mapId = parts[3].replace("~1", "/").replace("~0", "~");
                maps.getAsJsonObject(mapId).remove("author");
            }
            revision++;
            return new MapAuthorsHandler.SubmitResult("SAVED", "配置已保存");
        }

        @Override
        public void publishAfterSave(MinecraftServer server, long revision) {
            publishCalled = true;
            if (publishFailure != null) throw publishFailure;
        }
    }
}
