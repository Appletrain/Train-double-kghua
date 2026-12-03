package com.cowboymod.warden.shop;

import io.wifi.starrailexpress.util.SREItemUtils;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 简单道具：购买后把 1 个物品放进背包（背包满则掉落）。
 * 图标带本地化名称，实际入包的是不带自定义名的原版物品。
 */
public class SimpleItemShopEntry extends ShopEntry {
    private final Item item;

    public SimpleItemShopEntry(Item item, int price, String nameKey) {
        super(WardenShop.named(item, nameKey, nameKey + ".desc"), price, Type.TOOL);
        this.item = item;
    }

    @Override
    public boolean onBuy(Player player) {
        ItemStack stack = new ItemStack(this.item);
        // 3.4.27：本商店只服务监守者，买到的开锁器直接带上专属皮肤标记。
        com.cowboymod.warden.WardenItems.markLockpick(stack);
        // 不能走继承自 wathe ShopEntry 的静态方法：整合包里同时存在
        // wathe-1.3.2.jar（旧构建，没有该方法）和 wathe-1.3.2-1.21.1.jar，
        // 运行时可能加载旧包 → NoSuchMethodError 崩服。SRE 的 SREItemUtils 两版都有。
        if (!SREItemUtils.insertStackInFreeSlot(player, stack)) {
            player.drop(stack, false);
        }
        return true;
    }
}
