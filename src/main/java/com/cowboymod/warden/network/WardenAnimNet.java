package com.cowboymod.warden.network;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * 动画事件广播（服务端）。
 *
 * 只发给与发起者同维度的玩家：动画/自定义模型都只在本地玩家所在维度渲染，
 * 跨维度下发既浪费带宽，也可能让客户端把实体 id/UUID 对应到错误维度的同名实体。
 */
public final class WardenAnimNet {
    private WardenAnimNet() {}

    public static void broadcast(ServerPlayer source, byte kind) {
        if (source == null) return;
        WardenAnimPayload payload = new WardenAnimPayload(kind, source.getUUID());
        for (ServerPlayer target : source.serverLevel().players()) {
            ServerPlayNetworking.send(target, payload);
        }
    }

    /**
     * 共鸣开始：同一维度所有玩家收到同一落点/朝向，各自客户端据此算出同一条过场镜头。
     *
     * @param anchor  监守者传送落点（脚底 = 尖啸体底座）
     * @param bodyYaw 出场瞬间的身体朝向（度）
     */
    public static void broadcastResonanceStart(ServerPlayer source, Vec3 anchor, float bodyYaw) {
        if (source == null || anchor == null) return;
        WardenAnimPayload payload = new WardenAnimPayload(
                WardenAnimPayload.KIND_RESONANCE_START, source.getUUID(),
                anchor.x, anchor.y, anchor.z, bodyYaw);
        for (ServerPlayer target : source.serverLevel().players()) {
            ServerPlayNetworking.send(target, payload);
        }
    }

    /**
     * 私人版共鸣开始（&lt;300）：同维度都收到，但只有监守者本人锁镜头/硬控。
     * 附近玩家会看到同一段出场模型（各自原视角、可自由转动），不吃黑暗/缓慢/硬控；
     * 远处的玩家即使收到包也因实体不在渲染距离内而看不到。
     */
    public static void broadcastResonanceStartPrivate(ServerPlayer source, Vec3 anchor, float bodyYaw) {
        if (source == null || anchor == null) return;
        WardenAnimPayload payload = new WardenAnimPayload(
                WardenAnimPayload.KIND_RESONANCE_START_PRIVATE, source.getUUID(),
                anchor.x, anchor.y, anchor.z, bodyYaw);
        for (ServerPlayer target : source.serverLevel().players()) {
            ServerPlayNetworking.send(target, payload);
        }
    }

    /** 全场专属音乐开/关（所有维度都发；状态由 {@code WardenMusicService} 管）。 */
    public static void broadcastMusic(MinecraftServer server, UUID wardenId, boolean start) {
        if (server == null) return;
        WardenAnimPayload payload = new WardenAnimPayload(
                start ? WardenAnimPayload.KIND_MUSIC_START : WardenAnimPayload.KIND_MUSIC_STOP,
                wardenId == null ? new UUID(0L, 0L) : wardenId);
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            ServerPlayNetworking.send(target, payload);
        }
    }

    /** 单人补发音乐状态（玩家中途加入时）。 */
    public static void sendMusic(ServerPlayer target, UUID wardenId, boolean start) {
        if (target == null) return;
        ServerPlayNetworking.send(target, new WardenAnimPayload(
                start ? WardenAnimPayload.KIND_MUSIC_START : WardenAnimPayload.KIND_MUSIC_STOP,
                wardenId == null ? new UUID(0L, 0L) : wardenId));
    }
}
