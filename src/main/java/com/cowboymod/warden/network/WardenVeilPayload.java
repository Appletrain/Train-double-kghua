package com.cowboymod.warden.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 「深暗之幕」全黑状态（S2C，只发给被深暗之域选中的玩家）。
 *
 * <p>3.4.46 起不再用头盔物品表达全黑（会顶掉头盔、还会被决斗背包快照永久带出来），
 * 改为服务端每 20t / 状态变化时下发一个布尔值，客户端
 * {@code WardenClient#isVeilActive()} 直接控制 Gui/Screen 的纯黑叠层。
 *
 * <p>{@code active=true} = 当前处于 4s 全黑阶段；{@code false} = 正常视野 / 会话结束 /
 * 进入决斗（决斗双方永远看不到全黑）。
 */
public record WardenVeilPayload(boolean active) implements CustomPacketPayload {
    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "warden_veil");
    public static final Type<WardenVeilPayload> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, WardenVeilPayload> CODEC = StreamCodec.of(
            (buf, payload) -> buf.writeBoolean(payload.active()),
            buf -> new WardenVeilPayload(buf.readBoolean()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
