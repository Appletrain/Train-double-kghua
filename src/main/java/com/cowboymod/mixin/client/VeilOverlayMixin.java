package com.cowboymod.mixin.client;

import com.cowboymod.warden.client.WardenAnimClient;
import com.cowboymod.warden.client.WardenClient;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 深暗之幕：游戏内 HUD 之上一层纯黑（方案 §15.2）。
 * 夜视/火把/gamma/光影全部无效。
 * 共鸣过场（3.4.5）期间临时隐藏，保证全场能看到监守者出场动画。
 */
@Mixin(Gui.class)
public abstract class VeilOverlayMixin {
    @Inject(method = "render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V",
            at = @At("TAIL"))
    private void warden$blackOverlay(GuiGraphics graphics, DeltaTracker deltaTracker, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && !WardenAnimClient.isCinematicActive() && WardenClient.isVeilActive()) {
            graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), 0xFF000000);
        }
    }
}
