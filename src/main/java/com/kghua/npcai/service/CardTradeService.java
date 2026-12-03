package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiAssetResult;
import com.habitrain.lottery.api.player.HabiCardApi;
import com.habitrain.lottery.api.player.HabiCardKind;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 角色卡交易服务（网站「角色卡交易」的权威执行端，09-14）。
 *
 * 卡的真身在 habitrain 背包（离线 JSON 落盘 + SRE 在线内存态），网站只做撮合/展示，
 * 卡的增减一律走本服务：
 * - cards.snapshot：玩家各类角色卡数量（在线读内存权威、离线读盘）+ 支持位标志。
 * - cards.transfer：批量增减（幂等 settleId + 全量预检 + 逐项执行 + 失败反向回滚）。
 *
 * <p>2.6.1（09-17）：改走作者官方 API {@link HabiCardApi}，原先那套「编译用 1.0.1 jar → 新卡种靠
 * 反射探测」的 shim（PlayerCardAdminService.mutateSelfSelect / LocalBackpackStore.selfSelectCards
 * 两个 Method 句柄 + selfSelectSupported 探测）整块删除。现在：
 * - 卡种由 {@link HabiCardKind} 枚举给出（civilian/neutral/neutral_for_killer/killer/self_select/
 *   limit_break 共 6 种），作者以后加卡种这里不用改；
 * - 快照恒带全部 6 个键、缺省 0（{@code HabiCardApi.all} 保证），不再需要「4 类固定 + 自选卡另读背包」；
 * - 版本能力位 selfSelectSupported / limitBreakSupported 恒 true —— 本 mod 的 depends 已收紧到
 *   habitrain_lottery &gt;= 1.1.6，这两个能力是编译期保证的，字段只是保留给网站协议。
 *
 * 并发：命令在主线程串行 dispatch（CommandDispatcher），「预检 → 执行」之间无并发间隙。
 */
public final class CardTradeService {

    /** 卡不足的固定文案（与网站前端一致） */
    public static final String NO_CARD_MSG = "您的角色卡数量不足！";
    private static final int MAX_ITEMS = 40;
    /** 与作者 API 的 HabiAssetPolicy.MAX_CARD_DELTA 一致（超出会被 API 判 INVALID_VALUE） */
    private static final int MAX_DELTA = 1000;

