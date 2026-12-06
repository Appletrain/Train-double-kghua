package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiCardApi;
import com.habitrain.lottery.api.player.HabiCardKind;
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
 * - cards.transfer：批量增减（稳定 settleId + 全量预检 + 逐项持久意图 + 不确定结果待核对）。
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
     * - 执行中任一项失败 → 保留阶段/参数并抛 E_RECONCILIATION；失败结果不能证明该项未落盘。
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

        StringBuilder digestRaw = new StringBuilder("cards");
        List<Entry> parsed = new ArrayList<>(items.size());
        for (JsonElement el : items) {
            if (!el.isJsonObject()) throw new WebException("E_VALIDATION", "角色卡条目不合法");
            JsonObject it = el.getAsJsonObject();
            String gameId = it.has("gameId") && !it.get("gameId").isJsonNull()
                ? it.get("gameId").getAsString() : "";
            String type = it.has("type") && !it.get("type").isJsonNull()
                ? it.get("type").getAsString().toLowerCase(Locale.ROOT) : "";
            int delta;
            try {
                delta = SettlementArguments.integer(it, "delta", 0);
            } catch (Exception e) {
                throw new WebException("E_VALIDATION", "角色卡条目不合法");
            }
            if (gameId.isBlank() || gameId.length() > 32 || gameId.contains("|") || gameId.contains(":")
                    || delta == 0 || delta < -MAX_DELTA || delta > MAX_DELTA) {
                throw new WebException("E_VALIDATION", "角色卡条目不合法");
            }
            HabiCardKind kind = HabiCardKind.parse(type);
            if (kind == null) {
                throw new WebException("E_VALIDATION", "未知的角色卡类型: " + type);
            }
            parsed.add(new Entry(gameId, kind, delta));
            digestRaw.append('|').append(gameId).append(':').append(kind.id()).append(':').append(delta);
        }

        final String ledgerOp = "cards.transfer";
        SettlementLedger.Transaction tx = SettlementLedger.start(ledgerOp, settleId, digestRaw.toString());
        if (tx.duplicate()) {
            JsonObject r = new JsonObject();
            r.addProperty("applied", false);
            r.addProperty("duplicate", true);
            return r;
        }
        return tx.execute(() -> {
            // Resolve once and retain authoritative identities/before counts before the first write.
            Map<String, UUID> identities = new LinkedHashMap<>();
            Map<UUID, Map<String, Integer>> counts = new HashMap<>();
            List<Integer> expectedCounts = new ArrayList<>(parsed.size());
            for (Entry e : parsed) {
                UUID uuid = identities.computeIfAbsent(e.gameId, name -> resolveUuid(server, name));
                Map<String, Integer> own = counts.get(uuid);
                if (own == null) {
                    own = new HashMap<>(HabiCardApi.all(uuid));
                    counts.put(uuid, own);
                }
                int have = own.getOrDefault(e.kind.id(), 0);
                long after = (long) have + e.delta;
                if (after < 0) throw new WebException("E_NO_CARD", NO_CARD_MSG);
                if (after > Integer.MAX_VALUE) throw new WebException("E_VALIDATION", "角色卡数量超限");
                own.put(e.kind.id(), (int) after);
                expectedCounts.add((int) after);
                tx.checkpoint("preflight:" + e.gameId + ";uuid=" + uuid + ";kind=" + e.kind.id() + ";before=" + have);
            }
            for (int i = 0; i < parsed.size(); i++) {
                Entry e = parsed.get(i);
                UUID uuid = identities.get(e.gameId);
                int after = tx.mutate("item[" + i + "];uuid=" + uuid + ";kind=" + e.kind.id() + ";delta=" + e.delta,
                    () -> HabiAssets.require(HabiCardApi.add(uuid, e.kind, e.delta), "角色卡变更失败"));
                if (after != expectedCounts.get(i)) {
                    throw new WebException("E_INTERNAL", "角色卡变更后数量不符，需核对实际应用量");
                }
            }
            tx.commit("items=" + parsed.size());
            JsonObject r = new JsonObject();
            r.addProperty("applied", true);
            r.addProperty("duplicate", false);
            return r;
        });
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
