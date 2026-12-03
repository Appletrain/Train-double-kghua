package com.cowboymod.kcard.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;

/**
 * 第一人称「弹性滞后」手感：卡片相对视线轻微滞后（指数平滑相机角度，把残差角施加到 pose）。
 *
 * <p>静止时平滑值收敛 → 残差归零 → 卡片自动回正；转头/走动时全息扫光随 uView 自然滑动。
 * 只在第一人称手持上下文生效（{@code ItemDisplayContext.firstPerson()}）。
 */
public final class KcardFirstPersonLag {
    private KcardFirstPersonLag() {}

    /** 滞后时间常数倒数（1/s）：越大越跟手。 */
    private static final float SMOOTH_RATE = 9.0f;
    /** 残差角 → pose 角的施加比例与钳制（度）。 */
    private static final float LAG_APPLY = 0.5f;
    private static final float LAG_CLAMP = 10.0f;

    private static float smoothYaw;
    private static float smoothPitch;
    private static boolean seeded;
    private static long lastNs;

    public static void apply(PoseStack pose) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        float yaw = mc.player.getYRot();
        float pitch = mc.player.getXRot();
        long now = System.nanoTime();
        if (!seeded) {
            smoothYaw = yaw;
            smoothPitch = pitch;
            seeded = true;
            lastNs = now;
        }
        float dt = Mth.clamp((now - lastNs) / 1.0e9f, 0f, 0.1f);
        lastNs = now;

        float k = 1.0f - (float) Math.exp(-dt * SMOOTH_RATE);
        smoothYaw += Mth.wrapDegrees(yaw - smoothYaw) * k;
        smoothPitch += (pitch - smoothPitch) * k;

        float dYaw = Mth.clamp(Mth.wrapDegrees(smoothYaw - yaw), -LAG_CLAMP, LAG_CLAMP);
        float dPitch = Mth.clamp(smoothPitch - pitch, -LAG_CLAMP, LAG_CLAMP);
        // 残差角施加方向：卡片保留「上一瞬间的朝向」→ 相对当前视线反向偏转。
        pose.mulPose(Axis.YP.rotationDegrees(-dYaw * LAG_APPLY));
        pose.mulPose(Axis.XP.rotationDegrees(-dPitch * LAG_APPLY));
    }
}
