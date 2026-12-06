package com.cowboymod.knife;

import com.habitrain.lottery.api.skin.SkinItems;
import com.habitrain.lottery.api.skin.SkinQuality;
import io.wifi.starrailexpress.content.item.RevolverItem;
import io.wifi.starrailexpress.index.SREDataComponentTypes;
import io.wifi.starrailexpress.index.TMMItems;
import net.minecraft.world.item.ItemStack;

/**
 * kg 左轮（枪皮，3.4.80）—— 公共侧注册。
 *
 * <p>来源 {@code 模型动画/k左轮g/k左轮g.bbmodel}：作者把左轮挂在<b>标准玩家骨架</b>的
 * {@code Right Arm}（枢轴 (5,22,0) px）下摆的三段动画 + 一段「左键」，烘焙成 txt
 * （{@code tools/bake_yiyi_blade_skins.py}）：
 * <table>
 *   <tr><th>游戏状态</th><th>模型</th><th>时长</th></tr>
 *   <tr><td>拿出左轮</td><td>kg_revolver_draw（once）</td><td>2.50000s</td></tr>
 *   <tr><td>开枪</td><td>kg_revolver_fire（once）</td><td>4.75000s</td></tr>
 *   <tr><td>左键（转枪）</td><td>kg_revolver_melee（once）</td><td>7.75000s</td></tr>
 *   <tr><td>常态手持</td><td>复用 kg_revolver_draw 的末帧</td><td>—</td></tr>
 * </table>
 * （作者 21:35 版删掉了「待机」段，三段动画的结尾都是同一个持枪姿势。）
 *
 * <p><b>为什么判定不用 {@link ItemSkinSpec#owns} 的「物品必须是 REVOLVER」</b>：演员的玩具左轮
 * （{@code ActorItems.ACTOR_REVOLVER}）也是 {@link RevolverItem}，用户希望它吃同一张皮。
 * 所以这里只要求「是 {@link RevolverItem}」+ 皮肤名命中。
 */
public final class KgRevolver {

    public static final String TYPE = "revolver";
    public static final String SKIN_ID = "kg_revolver";
    public static final String ENTRY = TYPE + "/" + SKIN_ID;

    /** 皮肤柜里的显示颜色（黄铜枪身）。 */
    public static final int COLOR = 0xC8A046;

    public static final ItemSkinSpec SPEC = new ItemSkinSpec(
            TYPE, SKIN_ID, TMMItems.REVOLVER, COLOR, SkinQuality.RED,
            ItemSkinSpec.modelOf(TYPE, SKIN_ID));

    private KgRevolver() {}

    public static void register() {
        registerSkins();
    }

    public static void registerSkins() {
        SPEC.register();
        // Sound declarations belong to the same provider transaction, not best-effort setup.
        com.habitrain.lottery.api.skin.SkinSounds.register(TYPE, SKIN_ID);
    }

    /** 手上/背包里的「kg 左轮」判定（任何左轮 + 皮肤名命中）。 */
    public static boolean isKgRevolver(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (!isRevolver(stack)) {
            return false;
        }
        if (SPEC.matchesSkinName(stack.get(SREDataComponentTypes.SKIN))) {
            return true;
        }
        try {
            return ENTRY.equals(SkinItems.entryOf(stack));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 是不是「左轮」这类物品。
     *
     * <p>上游三种都要吃：普通左轮 {@code TMMItems.REVOLVER}（{@link RevolverItem}）、
     * 标准左轮 {@code TMMItems.STANDARD_REVOLVER}（{@code StandardRevolverItem extends
     * SkinableItem}，<b>不是</b> {@link RevolverItem} 的子类）、演员的玩具左轮
     * （我们自己的 {@code new RevolverItem()}）。
     */
    public static boolean isRevolver(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return stack.is(TMMItems.REVOLVER)
                || stack.is(TMMItems.STANDARD_REVOLVER)
                || stack.getItem() instanceof RevolverItem;
    }
}
