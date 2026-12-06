package com.cowboymod.knife.client;

import com.cowboymod.knife.net.YiyiBladeActionSyncS2C;
import com.cowboymod.knife.net.YiyiBladeActionToggleC2S;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.AbstractClientPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一一刃「动作开 / 动作关」客户端缓存（3.4.88）。
 *
 * <p>用户口径（2026-11-11 第五条）：「一一刃单独设置一个按钮，跟枪那边的按钮一样，只不过这个
 * 按钮名为动作开或动作关，开启状态下动作以第三人称外放，关闭情况下别人视角也就是第三人称还是
 * 现在这版的上游动作，只有一一刃加这个开关。」
 *
 * <p>开关是<b>按玩家</b>的（不是按物品栈）：服务端 {@code YiyiBladeActionStore} 持久化，
 * 登录时全量同步到所有客户端；客户端只保存「谁关掉了」这一个集合。
 * 默认<b>开</b>——没收到包 / 新玩家 / 别人看不出差别时都是外放动作。
 */
public final class YiyiBladeActionClient {

    /** UUID → 是否开启；只保存收到的完整快照里的条目（缺省 = 开）。 */
    private static final Map<UUID, Boolean> STATES = new ConcurrentHashMap<>();

    private YiyiBladeActionClient() {}

    public static void register() {
        ClientPlayNetworking.registerGlobalReceiver(YiyiBladeActionSyncS2C.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    STATES.clear();
                    STATES.putAll(payload.states());
                }));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> STATES.clear());
    }

    /** 这个玩家的一一刃第三人称动作是否外放。 */
    public static boolean enabled(AbstractClientPlayer player) {
        if (player == null) return true;
        return STATES.getOrDefault(player.getUUID(), Boolean.TRUE);
    }

    /** 本地玩家当前设置（按钮文案 / 指令反馈）。 */
    public static boolean localEnabled() {
        Minecraft mc = Minecraft.getInstance();
        return mc.player == null || enabled(mc.player);
    }

    /** 按钮 / 指令 → 服务端。 */
    public static void sendToggle(boolean enabled) {
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        if (connection == null) return;
        ClientPlayNetworking.send(new YiyiBladeActionToggleC2S(enabled));
    }

    /** 服务端全量快照的只读视图（调试用）。 */
    public static Map<UUID, Boolean> snapshot() {
        return new HashMap<>(STATES);
    }
}
