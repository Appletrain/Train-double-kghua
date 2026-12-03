package com.cowboymod.mixin.client;

import com.cowboymod.grenade.YuebingGrenade;
import com.cowboymod.grenade.client.YuebingAnimClient;
import com.kghua.npcai.client.renderer.NpcModelRenderer;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ThrownItemRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 飞行中的玥饼手雷改用烘焙的「空中飞行」模型（3.4.54）。
 *
 * <p>物理/抛物线/碰撞/伤害完全不动——只在渲染层拦截。{@code ThrownItemRenderer} 被
 * 全服所有投掷物共用，所以判定必须严格：实体是 SRE 的 {@code GrenadeEntity}（黏性雷/
 * 定时雷是兄弟类，不是子类）**且** 实体物品栈的 habitrain 皮肤条目是 {@code grenade/yuebing}。
 *
 * <p>注入 HEAD：此时 PoseStack 已平移到实体位置、尚未应用 scale/广告牌旋转。
 * 模型整体归零到原点（烘焙时平移过），动画只有月饼自身 rot（3s 循环），
 * 所以这里只需要按实体朝向转体，再按 {@code tickCount + partialTick} 取时间。
 *
 * <p>复刻原版的前两 tick 近距隐藏：刚出手时投掷者视角离实体不足 3.5 格，
 * 不拦的话会在脸前闪一个大月饼。
 */
@Mixin(ThrownItemRenderer.class)
public abstract class YuebingThrownItemMixin {

    @Inject(
            method = "render(Lnet/minecraft/world/entity/Entity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"),
            cancellable = true)
    private void yuebing$renderFly(Entity entity, float entityYaw, float partialTick,
                                   PoseStack poseStack, MultiBufferSource bufferSource,
                                   int packedLight, CallbackInfo ci) {
        if (!YuebingGrenade.isYuebingProjectile(entity)) return;

        // 原版 ThrownItemRenderer 的 MIN_CAMERA_DISTANCE_SQUARED（12.25 = 3.5²）
        Minecraft mc = Minecraft.getInstance();
        Entity cameraEntity = mc.getCameraEntity();
        if (entity.tickCount < 2 && cameraEntity != null && cameraEntity.distanceToSqr(entity) < 12.25D) {
            return; // 交给原版自己 return（它也会在这里返回）
        }

        NpcModelData.Model model = NpcModelData.get(YuebingAnimClient.FLY);
        if (model.isEmpty() || model.length() <= 0.0) return;

        float length = (float) model.length();
        float t = ((entity.tickCount + partialTick) / 20.0F) % length;
        poseStack.pushPose();
        NpcModelRenderer.renderModel(poseStack, bufferSource, model, t, entityYaw,
                packedLight, OverlayTexture.NO_OVERLAY);
        poseStack.popPose();
        ci.cancel();
    }
}
