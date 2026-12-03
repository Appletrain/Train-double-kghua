package com.cowboymod.mixin.client;

import com.cowboymod.knife.client.KgRevolverThirdPerson;
import com.cowboymod.knife.client.ViewmodelRegistry;
import com.cowboymod.knife.client.YiyiFirstPersonCompat;
import com.cowboymod.warden.WardenArmForm;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第三人称：特殊形态的手臂不再画在手上（3.4.29）。
 *
 * <p>原版 {@code ItemInHandLayer} 对主手/副手各调用一次
 * {@code renderArmWithItem(...)}；特殊形态的手臂由
 * {@code WardenFistRenderer} 画成玩家旁边的悬浮拳，这里只取消「手里的那一份」。
 * 另一只手的物品不受影响（每次调用各自判断）。
 *
 * <p>判定只读物品栈上的 {@code western_cowboy:arm_special} 数据组件——服务端写入、
 * 随物品栈同步，所以别人客户端看到的形态与本人一致。
 */
@Mixin(ItemInHandLayer.class)
public abstract class ItemInHandLayerMixin {

    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void warden$hideSpecialArmInHand(LivingEntity entity, ItemStack stack,
                                             ItemDisplayContext displayContext, HumanoidArm arm,
                                             PoseStack poseStack, MultiBufferSource buffer,
                                             int packedLight, CallbackInfo ci) {
        if (WardenArmForm.isSpecialStack(stack)) {
            ci.cancel();
        }
    }

    /**
     * 第一人称 + FirstPersonModel：身体模型手里那张<b>平面物品贴图</b>也要藏掉（3.4.68）。
     *
     * <p>FPM 画本地玩家身体时，{@code ItemInHandLayer} 会在身体手上画上游的平面物品模型。
     * 我们已经在 {@code renderHandsWithItems} 里画了 3D 模型，两者并存就是「纸 + 模型」。
     * 只取消主手那一份（副手物品照旧）。3.4.72 起判定走 {@link ViewmodelRegistry}，
     * 一一刃 / 一一圣刃同样生效。
     */
    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void cowboy$hideYiyiKnifeOnBody(LivingEntity entity, ItemStack stack,
                                            ItemDisplayContext displayContext, HumanoidArm arm,
                                            PoseStack poseStack, MultiBufferSource buffer,
                                            int packedLight, CallbackInfo ci) {
        if (!(entity instanceof Player player)) return;
        if (!ViewmodelRegistry.owns(stack)) return;
        if (arm != player.getMainArm()) return;
        if (YiyiFirstPersonCompat.hidesLocalBody(player)) {
            ci.cancel();
        }
    }

    /**
     * 第三人称：主手是 kg 左轮时，取消原版的静态物品模型，改画作者骨架里的枪（3.4.80）。
     *
     * <p>枪挂在右臂下、由 {@link KgRevolverArmMixin} 摆好手臂，再由
     * {@code translateToHand} 把整把枪带过去 —— 手臂和枪联动。
     * 只接管 {@code THIRD_PERSON_RIGHT_HAND} 且是<b>主手</b>的那一份；
     * 副手 / 左手玩家 / 资源缺失时 {@code renderGun} 返回 false，原版照旧（兜底）。
     */
    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void cowboy$kgRevolverThirdPerson(LivingEntity entity, ItemStack stack,
                                              ItemDisplayContext displayContext, HumanoidArm arm,
                                              PoseStack poseStack, MultiBufferSource buffer,
                                              int packedLight, CallbackInfo ci) {
        if (displayContext != ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) return;
        if (arm != HumanoidArm.RIGHT) return;
        if (!(entity instanceof AbstractClientPlayer player)) return;
        // FPM 第一人称画身体时也用 THIRD_PERSON_* 上下文：那时走「藏」的那条路，
        // 由 renderHandsWithItems 里的视图模型负责，这里绝不能重复画一把。
        if (YiyiFirstPersonCompat.hidesLocalBody(player)) return;
        if (KgRevolverThirdPerson.renderGun(parentModel(), player, stack,
                poseStack, buffer, packedLight)) {
            ci.cancel();
        }
    }

    /**
     * 第三人称：主手是 K护手剑 时，取消原版的静态物品模型，改画作者骨架里的剑（3.4.86）。
     *
     * <p>与 kg 左轮同一条路：{@code KgSwordArmMixin} 先摆好手臂，
     * {@code translateToHand} 再把剑带过去 —— 手臂和剑联动。
     * 只接管 {@code THIRD_PERSON_RIGHT_HAND} 且是<b>主手</b>的那一份；
     * 副手 / 左手玩家 / 资源缺失时 {@code renderSword} 返回 false，原版照旧（兜底）。
     */
    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void cowboy$kgSwordThirdPerson(LivingEntity entity, ItemStack stack,
                                           ItemDisplayContext displayContext, HumanoidArm arm,
                                           PoseStack poseStack, MultiBufferSource buffer,
                                           int packedLight, CallbackInfo ci) {
        if (displayContext != ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) return;
        if (arm != HumanoidArm.RIGHT) return;
        if (!(entity instanceof AbstractClientPlayer player)) return;
        // FPM 第一人称画身体时也用 THIRD_PERSON_* 上下文：那时走「藏」的那条路，
        // 由 renderHandsWithItems 里的视图模型负责，这里绝不能重复画一把。
        if (YiyiFirstPersonCompat.hidesLocalBody(player)) return;
        if (com.cowboymod.knife.client.KgSwordThirdPerson.renderSword(parentModel(), player, stack,
                poseStack, buffer, packedLight)) {
            ci.cancel();
        }
    }

