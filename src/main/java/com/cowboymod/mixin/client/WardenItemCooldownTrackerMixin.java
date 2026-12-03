package com.cowboymod.mixin.client;

import com.cowboymod.warden.client.WardenShopCooldownTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemCooldowns;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 3.4.37：把本地玩家的原版物品冷却抄一份给 {@link WardenShopCooldownTracker}
 * （商店购买冷却的图标罩/悬停秒数要用结束时刻与总时长）。
 *
 * <p>仅客户端（western_cowboy.mixins.json → "client"）。服务端的 ItemCooldowns
 * 不加载本 mixin；只有 {@code Minecraft.getInstance().player.getCooldowns()}
 * 这个实例会被记录，其他实体/服务端实例一律忽略。
 */
@Mixin(ItemCooldowns.class)
public abstract class WardenItemCooldownTrackerMixin {
    @Inject(method = "addCooldown", at = @At("HEAD"))
    private void cowboy$trackAdd(Item item, int ticks, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.getCooldowns() == (Object) this) {
            WardenShopCooldownTracker.record(item, ticks);
        }
    }

    @Inject(method = "removeCooldown", at = @At("HEAD"))
    private void cowboy$trackRemove(Item item, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.getCooldowns() == (Object) this) {
            WardenShopCooldownTracker.clear(item);
        }
    }
}
