package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 地图作者（habitrain_core.json → modeMapVote.maps.&lt;mapId&gt;.author）网站桥命令。
 *
 * <p>写入严格走 habitrain_core 2.2.0 的配置提交协议 v1（docs/配置提交协议.md）：</p>
 * <ul>
 *   <li>只生成 modeMapVote.maps.&lt;id&gt;.author 的最小 ConfigPatch delta；</li>
 *   <li>作者文本由核心 MapVoteEntry.normalizeAuthor 归一化（单行、≤64 字符）；</li>
 *   <li>在服务端主线程调用 ConfigManager.submitPatch(patch, baseRevision, BACKPACK_MAP_VOTE, "")，
 *       由核心完成 schema 校验、原子写盘、revision 递增与运行时刷新；</li>
 *   <li>保存成功后与 ConfigSubmissionService 相同：使地图介绍缓存失效、广播 MapVoteProfilePayload
 *       与 FullConfigSyncPayload，客户端登车票作者即时刷新。</li>
 * </ul>
 * <p>不直接改盘上的 habitrain_core.json，也不修改 habitrain_core 源码；核心缺少 2.2.0 作者字段时
 * 返回 E_UNSUPPORTED。反射调用只涉及核心对外公开的方法/字段，便于旧核心安全降级。</p>
 *
 * <p>命令（均要求 gameId 为 NPC 管理员，与 config.get/config.set 一致）：</p>
 * <ul>
 *   <li>{@code map.authors.get} {@code {gameId}} →
 *       {@code {revision, maps:[{id,displayName,author,enabled,minPlayers,maxPlayers}]}}</li>
 *   <li>{@code map.authors.set} {@code {gameId, authors:{mapId:author}, baseRevision?}} →
 *       {@code {status, saved, message, revision, changed, unchanged, maps}}</li>
 * </ul>
 * <p>空字符串表示清除作者（patch.remove）；未知地图 ID 整批拒绝，不新增不存在的地图条目。</p>
 */
public class MapAuthorsHandler implements CommandDispatcher.Handler {
    static final int MAX_BATCH = 256;
    static final int MAX_AUTHOR_LENGTH = 64;
    static final int DEFAULT_MAX_PATCH_BYTES = 30_000;

    public static final String CMD_GET = "map.authors.get";
    public static final String CMD_SET = "map.authors.set";

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        if (server == null) {
            throw new WebException("E_INTERNAL", "服务器尚未就绪");
        }
        if (!server.isSameThread()) {
            throw new WebException("E_INTERNAL", "地图作者写入必须在服务器主线程执行");
        }
        String gameId = HandlerUtil.requireGameId(args);
        HandlerUtil.requireAdmin(server, gameId);
        CoreBridge bridge = new ReflectiveCoreBridge();
        return switch (cmd) {
            case CMD_GET -> snapshot(bridge);
            case CMD_SET -> setAuthors(server, args, bridge);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }

    /** 核心配置提交协议的窄接口，便于自测替换真实 ConfigManager。 */
    interface CoreBridge {
        long revision() throws WebException;

        JsonObject authoritativeConfig() throws WebException;

        String normalizeAuthor(String raw) throws WebException;

        int maxPatchBytes();

        SubmitResult submitPatch(JsonObject patch, long baseRevision) throws WebException;

        /** 保存成功后的客户端同步（与核心 ConfigSubmissionService 保存成功分支一致）。 */
        void publishAfterSave(MinecraftServer server, long revision);
    }

    record SubmitResult(String status, String message) {}

    static JsonObject snapshot(CoreBridge bridge) throws WebException {
        JsonObject root = bridge.authoritativeConfig();
        return mapsSnapshot(root, bridge.revision());
    }

