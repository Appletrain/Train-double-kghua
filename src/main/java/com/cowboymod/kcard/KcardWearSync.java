package com.cowboymod.kcard;

import com.cowboymod.kcard.network.KcardWearSyncS2C;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 佩戴 K 卡的服务端全局广播（10-24 身份跟随修复）。
 *
 * <p>CCA 组件同步只覆盖「本人 + 追踪者」，而变形者/JEB_/分裂人格等显示身份指向的玩家可能
 * 不在客户端实体列表里，客户端读不到对方组件。这里按 SRE 帽子系统的做法维护一份全服快照：
 * <ul>
 *   <li>玩家进服 → 给他发全量快照（{@code fullSync=true}），同时把他的佩戴项发给其他人；</li>
 *   <li>佩戴/换位/取下 → 向全服广播该玩家一条增量（见 {@link KcardWearComponent#setWear}/
 *       {@link KcardWearComponent#clearWear} 调用点）；</li>
 *   <li>玩家离线 → 广播一条 {@code variant=null} 让客户端删缓存（防「幽灵卡」）。</li>
 * </ul>
 * 客户端见 {@code KcardWearClientCache}，渲染见 {@code KcardWearLayer}。
 */
public final class KcardWearSync {
    private KcardWearSync() {}

    /** 服务端事件接线（双侧调用无副作用：事件只在服务端环境触发）。 */
    public static void register() {
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer joined = handler.player;
            if (joined == null) return;
            if (com.habitrain.core.api.CoreApi.supports("player.sync")) KcardWearSyncProvider.onJoin(joined);

            // ① 全量快照 → 新玩家（含他自己：进服前戴着的卡也要立刻可见）
            List<KcardWearSyncS2C.Entry> all = new ArrayList<>();
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                KcardWearComponent c = KcardWearComponent.KEY.getNullable(p);
                if (c != null && c.wearing()) {
                    all.add(new KcardWearSyncS2C.Entry(p.getUUID(), c.variant(), c.slot()));
                }
            }
            ServerPlayNetworking.send(joined, new KcardWearSyncS2C(true, all));

            // ② 新玩家自己的佩戴 → 已在线的其他人（快照只发给了他一个人）
            KcardWearComponent own = KcardWearComponent.KEY.getNullable(joined);
            if (own != null && own.wearing()) {
                KcardWearSyncS2C.Entry entry =
                    new KcardWearSyncS2C.Entry(joined.getUUID(), own.variant(), own.slot());
                sendToOthers(server, joined, new KcardWearSyncS2C(false, List.of(entry)));
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayer left = handler.player;
            if (left == null) return;
            UUID id = left.getUUID();
            sendToOthers(server, left,
                new KcardWearSyncS2C(false, List.of(new KcardWearSyncS2C.Entry(id, null, (byte) 0))));
        });
    }

    /** 单玩家佩戴状态变化 → 广播一条增量（全服，含本人；本人多收一条无副作用）。 */
    public static void broadcast(ServerPlayer player) {
        MinecraftServer server = player.server;
        if (server == null) return;
        KcardWearComponent c = KcardWearComponent.KEY.getNullable(player);
        @Nullable KcardWearSyncS2C.Entry entry = (c != null && c.wearing())
            ? new KcardWearSyncS2C.Entry(player.getUUID(), c.variant(), c.slot())
            : new KcardWearSyncS2C.Entry(player.getUUID(), null, (byte) 0);
        KcardWearSyncS2C payload = new KcardWearSyncS2C(false, List.of(entry));
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            ServerPlayNetworking.send(p, payload);
        }
    }

    private static void sendToOthers(MinecraftServer server, ServerPlayer except, KcardWearSyncS2C payload) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p != except) ServerPlayNetworking.send(p, payload);
        }
    }
}
