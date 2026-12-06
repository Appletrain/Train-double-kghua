package com.kghua.npcai.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 交易订单存储（落盘 npctalltome/pending_trades.json）：
 * - 成交 → 直接记一条 status=done 历史（TradeService.buy，买家离线也当场成交，见 TradeService 类注释）
 * - 2.6.2 之前遗留的 status=queued 条目 → 保留人工核对，JOIN 不再无稳定键自动变更资产
 * - 本文件是展示历史，不是资产结算权威；权威去重由 SettlementLedger 永久保留
 * 网站通过 trade.orders 拉取参与记录；500 条仅限制已结算历史，不淘汰待核对凭据。
 */
public final class PendingTradeQueue {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    static {
        NpcAiPaths.registerResetHook(PendingTradeQueue::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("pending_trades.json");
    }

    private static synchronized void resetCache() {
        ENTRIES.clear();
        loaded = false;
        storageFailure = null;
    }
    /** 全局历史上限（含交易中+已完成），超出优先裁剪最旧已结算 */
    private static final int MAX_ENTRIES = 500;

    /** 一条交易记录（字段名即 JSON 键；旧格式条目无 status，反序列化为 null 视为 queued） */
    public static final class PendingEntry {
        public String buyerGameId;
        public String sellerGameId;
        public String type;
        public String skin;
        public long price;
        public long ts;
        public String status;    // null/"queued" = 交易中；"done" = 已完成；"failed" = 失败
        public String reason;    // 仅 failed 非空（中文原因）；done/queued 为 null
        public long settledAt;   // done/failed 的结算时间戳；queued/旧条目为 0
        public boolean coinless; // K币模式：不碰 mod 金币（旧条目默认 false=金币交易）
        public String settleId;  // 3.1.1：网站幂等单号（旧条目/旧文件无此键，反序列化为 null）
        public int quantity = 1; // 3.2.4：整批成交份数（旧条目/旧文件无此键 → 缺省 1；loadIfNeeded 再归一兜底）
    }

    private static final List<PendingEntry> ENTRIES = new ArrayList<>();
    private static boolean loaded = false;
    private static RuntimeException storageFailure;

    private PendingTradeQueue() {}

    /** 成交：补一条已完成历史（TradeService.buy 调用，买家在线/离线都走这里；settleId=网站幂等单号，可空） */
    public static synchronized void recordDone(String buyerGameId, String sellerGameId,
            String type, String skin, long price, String settleId, int quantity) {
        loadIfNeeded();
        PendingEntry e = new PendingEntry();
        e.buyerGameId = buyerGameId;
        e.sellerGameId = sellerGameId;
        e.type = type;
        e.skin = skin;
        e.price = price;
        e.quantity = quantity < 1 ? 1 : quantity;
        e.ts = System.currentTimeMillis();
        e.status = "done";
        e.settledAt = e.ts;
        e.settleId = settleId == null || settleId.isBlank() ? null : settleId;
        appendEntry(e);
        NpcAiLog.LOGGER.info("在线交易完成记录：{} 购买 {} 的 {}:{} ×{}", buyerGameId, sellerGameId, type, skin, e.quantity);
    }

