package com.cowboymod.mixin.client;

import com.cowboymod.knife.client.Clip;
import com.cowboymod.knife.client.ViewmodelRegistry;
import com.cowboymod.knife.client.ViewmodelSkin;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第一人称：主手是自定义手持皮肤时，取消原版那份平面物品。
 *
 * <p>3.4.67 在本方法里画自己的模型；3.4.68 把「画」挪到了
 * {@link YiyiKnifeHandsMixin}（{@code renderHandsWithItems}），因为装了
 * FirstPersonModel 且 {@code vanillaHandsMode = "OFF"} 时 FPM 会先把本方法整个取消，
 * 挂在这里的注入根本不会执行。这里只剩一件事：<b>别让原版再画一遍</b>。
 *
 * <p>FPM 已经取消时本方法不会执行，也就没有重复可取消，两种情况都安全。
 * 3.4.72 起判定改走 {@link ViewmodelRegistry}，对新皮肤（一一刃 / 一一圣刃）同样生效。
 */
@Mixin(ItemInHandRenderer.class)
public abstract class YiyiKnifeArmMixin {

    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void cowboy$hideVanillaYiyiKnife(AbstractClientPlayer player, float partialTick,
                                            float pitch, InteractionHand hand,
                                            float swingProgress, ItemStack stack,
                                            float equippedProgress, PoseStack poseStack,
                                            MultiBufferSource buffer, int packedLight,
                                            CallbackInfo ci) {
        if (hand != InteractionHand.MAIN_HAND) return;
        // forPlayer 而不是 forStack：玥饼手雷扔出当帧上游已把 stack 扣空，但 0.5s 的扔出段
        // 还由我们画。原版在 stack 为空时也会调用本方法画一条<b>裸手臂</b>（renderPlayerArm），
        // 若不在这里一起取消，第一人称会出现「作者模型的手臂 + 原版裸手臂」两条胳膊。
        ViewmodelSkin skin = ViewmodelRegistry.forPlayer(player);
        if (skin == null) return;
        // 只有「真的画得出来」才取消原版；模型缺失时保留原版平面物品，别让手上空掉
        Clip clip = skin.clip(player, partialTick);
        if (clip == null) return;
        if (NpcModelData.get(clip.model()).isEmpty()) return;
        ci.cancel();
    }
}
