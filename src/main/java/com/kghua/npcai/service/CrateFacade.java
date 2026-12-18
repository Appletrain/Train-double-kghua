package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.skin.SkinQuality;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 开箱（网站 crate.list / crate.open）：绿苹果经济的**唯一产出通道**。
 *
 * 3.0.0（09-29）新建。上游换血把「抽卡池」整块换成了「箱子 + 专用钥匙」，并且：
 * - 箱子有**每品质的周/月产出配额**（CrateOutputQuota），是运营控制通胀的闸门；
 * - 开箱只接受 {@link ServerPlayer}（上游没有离线开箱入口）→ 网站必须明确提示「请先进入游戏再开箱」
 *   而不是让玩家以为是 bug；
 * - 开箱**不会**把奖励直接塞背包：皮肤进账户仓库、附加奖励（绿苹果/卡/箱/钥匙）各自入账。
 *
 * 关于名字：箱子名优先取管理端在 configJson 里配的中文（{@code CratePool.name}），
 * 再退到翻译键 / id——上游语言文件里只有 {@code .hint} 没有名称条目（见 {@link LangDict}）。
 *
 * 关于钥匙：不同箱子有各自专用钥匙（{@code crates.wrong_key}「这把钥匙不能开启该箱子」），
 * 所以每个箱子都带上自己的钥匙 id 与**玩家持有数**，网站不需要自己配钥匙。
 */
public final class CrateFacade {

    private CrateFacade() {}

    /**
     * 箱子目录 + 玩家钥匙库存：
     * `{crates:[{id,name,description,enabled,archived,color,primary,prism,keyId,keyName,
     *            keyCount,drawCount,rollCount,minimumSkinCount,rewardMode,hasCrate,
     *            rewards:[{kind,id,amount,quality,qualityLabel,name}], quotas:[…], extras:[…]}],
     *   keys:[{id,name,count}], ready:bool}`
     *
     * 已归档（archived）的箱子不下发；已停用（enabled=false）的照常下发但带 `enabled:false`，
     * 由网站灰掉并显示「该箱子当前已停用」——比直接消失更容易让玩家理解。
     */
    public static JsonObject list(MinecraftServer server, String gameId) {
        JsonObject r = new JsonObject();
        JsonArray crates = new JsonArray();
        JsonArray keys = new JsonArray();
        r.add("crates", crates);
        r.add("keys", keys);

        boolean ready;
        try {
            ready = HabiAssets.ready();
        } catch (Throwable t) {
            ready = false;
        }
        r.addProperty("ready", ready);

        UUID uuid = OfflineUuid.of(gameId);
        Map<String, Integer> inv = inventory(uuid);
        // 玩家持有的 crateId → 数量 与 keyId → 数量（两种 id 形态都认，见 keyCountOf）
        Map<String, Integer> keyCounts = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : inv.entrySet()) {
            JsonObject k = new JsonObject();
            String id = e.getKey();
            k.addProperty("id", id);
            k.addProperty("name", LangDict.keyName(server, "", keyIdOf(id)));
            k.addProperty("count", e.getValue() == null ? 0 : e.getValue());
            keys.add(k);
            keyCounts.put(id, e.getValue() == null ? 0 : e.getValue());
        }