    /** 已处理 settleId 的 LRU（防网站重试/Node 重启重放导致重复交易；≤5000 内存有界） */
    private static final Map<String, Boolean> SEEN = new LinkedHashMap<>(5000, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 5000;
        }
    };

    private CardTradeService() {}

    /** 卡快照：{gameId, online, status, cards{6 种卡}, selfSelectSupported, limitBreakSupported} */
    public static JsonObject snapshot(MinecraftServer server, String gameId) throws WebException {
        if (gameId == null || gameId.isBlank() || gameId.length() > 32) {
            throw new WebException("E_VALIDATION", "gameId 无效");
        }
        UUID uuid = resolveUuid(server, gameId);
        ServerPlayer online = server.getPlayerList().getPlayerByName(gameId);
        boolean ready = HabiAssets.ready();

        JsonObject cards = new JsonObject();
        for (HabiCardKind kind : HabiCardKind.ordered()) {
            cards.addProperty(kind.id(), 0); // 先铺满，未就绪/存档损坏时也保证键集恒定
        }
        for (Map.Entry<String, Integer> e : HabiCardApi.all(uuid).entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            cards.addProperty(e.getKey(), e.getValue());
        }

        JsonObject r = new JsonObject();
        r.addProperty("gameId", gameId);
        r.addProperty("online", online != null);
        r.addProperty("status", ready ? "OK" : "NOT_READY");
        r.add("cards", cards);
        r.addProperty("selfSelectSupported", true);
        r.addProperty("limitBreakSupported", true);
        return r;
    }

    /**
     * 批量增减角色卡。args: {settleId, items:[{gameId, type, delta}]}
     * - delta 为带符号增量（买家付卡 = 负数、买家得卡/卖家得卡 = 正数），限 -1000..1000 且非 0；
     * - 整批预检（任一玩家卡数不足 → E_NO_CARD，一条都不执行）；
     * - 幂等 settleId（重复请求返回 duplicate:true，不重复执行）；
     * - 执行中任一项失败 → 反向回滚已完成项并抛 E_CARD_MUTATE（网站侧不动库）。
     */
    public static JsonObject transfer(MinecraftServer server, JsonObject args) throws WebException {
        String settleId = args.has("settleId") && !args.get("settleId").isJsonNull()
            ? args.get("settleId").getAsString() : "";
        if (settleId.isBlank() || settleId.length() > 128) {
            throw new WebException("E_VALIDATION", "缺少 settleId");
        }
        JsonElement itemsEl = args.get("items");
        if (itemsEl == null || !itemsEl.isJsonArray()) {
            throw new WebException("E_VALIDATION", "缺少 items");
        }
        JsonArray items = itemsEl.getAsJsonArray();
        if (items.size() == 0 || items.size() > MAX_ITEMS) {
            throw new WebException("E_VALIDATION", "items 为空或过多");
        }
        HabiAssets.requireReady();

        synchronized (SEEN) {
            if (SEEN.containsKey(settleId)) {
                JsonObject r = new JsonObject();
                r.addProperty("applied", false);
                r.addProperty("duplicate", true);
                return r;
            }
        }

        // 解析 + 预检（整批失败则一条都不执行）
        List<Entry> parsed = new ArrayList<>(items.size());
        Map<String, Map<String, Integer>> counts = new HashMap<>();
        for (JsonElement el : items) {
            if (!el.isJsonObject()) throw new WebException("E_VALIDATION", "角色卡条目不合法");
            JsonObject it = el.getAsJsonObject();
            String gameId = it.has("gameId") && !it.get("gameId").isJsonNull()
                ? it.get("gameId").getAsString() : "";
            String type = it.has("type") && !it.get("type").isJsonNull()
                ? it.get("type").getAsString().toLowerCase(Locale.ROOT) : "";
            int delta;
            try {
                delta = it.get("delta").getAsInt();
            } catch (Exception e) {
                throw new WebException("E_VALIDATION", "角色卡条目不合法");
            }
            if (gameId.isBlank() || gameId.length() > 32 || delta == 0 || Math.abs(delta) > MAX_DELTA) {
                throw new WebException("E_VALIDATION", "角色卡条目不合法");
            }
            HabiCardKind kind = HabiCardKind.parse(type);
            if (kind == null) {
                throw new WebException("E_VALIDATION", "未知的角色卡类型: " + type);
            }
            if (delta < 0) {
                Map<String, Integer> own = counts.get(gameId);
                if (own == null) {
                    own = new HashMap<>(HabiCardApi.all(resolveUuid(server, gameId)));
                    counts.put(gameId, own);
                }
                int have = own.getOrDefault(kind.id(), 0);
                if (have + delta < 0) {
                    throw new WebException("E_NO_CARD", NO_CARD_MSG);
                }
                own.put(kind.id(), have + delta); // 同批多项累计，防「分两项各扣 6 张但只有 10 张」漏检
            }
            parsed.add(new Entry(gameId, kind, delta));
        }

        // 执行（失败反向回滚已完成项）
        List<Entry> done = new ArrayList<>(parsed.size());
        for (Entry e : parsed) {
            String err = applyOne(server, e);
            if (err != null) {
                rollback(server, done);
                throw new WebException("E_CARD_MUTATE", err);
            }
            done.add(e);
        }

        synchronized (SEEN) {
            SEEN.put(settleId, Boolean.TRUE);
        }
        JsonObject r = new JsonObject();
        r.addProperty("applied", true);
        r.addProperty("duplicate", false);
        return r;
    }

    /** 单项执行：返回 null 表示成功，否则返回失败文案（作者 API 的中文 message 直接可用） */
    private static String applyOne(MinecraftServer server, Entry e) {
        try {
            HabiAssetResult res = HabiCardApi.add(resolveUuid(server, e.gameId), e.kind, e.delta);
            if (res == null || res.failed()) {
                return res == null || res.message() == null || res.message().isBlank()
                    ? "角色卡变更失败" : res.message();
            }
            return null;
        } catch (Throwable t) {
            NpcAiMod.LOGGER.warn("[角色卡] 变更失败 {} {} {}", e.gameId, e.kind.id(), e.delta, t);
            return "角色卡变更失败：" + t.getClass().getSimpleName();
        }
    }

    /** 反向回滚（尽力而为：逐项取反已完成的变更；回滚本身失败只记日志，网站侧仍按失败处理） */
    private static void rollback(MinecraftServer server, List<Entry> done) {
        for (int i = done.size() - 1; i >= 0; i--) {
            Entry e = done.get(i);
            String err = applyOne(server, new Entry(e.gameId, e.kind, -e.delta));
            if (err != null) {
                NpcAiMod.LOGGER.error("[角色卡] 回滚失败 {} {} {}：{}", e.gameId, e.kind.id(), e.delta, err);
            }
        }
        if (!done.isEmpty()) {
            NpcAiMod.LOGGER.warn("[角色卡] 已回滚 {} 项", done.size());
        }
    }

    /** 玩家名 → UUID：在线玩家 → 档案缓存 → 离线 UUID（与服务器 UUID 约定一致） */
    private static UUID resolveUuid(MinecraftServer server, String gameId) {
        ServerPlayer p = server.getPlayerList().getPlayerByName(gameId);
        if (p != null) return p.getUUID();
        try {
            var opt = server.getProfileCache().get(gameId);
            if (opt.isPresent()) return opt.get().getId();
        } catch (Throwable ignored) {
        }
        return OfflineUuid.of(gameId);
    }

    /** 一条角色卡变更（带符号增量）；kind 由作者 API 的枚举给出，不再自己映射 SRE 阵营卡类型 */
    private record Entry(String gameId, HabiCardKind kind, int delta) {}
}
