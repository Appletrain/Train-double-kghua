package com.kghua.npcai.webbridge;

import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.webbridge.handlers.AdminHandler;
import com.kghua.npcai.webbridge.handlers.CardsHandler;
import com.kghua.npcai.webbridge.handlers.CatalogHandler;
import com.kghua.npcai.webbridge.handlers.CerebellumHandler;
import com.kghua.npcai.webbridge.handlers.CompensationHandler;
import com.kghua.npcai.webbridge.handlers.ChatInHandler;
import com.kghua.npcai.webbridge.handlers.ChatNotifyHandler;
import com.kghua.npcai.webbridge.handlers.ConfigHandler;
import com.kghua.npcai.webbridge.handlers.CrateHandler;
import com.kghua.npcai.webbridge.handlers.CrateTradeHandler;
import com.kghua.npcai.webbridge.handlers.DailyHandler;
import com.kghua.npcai.webbridge.handlers.EconomyHandler;
import com.kghua.npcai.webbridge.handlers.ContributionHandler;
import com.kghua.npcai.webbridge.handlers.FeedbackHandler;
import com.kghua.npcai.webbridge.handlers.GameEndAckHandler;
import com.kghua.npcai.webbridge.handlers.GameHandler;
import com.kghua.npcai.webbridge.handlers.LotteryHandler;
import com.kghua.npcai.webbridge.handlers.MailHandler;
import com.kghua.npcai.webbridge.handlers.MailRewardAckHandler;
import com.kghua.npcai.webbridge.handlers.MapAuthorsHandler;
import com.kghua.npcai.webbridge.handlers.MatchHandler;
import com.kghua.npcai.webbridge.handlers.PlayerHandler;
import com.kghua.npcai.webbridge.handlers.PredictHandler;
import com.kghua.npcai.webbridge.handlers.QuestionnaireHandler;
import com.kghua.npcai.webbridge.handlers.ServerInfoHandler;
import com.kghua.npcai.webbridge.handlers.ShopHandler;
import com.kghua.npcai.webbridge.handlers.SkinCatalogHandler;
import com.kghua.npcai.webbridge.handlers.StatsHandler;
import com.kghua.npcai.webbridge.handlers.TradeHandler;
import com.kghua.npcai.webbridge.handlers.WarehouseHandler;
import net.minecraft.server.MinecraftServer;

import java.util.HashMap;
import java.util.Map;

/**
 * 命令分发：cmd（小写点分层）→ Handler 注册表。
 * 收到的 req 一定在主线程 dispatch；异常统一包装成 resp{ok:false,error{code,msg}}。
 */
public final class CommandDispatcher {
    public interface Handler {
        JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception;
    }

    private static final Map<String, Handler> HANDLERS = new HashMap<>();
    private static final ThreadLocal<Runnable> POST_RESPONSE_HOOK = new ThreadLocal<>();

