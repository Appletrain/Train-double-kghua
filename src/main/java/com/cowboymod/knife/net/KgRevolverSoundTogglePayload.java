package com.cowboymod.knife.net;

import com.cowboymod.CowboyMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * kg 左轮音效开关（C2S，3.4.80）。
 *
 * <p>开关是<b>物品栈上的数据组件</b>（{@code CUSTOM_DATA.kg_revolver_sound}），
 * 所以改它必须由服务端来写——服务端写完之后随物品栈同步给所有客户端，别人才能
 * 按「你开没开」决定听到你的枪声还是原版列车枪声。
 *
 * @param enabled 目标状态（不是「切换」——避免两端状态不同步时点一次跳两下）
 */
public record KgRevolverSoundTogglePayload(boolean enabled) implements CustomPacketPayload {

    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kg_revolver_sound");
    public static final Type<KgRevolverSoundTogglePayload> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, KgRevolverSoundTogglePayload> CODEC =
            StreamCodec.of(
                    (buf, payload) -> buf.writeBoolean(payload.enabled()),
                    buf -> new KgRevolverSoundTogglePayload(buf.readBoolean()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
