package com.cowboymod.actor.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * 杀手伪装身份同步（S2C，全员广播）：观众是杀手/杀手方中立时，演员在观众视角
 * 随机扮演一个杀手身份——观众客户端据此把演员渲染为该杀手（透墙色/头顶名/同伙标签），
 * 演员客户端据此注册伪装身份的主动技能 HUD。
 * actorId == null → 清除（游戏结束/分支1/未绑定）。
 */
public record ActorKillerDisguisePayload(@Nullable UUID actorId, @Nullable ResourceLocation disguiseRoleId)
        implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "actor_killer_disguise");
    public static final Type<ActorKillerDisguisePayload> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, ActorKillerDisguisePayload> CODEC = StreamCodec.of(
        (buf, pkt) -> {
            buf.writeBoolean(pkt.actorId() != null);
            if (pkt.actorId() != null) {
                buf.writeUUID(pkt.actorId());
                buf.writeBoolean(pkt.disguiseRoleId() != null);
                if (pkt.disguiseRoleId() != null) buf.writeResourceLocation(pkt.disguiseRoleId());
            }
        },
        buf -> {
            UUID actorId = null;
            ResourceLocation disguiseRoleId = null;
            if (buf.readBoolean()) {
                actorId = buf.readUUID();
                if (buf.readBoolean()) disguiseRoleId = buf.readResourceLocation();
            }
            return new ActorKillerDisguisePayload(actorId, disguiseRoleId);
        });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
