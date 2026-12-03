package com.cowboymod.mixin.client;

import com.cowboymod.modifier.CowboyModifiers;
import com.cowboymod.modifier.ModifierUtil;
import io.wifi.starrailexpress.client.SansRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 忘忧：去掉"低理智变暗"两处客户端表现，理智值本身一点不动。
 *
 * <ul>
 *   <li>{@code getLowSanFinalIntensity} → 0：insanity（去饱和 + 扩散）与 chromatical
 *       （色差）两个后处理强度都乘在这一个函数上，归零即整段变暗/扭曲消失。</li>
 *   <li>{@code getBloodTendrilsMoodAlpha} → 0：低理智全屏血丝遮罩。该方法只被
 *       {@code renderBloodTendrilsOverlay} 调用，返回 ≤0.001 时整块直接跳过绘制。</li>
 * </ul>
 *
 * <p><b>保留</b>：皮肤错乱（Morphling / Jeb_）、手持物品幻觉、低理智名字隐藏等
 * "看到的东西不对"的表现，都不经过这两个函数。
 */
@Mixin(SansRenderer.class)
public class SansRendererOblivionMixin {

    @Inject(method = "getLowSanFinalIntensity", at = @At("HEAD"), cancellable = true)
    private static void cowboy$oblivionNoDarkness(LocalPlayer player, float mood,
                                                  CallbackInfoReturnable<Float> cir) {
        if (hasOblivion(player)) cir.setReturnValue(0.0F);
    }

    @Inject(method = "getBloodTendrilsMoodAlpha", at = @At("RETURN"), cancellable = true)
    private static void cowboy$oblivionNoTendrils(float mood, CallbackInfoReturnable<Float> cir) {
        if (hasOblivion(Minecraft.getInstance().player)) cir.setReturnValue(0.0F);
    }

    private static boolean hasOblivion(Player player) {
        return player != null && ModifierUtil.has(player, CowboyModifiers.OBLIVION);
    }
}
