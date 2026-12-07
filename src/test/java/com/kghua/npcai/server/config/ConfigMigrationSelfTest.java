package com.kghua.npcai.server.config;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.webbridge.WebConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

public final class ConfigMigrationSelfTest {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("npcai-config-test-");
        Path file = dir.resolve("npcai-server.json");
        try {
            ConfigFileManager.setConfigDirForTest(dir);
            require(!ConfigFileManager.migrateIfNeeded(), "A fresh config should be created from the template");
            require(Files.isRegularFile(file), "Missing fresh config");

            String legacy = """
                {"_template_version":"invalid","custom":42,"web_bridge":{"enabled":false,"token":"example"}}
                """;
            Files.writeString(file, legacy);
            ConfigFileManager.setConfigDirForTest(dir);
            require(ConfigFileManager.migrateIfNeeded(), "Legacy config should migrate");
            JsonObject root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            JsonObject bridge = root.getAsJsonObject("web_bridge");
            require(root.get("custom").getAsInt() == 42, "Custom keys must survive migration");
            require(bridge.get("token").getAsString().equals("example"), "Existing token must survive migration");
            require(!bridge.get("enabled").getAsBoolean() && bridge.has("url"), "Migration should fill missing values");
            require(bridge.has("allow_insecure_ws") && !bridge.get("allow_insecure_ws").getAsBoolean(),
                "Migration must default allow_insecure_ws to false");
            require(!bridge.has("_template_version"), "Only the root should carry the template version");
            try (var files = Files.list(dir)) {
                Path backup = files.filter(path -> path.getFileName().toString().startsWith("npcai-server.json.bak-"))
                    .findFirst().orElseThrow();
                require(Files.readString(backup).equals(legacy), "Migration backup must retain the original bytes");
            }

            JsonObject patch = new JsonObject();
            patch.addProperty("server_name", "updated");
            var result = ConfigFileManager.applyPatch(patch);
            require(result.ok() && result.reconnect(), "The server name update should request a reconnect");
            ConfigFileManager.setConfigDirForTest(dir);
            require(!ConfigFileManager.migrateIfNeeded(), "A migrated file should reload without another migration");
            require(ConfigFileManager.snapshot().get("name").getAsString().equals("updated"), "Patch must survive reload");
            require(!ConfigFileManager.snapshot().has("token"), "Snapshot must omit the bridge token");

            // WebConfig.enabled() / snapshot() must fail closed when enabled is absent or non-boolean
            Files.writeString(file, "{\"_template_version\":2,\"web_bridge\":{\"url\":\"ws://127.0.0.1:3000/ws\"}}");
            ConfigFileManager.setConfigDirForTest(dir);
            require(!WebConfig.enabled(), "Missing web_bridge.enabled must default to false");
            require(!ConfigFileManager.snapshot().get("enabled").getAsBoolean(), "Snapshot enabled must default to false");

            Files.writeString(file, "{\"_template_version\":2,\"web_bridge\":{\"enabled\":\"true\",\"url\":\"ws://127.0.0.1:3000/ws\"}}");
            ConfigFileManager.setConfigDirForTest(dir);
            require(!WebConfig.enabled(), "Non-boolean web_bridge.enabled must fail closed as false");
            require(!ConfigFileManager.snapshot().get("enabled").getAsBoolean(), "Snapshot must treat non-boolean enabled as false");

            // applyPatch strict type and endpoint security checks
            JsonObject badType = new JsonObject();
            badType.addProperty("server_name", 123);
            require(!ConfigFileManager.applyPatch(badType).ok(), "Non-string server_name must be rejected");

            JsonObject badEnabled = new JsonObject();
            badEnabled.addProperty("enabled", "yes");
            require(!ConfigFileManager.applyPatch(badEnabled).ok(), "Non-boolean enabled must be rejected");

            JsonObject badScheme = new JsonObject();
            badScheme.addProperty("url", "http://example.com");
            require(!ConfigFileManager.applyPatch(badScheme).ok(), "Non-ws scheme must be rejected");

            JsonObject insecureRemote = new JsonObject();
            insecureRemote.addProperty("url", "ws://example.com/ws");
            require(!ConfigFileManager.applyPatch(insecureRemote).ok(),
                "Non-loopback ws:// must be rejected when allow_insecure_ws is false");

            JsonObject secureRemote = new JsonObject();
            secureRemote.addProperty("url", "wss://example.com/ws");
            require(ConfigFileManager.applyPatch(secureRemote).ok(), "Valid wss:// URL must be accepted");

            JsonObject loopbackWs = new JsonObject();
            loopbackWs.addProperty("url", "ws://127.0.0.1:3000/ws");
            require(ConfigFileManager.applyPatch(loopbackWs).ok(), "Loopback ws:// URL must be accepted");
        } finally {
            ConfigFileManager.resetForTest();
            try (var files = Files.walk(dir)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
