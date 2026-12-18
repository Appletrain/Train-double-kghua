package com.cowboymod.grenade.client;

import com.cowboymod.grenade.YuebingGrenade;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * 玥饼手雷的第三人称状态机（3.4.89 按作者 2026-11-11 重制模型重写）。
 *
 * <p>用户口径（逐条）：
 * <ul>
 *   <li>拿出 = 固定 {@code 手持}；</li>
 *   <li>右键起手 = {@code 蓄力开始}（0.66667s 一次性）；</li>
 *   <li>蓄力中 = {@code 蓄力持续}（1s 循环）；</li>
 *   <li>松手 = <b>立刻</b>{@code 扔出}（0.5s 一次性）；</li>
 *   <li>飞行 = {@code 空中飞行}（{@link com.cowboymod.mixin.client.YuebingThrownItemMixin}）；</li>
 *   <li>爆炸 = {@code 爆炸}（{@link YuebingBoomRenderer}）。</li>
 * </ul>
 *
 * <p><b>各段长度直接取 txt 的 {@code # anim}</b>，只有「蓄力开始→蓄力持续」的分界写在常量里
 * （状态机需要知道何时切换，避免每帧读模型）。
 *
 * <p><b>为什么「扔出」要粘滞</b>：上游 {@code GrenadeItem.onStoppedUsing} 在造完投掷物后
 * 立刻 {@code ItemStack.shrink(...)}，手上那股手雷**当场消失**。若按「主手是不是玥饼手雷」
 * 判定，扔出段永远画不出来（手已经空了）。所以状态机缓存「上一次是否在蓄力」，
 * 松手瞬间记一个 {@code THROW_START} 时间戳，之后 0.5s 内不管手上有没有东西都继续画扔出段。
 *
 * <p><b>计时为什么自己数</b>：{@code LivingEntity.useItemRemaining} 只在服务端递减，
 * 客户端只拿到「正在使用」的 metadata 布尔位。所以这里对**所有玩家**（含本人）统一用
 * {@code ClientLevel.getGameTime()} 记「第一次看到 isUsingItem 为真的 tick」，
 * 再做 {@code (now − start + partialTick) / 20}。本地玩家右键当帧就为真
 * （{@code MultiPlayerGameMode.useItem} 会先本地预测跑一遍 {@code ItemStack.use}），
 * 所以本人也是零延迟起播。
 *
 * <p><b>皮肤隔离</b>：主手不是玥饼手雷且不在扔出粘滞窗口 → 返回 null，
 * 手臂/模型/手持物全部走原版。
 */
public final class YuebingAnimClient {

    public static final ResourceLocation HOLD = model("yuebing_grenade_hold.txt");
    public static final ResourceLocation CHARGE_START = model("yuebing_grenade_charge_start.txt");
    public static final ResourceLocation CHARGE_LOOP = model("yuebing_grenade_charge_loop.txt");
    public static final ResourceLocation THROW = model("yuebing_grenade_throw.txt");
    public static final ResourceLocation FLY = model("yuebing_grenade_fly.txt");
    public static final ResourceLocation BOOM = model("yuebing_grenade_boom.txt");

    /** 起手段时长（秒）= {@code yuebing_grenade_charge_start.txt} 的 {@code # anim} 长度。 */
    private static final float CHARGE_START_SECONDS = 0.66667F;
    /** 循环段时长（秒）= {@code yuebing_grenade_charge_loop.txt} 的 {@code # anim} 长度。 */
    private static final float CHARGE_LOOP_SECONDS = 1.0F;
    /** 扔出段时长（秒）= {@code yuebing_grenade_throw.txt} 的 {@code # anim} 长度。 */
    private static final float THROW_SECONDS = 0.5F;
    /** 扔出粘滞窗口（tick）——与 {@link #THROW_SECONDS} 对齐，宁长勿短（末尾键到点就停住了）。 */
    private static final long THROW_TICKS = (long) Math.ceil(THROW_SECONDS * 20.0F);

    /** 一段动画：用哪个模型 + 播到第几秒。 */
    public record ModelPose(ResourceLocation model, float t) {}

    /** 玩家 UUID → 「第一次看到他在蓄力」的 gameTime。 */
    private static final Map<UUID, Long> USE_START = new HashMap<>();
    /** 玩家 UUID → 「刚松手」的 gameTime（扔出粘滞窗口）。 */
    private static final Map<UUID, Long> THROW_START = new HashMap<>();
    /**
     * 实体 id → 本帧插值。物品渲染层（{@code ItemInHandLayer}）拿不到 partialTick，
     * 由手臂姿态回调 每帧写一份（与 kg 左轮 / K剑 同一套做法）。
     */
    private static final Map<Integer, Float> PARTIAL = new HashMap<>();

    private static ClientLevel lastLevel;

    private YuebingAnimClient() {}

    private static ResourceLocation model(String name) {
        return ResourceLocation.fromNamespaceAndPath("western_cowboy", name);
    }

    /** 客户端启动时后台预载 6 段模型，避免第一次拿出/投掷卡帧。 */
    public static void preload() {
        for (ResourceLocation rl : new ResourceLocation[]{HOLD, CHARGE_START, CHARGE_LOOP,
                THROW, FLY, BOOM}) {
            NpcModelData.get(rl);
        }
    }

    /** 手臂姿态回调 每帧写入（渲染插值 = ageInTicks − tickCount）。 */
    public static void setPartialTick(int entityId, float partialTick) {
        PARTIAL.put(entityId, partialTick);
    }

    public static float partialTick(int entityId) {
        Float f = PARTIAL.get(entityId);
        return f == null ? 0.0F : f;
    }

    /**
     * 每客户端 tick：推进「蓄力 → 扔出」的状态迁移。
     *
     * <p>放在 tick 而不是渲染里做迁移，是因为一帧里 {@code setupAnim}（手臂）和
     * {@code ItemInHandLayer}（手雷）都会读状态；谁先谁后不该影响结果。
     */
    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != lastLevel) {
            clear();
            lastLevel = mc.level;
        }
        ClientLevel level = mc.level;
        if (level == null) return;

        long now = level.getGameTime();
        for (AbstractClientPlayer player : level.players()) {
            UUID id = player.getUUID();
            if (isCharging(player)) {
                USE_START.putIfAbsent(id, now);
                THROW_START.remove(id);
            } else if (USE_START.remove(id) != null
                    && (player.getMainHandItem().isEmpty()
                        || YuebingGrenade.isYuebing(player.getMainHandItem()))) {
                // 松手：起扔出段。上游与此同时把手上那股东西扣掉了（stack 空了），
                // 所以这一段只能靠时间戳画，不能靠「手上有没有雷」。
                // 剩下的「非空且不是玥饼」= 蓄力中滚轮换成别的物品 —— 不播扔出（否则会凭空扔一下）。
                THROW_START.put(id, now);
            }
        }
        for (Iterator<Map.Entry<UUID, Long>> it = THROW_START.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Long> entry = it.next();
            if (now - entry.getValue() > THROW_TICKS
                    || level.getPlayerByUUID(entry.getKey()) == null) {
                it.remove();
            }
        }
        // 中途退出/换维度后残留的蓄力计时也一起收掉（否则他再进来会白播一段扔出）
        USE_START.keySet().removeIf(id -> level.getPlayerByUUID(id) == null);
    }

    /** 主手是玥饼手雷、并且正在用主手蓄力。 */
    private static boolean isCharging(Player player) {
        return player.isUsingItem()
                && player.getUsedItemHand() == InteractionHand.MAIN_HAND
                && YuebingGrenade.isYuebing(player.getMainHandItem());
    }

    /**
     * 当前该播的模型；不该画（不是本地/远程的玥饼状态）返回 null（原版照旧）。
     *
     * @param partialTick 帧内插值（0..1），让蓄力进度按帧平滑而不是 20Hz 台阶
     */
    public static ModelPose poseOf(AbstractClientPlayer player, float partialTick) {
        if (player == null) return null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;

        long now = mc.level.getGameTime();
        Long throwStart = THROW_START.get(player.getUUID());
        if (throwStart != null) {
            return new ModelPose(THROW, Math.max(0F, (now - throwStart + partialTick) / 20.0F));
        }

        if (!YuebingGrenade.isYuebing(player.getMainHandItem())) return null;

        Long start = USE_START.get(player.getUUID());
        if (start == null || !isCharging(player)) {
            return new ModelPose(HOLD, 0F);
        }
        float elapsed = Math.max(0F, (now - start + partialTick) / 20.0F);
        if (elapsed < CHARGE_START_SECONDS) {
            return new ModelPose(CHARGE_START, elapsed);
        }
        return new ModelPose(CHARGE_LOOP,
                (elapsed - CHARGE_START_SECONDS) % CHARGE_LOOP_SECONDS);
    }

    /** 该玩家此刻是否画着我们烘焙的作者骨架（第三人称手臂/手雷据此接管）。 */
    public static boolean hasPose(Player player) {
        if (!(player instanceof AbstractClientPlayer client)) return false;
        ModelPose pose = poseOf(client, 0.0F);
        return pose != null && !NpcModelData.get(pose.model()).isEmpty();
    }

    public static void clear() {
        USE_START.clear();
        THROW_START.clear();
        PARTIAL.clear();
        lastLevel = null;
    }
}
