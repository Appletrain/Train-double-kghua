package com.cowboymod.warden;

import io.wifi.starrailexpress.api.RoleComponent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.ladysnake.cca.api.v3.component.ComponentKey;
import org.ladysnake.cca.api.v3.component.sync.AutoSyncedComponent;
import org.ladysnake.cca.api.v3.component.tick.ServerTickingComponent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 监守者状态（CCA，仅同步给本人）。
 *
 * 服务端权威字段：愤怒、耳朵等级、尖啸体（实体 UUID / 位置 / 储存愤怒）、
 * 共鸣演出窗口、深暗回响待扫描时刻、显形表、商店购买冷却。
 * 客户端只依赖：anger / shriekerAnger / shriekerId（HUD），其余表现走 WardenHudPayload。
 */
public class WardenPlayerComponent implements RoleComponent, AutoSyncedComponent, ServerTickingComponent {
    private final Player player;

    /** 本局开局总人数 N（固定值，含监守者本人；见方案 §0.1-1） */
    private int rosterSize;
    /** 本体愤怒（无上限，下限 0） */
    private double anger;
    /** 耳朵购买次数 */
    private int earLevel;
    /** 当前尖啸体实体 UUID（无则 null） */
    private UUID shriekerId;
    /** 尖啸体位置（实体卸载兜底） */
    private BlockPos shriekerPos;
    /** 尖啸体储存愤怒，不衰减，无上限（共鸣结束时全额转移） */
    private double shriekerAnger;
    /** 共鸣演出结束时刻（gameTime；0 = 不在演出） */
    private long resonanceEndTick;
    /** 共鸣施放瞬间的脚底位置（仅服务端；演出结束在原地补放尖啸体） */
    private BlockPos resonanceOriginPos;
    /** 深暗回响扫描（可叠加；仅服务端使用） */
    private final List<EchoScan> echoScans = new ArrayList<>();
    /** 显形到期表（目标 UUID → gameTime；仅服务端 + 定期下发） */
    private final Map<UUID, Long> revealedUntil = new HashMap<>();
    /**
     * 外部来源的加速效果记录（等级 → 到期 gameTime；仅服务端）。
     * 3.4.43：愤怒档位的加速改为「在原有加速等级上叠加」，靠这张表把外部等级与
     * 本模组提供的加成区分开（外部等级由 {@code WardenSpeedMixin} 记录）。
     */
    private final Map<Integer, Long> externalSpeedUntil = new HashMap<>();
    /** 上一次由本模组给出的加速总等级（0 = 未给；仅服务端，用于识别未记录的外部更高等级）。 */
    private int appliedSpeedLevel;

    /** 一次深暗回响：施放点固定，检查按波前到达 tick 排队。 */
    public static final class EchoScan {
        public final Vec3 center;
        public final long startTick;
        public final List<EchoCheck> pending = new ArrayList<>();
        public int revealed;
        public boolean sniffed;

        public EchoScan(Vec3 center, long startTick, List<EchoCheck> checks) {
            this.center = center;
            this.startTick = startTick;
            this.pending.addAll(checks);
        }
    }

    /**
     * 单个目标的检查。第一轮窗口 [dueTick - 10, dueTick]（波前到达前 0.5s）；
     * 若第一轮没听到声音，再排一轮 {@code secondRound=true}、dueTick + 10（窗口 [dueTick, dueTick + 10]）。
     */
    public record EchoCheck(UUID target, long dueTick, long earliestSoundTick, boolean secondRound) {}

    /**
     * 商店购买冷却（gameTime）。3.4.37 起随组件同步给本人：
     * 商店图标冷却罩与悬停剩余秒数都用它（深暗之域不在此列，直接走熄灯冷却）。
     */
    private long armBuyReadyAt;
    private long rageReadyAt;
    private long shriekerReadyAt;
    /** 幽匿声爆购买冷却（gameTime；3.4.39 起固定 300s；3.4.45 改为专属蓄力武器，仍 300s） */
    private long sonicBombReadyAt;
    /** 手臂攻击冷却（gameTime；所有手臂共享，仅服务端） */
    private long armAttackReadyAt;

    public WardenPlayerComponent(Player player) {
        this.player = player;
    }

    public static ComponentKey<WardenPlayerComponent> key() {
        return WardenComponents.key();
    }

    public static WardenPlayerComponent get(Player player) {
        return key().get(player);
    }

    public static WardenPlayerComponent getOrNull(Player player) {
        return key().maybeGet(player).orElse(null);
    }

    public void sync() {
        key().sync(this.player);
    }

    @Override
    public Player getPlayer() {
        return this.player;
    }

    @Override
    public void init() {
        resetFields();
        sync();
    }

    @Override
    public void clear() {
        // 回合开始/结束时由 RoleMethodDispatcher 统一调用：先清理世界侧资源（尖啸体/黑暗/共鸣），再清空字段
        if (this.player instanceof ServerPlayer serverPlayer) {
            WardenRuntime.cleanup(serverPlayer, this);
        }
        resetFields();
        sync();
    }

