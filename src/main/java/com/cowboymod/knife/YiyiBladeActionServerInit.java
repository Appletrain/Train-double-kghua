package com.cowboymod.knife;

import com.cowboymod.CowboyMod;
import com.cowboymod.knife.net.YiyiBladeActionSyncS2C;
import com.cowboymod.knife.net.YiyiBladeActionToggleC2S;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 一一刃动作开关的服务端接线（3.4.88）。
 *
 * <ul>
 *   <li>登录时把全量快照推给<b>新玩家</b>（他才看得到别人开没开）；</li>
 *   <li>登录时也把新玩家的默认状态（开）推给<b>已有的所有人</b>——快照里没有他 = 开，
 *       但老客户端只有收到新快照才会清掉「他之前关过」的残留（如果他重进）；</li>
 *   <li>任何人改开关 → 广播全量快照（人数很少，包体只有关闭者的 UUID）；</li>
 *   <li>开关按玩家（UUID）持久化，换世界 / 重进都保留。</li>
 * </ul>
 */
public final class YiyiBladeActionServerInit {

    private YiyiBladeActionServerInit() {}

    public static void register() {
        PayloadTypeRegistry.playC2S().register(
                YiyiBladeActionToggleC2S.TYPE, YiyiBladeActionToggleC2S.CODEC);
        PayloadTypeRegistry.playS2C().register(
                YiyiBladeActionSyncS2C.TYPE, YiyiBladeActionSyncS2C.CODEC);

        ServerPlayNetworking.registerGlobalReceiver(YiyiBladeActionToggleC2S.TYPE,
                (payload, context) -> context.server().execute(
                        () -> apply(context.player(), payload.enabled())));

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            ServerPlayNetworking.send(player, snapshot());
            broadcast(server);
        });
    }

    /** 改开关并广播；返回改完之后的值。 */
    public static boolean apply(ServerPlayer player, boolean enabled) {
        YiyiBladeActionStore.setEnabled(player.getUUID(), enabled);
        broadcast(player.server);
        feedback(player, "§6一一刃动作§7：§f" + (enabled ? "开" : "关")
                + "§7（" + (enabled ? "第三人称外放作者动作" : "第三人称显示上游动作") + "）");
        return enabled;
    }

    /** 切一下（给 {@code /cowboy bladeaction toggle} 用）。 */
    public static boolean toggle(ServerPlayer player) {
        return apply(player, !YiyiBladeActionStore.isEnabled(player.getUUID()));
    }

    private static YiyiBladeActionSyncS2C snapshot() {
        return new YiyiBladeActionSyncS2C(YiyiBladeActionStore.snapshot());
    }

    private static void broadcast(MinecraftServer server) {
        YiyiBladeActionSyncS2C packet = snapshot();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            ServerPlayNetworking.send(p, packet);
        }
    }

    private static void feedback(ServerPlayer player, String text) {
        player.displayClientMessage(Component.literal(text), true);
        CowboyMod.LOGGER.debug("[yiyi_blade] {}", text);
    }
}