    static {
        register("chat.webIn", new ChatInHandler());
        ConfigHandler config = new ConfigHandler();
        register("config.get", config);
        register("config.set", config);
        // 3.5.5：地图作者（habitrain_core.json → modeMapVote.maps.<id>.author），走 Core 配置提交协议 v1
        MapAuthorsHandler mapAuthors = new MapAuthorsHandler();
        register(MapAuthorsHandler.CMD_GET, mapAuthors);
        register(MapAuthorsHandler.CMD_SET, mapAuthors);
        AdminHandler admin = new AdminHandler();
        register("admin.check", admin);
        register("admin.playerList", admin);
        register("server.info", new ServerInfoHandler());
        register(PlayerSyncView.COMMAND, (server, cmd, args) -> PlayerSyncView.read(server));
        StatsHandler stats = new StatsHandler();
        register("stats.get", stats);
        register("stats.mine", stats);
        register("skins.mine", stats);
        // 玩家名解析与数据诊断（3.2.4 / W3「数据显示 0」修复）：resolve=网站绑定规范化；diag=管理端数据诊断页
        PlayerHandler player = new PlayerHandler();
        register("player.resolve", player);
        register("player.diag", player);
        CerebellumHandler cerebellum = new CerebellumHandler();
        register("cerebellum.board", cerebellum);
        register("cerebellum.details", cerebellum);
        register("cerebellum.export", cerebellum);
        register("cerebellum.get", cerebellum);
        register("cerebellum.set", cerebellum);
        CompensationHandler compensation = new CompensationHandler();
        register("compensation.get", compensation);
        register("compensation.set", compensation);
        register("compensation.send", compensation);
        CatalogHandler catalog = new CatalogHandler();
        register("catalog.all", catalog);
        ContributionHandler contrib = new ContributionHandler();
        register("contrib.list", contrib);
        register("contrib.mine", contrib);
        register("contrib.submit", contrib);
        register("contrib.like", contrib);
        register("contrib.approve", contrib);
        register("contrib.pending", contrib);
        register("contrib.export", contrib);
        register("contrib.history", contrib);
        // 3.4.100（11-20 修复）：往期回顾「一直提示游戏服务器暂未连接」的根因——
        // ContributionHandler 早就写了 contrib.archive 分支，但这里漏了注册，
        // 网站每次调用都拿到 E_UNSUPPORTED（日志：未支持的命令: contrib.archive）。
        register("contrib.archive", contrib);
        QuestionnaireHandler questionnaire = new QuestionnaireHandler();
        register("questionnaire.list", questionnaire);
        register("questionnaire.get", questionnaire);
        register("questionnaire.submit", questionnaire);
        register("questionnaire.create", questionnaire);
        register("questionnaire.delete", questionnaire);
        register("questionnaire.export", questionnaire);
        FeedbackHandler feedback = new FeedbackHandler();
        register("feedback.submit", feedback);
        register("feedback.list", feedback);
        register("feedback.export", feedback);
        MailHandler mail = new MailHandler();
        register("mail.inbox", mail);
        register("mail.unreadCount", mail);
        register("mail.claim", mail);
        register("mail.claimAll", mail);
        register("mail.publish", mail);
        register("mail.bindQuestionnaire", mail); // 3.0.0 补注册：handler 早就写了，注册表一直漏了这条
        register("lottery.state", new LotteryHandler());
        // 3.0.0（09-29）：抽奖换血后的新命令，一个页面对应一组。
        // 旧命令 lottery.roll / lottery.exchange / lottery.exchangeAll 全部下线——它们调用的
        // LotteryManager / CoinToDrawService 在 1.1.43 里已被上游删除，留着注册只会每次调用都
        // NoSuchMethodError（被兜底成 E_INTERNAL）。lottery.history 早在 2.6.1 就已删除
        // （作者玩家 API 有意不暴露历史读取，网站侧也没有任何 UI 在用）。
        CrateHandler crate = new CrateHandler();
        register("crate.list", crate);
        register("crate.open", crate);
        // 开箱交易（3.0.0 / 09-29）：snapshot = 箱子/钥匙库存；transfer = 幂等批量搬运（箱/钥匙的权威在 mod）。
        // ★ 单独一个 handler：上面的 CrateHandler 强制要求 args.gameId，而 crate.transfer 的 gameId 在 items 每一项里。
        CrateTradeHandler crateTrade = new CrateTradeHandler();
        register("crate.snapshot", crateTrade);
        register("crate.transfer", crateTrade);
        DailyHandler daily = new DailyHandler();
        register("daily.tasks", daily);
        register("daily.claim", daily);
        ShopHandler shop = new ShopHandler();
        register("shop.list", shop);
        register("shop.buy", shop);
        register("warehouse.list", new WarehouseHandler());
        register("skins.catalog", new SkinCatalogHandler());
        TradeHandler trade = new TradeHandler();
        register("trade.create", trade);
        register("trade.buy", trade);
        register("trade.myskins", trade);
        register("trade.orders", trade);
        // 交易管理（3.1.1，10-05）：reset = dryRun 审计 / confirm:'清空交易' 真清；repair = 皮肤份数存量修复
        register("trade.reset", trade);
        register("trade.repair", trade);
        // 皮肤赠送（3.2.5 / W6 视频直播板块「送礼」）：单向转移 N 份皮肤，幂等 settleId，不碰货币。
        // ★ 单独一个 handler：TradeHandler 开头 requireGameId(args)，本命令的双方在 fromGameId/toGameId 里。
        register("skin.gift", new com.kghua.npcai.webbridge.handlers.SkinGiftHandler());
        // 主播专属周边皮肤（3.4.53，10-30 网站「主播好感度」）：网站内部命令，直接把皮肤解锁到目标账号
        // （离线也发、幂等 already）；无顶层 gameId、无管理员身份要求——权限边界就是 webbridge token。
        register("skin.grant", new com.kghua.npcai.webbridge.handlers.SkinGrantHandler());
        // 皮肤官方回收（3.4.99，11-16 网站交易「官方回收」）：销毁玩家名下 N 份皮肤；
        // K币由网站账本结算，本命令不碰货币。幂等 settleId，网站超时可安全重放。
        register("skin.burn", new com.kghua.npcai.webbridge.handlers.SkinBurnHandler());
        // 主播专属皮肤「付费购买」（3.4.63，10-31）：扣玩家绿苹果 + 解锁皮肤；K币与主播分成在网站侧。
        // 与 skin.grant 的分工：那个是免费发放（旧口径），这个要收 1314 绿苹果（新口径）。
        register("skin.purchase", new com.kghua.npcai.webbridge.handlers.SkinPurchaseHandler());
        register("game.state", new GameHandler());
        // 战绩上报确认（3.2.5 / W4）：网站 match_* 三表落库成功回执 → 磁盘队列才移除该局
        register("game.matchAck", new MatchHandler());
        // 上游 Mike 局内对局记录同步（12-17，网站 v38）：只读 MatchRecordStore 缓存分页
        register("match.sync", new com.kghua.npcai.webbridge.handlers.MatchSyncHandler());
        register("game.endAck", new GameEndAckHandler());
        register("mail.rewardAck", new MailRewardAckHandler());
        // 休息区（08-28）：economy.add 由网站游戏服务内部调用（玩家不可达）；chat.notify 面向邀请/招募/强关通知
        // economy.balance（2.2.1 补注册）：斗地主结算截断取余额快照用，漏注册会导致结算永远挂起重试
        register("economy.add", new EconomyHandler());
        register("economy.balance", new EconomyHandler());
        register("chat.notify", new ChatNotifyHandler());
        // 列车竞猜（09-09 需求 5）：predict.panel = /playnpc Guessing 后网站回发的面板数据 → S2C 开面板；
        // predict.betAck = 玩家点选项上行 predict.bet 后网站回发的下注结果 → 聊天反馈
        PredictHandler predict = new PredictHandler();
        register("predict.panel", predict);
        register("predict.betAck", predict);
        // 角色卡交易（09-14）：snapshot = 4 类阵营卡 + 自选卡数量；transfer = 幂等批量增减（卡的权威在 mod）
        CardsHandler cards = new CardsHandler();
        register("cards.snapshot", cards);
        register("cards.transfer", cards);
    }

