package com.kghua.npcai.service;

import com.habitrain.lottery.api.player.HabiAssetResult;
import com.habitrain.lottery.api.player.HabiFailure;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.habitrain.lottery.api.player.HabiPlayerAssets;
import com.habitrain.lottery.api.player.HabiSystemItemApi;
import com.habitrain.lottery.api.skin.HabiSkinApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.habitrain.lottery.api.skin.SkinQuality;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.resources.ResourceLocation;

import java.util.Optional;
import java.util.UUID;

/**
 * habitrain 官方玩家资产 API（{@code com.habitrain.lottery.api.player}，API_VERSION=2）的适配层。
 *
 * 3.0.0（09-29）：上游把旧抽奖系统整块删了——金币（getCoins/addCoins）与抽数（getDraws/addDraws）
 * 连同 isEconomyActive 一起不复存在，绿苹果（greenApples）成为唯一货币。本文件随之改写：
 * 全 mod 只在这里碰 {@link HabiAssetResult}/{@link HabiFailure}，把「失败 → WebException」收敛到一处。
 *
 * ★ 本层**只读**（有意为之）：网站侧协议不提供任何绿苹果发放入口（用户拍板「绿苹果不发放、严格分离」）。
 * 需要发绿苹果的场合只有两种，都不经过这里：
 * - 邮件附件（{@code HabiMailApi.greenApples(n)} 随 MailDraft 投递，玩家在游戏内领取时才到账）
 * - 上游自己的奖励链路（每日任务 claim / 开箱 / 商店购买，各自内部已扣发）
 * 因此这里不暴露 addGreenApples/setGreenApples，少一条被误用的路。
 *
 * ★ 唯一例外（3.0.0，09-29）：「开箱交易」的箱子/钥匙跨玩家转移需要写入口，即本类下方
 * {@link #grantSystemItem}/{@link #consumeSystemItem} 两个方法——它们是本层**仅有的写方法**，
 * 只允许被 {@code CrateTradeService.transfer} 调用，且 id 必须来自 {@code CrateCatalog} 校验过的
 * crateId/keyId（由 {@code CrateService.crateItemId/keyItemId} 构造）。**与绿苹果无关**：
 * 绿苹果在本层依旧没有任何写入口，维护时不要拿这两个方法去写别的物品。
 *
 * 皮肤相关的读也收敛在此：颜色/品质一律问 {@link HabiSkinApi}，不再走 SRE 的 ItemSkinManager
 * ——内容包换成 habitrain_skins + pifu 之后，SRE 侧不再注册这些皮肤，旧写法恒返回灰色。
 */
public final class HabiAssets {

    private HabiAssets() {}

    /** 抽奖存档（世界 JSON）是否就绪；启动期/世界卸载中为 false */
    public static boolean ready() {
        return HabiLotteryApi.isReady();
    }

    /** 就绪断言：把「未就绪」变成明确错误码，而不是靠 NPE 兜底 */
    public static void requireReady() throws WebException {
        if (!HabiLotteryApi.isReady()) {
            throw new WebException("E_NOT_READY", HabiFailure.NOT_READY.message());
        }
    }

    /** 成功 → 新值；失败 → WebException（文案直接用作者的中文 message，本就是用户可读的） */
    public static int require(HabiAssetResult result, String fallbackMsg) throws WebException {
        if (result != null && result.ok()) {
            return result.newValue();
        }
        throw toException(result, fallbackMsg);
    }

    /** 失败结果 → WebException（结果本身为 null 时按内部错误处理） */
    public static WebException toException(HabiAssetResult result, String fallbackMsg) {
        HabiFailure f = result == null ? HabiFailure.INTERNAL_ERROR : result.failure();
        String msg = f != null && f.message() != null && !f.message().isBlank() ? f.message() : fallbackMsg;
        return new WebException(codeOf(f), msg);
    }

    // ---------- 绿苹果（只读） ----------

