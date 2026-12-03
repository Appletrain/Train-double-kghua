package com.cowboymod.knife.client;

import com.cowboymod.knife.KgRevolver;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * kg 左轮（枪皮）的第一人称接管（3.4.80）。
 *
 * <p>本类只做「我该画哪一段、哪里冒烟」这两件事；时间推进与音效调度都在
 * {@link KgRevolverAnim}（它同时供第三人称用）。
 *
 * <p><b>双手</b>：作者把左轮挂在 {@code Right Arm} 下、左臂也有关键帧（装弹时扶枪），
 * 所以 {@link #hidesRightArm()} / {@link #hidesLeftArm()} 都返回 true —— 第一人称 + FPM 时
 * 身体模型上的两条胳膊都要藏掉，否则会和视图模型里的手重叠。
 *
 * <p><b>不叠原版挥击</b>：作者的「左键」段（7.75s）本身就是完整动作，
 * {@link #extraSwingPivot()} 返回 null。
 */
public final class KgRevolverClient implements ViewmodelSkin {

    public static final KgRevolverClient INSTANCE = new KgRevolverClient();

    public static final ResourceLocation DRAW = id("kg_revolver_draw.txt");
    public static final ResourceLocation FIRE = id("kg_revolver_fire.txt");
    public static final ResourceLocation MELEE = id("kg_revolver_melee.txt");

    /** 枪口烟雾：8 帧 128×1024，40 ms/帧（320 ms）。 */
    public static final ResourceLocation MUZZLE_SMOKE =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "textures/effect/kg_muzzle_smoke.png");
    /** 枪口火光：4 帧 128×512，15 ms/帧（60 ms）。 */
    public static final ResourceLocation MUZZLE_FLASH =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "textures/effect/kg_muzzle_flash.png");

    public static final FrameTex SMOKE_FRAMES = new FrameTex(8, 25.0F);
    public static final FrameTex FLASH_FRAMES = new FrameTex(4, 66.67F);

    /**
     * 四边形边长 = <b>1.75 模型单位</b>（用户按 1/4 动画模型的枪口口径 0.44 实测：
     * 整张 1.75、烟团 0.97→3.29 倍口径）。× {@code POS_UNIT(1/16)} = 0.1094 格。
     */
    public static final float MUZZLE_QUAD_UNITS = 1.75F;

    /** 只有「开枪」段有枪口特效。 */
    public static final MuzzleFx MUZZLE = new MuzzleFx(
            "muzzle", MUZZLE_SMOKE, SMOKE_FRAMES, MUZZLE_FLASH, FLASH_FRAMES, MUZZLE_QUAD_UNITS);

    private KgRevolverClient() {}

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("western_cowboy", path);
    }

    // ────────────────────────── ViewmodelSkin ──────────────────────────

    @Override
    public String id() {
        return KgRevolver.ENTRY;
    }

    @Override
    public boolean owns(ItemStack stack) {
        return KgRevolver.isKgRevolver(stack);
    }

    @Override
    public Clip clip(AbstractClientPlayer player, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        // 只有本地玩家走第一人称视图模型；别人的动作由第三人称渲染器负责
        if (mc.player != player || mc.level == null) return null;
        if (player.isScoping()) return null;
        if (!KgRevolver.isKgRevolver(player.getMainHandItem())) return null;
        return new Clip(KgRevolverAnim.model(player), KgRevolverAnim.time(player, partialTick));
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
        return null;   // 「左键」段已含完整动作，不叠原版下劈
    }

    @Override
    public MuzzleFx muzzleFx(Clip clip) {
        return clip != null && FIRE.equals(clip.model()) ? MUZZLE : null;
    }

    // ────────────────────────── 注册 / 预载 ──────────────────────────

    public static void preload() {
        NpcModelData.get(DRAW);
        NpcModelData.get(FIRE);
        NpcModelData.get(MELEE);
    }

    public static void register() {
        KgRevolverAnim.register();
    }
}
