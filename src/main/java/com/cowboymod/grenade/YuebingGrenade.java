package com.cowboymod.grenade;

import com.cowboymod.CowboyMod;
import com.cowboymod.grenade.network.YuebingBoomS2C;
import com.habitrain.lottery.api.skin.HabiSkinApi;
import com.habitrain.lottery.api.skin.SkinAnimation;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.habitrain.lottery.api.skin.SkinEffects;
import com.habitrain.lottery.api.skin.SkinQuality;
import io.wifi.starrailexpress.index.SREDataComponentTypes;
import io.wifi.starrailexpress.index.TMMItems;
import io.wifi.starrailexpress.util.ItemSkinManager;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * 玥饼手雷（YueBing423 主播周边手雷皮肤，3.4.54）—— 服务端/公共注册。
 *
 * <p>来源 {@code 模型动画/玥饼手雷.bbmodel}：作者按标准玩家骨架做的 17 骨模型，
 * 自带 5 段动画（手持 / 蓄力开始 / 蓄力持续 / 空中飞行 / 爆炸）。烘焙成 5 个 txt
 * 后（{@code tools/bake_yuebing_grenade.py}）分别接在手雷生命周期的各段上：
 * <table>
 *   <tr><th>游戏状态</th><th>模型</th><th>实现位置</th></tr>
 *   <tr><td>手持/蓄力（手部外观）</td><td>物品模型 yuebing[_in_hand].json</td><td>真 3D elements，纯原版渲染，无 mixin</td></tr>
 *   <tr><td>右键蓄力开始</td><td>yuebing_grenade_charge_start</td><td>同上</td></tr>
 *   <tr><td>持续蓄力</td><td>yuebing_grenade_charge_loop</td><td>同上</td></tr>
 *   <tr><td>飞行中</td><td>yuebing_grenade_fly</td><td>YuebingThrownItemMixin</td></tr>
 *   <tr><td>爆炸</td><td>yuebing_grenade_boom</td><td>YuebingGrenadeImpact → S2C → YuebingBoomRenderer</td></tr>
 * </table>
 *
 * <p><b>严格皮肤隔离</b>（用户口径「绝对不要跟我制作的专属皮肤动画弄混」）：
 * 皮肤本体由 SRE 的 {@link ItemSkinManager} 与 habitrain 的 {@link HabiSkinApi} 双侧登记；
 * 所有客户端钩子都先判「物品是 {@code trainmurdermystery:grenade}」+「皮肤名是 yuebing」
 * 才会生效，其它皮肤手雷、默认手雷、黏性/定时雷、以及所有其它投掷物一律走原版路径。
 * {@link SkinEffects#restrictToItems} 更把 impact（爆炸替换）收窄到原版手雷物品。
 *
 * <p>注册顺序有讲究：{@link SkinEffects#registerImpact} 会检查皮肤定义是否已存在
 * （否则只打一条 warning，功能仍然生效），所以先登记 {@code SkinDefinition}。
 * 全部包在 try/catch 里：上游 API 万一变动只记日志，不影响 mod 启动。
 */
public final class YuebingGrenade {

    /** 上游皮肤类型（{@code SkinDefinition.SUPPORTED_TYPES} 里的 "grenade"）。 */
    public static final String TYPE = "grenade";
    /** 皮肤 id（SRE 物品模型 / 贴图 / 语言键全部按这个名字索引）。 */
    public static final String SKIN_ID = "yuebing";
    /** impact 条目的规范写法：{@code type + "/" + id}（上游用斜杠，不是冒号）。 */
    public static final String ENTRY = TYPE + "/" + SKIN_ID;

    /** 皮肤柜里的显示颜色（月饼金黄）。 */
    public static final int COLOR = 0xFFC24D;

    /** 物品模型（{@code _in_hand} 由 {@link SkinDefinition#model(boolean)} 自动追加）。 */
    public static final ResourceLocation MODEL =
            ResourceLocation.fromNamespaceAndPath("starrailexpress", "item/skins/grenade/yuebing");

    /** 上游皮肤 API 是否可用（habitrain_lottery 缺失时为 false，所有钩子直接回落原版）。 */
    private static volatile boolean available;

    private YuebingGrenade() {}

    public static void register() {
        // payload 注册与皮肤无关：无论上游能否注册皮肤，客户端都要能收到/注册这个类型，
        // 否则 ClientPlayNetworking.registerGlobalReceiver 会因「类型未注册」抛异常。
        PayloadTypeRegistry.playS2C().register(YuebingBoomS2C.TYPE, YuebingBoomS2C.CODEC);
        try {
            if (!SkinDefinition.SUPPORTED_TYPES.contains(TYPE)) {
                CowboyMod.LOGGER.warn("[yuebing] 上游皮肤类型不支持 {}，玥饼手雷不注册", TYPE);
                return;
            }
            // 1) 皮肤定义（发放/查询/皮肤柜目录都走这里；重复注册返回 false 不抛错）
            //    3.4.63：品质 GOLD → RED（用户 2026-10-31 口径「改为红皮，能按红皮概率从箱子里开出来」）。
            //    品质只决定开箱池里的档位与皮肤柜配色，不影响模型/动画/爆炸。
            HabiSkinApi.register(SkinDefinition.builder(TYPE, SKIN_ID, SkinQuality.RED)
                    .model(MODEL)
                    .build());
            // 2) SRE 侧皮肤表：客户端 GeneralModel 按这张表烘焙 item/skins/grenade/yuebing[_in_hand]
            ItemSkinManager.registerACustomSkin(TYPE, SKIN_ID, COLOR);
            // 3) 专属爆炸：注册后上游 GrenadeImpactEffectMixin 会拦掉该皮肤手雷的三次原版爆炸粒子
            SkinEffects.registerImpact(TYPE, SKIN_ID, YuebingGrenadeImpact::onImpact);
            // 4) 收窄到原版手雷物品：黏性/定时雷即使带上标记也不替换、不拦粒子
            SkinEffects.restrictToItems(TYPE, SKIN_ID, BuiltInRegistries.ITEM.getKey(TMMItems.GRENADE));
            // 5) 手持自转（3.4.62）：与「事件视界」BlackHoleGrenadeSkin 同一套官方声明式动画。
            //    上游 SkinAnimationModels 会把这段动画包进物品模型的 display transform
            //    （ItemTransform.apply），渲染时 ItemRenderer 的 translate(-0.5) 是最内层变换，
            //    等于先把模型居中到原点再自转 —— 所以是**原地在饼面内转**，不是绕一角公转。
            //    9.0 °/tick × 20 tick = 180 °/s → 2 秒一圈（用户口径）。
            //    只给 HELD：背包图标/掉落物/展示框静止，不跟着转。
            SkinEffects.registerAnimation(TYPE, SKIN_ID, SkinAnimation.builder()
                    .spin(SkinAnimation.SpinAxis.Y, 9.0F)
                    .slots(SkinAnimation.Slot.HELD)
                    .build());
            available = true;
            // 6) 开箱池（3.4.64）：皮肤注册 ≠ 进箱子。customPool 固定为 true，只有 skinWeights 里
            //    显式配置且权重为正的皮肤才会被抽到。用户口径「有箱子中有视界，那么就有玥饼」→
            //    在 SERVER_STARTED（延后一 tick）用上游 CrateService.configJson()/applyConfigJson()
            //    扫描全部箱子，凡含 grenade/black_hole 的箱子都补一条 grenade/yuebing（幂等，只补缺）。
            YuebingCratePool.register();
            CowboyMod.LOGGER.info("[yuebing] 玥饼手雷皮肤已注册（{}）", ENTRY);
        } catch (Throwable t) {
            CowboyMod.LOGGER.warn("[yuebing] 玥饼手雷皮肤注册失败（仅日志，不影响启动）", t);
        }
    }

    /** 上游皮肤 API 是否可用。 */
    public static boolean isAvailable() {
        return available;
    }

    /**
     * 手上/背包里的玥饼手雷判定。
     *
     * <p><b>两份皮肤组件都要认</b>（3.4.91 修「换上玥饼后模型/动画完全没变」）：
     * <ul>
     *   <li>{@code starrailexpress:skin}：上游 {@code SkinableItem.inventoryTick} 只在组件为空时
     *       从 <b>SRE 自己的</b>皮肤存储（{@code PlayerEconomyManager}）补写，值是裸名
     *       （如 {@code yuebing}）；</li>
     *   <li>{@code habitrain_lottery:skin}：抽奖衣柜 / {@code /cowboy skin give} 装备皮肤时由
     *       {@code InventorySkinApplier} 写入，值是 {@code type/id}（{@code grenade/yuebing}）。
     *       上游客户端渲染 {@code SkinClient.model(...)}、持物自转 {@code SkinAnimationModels}
     *       和各种官方皮肤的判定（{@code SkinItems.entryOf}）读的都是<b>这一份</b>。</li>
     * </ul>
     *
     * <p>3.4.90 及以前这里只读 SRE 那份，而玩家是用抽奖衣柜装备的 —— SRE 组件始终为空，
     * 于是 {@code isYuebing} 永远 false：第一人称视图模型、第三人称手臂/手雷、蓄力状态机
     * 整条链全部不触发，游戏里看到的还是上游静态物品模型（外加旧的自转）。
     * 其它自建皮肤（一一刃 / 圣刃 / kg 左轮 / K剑）走 {@code ItemSkinSpec.owns}，
     * 本来就带 {@code SkinItems.entryOf} 兜底 —— 这里补齐同一条规则。
     */
    public static boolean isYuebing(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.is(TMMItems.GRENADE)) return false;
        if (matchesSkinName(stack.get(SREDataComponentTypes.SKIN))) return true;
        try {
            return ENTRY.equals(com.habitrain.lottery.api.skin.SkinItems.entryOf(stack));
        } catch (Throwable t) {
            // habitrain_lottery 缺失 / 组件 API 变动：回落 SRE 判定，不影响其它皮肤
            return false;
        }
    }

    /** 裸名或 {@code type/id} 两种写法都接受（大小写不敏感）。 */
    public static boolean matchesSkinName(String raw) {
        if (raw == null) return false;
        String name = raw.trim();
        int slash = name.indexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        return SKIN_ID.equalsIgnoreCase(name);
    }

    /**
     * 飞行中的玥饼手雷判定（渲染层用）。
     *
     * <p>手雷实体不走物品栈的 SRE 皮肤组件：上游 {@code GrenadeItem.releaseUsing} 造实体时
     * 没有 {@code setItem(stack)}，实体栈是默认的裸 {@code ItemStack(TMMItems.GRENADE)}；
     * 皮肤标记由 habitrain 在 {@code ServerEntityEvents.ENTITY_LOAD} 里写进
     * {@code SkinComponents.SKIN}（值 = {@code grenade/yuebing}），再随 {@code DATA_ITEM_STACK}
     * 同步到客户端。所以这里读的是 habitrain 的条目字符串，不是 SRE 的组件。
     *
     * <p>{@code instanceof GrenadeEntity} 是精确判定：黏性雷/定时雷是
     * {@code NoHeavyWaterInfluencedThrowableItemProjectile} 的**兄弟类**，不是它的子类。
     */
    public static boolean isYuebingProjectile(net.minecraft.world.entity.Entity entity) {
        if (!available || !(entity instanceof io.wifi.starrailexpress.content.entity.GrenadeEntity grenade)) {
            return false;
        }
        try {
            return ENTRY.equals(com.habitrain.lottery.api.skin.SkinItems.entryOf(grenade.getItem()));
        } catch (Throwable t) {
            return false;
        }
    }
}
