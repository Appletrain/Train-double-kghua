package com.cowboymod.knife.client;

import com.cowboymod.knife.NewYearRevolver;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * 元旦限定左轮（三套）的第一人称接管（3.5.3）。
 *
 * <p>实现方式完全沿用 {@link KgRevolverClient}：只负责「我该画哪一段、哪里冒烟」，
 * 时间推进与音效调度在 {@link NewYearRevolverAnim}。三套皮肤共用同一套动作，
 * 每套各自一个 {@link ViewmodelSkin} 实例（判定各自的皮肤 id）。
 */
public final class NewYearRevolverClient implements ViewmodelSkin {

    public static final NewYearRevolverClient MIDNIGHT =
            new NewYearRevolverClient(NewYearRevolver.Variant.MIDNIGHT);
    public static final NewYearRevolverClient LANTERN =
            new NewYearRevolverClient(NewYearRevolver.Variant.LANTERN);
    public static final NewYearRevolverClient CRIMSON =
            new NewYearRevolverClient(NewYearRevolver.Variant.CRIMSON);
    public static final NewYearRevolverClient[] ALL = { MIDNIGHT, LANTERN, CRIMSON };

    private final NewYearRevolver.Variant variant;

    private NewYearRevolverClient(NewYearRevolver.Variant variant) {
        this.variant = variant;
    }

    /** 某套皮肤的某个烘焙动画资源（draw / fire / idle）。 */
    public static ResourceLocation clip(NewYearRevolver.Variant variant, String clip) {
        return ResourceLocation.fromNamespaceAndPath("western_cowboy",
                variant.skinId + "_" + clip + ".txt");
    }

    // ────────────────────────── ViewmodelSkin ──────────────────────────

    @Override
    public String id() {
        return variant.entry;
    }

    @Override
    public boolean owns(ItemStack stack) {
        return NewYearRevolver.variantOf(stack) == variant;
    }

    @Override
    public Clip clip(AbstractClientPlayer player, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        // 只有本地玩家走第一人称视图模型；别人的动作由第三人称渲染器负责
        if (mc.player != player || mc.level == null) return null;
        if (player.isScoping()) return null;
        if (NewYearRevolver.variantOf(player.getMainHandItem()) != variant) return null;
        return new Clip(NewYearRevolverAnim.model(player), NewYearRevolverAnim.time(player, partialTick));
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
        return null;   // 「待机」（原「左键」槽位）段已含完整动作，不叠原版下劈
    }

    @Override
    public MuzzleFx muzzleFx(Clip clip) {
        return clip != null && clip(variant, "fire").equals(clip.model())
                ? KgRevolverClient.MUZZLE : null;
    }

    // ────────────────────────── 注册 / 预载 ──────────────────────────

    public static void preload() {
        for (NewYearRevolver.Variant variant : NewYearRevolver.Variant.values()) {
            NpcModelData.get(clip(variant, "draw"));
            NpcModelData.get(clip(variant, "fire"));
            NpcModelData.get(clip(variant, "idle"));
        }
    }

    public static void register() {
        NewYearRevolverAnim.register();
    }
}
