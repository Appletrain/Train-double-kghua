package com.cowboymod.warden.shop;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenPlayerComponent;
import dev.doctor4t.wathe.util.ShopEntry.Type;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;

/**
 * 幽暗怒火：320 金币，购买冷却与杀手疯魔（PSYCHO_MODE）相同，立即 +600 愤怒
 * （用户 2026-10-21 口径：400 → 320 金币；随后本批把愤怒收益 300 → 600）。
 *
 * <p>购买冷却只写在组件里（{@code rageReadyAt}）并声明给 SRE 商店系统，
 * 不占用原版物品冷却；商店图标的冷却罩/悬停剩余秒数由客户端 `WardenShopOverlay` +
 * `WardenShopTooltips` 读组件显示。
 */
public class RageShopEntry extends ShopEntry {
    private static final double ANGER_GAIN = 600.0D;

    public RageShopEntry() {
        super(WardenShop.named(Items.ECHO_SHARD, "shop.western_cowboy.warden.rage",
                "shop.western_cowboy.warden.rage.desc"), 320, Type.TOOL);
    }

    @Override
    public int getPurchaseCooldownTicks() {
        return WardenConstants.psychoCooldownTicks();
    }

    @Override
    public boolean canBuy(Player player) {
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) return false;
        long left = comp.getRageReadyAt() - player.level().getGameTime();
        if (left > 0L) {
            setFailedMessage(Component.translatable("message.western_cowboy.warden.cooldown", (left + 19L) / 20L));
            return false;
        }
        return true;
    }

    @Override
    public boolean onBuy(Player player) {
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) return false;
        comp.addAnger(ANGER_GAIN);
        comp.setRageReadyAt(player.level().getGameTime() + WardenConstants.psychoCooldownTicks());
        return true;
    }
}
