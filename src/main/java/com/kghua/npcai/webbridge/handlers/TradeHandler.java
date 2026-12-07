package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.TradeService;
import com.kghua.npcai.service.SettlementArguments;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 皮肤交易命令：
 * create（上架前置校验：持有+经济就绪）/ buy（转移：买家先到手、卖家按份脱手）
 * myskins（我的仓库皮肤，离线可读）/ orders（我的订单）。
 * coinless（K币模式，09-01）：网站侧 K币预检+扣收，mod 只转移皮肤——跳过经济接管与金币检查/扣款/收款。
 *
 * <p>3.1.1（10-05）新增：
 * - trade.buy 可选 settleId（≤128）：网站超时重试的幂等键（重复 → duplicate:true）；
 * - trade.reset（管理端）：dryRun 审计 / confirm:'清空交易' 真清；
 * - trade.repair（管理端）：confirm:'修复皮肤份数' + items 的存量份数修复。
 * 两条管理命令与 mail.publish 同信任模型：网站 requireAdmin 先行，本侧再过 HandlerUtil.requireAdmin。
 *
 * <p>3.2.4（10-08）：trade.create / trade.buy 增可选 quantity（缺省 1，1~999 整批整卖；
 * 网站按 hello caps 的 trade.quantity 门控后才发 >1，本侧 TradeService 仍全量校验）。
 */
public class TradeHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        boolean coinless = args.has("coinless") && args.get("coinless").getAsBoolean();
        return switch (cmd) {
            case "trade.create" -> TradeService.create(server, gameId,
                args.has("type") ? args.get("type").getAsString() : "",
                args.has("skin") ? args.get("skin").getAsString() : "",
                SettlementArguments.longInteger(args, "price", 0), coinless,
                SettlementArguments.integer(args, "quantity", 1));
            case "trade.buy" -> TradeService.buy(server, gameId,
                args.has("sellerGameId") ? args.get("sellerGameId").getAsString() : "",
                args.has("type") ? args.get("type").getAsString() : "",
                args.has("skin") ? args.get("skin").getAsString() : "",
                SettlementArguments.longInteger(args, "price", 0), coinless,
                HandlerUtil.optString(args, "settleId", ""),
                SettlementArguments.integer(args, "quantity", 1));
            case "trade.myskins" -> TradeService.mySkins(server, gameId);
            case "trade.orders" -> TradeService.orders(server, gameId);
            case "trade.reset" -> {
                HandlerUtil.requireAdmin(server, gameId);
                yield TradeService.reset(args);
            }
            case "trade.repair" -> {
                HandlerUtil.requireAdmin(server, gameId);
                yield TradeService.repair(args);
            }
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
