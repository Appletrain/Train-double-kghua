package com.cowboymod.mixin.client;

import com.cowboymod.modifier.client.StorageClient;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import io.wifi.starrailexpress.client.gui.HudStoreRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 储能：主 HUD 上的金币数字恒显示 0（只遮显示，不动真实余额）。
 */
@Mixin(HudStoreRenderer.class)
public class HudStoreRendererMaskMixin {

    @Redirect(
            method = "renderHud",
            at = @At(
                    value = "FIELD",
                    target = "Lio/wifi/starrailexpress/cca/SREPlayerShopComponent;balance:I",
                    opcode = org.objectweb.asm.Opcodes.GETFIELD))
    private static int cowboy$maskBalance(SREPlayerShopComponent shop) {
        return StorageClient.shownBalance(shop);
    }
}