    /** 绿苹果余额（离线可读：走世界落盘，与上线时加载同一份） */
    public static int greenApples(UUID uuid) {
        try {
            return HabiLotteryApi.getGreenApples(uuid);
        } catch (Throwable t) {
            // 未就绪/存档损坏：按 0 显示而不是抛——余额展示不该把整页请求打死（写路径才需要严格）
            return 0;
        }
    }

    /** 玩家资产快照（在线状态 + 绿苹果 + 阵营卡 + 皮肤 + 头衔）；异常时返回 null 由调用方兜底 */
    public static HabiPlayerAssets snapshot(UUID uuid) {
        try {
            return HabiLotteryApi.snapshot(uuid);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------- 皮肤读（颜色/品质一律问内容包注册表） ----------

    /** 皮肤定义（未注册返回 empty）。typed 形式统一走 {@link HabiSkinApi#find} */
    public static Optional<SkinDefinition> skin(String type, String id) {
        if (type == null || id == null || type.isBlank() || id.isBlank()) {
            return Optional.empty();
        }
        try {
            return HabiSkinApi.find(type, id);
        } catch (Throwable t) {
            return Optional.empty();
        }
    }

    /** 皮肤染色颜色；未注册 → -1（前端兜底） */
    public static int skinColor(String type, String id) {
        return skin(type, id).map(SkinDefinition::color).orElse(-1);
    }

    /** 皮肤品质；未注册或无品质 → empty */
    public static Optional<SkinQuality> skinQuality(String type, String id) {
        return skin(type, id).map(SkinDefinition::quality).filter(q -> q != null);
    }

    // ---------- 箱子/钥匙（本层仅有的写入口，只服务开箱交易的 crate/key 转移） ----------

    /**
     * 增加玩家持有的系统物品（箱子/钥匙）。离线玩家同样可写（上游走世界落盘，只要存档就绪）。
     * 返回值 = 变更后的持有数；失败 → WebException（文案用作者中文 message），存档未就绪 → E_NOT_READY。
     *
     * ○ {@code id} 必须是 {@code CrateService.crateItemId/keyItemId} 产出的带命名空间物品 id
     *   （{@code habitrain_lottery:crate_x} / {@code habitrain_lottery:key_x}）——上游对这两个前缀有特判，
     *   命名空间错=操作失败。调用方（只有 {@code CrateTradeService}）已用 CrateCatalog 校验过 crateId。
     */
    public static int grantSystemItem(UUID uuid, ResourceLocation id, int amount) throws WebException {
        return require(HabiSystemItemApi.grant(uuid, id, amount), "物品变更失败");
    }

    /** 扣减玩家持有的系统物品；余量不足等由上游判 INVALID_VALUE（映射见 {@link #codeOf}）。语义同 grant */
    public static int consumeSystemItem(UUID uuid, ResourceLocation id, int amount) throws WebException {
        return require(HabiSystemItemApi.consume(uuid, id, amount), "物品变更失败");
    }

    // ---------- 失败映射 ----------

    /** 作者失败原因 → 网站错误码（文案仍透传作者的中文描述） */
    private static String codeOf(HabiFailure f) {
        if (f == null) {
            return "E_INTERNAL";
        }
        return switch (f) {
            case NOT_READY -> "E_NOT_READY";
            case INVALID_OPERATION, INVALID_VALUE, UNKNOWN_CARD_TYPE, UNKNOWN_SKIN_TYPE,
                 UNKNOWN_SKIN, SKIN_NOT_UNLOCKED -> "E_VALIDATION";
            case PLAYER_OFFLINE -> "E_OFFLINE";
            case NOT_FOUND, TITLE_NOT_OWNED -> "E_NOT_FOUND";
            case DUPLICATE_GRANT -> "E_ALREADY_OWNED";
            // NONE / CORRUPT_STORAGE / WRITE_FAILED / INTERNAL_ERROR / MAILBOX_CORRUPT
            // 以及作者以后新增的原因（走 default）→ 服务端内部错误
            default -> "E_INTERNAL";
        };
    }
}
