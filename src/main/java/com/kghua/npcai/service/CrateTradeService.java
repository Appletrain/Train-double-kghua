package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.habitrain.lottery.crate.CrateCatalog;
import com.habitrain.lottery.crate.CrateService;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 开箱交易服务（网站「开箱交易」的权威执行端，3.0.0 / 09-29）。
 *
 * 箱子与钥匙的真身在 habitrain 背包（{@code PlayerLotteryData.systemItems}，离线 JSON 落盘，
 * 在线/离线同一份 store），网站只做撮合/展示，箱/钥匙的增减一律走本服务：
 * - crate.snapshot：玩家持有的箱子/钥匙数量（在线离线都可读，**永不抛「未就绪」**）。
 * - crate.transfer：批量增减（幂等 settleId + 整批按玩家累计预检 + 逐项执行 + 失败反向回滚）。
 *
 * 与 {@link CrateFacade} 的分工：那边是「目录 + 开箱」，这边只做**库存搬运**，不碰开箱逻辑，
 * 也不读绿苹果——本服务是 {@link HabiAssets} 仅有的两个写方法（grant/consumeSystemItem）的唯一调用方，
 * 且写之前 crateId 一定过了 {@link CrateCatalog} 校验，结构性到不了绿苹果（绿苹果不发不扣）。
 *
 * 物品 id：箱子 {@code habitrain_lottery:crate_<crateId>}、钥匙 {@code habitrain_lottery:key_<keyId>}，
 * 一律由 {@link CrateService#crateItemId}/{@link CrateService#keyItemId} 构造——上游对这两个前缀有特判，
 * 自己拼字符串一旦命名空间写错就是操作失败。
 *
 * 并发：命令在主线程串行 dispatch（CommandDispatcher），「预检 → 执行」之间无并发间隙。
 */
public final class CrateTradeService {

    /** 箱子不足的固定文案（与网站前端一致） */
    public static final String NO_CRATE_MSG = "箱子数量不足！";
    /** 钥匙不足的固定文案 */
    public static final String NO_KEY_MSG = "钥匙数量不足！";
    private static final String BAD_ITEM_MSG = "箱子交易条目不合法";
    private static final String UNKNOWN_CRATE_MSG = "未知或已下架的箱子";
    private static final int MAX_ITEMS = 16;
    private static final int MAX_DELTA = 1000;
    private static final String KIND_CRATE = "crate";
    private static final String KIND_KEY = "key";
    /** 与 CrateCatalog 注册条目时的 id 规则一致（{@code [a-z0-9_.-]{1,48}}） */
    private static final Pattern CRATE_ID = Pattern.compile("^[a-z0-9_.-]{1,48}$");

    /** 已处理 settleId 的 LRU（防网站重试/Node 重启重放导致重复搬运；≤5000 内存有界） */
    private static final Map<String, Boolean> SEEN = new LinkedHashMap<>(5000, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 5000;
        }
    };

    private CrateTradeService() {}

    /**
     * 箱子/钥匙快照：`{gameId, online, ready, crates:{crateId:数量}, keys:{crateId:钥匙数量},
     * items:{原始itemId:数量}}`。
     *
     * - crates/keys 把库存里的各种 id 写法归一折算到 crateId（照 {@link CrateFacade} 的三形态兜底）；
     *   只列出**持有数 ≠ 0** 的项，前端把缺失当 0 即可。
     * - items 是库存原始键值，仅排障用（比如目录里已删掉的旧物品）。
     * - 未就绪/读盘异常：ready=false + 三个空 map（**不抛错**——库存展示不该把整页请求打死）。
     */
    public static JsonObject snapshot(MinecraftServer server, String gameId) throws WebException {
        if (gameId == null || gameId.isBlank() || gameId.length() > 32) {
            throw new WebException("E_VALIDATION", "gameId 无效");
        }
        UUID uuid = resolveUuid(server, gameId);
        ServerPlayer online = server.getPlayerList().getPlayerByName(gameId);
        boolean ready;
        try {
            ready = HabiAssets.ready();
        } catch (Throwable t) {
            ready = false;
        }

        JsonObject crates = new JsonObject();
        JsonObject keys = new JsonObject();
        JsonObject items = new JsonObject();
        Map<String, Integer> inv = inventory(uuid);
        for (Map.Entry<String, Integer> e : inv.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            items.addProperty(e.getKey(), e.getValue()); // 原始键值，仅排障
        }
        for (CrateCatalog.Entry entry : entries()) {
            if (entry == null || entry.id() == null || entry.id().isBlank()) continue;
            int n = crateCountOf(inv, entry.id());
            if (n != 0) crates.addProperty(entry.id(), n);
            int k = keyCountOf(inv, entry.keyId(), entry.id());
            if (k != 0) keys.addProperty(entry.id(), k);
        }

        JsonObject r = new JsonObject();
        r.addProperty("gameId", gameId);
        r.addProperty("online", online != null);
        r.addProperty("ready", ready);
        r.add("crates", crates);
        r.add("keys", keys);
        r.add("items", items);
        return r;
    }

    /**
     * 批量搬运箱子/钥匙。args: {settleId, items:[{gameId, kind, crateId, delta}]}
     * - delta 为带符号增量（卖家付箱 = 负数、买家得箱 = 正数），限 -1000..1000 且非 0；
     * - 整批按玩家累计预检（同一玩家多条 delta 先累加再比余量，否则会漏检），任一不足 → E_NO_ITEM，一条都不执行；
     * - 幂等 settleId（重复请求返回 duplicate:true，不重复执行）；
     * - 执行中任一项失败 → 反向回滚已完成项并抛 E_MUTATE（网站侧不动库）。
     */
    public static JsonObject transfer(MinecraftServer server, JsonObject args) throws WebException {
        String settleId;
        try {
            settleId = args.has("settleId") && !args.get("settleId").isJsonNull()
                ? args.get("settleId").getAsString() : "";
        } catch (Exception e) {
            throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
        }
        if (settleId.isBlank() || settleId.length() > 128) {
            throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
        }
        JsonElement itemsEl = args.get("items");
        if (itemsEl == null || !itemsEl.isJsonArray()) {
            throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
        }
        JsonArray items = itemsEl.getAsJsonArray();
        if (items.size() == 0 || items.size() > MAX_ITEMS) {
            throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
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

        // 解析 + 整批预检（整批失败则一条都不执行）
        List<Entry> parsed = new ArrayList<>(items.size());
        Map<String, Map<String, Integer>> counts = new HashMap<>();   // gameId → (kind:crateId → 预计余量)
        Map<String, Map<String, Integer>> invCache = new HashMap<>(); // gameId → 库存原始键值（每位玩家只读一次）
        for (JsonElement el : items) {
            if (!el.isJsonObject()) throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
            JsonObject it = el.getAsJsonObject();
            String gameId;
            String kind;
            String crateId;
            int delta;
            try {
                gameId = it.has("gameId") && !it.get("gameId").isJsonNull()
                    ? it.get("gameId").getAsString() : "";
                kind = it.has("kind") && !it.get("kind").isJsonNull()
                    ? it.get("kind").getAsString().toLowerCase(Locale.ROOT) : "";
                crateId = it.has("crateId") && !it.get("crateId").isJsonNull()
                    ? it.get("crateId").getAsString() : "";
                delta = it.get("delta").getAsInt();
            } catch (Exception e) {
                throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
            }
            if (gameId.isBlank() || gameId.length() > 32
                || crateId.isBlank() || !CRATE_ID.matcher(crateId).matches()
                || delta == 0 || delta > MAX_DELTA || delta < -MAX_DELTA
                || (!KIND_CRATE.equals(kind) && !KIND_KEY.equals(kind))) {
                throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
            }
            CrateCatalog.Entry entry = findCrate(crateId);
            if (entry == null || entry.archived()) {
                throw new WebException("E_UNKNOWN_CRATE", UNKNOWN_CRATE_MSG);
            }
            if (delta < 0) {
                Map<String, Integer> own = counts.computeIfAbsent(gameId, g -> new HashMap<>());
                String itemKey = kind + ":" + crateId;
                Integer remain = own.get(itemKey);
                if (remain == null) {
                    Map<String, Integer> inv = invCache.computeIfAbsent(gameId,
                        g -> inventory(resolveUuid(server, g)));
                    remain = heldCount(inv, entry, kind, crateId);
                }
                if (remain + delta < 0) {
                    // 同批多项累计，防「分两项各扣 6 个但只有 10 个」漏检
                    throw new WebException("E_NO_ITEM", KIND_KEY.equals(kind) ? NO_KEY_MSG : NO_CRATE_MSG);
                }
                own.put(itemKey, remain + delta);
            }
            parsed.add(new Entry(gameId, kind, crateId, delta));
        }

        // 执行（失败反向回滚已完成项）
        List<Entry> done = new ArrayList<>(parsed.size());
        for (Entry e : parsed) {
            String err = applyOne(server, e);
            if (err != null) {
                rollback(server, done);
                throw new WebException("E_MUTATE", err);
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
            CrateCatalog.Entry entry = findCrate(e.crateId);
            if (entry == null) return UNKNOWN_CRATE_MSG;
            // 物品 id 必须经上游构造（前缀特判），命名空间错 = 操作失败
            String itemId = KIND_KEY.equals(e.kind)
                ? CrateService.keyItemId(e.crateId) : CrateService.crateItemId(e.crateId);
            if (itemId == null || itemId.isBlank()) return "物品变更失败";
            ResourceLocation id = ResourceLocation.parse(itemId);
            UUID uuid = resolveUuid(server, e.gameId);
            int amount = Math.abs(e.delta);
            if (e.delta > 0) {
                HabiAssets.grantSystemItem(uuid, id, amount);
            } else {
                HabiAssets.consumeSystemItem(uuid, id, amount);
            }
            return null;
        } catch (WebException we) {
            return we.getMessage() == null || we.getMessage().isBlank() ? "物品变更失败" : we.getMessage();
        } catch (Throwable t) {
            NpcAiMod.LOGGER.warn("[箱子交易] 变更失败 {} {} {} {}", e.gameId, e.kind, e.crateId, e.delta, t);
            return "物品变更失败：" + t.getClass().getSimpleName();
        }
    }

    /** 反向回滚（尽力而为：逐项取反已完成的变更；回滚本身失败只记日志，网站侧仍按失败处理） */
    private static void rollback(MinecraftServer server, List<Entry> done) {
        for (int i = done.size() - 1; i >= 0; i--) {
            Entry e = done.get(i);
            String err = applyOne(server, new Entry(e.gameId, e.kind, e.crateId, -e.delta));
            if (err != null) {
                NpcAiMod.LOGGER.error("[箱子交易] 回滚失败 {} {} {} {}：{}", e.gameId, e.kind, e.crateId, e.delta, err);
            }
        }
        if (!done.isEmpty()) {
            NpcAiMod.LOGGER.warn("[箱子交易] 已回滚 {} 项", done.size());
        }
    }

    // ---------- 工具 ----------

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

    /** 该玩家在此条目上的现有持有数（crate = 箱子、key = 对应钥匙） */
    private static int heldCount(Map<String, Integer> inv, CrateCatalog.Entry entry, String kind, String crateId) {
        return KIND_KEY.equals(kind) ? keyCountOf(inv, entry.keyId(), crateId) : crateCountOf(inv, crateId);
    }

    private static List<CrateCatalog.Entry> entries() {
        try {
            List<CrateCatalog.Entry> e = CrateCatalog.entries();
            return e == null ? List.of() : e;
        } catch (Throwable t) {
            return List.of();
        }
    }

    /** 目录条目（归档的也返回，由调用方决定是否拒绝） */
    private static CrateCatalog.Entry findCrate(String crateId) {
        try {
            return CrateCatalog.find(crateId);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 玩家库存（原始 itemId → 数量）；存档未就绪/异常 → 空 map */
    private static Map<String, Integer> inventory(UUID uuid) {
        try {
            Map<String, Integer> m = CrateService.inventory(uuid);
            return m == null ? Map.of() : m;
        } catch (Throwable t) {
            return Map.of();
        }
    }

    /**
     * 玩家持有该箱子钥匙的数量。inventory 的键既可能是完整物品 id
     * （{@code habitrain_lottery:key_amethyst}）也可能是裸 id（{@code amethyst}），
     * 两种形态都试，避免猜错（与 {@code CrateFacade.keyCountOf} 同款兜底）。
     */
    private static int keyCountOf(Map<String, Integer> inv, String rawKeyId, String crateId) {
        String itemId = safeKeyItemId(crateId);
        int n = 0;
        if (rawKeyId != null) {
            Integer a = inv.get(rawKeyId);
            if (a != null) n += a;
        }
        if (itemId != null) {
            Integer b = inv.get(itemId);
            if (b != null) n += b;
            // 物品 id 的 path 部分（去命名空间）也认一次
            int colon = itemId.indexOf(':');
            if (colon >= 0) {
                Integer c = inv.get(itemId.substring(colon + 1));
                if (c != null) n += c;
            }
        }
        return n;
    }

    /** 玩家持有该箱子的数量（crateId / 完整物品 id / 去命名空间 path 三种写法都认） */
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
            return CrateService.keyItemId(crateId);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String safeCrateItemId(String crateId) {
        try {
            return CrateService.crateItemId(crateId);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 一条箱子/钥匙变更（带符号增量）；kind ∈ {crate,key} */
    private record Entry(String gameId, String kind, String crateId, int delta) {}
}
