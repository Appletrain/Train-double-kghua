package com.cowboymod.warden.shop;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenItems;
import com.cowboymod.warden.WardenPlayerComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

/**
 * 幽匿声爆（3.4.45）：320 金币，购买后把蓄力音波武器放进背包。
 *
 * <p>购买冷却固定 300s，写在监守者组件 {@code sonicBombReadyAt}，由
 * {@link #canBuy} 自己拦截；不再是 SRE 手雷，因此不再需要绕过
 * {@code SREPlayerShopComponent.tryBuy} 的 30s 手雷购买冷却。
 */
public class SonicBombShopEntry extends SimpleItemShopEntry {
    public SonicBombShopEntry() {
        super(WardenItems.WARDEN_SONIC_BOMB, 320, "shop.western_cowboy.warden.sonic_bomb");
    }

    @Override
    public boolean canBuy(Player player) {
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) return false;
        long left = comp.getSonicBombReadyAt() - player.level().getGameTime();
        if (left > 0L) {
            setFailedMessage(Component.translatable(
                    "message.western_cowboy.warden.cooldown", (left + 19L) / 20L));
            return false;
        }
        return true;
    }

    @Override
    public boolean onBuy(Player player) {
        if (!super.onBuy(player)) return false;
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp != null) {
            comp.setSonicBombReadyAt(player.level().getGameTime()
                    + WardenConstants.SONIC_BOMB_BUY_COOLDOWN_TICKS);
        }
        // 商店格子的统一冷却罩按格子物品读取。
        player.getCooldowns().addCooldown(WardenItems.WARDEN_SONIC_BOMB,
                WardenConstants.SONIC_BOMB_BUY_COOLDOWN_TICKS);
        return true;
    }
}
