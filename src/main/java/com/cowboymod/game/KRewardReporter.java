package com.cowboymod.game;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.match.RoundIds;
import com.kghua.npcai.match.WinnerSides;
import com.kghua.npcai.webbridge.WebBridge;
import io.wifi.starrailexpress.cca.SREGameRoundEndComponent;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * K币完成上报（09-01，配合网站 K币系统）：一局列车游戏结束时，把「完成本局」的
 * 玩家 gameId 集合上报给网站 wsGateway，由网站幂等发放 +20K币/人（rest_krewards）。
 *
 * 「完成」= 参与一局到结束：开局（OnGameStarted）在线的真实玩家记入参与者；
 * 中途退出（DISCONNECT）即从集合移除——退出的人不算完成（死亡仍在局内，不影响）；
 * 游戏中重连（JOIN）回到进行中的局则重新记入。
 * 上报信封：{"type":"event","event":{"type":"game.end","data":{"roundId","players"}}}，
 * roundId = RoundIds.next()（3.2.5 起与战绩上报共用同一共享计数器，防两个计数器号段互撞）。
 * roundId 是网站 rest_krewards 的
 * round_id TEXT PRIMARY KEY（幂等去重键）。
 *
 * 09-09 修复（生产事故：更新后完成列车游戏网站不再加 K币）：
 *   roundId 原为 serverId + 进程内序号——服务器重启后序号从 1 重新计数，与历史
 *   round_id（已落库 165 局）撞 PK → 网站幂等表一律「已发过，跳过」，此后每局都不发放。
 *   修复 = roundId 前缀带启动时刻（BOOT_EPOCH，重启即变），永不与历史撞车。
 *   加固 = 断线补发：局结束瞬间网站连接断开时事件不再静默丢弃，缓冲最近一次
 *   game.end，重连就绪（hello_ok）后自动补发（round_id 幂等，重复收无害）。
 *
 * 3.2.6 修复（娱乐区「列车结果预测」结算恒判中立获胜）：
 *   winner 原读 SREGameWorldComponent.getLastWinStatus()——SRE 源码实测该字段 setter 全代码库
 *   零调用（恒为 NONE），旧代码 else 分支一律落到 "neutral" → 每局都按中立结算（猜中杀手/好人的
 *   反而全不中）。改读 SREGameRoundEndComponent.getWinStatus()（setRoundEndData 在
 *   gameMode.finalizeGame 内写入、早于 OnGameEnd 事件，此刻必为本局数据），映射走共享
 *   WinnerSides.predictWinner：仅 good/killer/neutral 三选一，none/custom/未知 → 不带 winner
 *   （网站全额退款兜底）。
 *   同时新增 game.start 上行：对局开始即通知网站置锁（本轮下注截止）+ 逐人私信预测内容。
 */
public final class KRewardReporter {

    private static final Set<String> PARTICIPANTS = ConcurrentHashMap.newKeySet();
    private static volatile boolean inGame = false;
    /** 最近一次未送达的 game.end 信封（断线期间局结束 → 缓冲，重连后补发） */
    private static volatile JsonObject pendingEndJson = null;

    private KRewardReporter() {}

