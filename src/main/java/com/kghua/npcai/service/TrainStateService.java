package com.kghua.npcai.service;

import com.habitrain.core.api.MatchRestStateApi;
import com.kghua.npcai.data.NpcAdminStorage;
import io.wifi.starrailexpress.cca.AreasWorldComponent;
import com.habitrain.core.vote.ModeMapVoteOrchestrator;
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
            if (ModeMapVoteOrchestrator.isRunning(level)
                    || comp.getGameStatus() == SREGameWorldComponent.GameStatus.STARTING) {
                selecting = true;
            }
        }
        if (running) return "running";
        if (selecting) return "selecting";
        return "idle";
    }

    public static String computePlayerState(ServerPlayer player) {
        if (player == null) return "notReady";
        boolean restAvailable = MatchRestStateApi.isAvailable();
        boolean resting = restAvailable && MatchRestStateApi.isResting(player);
        ServerLevel level = player.serverLevel();
        SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(level);
        boolean currentRunning = comp.isRunning();
        boolean currentAlive = currentRunning && GameUtils.isPlayerAliveAndSurvivalIgnoreShitSplit(player);
        boolean participatingInOtherRunning = !restAvailable && !currentRunning
                && isParticipatingInAnyRunningLevel(player);
        String resolved = resolvePlayerState(
                restAvailable, resting, currentRunning, currentAlive, participatingInOtherRunning);
        if (resolved != null) {
            return resolved;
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
     * Authoritative server-side teleport restriction check across rest-area and multi-world matches.
     * Fails closed (restricted) if {@link MatchRestStateApi} is unavailable for non-admins.
     */
    public static boolean isTeleportRestricted(ServerPlayer player) {
        if (player == null) return true;
        try {
            if (NpcAdminStorage.isAdmin(player.getUUID())) {
                return false;
            }
            boolean restAvailable = MatchRestStateApi.isAvailable();
            boolean resting = restAvailable && MatchRestStateApi.isResting(player);
            boolean currentRunning = SREGameWorldComponent.KEY.get(player.level()).isRunning();
            boolean anyRunningParticipating = !currentRunning && isParticipatingInAnyRunningLevel(player);
            return resolveTeleportRestricted(false, restAvailable, resting, currentRunning, anyRunningParticipating);
        } catch (Throwable t) {
            return true;
        }
    }

    /** Pure decision helper for unit tests and multi-world state consistency. */
    public static String resolvePlayerState(boolean restApiAvailable,
                                            boolean resting,
                                            boolean currentLevelRunning,
                                            boolean currentLevelAlive,
                                            boolean participatingInOtherRunningLevel) {
        if (resting) {
            return "dead";
        }
        if (currentLevelRunning) {
            return currentLevelAlive ? "playing" : "dead";
        }
        if (!restApiAvailable && participatingInOtherRunningLevel) {
            return "dead";
        }
        return null;
    }

    /** Pure decision helper for teleport/mode-switch authorization. */
    public static boolean resolveTeleportRestricted(boolean npcAdmin,
                                                    boolean restApiAvailable,
                                                    boolean resting,
                                                    boolean currentLevelRunning,
                                                    boolean participatingInAnyRunningLevel) {
        if (npcAdmin) {
            return false;
        }
        if (!restApiAvailable || resting) {
            return true;
        }
        return currentLevelRunning || participatingInAnyRunningLevel;
    }

    private static boolean isParticipatingInAnyRunningLevel(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        if (server == null) return false;
        try {
            for (ServerLevel level : server.getAllLevels()) {
                if (SREGameWorldComponent.KEY.get(level).isRunning()
                        && ParticipationComponent.KEY.get(level).isParticipating(player)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

}
