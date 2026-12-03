package com.cowboymod.kcard.network;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.KcardVariant;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 服务端 → 客户端：打开 K卡 3D 展示界面（右键手持卡片触发）。
 *
 * <p>变体随包携带（客户端不读手持 stack）——开屏瞬间换手/丢卡/被清背包都不歧义。
 * codec 用 {@link KcardVariant#STREAM_CODEC} 组合（{@code StreamCodec<? super B, T>} 泛型，
 * 目标类型驱动 B=RegistryFriendlyByteBuf 推断）；注册走 {@link #register()}，双侧调用。
 */
public record KcardOpenDisplayS2C(KcardVariant variant) implements CustomPacketPayload {
    public static final ResourceLocation ID =
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard_open_display");
    public static final Type<KcardOpenDisplayS2C> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, KcardOpenDisplayS2C> CODEC =
        StreamCodec.composite(
            KcardVariant.STREAM_CODEC, KcardOpenDisplayS2C::variant,
            KcardOpenDisplayS2C::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** payload 类型注册（双侧！客户端要解码 S2C，缺一即收包崩——R3 清单项）。 */
    public static void register() {
        PayloadTypeRegistry.playS2C().register(TYPE, CODEC);
    }
}
