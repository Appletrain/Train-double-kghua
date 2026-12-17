package com.cowboymod.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.network.DuelExamOpenC2S;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;

import java.lang.reflect.Field;

/**
 * 客户端识别「强制试题」界面并通知服务端（替代 DuelExamTrackerMixin）。
 *
 * <p>SRE 的 ProblemScreenOpenC2SPacket 频道已经由 SRE 注册了全局 receiver，Fabric 不允许
 * 重复注册同一频道；改为在原版 Screen 初始化事件里识别 {@code MathSolverScreen} 实例，
 * 读取其 forced 字段（仅客户端判定，用于还原原 Mixin 的发卷时点镜像）。</p>
 */
public final class DuelExamClientBridge {

    private static final String MATH_SCREEN_CLASS = "org.agmas.noellesroles.client.screen.MathSolverScreen";
    private static Field forcedField;
    private static boolean reflectTried;

    private DuelExamClientBridge() {}

    public static void register() {
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (screen == null || !MATH_SCREEN_CLASS.equals(screen.getClass().getName())) return;
            if (isForced(screen)) {
                client.execute(() -> ClientPlayNetworking.send(new DuelExamOpenC2S()));
            }
        });
    }

    private static boolean isForced(Object screen) {
        try {
            if (!reflectTried) {
                reflectTried = true;
                Field field = Class.forName(MATH_SCREEN_CLASS).getDeclaredField("forced");
                field.setAccessible(true);
                forcedField = field;
            }
            return forcedField != null && forcedField.getBoolean(screen);
        } catch (Throwable t) {
            CowboyMod.LOGGER.warn("[duel] 无法读取 MathSolverScreen.forced，决斗做题暂停镜像不可用", t);
            return false;
        }
    }
}
