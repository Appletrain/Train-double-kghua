package com.cowboymod.warden.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 手臂攻击（C2S）：客户端用原版刀同款 4 格射线找到目标后发给服务端。
 * targetId = -1 表示空挥（仍然要进入冷却）。
 */
public record WardenArmAttackPayload(int targetId, int hand) implements CustomPacketPayload {
    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "warden_arm_attack");
    public static final Type<WardenArmAttackPayload> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, WardenArmAttackPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeVarInt(payload.targetId());
                buf.writeVarInt(payload.hand());
            },
            buf -> new WardenArmAttackPayload(buf.readVarInt(), buf.readVarInt()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
