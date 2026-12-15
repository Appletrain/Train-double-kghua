package com.cowboymod.warden.shop;

import com.cowboymod.warden.WardenItems;
import com.cowboymod.warden.WardenPlayerComponent;
import dev.doctor4t.wathe.util.ShopEntry.Type;
import io.wifi.starrailexpress.SREConfig;
import io.wifi.starrailexpress.util.SREItemUtils;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 监守者的手臂：80 金币（3.4.43 用户口径：130 → 80），购买冷却 30s（SREConfig.knifeCooldown），可重复购买。
 * 所有手臂共用一套攻击冷却（组件字段 armAttackReadyAt，不走原版 ItemCooldowns）。
 */
public class ArmShopEntry extends ShopEntry {
    private static final int PRICE = 80;

    public ArmShopEntry() {
        super(WardenShop.named(WardenItems.WARDEN_ARM, "shop.western_cowboy.warden.arm",
                "shop.western_cowboy.warden.arm.desc"), PRICE, Type.WEAPON);
    }

    @Override
    public boolean canBuy(Player player) {
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) return false;
        long left = comp.getArmBuyReadyAt() - player.level().getGameTime();
        if (left > 0L) {
            setFailedMessage(Component.translatable("message.western_cowboy.warden.cooldown", (left + 19L) / 20L));
            return false;
        }
        return true;
    }

    @Override
    public boolean onBuy(Player player) {
        ItemStack stack = new ItemStack(WardenItems.WARDEN_ARM);
        // 走 SRE 的 helper，避免加载到整合包里旧版 wathe 时 NoSuchMethodError（与 SimpleItemShopEntry 同因）。
        if (!SREItemUtils.insertStackInFreeSlot(player, stack)) {
            player.drop(stack, false);
        }
        WardenPlayerComponent comp = WardenPlayerComponent.get(player);
        comp.setArmBuyReadyAt(player.level().getGameTime() + SREConfig.instance().knifeCooldown * 20L);
        // 商店格子的统一冷却罩按格子物品读取；与攻击冷却共用同一物品，取更长的结束时刻。
        player.getCooldowns().addCooldown(WardenItems.WARDEN_ARM, SREConfig.instance().knifeCooldown * 20);
        return true;
    }
}
