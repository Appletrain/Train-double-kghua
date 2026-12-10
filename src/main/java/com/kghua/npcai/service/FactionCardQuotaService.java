package com.kghua.npcai.service;

import com.habitrain.lottery.backpack.DailyFactionCardService;
import com.habitrain.lottery.storage.PlayerLotteryData;
import com.habitrain.lottery.storage.PlayerLotteryStore;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * 小脑「单次扣身份卡次数」惩罚的配额适配层。
 *
 * <p>只调用 habitrain-lottery 1.2.1 已有的公开类/方法，<b>不修改 Mike 的仓库</b>：</p>
 * <ul>
 *   <li>{@link DailyFactionCardService#MAX_DAILY_USES} / {@link DailyFactionCardService#MAX_BONUS_USES}
 *       与 {@link DailyFactionCardService#remaining(ServerPlayer)}：日切、基础次数、突破上限卡额外次数
 *       都以作者实现为准；</li>
 *   <li>{@link PlayerLotteryStore} 的公开 load/update/flush/rollback：与作者
 *       {@code recordSuccessfulUse} 写同一份世界存档。</li>
 * </ul>
 *
 * <p>语义：把当日 {@code factionCardUsesToday} 增加 N（即可用次数减少 N），不超过
 * 基础次数 + 突破上限卡 bonus，已经为 0 时不会扣成负数。跨日会先由
 * {@code remaining()} 触发作者自己的日切归零逻辑。</p>
 *
 * <p>若上游以后提供公开的扣除 API，优先切换到上游方法，删掉这里的存档字段操作。</p>
 */
public final class FactionCardQuotaService {
    private FactionCardQuotaService() {}

    /** 今日剩余身份卡次数；未就绪/异常按 0 处理，不把调用方打崩。 */
    public static int remaining(ServerPlayer player) {
        if (player == null) {
            return 0;
        }
        try {
            return DailyFactionCardService.remaining(player);
        } catch (Throwable failure) {
            return 0;
        }
    }

    /**
     * 扣除玩家当日身份卡可用次数。
     *
     * @return 实际扣除次数；0 表示今日已无可用次数、lottery 未就绪或落盘失败（已回滚）
     */
    public static int deduct(ServerPlayer player, int amount) {
        if (player == null || amount <= 0) {
            return 0;
        }
        PlayerLotteryStore store = PlayerLotteryStore.get();
        if (!store.isTakeoverActive()) {
            return 0;
        }
        UUID uuid = player.getUUID();
        if (store.isLoadFailed(uuid)) {
            return 0;
        }
        // remaining() 会先按作者规则处理跨日归零（重置今日 used/bonus）。
        int remaining = DailyFactionCardService.remaining(player);
        if (remaining <= 0) {
            return 0;
        }
        int deduct = Math.min(amount, remaining);
        PlayerLotteryData before = store.getOrLoad(uuid).copy();
        boolean wasDirty = store.isDirty(uuid);
        store.update(uuid, data -> {
            long max = (long) DailyFactionCardService.MAX_DAILY_USES
                    + Math.min(DailyFactionCardService.MAX_BONUS_USES,
                               Math.max(0, data.factionCardBonusUsesToday));
            data.factionCardUsesToday = (int) Math.min(max,
                    (long) Math.max(0, data.factionCardUsesToday) + deduct);
        });
        if (!store.flush(uuid)) {
            store.restoreSnapshot(uuid, before, wasDirty);
            return 0;
        }
        return deduct;
    }
}
