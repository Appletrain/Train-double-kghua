package com.cowboymod.mixin.client;

import com.cowboymod.modifier.CowboyModifiers;
import com.cowboymod.modifier.ModifierUtil;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 巨化：纯视觉放大一个身体部位，不动 {@code generic.scale} / 碰撞箱 / 视高。
 *
 * <p>部位按 {@code floorMod(uuid.hashCode(), 5)} 固定：头 / 左臂 / 右臂 / 左腿 / 右腿，
 * 同一玩家每局部位不变，所以客户端零同步。
 *
 * <p><b>口径（用户 2026-11-14 修正）</b>：
 * <ul>
 *   <li>头：整体等比放大 {@link #HEAD_SCALE}（x/y/z 同倍）。</li>
 *   <li>手臂 / 腿：只把<b>轮廓加粗</b> {@link #LIMB_THICKNESS_SCALE} —— 手臂和腿的立方体沿
 *       y 轴（长度方向）延伸，所以 x/z 两轴放大、y 轴保持 1，手长腿长完全不变。</li>
 * </ul>
 *
 * <p><b>为什么挂在 TAIL</b>：{@code PlayerModel#setupAnim} 末尾会把袖子/裤腿/夹克/帽子
 * 从对应主部件 {@code copyFrom} 一遍（缩放也会被复制），在 TAIL 之前设的值会被覆盖。
 * 在 TAIL 先全部复位再设目标值，可以同时解决三件事：原版覆盖、换部位、修饰符中途被清
 * （小脑惩罚）后不会留下永久放大的部件。
 *
 * <p><b>第二层为什么不跟着设</b>：帽子/袖子/裤腿/夹克在主部件下是子节点，渲染时自动继承
 * 父节点缩放；若自己也设成同样倍数会变成平方。所以主部件设目标值、对应子部件显式回 1。
 *
 * <p>盔甲由 {@code HumanoidArmorLayer} 的 {@code copyPropertiesTo} 跟随（同一个 {@code copyFrom}）。
 * 手持物会随手臂缩放一起变粗（{@code translateAndRotate} 带 scale），用户已确认纯视觉即可，
 * 实机若觉得别扭再给物品层加反向缩放。
 */
@Mixin(PlayerModel.class)
public abstract class GiantPlayerModelMixin {

    /** 头：整体等比放大（用户 2026-11-14 单独定 1.5）。 */
    private static final float HEAD_SCALE = 1.5F;

    /** 手臂 / 腿：只放大横截面（x/z），长度方向（y）不变（用户 2026-11-14 统一 1.5）。 */
    private static final float LIMB_THICKNESS_SCALE = 1.5F;

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void cowboy$giantBodyPart(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                      float ageInTicks, float netHeadYaw, float headPitch,
                                      CallbackInfo ci) {
        PlayerModel<?> self = (PlayerModel<?>) (Object) this;
        resetScale(self);
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (!ModifierUtil.has(player, CowboyModifiers.GIGANTISM)) return;

        switch (Math.floorMod(player.getUUID().hashCode(), 5)) {
            case 0 -> {
                scaleHead(self.head);
                resetScale(self.hat);
            }
            case 1 -> {
                thicken(self.leftArm);
                resetScale(self.leftSleeve);
            }
            case 2 -> {
                thicken(self.rightArm);
                resetScale(self.rightSleeve);
            }
            case 3 -> {
                thicken(self.leftLeg);
                resetScale(self.leftPants);
            }
            default -> {
                thicken(self.rightLeg);
                resetScale(self.rightPants);
            }
        }
    }

    private static void resetScale(PlayerModel<?> model) {
        resetScale(model.head);
        resetScale(model.hat);
        resetScale(model.body);
        resetScale(model.jacket);
        resetScale(model.rightArm);
        resetScale(model.rightSleeve);
        resetScale(model.leftArm);
        resetScale(model.leftSleeve);
        resetScale(model.rightLeg);
        resetScale(model.rightPants);
        resetScale(model.leftLeg);
        resetScale(model.leftPants);
    }

    private static void resetScale(ModelPart part) {
        if (part == null) return;
        part.xScale = 1.0F;
        part.yScale = 1.0F;
        part.zScale = 1.0F;
    }

    /** 头：三轴等比放大。 */
    private static void scaleHead(ModelPart part) {
        if (part == null) return;
        part.xScale = HEAD_SCALE;
        part.yScale = HEAD_SCALE;
        part.zScale = HEAD_SCALE;
    }

    /** 手臂 / 腿：只放大轮廓（x/z），长度方向 y 保持 1。 */
    private static void thicken(ModelPart part) {
        if (part == null) return;
        part.xScale = LIMB_THICKNESS_SCALE;
        part.yScale = 1.0F;
        part.zScale = LIMB_THICKNESS_SCALE;
    }
}
