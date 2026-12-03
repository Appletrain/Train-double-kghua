package com.cowboymod.warden.client;

import com.cowboymod.warden.WardenItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import com.mojang.math.Axis;

/**
 * 双手变成监守者的手（方案 §13.3）。
 *
 * <p>3.3.4 口径（用户）：<b>任一手持有监守者手臂 → 两条手臂都显示为该物品</b>，
 * 但攻击冷却仍共用 {@code WardenPlayerComponent.armAttackReadyAt} 这一份
 * （服务端单字段，左右手谁先按谁进入 CD，另一手同步被拒）。
 *
 * <ul>
 *   <li>原版 {@code ItemInHandLayer} 只画真正持有物品的那只手；本层在<b>空着的那只手</b>
 *       用同一 stack 补画一份（display context 用左手/右手对应项），观感上双手都持有。</li>
 *   <li>两侧手臂再叠幽匿色贴图（占位），手臂本身也变成监守者手臂。</li>
 * </ul>
 *
 * 本层是普通 RenderLayer：监守者视野隐藏玩家/出场动画期间，渲染 mixin 会跳过全部 layer，
 * 因此不会漏出手持物或这层贴图。
 */
public class WardenArmLayer extends RenderLayer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(
            "western_cowboy", "textures/entity/warden_arms.png");

    /** 3.4.47：RenderType 只建一次（原本每个持手臂玩家每帧都新建一个，纹理固定）。 */
    private static final RenderType ARM_TYPE = RenderType.entityCutoutNoCull(TEXTURE);

    public WardenArmLayer(RenderLayerParent<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> parent) {
        super(parent);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                       AbstractClientPlayer player, float limbSwing, float limbSwingAmount,
                       float partialTick, float ageInTicks, float netHeadYaw, float headPitch) {
        boolean mainHand = player.getMainHandItem().is(WardenItems.WARDEN_ARM);
        boolean offHand = player.getOffhandItem().is(WardenItems.WARDEN_ARM);
        if (!mainHand && !offHand) return;

        // 特殊形态（3.4.29）：手臂是悬浮在旁边的烘焙拳，不再套在手上——
        // 既不叠监守者手臂贴图，也不给另一只空手补画物品；两条手臂保持原版皮肤。
        if (com.cowboymod.warden.WardenArmForm.hasSpecialArm(player)) return;

        PlayerModel<AbstractClientPlayer> model = this.getParentModel();

        // 双手手臂贴图（任一手持有即可，两臂同步）
        VertexConsumer consumer = buffer.getBuffer(ARM_TYPE);
        poseStack.pushPose();
        poseStack.scale(1.002F, 1.002F, 1.002F);
        model.rightArm.render(poseStack, consumer, packedLight, OverlayTexture.NO_OVERLAY, 0xFFFFFFFF);
        model.leftArm.render(poseStack, consumer, packedLight, OverlayTexture.NO_OVERLAY, 0xFFFFFFFF);
        poseStack.popPose();

        // 另一只空手补画同一物品（真正持有的那只手由原版 ItemInHandLayer 画）
        HumanoidArm mainArm = player.getMainArm();
        HumanoidArm offArm = mainArm.getOpposite();
        HumanoidArm missingArm = null;
        ItemStack stack = ItemStack.EMPTY;
        if (mainHand != offHand) {
            if (mainHand) {
                missingArm = offArm;
                stack = player.getMainHandItem();
            } else {
                missingArm = mainArm;
                stack = player.getOffhandItem();
            }
        }
        if (missingArm != null && !stack.isEmpty()) {
            renderItemInHand(player, model, stack, missingArm, poseStack, buffer, packedLight);
        }
    }

    /** 与 {@code ItemInHandLayer.renderArmWithItem} 同一套手部变换，只画指定手。 */
    private static void renderItemInHand(AbstractClientPlayer player, PlayerModel<AbstractClientPlayer> model,
                                         ItemStack stack, HumanoidArm arm, PoseStack poseStack,
                                         MultiBufferSource buffer, int packedLight) {
        boolean left = arm == HumanoidArm.LEFT;
        poseStack.pushPose();
        model.translateToHand(arm, poseStack);
        poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F));
        poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
        poseStack.translate((left ? -1.0F : 1.0F) / 16.0F, 0.125F, -0.625F);
        Minecraft.getInstance().getItemRenderer().renderStatic(
                player, stack,
                left ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,
                left, poseStack, buffer, player.level(), packedLight,
                OverlayTexture.NO_OVERLAY, player.getId());
        poseStack.popPose();
    }
}