    public static void register(String cmd, Handler handler) {
        HANDLERS.put(cmd, handler);
    }

    public static void afterResponse(Runnable task) {
        POST_RESPONSE_HOOK.set(task);
    }

    public static void dispatch(MinecraftServer server, JsonObject req) {
        String reqId = req.has("reqId") ? req.get("reqId").getAsString() : "";
        String cmd = req.has("cmd") ? req.get("cmd").getAsString() : "";
        JsonObject args = req.has("args") && req.get("args").isJsonObject()
            ? req.getAsJsonObject("args") : new JsonObject();

        Handler handler = HANDLERS.get(cmd);
        if (handler == null) {
            resp(reqId, false, null, "E_UNSUPPORTED", "未支持的命令: " + cmd, null);
            return;
        }
        POST_RESPONSE_HOOK.remove();
        Runnable hook = null;
        try {
            JsonObject data = handler.handle(server, cmd, args);
            hook = POST_RESPONSE_HOOK.get();
            POST_RESPONSE_HOOK.remove();
            resp(reqId, true, data, null, null, hook);
        } catch (WebException e) {
            POST_RESPONSE_HOOK.remove();
            resp(reqId, false, null, e.code, e.getMessage(), null);
        } catch (Exception e) {
            POST_RESPONSE_HOOK.remove();
            NpcAiLog.LOGGER.error("[webbridge] 命令 {} 处理失败", cmd, e);
            resp(reqId, false, null, "E_INTERNAL", "服务器内部错误", null);
        } catch (Throwable t) {
            POST_RESPONSE_HOOK.remove();
            // 致命错误兜底（NoSuchMethodError 等 API 漂移/类加载错乱）：只报错绝不崩 tick 循环
            NpcAiLog.LOGGER.error("[webbridge] 命令 {} 触发致命错误", cmd, t);
            resp(reqId, false, null, "E_INTERNAL", "服务器内部错误", null);
        }
    }

    private static void resp(String reqId, boolean ok, JsonObject data, String errCode, String errMsg, Runnable afterSent) {
        JsonObject out = new JsonObject();
        out.addProperty("type", "resp");
        out.addProperty("reqId", reqId);
        out.addProperty("ok", ok);
        if (ok) {
            out.add("data", data == null ? new JsonObject() : data);
        } else {
            JsonObject error = new JsonObject();
            error.addProperty("code", errCode);
            error.addProperty("msg", errMsg);
            out.add("error", error);
        }
        if (afterSent != null) {
            WebBridge.sendWithCallback(out, afterSent);
        } else {
            WebBridge.send(out);
        }
    }
}
