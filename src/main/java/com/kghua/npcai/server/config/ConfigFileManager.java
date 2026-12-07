package com.kghua.npcai.server.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import com.kghua.npcai.webbridge.WebConfig;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ConfigFileManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("western_cowboy.npcai.config");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String TEMPLATE_RESOURCE = "/npcai-server.template.json";
    private static final String FILE_NAME = "npcai-server.json";
    static Path configDirOverride = null;
    private static JsonObject template = null;
    private static JsonObject root = null;
    private static boolean loaded = false;
    private static boolean templateLoadFailed = false;
    private static boolean migrated = false;

    public static synchronized void ensureLoaded() {
        if (!loaded) {
            loadTemplate();
            int tplVer = tplVersionOf(template);
            Path path = configPath();
            if (!Files.exists(path)) {
                try {
                    writeConfig(path, template);
                    LOGGER.info("已创建 {}（模板版本 {}）", path, tplVer);
                } catch (IOException e) {
                    LOGGER.error("无法创建配置文件 {}", path, e);
                }

                root = template.deepCopy();
                loaded = true;
            } else {
                String raw;
                try {
                    raw = Files.readString(path, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    LOGGER.error("无法读取配置文件 {}，内存中使用模板默认值", path, e);
                    root = template.deepCopy();
                    loaded = true;
                    return;
                }

                JsonObject disk;
                try {
                    disk = JsonParser.parseString(raw).getAsJsonObject();
                } catch (Exception e) {
                    LOGGER.warn("配置文件 {} 解析失败，内存中使用模板默认值（不写盘，保留原文件以便手工修复）", path);
                    root = template.deepCopy();
                    loaded = true;
                    return;
                }

                int diskVer = readVersion(disk, 0);
                if (diskVer < tplVer && !templateLoadFailed) {
                    Path bak = backupPath(path, diskVer);

                    try {
                        Files.copy(path, bak);
                    } catch (IOException e) {
                        LOGGER.error("迁移前备份失败（{}），本次跳过迁移、保留原文件；下次启动将重试", bak, e);
                        root = disk;
                        loaded = true;
                        return;
                    }

                    JsonObject merged = fillMerge(template, disk);
                    merged.addProperty("_template_version", tplVer);

                    try {
                        writeConfig(path, merged);
                        LOGGER.warn("npcai-server.json 已从模板版本 {} 自动迁移到 {}（备份: {}）", diskVer, tplVer, bak.getFileName());
                        migrated = true;
                    } catch (IOException e) {
                        LOGGER.error("迁移写回失败，本次使用迁移结果但未落盘；下次启动将重试", e);
                    }

                    root = merged;
                    loaded = true;
                } else {
                    root = disk;
                    loaded = true;
                }
            }
        }
    }

    public static synchronized JsonObject root() {
        ensureLoaded();
        return root.deepCopy();
    }

    public static synchronized JsonObject webBridge() {
        ensureLoaded();
        JsonElement wb = root.get("web_bridge");
        return wb != null && wb.isJsonObject() ? wb.getAsJsonObject().deepCopy() : new JsonObject();
    }

    public static synchronized int templateVersion() {
        ensureLoaded();
        return tplVersionOf(template);
    }

    private static int tplVersionOf(JsonObject tpl) {
        return readVersion(tpl, 1);
    }

    private static int readVersion(JsonObject object, int fallback) {
        JsonElement version = object.get("_template_version");
        if (version == null || !version.isJsonPrimitive()) return fallback;
        try {
            return Math.max(fallback, version.getAsInt());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static synchronized boolean migrateIfNeeded() {
        ensureLoaded();
        return migrated;
    }

    public static synchronized ConfigFileManager.PatchResult applyPatch(JsonObject patch) {
        ensureLoaded();
        if (patch == null) {
            return new ConfigFileManager.PatchResult(false, false);
        } else {
            JsonObject candidate = root.deepCopy();
            JsonElement wbEl = candidate.get("web_bridge");
            JsonObject wb;
            if (wbEl != null && wbEl.isJsonObject()) {
                wb = wbEl.getAsJsonObject();
            } else {
                wb = new JsonObject();
                candidate.add("web_bridge", wb);
            }

            boolean any = false;
            boolean reconnect = false;

            for (String k : patch.keySet()) {
                JsonElement v = patch.get(k);
                switch (k) {
                    case "default_ai_api_url":
                    case "lottery_reward_command":
                        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) {
                            return new ConfigFileManager.PatchResult(false, false);
                        }
                        candidate.addProperty(k, v.getAsString());
                        any = true;
                        break;
                    case "server_name":
                    case "server_description":
                    case "server_address":
                        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) {
                            return new ConfigFileManager.PatchResult(false, false);
                        }
                        wb.addProperty(k, v.getAsString());
                        any = true;
                        reconnect = true;
                        break;
                    case "enabled":
                    case "allow_insecure_ws":
                        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isBoolean()) {
                            return new ConfigFileManager.PatchResult(false, false);
                        }
                        wb.addProperty(k, v.getAsBoolean());
                        any = true;
                        break;
                    case "url":
                    case "token":
                        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) {
                            return new ConfigFileManager.PatchResult(false, false);
                        }
                        wb.addProperty(k, v.getAsString());
                        any = true;
                        break;
                }
            }

            if (!any) {
                return new ConfigFileManager.PatchResult(false, false);
            }
            if (patch.has("url") || patch.has("allow_insecure_ws")) {
                String effectiveUrl = str(wb, "url", "ws://127.0.0.1:3000/ws");
                boolean effectiveAllowInsecure = wb.has("allow_insecure_ws")
                    && wb.get("allow_insecure_ws").isJsonPrimitive()
                    && wb.get("allow_insecure_ws").getAsJsonPrimitive().isBoolean()
                    && wb.get("allow_insecure_ws").getAsBoolean();
                if (!WebConfig.isEndpointAllowed(effectiveUrl, effectiveAllowInsecure)) {
                    return new ConfigFileManager.PatchResult(false, false);
                }
            }
            try {
                writeConfig(configPath(), candidate);
            } catch (IOException e) {
                LOGGER.error("配置写回失败", e);
                return new ConfigFileManager.PatchResult(false, false);
            }

            root = candidate;
            return new ConfigFileManager.PatchResult(true, reconnect);
        }
    }

    public static synchronized JsonObject snapshot() {
        ensureLoaded();
        JsonObject wb = webBridge();
        JsonObject r = new JsonObject();
        r.addProperty("server_id", str(wb, "server_id", "habitatrain"));
        r.addProperty("name", str(wb, "server_name", "残月哈比快车"));
        r.addProperty("description", str(wb, "server_description", ""));
        r.addProperty("address", str(wb, "server_address", "zx2.sjcmc.cn:36197"));
        r.addProperty("enabled", wb.has("enabled")
            && wb.get("enabled").isJsonPrimitive()
            && wb.get("enabled").getAsJsonPrimitive().isBoolean()
            && wb.get("enabled").getAsBoolean());
        r.addProperty("url", str(wb, "url", "ws://127.0.0.1:3000/ws"));
        r.addProperty("allow_insecure_ws", wb.has("allow_insecure_ws") && wb.get("allow_insecure_ws").isJsonPrimitive()
            && wb.get("allow_insecure_ws").getAsJsonPrimitive().isBoolean() && wb.get("allow_insecure_ws").getAsBoolean());
        r.addProperty("template_version", templateVersion());
        r.addProperty("default_ai_api_url", str(root, "default_ai_api_url", "http://127.0.0.1:8000/api/chat"));
        r.addProperty("lottery_reward_command", str(root, "lottery_reward_command", "sr give_lottery %1$s %2$d"));
        return r;
    }

    private static void loadTemplate() {
        try (InputStream in = ConfigFileManager.class.getResourceAsStream(TEMPLATE_RESOURCE)) {
            if (in == null) {
                throw new IOException("resource not found");
            }

            template = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (!template.has("_template_version")) {
                template.addProperty("_template_version", 1);
            }
        } catch (Exception e) {
            LOGGER.error("模板资源 {} 加载失败，使用内置兜底默认（跳过自动迁移）", TEMPLATE_RESOURCE, e);
            template = fallbackDefaults();
            templateLoadFailed = true;
        }
    }

    private static JsonObject fallbackDefaults() {
        JsonObject o = new JsonObject();
        o.addProperty("_template_version", 2);
        o.addProperty("default_ai_api_url", "http://127.0.0.1:8000/api/chat");
        o.addProperty("lottery_reward_command", "sr give_lottery %1$s %2$d");
        JsonObject wb = new JsonObject();
        wb.addProperty("enabled", false);
        wb.addProperty("url", "ws://127.0.0.1:3000/ws");
        wb.addProperty("allow_insecure_ws", false);
        wb.addProperty("token", "dev-bridge-token");
        wb.addProperty("server_id", "habitatrain");
        wb.addProperty("server_name", "残月哈比快车");
        wb.addProperty("server_description", "");
        wb.addProperty("server_address", "zx2.sjcmc.cn:36197");
        o.add("web_bridge", wb);
        return o;
    }

    private static JsonObject fillMerge(JsonObject template, JsonObject disk) {
        JsonObject merged = disk.deepCopy();

        for (String k : template.keySet()) {
            JsonElement tplVal = template.get(k);
            JsonElement diskVal = merged.get(k);
            if (diskVal == null) {
                merged.add(k, tplVal.deepCopy());
            } else if (tplVal.isJsonObject()) {
                if (diskVal.isJsonObject()) {
                    merged.add(k, fillMerge(tplVal.getAsJsonObject(), diskVal.getAsJsonObject()));
                } else {
                    merged.add(k, tplVal.deepCopy());
                }
            } else if (tplVal.isJsonPrimitive() && !diskVal.isJsonPrimitive()) {
                merged.add(k, tplVal.deepCopy());
            }
        }

        return merged;
    }

    private static void writeConfig(Path path, JsonObject config) throws IOException {
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "npcai-server-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(config), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path configPath() {
        Path dir = configDirOverride;
        if (dir == null) {
            dir = FabricLoader.getInstance().getGameDir().resolve("config");
        }

        return dir.resolve(FILE_NAME);
    }

    private static Path backupPath(Path configFile, int diskVer) {
        String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        return configFile.resolveSibling("npcai-server.json.bak-v" + diskVer + "-" + ts + ".json");
    }

    private static String str(JsonObject o, String key, String fallback) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : fallback;
    }

    static void setConfigDirForTest(Path dir) {
        resetForTest();
        configDirOverride = dir;
    }

    static void resetForTest() {
        configDirOverride = null;
        template = null;
        root = null;
        loaded = false;
        templateLoadFailed = false;
        migrated = false;
    }

    public record PatchResult(boolean ok, boolean reconnect) {
    }
}
