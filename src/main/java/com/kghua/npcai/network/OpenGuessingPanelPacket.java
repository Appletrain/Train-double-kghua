package com.kghua.npcai.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 网站竞猜「快捷竞猜」面板（09-09 需求 5）：网站 predict.open 响应 → 服务端转发给目标玩家，
 * 客户端弹半透明面板（标题快捷竞猜 / 花费 N K币 / 剩余 K币 / esc 退出 / 三选项 好人·中立·杀手）。
 *
 * @param amount   本次下注金额（/playnpc Guessing <数字> 指定的 K币数，10~50）
 * @param balance  目标玩家当前 K币余额（无记录 = 0；不足时客户端禁用按钮提示先到网站）
 * @param expireMs 面板停留毫秒数（10_000，服务端下发；超时/esc 直接关面板不扣款）
 */
public record OpenGuessingPanelPacket(int amount, int balance, int expireMs) implements CustomPacketPayload {
    public static final Type<OpenGuessingPanelPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath("western_cowboy", "open_guessing_panel"));
    public static final StreamCodec<RegistryFriendlyByteBuf, OpenGuessingPanelPacket> CODEC =
        StreamCodec.of(
            (buf, pkt) -> {
                buf.writeVarInt(pkt.amount);
                buf.writeVarInt(pkt.balance);
                buf.writeVarInt(pkt.expireMs);
            },
            buf -> new OpenGuessingPanelPacket(buf.readVarInt(), buf.readVarInt(), buf.readVarInt())
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