    /**
     * 玩家上线：结算该玩家队列中的「交易中」条目（仅 2.6.2 之前遗留的 queued；新交易不再入队）。
     * 成功 → 标记 done；失败 → 标记 failed + 中文原因。已结算条目跳过（重入防护）。
     */
    public static synchronized void flushPlayer(ServerPlayer buyer, MinecraftServer server) {
        try {
            loadIfNeeded();
        } catch (RuntimeException failure) {
            NpcAiLog.LOGGER.error("[交易] 无法读取旧排队凭据，保留原文件且不变更资产", failure);
            return; // A corrupt history must not disconnect a player on JOIN.
        }
        if (ENTRIES.isEmpty()) return;
        String buyerGameId = buyer.getName().getString();
        boolean changed = false;
        // 快照迭代：循环体内 buyForQueue 可能结构性修改 ENTRIES（08-28 事故：JOIN 事件里
        // getPlayerByName 查不到玩家 → 入队分支 ENTRIES.add → 增强 for 迭代器抛 CME 炸断
        // JOIN → 买家"连接中断"）。快照免疫 CME，循环内对 e 的字段修改引用同一对象仍生效。
        for (PendingEntry e : new ArrayList<>(ENTRIES)) {
            if (!buyerGameId.equals(e.buyerGameId)) continue;
            if (e.status != null && !"queued".equals(e.status)) continue; // done/failed 跳过
            try {
                JsonObject r = TradeService.buyForQueue(server, buyer, e.sellerGameId, e.type, e.skin, e.price, e.coinless,
                    Math.max(1, e.quantity));
                if (r != null && r.has("queued")) {
                    // 防御：buyForQueue 已改为传玩家对象（JOIN 必在线），正常走不到；若返回 queued
                    // 说明未执行转移，保持 queued 等下次上线再试，绝不假标记 done
                    NpcAiLog.LOGGER.warn("离线交易结算跳过（未进入转移）：{} 购买 {} 的 {}:{}",
                        e.buyerGameId, e.sellerGameId, e.type, e.skin);
                    continue;
                }
                e.status = "done";
                e.reason = null;
                e.settledAt = System.currentTimeMillis();
                changed = true;
                // 同买家同款的其他排队条目：已在前一笔完成，标记 failed（不重复扣款/给皮肤），
                // 避免买卖双方看到一堆"您已有该皮肤"的重复失败噪音（08-28 重复购买放大因素）
                for (PendingEntry dup : ENTRIES) {
                    if (dup == e) continue;
                    if (e.buyerGameId.equals(dup.buyerGameId) && e.type.equals(dup.type) && e.skin.equals(dup.skin)
                            && (dup.status == null || "queued".equals(dup.status))) {
                        dup.status = "failed";
                        dup.reason = "重复排队，已在前一笔完成（未重复扣款）";
                        dup.settledAt = System.currentTimeMillis();
                        changed = true;
                    }
                }
                buyer.sendSystemMessage(Component.literal(
                    "§a您在网站上排队的交易已完成：" + e.type + ":" + e.skin + " 已到账！"));
                NpcAiLog.LOGGER.info("离线交易结算完成：{} 购买 {} 的 {}:{}", e.buyerGameId, e.sellerGameId, e.type, e.skin);
            } catch (WebException ex) {
                e.status = "failed";
                e.reason = ex.getMessage() == null ? "结算异常" : ex.getMessage();
                e.settledAt = System.currentTimeMillis();
                changed = true;
                buyer.sendSystemMessage(Component.literal(
                    "§c您在网站上排队的交易失败：" + e.type + ":" + e.skin + "，" + e.reason));
                NpcAiLog.LOGGER.warn("离线交易结算失败：{} 购买 {} 的 {}:{} → {}", e.buyerGameId, e.sellerGameId, e.type, e.skin, e.reason);
            } catch (Throwable ex) {
                // 兜底所有异常（含 Error：类加载错乱/NoSuchMethodError 等）。此方法在玩家 JOIN
                // 事件里同步执行，任何未捕获异常都会中断连接处理 → 该买家"连接中断"进不去
                // （08-28 事故：只有买过皮肤的玩家上线时走这段）。必须标记 failed 继续，
                // 绝不能让排队结算拖垮玩家进服。
                e.status = "failed";
                e.reason = "结算异常";
                e.settledAt = System.currentTimeMillis();
                changed = true;
                NpcAiLog.LOGGER.error("离线交易结算致命异常：{} 购买 {} 的 {}:{}", e.buyerGameId, e.sellerGameId, e.type, e.skin, ex);
            }
        }
        trimIfNeeded();
        if (changed) save();
    }

    /** 订单查询：该玩家（买家或卖家）参与的全部记录；交易中按 ts 升序在前，已完成按结算时间倒序在后 */
    public static synchronized JsonObject orders(String gameId) {
        loadIfNeeded();
        List<PendingEntry> queued = new ArrayList<>();
        List<PendingEntry> settled = new ArrayList<>();
        for (PendingEntry e : ENTRIES) {
            if (!e.buyerGameId.equals(gameId) && !e.sellerGameId.equals(gameId)) continue;
            if (isPending(e)) queued.add(e);
            else settled.add(e);
        }
        queued.sort(Comparator.comparingLong((PendingEntry e) -> e.ts));
        settled.sort(Comparator.comparingLong((PendingEntry e) -> e.settledAt != 0 ? e.settledAt : e.ts).reversed());

        JsonArray arr = new JsonArray();
        for (PendingEntry e : queued) {
            arr.add(toJson(e, "queued"));
        }
        for (PendingEntry e : settled) {
            arr.add(toJson(e, e.status));
        }
        JsonObject r = new JsonObject();
        r.add("orders", arr);
        return r;
    }

    /**
     * 全量条目（管理端审计 / trade.reset 的 dryRun）：status 归一（旧条目 null → "queued"），
     * 附 settleId（3.1.1 起）/reason/settledAt。只读，不改任何状态。
     */
    public static synchronized JsonObject audit() {
        loadIfNeeded();
        JsonArray arr = new JsonArray();
        for (PendingEntry e : ENTRIES) {
            JsonObject o = new JsonObject();
            o.addProperty("buyerGameId", e.buyerGameId);
            o.addProperty("sellerGameId", e.sellerGameId);
            o.addProperty("type", e.type);
            o.addProperty("skin", e.skin);
            o.addProperty("price", e.price);
            o.addProperty("quantity", Math.max(1, e.quantity));
            o.addProperty("ts", e.ts);
            o.addProperty("status", e.status == null || e.status.isBlank() ? "queued" : e.status);
            if (e.reason != null && !e.reason.isBlank()) o.addProperty("reason", e.reason);
            if (e.settledAt != 0) o.addProperty("settledAt", e.settledAt);
            if (e.settleId != null && !e.settleId.isBlank()) o.addProperty("settleId", e.settleId);
            arr.add(o);
        }
        JsonObject r = new JsonObject();
        r.addProperty("count", ENTRIES.size());
        r.add("entries", arr);
        return r;
    }

