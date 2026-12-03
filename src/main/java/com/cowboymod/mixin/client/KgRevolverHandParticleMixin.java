package com.cowboymod.mixin.client;

import com.cowboymod.knife.KgRevolver;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 拿 kg 左轮开枪时，压掉上游那张第一人称「手上枪口图」（3.4.80）。
 *
 * <p>{@code RevolverItem.spawnHandParticle()} 是上游自带的 2D 屏幕粒子
 * （{@code textures/particle/gunshot.png}，硬编码在 {@code (0.1, 0.275, −0.2)}）。
 * 我们已经在枪口骨上画了 8 帧烟雾 + 4 帧火光，再叠这张就会是「一个错位的白斑」。
 *
 * <p>用 {@code targets = "..."} + {@code remap = false}：{@code RevolverItem} 是上游 mod 的类，
 * 名字已经是官名，不能走 Minecraft 的映射重写；{@code require = 0} 保证上游改名时不至于崩游戏。
 */
@Pseudo
@Mixin(targets = "io.wifi.starrailexpress.content.item.RevolverItem", remap = false)
public abstract class KgRevolverHandParticleMixin {

    @Inject(method = "spawnHandParticle", at = @At("HEAD"), cancellable = true, require = 0)
    private static void cowboy$skipHandParticle(CallbackInfo ci) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null && KgRevolver.isKgRevolver(player.getMainHandItem())) {
            ci.cancel();
        }
    }
}
