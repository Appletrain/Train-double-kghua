package com.cowboymod.warden;

import com.cowboymod.warden.network.WardenAnimNet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * 监守者专属音乐（用户 2026-10-20）：愤怒 ≥600 时全场循环播放原版监守者的
 * 5 种 roar（{@code mob/warden/roar_1..5}，见客户端 {@code WardenMusicClient} 轮播），
 * 掉下 600 立即停止。
 *
 * <p>服务端每 tick 只做「有没有活着的监守者 ≥600」这一件事，状态变化时才广播，
 * 避免每 tick 发包。玩家中途加入时由 {@link #syncTo(ServerPlayer)} 补发当前状态。
 */
public final class WardenMusicService {
    private WardenMusicService() {}

    private static boolean active;
    private static UUID wardenId;

    public static void tick(MinecraftServer server) {
        if (server == null) return;
        UUID source = null;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            // 3.4.42：死亡后 SRE 把玩家切成旁观者，isAlive 仍为 true；
            // 不排除旁观者的话尸体会继续提供「愤怒 ≥600」的音源，音乐停不下来。
            if (!player.isAlive() || player.isSpectator() || !WardenRuntime.isWarden(player)) continue;
            WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
            if (comp != null && comp.getAnger() >= WardenConstants.MUSIC_ANGER_THRESHOLD) {
                source = player.getUUID();
                break;
            }
        }

        if (!active && source != null) {
            active = true;
            wardenId = source;
            WardenAnimNet.broadcastMusic(server, source, true);
        } else if (active && source == null) {
            active = false;
            UUID old = wardenId;
            wardenId = null;
            WardenAnimNet.broadcastMusic(server, old, false);
        }
    }

    /** 回合结束/服务器关闭：确保全场收到停止包。幂等。 */
    public static void stop(MinecraftServer server) {
        if (!active) return;
        active = false;
        UUID old = wardenId;
        wardenId = null;
        WardenAnimNet.broadcastMusic(server, old, false);
    }

    /** 中途加入的玩家补发当前音乐状态。 */
    public static void syncTo(ServerPlayer player) {
        if (!active || player == null) return;
        WardenAnimNet.sendMusic(player, wardenId, true);
    }

    /**
     * 服务器空场时静默清零（不发包）。
     *
     * <p>若空场前音乐还开着、而回合结束事件没来得及 stop，`active` 会残留 true，
     * 下一局监守者重新到 600 时就会因为「状态没翻转」而不广播开音乐。
     * 空场时重置状态即可；重新连入的玩家由 JOIN 补发。
     */
    public static void reset() {
        active = false;
        wardenId = null;
    }
}
