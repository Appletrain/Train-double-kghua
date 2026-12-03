package com.kghua.npcai.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.webbridge.WebException;
import net.fabricmc.loader.api.FabricLoader;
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
 * - 2.6.2 之前遗留的 status=queued 条目 → 买家上线（JOIN）时 flushPlayer 结算（成功后标记 done）
 * - 结算失败 → 标记 failed + 中文原因（网站红字展示）
 * 网站通过 trade.orders 拉取"我参与"（买家或卖家）的全部记录；历史上限 500 条防膨胀。
 */
public final class PendingTradeQueue {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance()
        .getGameDir().resolve("npctalltome").resolve("pending_trades.json");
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
        NpcAiMod.LOGGER.info("在线交易完成记录：{} 购买 {} 的 {}:{} ×{}", buyerGameId, sellerGameId, type, skin, e.quantity);
    }

    /**
     * 玩家上线：结算该玩家队列中的「交易中」条目（仅 2.6.2 之前遗留的 queued；新交易不再入队）。
     * 成功 → 标记 done；失败 → 标记 failed + 中文原因。已结算条目跳过（重入防护）。
     */
    public static synchronized void flushPlayer(ServerPlayer buyer, MinecraftServer server) {
        loadIfNeeded();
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
                    NpcAiMod.LOGGER.warn("离线交易结算跳过（未进入转移）：{} 购买 {} 的 {}:{}",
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
                NpcAiMod.LOGGER.info("离线交易结算完成：{} 购买 {} 的 {}:{}", e.buyerGameId, e.sellerGameId, e.type, e.skin);
            } catch (WebException ex) {
                e.status = "failed";
                e.reason = ex.getMessage() == null ? "结算异常" : ex.getMessage();
                e.settledAt = System.currentTimeMillis();
                changed = true;
                buyer.sendSystemMessage(Component.literal(
                    "§c您在网站上排队的交易失败：" + e.type + ":" + e.skin + "，" + e.reason));
                NpcAiMod.LOGGER.warn("离线交易结算失败：{} 购买 {} 的 {}:{} → {}", e.buyerGameId, e.sellerGameId, e.type, e.skin, e.reason);
            } catch (Throwable ex) {
                // 兜底所有异常（含 Error：类加载错乱/NoSuchMethodError 等）。此方法在玩家 JOIN
                // 事件里同步执行，任何未捕获异常都会中断连接处理 → 该买家"连接中断"进不去
                // （08-28 事故：只有买过皮肤的玩家上线时走这段）。必须标记 failed 继续，
                // 绝不能让排队结算拖垮玩家进服。
                e.status = "failed";
                e.reason = "结算异常";
                e.settledAt = System.currentTimeMillis();
                changed = true;
                NpcAiMod.LOGGER.error("离线交易结算致命异常：{} 购买 {} 的 {}:{}", e.buyerGameId, e.sellerGameId, e.type, e.skin, ex);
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
            if (e.status == null || "queued".equals(e.status)) queued.add(e);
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
     * 清空全部条目（管理端交易重置；confirm 字面量由 TradeService 校验）。
     * 文件重写为 []（不删文件，路径与权限保持）。补偿/流水不在 mod 侧——网站事务先行。
     */
    public static synchronized JsonObject reset() {
        loadIfNeeded();
        int n = ENTRIES.size();
        ENTRIES.clear();
        save();
        NpcAiMod.LOGGER.warn("[交易] 管理端交易重置：已清空 mod 侧 {} 条交易记录（pending_trades.json=[]）", n);
        JsonObject r = new JsonObject();
        r.addProperty("cleared", n);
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

    /** 统一写入入口：入队/记 done/结算更新后都可用 */
    private static void appendEntry(PendingEntry e) {
        ENTRIES.add(e);
        trimIfNeeded();
        save();
    }

    /** 超上限裁剪：优先删最旧已结算（done/failed），全部未结算才删最旧 queued */
    private static void trimIfNeeded() {
        while (ENTRIES.size() > MAX_ENTRIES) {
            PendingEntry oldestSettled = null;
            PendingEntry oldestAny = null;
            for (PendingEntry e : ENTRIES) {
                boolean settled = e.status != null && !"queued".equals(e.status);
                if (oldestAny == null || e.ts < oldestAny.ts) oldestAny = e;
                if (settled && (oldestSettled == null || e.settledAt < oldestSettled.settledAt)) {
                    oldestSettled = e;
                }
            }
            ENTRIES.remove(oldestSettled != null ? oldestSettled : oldestAny);
        }
    }

    private static void loadIfNeeded() {
        if (loaded) return;
        loaded = true;
        try {
            if (!Files.exists(FILE)) return;
            String json = Files.readString(FILE, StandardCharsets.UTF_8);
            Type type = new TypeToken<List<PendingEntry>>() {}.getType();
            List<PendingEntry> list = GSON.fromJson(json, type);
            ENTRIES.clear();
            if (list != null) ENTRIES.addAll(list);
            // 3.2.4：旧文件条目无 quantity 键（Gson 可能留 0）→ 全部归一到 ≥1
            for (PendingEntry e : ENTRIES) {
                if (e.quantity < 1) e.quantity = 1;
            }
        } catch (IOException | RuntimeException e) {
            NpcAiMod.LOGGER.error("Failed to load pending trades", e);
        }
    }

    private static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(ENTRIES), StandardCharsets.UTF_8);
        } catch (IOException e) {
            NpcAiMod.LOGGER.error("Failed to save pending trades", e);
        }
    }
}
