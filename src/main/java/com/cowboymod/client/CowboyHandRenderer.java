package com.cowboymod.client;

import com.cowboymod.grenade.client.YuebingThirdPerson;
import com.cowboymod.kcard.KcardItem;
import com.cowboymod.kcard.client.KcardClient;
import com.cowboymod.kcard.client.KcardItemRenderHook;
import com.cowboymod.knife.client.Clip;
import com.cowboymod.knife.client.KgRevolverThirdPerson;
import com.cowboymod.knife.client.KgSwordThirdPerson;
import com.cowboymod.knife.client.NewYearRevolverThirdPerson;
import com.cowboymod.knife.client.ViewmodelRegistry;
import com.cowboymod.knife.client.ViewmodelSkin;
import com.cowboymod.knife.client.YiyiBladeThirdPerson;
import com.cowboymod.knife.client.YiyiFirstPersonCompat;
import com.cowboymod.knife.client.YiyiHolyBladeThirdPerson;
import com.cowboymod.knife.client.YiyiKnifeRenderer;
import com.cowboymod.warden.WardenArmForm;
import com.habitrain.lottery.api.skin.client.CustomSkinRenderPipeline;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import io.wifi.starrailexpress.contract.client.PlayerPoseRenderRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Quaternionf;

final class CowboyHandRenderer {
    private CowboyHandRenderer() {}
    private static final Quaternionf SWING = new Quaternionf();

    static void register() {
        PlayerPoseRenderRegistry.BEFORE_HANDS.register(CowboyHandRenderer::render);
        CustomSkinRenderPipeline.HAND.register((player, partial, pitch, hand, swing, stack, equip, poses, buffers, light) -> {
            if (WardenArmForm.isSpecialStack(stack)) return true;
            if (hand != InteractionHand.MAIN_HAND || !player.isAlive()) return false;
            var skin = ViewmodelRegistry.forPlayer(player);
            if (skin == null) return false;
            var clip = skin.clip(player, partial);
            return clip != null && !NpcModelData.get(clip.model()).isEmpty();
        });
        CustomSkinRenderPipeline.ITEM.register((renderer, stack, context, left, poses, buffers, light, overlay, model) -> {
            if (!(stack.getItem() instanceof KcardItem)) return false;
            try {
                return KcardItemRenderHook.render(stack, context, left, poses, buffers, light, overlay, model);
            } catch (Throwable failure) {
                KcardClient.reportRenderFailure(failure);
                return false;
            }
        });
        PlayerPoseRenderRegistry.HELD_ITEM.register((model, entity, stack, context, arm, poses, buffers, light) -> {
            if (WardenArmForm.isSpecialStack(stack)) return true;
            if (!(entity instanceof AbstractClientPlayer player)) return false;
            boolean hidden = YiyiFirstPersonCompat.hidesLocalBody(player);
            if (hidden && ViewmodelRegistry.owns(stack) && arm == player.getMainArm()) return true;
            if (context != ItemDisplayContext.THIRD_PERSON_RIGHT_HAND || arm != HumanoidArm.RIGHT) return false;
            if (!hidden && (KgRevolverThirdPerson.renderGun(model, player, stack, poses, buffers, light)
                    || NewYearRevolverThirdPerson.renderGun(model, player, stack, poses, buffers, light)
                    || KgSwordThirdPerson.renderSword(model, player, stack, poses, buffers, light)
                    || YiyiBladeThirdPerson.renderBlade(model, player, stack, poses, buffers, light)
                    || YiyiHolyBladeThirdPerson.renderBlade(model, player, stack, poses, buffers, light))) return true;
            return YuebingThirdPerson.renderHeld(model, player, stack, poses, buffers, light);
        });
        PlayerPoseRenderRegistry.AFTER_HELD_ITEMS.register((model, entity, poses, buffers, light) -> {
            if (entity instanceof AbstractClientPlayer player) {
                YuebingThirdPerson.renderEmptyHand(model, player, poses, buffers, light);
            }
        });
    }

    // Draw the whole custom model before any individual arm can be suppressed by a first-person body mod.
    private static void render(float partialTick, PoseStack poseStack, MultiBufferSource.BufferSource bufferSource,
                               LocalPlayer player, int light) {
        if (!player.isAlive()) return;
        ViewmodelSkin skin = ViewmodelRegistry.forPlayer(player);
        if (skin == null) return;   // 原版物品 → 原版照旧
        Clip clip = skin.clip(player, partialTick);
        if (clip == null) return;   // 不是本地玩家 / 正在开镜 → 原版照旧

        NpcModelData.Model model = NpcModelData.get(clip.model());
        if (model.isEmpty()) return;   // 资源缺失：回落原版，不吞掉手部

        poseStack.pushPose();
        try {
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
        } finally {
            poseStack.popPose();
        }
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
