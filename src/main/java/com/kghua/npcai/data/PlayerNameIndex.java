package com.kghua.npcai.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 玩家名 → 服务器实际 UUID 索引（3.2.4 / W3「数据与游戏内不连通、全部显示 0」修复的组成部分）。
 *
 * <p>背景：网站 game_id 的大小写（或拼写历史）与游戏内实际名不一致时，纯
 * {@code MD5("OfflinePlayer:"+name)} 会算出一个「不存在的玩家」的 UUID，
 * 战绩/邮件/小脑/绿苹果全部查不到 → 网站显示全 0。索引让解析可以大小写无关
 * （见 {@link com.kghua.npcai.webbridge.OfflineUuid} 三级 resolve）。
 *
 * <p><b>写入点</b>：
 * <ul>
 *   <li>玩家 JOIN 时（{@link #remember(ServerPlayer)}，用 {@code player.getUUID()}——
 *       无论是离线服 MD5 UUID 还是正版 UUID，这里记录的都是服务器视角的真实值）；</li>
 *   <li>首次加载时从 {@code usercache.json} 播种（补上「装 3.2.4 之前就玩过、近期还没
 *       重连」的老玩家——他们不进一次服就不会触发 JOIN 写入）。</li>
 * </ul>
 *
 * <p><b>文件</b>：{@code npctalltome/players_index.json}，形如
 * {@code {"players":{"shallowsong":{"name":"Shallowsong","uuid":"..."}}}}。
 * 主线程调用（JOIN/命令），JSON 极小；写入走 tmp + 原子 move，防半截文件。
 * <b>此文件是玩家数据解析的根基，请勿手工删除</b>（删了也不丢资产，重连/重启即重建）。
 */
public final class PlayerNameIndex {
    private static final Path FILE = FabricLoader.getInstance()
        .getGameDir().resolve("npctalltome").resolve("players_index.json");

    /** 服务器自己维护的正版/离线档案缓存（跑服目录下）；用于给索引播种。 */
    private static final Path USER_CACHE = FabricLoader.getInstance()
        .getGameDir().resolve("usercache.json");

    /** name(lowercase) → 条目。TreeMap：文件内容按键排序，diff/人工核对友好。 */
    private static final TreeMap<String, Entry> INDEX = new TreeMap<>();
    private static boolean loaded = false;

    /** 索引条目：游戏内精确拼写 + 服务器实际 UUID。 */
    public record Entry(String name, UUID uuid) {}

    private PlayerNameIndex() {}

    /** 玩家进服：记录该名字 → 实际 UUID（值有变化才落盘）。 */
    public static synchronized void remember(ServerPlayer player) {
        if (player == null) return;
        remember(player.getGameProfile().getName(), player.getUUID());
    }

    public static synchronized void remember(String name, UUID uuid) {
        if (name == null || name.isBlank() || uuid == null) return;
        ensureLoaded();
        String key = name.toLowerCase(Locale.ROOT);
        Entry cur = INDEX.get(key);
        if (cur != null && cur.uuid().equals(uuid) && cur.name().equals(name)) return;
        INDEX.put(key, new Entry(name, uuid));
        save();
        NpcAiMod.LOGGER.info("[玩家索引] 记录 {} → {}", name, uuid);
    }

    /** 大小写无关查询；未记录返回 null。 */
    public static synchronized Entry lookup(String name) {
        if (name == null || name.isBlank()) return null;
        ensureLoaded();
        return INDEX.get(name.trim().toLowerCase(Locale.ROOT));
    }

    public static synchronized int size() {
        ensureLoaded();
        return INDEX.size();
    }

    // ---- 加载/保存（TeleportPointStorage/CabinetBreakReporter 同款模式；主线程调用，JSON 极小） ----

    private static void ensureLoaded() {
        if (!loaded) load();
    }

    private static void load() {
        loaded = true;
        INDEX.clear();
        if (Files.exists(FILE)) {
            try {
                JsonObject root = JsonParser.parseString(Files.readString(FILE, StandardCharsets.UTF_8)).getAsJsonObject();
                if (root.has("players") && root.get("players").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> en : root.getAsJsonObject("players").entrySet()) {
                        try {
                            JsonObject o = en.getValue().getAsJsonObject();
                            INDEX.put(en.getKey().toLowerCase(Locale.ROOT),
                                new Entry(o.get("name").getAsString(), UUID.fromString(o.get("uuid").getAsString())));
                        } catch (Exception ignored) { /* 单条坏数据跳过，不拖垮整份索引 */ }
                    }
                }
            } catch (Exception e) {
                NpcAiMod.LOGGER.error("[玩家索引] 读取失败（将以空索引继续，JOIN 时会重建）", e);
            }
        }
        if (seedFromUserCache()) save();   // 播种结果落盘：此后即便 usercache 被清也能解析
    }

    /** usercache.json 播种：补齐「装 3.2.4 前就玩过、还没重连」的名字。返回是否有新增。 */
    private static boolean seedFromUserCache() {
        if (!Files.exists(USER_CACHE)) return false;
        boolean added = false;
        try {
            JsonArray arr = JsonParser.parseString(Files.readString(USER_CACHE, StandardCharsets.UTF_8)).getAsJsonArray();
            for (JsonElement el : arr) {
                try {
                    JsonObject o = el.getAsJsonObject();
                    String name = o.get("name").getAsString();
                    UUID uuid = UUID.fromString(o.get("uuid").getAsString());
                    String key = name.toLowerCase(Locale.ROOT);
                    if (!INDEX.containsKey(key)) {
                        INDEX.put(key, new Entry(name, uuid));
                        added = true;
                    }
                } catch (Exception ignored) { /* 单条坏数据跳过 */ }
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.warn("[玩家索引] usercache 播种失败（不影响 JOIN 写入）: {}", e.toString());
        }
        return added;
    }

    private static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            JsonObject players = new JsonObject();
            for (Map.Entry<String, Entry> e : INDEX.entrySet()) {
                JsonObject o = new JsonObject();
                o.addProperty("name", e.getValue().name());
                o.addProperty("uuid", e.getValue().uuid().toString());
                players.add(e.getKey(), o);
            }
            JsonObject root = new JsonObject();
            root.addProperty("note", "玩家名(lowercase) → 服务器实际 UUID。JOIN 时写入 + usercache 播种；请勿手工删除。");
            root.add("players", players);
            Path tmp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
            Files.writeString(tmp, root.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception moveEx) {
                Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);   // 个别文件系统不支持原子 move
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("[玩家索引] 写入失败", e);
        }
    }
}