    private void resetFields() {
        this.rosterSize = 0;
        this.anger = 0.0D;
        this.earLevel = 0;
        this.shriekerId = null;
        this.shriekerPos = null;
        this.shriekerAnger = 0.0D;
        this.resonanceEndTick = 0L;
        this.resonanceOriginPos = null;
        this.echoScans.clear();
        this.revealedUntil.clear();
        this.externalSpeedUntil.clear();
        this.appliedSpeedLevel = 0;
        this.armBuyReadyAt = 0L;
        this.rageReadyAt = 0L;
        this.shriekerReadyAt = 0L;
        this.sonicBombReadyAt = 0L;
        this.armAttackReadyAt = 0L;
    }

    @Override
    public void serverTick() {
        // 主要逻辑在 WardenServerTick（全局单一入口）；这里只做过期清理，避免每玩家重复扫描
        if (!this.revealedUntil.isEmpty()) {
            long now = now();
            this.revealedUntil.values().removeIf(until -> until <= now);
        }
    }

    @Override
    public boolean shouldSyncWith(ServerPlayer target) {
        return this.player == target;
    }

    @Override
    public void writeToSyncNbt(@NotNull CompoundTag tag, @NotNull HolderLookup.Provider registryLookup) {
        tag.putInt("rosterSize", this.rosterSize);
        tag.putDouble("anger", this.anger);
        tag.putInt("earLevel", this.earLevel);
        tag.putDouble("shriekerAnger", this.shriekerAnger);
        tag.putBoolean("hasShrieker", this.shriekerId != null);
        if (this.shriekerId != null) tag.putString("shriekerId", this.shriekerId.toString());
        if (this.shriekerPos != null) tag.putLong("shriekerPos", this.shriekerPos.asLong());
        tag.putLong("resonanceEndTick", this.resonanceEndTick);
        // 3.4.37：商店购买冷却同步给本人（商店里的冷却罩/悬停秒数）
        tag.putLong("armBuyReadyAt", this.armBuyReadyAt);
        tag.putLong("rageReadyAt", this.rageReadyAt);
        tag.putLong("shriekerReadyAt", this.shriekerReadyAt);
        tag.putLong("sonicBombReadyAt", this.sonicBombReadyAt);
    }