    public static void register() {
        // 游戏开始：记入当时在线真实玩家（NPC 不是 ServerPlayer，天然排除）
        io.wifi.starrailexpress.event.OnGameStarted.EVENT.register(world -> {
            PARTICIPANTS.clear();
            inGame = true;
            if (world instanceof ServerLevel sl) {
                for (ServerPlayer p : sl.players()) {
                    PARTICIPANTS.add(p.getGameProfile().getName());
                }
            }
            NpcAiMod.LOGGER.info("[K币] 游戏开始，参与者 {} 人：{}",
                PARTICIPANTS.size(), String.join(",", PARTICIPANTS));

            // 3.2.6：对局开始上行（网站娱乐区预测据此置锁=本轮下注截止，并向已下注者私信预测内容）。
            // 不做断线缓冲：迟到的 game.start 会在结算之后错误置锁（危害大于收益）——未连接就丢弃，
            // 效果退回旧 mod 行为（不置锁；结算与退款链不受影响）。
            JsonObject startEv = new JsonObject();
            startEv.addProperty("type", "event");
            JsonObject startBody = new JsonObject();
            startBody.addProperty("type", "game.start");
            JsonObject startData = new JsonObject();
            startData.addProperty("players", PARTICIPANTS.size());
            startBody.add("data", startData);
            startEv.add("event", startBody);
            if (!WebBridge.sendReliable(startEv)) {
                NpcAiMod.LOGGER.warn("[K币] 网站未连接，game.start 丢弃（本轮下注不截止）");
            }
        });
        // 断线补发钩子：网站连接就绪（hello_ok）→ 补发最近一次未送达的 game.end
        //（round_id 幂等，重复收无害；快照式 JSON，不引用 PARTICIPANTS 现状；addOnReady 多钩子，09-09）
        WebBridge.addOnReady(() -> {
            JsonObject p = pendingEndJson;
            if (p != null && WebBridge.sendReliable(p)) {
                pendingEndJson = null;
                NpcAiMod.LOGGER.info("[K币] 断线期间积压的 game.end 已补发");
            }
        });

        // 游戏结束：上报完成名单（中途退出已移除）
        io.wifi.starrailexpress.event.OnGameEnd.EVENT.register((world, ignored) -> {
            if (!inGame) return;
            inGame = false;
            if (PARTICIPANTS.isEmpty()) return;
            // 3.2.5：roundId 改由 RoundIds 共享分配器生成（serverId-启动时刻-序号），
            // 与战绩上报（MatchRecorder）共用同一计数器，防两个上报方序号相撞
            String roundId = RoundIds.next();
            // 获胜阵营（09-03 起，配合网站娱乐区「列车结果预测」；3.2.6 修复读取源）：
            // 权威 = SREGameRoundEndComponent.getWinStatus()——本局 setRoundEndData 在
            // gameMode.finalizeGame 内写入，早于 OnGameEnd 事件，此刻必是本局数据
            //（原读 gameWorldComp.getLastWinStatus() 恒为 NONE：SRE 源码里该 setter 零调用
            //  → 旧代码 else 分支一律报 "neutral"，每局都按中立结算 = 预测恒判错）。
            // 映射 = WinnerSides.predictWinner：good/killer/neutral 三选一；无法定论（none/custom/
            // 未知）→ 不带 winner 字段，网站按「结果未知」全额退款兜底。
            String winner = null;
            try {
                SREGameRoundEndComponent roundEnd = SREGameRoundEndComponent.KEY.get(world);
                winner = WinnerSides.predictWinner(roundEnd != null ? roundEnd.getWinStatus() : null);
            } catch (Throwable t) {
                NpcAiMod.LOGGER.warn("[K币] 读取获胜阵营失败，本次上报不带 winner（网站按结果未知退款）", t);
            }
            JsonObject ev = new JsonObject();
            ev.addProperty("type", "event");
            JsonObject body = new JsonObject();
            body.addProperty("type", "game.end");
            JsonObject data = new JsonObject();
            data.addProperty("roundId", roundId);
            if (winner != null) data.addProperty("winner", winner);
            JsonArray players = new JsonArray();
            for (String g : PARTICIPANTS) {
                players.add(g);
            }
            data.add("players", players);
            body.add("data", data);
            ev.add("event", body);
            if (WebBridge.sendReliable(ev)) {
                pendingEndJson = null;
            } else {
                pendingEndJson = ev; // 断线：缓冲，重连后补发（不再静默丢弃）
                NpcAiMod.LOGGER.warn("[K币] 网站未连接，game.end {} 缓冲待重连补发（{} 人）", roundId, PARTICIPANTS.size());
            }
            NpcAiMod.LOGGER.info("[K币] 游戏结束 {}：上报 {} 人完成（+20K币/人）",
                roundId, PARTICIPANTS.size());
        });
        // 中途退出：从参与者移除（退出不算完成）
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            if (inGame) {
                PARTICIPANTS.remove(handler.getPlayer().getGameProfile().getName());
            }
        });
        // 游戏中重连：重新记入（断线重连仍在局内，算完成）
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (inGame) {
                PARTICIPANTS.add(handler.getPlayer().getGameProfile().getName());
            }
        });
    }
}
