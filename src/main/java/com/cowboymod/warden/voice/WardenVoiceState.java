package com.cowboymod.warden.voice;

import com.cowboymod.warden.WardenPlayerComponent;
import com.cowboymod.warden.WardenRuntime;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 监守者语音听距的服务端快照（每 tick 由 {@code WardenServerTick} 刷新）。
 *
 * <p>SVC 的麦克风回调跑在 {@code Server$ProcessThread} 上，不能在那里读 SRE 组件/角色状态；
 * 这里用「服务端主线程写、SVC 线程只读」的 volatile 不可变列表传递「谁是监守者、大范围听距多少」。
 */
public final class WardenVoiceState {
    private WardenVoiceState() {}

    /** 一个听距扩展的监守者（只读快照）。 */
    public record Target(ServerPlayer player, float largeRadius) {}

    private static volatile List<Target> targets = List.of();

    /** 每个服务端 tick 调用：重建快照。 */
    public static void tick(MinecraftServer server) {
        if (server == null) {
            targets = List.of();
            return;
        }
        List<Target> next = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!player.isAlive() || player.isSpectator()) continue;
            if (!WardenRuntime.isWarden(player)) continue;
            WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
            if (comp == null) continue;
            next.add(new Target(player, (float) comp.largeRadius()));
        }
        targets = List.copyOf(next);
    }

    public static List<Target> targets() {
        return targets;
    }

    public static boolean isWarden(UUID playerId) {
        if (playerId == null) return false;
        for (Target target : targets) {
            if (playerId.equals(target.player().getUUID())) return true;
        }
        return false;
    }

    public static void clear() {
        targets = List.of();
    }
}
