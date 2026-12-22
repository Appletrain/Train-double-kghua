package com.cowboymod.kcard.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.KcardCatalog;
import com.cowboymod.kcard.KcardVariant;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;

import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * K卡烘焙贴图定位（由 tools/make_kcard_textures.py 生成，文件名与网站素材同名）。
 *
 * <p>任何一张图缺失都返回 null → 渲染层直接放行原版（落回 models/item/kcard.json 兜底图标），
 * 网站将来加卡时旧 mod 不黑不崩；每份缺失每局提示一次 WARN（便于排查素材打包遗漏）。
 */
public final class KcardTextures {
    private KcardTextures() {}

    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    /** 卡面：textures/kcard/front/&lt;slug&gt;-legendary-&lt;finish&gt;.png */
    public static ResourceLocation front(KcardVariant v) {
        if (!KcardCatalog.known(v.cardId())) return null;
        return existing(tex("kcard/front/" + v.cardId() + "-legendary-" + v.finish() + ".png"));
    }

    /** 卡背：textures/kcard/back/&lt;back&gt;.png */
    public static ResourceLocation back(String back) {
        return existing(tex("kcard/back/" + back + ".png"));
    }

    /**
     * 星野层（fx）。两代共存（10-10 批次九）：
     * <ul>
     *   <li><b>掷出特效</b>（fx=star/dot，三代传说）：per-kind 专属层
     *       {@code kcard/fx/<slug>-<kind>.png}（与网站同源同色，纯加色合成，见 KcardHoloRenderer）；
     *       缺图 → null 直落无特效（绝不回退共用图：那是旧代的星野图案，会错配）。</li>
     *   <li><b>旧代固有星野</b>（fx 空，一/二代）：优先 {@code kcard/fx/<slug>.png}；
     *       当前批次源素材全卡逐字节相同 → 共用 fx/legendary.png（打包自动去重）。
     *       fx:false 卡（三代素材无 effects 层）直接返回 null——绝不回退共用图，
     *       网站这些卡 uHasFx=0，游戏内必须一致。</li>
     * </ul>
     */
    public static ResourceLocation fx(KcardVariant v) {
        if (!KcardCatalog.known(v.cardId())) return null;
        String kind = v.fx();
        if (!kind.isEmpty()) {
            return existing(tex("kcard/fx/" + v.cardId() + "-" + kind + ".png"));
        }
        if (!KcardCatalog.hasFx(v.cardId())) return null;
        ResourceLocation own = tex("kcard/fx/" + v.cardId() + ".png");
        if (present(own)) return own;   // 探路查询不打日志（共用图模式下会必然 miss）
        return existing(tex("kcard/fx/legendary.png"));
    }

    /** 徽标贴图（右上角「星芒/光点」字 + 尺寸，尺寸单位 = 卡面本地单位，1024px/单位）。 */
    public record Badge(ResourceLocation tex, float wUnits, float hUnits) {}

    private static final Map<String, Badge> BADGES = new ConcurrentHashMap<>();

    /** 徽标 PNG 超采样倍率：与 tools/make_kcard_textures.py 的 BADGE_SCALE 必须同值
     *  （PNG px = 1024×1536 设计画布 px × 该倍率 → 单位换算 = px / (1024 × 倍率)）。 */
    private static final float BADGE_TEX_SCALE = 8f;

    /**
     * 特效徽标：textures/kcard/badge/&lt;kind&gt;.png（白色字面 + 深色描边，渲染时按烫色顶点着色）。
     * 尺寸从 PNG 头部直接读（PNG 是设计画布的 8× 超采样紧裁框：宽/(1024×8) 即本地 x 单位）。
     */
    public static Badge badge(String kind) {
        if (kind == null || kind.isEmpty()) return null;
        return BADGES.computeIfAbsent(kind, k -> {
            ResourceLocation rl = tex("kcard/badge/" + k + ".png");
            var res = Minecraft.getInstance().getResourceManager().getResource(rl);
            if (res.isEmpty()) {
                if (WARNED.add(rl.getPath())) {
                    CowboyMod.LOGGER.warn("[kcard] 徽标贴图缺失，跳过绘制：{}", rl);
                }
                return null;
            }
            try (InputStream is = res.get().open();
                 var img = com.mojang.blaze3d.platform.NativeImage.read(is)) {
                float unit = 1024f * BADGE_TEX_SCALE;
                return new Badge(rl, img.getWidth() / unit, img.getHeight() / unit);
            } catch (Throwable t) {
                CowboyMod.LOGGER.warn("[kcard] 徽标贴图读取失败，跳过绘制：{} ({})", rl, t.toString());
                return null;
            }
        });
    }

    private static ResourceLocation tex(String path) {
        return ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "textures/" + path);
    }

    private static final Map<ResourceLocation, Boolean> PRESENT = new ConcurrentHashMap<>();

    static void reset() {
        PRESENT.clear();
        BADGES.clear();
        WARNED.clear();
    }

    private static boolean present(ResourceLocation rl) {
        return PRESENT.computeIfAbsent(rl, id -> Minecraft.getInstance().getResourceManager().getResource(id).isPresent());
    }

    private static ResourceLocation existing(ResourceLocation rl) {
        if (present(rl)) return rl;
        if (WARNED.add(rl.getPath())) {
            CowboyMod.LOGGER.warn("[kcard] 贴图缺失，渲染回退：{}", rl);
        }
        return null;
    }
}
