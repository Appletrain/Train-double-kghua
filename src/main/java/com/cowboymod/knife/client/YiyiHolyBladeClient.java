package com.cowboymod.knife.client;

import com.cowboymod.knife.YiyiHolyBlade;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「一一圣刃」（球棒皮）第一人称入口（3.4.72；3.4.88 状态机迁到 {@link YiyiHolyBladeAnim}）。
 *
 * <p>用户口径（2026-11-04）：
 * <ul>
 *   <li>拿出球棒 → 播「拿出球棒」一次（0.5s），然后一直循环「待机」（1.20833s）；</li>
 *   <li>挥动（左键）→ 播「挥动球棒」一次（1.0s），播完回「待机」循环。</li>
 * </ul>
 *
 * <p><b>为什么挥动用 {@code swinging} 而不是 {@code isUsingItem}</b>：球棒是攻击武器，
 * 左键触发 {@code LivingEntity.swingHand}，原版把 {@code swingTime} 从 −1 起算、
 * {@code swinging} 置真；这里取「起始两 tick」当上升沿，挥动结束后 {@code swinging} 自然回落，
 * 下一次攻击能再次命中（与 {@code WardenSoundLedger} 的判定口径一致）。
 *
 * <p><b>3.4.88 起状态机由 {@link YiyiHolyBladeAnim} 按实体 id 统一推进</b>：第一人称与
 * 第三人称（F5 自看 / 别人眼里）读同一份状态。
 *
 * <p><b>{@link #extraSwingPivot()} 返回 null</b>：作者的「挥动球棒」本身就是完整一击，
 * 再叠原版 {@code getAttackAnim} 的下劈会变成两倍幅度。
 *
 * <p>一一圣刃是<b>双手</b>握棒，所以身体模型上左右臂都要藏（{@link #hidesLeftArm()}）。
 */
public final class YiyiHolyBladeClient implements ViewmodelSkin {

    public static final YiyiHolyBladeClient INSTANCE = new YiyiHolyBladeClient();

    public static final ResourceLocation IDLE = id("yiyi_holy_blade_idle.txt");
    public static final ResourceLocation DRAW = id("yiyi_holy_blade_draw.txt");
    public static final ResourceLocation SWING = id("yiyi_holy_blade_swing.txt");

    /** 各段时长（秒），与烘焙 txt 的 {@code # anim} 一致；改动画必须同步改这里。 */
    public static final float DRAW_LEN = 0.5F;
    public static final float IDLE_LEN = 1.20833F;
    public static final float SWING_LEN = 1.0F;

    /** 逐帧贴片（帧数/fps 全部取自源 bbmodel 的 textures[].fps）。 */
    public static final ResourceLocation FACE_A =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "textures/entity/yiyi_holy_blade_face_a.png");
    public static final ResourceLocation FACE_B =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "textures/entity/yiyi_holy_blade_face_b.png");
    public static final ResourceLocation FX =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "textures/entity/yiyi_holy_blade_fx.png");

    public static final FrameTex FACE_A_TEX = new FrameTex(10, 8.33333F);
    public static final FrameTex FACE_B_TEX = new FrameTex(9, 7.14286F);
    public static final FrameTex FX_TEX = new FrameTex(24, 20.0F);

    /** 逐帧贴图表（预先建好：{@link #animatedTextures()} 每帧都会取，别在热路径里 new）。 */
    private static final Map<ResourceLocation, FrameTex> ANIMATED = buildAnimated();

    private YiyiHolyBladeClient() {}

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("western_cowboy", path);
    }

    // ────────────────────────── ViewmodelSkin ──────────────────────────

    @Override
    public String id() {
        return YiyiHolyBlade.ENTRY;
    }

    @Override
    public boolean owns(ItemStack stack) {
        return YiyiHolyBlade.isYiyiHolyBlade(stack);
    }

    @Override
    public Clip clip(AbstractClientPlayer player, float partialTick) {
        return currentClip(player, partialTick);
    }

    @Override
    public Map<ResourceLocation, FrameTex> animatedTextures() {
        return ANIMATED;
    }

    private static Map<ResourceLocation, FrameTex> buildAnimated() {
        Map<ResourceLocation, FrameTex> map = new LinkedHashMap<>();
        map.put(FACE_A, FACE_A_TEX);
        map.put(FACE_B, FACE_B_TEX);
        map.put(FX, FX_TEX);
        return java.util.Collections.unmodifiableMap(map);
    }

    @Override
    public boolean hidesRightArm() {
        return true;
    }

    @Override
    public boolean hidesLeftArm() {
        return true;
    }

    @Override
    public float[] extraSwingPivot() {
        return null;   // 「挥动球棒」已含完整一击，不叠原版下劈
    }

    // ────────────────────────── 注册 / 预载 ──────────────────────────

    public static void preload() {
        NpcModelData.get(IDLE);
        NpcModelData.get(DRAW);
        NpcModelData.get(SWING);
    }

    public static void register() {
        YiyiHolyBladeAnim.register();
    }

    /**
     * 第一人称当前该画哪段；不是本地玩家的「一一圣刃」返回 {@code null}（原版照旧）。
     *
     * <p>返回 null 的三种情况：不是本地玩家 / 主手不是这张球棒皮 / 正在开镜。
     */
    public static Clip currentClip(AbstractClientPlayer player, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != player || mc.level == null) return null;
        if (player.isScoping()) return null;
        if (!YiyiHolyBlade.isYiyiHolyBlade(player.getMainHandItem())) return null;
        return YiyiHolyBladeAnim.clip(player, partialTick);
    }
}
