package com.cowboymod.kcard.network;

import com.cowboymod.CowboyMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * 服务端 → 客户端：展示柜完整快照（界面展示柜页签数据源）。
 *
 * <p>11-11 起展示柜改为 <b>mod 本地权威</b>（免费 24 小时展示 + 12 小时冷却）：槽位直接来自
 * BE，网站 {@code kcard.cabinet.state} 只作为「面板打开信号」，其 slots/coins/prices 不再采信。
 * {@code coins}/{@code prices} 保留字段只为兼容旧协议与旧客户端，当前恒为 -1 / 全 0。
 *
 * <p>槽位序（与烘焙锚点一致）：0/1/2 = 上层左中右，3/4/5 = 下层左中右。
 *
 * <p>编解码手写（照 KcardActionC2S 先例）：恒写 6 个价格 + 6 个槽位（present 布尔 + 字段）+ 冷却，
 * 读写严格对称；{@code slots[i]==null} = 空位。prices 长度恒 6（服务端构造时保证）。
 *
 * @param cooldownUntil 本地玩家「放置冷却」截止时刻（epoch 毫秒；0 = 不在冷却）。展示进行中恒 0，
 *                      展示自然到期后由 {@code displayUntil + 12h} 推导（离线也准）。
 */
public record KcardCabinetStateS2C(long pos, long coins, int[] prices, CabinetSlot[] slots,
                                   long cooldownUntil)
    implements CustomPacketPayload {

    public static final ResourceLocation ID =
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard_cabinet_state");
    public static final Type<KcardCabinetStateS2C> TYPE = new Type<>(ID);

    public static final int SLOTS = 6;

    /** 每人一次展示固定 24 小时（从首次放卡起算；换卡不重置）。 */
    public static final long DISPLAY_MS = 24L * 60L * 60L * 1000L;
    /** 展示结束（自然到期或主动取下）后的放置冷却：12 小时。 */
    public static final long COOLDOWN_MS = 12L * 60L * 60L * 1000L;

    /**
     * 一个展示位快照（与 mod BE 的 {@code KcardDisplayCabinetBlockEntity.Slot} 同构）。
     *
     * @param owner       租用者 gameId（金色铭牌）
     * @param cardId      展示卡 slug；空串 = 已租未放卡
     * @param fx          特效（10-10 批次九）：{@code ""|star|dot}，网站列已是此口径
     * @param expiresAt   到期时刻（epoch 毫秒；界面按本地时钟显示剩余天数）
     * @param pricePerDay 成交单价快照（K币/天）
     */
    public record CabinetSlot(String owner, String cardId, String level, String finish, String back,
                              String fx, long expiresAt, int pricePerDay) {}

    public KcardCabinetStateS2C {
        // 防御：异长一律补齐/截断到 6，编解码与下标访问永不出界
        int[] p = new int[SLOTS];
        System.arraycopy(prices, 0, p, 0, Math.min(prices.length, SLOTS));
        prices = p;
        CabinetSlot[] s = new CabinetSlot[SLOTS];
        System.arraycopy(slots, 0, s, 0, Math.min(slots.length, SLOTS));
        slots = s;
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, KcardCabinetStateS2C> CODEC =
        StreamCodec.of(
            (buf, p) -> {
                buf.writeLong(p.pos);
                buf.writeLong(p.coins);
                for (int i = 0; i < SLOTS; i++) {
                    buf.writeVarInt(p.prices[i]);
                }
                for (int i = 0; i < SLOTS; i++) {
                    CabinetSlot s = p.slots[i];
                    buf.writeBoolean(s != null);
                    if (s != null) {
                        buf.writeUtf(s.owner);
                        buf.writeUtf(s.cardId);
                        buf.writeUtf(s.level);
                        buf.writeUtf(s.finish);
                        buf.writeUtf(s.back);
                        buf.writeUtf(s.fx == null ? "" : s.fx);
                        buf.writeLong(s.expiresAt);
                        buf.writeVarInt(s.pricePerDay);
                    }
                }
                buf.writeLong(p.cooldownUntil);
            },
            buf -> {
                long pos = buf.readLong();
                long coins = buf.readLong();
                int[] prices = new int[SLOTS];
                for (int i = 0; i < SLOTS; i++) {
                    prices[i] = buf.readVarInt();
                }
                CabinetSlot[] slots = new CabinetSlot[SLOTS];
                for (int i = 0; i < SLOTS; i++) {
                    if (buf.readBoolean()) {
                        slots[i] = new CabinetSlot(buf.readUtf(), buf.readUtf(), buf.readUtf(),
                            buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readLong(), buf.readVarInt());
                    }
                }
                long cooldownUntil = buf.readLong();
                return new KcardCabinetStateS2C(pos, coins, prices, slots, cooldownUntil);
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** payload 类型注册（双侧！客户端要解码——缺一即收包崩）。 */
    public static void register() {
        PayloadTypeRegistry.playS2C().register(TYPE, CODEC);
    }
}
