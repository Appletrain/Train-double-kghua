package com.kghua.npcai.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 快捷竞猜面板选项点击（09-09 需求 5）：C2S → 服务端上行网站 predict.bet 下注。
 * pick ∈ good（好人获胜）/ neutral（中立获胜）/ killer（杀手获胜）；
 * amount 与面板打开时的金额一致（面板打开时服务端已校验过 10~50）。
 */
public record GuessingBetPacket(String pick, int amount) implements CustomPacketPayload {
    public static final Type<GuessingBetPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath("western_cowboy", "guessing_bet"));
    public static final StreamCodec<RegistryFriendlyByteBuf, GuessingBetPacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> {
                buf.writeUtf(pkt.pick);
                buf.writeVarInt(pkt.amount);
            },
            buf -> new GuessingBetPacket(buf.readUtf(), buf.readVarInt())
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