    /**
     * 只清已结算历史（管理端交易重置；confirm 字面量由 TradeService 校验）。
     * 原待核对排队凭据必须保留；候选写盘成功后才发布内存。
     */
    public static synchronized JsonObject reset() {
        loadIfNeeded();
        List<PendingEntry> retained = ENTRIES.stream().filter(PendingTradeQueue::isPending).toList();
        int n = ENTRIES.size() - retained.size();
        JsonObject r = new JsonObject();
        publish(retained);
        r.addProperty("cleared", n);
        r.addProperty("preservedPending", retained.size());
        r.addProperty("saved", true);
        NpcAiLog.LOGGER.warn("[交易] 清理已结算历史 {} 条；保留旧待核对排队单 {} 条", n, retained.size());
        return r;
    }

    // ---------- 内部 ----------

    private static JsonObject toJson(PendingEntry e, String status) {
        JsonObject o = new JsonObject();
        o.addProperty("buyerGameId", e.buyerGameId);
        o.addProperty("sellerGameId", e.sellerGameId);
        o.addProperty("type", e.type);
        o.addProperty("skin", e.skin);
        o.addProperty("price", e.price);
        o.addProperty("quantity", Math.max(1, e.quantity));
        o.addProperty("status", status);
        if ("failed".equals(status) && e.reason != null) o.addProperty("reason", e.reason);
        if (!"queued".equals(status)) o.addProperty("settledAt", e.settledAt);
        o.addProperty("ts", e.ts);
        if (e.settleId != null && !e.settleId.isBlank()) o.addProperty("settleId", e.settleId);
        return o;
    }

    /** Candidate publication: a failed history write must not discard legacy pending evidence. */
    private static void appendEntry(PendingEntry e) {
        List<PendingEntry> candidate = new ArrayList<>(ENTRIES);
        candidate.add(e);
        trimIfNeeded(candidate);
        publish(candidate);
    }

    private static boolean isPending(PendingEntry e) {
        return e.status == null || e.status.isBlank() || "queued".equals(e.status);
    }

    private static void trimIfNeeded() { trimIfNeeded(ENTRIES); }

    /** Only history may be trimmed; legacy pending evidence must survive until manual reconciliation. */
    private static void trimIfNeeded(List<PendingEntry> entries) {
        while (entries.size() > MAX_ENTRIES) {
            PendingEntry oldestSettled = null;
            for (PendingEntry e : entries) {
                if (!isPending(e) && (oldestSettled == null || e.settledAt < oldestSettled.settledAt)) {
                    oldestSettled = e;
                }
            }
            if (oldestSettled == null) {
                NpcAiLog.LOGGER.error("[交易] 保留超容量的历史待核对排队单（{}），禁止淘汰未结算凭据", entries.size());
                return;
            }
            entries.remove(oldestSettled);
        }
    }

    private static void loadIfNeeded() {
        if (storageFailure != null) throw storageFailure;
        if (loaded) return;
        Path file = file();
        try {
            List<PendingEntry> candidate = new ArrayList<>();
            // An inaccessible or dangling path is not proof that the old queue was absent.
            boolean absent = false;
            try {
                Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
            } catch (java.nio.file.NoSuchFileException missing) {
                absent = true;
            }
            if (!absent) {
                String json = Files.readString(file, StandardCharsets.UTF_8);
                Type type = new TypeToken<List<PendingEntry>>() {}.getType();
                List<PendingEntry> list = GSON.fromJson(json, type);
                if (list == null) throw new IllegalArgumentException("Missing pending trade list");
                for (PendingEntry e : list) {
                    if (e == null || e.buyerGameId == null || e.buyerGameId.isBlank()
                            || e.sellerGameId == null || e.sellerGameId.isBlank()
                            || e.type == null || e.skin == null
                            || (!isPending(e) && !"done".equals(e.status) && !"failed".equals(e.status))) {
                        throw new IllegalArgumentException("Invalid pending trade entry");
                    }
                    if (e.quantity < 1) e.quantity = 1; // Legacy quantity default.
                    candidate.add(e);
                }
            }
            ENTRIES.clear();
            ENTRIES.addAll(candidate);
            loaded = true;
        } catch (IOException | RuntimeException failure) {
            storageFailure = new IllegalStateException("Pending trade evidence unreadable; original file retained", failure);
            NpcAiLog.LOGGER.error("Failed to load pending trades; refusing replacement writes", failure);
            throw storageFailure;
        }
    }

    private static void save() { publish(new ArrayList<>(ENTRIES)); }

    private static void publish(List<PendingEntry> candidate) {
        loadIfNeeded();
        try {
            AtomicFiles.writeString(file(), GSON.toJson(candidate));
            ENTRIES.clear();
            ENTRIES.addAll(candidate);
        } catch (IOException | RuntimeException failure) {
            storageFailure = new IllegalStateException("Pending trade write outcome uncertain; reload required", failure);
            NpcAiLog.LOGGER.error("Failed to save pending trades; candidate not published", failure);
            throw storageFailure;
        }
    }
}
