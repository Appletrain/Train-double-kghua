package com.cowboymod.modifier;

import io.wifi.starrailexpress.api.CoinOperationApi;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

/** 储能只阻止被动扣款和存入存折。消费、主动技能和取款照常。 */
public final class StorageGuard {
    private StorageGuard() {}

    public static boolean isStored(Player player) {
        return ModifierUtil.has(player, CowboyModifiers.ENERGY_STORAGE);
    }

    static boolean blockDebit(CoinOperationApi.Operation operation, Player owner, Player initiator) {
        if (!isStored(owner)) return false;
        String message = switch (operation) {
            case THEFT -> "message.western_cowboy.storage.theft";
            case DEPOSIT -> "message.western_cowboy.storage.deposit";
            case FORCED_EXCHANGE -> "message.western_cowboy.storage.exchange";
            case LOOT, FORCED_DEBIT -> null;
        };
        if (message != null) {
            initiator.displayClientMessage(Component.translatable(message).withStyle(ChatFormatting.AQUA), true);
        }
        return true;
    }
}