    /**
     * 第三人称：主手是一一刃时，取消原版的静态物品模型，改画作者骨架里的刀（3.4.88）。
     *
     * <p>与 K护手剑同一条路：{@code YiyiBladeArmMixin} 先摆好右臂（左手不动），
     * {@code translateToHand} 再把刀带过去。一一刃独有的「动作开/关」关闭时
     * {@code renderBlade} 返回 false，原版静态 {@code _in_hand} 模型 + 上游持刀姿势照旧。
     */
    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void cowboy$yiyiBladeThirdPerson(LivingEntity entity, ItemStack stack,
                                             ItemDisplayContext displayContext, HumanoidArm arm,
                                             PoseStack poseStack, MultiBufferSource buffer,
                                             int packedLight, CallbackInfo ci) {
        if (displayContext != ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) return;
        if (arm != HumanoidArm.RIGHT) return;
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (YiyiFirstPersonCompat.hidesLocalBody(player)) return;
        if (com.cowboymod.knife.client.YiyiBladeThirdPerson.renderBlade(parentModel(), player, stack,
                poseStack, buffer, packedLight)) {
            ci.cancel();
        }
    }

    /**
     * 第三人称：主手是一一圣刃时，取消原版的静态物品模型，改画作者骨架里的球棒（3.4.88）。
     *
     * <p>一一圣刃是双手握棒，{@code YiyiHolyBladeArmMixin} 两条手臂都绑；无动作开关。
     */
    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void cowboy$yiyiHolyBladeThirdPerson(LivingEntity entity, ItemStack stack,
                                                 ItemDisplayContext displayContext, HumanoidArm arm,
                                                 PoseStack poseStack, MultiBufferSource buffer,
                                                 int packedLight, CallbackInfo ci) {
        if (displayContext != ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) return;
        if (arm != HumanoidArm.RIGHT) return;
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (YiyiFirstPersonCompat.hidesLocalBody(player)) return;
        if (com.cowboymod.knife.client.YiyiHolyBladeThirdPerson.renderBlade(parentModel(), player,
                stack, poseStack, buffer, packedLight)) {
            ci.cancel();
        }
    }

    /**
     * 第三人称：主手是玥饼手雷时，取消原版的静态物品模型，改画作者骨架里的月饼子树（3.4.89）。
     *
     * <p>与 kg 左轮 / K剑 / 一一刃 同一条路：{@code YuebingArmMixin} 先摆好右臂，
     * {@code translateToHand} 再把月饼带过去 —— 手臂和手雷联动、同一段 clip 同一时刻。
     * 左手玩家 / 资源缺失时 {@code renderHeld} 返回 false，原版静态模型照旧（兜底）。
     */
    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void cowboy$yuebingThirdPerson(LivingEntity entity, ItemStack stack,
                                           ItemDisplayContext displayContext, HumanoidArm arm,
                                           PoseStack poseStack, MultiBufferSource buffer,
                                           int packedLight, CallbackInfo ci) {
        if (displayContext != ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) return;
        if (arm != HumanoidArm.RIGHT) return;
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (com.cowboymod.grenade.client.YuebingThirdPerson.renderHeld(parentModel(), player, stack,
                poseStack, buffer, packedLight)) {
            ci.cancel();
        }
    }

    /**
     * 第三人称：玥饼手雷「扔出」段补画（3.4.89）。
     *
     * <p>上游 {@code GrenadeItem.onStoppedUsing} 造完投掷物立刻 {@code ItemStack.shrink(...)}，
     * 松手当帧主手就空了 —— 原版 {@code renderArmWithItem} 根本不会被调用，0.5s 的扔出动画
     * 会整段消失。所以在 {@code render} 末尾补一次「空手 + 仍在扔出窗口」的分支。
     *
     * <p>★ {@code method} 必须写全描述符：{@code ItemInHandLayer} 里有两个 {@code render}
     * （泛型擦除出来的桥方法 {@code (…Entity…)V} + 真身 {@code (…LivingEntity…)V}），
     * 只写名字会解析不到。
     */
    @Inject(
            method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/LivingEntity;FFFFFF)V",
            at = @At("TAIL"))
    private void cowboy$yuebingThrowEmptyHand(PoseStack poseStack, MultiBufferSource buffer,
                                              int packedLight, LivingEntity entity,
                                              float limbSwing, float limbSwingAmount,
                                              float partialTick, float ageInTicks,
                                              float netHeadYaw, float headPitch, CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayer player)) return;
        com.cowboymod.grenade.client.YuebingThirdPerson.renderEmptyHand(parentModel(), player,
                poseStack, buffer, packedLight);
    }

    /**
     * {@code getParentModel()} 是<b>父类</b> {@code RenderLayer} 上的 public 方法，
     * 不在 {@code ItemInHandLayer} 自己身上 —— 用 {@code @Shadow} 会在启动时炸：
     * 「@Shadow method method_17165 … was not located in the target class class_989. No refMap loaded.」
     * （3.4.80 首次实机崩溃的原因）。所以直接强转父类调用。
     */
    private EntityModel<?> parentModel() {
        return ((RenderLayer<?, ?>) (Object) this).getParentModel();
    }
}
