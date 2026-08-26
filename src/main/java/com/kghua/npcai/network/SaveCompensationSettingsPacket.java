package com.kghua.npcai.network;

import com.kghua.npcai.data.CompensationSettings;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 客户端 → 服务端：保存被小脑补偿内容设置（四种身份卡张数+抽奖次数，管理端自动保存）。
 */
public record SaveCompensationSettingsPacket(CompensationSettings settings) implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "save_compensation_settings");
    public static final Type<SaveCompensationSettingsPacket> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, SaveCompensationSettingsPacket> CODEC =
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
                return new SaveCompensationSettingsPacket(s);
            }
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
