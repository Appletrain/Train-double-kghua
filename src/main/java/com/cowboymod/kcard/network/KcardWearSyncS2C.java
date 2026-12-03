package com.cowboymod.kcard.network;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.KcardVariant;
import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * 服务端 → 客户端：全服玩家佩戴 K 卡的全局缓存（10-24 身份跟随修复）。
 *
 * <p>为什么需要它：{@link com.cowboymod.kcard.KcardWearComponent} 的 CCA 同步只发给
 * 「本人 + 追踪者」。变形者（Morphling）/ JEB_ / 分裂人格等会改变玩家显示身份，客户端的
 * 显示身份解析（SRE {@code HatEquipmentApi.resolveDisplayedOwnerUuid}）给出的是**另一个玩家的 UUID**，
 * 那个玩家可能不在客户端实体列表里，读不到其 CCA 组件 —— 于是看不到对方的卡。
 * 与 SRE 帽子系统 {@code HatEquipmentSyncPayload + ClientHatEquipmentCache} 同款思路：
 * 服务端把「谁戴了什么」广播给所有人，客户端只查缓存。
 *
 * <p>语义：
 * <ul>
 *   <li>{@code fullSync=true}：先清空客户端缓存，再写入 {@code entries}（玩家进服时发）；</li>
 *   <li>{@code fullSync=false}：增量为真值——{@code variant != null} 覆盖，
 *       {@code variant == null} 表示该玩家已取下/已离开 → 客户端删除该条。</li>
 *   <li>缓存只存「正在佩戴」的玩家；「没戴」与「未知」在渲染层同样不画卡，无需区分。</li>
 * </ul>
 */
public record KcardWearSyncS2C(boolean fullSync, List<Entry> entries) implements CustomPacketPayload {
    public static final ResourceLocation ID =
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard_wear_sync");
    public static final Type<KcardWearSyncS2C> TYPE = new Type<>(ID);

    /** 一条佩戴记录：玩家 UUID + 变体（null = 已取下/离线，客户端删除）+ 槽位。 */
    public record Entry(UUID player, @Nullable KcardVariant variant, byte slot) {
        public static final StreamCodec<ByteBuf, Entry> STREAM_CODEC = StreamCodec.of(
            (buf, e) -> {
                UUIDUtil.STREAM_CODEC.encode(buf, e.player);
                buf.writeBoolean(e.variant != null);
                if (e.variant != null) {
                    KcardVariant.STREAM_CODEC.encode(buf, e.variant);
                    buf.writeByte(e.slot);
                }
            },
            buf -> {
                UUID id = UUIDUtil.STREAM_CODEC.decode(buf);
                if (!buf.readBoolean()) return new Entry(id, null, (byte) 0);
                return new Entry(id, KcardVariant.STREAM_CODEC.decode(buf), buf.readByte());
            });
    }

    public KcardWearSyncS2C {
        entries = List.copyOf(entries); // 记录不可变约定：防调用方事后改表
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, KcardWearSyncS2C> CODEC = StreamCodec.composite(
        ByteBufCodecs.BOOL, KcardWearSyncS2C::fullSync,
        Entry.STREAM_CODEC.apply(ByteBufCodecs.list()), KcardWearSyncS2C::entries,
        KcardWearSyncS2C::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** payload 类型注册（双侧！客户端要解码 S2C，缺一即收包崩）。 */
    public static void register() {
        PayloadTypeRegistry.playS2C().register(TYPE, CODEC);
    }
}
