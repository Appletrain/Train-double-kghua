package com.cowboymod.kcard.network;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.KcardSummonService;
import com.cowboymod.kcard.KcardVariant;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

/**
 * 客户端 → 服务端：佩戴 / 换位 / 取下。
 *
 * <p>安全口径与召唤同款：客户端只上报「想戴哪个变体、戴哪」——写不写组件由服务端查持有缓存决定
 * （{@link KcardSummonService#handleWear}），客户端改包也只能喊一张自己没有的卡；
 * 组件又只在服务端写，本地伪造不生效。
 * 写读对称（照 {@link KcardActionC2S} 手写先例）：boolean 在场位 + 变体（STREAM_CODEC）+ 槽位。
 */
public record KcardWearC2S(@Nullable KcardVariant variant, int slot) implements CustomPacketPayload {
    public static final ResourceLocation ID =
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard_wear");
    public static final Type<KcardWearC2S> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, KcardWearC2S> CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeBoolean(p.variant != null);
            if (p.variant != null) {
                KcardVariant.STREAM_CODEC.encode(buf, p.variant);
                buf.writeByte(p.slot);
            }
        },
        buf -> {
            if (!buf.readBoolean()) return new KcardWearC2S(null, -1); // variant==null = 取下
            KcardVariant v = KcardVariant.STREAM_CODEC.decode(buf);
            return new KcardWearC2S(v, buf.readByte());
        }
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 类型注册 + 服务端接收器（切回主线程后交给 {@link KcardSummonService}，照 KcardActionC2S 先例）。 */
    public static void register() {
        PayloadTypeRegistry.playC2S().register(TYPE, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            MinecraftServer server = player.server;
            server.execute(() -> KcardSummonService.handleWear(player, payload.variant(), payload.slot()));
        });
    }
}
