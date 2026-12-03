package com.cowboymod.mixin.client;

import com.cowboymod.knife.client.Clip;
import com.cowboymod.knife.client.ViewmodelRegistry;
import com.cowboymod.knife.client.ViewmodelSkin;
import com.cowboymod.knife.client.YiyiKnifeRenderer;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第一人称：主手是「自定义手持皮肤」（一一刃 / 一一圣刃）时，画作者的整套模型。
 *
 * <p><b>为什么挂在 {@code renderHandsWithItems} 而不是 {@code renderArmWithItem}</b>：
 * 装了 FirstPersonModel 且 {@code vanillaHandsMode = "OFF"} 时，FPM 会在
 * {@code renderArmWithItem} 的 HEAD 直接取消整个方法——挂在那里的注入<b>根本不会跑</b>。
 * {@code renderHandsWithItems} 是它的上一层（{@code GameRenderer.renderItemInHand} 调它），
 * FPM 不碰，无论开不开 FPM 都一定执行。
 *
 * <p>这里只负责「画我们的」（手臂 + 武器 + 逐帧贴片整套，按作者的玩家空间摆，
 * 手臂用玩家自己的皮肤）；原版那条路留给 {@link YiyiKnifeArmMixin} 取消，避免重叠。
 *
 * <p>原版在进入两只手之前会先做视角晃动（{@code xBob/yBob}），我们既然抢在它前面画，
 * 就得把这两行照抄一遍，否则跑动时武器不会跟着晃。
 *
 * <p>3.4.72 起皮肤判定、时段、逐帧贴图、挥击叠加全部问 {@link ViewmodelSkin}，
 * 本类不再认识任何具体皮肤 id。
 */
@Mixin(ItemInHandRenderer.class)
public abstract class YiyiKnifeHandsMixin {

    private static final Quaternionf SWING = new Quaternionf();

    @Inject(method = "renderHandsWithItems", at = @At("HEAD"))
    private void cowboy$yiyiKnifeViewmodel(float partialTick, PoseStack poseStack,
                                           MultiBufferSource.BufferSource bufferSource,
                                           LocalPlayer player, int light, CallbackInfo ci) {
        if (!player.isAlive()) return;
        ViewmodelSkin skin = ViewmodelRegistry.forPlayer(player);
        if (skin == null) return;   // 原版物品 → 原版照旧
        Clip clip = skin.clip(player, partialTick);
        if (clip == null) return;   // 不是本地玩家 / 正在开镜 → 原版照旧

        NpcModelData.Model model = NpcModelData.get(clip.model());
        if (model.isEmpty()) return;   // 资源缺失：回落原版，不吞掉手部

        poseStack.pushPose();
        // 与 ItemInHandRenderer.renderHandsWithItems 里的两行完全一致
        float xBob = Mth.lerp(partialTick, player.xBobO, player.xBob);
        float yBob = Mth.lerp(partialTick, player.yBobO, player.yBob);
        poseStack.mulPose(Axis.XP.rotationDegrees((player.getViewXRot(partialTick) - xBob) * 0.1F));
        poseStack.mulPose(Axis.YP.rotationDegrees((player.getViewYRot(partialTick) - yBob) * 0.1F));

        // 原版挥击叠加：动画本身已经含挥击的皮肤（一一圣刃）返回 null，避免幅度翻倍
        float[] pivot = skin.extraSwingPivot();
        float swing = player.getAttackAnim(partialTick);
        if (pivot != null && swing > 0.0F) {
            applySwing(poseStack, swing, pivot);
        }

        // 第一人称整具模型的恒定平移（默认 null = 作者原位；目前没有皮肤使用）
        float[] offset = skin.firstPersonOffset();
        if (offset != null) {
            poseStack.translate(offset[0], offset[1], offset[2]);
        }
        // 皮肤自定义的第一人称摆位（默认无；玥饼「手持」段的抬臂旋转走这里）
        skin.firstPersonTransform(poseStack, clip);
        YiyiKnifeRenderer.render(poseStack, bufferSource, model, clip, skin.animatedTextures(),
                worldSeconds(partialTick), light, YiyiKnifeRenderer.overlay(), player,
                skin.muzzleFx(clip));
        poseStack.popPose();
    }

    /**
     * 逐帧贴图的时钟（秒，全局）。用 double 算：{@code gameTime} 是 long，
     * 长时间游玩后 float 会把 {@code partialTick} 直接吃掉，逐帧贴图会一顿一顿的。
     */
    private static double worldSeconds(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return 0.0;
        return (mc.level.getGameTime() + (double) partialTick) / 20.0;
    }

    /**
     * 挥击（攻击）时的附加位移：原版第一人称物品的下劈手感，绕手附近的支点转，
     * 幅度刻意压小——手上的动画仍以作者的关键帧为主。
     *
     * @param pivot 支点（相机空间，格）= 作者模型里那只手的实际位置，由皮肤声明
     */
    private static void applySwing(PoseStack poseStack, float swingProgress, float[] pivot) {
        float px = pivot[0];
        float py = pivot[1];
        float pz = pivot[2];
        float s1 = Mth.sin(Mth.sqrt(swingProgress) * (float) Math.PI);
        float s2 = Mth.sin(Mth.sqrt(swingProgress) * ((float) Math.PI * 2F));
        float s3 = Mth.sin(swingProgress * (float) Math.PI);
        poseStack.translate(px, py, pz);
        SWING.rotationYXZ(0.24F * s2, -0.62F * s1, 0.0F);
        poseStack.mulPose(SWING);
        poseStack.translate(-px, -py, -pz);
        poseStack.translate(0.0F, 0.05F * s2, -0.10F * s3);
    }
}
