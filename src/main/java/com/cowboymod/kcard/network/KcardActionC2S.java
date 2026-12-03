package com.cowboymod.kcard.network;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.KcardSummonService;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 客户端 → 服务端：浏览界面的动作（刷新 / 召唤 / 开面板）。
 *
 * <p>安全口径：客户端只上报「想召唤哪个变体」（variantKey）——能不能给由服务端查持有缓存决定
 * （{@link KcardSummonService}），客户端改包也只能喊一个自己没有的 key，拿不到卡。
 * codec 手写（照 SkinIconUploadPacket 先例），字段前后各写一次，读写对称。
 *
 * <p>10-06 展示柜：新增 {@code pos}（{@code BlockPos.asLong}，0 = 无柜子上下文）——开面板
 * 时带上是哪个柜子，网站回包（holdings/state）据此带回，界面才显示「展示柜」页签。
 */
public record KcardActionC2S(String action, String variantKey, long pos) implements CustomPacketPayload {
    public static final String REFRESH = "refresh";
    public static final String SUMMON = "summon";
    /** 打开 K 卡面板（M5.5 展示柜方块：命中伸出格子的部分时由客户端补命中发送）。 */
    public static final String OPEN = "open";

    /** 无柜子上下文（/kcard、刷新、召唤——网站按普通只读查询处理）。 */
    public static final long NO_POS = 0L;

    public KcardActionC2S(String action, String variantKey) {
        this(action, variantKey, NO_POS);
    }

    public static final ResourceLocation ID =
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard_action");
    public static final Type<KcardActionC2S> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, KcardActionC2S> CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeUtf(p.action);
            buf.writeUtf(p.variantKey == null ? "" : p.variantKey);
            buf.writeLong(p.pos);
        },
        buf -> new KcardActionC2S(buf.readUtf(), buf.readUtf(), buf.readLong())
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 类型注册 + 服务端接收器（切回主线程后交给 {@link KcardSummonService}，照 SkinIconUploadPacket 先例）。 */
    public static void register() {
        PayloadTypeRegistry.playC2S().register(TYPE, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            MinecraftServer server = player.server;
            server.execute(() -> KcardSummonService.handleAction(player, payload));
        });
    }
}
