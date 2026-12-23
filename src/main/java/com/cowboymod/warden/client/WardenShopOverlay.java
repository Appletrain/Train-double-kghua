package com.cowboymod.warden.client;

import com.cowboymod.warden.WardenItems;
import com.cowboymod.warden.WardenPlayerComponent;
import com.cowboymod.warden.shop.ArmShopEntry;
import com.cowboymod.warden.shop.DarknessShopEntry;
import com.cowboymod.warden.shop.RageShopEntry;
import com.cowboymod.warden.shop.ShriekerShopEntry;
import com.cowboymod.warden.shop.SonicBombShopEntry;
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
            // 购买冷却由 getPurchaseCooldownTicks 交给 SRE 统一罩层绘制；这里只补画手臂攻击冷却。
            return player.getCooldowns().getCooldownPercent(WardenItems.WARDEN_ARM, delta);
        }
        if (live instanceof RageShopEntry || live instanceof ShriekerShopEntry
                || live instanceof SonicBombShopEntry) {
            // 购买冷却已通过 getPurchaseCooldownTicks 声明给 SRE，由 SRE 统一罩层绘制。
            return 0.0F;
        }
        // 连环杀手的连环之刃/连环之枪、以及其它 SRE 商品：按格子物品自身冷却。
        return player.getCooldowns().getCooldownPercent(stack.getItem(), delta);
    }
}
