package com.kghua.npcai.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * 服务端 → 客户端：同步测试角色列表（NPC 管理端「测试设置」页签）。
 */
public record SyncTestRolesPacket(List<Entry> entries) implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "sync_test_roles");
    public static final Type<SyncTestRolesPacket> TYPE = new Type<>(ID);

    public record Entry(String id, String roleId, int chance, long startMs, long endMs) {
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncTestRolesPacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> {
                buf.writeVarInt(pkt.entries.size());
                for (Entry e : pkt.entries) {
                    buf.writeUtf(e.id, 64);
                    buf.writeUtf(e.roleId, 128);
                    buf.writeVarInt(e.chance);
                    buf.writeLong(e.startMs);
                    buf.writeLong(e.endMs);
                }
            },
            buf -> {
                int size = buf.readVarInt();
                List<Entry> entries = new ArrayList<>(Math.max(0, size));
                for (int i = 0; i < size; i++) {
                    entries.add(new Entry(
                        buf.readUtf(64), buf.readUtf(128),
                        buf.readVarInt(), buf.readLong(), buf.readLong()));
                }
                return new SyncTestRolesPacket(entries);
            }
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
