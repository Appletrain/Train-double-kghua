package com.cowboymod.knife;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.NpcAiPaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 一一刃「动作开 / 动作关」服务端持久化（3.4.88）。
 *
 * <p>用户口径（2026-11-11 第五条）：开关<b>只属于一一刃</b>，且是<b>按玩家</b>的（不是按物品栈）：
 * 关闭后别人看你的一一刃就是上游静态 {@code _in_hand} 模型 + 原版持刀姿势。
 *
 * <p>为什么不用物品栈数据组件：上游 {@code InventorySkinApplier} 在装备/换皮时会重写
 * SKIN / CUSTOM_SOUND 等组件，未知组件虽然目前会被保留，但换皮路径一旦变化就可能丢；
 * 而且「关掉动作」是个人的显示偏好，换一把一一刃也应该延续，放玩家身上语义才对。
 *
 * <p>存储：{@code npctalltome/yiyi_blade_action.json}，只记录<b>关闭</b>的 UUID
 * （缺省 = 开）。主线程读写，文件极小。
 */
public final class YiyiBladeActionStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 已关闭动作的玩家（只存 false）。 */
    private static final Set<UUID> DISABLED = new HashSet<>();
    private static boolean loaded = false;

    static {
        NpcAiPaths.registerResetHook(YiyiBladeActionStore::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("yiyi_blade_action.json");
    }

    private static synchronized void resetCache() {
        DISABLED.clear();
        loaded = false;
    }

    private YiyiBladeActionStore() {}

    public static synchronized void syncEnabled(UUID id, boolean enabled) throws java.io.IOException {
        ensureLoaded();
        Set<UUID> next = new HashSet<>(DISABLED);
        if (enabled) next.remove(id);
        else next.add(id);
        AtomicFiles.writeString(file(), GSON.toJson(Map.of("disabled", next)));
        DISABLED.clear();
        DISABLED.addAll(next);
    }

    public static synchronized boolean isEnabled(UUID id) {
        if (id == null) return true;
        ensureLoaded();
        return !DISABLED.contains(id);
    }

    /** @return 改完之后的值 */
    public static synchronized boolean setEnabled(UUID id, boolean enabled) {
        if (id == null) return true;
        ensureLoaded();
        boolean changed = enabled ? DISABLED.remove(id) : DISABLED.add(id);
        if (changed) save();
        return enabled;
    }

    /** 全量快照：UUID → 是否开启（只含关闭的人，缺省开）。 */
    public static synchronized Map<UUID, Boolean> snapshot() {
        ensureLoaded();
        Map<UUID, Boolean> map = new HashMap<>(Math.max(4, DISABLED.size() * 2));
        for (UUID id : DISABLED) {
            map.put(id, Boolean.FALSE);
        }
        return map;
    }

    // ---- 磁盘 ----

    private static void ensureLoaded() {
        if (!loaded) load();
    }

    private static void load() {
        loaded = true;
        DISABLED.clear();
        Path file = file();
        if (!Files.exists(file)) return;
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            if (root.has("disabled") && root.get("disabled").isJsonArray()) {
                JsonArray arr = root.getAsJsonArray("disabled");
                for (JsonElement el : arr) {
                    try {
                        DISABLED.add(UUID.fromString(el.getAsString()));
                    } catch (Exception ignored) {
                        // 单条脏数据跳过
                    }
                }
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("[一一刃] 动作开关读取失败（本次会话按默认开处理，文件保留）", e);
        }
    }

    private static void save() {
        try {
            JsonArray arr = new JsonArray();
            for (UUID id : new ArrayList<>(DISABLED)) {
                arr.add(id.toString());
            }
            JsonObject root = new JsonObject();
            root.add("disabled", arr);
            AtomicFiles.writeString(file(), GSON.toJson(root));
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("[一一刃] 动作开关落盘失败", e);
        }
    }
}
