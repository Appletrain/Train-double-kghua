package com.cowboymod.kcard;

import com.google.gson.JsonObject;
import com.kghua.npcai.webbridge.WebBridge;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * K卡 → 列车小网站 的只读查询上行（事件信封与 chat.game / skin.icon 同构）。
 *
 * <p>流程：游戏内 /kcard（或界面「刷新」「召唤未命中缓存」）→ {@code kcard.query{gameId,rid}} →
 * 网站 wsGateway → {@code legendaryHoldings(gameId)}（只读 kcard_holdings）→ 回发
 * {@code kcard.holdings} → {@link KcardWebHandler} 定向回发 S2C 给该玩家。
 *
 * <p>只读铁律：这条链路不扣持有、不写库；游戏内物品只是投影纪念品（用户拍板口径），
 * 网站账本永远是唯一权威。
 */
public final class KcardBridge {
    private KcardBridge() {}

    /**
     * 发送查询事件（普通 /kcard 打开：无柜子上下文）。
     *
     * @return true = 已连上网站并送出；false = 网站未连接（调用方负责提示玩家，界面不打开）
     */
    public static boolean sendQuery(ServerPlayer player) {
        return sendQuery(player, 0L);
    }

    /**
     * 发送查询事件（10-06 展示柜：带柜子位置）。
     *
     * <p><b>坐标不带 BlockPos.asLong</b>：打包长整型经 JSON number 到 Node 会掉出 double 的
     * 53 位精度（负坐标必中），网站解析出来就是错的 → 一律拆成 dimension + x/y/z 小整数
     * （世界坐标 |v| ≪ 2^31，JSON/JS 精确无损）。pos==0 时不带这些字段（0 不是合法柜子上下文）。
     * 网站回包（holdings）原样带回同一组字段，由 {@code KcardWebHandler} 重组 pos 并二次验维度。
     *
     * @param pos {@code BlockPos.asLong}；0 = 无柜子上下文。pos≠0 时网站会补发
     *            {@code kcard.cabinet.state} 权威快照（界面展示柜页签数据源）。
     * @return true = 已连上网站并送出；false = 网站未连接
     */
    public static boolean sendQuery(ServerPlayer player, long pos) {
        long reqGen = KcardOwnershipCache.issueQuery(player.getUUID());
        return sendQuery(player, pos, reqGen);
    }

    public static boolean sendQuery(ServerPlayer player, long pos, long reqGen) {
        JsonObject out = new JsonObject();
        out.addProperty("type", "event");
        JsonObject ev = new JsonObject();
        ev.addProperty("type", "kcard.query");
        JsonObject data = new JsonObject();
        data.addProperty("gameId", player.getGameProfile().getName()); // 身份口径：玩家名 = gameId
        data.addProperty("rid", KcardOwnershipCache.encodeRid(player.getUUID(), reqGen));
        data.addProperty("reqId", reqGen);
        if (pos != 0L) {
            net.minecraft.core.BlockPos bp = net.minecraft.core.BlockPos.of(pos);
            data.addProperty("dimension", player.level().dimension().location().toString());
            data.addProperty("x", bp.getX());
            data.addProperty("y", bp.getY());
            data.addProperty("z", bp.getZ());
        }
        ev.add("data", data);
        out.add("event", ev);
        return WebBridge.sendReliable(out);
    }
}
