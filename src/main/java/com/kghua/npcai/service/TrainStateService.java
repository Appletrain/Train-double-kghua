package com.kghua.npcai.service;

import io.wifi.starrailexpress.cca.AreasWorldComponent;
import io.wifi.starrailexpress.cca.MapVotingComponent;
import io.wifi.starrailexpress.cca.ParticipationComponent;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.game.GameUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;

/**
 * 列车状态服务：网站休息区状态屏的三态列车 + 四态玩家计算。
 *
 * trainState（任一世界满足即升级）：
 *   running   = SRE isRunning()（ACTIVE/INITIATING/STOPPING）
 *   selecting = 地图投票中 或 gameStatus==STARTING
 *   idle      = 其余
 *   坑：STARTING 不在 isRunning() 里（SREGameWorldComponent.isRunning 只有
 *   ACTIVE/INITIATING/STOPPING），且投票结束与 STARTING 之间有状态空窗——
 *   只查 isVotingActive 会在这两段误判 idle，必须把 STARTING 也并入 selecting。
 *
 * playerState（按玩家所在 level）：
 *   playing  = running 且非旁观非创造（对局存活）
 *   dead     = running 且旁观/休息区（对局中死亡，habitrain 休息区）
 *   ready    = !running 且站在准备区内且已参与
 *   notReady = 其余（含未参与）
 */
public final class TrainStateService {

    private TrainStateService() {}

    public static String computeTrainState(MinecraftServer server) {
        boolean running = false;
        boolean selecting = false;
        for (ServerLevel level : server.getAllLevels()) {
            SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(level);
            if (comp.isRunning()) {
                running = true;
            }
            if (MapVotingComponent.KEY.get(level).isVotingActive()
                    || comp.getGameStatus() == SREGameWorldComponent.GameStatus.STARTING) {
                selecting = true;
            }
        }
        if (running) return "running";
        if (selecting) return "selecting";
        return "idle";
    }

    public static String computePlayerState(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(level);
        if (comp.isRunning()) {
            // 对局中：存活=playing（含普通观众视角的旁观者算 dead），死亡/休息区=dead
            boolean alive = GameUtils.isPlayerAliveAndSurvivalIgnoreShitSplit(player);
            return alive ? "playing" : "dead";
        }
        // 非对局：站在准备区且已参与 = ready
        try {
            AABB readyArea = AreasWorldComponent.KEY.get(level).getReadyArea();
            if (readyArea != null
                    && readyArea.contains(player.position())
                    && ParticipationComponent.KEY.get(level).isParticipating(player)) {
                return "ready";
            }
        } catch (Throwable t) {
            // API 漂移兜底：算不出准备区就按 notReady，不影响其他功能
        }
        return "notReady";
    }

    /**
     * 反射检测 habitrain_core 的"死者休息区"状态（对局中死亡后返回大厅休息）。
     * 未安装该mod或版本不兼容时返回 false。供 GameHandler 合并进 playerState 时调用。
     */
    public static boolean isPlayerResting(ServerPlayer player) {
        try {
            Class<?> clazz = Class.forName("com.habitrain.core.game.sre.EliminatedRestAreaService");
            return (boolean) clazz.getMethod("isResting", ServerPlayer.class).invoke(null, player);
        } catch (Throwable t) {
            return false;
        }
    }
}
