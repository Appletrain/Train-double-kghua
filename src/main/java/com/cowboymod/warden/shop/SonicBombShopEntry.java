package com.cowboymod.warden.shop;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenItems;
import com.cowboymod.warden.WardenPlayerComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

/**
 * 幽匿声爆（3.4.45）：320 金币，购买后把蓄力音波武器放进背包。
 *
 * <p>购买冷却与杀手手雷（GRENADE）实际物品冷却一致，写在监守者组件
 * {@code sonicBombReadyAt} 并声明给 SRE 商店系统；不再占用原版物品冷却，
 * 买到的武器可立即使用。
 */
public class SonicBombShopEntry extends SimpleItemShopEntry {
    public SonicBombShopEntry() {
        super(WardenItems.WARDEN_SONIC_BOMB, 320, "shop.western_cowboy.warden.sonic_bomb");
    }

    @Override
    public int getPurchaseCooldownTicks() {
        return WardenConstants.sonicBombBuyCooldownTicks();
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
                    + WardenConstants.sonicBombBuyCooldownTicks());
        }
        return true;
    }
}
