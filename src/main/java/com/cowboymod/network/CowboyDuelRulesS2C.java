package com.cowboymod.network;

import com.cowboymod.CowboyConfig;
import com.cowboymod.CowboyMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.S2CPlayChannelEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.math.BigDecimal;

/** Optional connection-scoped rules. The existing duel HUD wire format remains unchanged. */
public record CowboyDuelRulesS2C(int costGold, double maxDistance) implements CustomPacketPayload {
    public static final Type<CowboyDuelRulesS2C> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "duel_rules"));
    public static final StreamCodec<RegistryFriendlyByteBuf, CowboyDuelRulesS2C> CODEC = StreamCodec.of(
            (buf, p) -> buf.writeVarInt(p.costGold).writeDouble(p.maxDistance),
            buf -> new CowboyDuelRulesS2C(buf.readVarInt(), buf.readDouble()));
    public static final CowboyDuelRulesS2C DEFAULTS = new CowboyDuelRulesS2C(
            CowboyConfig.DEFAULT_DUEL_COST_GOLD, CowboyConfig.DEFAULT_MAX_TARGET_DISTANCE);

    public CowboyDuelRulesS2C {
        if (costGold < 0) costGold = CowboyConfig.DEFAULT_DUEL_COST_GOLD;
        maxDistance = Double.isFinite(maxDistance) ? Math.max(1D, maxDistance) : CowboyConfig.DEFAULT_MAX_TARGET_DISTANCE;
    }

    public static CowboyDuelRulesS2C configured() {
        return new CowboyDuelRulesS2C(CowboyConfig.duelCostGold, CowboyConfig.maxTargetDistance);
    }

    public boolean withinRange(double distanceSquared) {
        return distanceSquared <= maxDistance * maxDistance;
    }

    public String distanceText() {
        return BigDecimal.valueOf(maxDistance).stripTrailingZeros().toPlainString();
    }

    public Component costError() {
        return Component.translatableWithFallback("cowboy.error.duel_cost", "§c金币不足（需要%s）", costGold);
    }

    public Component rangeError() {
        return Component.translatableWithFallback("cowboy.error.duel_range", "§c目标太远（%s格内）", distanceText());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(TYPE, CODEC);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (ServerPlayNetworking.canSend(handler.getPlayer(), TYPE)) sender.sendPacket(configured());
        });
        // Clients that advertise this optional channel after JOIN must also receive the rules.
        S2CPlayChannelEvents.REGISTER.register((handler, sender, server, channels) -> {
            if (channels.contains(TYPE.id()) && handler.getPlayer() != null && handler.getPlayer().connection == handler) {
                sender.sendPacket(configured());
            }
        });
    }
}
