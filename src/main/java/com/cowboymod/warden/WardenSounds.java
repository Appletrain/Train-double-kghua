package com.cowboymod.warden;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * 监守者全场音效（3.4.8）。
 *
 * <p>用户口径：「原版监守者在附近的那种音效」要<b>全场</b>都能听到。
 * {@code Level#playSound} 是 3D 位置音源，只有附近玩家能听到；这里改用
 * {@link ServerPlayer#playNotifySound} 给每个玩家在「自己原地」播一遍，
 * 任意维度、任意距离都同时听到（类似原版监守者贴近时的心跳低音）。
 */
public final class WardenSounds {
    private WardenSounds() {}

    /** 给服务器上所有非旁观玩家播一遍同一声音效。 */
    public static void playGlobal(MinecraftServer server, SoundEvent sound, SoundSource source,
                                  float volume, float pitch) {
        if (server == null || sound == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.isSpectator()) continue;
            player.playNotifySound(sound, source, volume, pitch);
        }
    }
}
