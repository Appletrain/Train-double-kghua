package com.cowboymod.warden.shop;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenPlayerComponent;
import com.cowboymod.warden.WardenShriekerService;
import dev.doctor4t.wathe.util.ShopEntry.Type;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;

/**
 * 幽匿尖啸体：0 金币，购买冷却 10s。
 * 在脚下放置仅自己可见、无碰撞的尖啸体；买新的移除旧的，并继承旧储存愤怒的 50%（3.4.43）。
 */
public class ShriekerShopEntry extends ShopEntry {
    public ShriekerShopEntry() {
        super(WardenShop.named(Items.SCULK_SHRIEKER, "shop.western_cowboy.warden.shrieker",
                "shop.western_cowboy.warden.shrieker.desc"), 0, Type.TOOL);
    }

    @Override
    public boolean canBuy(Player player) {
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) return false;
        long left = comp.getShriekerReadyAt() - player.level().getGameTime();
        if (left > 0L) {
            setFailedMessage(Component.translatable("message.western_cowboy.warden.cooldown", (left + 19L) / 20L));
            return false;
        }
        return true;
    }

    @Override
    public boolean onBuy(Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)) return false;
        WardenPlayerComponent comp = WardenPlayerComponent.get(serverPlayer);
        boolean hadOld = comp.hasShrieker();
        WardenShriekerService.place(serverPlayer);
        serverPlayer.displayClientMessage(Component.translatable(hadOld
                ? "message.western_cowboy.warden.shrieker_replaced"
                : "message.western_cowboy.warden.shrieker_placed"), true);
        comp.setShriekerReadyAt(player.level().getGameTime() + WardenConstants.SHRIEKER_BUY_COOLDOWN_TICKS);
        // 商店格子的统一冷却罩按格子物品读取。
        player.getCooldowns().addCooldown(Items.SCULK_SHRIEKER, WardenConstants.SHRIEKER_BUY_COOLDOWN_TICKS);
        return true;
    }
}
