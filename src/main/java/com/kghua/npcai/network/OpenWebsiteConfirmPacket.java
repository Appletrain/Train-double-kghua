package com.kghua.npcai.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 网站方块被右键（09-09 需求 4）：服务端 → 客户端，请求弹「是否前往列车小网站」
 * 确认屏（仿聊天链接确认）。玩家确认后由客户端调起系统浏览器打开网站。
 */
public record OpenWebsiteConfirmPacket() implements CustomPacketPayload {
    public static final Type<OpenWebsiteConfirmPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath("western_cowboy", "open_website_confirm"));
    public static final StreamCodec<RegistryFriendlyByteBuf, OpenWebsiteConfirmPacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> {},
            buf -> new OpenWebsiteConfirmPacket()
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
