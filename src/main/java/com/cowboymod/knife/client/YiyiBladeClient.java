package com.cowboymod.knife.client;

import com.cowboymod.knife.YiyiBlade;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.Collections;
import java.util.Map;

/**
 * 「一一刃」第一人称入口（3.4.73；3.4.88 状态机迁到 {@link YiyiBladeAnim}）。
 *
 * <p>用户口径（2026-11-04 第二版）：
 * <ul>
 *   <li>拿出刀 → 播「拿出」一次（2.0s），然后一直循环「手持」（2.08333s）；</li>
 *   <li>右键长按举刀 → 先播「举刀」一次（0.33333s），然后循环「举刀持续」（1.04167s）；</li>
 *   <li>松手放刀 → 播「落刀」一次（4.79167s），播完回「手持」循环；</li>
 *   <li><b>左键攻击 → 播「左键」一次（5.0s），播完回「手持」循环</b>。</li>
 * </ul>
 *
 * <p><b>3.4.88 起状态机由 {@link YiyiBladeAnim} 按实体 id 统一推进</b>：第一人称与第三人称
 * （F5 自看 / 别人眼里）读同一份状态，不会各说各话。本类只负责「仅本地玩家 + 第一人称」的
 * 过滤，以及 {@link ViewmodelSkin} 的皮肤注册信息。
 *
 * <p>用户 2026-11-11 追加：举刀会直接打断左键动作（见 {@link YiyiBladeAnim} 的 tick 顺序）。
 *
 * <p><b>{@link #extraSwingPivot()} 返回 null</b>：作者的「左键」本身就是完整一击，
 * 再叠原版 {@code getAttackAnim} 的下劈会变成两倍幅度（与一一圣刃同一口径）。
 */
public final class YiyiBladeClient implements ViewmodelSkin {

    public static final YiyiBladeClient INSTANCE = new YiyiBladeClient();

    public static final ResourceLocation HOLD = id("yiyi_blade_hold.txt");
    public static final ResourceLocation DRAW = id("yiyi_blade_draw.txt");
    public static final ResourceLocation RAISE = id("yiyi_blade_raise.txt");
    public static final ResourceLocation RAISE_LOOP = id("yiyi_blade_raise_loop.txt");
    public static final ResourceLocation LOWER = id("yiyi_blade_lower.txt");
    public static final ResourceLocation ATTACK = id("yiyi_blade_attack.txt");

    /** 各段时长（秒），与烘焙 txt 的 {@code # anim} 一致；改动画必须同步改这里。 */
    public static final float DRAW_LEN = 2.0F;
    public static final float HOLD_LEN = 2.08333F;
    public static final float RAISE_LEN = 0.33333F;
    public static final float RAISE_LOOP_LEN = 1.04167F;
    public static final float LOWER_LEN = 4.79167F;
    public static final float ATTACK_LEN = 5.0F;

    /** 刀身：259×2590 的 10 帧长条，源 bbmodel 的 fps = 10。 */
    public static final ResourceLocation BLADE =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "textures/entity/yiyi_blade_blade.png");
    public static final FrameTex BLADE_TEX = new FrameTex(10, 10.0F);
    /** 逐帧贴图表（预先建好：{@link #animatedTextures()} 每帧都会取，别在热路径里 new）。 */
    private static final Map<ResourceLocation, FrameTex> ANIMATED =
            Collections.singletonMap(BLADE, BLADE_TEX);

    private YiyiBladeClient() {}

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("western_cowboy", path);
    }

    // ────────────────────────── ViewmodelSkin ──────────────────────────

    @Override
    public String id() {
        return YiyiBlade.ENTRY;
    }

    @Override
    public boolean owns(ItemStack stack) {
        return YiyiBlade.isYiyiBlade(stack);
    }

    @Override
    public Clip clip(AbstractClientPlayer player, float partialTick) {
        return currentClip(player, partialTick);
    }

    @Override
    public Map<ResourceLocation, FrameTex> animatedTextures() {
        return ANIMATED;
    }

    @Override
    public boolean hidesRightArm() {
        return true;
    }

    @Override
    public float[] extraSwingPivot() {
        return null;   // 「左键」已含完整一击，不叠原版下劈
    }

    // ────────────────────────── 注册 / 预载 ──────────────────────────

    public static void preload() {
        NpcModelData.get(HOLD);
        NpcModelData.get(DRAW);
        NpcModelData.get(RAISE);
        NpcModelData.get(RAISE_LOOP);
        NpcModelData.get(LOWER);
        NpcModelData.get(ATTACK);
    }

    public static void register() {
        YiyiBladeAnim.register();
    }

    /**
     * 第一人称当前该画哪段；不是本地玩家的「一一刃」返回 {@code null}（原版照旧）。
     *
     * <p>返回 null 的三种情况：不是本地玩家 / 主手不是这张刀皮 / 正在开镜
     * （原版开镜也会隐藏手部，这里保持一致）。
     */
    public static Clip currentClip(AbstractClientPlayer player, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != player || mc.level == null) return null;
        if (player.isScoping()) return null;
        if (!YiyiBlade.isYiyiBlade(player.getMainHandItem())) return null;
        return YiyiBladeAnim.clip(player, partialTick);
    }
}
