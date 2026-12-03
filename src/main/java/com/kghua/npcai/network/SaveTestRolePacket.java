package com.kghua.npcai.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 客户端 → 服务端：NPC 管理端「测试设置」添加一条测试角色。
 * 时间用「当天分钟数」传（0~1440），由服务端按本地时区落成绝对毫秒，避免客户端时钟/时区漂移。
 */
public record SaveTestRolePacket(String roleId, int chance, int startMinute, int endMinute)
        implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "save_test_role");
    public static final Type<SaveTestRolePacket> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, SaveTestRolePacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> {
                buf.writeUtf(pkt.roleId, 128);
                buf.writeVarInt(pkt.chance);
                buf.writeVarInt(pkt.startMinute);
                buf.writeVarInt(pkt.endMinute);
            },
            buf -> new SaveTestRolePacket(
                buf.readUtf(128), buf.readVarInt(), buf.readVarInt(), buf.readVarInt())
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
