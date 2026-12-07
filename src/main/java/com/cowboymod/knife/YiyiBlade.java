package com.cowboymod.knife;

import com.habitrain.lottery.api.skin.SkinQuality;
import io.wifi.starrailexpress.index.TMMItems;
import net.minecraft.world.item.ItemStack;

/**
 * 一一刃（主播 yiyiyiyi1 专属<b>刀</b>皮，3.4.72）—— 公共侧注册。
 *
 * <p>来源 {@code 模型动画/一一圣刃/最终模型/一一刃.bbmodel}：作者按标准玩家骨架做的模型，
 * 刀是 {@code Right Arm} 的子骨（pivot (5.08333, 14.08333, 4.5) = 作者绑手的位置），
 * 五段动画烘焙成 txt（{@code tools/bake_yiyi_blade_skins.py}）后接在第一人称手部上：
 * <table>
 *   <tr><th>游戏状态</th><th>模型</th><th>时长</th></tr>
 *   <tr><td>拿出刀</td><td>yiyi_blade_draw（once）</td><td>2.00000s</td></tr>
 *   <tr><td>手持（循环）</td><td>yiyi_blade_hold（loop）</td><td>2.08333s</td></tr>
 *   <tr><td>右键按下</td><td>yiyi_blade_raise（once）</td><td>0.33333s</td></tr>
 *   <tr><td>右键长按（循环）</td><td>yiyi_blade_raise_loop（loop）</td><td>1.04167s</td></tr>
 *   <tr><td>松手放刀</td><td>yiyi_blade_lower（once）</td><td>4.79167s</td></tr>
 * </table>
 *
 * <p><b>第三人称 / 背包图标</b>：{@code starrailexpress:item/skins/knife/yiyi_blade[_in_hand]}，
 * 由 {@code tools/gen_yiyi_blade_item_models.py} 从同一份 bbmodel 烘成的 3D {@code elements}
 * 物品模型。第三人称按用户 2026-11-04 口径摆放：<b>握住刀把</b>（刀把中点落在原版右手锚点
 * {@code (6,12,−2)} px），<b>刀尖朝身体后面</b>（世界 +Z）。落点与朝向都有脚本内断言（&lt; 1e-9）。
 */
public final class YiyiBlade {

    public static final String TYPE = "knife";
    public static final String SKIN_ID = "yiyi_blade";
    public static final String ENTRY = TYPE + "/" + SKIN_ID;

    /** 皮肤柜里的显示颜色（刀身紫）。 */
    public static final int COLOR = 0x8A7BFF;

    public static final ItemSkinSpec SPEC = new ItemSkinSpec(
            TYPE, SKIN_ID, TMMItems.KNIFE, COLOR, SkinQuality.RED,
            ItemSkinSpec.modelOf(TYPE, SKIN_ID));

    private YiyiBlade() {}

    public static void register() {
        registerNetwork();
        registerSkins();
    }

    public static void registerNetwork() {
        YiyiBladeCratePool.register();
    }

    public static void registerSkins() {
        SPEC.register();
    }

    /** 上游皮肤 API 是否可用（未注册时开箱池规则直接跳过）。 */
    public static boolean isAvailable() {
        return SPEC.available();
    }

    /** 手上/背包里的「一一刃」判定（物品 = 刀 + 皮肤名命中）。 */
    public static boolean isYiyiBlade(ItemStack stack) {
        return SPEC.owns(stack);
    }
}
