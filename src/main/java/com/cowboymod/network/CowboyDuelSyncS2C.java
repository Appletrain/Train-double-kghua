package com.cowboymod.network;

import com.cowboymod.CowboyMod;
import com.cowboymod.WesternCowboyComponent;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/**
 * S2C snapshot of a player's duel HUD / cooldown / shield state.
 * Keeps dedicated multiplayer HUDs working and prevents singleplayer client/server static state sharing.
 */
public record CowboyDuelSyncS2C(
        int stateOrdinal,
        int countdownTicks,
        int duelTimerTicks,
        int cooldownTicks,
        int shieldLayers) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<CowboyDuelSyncS2C> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "duel_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, CowboyDuelSyncS2C> CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeVarInt(p.stateOrdinal);
                buf.writeVarInt(p.countdownTicks);
                buf.writeVarInt(p.duelTimerTicks);
                buf.writeVarInt(p.cooldownTicks);
                buf.writeVarInt(p.shieldLayers);
            },
            buf -> new CowboyDuelSyncS2C(
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt())
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void registerType() {
        PayloadTypeRegistry.playS2C().register(TYPE, CODEC);
    }

    public static void send(ServerPlayer player, WesternCowboyComponent.DuelState state,
                            int countdownTicks, int duelTimerTicks, int cooldownTicks, int shieldLayers) {
        if (player == null) return;
        ServerPlayNetworking.send(player, new CowboyDuelSyncS2C(
                state == null ? 0 : state.ordinal(),
                Math.max(0, countdownTicks),
                Math.max(0, duelTimerTicks),
                Math.max(0, cooldownTicks),
                Math.max(0, shieldLayers)));
    }
}
