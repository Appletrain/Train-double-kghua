package com.cowboymod.actor.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * 演员 → 观众同步（S2C，仅发给演员本人）：
 * 客户端用它渲染右下角灰色「观众：%s」HUD 与观众灰色高亮（outline）。
 * audienceId == null → 清除（观众死亡/演员变身/游戏结束）。
 */
public record ActorAudiencePayload(@Nullable UUID audienceId, @Nullable String audienceName,
        boolean isActor, boolean killerSideAudience)
        implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "actor_audience");
    public static final Type<ActorAudiencePayload> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, ActorAudiencePayload> CODEC = StreamCodec.of(
        (buf, pkt) -> {
            buf.writeBoolean(pkt.audienceId() != null);
            if (pkt.audienceId() != null) {
                buf.writeUUID(pkt.audienceId());
                buf.writeBoolean(pkt.audienceName() != null);
                if (pkt.audienceName() != null) buf.writeUtf(pkt.audienceName());
            }
            buf.writeBoolean(pkt.isActor());
            buf.writeBoolean(pkt.killerSideAudience());
        },
        buf -> {
            UUID audienceId = null;
            String audienceName = null;
            if (buf.readBoolean()) {
                audienceId = buf.readUUID();
                if (buf.readBoolean()) audienceName = buf.readUtf();
            }
            boolean isActor = buf.readBoolean();
            boolean killerSideAudience = buf.readBoolean();
            return new ActorAudiencePayload(audienceId, audienceName, isActor, killerSideAudience);
        });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
