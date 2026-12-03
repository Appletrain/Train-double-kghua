package com.cowboymod.kcard.network;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.cabinet.KcardCabinetBridge;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 客户端 → 服务端：展示柜操作（租位 / 放卡取下）。
 *
 * <p>安全口径（与召唤同构——客户端只「喊话」，钱与状态由网站事务说了算）：
 * 客户端上报 目标位置/槽位/天数/变体 key；服务端校验（方块还是柜子、距离 ≤64 格）后
 * 转发上行事件给网站（{@link KcardCabinetBridge}），网站校验 K币余额/槽位占用/持有后
 * 落库扣款回 ack + state。服务端/网站上任何一环拒绝，客户端改包都拿不到任何好处。
 *
 * <p>编解码手写（照 KcardActionC2S 先例），读写严格对称。
 */
public record KcardCabinetActionC2S(String action, long pos, int slot, int days, String variantKey)
    implements CustomPacketPayload {

    /** 租用展示位：slot 0..5，days ∈ {1,3,7,30}（网站权威校验）。 */
    public static final String RENT = "rent";
    /** 放卡/取下：variantKey 空串 = 取下（不动持有、不影响召唤与装备）。 */
    public static final String DISPLAY = "display";

    public static final ResourceLocation ID =
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard_cabinet_action");
    public static final Type<KcardCabinetActionC2S> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, KcardCabinetActionC2S> CODEC =
        StreamCodec.of(
            (buf, p) -> {
                buf.writeUtf(p.action);
                buf.writeLong(p.pos);
                buf.writeVarInt(p.slot);
                buf.writeVarInt(p.days);
                buf.writeUtf(p.variantKey == null ? "" : p.variantKey);
            },
            buf -> new KcardCabinetActionC2S(buf.readUtf(), buf.readLong(),
                buf.readVarInt(), buf.readVarInt(), buf.readUtf())
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 类型注册 + 服务端接收器（切回主线程后交给 {@link KcardCabinetBridge}，照 KcardActionC2S 先例）。 */
    public static void register() {
        PayloadTypeRegistry.playC2S().register(TYPE, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            MinecraftServer server = player.server;
            server.execute(() -> KcardCabinetBridge.handleAction(player, payload));
        });
    }
}
