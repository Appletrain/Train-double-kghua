package com.cowboymod.kcard.network;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.KcardVariant;
import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/**
 * 服务端 → 客户端：该玩家「持有中」的传说变体列表（网站回包 {@code kcard.holdings} 的转发）。
 *
 * <p>客户端收到后：已开着 {@code KcardBrowseScreen} → 原地更新列表（「刷新」按钮的闭环）；
 * 否则打开浏览界面（{@code /kcard} 的闭环）。
 *
 * <p>10-06 展示柜：新增 {@code pos}（{@code BlockPos.asLong}，0 = 普通打开）——>0 时界面
 * 顶部出现「展示柜」页签（该柜子的上下文，随后网站会补发 {@code kcard.cabinet.state}）。
 *
 * <p>列表编解码：{@code Entry.STREAM_CODEC.apply(ByteBufCodecs.list())}——元素 codec 组合成列表 codec
 * 的标准写法（1.21.1 {@code StreamCodec.apply(CodecOperation)}）。
 * 注册见 {@link #register()}，双侧调用。
 */
public record KcardSyncHoldingsS2C(List<Entry> entries, long pos) implements CustomPacketPayload {
    public static final ResourceLocation ID =
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard_sync_holdings");
    public static final Type<KcardSyncHoldingsS2C> TYPE = new Type<>(ID);

    /** 一条持有记录：变体 + 网站账本数量（界面显示 ×N；召唤不消耗数量）。 */
    public record Entry(KcardVariant variant, int count) {
        public static final StreamCodec<ByteBuf, Entry> STREAM_CODEC = StreamCodec.composite(
            KcardVariant.STREAM_CODEC, Entry::variant,
            ByteBufCodecs.VAR_INT, Entry::count,
            Entry::new);
    }

    public KcardSyncHoldingsS2C(List<Entry> entries) {
        this(entries, 0L);
    }

    public KcardSyncHoldingsS2C {
        entries = List.copyOf(entries); // 记录不可变约定：防调用方事后改表
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, KcardSyncHoldingsS2C> CODEC =
        StreamCodec.composite(
            Entry.STREAM_CODEC.apply(ByteBufCodecs.list()), KcardSyncHoldingsS2C::entries,
            ByteBufCodecs.VAR_LONG, KcardSyncHoldingsS2C::pos,
            KcardSyncHoldingsS2C::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** payload 类型注册（双侧！客户端要解码 S2C，缺一即收包崩——R3 清单项）。 */
    public static void register() {
        PayloadTypeRegistry.playS2C().register(TYPE, CODEC);
    }
}
