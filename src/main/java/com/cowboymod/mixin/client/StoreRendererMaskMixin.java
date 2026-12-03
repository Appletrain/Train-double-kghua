package com.cowboymod.mixin.client;

import com.cowboymod.modifier.client.StorageClient;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import io.wifi.starrailexpress.client.gui.StoreRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 储能：商店界面的金币数字恒显示 0（{@link HudStoreRendererMaskMixin} 的另一套渲染器）。
 */
@Mixin(StoreRenderer.class)
public class StoreRendererMaskMixin {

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
