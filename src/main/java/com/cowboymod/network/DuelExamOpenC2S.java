package com.cowboymod.network;

import com.cowboymod.CowboyMod;
import com.cowboymod.duel.DuelExamTracker;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * 客户端收到强制试题打开界面（MathSolverScreen）后通知服务端记录「决斗中做题暂停」起点。
 *
 * <p>原实现用 Mixin 挂 {@code ServerPacketPreconditions.issueForcedProblemSet}；改为客户端监听
 * 原版 Screen 初始化事件、不重复注册 SRE 的 S2C 频道，再走自己的 C2S 包通知服务端。</p>
 */
public record DuelExamOpenC2S() implements CustomPacketPayload {

    public static final Type<DuelExamOpenC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "duel_exam_open"));

    public static final StreamCodec<RegistryFriendlyByteBuf, DuelExamOpenC2S> CODEC =
            StreamCodec.of((buf, value) -> { }, buf -> new DuelExamOpenC2S());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(TYPE, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            if (player != null && player.level() instanceof ServerLevel level) {
                DuelExamTracker.issued(player.getUUID(), level.getGameTime(), 90L * 20L);
            }
        });
    }
}
