package com.kghua.npcai.match;

import io.wifi.starrailexpress.game.GameUtils;

/**
 * 胜方阵营映射（3.2.6 抽出的共享工具类）。
 *
 * <p>源数据权威：{@code SREGameRoundEndComponent.getWinStatus()}——由 {@code setRoundEndData}
 * 在 {@code GameUtils.finalizeGame} 的 {@code gameMode.finalizeGame} 阶段写入，早于
 * OnGameEnd 事件（实测调用链：gameMode.finalizeGame → OnGameEnd.EVENT → recordWinStats）。
 *
 * <p>本类被两处共用，防口径漂移：
 * <ul>
 *   <li>战绩上报（MatchRecorder）：{@link #of} —— killer / good / none / custom / neutral；</li>
 *   <li>K币完成上报 + 娱乐区预测（KRewardReporter）：{@link #predictWinner} ——
 *       仅 good / killer / neutral（网站在此三选一），无法定论返回 null（不带 winner →
 *       网站按「结果未知」全额退款兜底，绝不猜）。</li>
 * </ul>
 */
public final class WinnerSides {

    private WinnerSides() {}

    /**
     * 战绩口径映射（与 MatchRecorder 3.2.5 原 winnerSideOf 逐字一致，行为不变）：
     * KILLERS→killer；TIME|PASSENGERS→good；NOT_MODIFY|NONE|NO_PLAYER→none；
     * CUSTOM|CUSTOM_COMPONENT→custom；其余（LOOSE_END/NIAN_SHOU/LOVERS/RECORDER/GAMBLER）→neutral。
     */
    public static String of(GameUtils.WinStatus ws) {
        if (ws == null) return "none";
        if (ws == GameUtils.WinStatus.KILLERS) return "killer";
        if (ws == GameUtils.WinStatus.TIME || ws == GameUtils.WinStatus.PASSENGERS) return "good";
        if (ws == GameUtils.WinStatus.NOT_MODIFY || ws == GameUtils.WinStatus.NONE
            || ws == GameUtils.WinStatus.NO_PLAYER) return "none";
        if (ws == GameUtils.WinStatus.CUSTOM || ws == GameUtils.WinStatus.CUSTOM_COMPONENT) return "custom";
        return "neutral"; // LOOSE_END / NIAN_SHOU / LOVERS / RECORDER / GAMBLER：中立角色单赢，游戏内亦各自宣告获胜
    }

    /**
     * 列车预测口径：网站赔付只看 good/killer/neutral 三选一 → 其余（none/custom/未知）返回
     * null = 不带 winner 字段（网站走「结果未知 → 全额退款」，注单不跨局滞留）。
     */
    public static String predictWinner(GameUtils.WinStatus ws) {
        String side = of(ws);
        if ("killer".equals(side) || "good".equals(side) || "neutral".equals(side)) return side;
        return null;
    }
}
