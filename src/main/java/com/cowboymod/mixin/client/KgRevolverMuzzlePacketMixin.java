package com.cowboymod.mixin.client;

import com.cowboymod.knife.client.KgRevolverAnim;
import io.wifi.starrailexpress.network.original.ShootMuzzleS2CPayload;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 让所有<b>能看到开枪者</b>的客户端都播 kg 左轮的「开枪」动画（3.4.80）。
 *
 * <p>上游的服务端在开枪时给追踪者与本人各发一个 {@link ShootMuzzleS2CPayload}（就是一个
 * {@code int shooterId}，用来在他们手上生成枪口粒子）。Fabric 的
 * {@code registerGlobalReceiver} 是 {@code putIfAbsent}——一个频道只能有一个处理器，
 * 我们不能另注册一个，所以在 {@code ClientPacketListener.handleCustomPayload} 的
 * HEAD 旁听一下：看到这个包就把对应实体的动画状态推进到 FIRE。
 *
 * <p>为什么不靠「听到枪声」触发：枪声只在 5 格内播，而这个包发给所有追踪者；
 * 第三人称动作必须在远处也看得见。
 */
@Mixin(ClientPacketListener.class)
public abstract class KgRevolverMuzzlePacketMixin {

    @Inject(method = "handleCustomPayload", at = @At("HEAD"))
    private void cowboy$kgRevolverFire(CustomPacketPayload payload, CallbackInfo ci) {
        if (payload instanceof ShootMuzzleS2CPayload muzzle) {
            KgRevolverAnim.triggerFire(muzzle.shooterId());
        }
    }
}