    @Override
    public void readFromSyncNbt(@NotNull CompoundTag tag, @NotNull HolderLookup.Provider registryLookup) {
        this.rosterSize = tag.getInt("rosterSize");
        this.anger = tag.getDouble("anger");
        this.earLevel = tag.getInt("earLevel");
        this.shriekerAnger = tag.getDouble("shriekerAnger");
        this.shriekerId = tag.contains("shriekerId") ? parseUuid(tag.getString("shriekerId")) : null;
        this.shriekerPos = tag.contains("shriekerPos") ? BlockPos.of(tag.getLong("shriekerPos")) : null;
        this.resonanceEndTick = tag.getLong("resonanceEndTick");
        this.armBuyReadyAt = tag.getLong("armBuyReadyAt");
        this.rageReadyAt = tag.getLong("rageReadyAt");
        this.shriekerReadyAt = tag.getLong("shriekerReadyAt");
        this.sonicBombReadyAt = tag.getLong("sonicBombReadyAt");
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    // ---- 时间基准 ----

    public long now() {
        if (this.player.level() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            return serverLevel.getGameTime();
        }
        return this.player.level().getGameTime();
    }

    // ---- 愤怒 ----

    public double getAnger() { return this.anger; }

    public void setAnger(double value) {
        this.anger = Math.max(0.0D, value);
        sync();
    }

    public void addAnger(double delta) {
        setAnger(this.anger + delta);
    }

    public int getRosterSize() { return this.rosterSize; }

    public void setRosterSize(int value) {
        this.rosterSize = Math.max(0, value);
        sync();
    }

    // ---- 耳朵 ----

    public int getEarLevel() { return this.earLevel; }

    public void addEarLevel() {
        this.earLevel++;
        sync();
    }

    public double largeRadius() {
        return WardenConstants.BASE_LARGE_RADIUS + this.earLevel * WardenConstants.EAR_LARGE_BONUS;
    }

    public double smallRadius() {
        return WardenConstants.BASE_SMALL_RADIUS + this.earLevel * WardenConstants.EAR_SMALL_BONUS;
    }

    // ---- 尖啸体 ----

    public UUID getShriekerId() { return this.shriekerId; }
    public BlockPos getShriekerPos() { return this.shriekerPos; }
    public double getShriekerAnger() { return this.shriekerAnger; }

    public boolean hasShrieker() {
        return this.shriekerId != null;
    }

    public void setShrieker(UUID id, BlockPos pos) {
        this.shriekerId = id;
        this.shriekerPos = pos;
        this.shriekerAnger = 0.0D;
        sync();
    }

    public void clearShrieker() {
        this.shriekerId = null;
        this.shriekerPos = null;
        this.shriekerAnger = 0.0D;
        sync();
    }

    /**
     * 只摘掉尖啸体（id/坐标），保留已储存愤怒。
     * 3.4.20：共鸣演出开始的瞬间尖啸体就要消失，但演出结束仍按施法瞬间的
     * 储存愤怒结算——所以不能走 {@link #clearShrieker()} 把愤怒一并清零。
     */
    public void detachShrieker() {
        this.shriekerId = null;
        this.shriekerPos = null;
        sync();
    }

    public void addShriekerAnger(double delta) {
        // 3.4.37 用户口径：尖啸体最多攒到 300（攒满才会触发全体动画）。
        this.shriekerAnger = Math.min(WardenConstants.SHRIEKER_ANGER_MAX,
                Math.max(0.0D, this.shriekerAnger + delta));
        sync();
    }

    public void takeShriekerAnger() {
        this.anger = Math.max(0.0D, this.anger + this.shriekerAnger);
        this.shriekerAnger = 0.0D;
        sync();
    }

    // ---- 无敌 ----

    /** 愤怒 ≥600：无敌（3.4.9 起取代旧临时护盾；愤怒跌破 600 立即失去） */
    public boolean isInvincible() {
        return this.anger >= WardenConstants.INVINCIBLE_ANGER;
    }

    // ---- 共鸣 ----

    public boolean isResonating() {
        return this.resonanceEndTick > 0L;
    }

    public long getResonanceEndTick() { return this.resonanceEndTick; }

    public void startResonance(long endTick) {
        this.resonanceEndTick = endTick;
        sync();
    }

    public void stopResonance() {
        this.resonanceEndTick = 0L;
        sync();
    }

    /** 共鸣施放瞬间的位置（仅服务端，不参与同步）：演出结束在原地补放尖啸体。 */
    public BlockPos getResonanceOriginPos() { return this.resonanceOriginPos; }

    public void setResonanceOriginPos(BlockPos pos) { this.resonanceOriginPos = pos; }

    // ---- 深暗回响 ----

    public void queueEchoScan(Vec3 center, long now, List<EchoCheck> checks) {
        this.echoScans.add(new EchoScan(center, now, checks));
    }

    public List<EchoScan> echoScans() {
        return this.echoScans;
    }

    /** 死亡/回合结束：停止所有扫描（仅服务端状态，不需要 sync）。 */
    public void clearEchoScans() {
        this.echoScans.clear();
    }

    // ---- 加速效果叠加（3.4.43） ----

    /** 外部来源加速等级 → 到期 gameTime（仅服务端）。 */
    public Map<Integer, Long> externalSpeedUntil() {
        return this.externalSpeedUntil;
    }

    public int getAppliedSpeedLevel() {
        return this.appliedSpeedLevel;
    }

    public void setAppliedSpeedLevel(int level) {
        this.appliedSpeedLevel = level;
    }

    // ---- 显形 ----

    public void reveal(UUID target, int ticks) {
        this.revealedUntil.put(target, now() + ticks);
    }

    public boolean isRevealed(UUID target) {
        Long until = this.revealedUntil.get(target);
        return until != null && until > now();
    }

    public long revealRemaining(UUID target) {
        Long until = this.revealedUntil.get(target);
        return until == null ? 0L : Math.max(0L, until - now());
    }

    public Map<UUID, Long> revealedUntilMap() {
        return this.revealedUntil;
    }

    // ---- 商店购买冷却 ----

    public long getArmBuyReadyAt() { return this.armBuyReadyAt; }
    public void setArmBuyReadyAt(long tick) { this.armBuyReadyAt = tick; sync(); }

    public long getRageReadyAt() { return this.rageReadyAt; }
    public void setRageReadyAt(long tick) { this.rageReadyAt = tick; sync(); }

    public long getShriekerReadyAt() { return this.shriekerReadyAt; }
    public void setShriekerReadyAt(long tick) { this.shriekerReadyAt = tick; sync(); }

    public long getSonicBombReadyAt() { return this.sonicBombReadyAt; }
    public void setSonicBombReadyAt(long tick) { this.sonicBombReadyAt = tick; sync(); }

    /** 手臂攻击冷却（所有手臂共用一套，不占用原版 ItemCooldowns，避免挡住商店购买） */
    public long getArmAttackReadyAt() { return this.armAttackReadyAt; }
    public void setArmAttackReadyAt(long tick) { this.armAttackReadyAt = tick; }

    @Override
    public void writeToNbt(@NotNull CompoundTag tag, @NotNull HolderLookup.Provider registryLookup) {
        // 跨存档持久化不保留局内状态（NEVER_COPY + 每局 init）
    }

    @Override
    public void readFromNbt(@NotNull CompoundTag tag, @NotNull HolderLookup.Provider registryLookup) {
        // 同上
    }
}
