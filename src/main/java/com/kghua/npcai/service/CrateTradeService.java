package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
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
 * - crate.transfer：批量增减（稳定 settleId + 按实际物品累计预检 + 逐项持久意图 + 不确定结果待核对）。
 *
 * 与 {@link CrateFacade} 的分工：那边是「目录 + 开箱」，这边只做**库存搬运**，不碰开箱逻辑，
 * 也不读绿苹果——本服务是 {@link HabiAssets} 仅有的两个写方法（grant/consumeSystemItem）的唯一调用方，
 * 且写之前 crateId 一定过了 {@link LotteryOperations.Crate} 校验，结构性到不了绿苹果（绿苹果不发不扣）。
 *
 * 物品 id：箱子 {@code habitrain_lottery:crate_<crateId>}、钥匙 {@code habitrain_lottery:key_<keyId>}，
 * 一律由 {@link LotteryOperations.Service#crateItemId}/{@link LotteryOperations.Service#keyItemId} 构造——上游对这两个前缀有特判，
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
        for (LotteryOperations.Crate entry : entries()) {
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
     * - 执行中任一项失败 → 保留阶段/参数并抛 E_RECONCILIATION；失败结果不能证明该项未落盘。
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

        // 解析参数并计算摘要（不修改库存）
        List<Entry> parsed = new ArrayList<>(items.size());
        StringBuilder digestRaw = new StringBuilder("crates");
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
                delta = SettlementArguments.integer(it, "delta", 0);
            } catch (Exception e) {
                throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
            }
            if (gameId.isBlank() || gameId.length() > 32 || gameId.contains("|") || gameId.contains(":")
                || crateId.isBlank() || !CRATE_ID.matcher(crateId).matches()
                || delta == 0 || delta > MAX_DELTA || delta < -MAX_DELTA
                || (!KIND_CRATE.equals(kind) && !KIND_KEY.equals(kind))) {
                throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
            }
            LotteryOperations.Crate entry = findCrate(crateId);
            if (entry == null || entry.archived()) {
                throw new WebException("E_UNKNOWN_CRATE", UNKNOWN_CRATE_MSG);
            }
            parsed.add(new Entry(gameId, kind, crateId, delta));
            digestRaw.append('|').append(gameId).append(':').append(kind).append(':').append(crateId).append(':').append(delta);
        }

        final String ledgerOp = "crate.transfer";
        SettlementLedger.Transaction tx = SettlementLedger.start(ledgerOp, settleId, digestRaw.toString());
        if (tx.duplicate()) {
            JsonObject r = new JsonObject();
            r.addProperty("applied", false);
            r.addProperty("duplicate", true);
            return r;
        }
        return tx.execute(() -> {
            Map<String, UUID> identities = new LinkedHashMap<>();
            Map<UUID, Map<String, Integer>> counts = new HashMap<>();
            Map<UUID, Map<String, Integer>> invCache = new HashMap<>();
            List<Mutation> mutations = new ArrayList<>();
            for (int i = 0; i < parsed.size(); i++) {
                Entry e = parsed.get(i);
                UUID uuid = identities.computeIfAbsent(e.gameId, name -> resolveUuid(server, name));
                String itemId = KIND_KEY.equals(e.kind)
                    ? LotteryOperations.current().keyItemId(e.crateId) : LotteryOperations.current().crateItemId(e.crateId);
                if (itemId == null || itemId.isBlank()) throw new WebException("E_VALIDATION", BAD_ITEM_MSG);
                ResourceLocation id = ResourceLocation.parse(itemId);
                Map<String, Integer> own = counts.computeIfAbsent(uuid, ignored -> new HashMap<>());
                Integer have = own.get(itemId); // Different crates can share a key: aggregate by actual item ID.
                if (have == null) {
                    Map<String, Integer> inv = invCache.get(uuid);
                    if (inv == null) {
                        inv = LotteryOperations.current().inventory(uuid); // Never use the display helper that swallows IO errors.
                        if (inv == null) throw new WebException("E_INTERNAL", "库存读取失败");
                        invCache.put(uuid, inv);
                    }
                    // The pinned HabiSystemItemApi mutates exactly this full ID; legacy display
                    // aliases are not spendable balances and must not pass mutation preflight.
                    have = inv.getOrDefault(itemId, 0);
                }
                long after = (long) have + e.delta;
                if (after < 0) throw new WebException("E_NO_ITEM", KIND_KEY.equals(e.kind) ? NO_KEY_MSG : NO_CRATE_MSG);
                if (after > Integer.MAX_VALUE) throw new WebException("E_VALIDATION", "物品数量超限");
                own.put(itemId, (int) after);
                mutations.add(new Mutation(uuid, id, e.delta, (int) after));
                tx.checkpoint("preflight:item[" + i + "];uuid=" + uuid + ";item=" + id + ";before=" + have);
            }
            for (int i = 0; i < mutations.size(); i++) {
                Mutation mutation = mutations.get(i);
                int after = tx.mutate("item[" + i + "];uuid=" + mutation.uuid + ";item=" + mutation.id + ";delta=" + mutation.delta,
                    () -> mutation.delta > 0
                        ? HabiAssets.grantSystemItem(mutation.uuid, mutation.id, mutation.delta)
                        : HabiAssets.consumeSystemItem(mutation.uuid, mutation.id, -mutation.delta));
                if (after != mutation.expected) {
                    throw new WebException("E_INTERNAL", "物品变更后数量不符，需核对实际应用量");
                }
            }
            tx.commit("items=" + parsed.size());
            JsonObject r = new JsonObject();
            r.addProperty("applied", true);
            r.addProperty("duplicate", false);
            return r;
        });
    }

    private record Mutation(UUID uuid, ResourceLocation id, int delta, int expected) {}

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
    private static int heldCount(Map<String, Integer> inv, LotteryOperations.Crate entry, String kind, String crateId) {
        return KIND_KEY.equals(kind) ? keyCountOf(inv, entry.keyId(), crateId) : crateCountOf(inv, crateId);
    }

    private static List<LotteryOperations.Crate> entries() {
        try {
            List<LotteryOperations.Crate> e = LotteryOperations.current().crates();
            return e == null ? List.of() : e;
        } catch (Throwable t) {
            return List.of();
        }
    }

    /** 目录条目（归档的也返回，由调用方决定是否拒绝） */
    private static LotteryOperations.Crate findCrate(String crateId) {
        try {
            return LotteryOperations.current().crate(crateId);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 玩家库存（原始 itemId → 数量）；存档未就绪/异常 → 空 map */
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

    /** 一条箱子/钥匙变更（带符号增量）；kind ∈ {crate,key} */
    private record Entry(String gameId, String kind, String crateId, int delta) {}
}
