package com.cowboymod.mixin.client;

import com.cowboymod.modifier.client.StorageClient;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import org.agmas.noellesroles.client.screen.VendingMachinesGui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 储能：售货机界面右上角的金币数字恒显示 0。
 */
@Mixin(VendingMachinesGui.class)
public class VendingMachineMoneyMaskMixin {

    @Redirect(
            method = "renderPlayerMoney",
            at = @At(
                    value = "FIELD",
                    target = "Lio/wifi/starrailexpress/cca/SREPlayerShopComponent;balance:I",
                    opcode = org.objectweb.asm.Opcodes.GETFIELD))
    private static int cowboy$maskBalance(SREPlayerShopComponent shop) {
        return StorageClient.shownBalance(shop);
    }
}
