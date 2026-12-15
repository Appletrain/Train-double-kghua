package com.cowboymod.warden;

import com.cowboymod.warden.network.WardenAnimNet;
import com.cowboymod.warden.network.WardenAnimPayload;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

import java.util.UUID;

/**
 * 监守者运行时工具：角色判定 + 世界侧资源清理。
 *
 * 角色判定只认 SRE 角色表（{@code SREGameWorldComponent#getRole}），
 * 不依赖组件字段，避免「组件还没 init / 已被 clear」时判定错误。
 */
public final class WardenRuntime {
    private WardenRuntime() {}

    public static boolean isWarden(Player player) {
        if (player == null) return false;
        try {
            SREGameWorldComponent game = SREGameWorldComponent.KEY.maybeGet(player.level()).orElse(null);
            if (game == null) return false;
            SRERole role = game.getRole(player);
            return role != null && WardenConstants.ROLE_ID.equals(role.identifier());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 仍在局内参与对局的监守者：角色正确、存活、且不是旁观者。
     *
     * <p>3.4.42 修复：SRE 的死亡不是原版 die()，而是把玩家切成旁观者
     * （{@code GameMode.killPlayer} → {@code setGameMode(SPECTATOR)}），血量不变，
     * 因此 {@link ServerPlayer#isAlive()} 在死亡后仍为 true。只用 isAlive 判定会让
     * 死亡后的监守者继续结算愤怒、把专属音乐留在局内；所有「活着的监守者」判定
     * 都必须带上 {@link ServerPlayer#isSpectator()}。
     */
    public static boolean isPlayingWarden(ServerPlayer player) {
        return player != null && player.isAlive() && !player.isSpectator() && isWarden(player);
    }

    public static boolean isWarden(MinecraftServer server, UUID uuid) {
        if (server == null || uuid == null) return false;
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        return player != null && isWarden(player);
    }

    /**
     * 监守者视角的「杀手阵营队友」：迷失杀手虽在杀手阵营，但必须按平民处理
     * （深暗之域/共鸣照常吃黑暗、不算队友）。用户 2026-12-15 口径。
     */
    public static boolean isKillerTeamForWarden(Player target) {
        if (target == null) return false;
        try {
            SREGameWorldComponent game = SREGameWorldComponent.KEY.maybeGet(target.level()).orElse(null);
            if (game != null && WardenConstants.isLostKiller(game.getRole(target))) return false;
            return SREGameWorldComponent.isKillerTeamStatic(target);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 清空单个玩家的监守者世界侧资源（尖啸体、黑暗会话、共鸣状态）。幂等。 */
    public static void cleanup(ServerPlayer player, WardenPlayerComponent comp) {
        if (player == null || comp == null) return;
        WardenShriekerService.discard(player, comp);
        WardenDarknessService.clearFor(player);
        WardenRippleService.clearWarden(player.getUUID());
        // 3.4.43：死亡/回合结束后不再结算未完成的深暗回响，也不补放共鸣尖啸体。
        comp.clearEchoScans();
        comp.setResonanceOriginPos(null);
        if (comp.isResonating()) {
            // 演出中死亡/回合结束：立即结束共鸣黑暗，还原其他玩家头盔
            comp.stopResonance();
            // 同时让客户端立即收回出场模型与第三人称镜头
            WardenAnimNet.broadcast(player, WardenAnimPayload.KIND_RESONANCE_STOP);
            WardenDarknessService.endResonance(player.getServer());
            // 只有共鸣演出期间才动重力/无敌，避免误改其他角色的状态
            player.setNoGravity(false);
            player.setInvulnerable(false);
        }
    }

    /** 回合结束/服务器关闭时兜底：所有在线玩家的监守者资源。 */
    public static void cleanupAll(MinecraftServer server) {
        if (server == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
            if (comp != null) cleanup(player, comp);
        }
        WardenDarknessService.restoreAll(server);
        WardenMusicService.stop(server);
        WardenSoundLedger.clear();
        WardenRippleService.clear();
        com.cowboymod.warden.voice.WardenVoiceState.clear();
    }
}
