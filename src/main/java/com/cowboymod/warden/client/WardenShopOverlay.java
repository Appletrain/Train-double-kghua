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
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;

public final class WardenShopOverlay implements LimitedInventoryScreen.PanelAdapter {
    @Override
    public void renderShopOverlay(GuiGraphics graphics, ShopEntry live, int x, int y, float delta) {
        float fraction = cooldownFraction(live, delta);
        if (fraction <= 0.0F) return;
        int top = y + Mth.floor(16.0F * (1.0F - fraction));
        int bottom = top + Mth.ceil(16.0F * fraction);
        graphics.fill(RenderType.guiOverlay(), x, top, x + 16, bottom, Integer.MAX_VALUE);
    }

    private static float cooldownFraction(ShopEntry live, float delta) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) return 0.0F;
        ItemStack stack = live.stack();
        if (stack == null || stack.isEmpty()) return 0.0F;

        // 深暗之域 = 熄灯：canBuy 只看 BLACKOUT 冷却（含其它杀手熄灯写入的全局冷却）。
        if (live instanceof DarknessShopEntry) {
            return player.getCooldowns().getCooldownPercent(TMMItems.BLACKOUT, delta);
        }

        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) {
            return player.getCooldowns().getCooldownPercent(stack.getItem(), delta);
        }
        long now = mc.level.getGameTime();
        if (live instanceof ArmShopEntry) {
            float buy = fraction(comp.getArmBuyReadyAt() - now,
                    SREConfig.instance().knifeCooldown * 20);
            float attack = player.getCooldowns().getCooldownPercent(WardenItems.WARDEN_ARM, delta);
            return Math.max(buy, attack);
        }
        if (live instanceof RageShopEntry) {
            return fraction(comp.getRageReadyAt() - now,
                    SREConfig.instance().psychoModeCooldown * 20);
        }
        if (live instanceof ShriekerShopEntry) {
            return fraction(comp.getShriekerReadyAt() - now,
                    WardenConstants.SHRIEKER_BUY_COOLDOWN_TICKS);
        }
        if (live instanceof SonicBombShopEntry) {
            return fraction(comp.getSonicBombReadyAt() - now,
                    WardenConstants.SONIC_BOMB_BUY_COOLDOWN_TICKS);
        }
        // 连环杀手的连环之刃/连环之枪、以及其它 SRE 商品：按格子物品自身冷却。
        return player.getCooldowns().getCooldownPercent(stack.getItem(), delta);
    }

    private static float fraction(long leftTicks, int totalTicks) {
        if (leftTicks <= 0L || totalTicks <= 0) return 0.0F;
        return Mth.clamp((float) leftTicks / (float) totalTicks, 0.0F, 1.0F);
    }
}
