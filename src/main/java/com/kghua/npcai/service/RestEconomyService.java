package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.habitrain.lottery.storage.PlayerLotteryStore;
import com.kghua.npcai.server.config.NpcAiServerConfig;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import io.wifi.starrailexpress.data.PlayerEconomyManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 休息区金币结算服务：economy.add 权威执行（双写模式与 TradeService 相同）。
 *
 * - 在线玩家：PlayerEconomyManager.addCoinNum（habitrain Mixin 自动双写 store + 落盘 + 回写 SRE/MySQL）；
 * - 离线玩家：PlayerLotteryStore.addCoinNum(uuid) + flush(uuid)（JSON 落盘，上线时 EconomyMirror 自动同步）；
 * - 必须检查 isTakeoverActive()，否则经济系统未接管时操作会丢失；
 * - 幂等：网站 rest_settles 表 UNIQUE settleId + 本服务内存 LRU（≤5000）双保险，重发不双扣；
 * - minBalance 整批校验：任一玩家预检后余额不足 → 整批 E_NO_MONEY，任何一条都不执行。
 *   （addCoinNum 内部会钳到 Math.max(0,...)，正数退款不受影响；负数扣款靠这里的预检兜底防穿仓。）
 */
public final class RestEconomyService {

    /** 已处理 settleId 的 LRU（防网站重试/Node 重启重放导致双扣；≤5000 内存有界） */
    private static final Map<String, Boolean> SEEN = new LinkedHashMap<>(5000, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 5000;
        }
    };

    private RestEconomyService() {}

    /**
     * 批量加减金币。items: [{gameId, delta, minBalance?}]。
     * 返回 {applied:true, balances:[{gameId, coins}]}；重复 settleId 返回 {duplicate:true, balances:[...]}（不重复执行）。
     */
    public static JsonObject apply(MinecraftServer server, String settleId, JsonArray items) throws WebException {
        if (settleId == null || settleId.isBlank() || settleId.length() > 128) {
            throw new WebException("E_VALIDATION", "缺少 settleId");
        }
        if (items == null || items.size() == 0 || items.size() > 200) {
            throw new WebException("E_VALIDATION", "items 为空或过多");
        }
        if (!PlayerLotteryStore.get().isTakeoverActive()) {
            throw new WebException("E_TAKEOVER", "经济系统尚未接管，稍后再试");
        }

        // 幂等去重：先查 LRU 再落库标记；整个 apply 在主线程串行 dispatch，无并发间隙
        synchronized (SEEN) {
            if (SEEN.containsKey(settleId)) {
                return balances(server, items);
            }
        }

        // 预检：逐条解析 + minBalance 检查（整批失败则一条都不执行）
        PlayerLotteryStore store = PlayerLotteryStore.get();
        String[] gameIds = new String[items.size()];
        long[] deltas = new long[items.size()];
        ServerPlayer[] players = new ServerPlayer[items.size()];
        for (int i = 0; i < items.size(); i++) {
            JsonObject it = items.get(i).getAsJsonObject();
            String gameId = it.get("gameId").getAsString();
            long delta = it.get("delta").getAsLong();
            if (gameId == null || gameId.isBlank() || gameId.length() > 32 || delta == 0 || delta > 10_000_000 || delta < -10_000_000) {
                throw new WebException("E_VALIDATION", "金币条目不合法");
            }
            gameIds[i] = gameId;
            deltas[i] = delta;
            ServerPlayer p = server.getPlayerList().getPlayerByName(gameId);
            players[i] = p;
            long balance = p != null ? PlayerEconomyManager.getCoinNum(p) : store.getCoinNum(OfflineUuid.of(gameId));
            long minBalance = it.has("minBalance") ? it.get("minBalance").getAsLong() : 0;
            // 本地测试豁免（economy_free_mode，见 NpcAiServerConfig）：跳过余额预检，允许负余额扣款
            if (!NpcAiServerConfig.isEconomyFreeMode() && balance + delta < minBalance) {
                throw new WebException("E_NO_MONEY", "金币不足：" + gameId + "（需要 " + (minBalance - delta) + "，现有 " + balance + "）");
            }
        }

        // 执行：在线走 SRE API（自动双写），离线走 store + flush
        for (int i = 0; i < items.size(); i++) {
            ServerPlayer p = players[i];
            int d = (int) deltas[i];
            if (p != null) {
                PlayerEconomyManager.addCoinNum(p, d);
            } else {
                UUID uuid = OfflineUuid.of(gameIds[i]);
                store.addCoinNum(uuid, d);
                store.flush(uuid);
            }
        }

        synchronized (SEEN) {
            SEEN.put(settleId, Boolean.TRUE);
        }

        JsonObject r = balances(server, items);
        r.addProperty("applied", true);
        return r;
    }

    /** 查询余额快照（重复请求也返回当前真实余额，前端可继续展示） */
    public static JsonObject balance(MinecraftServer server, JsonArray gameIds) throws WebException {
        if (gameIds == null || gameIds.size() == 0 || gameIds.size() > 200) {
            throw new WebException("E_VALIDATION", "gameIds 为空或过多");
        }
        return balances(server, gameIds);
    }

    private static JsonObject balances(MinecraftServer server, JsonArray items) {
        PlayerLotteryStore store = PlayerLotteryStore.get();
        JsonObject r = new JsonObject();
        JsonArray balances = new JsonArray();
        for (JsonElement el : items) {
            String gameId = el.getAsJsonObject().get("gameId").getAsString();
            ServerPlayer p = server.getPlayerList().getPlayerByName(gameId);
            long coins = p != null ? PlayerEconomyManager.getCoinNum(p) : store.getCoinNum(OfflineUuid.of(gameId));
            JsonObject b = new JsonObject();
            b.addProperty("gameId", gameId);
            b.addProperty("coins", coins);
            balances.add(b);
        }
        r.add("balances", balances);
        return r;
    }
}
