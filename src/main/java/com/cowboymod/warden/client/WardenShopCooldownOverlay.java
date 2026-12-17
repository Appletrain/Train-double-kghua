package com.cowboymod.warden.client;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenItems;
import com.cowboymod.warden.WardenPlayerComponent;
import com.cowboymod.warden.shop.ArmShopEntry;
import com.cowboymod.warden.shop.DarknessShopEntry;
import com.cowboymod.warden.shop.RageShopEntry;
import com.cowboymod.warden.shop.ShriekerShopEntry;
import com.cowboymod.warden.shop.SonicBombShopEntry;
import io.wifi.starrailexpress.SREConfig;
import io.wifi.starrailexpress.client.gui.screen.ingame.LimitedInventoryScreen;
import io.wifi.starrailexpress.index.TMMItems;
import io.wifi.starrailexpress.util.ShopEntry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * 商店格子统一冷却罩（替代 WardenShopCooldownMixin）：
 * 通过 Fabric Screen 渲染事件在 {@link LimitedInventoryScreen} 渲染完成后，
 * 遍历它公开按钮列表里的 {@link LimitedInventoryScreen.StoreItemWidget} 画冷却罩。
 * 判定口径与原 Mixin 保持一致。
 */
public final class WardenShopCooldownOverlay {

    private WardenShopCooldownOverlay() {}

    public static void register() {
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!(screen instanceof LimitedInventoryScreen lis)) return;
            ScreenEvents.afterRender(screen).register((s, graphics, mouseX, mouseY, delta) ->
                    drawOverlays(lis, graphics, delta));
        });
    }

    private static void drawOverlays(LimitedInventoryScreen screen, GuiGraphics graphics, float delta) {
        if (Minecraft.getInstance().player == null) return;
        for (AbstractWidget widget : Screens.getButtons(screen)) {
            if (!(widget instanceof LimitedInventoryScreen.StoreItemWidget sw)) continue;
            if (!sw.visible) continue;
            float fraction = cooldownFraction(screen, sw, delta);
            if (fraction <= 0.0F) continue;
            int x = sw.getX();
            int y = sw.getY();
            int top = y + Mth.floor(16.0F * (1.0F - fraction));
            int bottom = top + Mth.ceil(16.0F * fraction);
            graphics.fill(RenderType.guiOverlay(), x, top, x + 16, bottom, Integer.MAX_VALUE);
        }
    }

    private static float cooldownFraction(LimitedInventoryScreen screen,
                                          LimitedInventoryScreen.StoreItemWidget widget, float delta) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) return 0.0F;
        ShopEntry live = widget.entry;
        List<ShopEntry> liveEntries = screen.getShopEntries();
        if (widget.index >= 0 && widget.index < liveEntries.size()) {
            live = liveEntries.get(widget.index);
        }
        ItemStack stack = live.stack();
        if (stack == null || stack.isEmpty()) return 0.0F;

        if (live instanceof DarknessShopEntry) {
            return player.getCooldowns().getCooldownPercent(TMMItems.BLACKOUT, delta);
        }

        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) {
            return player.getCooldowns().getCooldownPercent(stack.getItem(), delta);
        }
        long now = mc.level.getGameTime();
        if (live instanceof ArmShopEntry) {
            float buy = fraction(comp.getArmBuyReadyAt() - now, SREConfig.instance().knifeCooldown * 20);
            float attack = player.getCooldowns().getCooldownPercent(WardenItems.WARDEN_ARM, delta);
            return Math.max(buy, attack);
        }
        if (live instanceof RageShopEntry) {
            return fraction(comp.getRageReadyAt() - now, SREConfig.instance().psychoModeCooldown * 20);
        }
        if (live instanceof ShriekerShopEntry) {
            return fraction(comp.getShriekerReadyAt() - now, WardenConstants.SHRIEKER_BUY_COOLDOWN_TICKS);
        }
        if (live instanceof SonicBombShopEntry) {
            return fraction(comp.getSonicBombReadyAt() - now, WardenConstants.SONIC_BOMB_BUY_COOLDOWN_TICKS);
        }
        return player.getCooldowns().getCooldownPercent(stack.getItem(), delta);
    }

    private static float fraction(long leftTicks, int totalTicks) {
        if (leftTicks <= 0L || totalTicks <= 0) return 0.0F;
        return Mth.clamp((float) leftTicks / (float) totalTicks, 0.0F, 1.0F);
    }
}
