package com.kghua.npcai.match;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.webbridge.WebBridge;
import net.exmo.sre.record.MatchRecord;
import net.exmo.sre.record.MatchRecordStore;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * 上游局内对局记录桥（12-17，网站 v38）：只读调用 SRE 公开接口
 * {@link MatchRecordStore}（生产 4.3.0 / 新 5.0.0 同一签名），把 Mike 的 MatchRecord
 * 原始 JSON 增量提供给网站 `match.sync` 命令。
 *
 * <p>不修改上游任何实现类、不 Mixin；记录由上游 {@code MatchRecordService.recordFinishedMatch}
 * 在局终写入（lottery 的 LocalMatchRecordStore 落盘，保留最近 200 条），本类只读缓存并中继：
 * <ul>
 *   <li>每 2 秒（仅 WebBridge 就绪时）检查一次缓存是否超过 15 秒未刷新；</li>
 *   <li>{@link MatchRecordStore#listWindowAsync(int,int)} 拿最近 200 条摘要；</li>
 *   <li>未缓存的新 matchId 用 {@link MatchRecordStore#loadAsync(String)} 加载完整记录，
 *       原样 parse 成 JsonObject（字段与上游 toJson 一致）；</li>
 *   <li>网站 {@code match.sync} 按 createdAt 升序 + since/offset/limit 分页拉取，幂等落库。</li>
 * </ul>
 */
public final class MatchRecordBridge {

    private static final int WINDOW = 200;
    private static final long REFRESH_TTL_MS = 15_000L;

    private static final Object LOCK = new Object();
    private static volatile Map<String, JsonObject> cache = Collections.emptyMap();
    private static volatile boolean ready = false;
    private static volatile boolean refreshing = false;
    private static volatile long lastRefreshAt = 0L;

    private MatchRecordBridge() {}

    /** MatchRecordStore 是否可用（类缺失/旧上游/未启用返回 false；绝不抛出） */
    public static boolean available() {
        try {
            return MatchRecordStore.isAvailable();
        } catch (Throwable t) {
            return false;
        }
    }

    /** END_SERVER_TICK 节拍：WebBridge 就绪后周期性刷新缓存 */
    public static void tick(MinecraftServer server) {
        if (server == null || (server.getTickCount() % 40) != 0) return;
        try {
            if (!WebBridge.isReady()) return;
            ensureFresh(REFRESH_TTL_MS);
        } catch (Throwable ignored) {
        }
    }

    private static void ensureFresh(long ttlMs) {
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            if (refreshing) return;
            if (ready && now - lastRefreshAt < ttlMs) return;
            refreshing = true;
        }
        boolean started = false;
        try {
            if (!available()) {
                synchronized (LOCK) {
                    refreshing = false;
                    ready = true; // 上游未启用：避免每 2 秒重试刷屏；拿到 false 正常返回
                    lastRefreshAt = now;
                }
                return;
            }
            MatchRecordStore.listWindowAsync(0, WINDOW).whenComplete((page, err) -> {
                if (err != null || page == null || page.items() == null) {
                    if (err != null) NpcAiLog.LOGGER.warn("[战绩桥] 读取上游对局记录摘要失败：{}", err.toString());
                    synchronized (LOCK) {
                        refreshing = false;
                        lastRefreshAt = System.currentTimeMillis();
                    }
                    return;
                }
                Map<String, JsonObject> next = Collections.synchronizedMap(new LinkedHashMap<>());
                Map<String, JsonObject> old = cache;
                List<CompletableFuture<Void>> loads = new ArrayList<>();
                for (MatchRecord.Summary s : page.items()) {
                    if (s == null || s.matchId == null || s.matchId.isBlank()) continue;
                    JsonObject cached = old.get(s.matchId);
                    if (cached != null) {
                        next.put(s.matchId, cached);
                        continue;
                    }
                    loads.add(MatchRecordStore.loadAsync(s.matchId).thenAccept(opt -> {
                        try {
                            if (opt == null || opt.isEmpty()) return;
                            MatchRecord rec = opt.get();
                            if (rec == null) return;
                            JsonObject obj = JsonParser.parseString(rec.toJson()).getAsJsonObject();
                            next.put(s.matchId, obj);
                        } catch (Throwable t) {
                            NpcAiLog.LOGGER.warn("[战绩桥] 解析上游对局记录失败 {}: {}", s.matchId, t.toString());
                        }
                    }).exceptionally(e -> null));
                }
                CompletableFuture<Void> done = loads.isEmpty()
                    ? CompletableFuture.completedFuture(null)
                    : CompletableFuture.allOf(loads.toArray(new CompletableFuture[0]));
                done.whenComplete((v, e) -> {
                    synchronized (LOCK) {
                        cache = Collections.unmodifiableMap(new LinkedHashMap<>(next));
                        ready = true;
                        refreshing = false;
                        lastRefreshAt = System.currentTimeMillis();
                    }
                });
            });
            started = true;
        } catch (Throwable t) {
            NpcAiLog.LOGGER.warn("[战绩桥] 触发上游对局记录读取失败：{}", t.toString());
        } finally {
            if (!started) {
                synchronized (LOCK) {
                    refreshing = false;
                    lastRefreshAt = System.currentTimeMillis();
                }
            }
        }
    }

    /** 网站 match.sync：{since?,offset?,limit?} → {available,ready,total,items,hasMore} */
    public static JsonObject sync(JsonObject args) {
        long since = 0L;
        try {
            if (args != null && args.has("since") && !args.get("since").isJsonNull()) {
                since = Math.max(0L, args.get("since").getAsLong());
            }
        } catch (Throwable ignored) {
        }
        int offset = 0;
        int limit = 20;
        try {
            if (args != null && args.has("offset") && !args.get("offset").isJsonNull()) {
                offset = Math.max(0, args.get("offset").getAsInt());
            }
            if (args != null && args.has("limit") && !args.get("limit").isJsonNull()) {
                limit = Math.max(1, Math.min(50, args.get("limit").getAsInt()));
            }
        } catch (Throwable ignored) {
        }

        if (!available()) {
            JsonObject r = new JsonObject();
            r.addProperty("available", false);
            r.addProperty("ready", true);
            r.addProperty("total", 0);
            r.add("items", new com.google.gson.JsonArray());
            r.addProperty("hasMore", false);
            return r;
        }
        ensureFresh(REFRESH_TTL_MS);

        boolean isReady;
        Map<String, JsonObject> snap;
        synchronized (LOCK) {
            isReady = ready;
            snap = cache;
        }
        JsonObject r = new JsonObject();
        r.addProperty("available", true);
        r.addProperty("ready", isReady);
        if (!isReady) {
            r.addProperty("total", 0);
            r.add("items", new com.google.gson.JsonArray());
            r.addProperty("hasMore", false);
            return r;
        }
        List<JsonObject> filtered = new ArrayList<>();
        for (JsonObject rec : snap.values()) {
            long createdAt = createdAtOf(rec);
            if (createdAt >= since) filtered.add(rec);
        }
        filtered.sort(Comparator
            .comparingLong(MatchRecordBridge::createdAtOf)
            .thenComparing(rec -> {
                try {
                    return rec.has("matchId") ? rec.get("matchId").getAsString() : "";
                } catch (Throwable t) {
                    return "";
                }
            }));
        com.google.gson.JsonArray items = new com.google.gson.JsonArray();
        int end = Math.min(filtered.size(), offset + limit);
        for (int i = Math.min(offset, filtered.size()); i < end; i++) {
            items.add(filtered.get(i));
        }
        r.addProperty("total", filtered.size());
        r.add("items", items);
        r.addProperty("hasMore", end < filtered.size());
        return r;
    }

    private static long createdAtOf(JsonObject rec) {
        try {
            if (rec != null && rec.has("createdAt") && !rec.get("createdAt").isJsonNull()) {
                return rec.get("createdAt").getAsLong();
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }
}
