package com.cowboymod.knife;

import com.habitrain.lottery.api.skin.SkinQuality;
import io.wifi.starrailexpress.index.TMMItems;
import net.minecraft.world.item.ItemStack;

/**
 * 一一圣刃（主播 yiyiyiyi1 专属<b>球棒</b>皮，3.4.72）—— 公共侧注册。
 *
 * <p>来源 {@code 模型动画/一一圣刃/最终模型/一一圣刃.bbmodel}：Midas 长剑 + 特效面片 +
 * 表情 A/B + 左右手臂，三段动画烘焙成 txt（{@code tools/bake_yiyi_blade_skins.py}）：
 * <table>
 *   <tr><th>游戏状态</th><th>模型</th><th>时长</th></tr>
 *   <tr><td>拿出球棒</td><td>yiyi_holy_blade_draw（once）</td><td>0.50000s</td></tr>
 *   <tr><td>待机（循环）</td><td>yiyi_holy_blade_idle（loop）</td><td>1.20833s</td></tr>
 *   <tr><td>挥动（左键）</td><td>yiyi_holy_blade_swing（once）</td><td>1.00000s</td></tr>
 * </table>
 *
 * <p><b>第三人称</b>（用户 2026-11-04 口径）：{@code display.thirdperson_righthand.translation}
 * 逐字抄上游 52 个球棒皮肤（{@code [0,2,0]}）→ 握点落在**和其它球棒同一个点**（右手
 * {@code (6,12,0)} px）。握点取<b>棒尾柄头方块中心</b>（拿底端），朝向由
 * {@code R_aim} 把模型长轴掰到<b>角色面向方向的左侧</b>（世界 −X）；两处都有脚本内断言。
 */
public final class YiyiHolyBlade {

    public static final String TYPE = "bat";
    public static final String SKIN_ID = "yiyi_holy_blade";
    public static final String ENTRY = TYPE + "/" + SKIN_ID;

    /** 皮肤柜里的显示颜色（剑身淡蓝）。 */
    public static final int COLOR = 0x5AC8FA;

    public static final ItemSkinSpec SPEC = new ItemSkinSpec(
            TYPE, SKIN_ID, TMMItems.BAT, COLOR, SkinQuality.RED,
            ItemSkinSpec.modelOf(TYPE, SKIN_ID));

    private YiyiHolyBlade() {}

    public static void register() {
        registerSkins();
    }

    public static void registerSkins() {
        SPEC.register();
    }

    /** 手上/背包里的「一一圣刃」判定（物品 = 球棒 + 皮肤名命中）。 */
    public static boolean isYiyiHolyBlade(ItemStack stack) {
        return SPEC.owns(stack);
    }
}