    static JsonObject setAuthors(MinecraftServer server, JsonObject args, CoreBridge bridge) throws WebException {
        // 真实入口 handle() 已断言服务器主线程与管理员权限；本方法保持纯逻辑以便自测替换 CoreBridge。
        JsonObject authors = args != null && args.has("authors") && args.get("authors").isJsonObject()
                ? args.getAsJsonObject("authors")
                : null;
        if (authors == null) {
            throw new WebException("E_VALIDATION", "缺少 authors 对象");
        }
        if (authors.size() == 0) {
            throw new WebException("E_VALIDATION", "authors 不能为空");
        }
        if (authors.size() > MAX_BATCH) {
            throw new WebException("E_VALIDATION", "单次最多写入 " + MAX_BATCH + " 张地图的作者");
        }
        for (Map.Entry<String, JsonElement> entry : authors.entrySet()) {
            JsonElement value = entry.getValue();
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new WebException("E_VALIDATION", "地图作者必须是字符串: " + entry.getKey());
            }
        }

        JsonObject root = bridge.authoritativeConfig();
        long currentRevision = bridge.revision();
        long baseRevision = parseBaseRevision(args, currentRevision);
        JsonObject maps = mapsOf(root);
        if (maps == null) {
            throw new WebException("E_UNSUPPORTED", "核心配置缺少 modeMapVote.maps，无法写入地图作者");
        }

        List<String> changed = new ArrayList<>();
        List<String> unchanged = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        JsonObject set = new JsonObject();
        JsonArray remove = new JsonArray();
        for (Map.Entry<String, JsonElement> entry : authors.entrySet()) {
            String mapId = entry.getKey();
            JsonElement mapElement = maps.get(mapId);
            if (mapId == null || mapId.isBlank() || mapElement == null || !mapElement.isJsonObject()) {
                missing.add(String.valueOf(mapId));
                continue;
            }
            String normalized = bridge.normalizeAuthor(entry.getValue().getAsString());
            if (normalized == null) normalized = "";
            if (normalized.length() > MAX_AUTHOR_LENGTH) {
                throw new WebException("E_VALIDATION", "地图作者超过 " + MAX_AUTHOR_LENGTH + " 字符: " + mapId);
            }
            JsonObject mapObj = mapElement.getAsJsonObject();
            String before = stringValue(mapObj, "author");
            String pointer = "/modeMapVote/maps/" + escapePointer(mapId) + "/author";
            if (normalized.isEmpty()) {
                if (mapObj.has("author")) {
                    remove.add(pointer);
                    changed.add(mapId);
                } else {
                    unchanged.add(mapId);
                }
            } else if (normalized.equals(before)) {
                unchanged.add(mapId);
            } else {
                set.addProperty(pointer, normalized);
                changed.add(mapId);
            }
        }
        if (!missing.isEmpty()) {
            throw new WebException("E_VALIDATION", "未知地图 ID: " + joinedLimited(missing, 8));
        }

        JsonObject patch = new JsonObject();
        patch.add("set", set);
        patch.add("remove", remove);
        int patchBytes = patch.toString().getBytes(StandardCharsets.UTF_8).length;
        if (patchBytes > bridge.maxPatchBytes()) {
            throw new WebException("E_VALIDATION", "作者批量超过配置协议上限（" + bridge.maxPatchBytes() + " 字节）");
        }

        SubmitResult result = bridge.submitPatch(patch, baseRevision);
        String status = result == null || result.status() == null ? "FAILED" : result.status();
        String message = result == null || result.message() == null ? "" : result.message();
        if ("CONFLICT".equals(status)) {
            throw new WebException("E_CONFLICT", message.isBlank() ? "服务器配置已变化，请刷新后重试" : message);
        }
        if ("FAILED".equals(status) || (!"SAVED".equals(status) && !"NO_CHANGE".equals(status))) {
            throw new WebException("E_INTERNAL", message.isBlank() ? "地图作者写入失败" : message);
        }

        if ("SAVED".equals(status)) {
            long savedRevision = bridge.revision();
            try {
                bridge.publishAfterSave(server, savedRevision);
            } catch (Throwable error) {
                NpcAiLog.LOGGER.error("[map.authors] 配置已保存，但发布失败", error);
                message = message.isBlank()
                        ? "配置已保存，但发布失败，请查看服务器日志"
                        : message + "；配置已保存，但发布失败，请查看服务器日志";
            }
        }

