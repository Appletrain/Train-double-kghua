package com.kghua.npcai.network;

import com.kghua.npcai.data.CompensationSettings;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 服务端 → 客户端：同步被小脑补偿设置（管理端左侧"补偿内容设置"显示/预填）。
 */
public record SyncCompensationSettingsPacket(CompensationSettings settings) implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "sync_compensation_settings");
    public static final Type<SyncCompensationSettingsPacket> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncCompensationSettingsPacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> {
                buf.writeVarInt(pkt.settings.getKillerCards());
                buf.writeVarInt(pkt.settings.getCivilianCards());
                buf.writeVarInt(pkt.settings.getNeutralCards());
                buf.writeVarInt(pkt.settings.getNeutralForKillerCards());
                buf.writeVarInt(pkt.settings.getLottery());
                buf.writeVarInt(pkt.settings.getAutoThreshold());
            },
            buf -> {
                CompensationSettings s = new CompensationSettings();
                s.setKillerCards(buf.readVarInt());
                s.setCivilianCards(buf.readVarInt());
                s.setNeutralCards(buf.readVarInt());
                s.setNeutralForKillerCards(buf.readVarInt());
                s.setLottery(buf.readVarInt());
                s.setAutoThreshold(buf.readVarInt());
                return new SyncCompensationSettingsPacket(s);
            }
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
