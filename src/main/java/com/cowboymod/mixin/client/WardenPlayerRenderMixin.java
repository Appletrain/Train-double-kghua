package com.cowboymod.mixin.client;

import com.cowboymod.warden.client.WardenAnimClient;
import com.cowboymod.warden.client.WardenAnimRenderer;
import com.cowboymod.warden.client.WardenClient;
import com.cowboymod.warden.client.WardenFistRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 玩家渲染补丁（3.3.4；3.4.21 起出场玩家整段 renderer 直接取消）。
 *
 * <ol>
 *   <li><b>出场整段不画任何原版玩家内容</b>（3.4.21 用户实机反馈：隐身了仍能在原地看到玩家）：
 *       {@code LivingEntityRenderer.render} HEAD 注入，出场的玩家直接在这里画烘焙模型并
 *       {@code ci.cancel()}——原版身体、图层（盔甲/披风/手持物/手臂/K卡）、名字牌、
 *       拴绳等全部不再执行。比只改 {@code isInvisible}/{@code isInvisibleTo} 更彻底，
 *       不依赖原版内部各分支对隐身的判断。</li>
 *   <li><b>图层拦截</b>：{@code LivingEntityRenderer.render} 的 layer 循环只看
 *       {@code !entity.isSpectator()}（全方法唯一一处），{@code isBodyVisible()==false}
 *       并不会跳过图层——这正是「监守者视角仍能看到其他玩家手持物品/盔甲」的根因。
 *       Redirect 让隐藏玩家在该判断处表现为旁观者，一次跳过全部图层。
 *       出场玩家走 HEAD 取消，根本到不了这里。</li>
 *   <li><b>出场模型</b>：HEAD 时 PoseStack 已由 EntityRenderDispatcher 平移到实体
 *       插值脚底；直接以 y-up、脚底 y=0 的烘焙模型绘制。</li>
 * </ol>
 *
 * 本 mixin 只影响本地客户端；其他玩家客户端的 wardenView=false，互不干扰。
 */
@Mixin(LivingEntityRenderer.class)
public abstract class WardenPlayerRenderMixin {

    /**
     * 出场玩家：整个原版 renderer 直接取消，只画烘焙模型。
     * 放在 HEAD 而不是 RETURN——RETURN 之前原版仍会跑完 body/layer/名字牌，
     * 任何一处漏判都会留下「站在原地的一个玩家」。
     */
    @Inject(
            method = "render(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"),
            cancellable = true)
    private void warden$renderEmergeOnly(LivingEntity entity, float entityYaw, float partialTick,
                                         PoseStack poseStack, MultiBufferSource bufferSource,
                                         int packedLight, CallbackInfo ci) {
        if (entity instanceof AbstractClientPlayer player && WardenAnimClient.isEmerging(player)) {
            WardenAnimRenderer.render(player, partialTick, poseStack, bufferSource, packedLight);
            ci.cancel();
            return;
        }
        // 3.4.29 手臂特殊形态：悬浮拳画在玩家旁边（原版身体照常画，不取消）。
        // HEAD 时 PoseStack 已在实体脚底，渲染器内部按 bodyYaw 转体。
        if (entity instanceof AbstractClientPlayer player) {
            WardenFistRenderer.render(player, partialTick, poseStack, bufferSource, packedLight);
        }
    }

    @Redirect(
            method = "render(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;isSpectator()Z"))
    private boolean warden$skipAllLayers(LivingEntity entity) {
        if (entity instanceof AbstractClientPlayer player
                && (WardenClient.isHiddenPlayer(player) || WardenAnimClient.isEmerging(player))) {
            return true;
        }
        return entity.isSpectator();
    }
}
