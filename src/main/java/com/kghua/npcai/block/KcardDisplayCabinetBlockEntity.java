package com.kghua.npcai.block;

import com.kghua.npcai.NpcAiMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * K卡展示柜方块实体（10-06 展示柜重置：纯渲染锚点 → <b>有状态</b>，本项目首个状态化 BE）。
 *
 * <p>状态 = 六个展示位（0/1/2 上层左中右、3/4/5 下层左中右）。每位的租用与展示卡的真源
 * 都在网站（K币扣款/持有校验），本 BE 只是「世界里的投影」：网站 ack 后由服务端写入并广播。
 *
 * <p>同步纪律（三层缺一客户端槽位就消失——原版标准写法，1.21.1 实证：
 * 客户端 {@code ClientPacketListener.handleBlockEntityData → BlockEntity.loadWithComponents →
 * loadAdditional}）：
 * <ol>
 *   <li>{@link #getUpdateTag} = saveWithoutMetadata（区块初次下发/跟随广播）；</li>
 *   <li>{@link #getUpdatePacket} = ClientboundBlockEntityDataPacket.create（点位更新）；</li>
 *   <li>服务端每次改动 {@code setSlot}：setChanged + level.sendBlockUpdated（触发广播）。</li>
 * </ol>
 *
 * <p>过期双保险：服务端 ticker 每 20t 清过期槽并广播；客户端渲染另按本地时钟判
 * {@code now >= expiresAt} 直接不画（防掉包/卡同步）。
 */
public class KcardDisplayCabinetBlockEntity extends BlockEntity {

    /** 展示位数量（0/1/2 上层、3/4/5 下层；价格 [10,15,10,5,5,5] K币/天）。 */
    public static final int SLOTS = 6;

    /**
     * 一个展示位（null = 空位）。
     *
     * @param owner       租用者 gameId（铭牌显示的持有者）
     * @param cardId      展示卡（网站卡 slug；展示不冻结持有、不影响召唤/装备）
     * @param level       卡等级（mod 现役全 legendary；保留字段随网站下发）
     * @param finish      烫色
     * @param back        卡背
     * @param fx          特效（10-10 批次九）：{@code ""|star|dot}；旧存档缺字段读为 ""
     * @param expiresAt   到期时刻（epoch 毫秒；到期惰性释放，挖柜退款按剩余整天 ceil）
     * @param pricePerDay 成交单价快照（K币/天；仅供展示/对账，退款计价在网站）
     */
    public record Slot(String owner, String cardId, String level, String finish, String back,
                       String fx, long expiresAt, int pricePerDay) {
        public boolean expiredAt(long nowMs) {
            return nowMs >= expiresAt;
        }
    }

    private final Slot[] slots = new Slot[SLOTS];

    public KcardDisplayCabinetBlockEntity(BlockPos pos, BlockState state) {
        super(NpcAiMod.KCARD_DISPLAY_CABINET_BE, pos, state);
    }

    @Nullable
    public Slot slot(int i) {
        return (i < 0 || i >= SLOTS) ? null : slots[i];
    }

    /**
     * 服务端权威写入（网站 ack 落点）：setChanged + 广播（三层同步纪律第 3 条）。
     * 客户端不应调用；渲染只读 {@link #slot(int)}。
     */
    public void setSlotAndSync(int i, @Nullable Slot s) {
        if (i < 0 || i >= SLOTS) return;
        slots[i] = s;
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_ALL);
        }
    }

    /** 服务端 ticker（方块注册）：每 20t 清一次过期槽并广播（客户端另有渲染侧判空双保险）。 */
    public static void serverTick(Level level, BlockPos pos, BlockState state, KcardDisplayCabinetBlockEntity be) {
        if (level.getGameTime() % 20L != 0L) return;
        long now = System.currentTimeMillis();
        for (int i = 0; i < SLOTS; i++) {
            Slot s = be.slots[i];
            if (s != null && s.expiredAt(now)) {
                be.setSlotAndSync(i, null);
            }
        }
    }

    // ---- NBT 持久化 + 同步（1.21.1：全部带 HolderLookup.Provider） ----

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ListTag list = new ListTag();
        for (int i = 0; i < SLOTS; i++) {
            Slot s = slots[i];
            if (s == null) continue;      // 空位不落盘（紧凑；读侧按 "i" 索引回填）
            CompoundTag c = new CompoundTag();
            c.putInt("i", i);
            c.putString("owner", s.owner());
            c.putString("card", s.cardId());
            c.putString("level", s.level());
            c.putString("finish", s.finish());
            c.putString("back", s.back());
            c.putString("fx", s.fx() == null ? "" : s.fx());
            c.putLong("expires", s.expiresAt());
            c.putInt("ppd", s.pricePerDay());
            list.add(c);
        }
        tag.put("slots", list);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        Arrays.fill(slots, null);
        ListTag list = tag.getList("slots", Tag.TAG_COMPOUND);
        for (int k = 0; k < list.size(); k++) {
            CompoundTag c = list.getCompound(k);
            int i = c.getInt("i");
            if (i < 0 || i >= SLOTS) continue;   // 脏数据单条跳过，不拖垮整柜
            String owner = c.getString("owner");
            String card = c.getString("card");
            if (owner.isEmpty() || card.isEmpty()) continue;   // 半截数据视为空位
            slots[i] = new Slot(owner, card, c.getString("level"), c.getString("finish"),
                c.getString("back"), c.getString("fx"), c.getLong("expires"), c.getInt("ppd"));
        }
    }

    /** 新区块下发/跟踪广播：带上全部展示位（默认实现返回空 tag——必须覆写，否则客户端全空）。 */
    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return saveWithoutMetadata(registries);
    }

    /** 点位更新包（setSlotAndSync → sendBlockUpdated 链路的载荷）。 */
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
