package com.cowboymod.knife;

import com.cowboymod.CowboyMod;
import com.habitrain.lottery.api.skin.HabiSkinApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.habitrain.lottery.api.skin.SkinItems;
import com.habitrain.lottery.api.skin.SkinQuality;
import io.wifi.starrailexpress.index.SREDataComponentTypes;
import io.wifi.starrailexpress.util.ItemSkinManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 一件 SRE「可换肤物品」的上游注册 + 判定（3.4.72 提取）。
 *
 * <p>一一刃 / 一一圣刃共用，于是抽成 {@code type + skinId + 物品 + 颜色} 的小对象。
 * 顺序与玥饼手雷一致：
 * 先 {@link HabiSkinApi}（发放/查询/皮肤柜目录），再 {@link ItemSkinManager}
 * （SRE 侧皮肤表，客户端据此烘焙物品模型）。注册包 try/catch：上游 API 万一变动
 * 只记日志，不影响 mod 启动。
 */
public final class ItemSkinSpec {

    private final String type;
    private final String skinId;
    private final Item item;
    private final int color;
    private final SkinQuality quality;
    private final ResourceLocation model;
    private volatile boolean available;

    /**
     * @param type   上游皮肤类型（{@link SkinDefinition#SUPPORTED_TYPES} 里的 "knife" / "bat" …）
     * @param skinId 皮肤 id（物品模型 / 贴图 / 语言键全部按这个名字索引）
     * @param item   可换肤物品（{@code TMMItems.KNIFE} / {@code TMMItems.BAT}）
     * @param color  皮肤柜里的显示颜色
     * @param model  物品模型根名（{@code _in_hand} 由 {@link SkinDefinition#model(boolean)} 自动追加）
     */
    public ItemSkinSpec(String type, String skinId, Item item, int color,
                        SkinQuality quality, ResourceLocation model) {
        this.type = type;
        this.skinId = skinId;
        this.item = item;
        this.color = color;
        this.quality = quality;
        this.model = model;
    }

    public static ResourceLocation modelOf(String type, String skinId) {
        return ResourceLocation.fromNamespaceAndPath(
                "starrailexpress", "item/skins/" + type + "/" + skinId);
    }

    public String type() {
        return type;
    }

    public String skinId() {
        return skinId;
    }

    /** 规范条目写法：{@code type + "/" + id}（上游 {@link SkinItems#entryOf} 的格式）。 */
    public String entry() {
        return type + "/" + skinId;
    }

    /** 上游皮肤 API 是否可用（habitrain_lottery 缺失时为 false，所有钩子直接回落原版）。 */
    public boolean available() {
        return available;
    }

    public void register() {
        try {
            if (!SkinDefinition.SUPPORTED_TYPES.contains(type)) {
                CowboyMod.LOGGER.warn("[skin] 上游皮肤类型不支持 {}，{} 不注册", type, entry());
                return;
            }
            HabiSkinApi.register(SkinDefinition.builder(type, skinId, quality)
                    .model(model)
                    .build());
            ItemSkinManager.registerACustomSkin(type, skinId, color);
            available = true;
            CowboyMod.LOGGER.info("[skin] 皮肤已注册（{}）", entry());
        } catch (Throwable t) {
            CowboyMod.LOGGER.warn("[skin] 皮肤注册失败（仅日志，不影响启动）：{}", entry(), t);
        }
    }

    /** 手上/背包里的「这件皮肤」判定（物品类型 + 皮肤名双重命中）。 */
    public boolean owns(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.is(item)) {
            return false;
        }
        if (matchesSkinName(stack.get(SREDataComponentTypes.SKIN))) {
            return true;
        }
        // 组件偶尔只有条目字符串（type/id）或还没同步：再用上游解析器兜一次。
        try {
            return entry().equals(SkinItems.entryOf(stack));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 裸名（{@code yiyi_blade}）或 {@code type/id} 两种写法都接受（大小写不敏感）。 */
    public boolean matchesSkinName(String raw) {
        if (raw == null) {
            return false;
        }
        String name = raw.trim();
        int slash = name.indexOf('/');
        if (slash >= 0) {
            // 类型前缀必须对得上，避免别的物品类型里同名皮肤误命中
            if (slash != type.length()
                    || !name.regionMatches(true, 0, type, 0, type.length())) {
                return false;
            }
            name = name.substring(slash + 1);
        }
        return skinId.equalsIgnoreCase(name);
    }
}
