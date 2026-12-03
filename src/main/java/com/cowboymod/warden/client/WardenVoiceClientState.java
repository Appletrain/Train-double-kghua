package com.cowboymod.warden.client;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenPlayerComponent;
import net.minecraft.client.player.LocalPlayer;

/**
 * 监守者语音听距的客户端缓存（volatile，供 SVC 音频线程读取）。
 *
 * <p>{@code ClientReceiveSoundEvent} 在 SVC 的音频线程回调；那里不能碰组件/角色缓存等
 * 客户端主线程状态。这里由 {@link WardenClient#tick()} 每 tick 刷新一次小/大听距，
 * 音频线程只读 volatile 数值。
 */
public final class WardenVoiceClientState {
    private WardenVoiceClientState() {}

    private static volatile boolean active;
    private static volatile double smallRadius = WardenConstants.BASE_SMALL_RADIUS;
    private static volatile double largeRadius = WardenConstants.BASE_LARGE_RADIUS;

    /** 每个客户端 tick 调用（本地必须是监守者视角）。 */
    public static void update(boolean wardenView, LocalPlayer player) {
        if (!wardenView || player == null) {
            active = false;
            smallRadius = WardenConstants.BASE_SMALL_RADIUS;
            largeRadius = WardenConstants.BASE_LARGE_RADIUS;
            return;
        }
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        smallRadius = comp != null ? comp.smallRadius() : WardenConstants.BASE_SMALL_RADIUS;
        largeRadius = comp != null ? comp.largeRadius() : WardenConstants.BASE_LARGE_RADIUS;
        active = true;
    }

    public static boolean active() {
        return active;
    }

    public static double smallRadius() {
        return smallRadius;
    }

    public static double largeRadius() {
        return largeRadius;
    }
}
