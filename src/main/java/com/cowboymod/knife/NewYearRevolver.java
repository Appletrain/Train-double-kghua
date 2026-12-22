package com.cowboymod.knife;

import com.habitrain.lottery.api.skin.SkinItems;
import com.habitrain.lottery.api.skin.SkinQuality;
import com.habitrain.lottery.api.skin.SkinSounds;
import io.wifi.starrailexpress.index.SREDataComponentTypes;
import io.wifi.starrailexpress.index.TMMItems;
import net.minecraft.world.item.ItemStack;

/**
 * 元旦限定左轮三套（3.5.3）—— 公共侧注册。
 *
 * <p>来源 {@code 模型动画/元旦枪/成稿/} 的三份最终模板（赤焰跨年 / 瑞雪红灯 / 零点星河）：
 * 沿用 `k左轮g.bbmodel` 的标准玩家骨架与 {@code Right Arm → 枪} 挂点，枪身换成新模型并
 * 缩到与原 K左轮G 同尺寸；动画烘焙成 txt（{@code tools/bake_yiyi_blade_skins.py}）：
 * <table>
 *   <tr><th>游戏状态</th><th>模型</th><th>时长</th></tr>
 *   <tr><td>拿出</td><td>newyear_*_draw（once）</td><td>3.54167s</td></tr>
 *   <tr><td>开枪</td><td>newyear_*_fire（once）</td><td>4.70833s</td></tr>
 *   <tr><td>待机 / 左键</td><td>newyear_*_idle（once）</td><td>4.00000s</td></tr>
 *   <tr><td>常态手持</td><td>复用 newyear_*_draw 的末帧</td><td>—</td></tr>
 * </table>
 *
 * <p>和 {@link KgRevolver} 一样：判定只要求「是左轮」+ 皮肤名命中，三套共用同一套
 * 左轮物品判定与音效开关；每套各自注册独立的 {@link ItemSkinSpec} 与声音支持。
 */
public final class NewYearRevolver {

    public static final String TYPE = "revolver";

    public enum Variant {
        MIDNIGHT("newyear_midnight", 0x5CE1E6),
        LANTERN("newyear_lantern", 0xD7263D),
        CRIMSON("newyear_crimson", 0xC81E2B);

        public final String skinId;
        public final String entry;
        public final int color;
        public final ItemSkinSpec spec;

        Variant(String skinId, int color) {
            this.skinId = skinId;
            this.entry = TYPE + "/" + skinId;
            this.color = color;
            this.spec = new ItemSkinSpec(
                    TYPE, skinId, TMMItems.REVOLVER, color, SkinQuality.RED,
                    ItemSkinSpec.modelOf(TYPE, skinId));
        }
    }

    private NewYearRevolver() {}

    public static void registerSkins() {
        for (Variant variant : Variant.values()) {
            variant.spec.register();
            SkinSounds.register(TYPE, variant.skinId);
        }
    }

    /** 手上/背包里的「元旦限定左轮」判定（任何左轮 + 三套皮肤名之一命中）。 */
    public static boolean isNewYear(ItemStack stack) {
        return variantOf(stack) != null;
    }

    public static Variant variantOf(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !KgRevolver.isRevolver(stack)) {
            return null;
        }
        String raw = stack.get(SREDataComponentTypes.SKIN);
        for (Variant variant : Variant.values()) {
            if (variant.spec.matchesSkinName(raw)) {
                return variant;
            }
        }
        try {
            String entry = SkinItems.entryOf(stack);
            for (Variant variant : Variant.values()) {
                if (variant.entry.equalsIgnoreCase(entry)) {
                    return variant;
                }
            }
        } catch (Throwable ignored) {
            // 上游皮肤 API 缺失时只用物品栈组件判定
        }
        return null;
    }
}
