package com.kghua.npcai.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 客户端 → 服务端：NPC 管理端「测试设置」删除一条测试角色。
 */
public record RemoveTestRolePacket(String id) implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "remove_test_role");
    public static final Type<RemoveTestRolePacket> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, RemoveTestRolePacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> buf.writeUtf(pkt.id, 64),
            buf -> new RemoveTestRolePacket(buf.readUtf(64))
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
