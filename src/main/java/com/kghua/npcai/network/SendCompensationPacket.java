package com.kghua.npcai.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * 客户端 → 服务端：对某被小脑玩家发放补偿邮件（管理端补偿表单 [补发]）。
 * 服务端：在线 → 立即 MailBridge.sendMail；离线 → 挂起待发队列，上线自动补发。
 */
public record SendCompensationPacket(UUID playerUuid, int beCount) implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "send_compensation");
    public static final Type<SendCompensationPacket> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, SendCompensationPacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> {
                buf.writeUUID(pkt.playerUuid);
                buf.writeVarInt(pkt.beCount);
            },
            buf -> new SendCompensationPacket(buf.readUUID(), buf.readVarInt())
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
