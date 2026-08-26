package com.cowboymod.actor.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * 演员伪装同步（S2C，全员广播）：演员变身后把皮肤/头顶名渲染成观众。
 * actorId == null → 清除伪装（游戏结束）。
 */
public record ActorDisguisePayload(@Nullable UUID actorId, @Nullable UUID audienceId,
        @Nullable String audienceName) implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "actor_disguise");
    public static final Type<ActorDisguisePayload> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, ActorDisguisePayload> CODEC = StreamCodec.of(
        (buf, pkt) -> {
            buf.writeBoolean(pkt.actorId() != null);
            if (pkt.actorId() != null) {
                buf.writeUUID(pkt.actorId());
                buf.writeBoolean(pkt.audienceId() != null);
                if (pkt.audienceId() != null) buf.writeUUID(pkt.audienceId());
                buf.writeBoolean(pkt.audienceName() != null);
                if (pkt.audienceName() != null) buf.writeUtf(pkt.audienceName());
            }
        },
        buf -> {
            UUID actorId = null;
            UUID audienceId = null;
            String audienceName = null;
            if (buf.readBoolean()) {
                actorId = buf.readUUID();
                if (buf.readBoolean()) audienceId = buf.readUUID();
                if (buf.readBoolean()) audienceName = buf.readUtf();
            }
            return new ActorDisguisePayload(actorId, audienceId, audienceName);
        });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
