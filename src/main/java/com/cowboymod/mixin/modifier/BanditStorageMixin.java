package com.cowboymod.mixin.modifier;

import com.cowboymod.modifier.StorageGuard;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import net.minecraft.world.entity.player.Player;
import org.agmas.noellesroles.game.roles.killer.bandit.BanditPlayerComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 储能：强盗击杀分钱时把受害者余额读成 0，整段"扣一半 + 给强盗加钱"自然跳过。
 *
 * <p>只重定向方法里的**第一个** {@code victimShop.balance} 读取（{@code victimBalance}），
 * 后面 {@code victimShop.balance = victimBalance / 2} 是 PUTFIELD、不受影响；
 * {@code onPlayerUsedSkill} 等前置通知保留（强盗技能照常算释放）。
 */
@Mixin(BanditPlayerComponent.class)
public class BanditStorageMixin {

    @Redirect(
            method = "handleKilledVictim",
            at = @At(
                    value = "FIELD",
                    target = "Lio/wifi/starrailexpress/cca/SREPlayerShopComponent;balance:I",
                    opcode = org.objectweb.asm.Opcodes.GETFIELD,
                    ordinal = 0))
    private static int cowboy$storageBlocksBandit(SREPlayerShopComponent victimShop) {
        Player owner = victimShop.getPlayer();
        if (owner != null && StorageGuard.isStored(owner)) return 0;
        return victimShop.balance;
    }
}
