package com.cowboymod.kcard.client;

import com.cowboymod.kcard.KcardComponents;
import com.cowboymod.kcard.KcardVariant;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * K卡闪卡绘制钩子：在 ItemRenderer.render() 的 HEAD 里替换原版模型渲染（mixin 唯一注入点）。
 *
 * <p>本类只负责「世界路径的姿态链与降级分支」，实际绘制在 {@link KcardHoloRenderer}（与展示界面共用）：
 * 弹性滞后 → display 变换 →（GUI 槽位等比缩放）→ 居中平移 → 动态/静态二选一。
 *
 * <p>回退链：变体缺失/贴图缺失 → false（原版照画兜底模型）；动态着色器未就绪 → 静态 entityCutoutNoCull 手绘。
 */
public final class KcardItemRenderHook {
    private KcardItemRenderHook() {}

    /**
     * @return true = 已绘制完毕（调用方取消原版渲染）；false = 未绘制（走原版兜底模型）
     */
    public static boolean render(ItemStack stack, ItemDisplayContext context, boolean leftHand,
                                 PoseStack pose, MultiBufferSource buffers, int light, int overlay, BakedModel model) {
        KcardVariant v = KcardComponents.variantOf(stack);
        if (v == null) return false;
        ResourceLocation front = KcardTextures.front(v);
        if (front == null) return false;
        ResourceLocation back = KcardTextures.back(v.back());
        if (back == null) back = front;

        pose.pushPose();
        try {
            // 弹性滞后：只在第一人称手持（相机减震手感；静止自动归零）
            if (context.firstPerson()) KcardFirstPersonLag.apply(pose);
            // 复刻原版姿态序列：display 变换 →（GUI 槽位等比缩放）→ 居中平移
            model.getTransforms().getTransform(context).apply(leftHand, pose);
            if (context == ItemDisplayContext.GUI) {
                pose.scale(KcardClient.GUI_SCALE, KcardClient.GUI_SCALE, KcardClient.GUI_SCALE);
            }
            pose.translate(-0.5f, -0.5f, -0.5f);

            if (KcardClient.dynamicEnabled() && KcardClient.shader() != null) {
                // 死正自动缓摆：GUI/第一人称静止视线下也保持动态（等效网站首页 hero ±13° 摇摆）；
                // 页面/地面/展示框/第三人称由真实相机运动驱动，不加摆动。
                boolean swing = KcardClient.swingEnabled()
                    && (context == ItemDisplayContext.GUI || context.firstPerson());
                KcardHoloRenderer.drawHolo(pose, v, front, back,
                    KcardHoloRenderer.viewFromWorldPose(pose), swing, light, overlay, true); // 世界路径保留侧边条
            } else {
                KcardHoloRenderer.drawStatic(pose, buffers, front, back, light, overlay);
            }
            return true;
        } finally {
            pose.popPose();
        }
    }
}