        JsonObject out = mapsSnapshot(bridge.authoritativeConfig(), bridge.revision());
        out.addProperty("status", status);
        out.addProperty("saved", "SAVED".equals(status));
        out.addProperty("message", message);
        out.add("changed", stringArray(changed));
        out.add("unchanged", stringArray(unchanged));
        return out;
    }

    static JsonObject mapsSnapshot(JsonObject root, long revision) {
        JsonObject out = new JsonObject();
        out.addProperty("revision", revision);
        JsonArray array = new JsonArray();
        JsonObject maps = mapsOf(root);
        if (maps != null) {
            for (Map.Entry<String, JsonElement> entry : maps.entrySet()) {
                if (entry.getValue() == null || !entry.getValue().isJsonObject()) continue;
                JsonObject map = entry.getValue().getAsJsonObject();
                JsonObject item = new JsonObject();
                item.addProperty("id", entry.getKey());
                item.addProperty("displayName", stringValue(map, "displayName"));
                item.addProperty("author", stringValue(map, "author"));
                item.addProperty("enabled", booleanValue(map, "enabled", true));
                item.addProperty("minPlayers", intValue(map, "minPlayers", 0));
                item.addProperty("maxPlayers", intValue(map, "maxPlayers", 0));
                array.add(item);
            }
        }
        out.add("maps", array);
        return out;
    }

    private static JsonObject mapsOf(JsonObject root) {
        if (root == null || !root.has("modeMapVote") || !root.get("modeMapVote").isJsonObject()) return null;
        JsonObject modeMapVote = root.getAsJsonObject("modeMapVote");
        if (!modeMapVote.has("maps") || !modeMapVote.get("maps").isJsonObject()) return null;
        return modeMapVote.getAsJsonObject("maps");
    }

    private static long parseBaseRevision(JsonObject args, long fallback) throws WebException {
        if (args == null || !args.has("baseRevision") || args.get("baseRevision").isJsonNull()) {
            return fallback;
        }
        JsonElement element = args.get("baseRevision");
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new WebException("E_VALIDATION", "baseRevision 必须是非负整数");
        }
        String raw = element.getAsString();
        if (!raw.matches("-?\\d+")) {
            throw new WebException("E_VALIDATION", "baseRevision 必须是非负整数");
        }
        try {
            long value = Long.parseLong(raw);
            if (value < 0) throw new WebException("E_VALIDATION", "baseRevision 必须是非负整数");
            return value;
        } catch (NumberFormatException error) {
            throw new WebException("E_VALIDATION", "baseRevision 超出范围");
        }
    }

    private static String escapePointer(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }

    private static String stringValue(JsonObject object, String key) {
        if (object == null || !object.has(key)) return "";
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return "";
        return value.getAsString();
    }

    private static boolean booleanValue(JsonObject object, String key, boolean fallback) {
        try {
            return object != null && object.has(key) && object.get(key).isJsonPrimitive()
                    ? object.get(key).getAsBoolean() : fallback;
        } catch (RuntimeException error) {
            return fallback;
        }
    }

    private static int intValue(JsonObject object, String key, int fallback) {
        try {
            return object != null && object.has(key) && object.get(key).isJsonPrimitive()
                    ? object.get(key).getAsInt() : fallback;
        } catch (RuntimeException error) {
            return fallback;
        }
    }

    private static JsonArray stringArray(List<String> values) {
        JsonArray array = new JsonArray();
        for (String value : values) array.add(value);
        return array;
    }

    private static String joinedLimited(List<String> values, int limit) {
        int count = Math.min(values.size(), limit);
        String joined = String.join(", ", values.subList(0, count));
        return values.size() > limit ? joined + " 等 " + values.size() + " 张" : joined;
    }

    /** 调用 habitrain_core 2.2.0 的 MapVoteEntry.normalizeAuthor；旧核心/缺类返回 E_UNSUPPORTED。 */
    static String normalizeAuthorWithCore(String raw) throws WebException {
        try {
            Class<?> entryClass = Class.forName("com.habitrain.core.config.MapVoteEntry");
            Method normalize = entryClass.getMethod("normalizeAuthor", String.class);
            Object result = normalize.invoke(null, raw);
            return result == null ? "" : result.toString();
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError error) {
            throw unsupportedCore();
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            throw new WebException("E_INTERNAL", cause == null ? "地图作者归一化失败" : String.valueOf(cause.getMessage()));
        } catch (IllegalAccessException error) {
            throw unsupportedCore();
        }
    }

    private static WebException unsupportedCore() {
        return new WebException("E_UNSUPPORTED", "当前 habitrain_core 版本不支持地图作者字段（需要 2.2.0 及以上）");
    }

    /** 真实核心适配：只读当前权威配置/版本并经 ConfigManager.submitPatch 走协议 v1。 */
    static final class ReflectiveCoreBridge implements CoreBridge {
        private final Object manager;
        private final Class<?> managerClass;
        private final Object mapVoteScope;
        private final int maxPatchBytes;

        ReflectiveCoreBridge() throws WebException {
            try {
                Class<?> entryClass = Class.forName("com.habitrain.core.config.MapVoteEntry");
                Field authorField = entryClass.getField("author");
                if (authorField == null) throw new NoSuchFieldException("author");
                entryClass.getMethod("normalizeAuthor", String.class);
                managerClass = Class.forName("com.habitrain.core.config.ConfigManager");
                managerClass.getMethod("getInstance");
                managerClass.getMethod("revision");
                managerClass.getMethod("authoritativeSyncJson");
                managerClass.getMethod("getModeMapVoteSettings");
                Class<?> scopeClass = Class.forName("com.habitrain.core.network.ConfigUpdateScope");
                managerClass.getMethod("submitPatch", JsonObject.class, long.class, scopeClass, String.class);
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object scope = Enum.valueOf((Class<? extends Enum>) scopeClass.asSubclass(Enum.class), "BACKPACK_MAP_VOTE");
                mapVoteScope = scope;
                manager = managerClass.getMethod("getInstance").invoke(null);
                if (manager == null) throw new IllegalStateException("ConfigManager 实例为空");
                maxPatchBytes = readMaxPatchBytes();
            } catch (ClassNotFoundException | NoSuchFieldException | NoSuchMethodException | LinkageError error) {
                throw unsupportedCore();
            } catch (InvocationTargetException | IllegalAccessException | IllegalArgumentException error) {
                Throwable cause = error instanceof InvocationTargetException ite ? ite.getCause() : error;
                throw new WebException("E_INTERNAL", "读取核心配置失败: " + (cause == null ? "unknown" : cause));
            }
        }

        private static int readMaxPatchBytes() {
            try {
                Field field = Class.forName("com.habitrain.core.config.ConfigPatch").getField("MAX_BYTES");
                int value = field.getInt(null);
                return value > 0 ? value : DEFAULT_MAX_PATCH_BYTES;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                return DEFAULT_MAX_PATCH_BYTES;
            }
        }

        @Override
        public long revision() throws WebException {
            try {
                return ((Number) managerClass.getMethod("revision").invoke(manager)).longValue();
            } catch (ReflectiveOperationException error) {
                throw new WebException("E_INTERNAL", "读取配置版本失败: " + causeMessage(error));
            }
        }

        @Override
        public JsonObject authoritativeConfig() throws WebException {
            try {
                Object json = managerClass.getMethod("authoritativeSyncJson").invoke(manager);
                if (!(json instanceof String text) || text.isBlank()) {
                    throw new WebException("E_INTERNAL", "核心配置快照为空");
                }
                JsonElement parsed = com.google.gson.JsonParser.parseString(text);
                if (!parsed.isJsonObject()) throw new WebException("E_INTERNAL", "核心配置快照格式无效");
                return parsed.getAsJsonObject();
            } catch (ReflectiveOperationException error) {
                throw new WebException("E_INTERNAL", "读取配置快照失败: " + causeMessage(error));
            } catch (RuntimeException error) {
                if (error instanceof com.google.gson.JsonParseException) {
                    throw new WebException("E_INTERNAL", "核心配置快照 JSON 无效");
                }
                throw error;
            }
        }

        @Override
        public String normalizeAuthor(String raw) throws WebException {
            return normalizeAuthorWithCore(raw);
        }

        @Override
        public int maxPatchBytes() {
            return maxPatchBytes;
        }

        @Override
        public synchronized SubmitResult submitPatch(JsonObject patch, long baseRevision) throws WebException {
            try {
                Class<?> scopeClass = Class.forName("com.habitrain.core.network.ConfigUpdateScope");
                Method submit = managerClass.getMethod("submitPatch", JsonObject.class, long.class, scopeClass, String.class);
                Object result = submit.invoke(manager, patch, baseRevision, mapVoteScope, "");
                Method statusMethod = result.getClass().getMethod("status");
                Method messageMethod = result.getClass().getMethod("message");
                Object status = statusMethod.invoke(result);
                Object message = messageMethod.invoke(result);
                return new SubmitResult(status == null ? "FAILED" : status.toString(),
                        message == null ? "" : message.toString());
            } catch (InvocationTargetException error) {
                Throwable cause = error.getCause();
                String detail = cause == null || cause.getMessage() == null ? "配置提交失败" : cause.getMessage();
                throw new WebException("E_INTERNAL", "配置提交失败: " + detail);
            } catch (ReflectiveOperationException error) {
                throw new WebException("E_INTERNAL", "配置提交调用失败: " + causeMessage(error));
            }
        }

        @Override
        public void publishAfterSave(MinecraftServer server, long revision) {
            if (server == null) {
                throw new IllegalStateException("服务器为空");
            }
            try {
                Class<?> monitor = Class.forName("com.habitrain.core.vote.MapFileMonitor");
                monitor.getMethod("invalidateIntroCache").invoke(null);

                Object settings = managerClass.getMethod("getModeMapVoteSettings").invoke(manager);
                Field mapsField = settings.getClass().getField("maps");
                Object maps = mapsField.get(settings);
                ServerLevel overworld = server.overworld();
                if (overworld != null && maps instanceof Map<?, ?> mapValue) {
                    Class<?> profileStore = Class.forName("com.habitrain.core.vote.MapVoteProfileStore");
                    Method loadFragments = profileStore.getMethod(
                            "loadProfileFragments", ServerLevel.class, Map.class, long.class);
                    Object fragments = loadFragments.invoke(null, overworld, mapValue, revision);
                    if (fragments instanceof Iterable<?> iterable) {
                        for (Object fragment : iterable) {
                            if (fragment instanceof CustomPacketPayload payload) {
                                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                                    ServerPlayNetworking.send(player, payload);
                                }
                            }
                        }
                    }
                }

                Class<?> fullSync = Class.forName("com.habitrain.core.network.FullConfigSyncPayload");
                fullSync.getMethod("broadcastToAll", MinecraftServer.class).invoke(null, server);
            } catch (InvocationTargetException error) {
                Throwable cause = error.getCause() == null ? error : error.getCause();
                throw new IllegalStateException(cause.getMessage() == null ? cause.toString() : cause.getMessage(), cause);
            } catch (ReflectiveOperationException | LinkageError error) {
                throw new IllegalStateException("核心配置发布接口不可用: " + error, error);
            }
        }

        private static String causeMessage(ReflectiveOperationException error) {
            Throwable cause = error instanceof InvocationTargetException ite && ite.getCause() != null ? ite.getCause() : error;
            return cause.getMessage() == null ? cause.toString() : cause.getMessage();
        }
    }
}
