package com.cowboymod.grenade.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 玥饼手雷爆炸（S2C）：服务端在上游 {@code GrenadeEntity.method_7488}（onHit）HEAD
 * 通过 habitrain 的皮肤 impact 回调拿到爆点，再广播给附近玩家。
 *
 * <p>为什么需要这个包：原版三次爆炸粒子已被 habitrain 的
 * {@code GrenadeImpactEffectMixin} 对该皮肤全部拦掉（{@code method_14199} 返回 0），
 * 现在改由客户端在爆点播放烘焙的「爆炸」模型（{@code yuebing_grenade_boom.txt}，
 * 1.875s 一次性，8 块饼屑 + 兔子 + 奶娃径向飞散）。音效 {@code ITEM_GRENADE_EXPLODE}、伤害、
 * 击杀、商店结算全部保持原版——这个包只影响画面。
 *
 * <p>只发坐标：模型朝向对爆炸无所谓（客户端固定 yaw=0），动画从收到包起本地计时，
 * 避免服务端/客户端 tick 偏差。
 */
public record YuebingBoomS2C(double x, double y, double z) implements CustomPacketPayload {
    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "yuebing_boom");
    public static final Type<YuebingBoomS2C> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, YuebingBoomS2C> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeDouble(payload.x());
                buf.writeDouble(payload.y());
                buf.writeDouble(payload.z());
            },
            buf -> new YuebingBoomS2C(buf.readDouble(), buf.readDouble(), buf.readDouble()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
