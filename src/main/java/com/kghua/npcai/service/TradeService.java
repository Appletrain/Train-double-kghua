package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiSkinPlayerApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.habitrain.lottery.api.skin.SkinQuality;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 皮肤交易服务（网站 trade.*）：
 * 挂牌数据存网站 SQLite（网页侧）；本服务的 create/buy 只做皮肤/金币的权威转移。
 *
 * <p>2.6.1（09-17）：皮肤/金币读写全部改走作者官方 API（{@link HabiSkinPlayerApi} /
 * {@link HabiLotteryApi}），「在线走 SRE、离线走 store + flush」的两套写法合并成一套——
 * 作者 API 自己会在玩家在线时把结果镜像回 SRE 运行时。皮肤类型白名单也不再硬编码
 * （原来写死 knife/gun/bat/grenade/hat），改用作者注册的 {@link SkinDefinition#SUPPORTED_TYPES}，
 * 作者以后加类型（帽子就是这么来的）这里不用改。
 * 所有写操作由 WebBridge 主线程串行派发，天然原子；buy 重校验「卖家仍持有」兜底并发重复购买。
 *
 * <p>2.6.2（09-18）：**删除「买家离线 → 排队」分支，离线也当场转移**（09-18 帽子重复成交事故根因）。
 * 排队把一笔交易拆成两步：网站收到 {@code queued} 就结算 K币并下架挂牌，而卖家的 lock 要等买家上线才跑。
 * 结果 ①卖家在窗口期内仍持有该皮肤，可以重新上架、把同一件皮肤卖第二次（挂牌唯一索引
 * {@code uq_trade_seller_skin} 只挡同时存在的重复单，挡不住先后两单）；②后一笔排队结算时 preflight
 * 已经不过关（该皮肤已被售出），买家 K币已扣却永远拿不到皮肤——coinless 模式下 mod 不知道 K币，
 * 连退款都做不到。2.6.1 起作者 API 的离线写本身就是权威落盘（成功即已写盘、失败自行回滚），
 * 买家上线时 {@code onPlayerJoin} 的 reconcile 会把整个 unlocked 表推给 SRE，游戏内照样到账，
 * 所以排队已无必要。只有历史遗留的排队条目还需要 flush（见 {@link PendingTradeQueue#flushPlayer}）。
 *
 * <p>3.1.1（10-05）：**按份出售**（用户反馈的最大损失源：有 5 份的皮肤卖 1 份被整款 lock 搬走）。
 * 份数走 {@link SkinCopies}（全反射上游 {@code ownedSkinCounts}）；成交只把卖家份数 -1、份数归零才
 * 真 lock；买家已拥有时 +1 而不是拒绝（"E_ALREADY_OWNED" 在份数模式下不存在）。同日补 settleId
 * 幂等（网站超时重试不再有二次成交风险）+ 管理端 {@code trade.reset}/{@code trade.repair}。
 * 无份数能力的旧 habitrain（1.1.6 等）自动回退旧的整行锁定语义，每进程恰一条告警。
 *
 * <p>3.2.4（10-08）：**整批整卖**（网站 v20 配套）。create/buy 增 {@code quantity}（1~999，缺省 1）：
 * preflight 要求卖家有效份数 ≥ quantity（无份数环境只放行 1）；买家到手 +quantity（新解锁的补 set(quantity)）；
 * releaseSeller / undoBuyer / 回执全按 quantity 位移。网站靠 hello caps 的 {@code trade.quantity} 门控数量输入，
 * 老 mod 上数量恒 1、多笔挂牌照常可用。
 */
public final class TradeService {

    private static final long PRICE_MIN = 1;
    private static final long PRICE_MAX = 1_000_000;

    /** 管理端交易重置/份数修复（3.1.1）：网站已 requireAdmin，本侧再过 HandlerUtil.requireAdmin */
    public static final String RESET_CONFIRM = "清空交易";
    public static final String REPAIR_CONFIRM = "修复皮肤份数";
    private static final int REPAIR_MAX_ITEMS = 500;

    /** 已处理 settleId 的 LRU（防网站重试/Node 重启重放导致重复交易；≤5000 内存有界；与 CardTradeService 同款） */
    private static final Map<String, Boolean> SEEN = new LinkedHashMap<>(5000, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 5000;
        }
    };

    private TradeService() {}

    /**
     * 上架前置校验（不落挂牌；挂牌由网站 SQLite 负责）：参数合法 + 玩家确实拥有该皮肤。
     *
     * 3.0.0（09-29）：原来这里还要检查「经济接管已激活」（{@code HabiLotteryApi.isEconomyActive}），
     * 那个概念随抽奖换血一起消失了——金币不再是抽奖资产，mod 侧**不存在**任何货币可以分叉。
     */
    public static JsonObject create(MinecraftServer server, String gameId, String type, String skin, long price,
            boolean coinless, int quantity) throws WebException {
        requireTradeReady(type, skin, price);
        requireQuantity(quantity);
        noteLegacyCoinless(coinless);
        UUID uuid = OfflineUuid.of(gameId);
        String canonical = canonicalType(type);
        if (!HabiSkinPlayerApi.isUnlocked(uuid, canonical, skin)) {
            throw new WebException("E_VALIDATION", "您没有该皮肤，无法上架");
        }
        // 整批上架（3.2.4）：单笔数量不得超过持有份数；「Σ已挂牌 防超卖」在网站侧
        // （只有网站知道该卖家该皮肤的挂牌总量），这里是 mod 侧单笔兜底。
        if (quantity > 1) {
            if (!SkinCopies.available()) {
                throw new WebException("E_UNSUPPORTED", "当前服务器不支持整批上架");
            }
            int cnt = SkinCopies.count(uuid, canonical, skin);
            if (cnt < 0) {
                throw new WebException("E_INTERNAL", "皮肤份数读取失败，请稍后再试");
            }
            if (Math.max(1, cnt) < quantity) {
                throw new WebException("E_VALIDATION", "份数不足（当前持有 " + Math.max(1, cnt) + " 份）");
            }
        }

        JsonObject r = new JsonObject();
        r.addProperty("verified", true);
        r.addProperty("quantity", quantity);
        return r;
    }

    /**
     * 购买（3.1.1 起带 settleId 幂等；3.2.4 起带 quantity 整批）：
     * 1) settleId 查重（重复 → duplicate:true，不再执行）  2) 参数合法 + 卖家有效份数 ≥ quantity（并发兜底）
     * 3) 转移：买家先到手（未有 → 解锁(+set)；已有 → 份数 +quantity），卖家再脱手（份数 -quantity，归零才 lock+卸装）
     *    —— **买家离线也当场执行**（2.6.2 起不再排队，见类注释）。
     * 成交记一条已完成历史（PendingTradeQueue.recordDone，带 settleId 与 quantity），买卖双方在「我的订单」可见。
     * coinless 恒为 true（网站在 K币模式下总是这么发）：mod 侧不动钱。
     */
    public static JsonObject buy(MinecraftServer server, String buyerGameId, String sellerGameId,
            String type, String skin, long price, boolean coinless, String settleId, int quantity) throws WebException {
        if (hasSeen(settleId)) {
            NpcAiMod.LOGGER.info("[交易] settleId 重复（已执行过，直接返回）：{}", settleId);
            return duplicateResult(price);
        }
        UUID buyerUuid = OfflineUuid.of(buyerGameId);
        UUID sellerUuid = OfflineUuid.of(sellerGameId);
        Plan plan = preflight(type, skin, price, buyerUuid, sellerUuid, coinless, quantity);

        JsonObject r = transfer(buyerUuid, buyerGameId, sellerGameId, sellerUuid, type, skin, price, true, plan, settleId);
        if (settleId != null && !settleId.isBlank()) {
            synchronized (SEEN) {
                SEEN.put(settleId, Boolean.TRUE);
            }
        }
        ServerPlayer buyer = server.getPlayerList().getPlayerByName(buyerGameId);
        if (buyer != null) {
            buyer.sendSystemMessage(Component.literal("§a交易成功：" + type + ":" + skin
                + (quantity > 1 ? " ×" + quantity + " 份" : "") + " 已到账！"));
        }
        return r;
    }

    /**
     * 历史遗留排队条目的结算专用（PendingTradeQueue.flushPlayer 调用）：只处理 2.6.2 之前
     * 入队的条目，新交易一律在 buy() 里当场完成。买家必在线（JOIN 事件传入的玩家对象）：
     * 不新增历史记录，由队列自行把条目标记为 done/failed。
     * ⚠ 绝不能再 getPlayerByName 按名重查买家：ServerPlayConnectionEvents.JOIN 触发时玩家尚未
     * 注册进 PlayerList，按名查询恒返回 null → 走到「买家离线」分支 → 循环内结构性修改 ENTRIES →
     * 增强 for 迭代器抛 ConcurrentModificationException 炸断 JOIN 事件 → 该买家"连接中断"进不去
     * （08-28 事故根因）。2.6.2 删掉入队分支后这条更硬：JOIN 里只会做转移，不会再改 ENTRIES。
     */
    static JsonObject buyForQueue(MinecraftServer server, ServerPlayer buyer, String sellerGameId,
            String type, String skin, long price, boolean coinless, int quantity) throws WebException {
        String buyerGameId = buyer.getName().getString();
        UUID buyerUuid = OfflineUuid.of(buyerGameId);
        UUID sellerUuid = OfflineUuid.of(sellerGameId);
        Plan plan = preflight(type, skin, price, buyerUuid, sellerUuid, coinless, quantity);
        return transfer(buyerUuid, buyerGameId, sellerGameId, sellerUuid, type, skin, price, false, plan, null);
    }

    /** 一次成交的转移计划：copyMode=true 走份数语义（3.1.1）；sellerCopies/quantity 仅在 copyMode 下有意义 */
    private record Plan(boolean copyMode, int sellerCopies, int quantity) {}

    /**
     * 前置校验（卖家有效份数 + 买家状态）。入队分支与在线分支共用。
     *
     * 3.0.0：原来的「经济接管 + 买家金币」两项已删——mod 侧不再持有任何货币，
     * K币的余额预检与扣收全在网站账本（{@code rest_kwallets}）里完成，这里的职责收窄为
     * **只保证皮肤这一件实物的转移不会重复**。
     *
     * 3.1.1 份数语义（copyMode）：
     * - 卖家有效份数 = 已解锁 ? max(1, 份数) : 0。已解锁但份数缺记录按 1（normalize 会给已解锁的补 1，
     *   这里的 max 只兜写盘间隙）；**未解锁但份数残留**（旧整行 lock 不改份数）按 0 —— 绝不二次卖出；
     * - 份数读不出来（SkinCopies.count=-1）→ 本单整体回退旧语义，抛错比按 0 处理安全；
     * - 买家已拥有**不再拒绝**（买到的是第 N+1 份，E_ALREADY_OWNED 在份数模式下不存在）。
     * 旧语义（无份数环境）完全保持原逻辑，含买家已拥有的拒绝。
     *
     * 3.2.4 整批：卖家有效份数必须 ≥ quantity；无份数环境（含份数读取降级）只放行 quantity=1。
     */
    private static Plan preflight(String type, String skin, long price, UUID buyerUuid, UUID sellerUuid,
            boolean coinless, int quantity) throws WebException {
        requireTradeReady(type, skin, price);
        requireQuantity(quantity);
        noteLegacyCoinless(coinless);
        String canonical = canonicalType(type);

        boolean sellerUnlocked = HabiSkinPlayerApi.isUnlocked(sellerUuid, canonical, skin);
        boolean copyMode = SkinCopies.available();
        int sellerCopies = -1;
        if (copyMode) {
            int cnt = SkinCopies.count(sellerUuid, canonical, skin);
            if (cnt < 0) {
                copyMode = false; // 份数读取失败 → 本单回退旧语义
            } else {
                sellerCopies = sellerUnlocked ? Math.max(1, cnt) : 0;
            }
        }

        if (copyMode) {
            if (sellerCopies < quantity) {
                throw new WebException("E_NOT_FOUND", quantity > 1
                    ? "卖家剩余份数不足（剩 " + sellerCopies + " 份）"
                    : "该皮肤已被售出");
            }
        } else {
            if (quantity > 1) {
                throw new WebException("E_UNSUPPORTED", "当前服务器不支持整批购买");
            }
            if (!sellerUnlocked) {
                throw new WebException("E_NOT_FOUND", "该皮肤已被售出");
            }
            if (HabiSkinPlayerApi.isUnlocked(buyerUuid, canonical, skin)) {
                throw new WebException("E_ALREADY_OWNED", "您已有该皮肤！");
            }
        }
        return new Plan(copyMode, sellerCopies, quantity);
    }

    /**
     * 转移核心：**只搬皮肤这一件实物，不碰任何货币**。
     *
     * 3.0.0（09-29）的重大简化：金币随抽奖换血消失后，这里不再有「扣买家的钱 / 给卖家 95%」这两步，
     * 于是原来那个「扣款失败就把皮肤锁回去」的回滚分支也一并没了——皮肤解锁是唯一写操作，
     * 失败了直接抛，不存在「钱已扣、货未到」的中间态。K币的扣收与 95% 分成由网站账本在同一事务里做。
     *
     * 顺序（仍然是：买家先到手，卖家再脱手）：
     * 1. 买家到手：未解锁 → 官方 unlock（份数自动播种 1，quantity>1 再 set 成 quantity）；
     *    已解锁且份数模式 → 份数 +quantity（3.1.1 的 +1、3.2.4 起整批）；
     * 2. 卖家脱手（{@link #releaseSeller}）：份数 -quantity，还有剩就不动锁定；整个批次卖空才卸装 + lock；
     * 3. 卖家侧任一步失败 → {@link #undoBuyer} 反向回滚买家侧，交易整体不成立。
     *
     * 买家在线/离线走同一条路径（作者 API 的 uuid 版离线同样权威落盘），
     * record=true 时补一条已完成历史（队列结算路径不重复记，由队列自己标记条目）。
     */
    private static JsonObject transfer(UUID buyerUuid, String buyerGameId, String sellerGameId,
            UUID sellerUuid, String type, String skin, long price, boolean record, Plan plan,
            String settleId) throws WebException {
        String canonical = canonicalType(type);
        boolean buyerAlready = HabiSkinPlayerApi.isUnlocked(buyerUuid, canonical, skin);

        // ---- 1) 买家先到手 ----
        if (buyerAlready && !plan.copyMode()) {
            throw new WebException("E_ALREADY_OWNED", "您已有该皮肤！"); // 旧语义防御（preflight 已拦，正常不可达）
        }
        if (buyerAlready) {
            if (!SkinCopies.add(buyerUuid, canonical, skin, plan.quantity())) {
                throw new WebException("E_INTERNAL", "皮肤份数增加失败");
            }
        } else {
            HabiAssets.require(HabiSkinPlayerApi.unlock(buyerUuid, canonical, skin), "皮肤解锁失败");
            // 整批：unlock 只播种 1 份，补 set 成 quantity（含份数残留的买家——set 覆盖而非叠加，语义精确）
            if (plan.quantity() > 1 && !SkinCopies.set(buyerUuid, canonical, skin, plan.quantity())) {
                // set 失败已内部回滚；再把刚解锁的买家锁回去——成交未成立，绝不留下「白得 1 份」
                try {
                    HabiAssets.require(HabiSkinPlayerApi.lock(buyerUuid, canonical, skin), "皮肤回滚失败");
                } catch (Throwable t) {
                    NpcAiMod.LOGGER.error("[交易] 买家解锁回滚失败（需人工核对）：{} {}:{}", buyerUuid, canonical, skin, t);
                }
                throw new WebException("E_INTERNAL", "皮肤份数设置失败");
            }
        }

        // ---- 2) 卖家脱手（失败 → 回滚买家） ----
        int remaining;
        try {
            remaining = releaseSeller(sellerUuid, canonical, skin, plan);
        } catch (Throwable t) {
            undoBuyer(buyerUuid, buyerAlready, canonical, skin, plan);
            if (t instanceof WebException we) throw we;
            throw new WebException("E_INTERNAL", "皮肤转移失败");
        }

        // 成交即记一条已完成历史（queue 结算路径不重复记，由队列自己标记条目）
        if (record) {
            PendingTradeQueue.recordDone(buyerGameId, sellerGameId, canonical, skin, price, settleId, plan.quantity());
        }

        // coinless 恒为 true（网站在 K币模式下总是这么发）：mod 侧不动钱，
        // 这个字段是给网站确认「货币那半边没被我们碰过」用的。
        JsonObject r = new JsonObject();
        r.addProperty("paid", price);
        r.addProperty("coinless", true);
        r.addProperty("remaining", remaining);
        r.addProperty("quantity", plan.quantity());
        r.addProperty("copyMode", plan.copyMode());
        return r;
    }

    /**
     * 卖家脱手：份数 -quantity；还有剩 → 只降份数（不 lock、不卸装，玩家继续穿着/可用）；
     * 整个批次卖空（剩余 0）→ 卸装 + lock + 清份数。
     * 归零分支的顺序刻意「先 lock 后清份数」：任何中途崩溃只会留下 unlocked=false + 份数残留
     * （死数据：preflight 的有效份数公式按 0 处理），绝不留下「还能穿/还能卖」的活数据。
     * @return 卖家剩余份数（旧语义恒 0）
     */
    private static int releaseSeller(UUID sellerUuid, String canonical, String skin, Plan plan) throws WebException {
        if (!plan.copyMode()) {
            // 旧语义（无份数环境）：卸装 + 整行锁定
            if (skin.equals(HabiSkinPlayerApi.equipped(sellerUuid, canonical))) {
                HabiAssets.require(HabiSkinPlayerApi.equip(sellerUuid, canonical, "default"), "皮肤卸下失败");
            }
            HabiAssets.require(HabiSkinPlayerApi.lock(sellerUuid, canonical, skin), "皮肤移除失败");
            return 0;
        }

        int remaining = Math.max(0, plan.sellerCopies() - plan.quantity());
        if (remaining > 0) {
            if (!SkinCopies.set(sellerUuid, canonical, skin, remaining)) {
                throw new WebException("E_INTERNAL", "皮肤份数更新失败");
            }
            return remaining;
        }

        if (skin.equals(HabiSkinPlayerApi.equipped(sellerUuid, canonical))) {
            HabiAssets.require(HabiSkinPlayerApi.equip(sellerUuid, canonical, "default"), "皮肤卸下失败");
        }
        HabiAssets.require(HabiSkinPlayerApi.lock(sellerUuid, canonical, skin), "皮肤移除失败");
        if (!SkinCopies.set(sellerUuid, canonical, skin, 0)) {
            // 只影响账本整洁（unlocked 已为 false，preflight 不会再放行上架）；不因它毁掉已完成的成交
            NpcAiMod.LOGGER.warn("[交易] 卖家份数清零失败（不影响成交）：{} {}:{}", sellerUuid, canonical, skin);
        }
        return 0;
    }

    /** 卖家脱手失败 → 回滚买家侧到手操作（尽力而为；失败只记日志，交由网站恢复扫描兜底） */
    private static void undoBuyer(UUID buyerUuid, boolean buyerAlready, String canonical, String skin, Plan plan) {
        try {
            if (buyerAlready) {
                if (!SkinCopies.add(buyerUuid, canonical, skin, -plan.quantity())) {
                    NpcAiMod.LOGGER.error("[交易] 买家份数回滚失败：{} {}:{}", buyerUuid, canonical, skin);
                }
            } else {
                // 刚解锁的买家：锁回去。unlock 播种的份数留着无碍——等价于「卖掉又退回」的陈旧态，
                // 有效份数公式（未解锁 → 0）不会再把它算成可售
                HabiAssets.require(HabiSkinPlayerApi.lock(buyerUuid, canonical, skin), "皮肤回滚失败");
            }
        } catch (Throwable t) {
            NpcAiMod.LOGGER.error("[交易] 买家回滚失败（需人工核对）：{} {}:{}", buyerUuid, canonical, skin, t);
        }
    }

    /** settleId 是否已处理过（空 settleId 恒 false = 不幂等，兼容旧网站协议） */
    private static boolean hasSeen(String settleId) {
        if (settleId == null || settleId.isBlank()) return false;
        synchronized (SEEN) {
            return SEEN.containsKey(settleId);
        }
    }

    /** 重复请求的统一回执（applied=false：网站恢复扫描遇到它按「已执行」结算） */
    private static JsonObject duplicateResult(long price) {
        JsonObject r = new JsonObject();
        r.addProperty("applied", false);
        r.addProperty("duplicate", true);
        r.addProperty("paid", price);
        r.addProperty("coinless", true);
        return r;
    }

    /**
     * 我的仓库皮肤（upstream 落盘权威，离线可读）：wire 类型 revolver→gun，去 default。
     * 3.0.0 起补上中文名与品质（网站交易页要按品质配色、按名字搜索）。
     * 3.1.1 起补 count（持有份数，仅份数环境返回；网站按份出售据此显示「×N」）。
     */
    public static JsonObject mySkins(MinecraftServer server, String gameId) {
        UUID uuid = OfflineUuid.of(gameId);
        JsonArray arr = new JsonArray();
        // unlockedAll 已按 canonical 归并（gun→revolver，不会再出现 gun/revolver 双键）
        Map<String, List<String>> owned = safeUnlocked(uuid);
        for (Map.Entry<String, List<String>> e : owned.entrySet()) {
            String type = wireType(e.getKey()); // 对外统一 gun
            if (e.getValue() == null) continue;
            for (String skin : e.getValue()) {
                if (skin == null || "default".equals(skin)) continue;
                JsonObject o = new JsonObject();
                o.addProperty("type", type);
                o.addProperty("skin", skin);
                int cnt = SkinCopies.count(uuid, canonicalType(type), skin);
                if (cnt >= 0) o.addProperty("count", Math.max(1, cnt)); // 已解锁下限 1；读取失败不返回该键
                o.addProperty("name", LangDict.skinName(server, type, skin));
                o.addProperty("color", HabiAssets.skinColor(canonicalType(type), skin));
                SkinQuality q = HabiAssets.skinQuality(canonicalType(type), skin).orElse(null);
                o.addProperty("quality", q == null ? "" : q.id());
                o.addProperty("qualityLabel", q == null ? "" : LangDict.qualityLabel(server, q.id()));
                arr.add(o);
            }
        }
        JsonObject r = new JsonObject();
        r.add("skins", arr);
        return r;
    }

    /** 我的交易订单（交易中+已完成）：买家或卖家参与的全部记录，mod 落盘权威 */
    public static JsonObject orders(MinecraftServer server, String gameId) {
        return PendingTradeQueue.orders(gameId);
    }

    /**
     * 管理端交易重置（3.1.1）：{@code {dryRun:true}} 只回全量条目（审计，不落任何写）；
     * {@code {confirm:'清空交易'}} 才真清——重写 pending_trades.json=[]。
     * 网站侧事务（未结算补偿 + 清 8 张表）**先于**本命令执行（见网站 trade/admin 路由注释）；
     * 本侧只负责清 mod 内存与文件。幂等：重复调用只是再清一次空表。
     */
    public static JsonObject reset(JsonObject args) throws WebException {
        boolean dryRun = args.has("dryRun") && !args.get("dryRun").isJsonNull() && args.get("dryRun").getAsBoolean();
        if (dryRun) {
            return PendingTradeQueue.audit();
        }
        String confirm = args.has("confirm") && !args.get("confirm").isJsonNull()
            ? args.get("confirm").getAsString() : "";
        if (!RESET_CONFIRM.equals(confirm)) {
            throw new WebException("E_VALIDATION", "确认口令不正确");
        }
        return PendingTradeQueue.reset();
    }

    /**
     * 管理端皮肤份数修复（3.1.1，一次性存量修复）：把旧「整行 lock」事故吃掉的份数还给玩家。
     *
     * <p>items: [{gameId,type,skin,sold}]，sold = 台账已结算卖出数 + 已转移未结算数（网站审计算出）。
     * 每项 remaining = max(0, 当前份数 - (sold - 已应用sold))；≥1 → （未解锁先补官方解锁）set(remaining)；
     * =0 → set(0)。幂等键文件（{@link TradeRepairStore}）防二次扣减；sold 变大只补差额。
     *
     * <p>前置：TRADE_DISABLED=1 ∧ 新 jar ∧ 先重置后修复（网站侧保证）；本侧探测份数能力，
     * 无份数环境直接拒绝（否则会把「已卖出的份」又还回去）。
     */
    public static JsonObject repair(JsonObject args) throws WebException {
        String confirm = args.has("confirm") && !args.get("confirm").isJsonNull()
            ? args.get("confirm").getAsString() : "";
        if (!REPAIR_CONFIRM.equals(confirm)) {
            throw new WebException("E_VALIDATION", "确认口令不正确");
        }
        if (!SkinCopies.available()) {
            throw new WebException("E_UNSUPPORTED", "当前 habitrain 版本不支持皮肤份数，无法执行份数修复");
        }
        if (!TradeRepairStore.ready()) {
            throw new WebException("E_INTERNAL", "修复幂等键文件损坏，已停止修复（请人工检查 npctalltome/trade_repair.json）");
        }
        JsonElement itemsEl = args.get("items");
        if (itemsEl == null || !itemsEl.isJsonArray()) {
            throw new WebException("E_VALIDATION", "缺少修复清单");
        }
        JsonArray items = itemsEl.getAsJsonArray();
        if (items.size() == 0 || items.size() > REPAIR_MAX_ITEMS) {
            throw new WebException("E_VALIDATION", "修复清单为空或过多");
        }
        HabiAssets.requireReady();

        JsonArray results = new JsonArray();
        int applied = 0, skipped = 0, failed = 0;
        for (JsonElement el : items) {
            if (!el.isJsonObject()) throw new WebException("E_VALIDATION", "修复条目不合法");
            JsonObject it = el.getAsJsonObject();
            String gameId = it.has("gameId") && !it.get("gameId").isJsonNull() ? it.get("gameId").getAsString() : "";
            String type = it.has("type") && !it.get("type").isJsonNull() ? it.get("type").getAsString() : "";
            String skin = it.has("skin") && !it.get("skin").isJsonNull() ? it.get("skin").getAsString() : "";
            int sold;
            try {
                sold = it.get("sold").getAsInt();
            } catch (Exception e) {
                throw new WebException("E_VALIDATION", "修复条目不合法");
            }
            String canonical = canonicalType(type);
            if (gameId.isBlank() || gameId.length() > 64 || sold < 1
                || !SkinDefinition.SUPPORTED_TYPES.contains(canonical)) {
                throw new WebException("E_VALIDATION", "修复条目不合法");
            }
            requireSkinName(skin);

            String key = gameId + "|" + canonical + "|" + skin;
            int already = TradeRepairStore.appliedSold(key);
            int delta = sold - already;

            JsonObject o = new JsonObject();
            o.addProperty("gameId", gameId);
            o.addProperty("type", canonical);
            o.addProperty("skin", skin);
            o.addProperty("sold", sold);
            if (delta <= 0) {
                o.addProperty("status", "skipped");
                o.addProperty("msg", "已修复过（已应用 sold=" + already + "）");
                skipped++;
                results.add(o);
                continue;
            }

            UUID uuid = OfflineUuid.of(gameId);
            int before = SkinCopies.count(uuid, canonical, skin);
            if (before < 0) {
                o.addProperty("status", "failed");
                o.addProperty("msg", "份数读取失败");
                failed++;
                results.add(o);
                continue;
            }
            int remaining = Math.max(0, before - delta);
            String err = null;
            if (remaining >= 1 && !HabiSkinPlayerApi.isUnlocked(uuid, canonical, skin)) {
                try {
                    HabiAssets.require(HabiSkinPlayerApi.unlock(uuid, canonical, skin), "解除锁定失败");
                } catch (WebException we) {
                    err = we.getMessage();
                }
            }
            if (err == null && !SkinCopies.set(uuid, canonical, skin, remaining)) {
                err = "份数更新失败";
            }
            o.addProperty("before", before);
            o.addProperty("after", remaining);
            if (err == null) {
                TradeRepairStore.record(key, sold);
                o.addProperty("status", "repaired");
                applied++;
            } else {
                o.addProperty("status", "failed");
                o.addProperty("msg", err);
                failed++;
            }
            results.add(o);
        }
        NpcAiMod.LOGGER.warn("[交易] 皮肤份数修复完成：应用 {} / 跳过 {} / 失败 {}", applied, skipped, failed);
        JsonObject r = new JsonObject();
        r.addProperty("applied", applied);
        r.addProperty("skipped", skipped);
        r.addProperty("failed", failed);
        r.add("items", results);
        return r;
    }

    // ---------- 工具 ----------

    /** 数量合法性：1~999（网站按 hello caps 的 trade.quantity 门控后才会发 >1；这里兜底旧协议/手改请求） */
    static void requireQuantity(int quantity) throws WebException {
        if (quantity < 1 || quantity > 999) {
            throw new WebException("E_VALIDATION", "数量需在 1~999 之间");
        }
    }

    /** 参数合法性（类型白名单来自作者注册类型 / 皮肤名安全 / 价格范围） */
    private static void requireTradeReady(String type, String skin, long price) throws WebException {
        if (!SkinDefinition.SUPPORTED_TYPES.contains(canonicalType(type))) {
            throw new WebException("E_VALIDATION", "未知的武器种类");
        }
        requireSkinName(skin);
        if (price < PRICE_MIN || price > PRICE_MAX) {
            throw new WebException("E_VALIDATION", "价格需在 " + PRICE_MIN + "~" + PRICE_MAX + " 金币之间");
        }
    }

    /** 皮肤名合法性（与网站 SKIN_RE 同口径；上架/份数修复/皮肤赠送共用） */
    static void requireSkinName(String skin) throws WebException {
        if (skin == null || skin.isBlank()
            || skin.contains("/") || skin.contains("\\") || skin.contains(".") || skin.contains("..")
            || !skin.equals(skin.trim().toLowerCase(Locale.ROOT))) {
            throw new WebException("E_VALIDATION", "皮肤名称不合法");
        }
    }

    /** wire 类型 → canonical（小写、去命名空间、gun→revolver）；换算规则收在 {@link LangDict} 一处（SkinGiftService 共用） */
    static String canonicalType(String type) {
        return LangDict.canonical(type);
    }

    /** canonical → wire（对外统一 gun） */
    private static String wireType(String canonical) {
        return LangDict.wire(canonical);
    }

    private static Map<String, List<String>> safeUnlocked(UUID uuid) {
        try {
            Map<String, List<String>> m = HabiSkinPlayerApi.unlockedAll(uuid);
            return m == null ? Map.of() : m;
        } catch (Throwable t) {
            return Map.of();
        }
    }

    /**
     * 兼容旧网站的 {@code coinless} 形参：3.0.0 起 mod 侧不再有任何货币，
     * 这个开关已无分支可切。网站恒发 true，所以正常情况下一行日志都不会有；
     * 若有旧版网站发 false，说明它以为 mod 还会扣金币——记一条 warn 便于发现版本错配，
     * 但不拒绝（拒绝会把一整笔已经付过 K币 的交易卡死）。
     */
    private static void noteLegacyCoinless(boolean coinless) {
        if (!coinless) {
            NpcAiMod.LOGGER.warn("[交易] 收到 coinless=false（旧协议）。mod 侧已无金币概念，按 coinless 处理；请更新网站版本");
        }
    }
}
