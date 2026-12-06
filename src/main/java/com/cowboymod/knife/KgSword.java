package com.cowboymod.knife;

import com.habitrain.lottery.api.skin.SkinQuality;
import io.wifi.starrailexpress.index.TMMItems;
import net.minecraft.world.item.ItemStack;

/**
 * K护手剑（球棒皮，3.4.86）—— 公共侧注册。
 *
 * <p>来源 {@code 模型动画/kg剑/K剑.bbmodel}：一把 1/3 尺寸的细剑（暗紫/黑/暗红/亮红配色），
 * 带双手手臂，五段动画烘焙成 txt（{@code tools/bake_yiyi_blade_skins.py}）：
 * <table>
 *   <tr><th>游戏状态</th><th>模型</th><th>时长</th></tr>
 *   <tr><td>拿出</td><td>kg_sword_draw（once）</td><td>0.37500s</td></tr>
 *   <tr><td>第一次挥棒</td><td>kg_sword_swing1（once）</td><td>0.50000s</td></tr>
 *   <tr><td>第二次挥棒</td><td>kg_sword_swing2（once）</td><td>0.66667s</td></tr>
 *   <tr><td>第三次挥棒</td><td>kg_sword_swing3（once）</td><td>0.50000s</td></tr>
 *   <tr><td>第四次挥棒</td><td>kg_sword_swing4（once）</td><td>0.75000s</td></tr>
 * </table>
 *
 * <p><b>与其它皮肤不同</b>（用户 2026-11-11 口径）：五段都不是循环 —— 每段播完都停在
 * <b>最后一帧</b>；下一次挥棒接下一段（挥动1 → 2 → 3 → 4 → 挥动1 循环）。五段的接缝逐骨一致
 * （拿出末帧 = 挥动1首帧 … 挥动4末帧 = 挥动1首帧，实测差 0），所以「停住再起下一段」不会跳。
 * 状态机在 {@code client/KgSwordAnim}（所有玩家共享，第一/第三人称同一份）。
 *
 * <p><b>第三人称</b>（用户 2026-11-11：「跟上一把左轮一样外部显示」）：不再用静态物品模型，
 * 改由 {@code KgSwordArmMixin} 摆双臂 + {@code ItemInHandLayerMixin} 取消原版渲染后
 * 用 {@code KgSwordThirdPerson} 现画 {@code 剑} 子树 —— 与 kg 左轮同一套。
 */
public final class KgSword {

    public static final String TYPE = "bat";
    public static final String SKIN_ID = "kg_sword";
    public static final String ENTRY = TYPE + "/" + SKIN_ID;

    /** 皮肤柜里的显示颜色（剑刃亮红）。 */
    public static final int COLOR = 0xC41E3A;

    public static final ItemSkinSpec SPEC = new ItemSkinSpec(
            TYPE, SKIN_ID, TMMItems.BAT, COLOR, SkinQuality.RED,
            ItemSkinSpec.modelOf(TYPE, SKIN_ID));

    private KgSword() {}

    public static void register() {
        registerSkins();
    }

    public static void registerSkins() {
        SPEC.register();
    }

    /** 手上/背包里的「K护手剑」判定（物品 = 球棒 + 皮肤名命中）。 */
    public static boolean isKgSword(ItemStack stack) {
        return SPEC.owns(stack);
    }
}