        for (LotteryOperations.Crate entry : entries()) {
            if (entry == null || entry.archived()) continue;
            JsonObject c = crateJson(server, entry, keyCounts, inv);
            if (c != null) crates.add(c);
        }
        return r;
    }

    /** 单个箱子 → JSON（含配额与附加奖励）；宿主接口不可用时返回空配额列表而不是报错 */
    private static JsonObject crateJson(MinecraftServer server, LotteryOperations.Crate entry,
            Map<String, Integer> keyCounts, Map<String, Integer> inv) {
        String id = entry.id();
        if (id == null || id.isBlank()) return null;
        JsonObject pool = CrateQuotaBridge.poolInfo(id);

        JsonObject c = new JsonObject();
        c.addProperty("id", id);
        // 名字：管理端配置 > 翻译键 > id
        c.addProperty("name", LangDict.crateName(server, str(pool, "name"), entry.nameKey(), id));
        c.addProperty("description",
            LangDict.crateDesc(server, str(pool, "description"), entry.nameKey(), id));
        // enabled：池状态是运行时权威；快照缺失就退回目录条目的值
        c.addProperty("enabled", pool.has("enabled") ? pool.get("enabled").getAsBoolean() : entry.enabled());
        c.addProperty("color", entry.color());
        SkinQuality primary = entry.primary();
        c.addProperty("primary", primary == null ? "" : primary.id());
        c.addProperty("primaryLabel", primary == null ? "" : LangDict.qualityLabel(server, primary.id()));
        c.addProperty("prism", entry.prism());
        c.addProperty("drawCount", intOf(pool, "skinDrawCount", entry.skinDrawCount()));
        c.addProperty("rollCount", intOf(pool, "rollCount", entry.rollCount()));
        c.addProperty("minimumSkinCount", intOf(pool, "minimumSkinCount", entry.minimumSkinCount()));
        c.addProperty("rewardMode", pool.has("rewardMode") ? str(pool, "rewardMode") : str(entry.rewardMode()));
        c.addProperty("badge", str(entry.badge()));

        // 钥匙：这个箱子专用的那一把 + 玩家持有数（钥匙 id 的两种形态都试一遍）
        String keyId = entry.keyId();
        c.addProperty("keyId", keyId == null ? "" : keyId);
        c.addProperty("keyItemId", safeKeyItemId(id));
        c.addProperty("keyName", LangDict.keyName(server, entry.keyName(), id));
        c.addProperty("keyCount", keyCountOf(keyCounts, keyId, id));
        c.addProperty("hasCrate", crateCountOf(inv, id) > 0);
        c.addProperty("crateCount", crateCountOf(inv, id));

        // 奖励预览（上游自己的 publicRewards 快照；皮肤条目补中文名）
        JsonArray rewards = new JsonArray();
        if (entry.rewards() != null) {
            for (LotteryOperations.RewardPreview p : entry.rewards()) {
                if (p == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("kind", p.kind() == null ? "" : p.kind());
                o.addProperty("id", p.id() == null ? "" : p.id());
                o.addProperty("amount", p.amount());
                o.addProperty("quality", p.quality() == null ? "" : p.quality());
                o.addProperty("qualityLabel", LangDict.qualityLabel(server, p.quality()));
                addSkinName(server, o, p.id());
                rewards.add(o);
            }
        }
        c.add("rewards", rewards);

        // 品质产出配额（运营闸门）：反射不可用时给空数组，网站显示「上限以游戏内为准」
        c.add("quotas", CrateQuotaBridge.quotaOf(id));
        c.add("extras", CrateQuotaBridge.extraRewards(id));
        return c;
    }

    /**
     * 开箱（**必须在线**）：转调上游 {@code CrateService.open(player, crateId, keyId)}——
     * 扣箱扣钥匙、配额判定、奖励入账全部由上游在同一处完成，我们不做任何复刻。
     *
     * 返回 `{crateId,keyId,type,skin,skinName,quality,qualityLabel,message,weeklyRemaining,
     *        monthlyRemaining,rewards:[…]}`；开箱失败（配额/钥匙不对/停用）由上游给出
     * {@code success=false} + 中文 message，这里按 `E_VALIDATION` 抛给网站。
     */
    public static JsonObject open(MinecraftServer server, String gameId, String crateId, String keyId)
        throws WebException {
        if (crateId == null || crateId.isBlank()) {
            throw new WebException("E_VALIDATION", "缺少 crateId");
        }
        HabiAssets.requireReady();
        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        if (player == null) {
            throw new WebException("E_OFFLINE_PLAYER", "请先进入游戏再开箱");
        }

        // 未指定钥匙时用这个箱子自己的专用钥匙（与游戏内点开箱同一条路）。
        // 必须是**带命名空间的物品 id**（habitrain_lottery:key_amethyst）：上游 CrateService.open 的
        // 前置校验是 keyItemId(crateId).equals(keyArg)，传裸 key_amethyst（entry.keyId()）会直接被判
        // crates.wrong_key「这把钥匙不能开启该箱子」——网站开箱只发 crateId，走的就是这条回退路径。
        String useKey = keyId;
        if (useKey == null || useKey.isBlank()) {
            useKey = str(safeKeyItemId(crateId));
            if (useKey.isBlank()) {
                LotteryOperations.Crate entry = find(crateId);
                useKey = entry == null ? "" : str(entry.keyItemId());
            }
        }

        LotteryOperations.OpenResult res;
        try {
            res = LotteryOperations.current().open(player, crateId, useKey);
        } catch (Throwable t) {
            NpcAiLog.LOGGER.error("[开箱] {} 开 {} 失败", gameId, crateId, t);
            throw new WebException("E_INTERNAL", "开箱服务异常，请稍后在游戏内查看仓库");
        }
        if (res == null) {
            throw new WebException("E_INTERNAL", "开箱服务未返回结果");
        }

        String message = LangDict.crateMessage(server, res.message());
        if (!res.success()) {
            // 上游的中文文案本就是给玩家看的（crates.*），直接透传
            throw new WebException("E_VALIDATION", message == null || message.isBlank() ? "开箱未完成" : message);
        }

        JsonObject r = new JsonObject();
        r.addProperty("crateId", res.crateId());
        r.addProperty("keyId", res.keyId());
        r.addProperty("type", LangDict.wire(LangDict.canonical(res.type())));
        r.addProperty("skin", res.skin());
        if (res.skin() != null && !res.skin().isBlank()) {
            r.addProperty("skinName", LangDict.skinName(server, res.type(), res.skin()));
        }
        r.addProperty("quality", res.quality() == null ? "" : res.quality().id());
        r.addProperty("qualityLabel", res.quality() == null ? "" : LangDict.qualityLabel(server, res.quality().id()));
        r.addProperty("message", message == null ? "" : message);
        r.addProperty("weeklyRemaining", res.weeklyRemaining());
        r.addProperty("monthlyRemaining", res.monthlyRemaining());
        r.addProperty("inventoryRevision", res.inventoryRevision());

        JsonArray rewards = new JsonArray();
        if (res.rewards() != null) {
            for (LotteryOperations.Reward w : res.rewards()) {
                if (w == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("kind", w.kind() == null ? "" : w.kind());
                o.addProperty("id", w.id() == null ? "" : w.id());
                o.addProperty("amount", w.amount());
                addSkinName(server, o, w.id());
                rewards.add(o);
            }
        }
        r.add("rewards", rewards);
        return r;
    }

    // ---------- 工具 ----------

    private static java.util.List<LotteryOperations.Crate> entries() {
        try {
            java.util.List<LotteryOperations.Crate> e = LotteryOperations.current().crates();
            return e == null ? java.util.List.of() : e;
        } catch (Throwable t) {
            return java.util.List.of();
        }
    }

    /** 目录条目（归档的也找，开箱时要用它的 keyId） */
    private static LotteryOperations.Crate find(String crateId) {
        try {
            return LotteryOperations.current().crate(crateId);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Map<String, Integer> inventory(UUID uuid) {
        try {
            Map<String, Integer> m = LotteryOperations.current().inventory(uuid);
            return m == null ? Map.of() : m;
        } catch (Throwable t) {
            return Map.of();
        }
    }

    /**
     * 玩家持有该箱子钥匙的数量。inventory 的键既可能是完整物品 id
     * （{@code habitrain_lottery:key_amethyst}）也可能是裸 id（{@code amethyst}），
     * 两种形态都试，避免猜错。
     */
    private static int keyCountOf(Map<String, Integer> keyCounts, String rawKeyId, String crateId) {
        String itemId = safeKeyItemId(crateId);
        int n = 0;
        if (rawKeyId != null) {
            Integer a = keyCounts.get(rawKeyId);
            if (a != null) n += a;
        }
        if (itemId != null) {
            Integer b = keyCounts.get(itemId);
            if (b != null) n += b;
            // 物品 id 的 path 部分（去命名空间）也认一次
            int colon = itemId.indexOf(':');
            if (colon >= 0) {
                Integer c = keyCounts.get(itemId.substring(colon + 1));
                if (c != null) n += c;
            }
        }
        return n;
    }

    /** 玩家持有该箱子的数量 */
    private static int crateCountOf(Map<String, Integer> inv, String crateId) {
        String itemId = safeCrateItemId(crateId);
        int n = 0;
        Integer a = inv.get(crateId);
        if (a != null) n += a;
        if (itemId != null) {
            Integer b = inv.get(itemId);
            if (b != null) n += b;
            int colon = itemId.indexOf(':');
            if (colon >= 0) {
                Integer c = inv.get(itemId.substring(colon + 1));
                if (c != null) n += c;
            }
        }
        return n;
    }

    private static String safeKeyItemId(String crateId) {
        try {
            return LotteryOperations.current().keyItemId(crateId);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String safeCrateItemId(String crateId) {
        try {
            return LotteryOperations.current().crateItemId(crateId);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 物品 id → 裸 id（{@code habitrain_lottery:key_amethyst} → {@code amethyst}），用于查钥匙名 */
    private static String keyIdOf(String itemId) {
        if (itemId == null) return "";
        String s = itemId;
        int colon = s.indexOf(':');
        if (colon >= 0) s = s.substring(colon + 1);
        return s.startsWith("key_") ? s.substring(4) : s;
    }

    /** 奖励 id 是皮肤条目（{@code knife/anubis}）时补一个中文名，其余 kind 不动 */
    private static void addSkinName(MinecraftServer server, JsonObject o, String id) {
        if (id == null) return;
        int slash = id.indexOf('/');
        if (slash <= 0 || slash >= id.length() - 1) return;
        String name = LangDict.skinName(server, id.substring(0, slash), id.substring(slash + 1));
        if (name != null && !name.isBlank()) o.addProperty("name", name);
    }

    private static String str(JsonObject o, String key) {
        try {
            return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static String str(String s) {
        return s == null ? "" : s;
    }

    private static int intOf(JsonObject o, String key, int def) {
        try {
            return o != null && o.has(key) ? o.get(key).getAsInt() : def;
        } catch (Throwable t) {
            return def;
        }
    }
}
