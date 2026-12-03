package com.cowboymod.mixin.modifier;

import com.cowboymod.modifier.FortuneHandler;
import com.cowboymod.modifier.ModifierUtil;
import com.cowboymod.modifier.StorageGuard;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.agmas.noellesroles.content.item.PassbookItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 储能 × 存折：
 * <ul>
 *   <li>{@code depositMoney} HEAD 取消 —— 金币已被储存，不能再塞进存折（这也是用户原话里
 *       "无法向信封里塞钱"在当前版本最接近的实现）。</li>
 *   <li>{@code withdrawMoney} HEAD 给强运打跳过标记 —— 取出的是自己以前存的钱，
 *       不算"新获得"，不该吃 15%。</li>
 * </ul>
 */
@Mixin(PassbookItem.class)
public class PassbookStorageMixin {

    @Inject(method = "depositMoney", at = @At("HEAD"), cancellable = true)
    private void cowboy$storageBlocksDeposit(ServerPlayer player, ItemStack stack, CallbackInfo ci) {
        if (StorageGuard.isStored(player)) {
            ModifierUtil.actionBar(player, "§b金币已被储存，无法放入存折");
            ci.cancel();
        }
    }

    @Inject(method = "withdrawMoney", at = @At("HEAD"))
    private void cowboy$fortuneSkipsWithdraw(ServerPlayer player, ItemStack stack, int balance,
                                             InteractionHand hand, CallbackInfo ci) {
        FortuneHandler.skipNextGain(player);
    }
}
