package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * economy.add / economy.balance：**旧金币时代的遗留命令，现已空操作**。
 *
 * <h2>为什么保留注册而不删掉</h2>
 * K币自 09-01 起就是网站侧 {@code rest_kwallets} 表里的独立账本，与 mod 金币无关；
 * 09-29 抽奖换血后 mod 侧**根本不再有货币资产**（{@code HabiLotteryApi.getCoins/addCoins} 已被上游删除），
 * 所以这两条命令没有任何东西可执行。但它们**必须继续返回成功**：
 * 网站 index.js 的重试队列靠「收到 ok」才会把遗留的 pending 结算单标记为已处理——
 * 直接删掉命令会让那些历史条目每次重连都被重新投递，每次失败再重试，日志里永远在刷。
 * 返回 {@code applied:false, legacy:true} 就是告诉网站「这条不用再试了」。
 *
 * <h2>真正的钱在哪</h2>
 * 休息区所有资金流（斗地主底注/大富翁派奖/交易区 K币）都走网站 {@code rest_kwallets}，
 * 由 {@code 列车网站/src/server/rest/*.js} 里的钱包函数在同一事务里扣加，**不经过 mod**。
 * 网站恒以 {@code coinless:true} 调用我们的交易接口，也是同一个原因。
 */
public class EconomyHandler implements CommandDispatcher.Handler {

    /** 首次收到遗留请求时打一条 warn（一个会话只打一次，避免刷屏） */
    private static volatile boolean warned = false;

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        switch (cmd) {
            case "economy.add": {
                String settleId = args.has("settleId") ? args.get("settleId").getAsString() : "";
                JsonArray items = args.has("items") && args.get("items").isJsonArray()
                    ? args.getAsJsonArray("items") : new JsonArray();
                if (!warned) {
                    warned = true;
                    NpcAiMod.LOGGER.warn(
                        "[economy] 收到遗留的 economy.add（settleId={}，{} 条）。mod 侧已无金币资产，"
                            + "K币请走网站 rest_kwallets；本条按已处理应答，网站不会再重试。",
                        settleId, items.size());
                }
                // applied=false：**没有**执行任何资金变动，网站据此直接把遗留单标记为已处理即可
                JsonObject r = new JsonObject();
                r.addProperty("applied", false);
                r.addProperty("duplicate", true);
                r.addProperty("legacy", true);
                r.add("balances", new JsonArray());
                return r;
            }
            case "economy.balance": {
                // 无 live 调用方（网站早已改读自己的钱包表），给空快照即可，别抛错让老客户端崩
                JsonObject r = new JsonObject();
                r.add("balances", new JsonArray());
                r.addProperty("legacy", true);
                return r;
            }
            default:
                throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        }
    }
}
