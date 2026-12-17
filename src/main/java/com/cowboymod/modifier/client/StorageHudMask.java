package com.cowboymod.modifier.client;

import com.cowboymod.modifier.CowboyModifiers;
import com.cowboymod.modifier.ModifierUtil;
import io.wifi.starrailexpress.cca.SREPlayerMinigameTaskComponent;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import io.wifi.starrailexpress.client.gui.HudStoreRenderer;
import io.wifi.starrailexpress.client.gui.StoreRenderer;
import io.wifi.starrailexpress.util.ShopEntry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.agmas.noellesroles.client.screen.VendingMachinesGui;

/**
 * 储能修饰符的客户端显示遮罩（替代 3 个重定向余额字段的 Mixin）：
 * <ul>
 *   <li>局内 HUD / 背包商店：替换公开静态 {@code view} 为子类，仅重写 {@code setTarget}：
 *       持有时把显示目标压成 0，真实余额和所有玩法判断完全不动；</li>
 *   <li>售货机界面：用 Fabric Screen 渲染事件在右上角把金币行覆盖重绘成 0。</li>
 * </ul>
 */
public final class StorageHudMask {

    private StorageHudMask() {}

    public static void register() {
        HudStoreRenderer.view = new HudStoreRenderer.MoneyNumberRenderer() {
            @Override
            public void setTarget(float target) {
                super.setTarget(shouldMask() ? 0.0F : target);
            }

            @Override
            public float getTarget() {
                // 返回 -1 迫使 renderHud 每帧重新 setTarget（再被压成 0），
                // 这样中途拿到储能把旧余额立刻遮掉，而不是等余额下一次变化。
                return shouldMask() ? -1.0F : super.getTarget();
            }
        };
        StoreRenderer.view = new StoreRenderer.MoneyNumberRenderer() {
            @Override
            public void setTarget(float target) {
                super.setTarget(shouldMask() ? 0.0F : target);
            }

            @Override
            public float getTarget() {
                return shouldMask() ? -1.0F : super.getTarget();
            }
        };
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!(screen instanceof VendingMachinesGui)) return;
            ScreenEvents.afterRender(screen).register((s, graphics, mouseX, mouseY, tickDelta) ->
                    maskVendingMachineMoney(s, graphics));
        });
    }

    private static boolean shouldMask() {
        LocalPlayer player = Minecraft.getInstance().player;
        return player != null && ModifierUtil.has(player, CowboyModifiers.ENERGY_STORAGE);
    }

    /**
     * 复刻 VendingMachinesGui#renderPlayerMoney 的版式：
     * 金币行与代币行共用右上角半透明底板（金币行 y=10 起，代币行 y+12 起）。
     * 遮罩只覆盖金币行并重绘数值 0，代币行保持原样。
     */
    private static void maskVendingMachineMoney(net.minecraft.client.gui.screens.Screen screen,
                                                net.minecraft.client.gui.GuiGraphics graphics) {
        if (!shouldMask()) return;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) return;
        SREPlayerShopComponent shop = SREPlayerShopComponent.KEY.getNullable(player);
        if (shop == null) return;
        int balance = shop.balance;
        if (balance <= 0) return;
        int tokens = SREPlayerMinigameTaskComponent.KEY.get(player).getTokens();
        Font font = mc.font;
        Component moneyText = Component.translatable("gui.vendingmachine.money_display", balance);
        Component tokenText = Component.translatable("gui.vendingmachine.minigame_token_display", tokens);
        int maxWidth = Math.max(font.width(moneyText), font.width(tokenText));
        int x = screen.width - maxWidth - 10;
        int y = 10;
        int boxRight = x + maxWidth + 6;
        // 叠三层底板色彻底盖掉原余额字符（底板本身是 0xA0000000 半透明黑）
        for (int i = 0; i < 3; i++) {
            graphics.fill(x - 6, y - 3, boxRight, y + 11, 0xA0000000);
        }
        Component masked = Component.translatable("gui.vendingmachine.money_display", 0);
        graphics.drawString(font, masked, x, y, ShopEntry.Currency.MONEY.color(), false);
    }
}
