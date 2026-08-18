package com.kghua.npcai.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * 管理员打开某玩家的称号页时请求该玩家的称号状态（C2S）。
 * targetId + targetName：目标玩家（targetName 用于计分板按名查队，离线玩家队伍仍在）。
 * 服务端回发 {@link SyncTitlePacket} 预填编辑框 + 展示当前实际生效的称号。
 */
public record RequestTitlePacket(UUID targetId, String targetName) implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "request_title");
    public static final Type<RequestTitlePacket> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, RequestTitlePacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> {
                buf.writeUUID(pkt.targetId);
                buf.writeUtf(pkt.targetName);
            },
            buf -> new RequestTitlePacket(buf.readUUID(), buf.readUtf())
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
