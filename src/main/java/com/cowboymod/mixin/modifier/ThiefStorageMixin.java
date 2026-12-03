package com.cowboymod.mixin.modifier;

import com.cowboymod.modifier.ModifierUtil;
import com.cowboymod.modifier.StorageGuard;
import io.wifi.starrailexpress.game.GameUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.agmas.noellesroles.game.roles.neutral.thief.ThiefPlayerComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 储能：小偷 {@code stealMoney} 整条取消。
 *
 * <p>为什么在 HEAD 取消而不是把 {@code targetShop.balance} 读成 0：读成 0 会让小偷收到
 * 原版"对方没有钱"的提示，分不清是穷还是被储存；HEAD 取消可以给一句专属提示，同时
 * 完全不动后续的 {@code balance -= stealAmount} 链路。返回 {@code true} 与上游
 * "已处理"口径一致（{@code stealMoney} 的返回值语义）。
 */
@Mixin(ThiefPlayerComponent.class)
public class ThiefStorageMixin {

    @Inject(method = "stealMoney", at = @At("HEAD"), cancellable = true)
    private void cowboy$storageBlocksSteal(Player target, CallbackInfoReturnable<Boolean> cir) {
        if (target == null) return;
        // 已被淘汰的目标保持上游原有提示，不抢语义
        if (GameUtils.isPlayerEliminated(target)) return;
        if (!StorageGuard.isStored(target)) return;

        Player thief = ((ThiefPlayerComponent) (Object) this).getPlayer();
        if (thief instanceof ServerPlayer serverThief) {
            ModifierUtil.actionBar(serverThief, "§b对方的金币已被储存，偷不到");
        }
        cir.setReturnValue(true);
    }
}
