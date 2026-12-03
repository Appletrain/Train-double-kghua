package com.cowboymod.warden.shop;

import io.wifi.starrailexpress.index.TMMItems;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

import java.util.List;

/**
 * 监守者商店（方案 §12，7 项）。
 *
 * 用 economy().live(WardenShop::entries) 每帧重建：
 * 耳朵等级/购买冷却变化后 UI 立即反映。
 */
public final class WardenShop {
    private WardenShop() {}

    public static List<ShopEntry> entries() {
        // 3.4.27 监守者专属开锁器：商店图标也带 sculk 皮肤（购买入包后同样带标记）。
        SimpleItemShopEntry lockpick =
                new SimpleItemShopEntry(TMMItems.LOCKPICK, 90, "shop.western_cowboy.warden.lockpick");
        com.cowboymod.warden.WardenItems.markLockpick(lockpick.stack());
        return List.of(
                new ArmShopEntry(),
                new EarShopEntry(),
                new DarknessShopEntry(),
                lockpick,
                new SonicBombShopEntry(),
                new RageShopEntry(),
                new ShriekerShopEntry());
    }

    /** 带本地化名称的图标栈（避免商店里出现英文物品名）。 */
    static ItemStack named(Item item, String nameKey) {
        return named(item, nameKey, null);
    }

    /** 带本地化名称 + 灰色介绍（LORE）的图标栈；商店悬停时显示物品说明。 */
    static ItemStack named(Item item, String nameKey, String descKey) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, Component.translatable(nameKey));
        if (descKey != null) {
            stack.set(DataComponents.LORE, new ItemLore(List.of(
                    Component.translatable(descKey).withStyle(ChatFormatting.GRAY))));
        }
        return stack;
    }
}
