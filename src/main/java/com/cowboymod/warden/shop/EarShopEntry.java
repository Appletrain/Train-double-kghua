package com.cowboymod.warden.shop;

import com.cowboymod.warden.WardenPlayerComponent;
import dev.doctor4t.wathe.util.ShopEntry.Type;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;

/**
 * 监守者的耳朵：50 金币，无冷却、无上限；
 * 每次购买即时 +10 大范围 / +1 小范围（对尖啸体充能范围同样生效）。
 * （用户 2026-10-21 口径：80 → 50 金币，+5/+2 → +10/+1）
 */
public class EarShopEntry extends ShopEntry {
    public EarShopEntry() {
        super(WardenShop.named(Items.SCULK_SENSOR, "shop.western_cowboy.warden.ear",
                "shop.western_cowboy.warden.ear.desc"), 50, Type.TOOL);
    }

    @Override
    public boolean onBuy(Player player) {
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) return false;
        comp.addEarLevel();
        return true;
    }
}
