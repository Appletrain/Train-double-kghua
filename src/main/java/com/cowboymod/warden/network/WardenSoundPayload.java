package com.cowboymod.warden.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 监守者声音圆圈 / 轮廓 / 显形下发（S2C，仅发给监守者本人；每 4t 一次）。
 *
 * <p>圆圈是「事件」：服务端在发声瞬间生成一条固定世界坐标的圆圈（生命周期 40t=2s），
 * 快照只携带 {@code rippleId + 剩余时间 + 固定坐标}；客户端按 id 去重、原地显示到期移除，
 * 不再每帧跟随玩家胸口（用户 2026-10-19 口径）。
 *
 * <ul>
 *   <li>{@code smallTicks}  = 剩余小范围轮廓时间（声音停止后仍保留 3s、小范围听距内）</li>
 *   <li>{@code revealTicks} = 剩余显形时间（技能 1/2 命中；无距离限制，隔墙也下发）</li>
 *   <li>{@code rippleTicks} = 剩余圆圈时间；0=无圆圈（此时 rippleId 无意义）</li>
 * </ul>
 */
public record WardenSoundPayload(List<Entry> entries) implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("western_cowboy", "warden_sound");
    public static final Type<WardenSoundPayload> TYPE = new Type<>(ID);

    public record Entry(UUID player, int smallTicks, int revealTicks,
                        int rippleId, int rippleTicks,
                        double rippleX, double rippleY, double rippleZ) {}

    public static final StreamCodec<RegistryFriendlyByteBuf, WardenSoundPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeVarInt(payload.entries().size());
                for (Entry entry : payload.entries()) {
                    buf.writeUUID(entry.player());
                    buf.writeVarInt(entry.smallTicks());
                    buf.writeVarInt(entry.revealTicks());
                    buf.writeVarInt(entry.rippleId());
                    buf.writeVarInt(entry.rippleTicks());
                    buf.writeDouble(entry.rippleX());
                    buf.writeDouble(entry.rippleY());
                    buf.writeDouble(entry.rippleZ());
                }
            },
            buf -> {
                int size = buf.readVarInt();
                List<Entry> entries = new ArrayList<>(Math.max(0, size));
                for (int i = 0; i < size; i++) {
                    entries.add(new Entry(buf.readUUID(),
                            buf.readVarInt(), buf.readVarInt(),
                            buf.readVarInt(), buf.readVarInt(),
                            buf.readDouble(), buf.readDouble(), buf.readDouble()));
                }
                return new WardenSoundPayload(List.copyOf(entries));
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
