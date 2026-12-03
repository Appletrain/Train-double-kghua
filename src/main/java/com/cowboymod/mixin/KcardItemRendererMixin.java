package com.cowboymod.mixin;

import com.cowboymod.kcard.KcardItem;
import com.cowboymod.kcard.client.KcardClient;
import com.cowboymod.kcard.client.KcardItemRenderHook;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * K卡闪卡渲染总开关（单点注入）。
 *
 * <p>ItemRenderer 的三个渲染入口（GUI/掉落走 renderStatic(ItemStack,…)、展示框走 renderStatic 重载、手持走
 * renderStatic(LivingEntity,…)）最终全部汇流到 {@code render(ItemStack, ItemDisplayContext, boolean, PoseStack,
 * MultiBufferSource, int, int, BakedModel)}，因此一个 HEAD 注入即可覆盖全部上下文（字节码实证，1.21.1）。
 *
 * <p>任何异常一律吞掉 → 不取消原版渲染 → 落回 models/item/kcard.json 兜底图标；连续异常由
 * {@link KcardClient#reportRenderFailure} 统计后整局停用动态路径。
 */
@Mixin(ItemRenderer.class)
public class KcardItemRendererMixin {

    @Inject(
        method = "render(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;ZLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IILnet/minecraft/client/resources/model/BakedModel;)V",
        at = @At("HEAD"),
        cancellable = true)
    private void cowboy$kcardHolo(ItemStack stack, ItemDisplayContext context, boolean leftHand,
                                  PoseStack pose, MultiBufferSource buffers, int light, int overlay,
                                  BakedModel model, CallbackInfo ci) {
        if (!(stack.getItem() instanceof KcardItem)) return;
        try {
            if (KcardItemRenderHook.render(stack, context, leftHand, pose, buffers, light, overlay, model)) {
                ci.cancel();
            }
        } catch (Throwable t) {
            KcardClient.reportRenderFailure(t);
        }
    }
}
