package com.cowboymod.warden.client;

import com.cowboymod.warden.WardenItems;
import com.cowboymod.warden.WardenPlayerComponent;
import io.wifi.starrailexpress.client.gui.screen.ingame.LimitedInventoryScreen;
import io.wifi.starrailexpress.index.TMMItems;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;

import java.util.List;

/**
 * 3.4.37：商店里悬停监守者的商品图标时，显示「购买冷却: N 秒」。
 *
 * <p>用户口径：「鼠标放上去也能看见cd」（对齐手雷等 SRE 商品的冷却提示样式）。
 * 只在 {@link LimitedInventoryScreen}（商店界面）里生效，不影响背包/创造栏。
 *
 * <p>秒数来源：
 * <ul>
 *   <li>深暗怒火 / 幽匿尖啸体 / 幽匿声爆 / 监守者的手臂：监守者组件里同步给本人的结束时刻；</li>
 *   <li>深暗之域：共享熄灯（{@link TMMItems#BLACKOUT}）冷却，且按最后一次写入的
 *       总时长算——其他杀手熄灯把冷却覆盖成更短的全局值时，显示也会跟着变。</li>
 * </ul>
 */
public final class WardenShopTooltips {
    private WardenShopTooltips() {}

    public static void register() {
        ItemTooltipCallback.EVENT.register(WardenShopTooltips::appendPurchaseCooldown);
    }

    private static void appendPurchaseCooldown(ItemStack stack, Item.TooltipContext context,
                                               TooltipFlag type, List<Component> lines) {
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.screen instanceof LimitedInventoryScreen)) return;
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) return;

        long leftTicks;
        if (stack.is(Items.SCULK_CATALYST)) {
            // 深暗之域：熄灯共享冷却（个人 300s 与全局 80s 都是同一条 BLACKOUT 冷却）。
            var cooldowns = player.getCooldowns();
            var entry = cooldowns.cooldowns.get(TMMItems.BLACKOUT);
            leftTicks = entry == null ? 0L : (long) entry.endTime - cooldowns.tickCount;
        } else {
            WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
            if (comp == null) return;
            long now = mc.level.getGameTime();
            if (stack.is(Items.ECHO_SHARD)) {
                leftTicks = comp.getRageReadyAt() - now;
            } else if (stack.is(Items.SCULK_SHRIEKER)) {
                leftTicks = comp.getShriekerReadyAt() - now;
            } else if (stack.is(WardenItems.WARDEN_ARM)) {
                // 只报购买冷却；攻击冷却由 SRE 自己的「冷却: X 秒」行显示（同一物品的冷却罩）。
                leftTicks = comp.getArmBuyReadyAt() - now;
            } else if (stack.is(WardenItems.WARDEN_SONIC_BOMB)) {
                // 3.4.45：幽匿声爆（专属蓄力武器）购买冷却 300s。
                leftTicks = comp.getSonicBombReadyAt() - now;
            } else {
                return;
            }
        }

        if (leftTicks <= 0L) return;
        long seconds = (leftTicks + 19L) / 20L;
        lines.add(Component.translatable("message.western_cowboy.warden.purchase_cooldown", seconds)
                .withStyle(ChatFormatting.GRAY));
    }
}
