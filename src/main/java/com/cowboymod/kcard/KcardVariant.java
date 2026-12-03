package com.cowboymod.kcard;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * K卡变体：卡ID + 烫色 + 卡背 + 特效。等级恒为 legendary（本批只做传说档，故不存储、不校验）。
 *
 * <p>特效 fx（10-10 批次九）：抽出三代传说卡时随机掷出——40% 没有 / 30% 星芒 / 30% 光点，
 * 随卡持久、可交易/展示。存 {@code ""|star|dot}（{@code "none"} 一律归一为空串——
 * 网站回包用 "none" 表示无特效，key() 里无特效恒 4 段，两者必须收敛到同一态）。
 * 旧代卡与三代非传说恒无特效（网站不掷骰，normVariant 拒收）。
 *
 * <p>key() 与网站 {@code kcards.js} 的 variantKey 逐字对齐：{@code cardId|legendary|finish|back}
 * ——fx 非空时追加第 5 段 {@code |star} / {@code |dot}（与 kcards.js variantKey 同形：
 * 无特效 4 段 = 旧版键逐字相同零迁移，网站解析侧「4 段 = none、5 段 = 末段 fx」无歧义）。
 * 网站是唯一账本，游戏内召唤凭据（KcardOwnershipCache）与网站回包都用这个字符串比对，
 * 任何一边改格式都会导致「召唤按钮永远灰」，改前先核对 kcards.js 的 variantKey。
 */
public record KcardVariant(String cardId, String finish, String back, String fx) {
    public static final String LEVEL = "legendary";
    public static final String FX_STAR = "star";
    public static final String FX_DOT = "dot";

    /** 归一：null / "none" → ""（其余原样，未知值渲染层自然降级为无特效贴图 + 缺图 WARN）。 */
    public KcardVariant {
        if (fx == null || "none".equals(fx)) fx = "";
    }

    public static final Codec<KcardVariant> CODEC = RecordCodecBuilder.create(i -> i.group(
        Codec.STRING.fieldOf("card").forGetter(KcardVariant::cardId),
        Codec.STRING.fieldOf("finish").forGetter(KcardVariant::finish),
        Codec.STRING.fieldOf("back").forGetter(KcardVariant::back),
        // optionalFieldOf：3.2.7 及以前存下的物品组件没有 fx 字段 → 读为 ""（无特效），旧物品不崩
        Codec.STRING.optionalFieldOf("fx", "").forGetter(KcardVariant::fx)
    ).apply(i, KcardVariant::new));

    public static final StreamCodec<ByteBuf, KcardVariant> STREAM_CODEC = StreamCodec.composite(
        ByteBufCodecs.STRING_UTF8, KcardVariant::cardId,
        ByteBufCodecs.STRING_UTF8, KcardVariant::finish,
        ByteBufCodecs.STRING_UTF8, KcardVariant::back,
        ByteBufCodecs.STRING_UTF8, KcardVariant::fx,
        KcardVariant::new);

    /** 与网站 variantKey 同格式：{@code cardId|legendary|finish|back}（fx 非空追加第 5 段）。 */
    public String key() {
        String k = cardId + "|" + LEVEL + "|" + finish + "|" + back;
        return fx.isEmpty() ? k : k + "|" + fx;
    }

    /** 反解 key（网站回包方向用）；非法格式返回 null，调用方忽略即可（网站将来加卡不崩）。 */
    public static KcardVariant fromKey(String key) {
        if (key == null) return null;
        String[] p = key.split("\\|");
        if ((p.length != 4 && p.length != 5) || !LEVEL.equals(p[1])) return null;
        return new KcardVariant(p[0], p[2], p[3], p.length == 5 ? p[4] : "");
    }
}
