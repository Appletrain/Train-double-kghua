package com.kghua.npcai.network;

import com.kghua.npcai.data.CerebellumSettings;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public record SyncCerebellumSettingsPacket(CerebellumSettings settings, List<CerebellumEntry> leaderboard, List<BeCerebellumedEntry> beCerebellumed) implements CustomPacketPayload {

    public record CerebellumEntry(UUID playerUuid, String playerName, int currentCount, int punishmentCount, int pendingCount, int currentRequired) {}

    /** 被小脑统计（可怜之人方块 + 补偿表单数据源）：被脑次数降序，最多 10 条 */
    public record BeCerebellumedEntry(UUID playerUuid, String playerName, int count) {}

    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "sync_cerebellum_settings");
    public static final Type<SyncCerebellumSettingsPacket> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncCerebellumSettingsPacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> {
                buf.writeBoolean(pkt.settings.isWrongKillInnocentEnabled());
                buf.writeBoolean(pkt.settings.isKillerTeamKillNoGrenadeEnabled());
                buf.writeBoolean(pkt.settings.isKillerTeamKillGrenadeOnlyEnabled());
                buf.writeVarInt(pkt.settings.getRequiredDeaths());
                buf.writeBoolean(pkt.settings.isProgressiveEnabled());
                buf.writeVarInt(pkt.settings.getRecoveryRounds());
                buf.writeBoolean(pkt.settings.isCursedEnabled());
                buf.writeBoolean(pkt.settings.isTallEnabled());
                buf.writeBoolean(pkt.settings.isHemophobiaEnabled());
                buf.writeBoolean(pkt.settings.isTaxedEnabled());
                buf.writeBoolean(pkt.settings.isParanoidEnabled());
                buf.writeBoolean(pkt.settings.isHoarseEnabled());
                buf.writeBoolean(pkt.settings.isCardUsePenaltyEnabled());
                buf.writeVarInt(pkt.settings.getCardUsePenaltyAmount());
                // 排行榜数据
                buf.writeVarInt(pkt.leaderboard.size());
                for (CerebellumEntry e : pkt.leaderboard) {
                    buf.writeUUID(e.playerUuid);
                    buf.writeUtf(e.playerName);
                    buf.writeVarInt(e.currentCount);
                    buf.writeVarInt(e.punishmentCount);
                    buf.writeVarInt(e.pendingCount);
                    buf.writeVarInt(e.currentRequired);
                }
                // 被小脑统计
                buf.writeVarInt(pkt.beCerebellumed.size());
                for (BeCerebellumedEntry e : pkt.beCerebellumed) {
                    buf.writeUUID(e.playerUuid);
                    buf.writeUtf(e.playerName);
                    buf.writeVarInt(e.count);
                }
            },
            buf -> {
                CerebellumSettings settings = new CerebellumSettings();
                settings.setWrongKillInnocentEnabled(buf.readBoolean());
                settings.setKillerTeamKillNoGrenadeEnabled(buf.readBoolean());
                settings.setKillerTeamKillGrenadeOnlyEnabled(buf.readBoolean());
                settings.setRequiredDeaths(buf.readVarInt());
                settings.setProgressiveEnabled(buf.readBoolean());
                settings.setRecoveryRounds(buf.readVarInt());
                settings.setCursedEnabled(buf.readBoolean());
                settings.setTallEnabled(buf.readBoolean());
                settings.setHemophobiaEnabled(buf.readBoolean());
                settings.setTaxedEnabled(buf.readBoolean());
                settings.setParanoidEnabled(buf.readBoolean());
                settings.setHoarseEnabled(buf.readBoolean());
                settings.setCardUsePenaltyEnabled(buf.readBoolean());
                settings.setCardUsePenaltyAmount(buf.readVarInt());
                int lbCount = buf.readVarInt();
                List<CerebellumEntry> lb = new ArrayList<>();
                for (int i = 0; i < lbCount; i++) {
                    lb.add(new CerebellumEntry(buf.readUUID(), buf.readUtf(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));
                }
                int beCount = buf.readVarInt();
                List<BeCerebellumedEntry> be = new ArrayList<>();
                for (int i = 0; i < beCount; i++) {
                    be.add(new BeCerebellumedEntry(buf.readUUID(), buf.readUtf(), buf.readVarInt()));
                }
                return new SyncCerebellumSettingsPacket(settings, lb, be);
            }
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
