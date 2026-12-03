package com.kghua.npcai.match;

import com.kghua.npcai.webbridge.WebConfig;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 对局 roundId 共享分配器（3.2.5 / W4）。
 *
 * <p>K币结算（KRewardReporter）与战绩上报（MatchRecorder）各自独立生成 roundId，roundId
 * 是网站侧的幂等去重键（rest_krewards.round_id / match_rounds.round_id）。两个上报方如果
 * 各用各的计数器，序号会重号互撞——所以提取到这一个共享计数器：每次调用必得全新值，
 * 进程内唯一。
 *
 * <p>格式 serverId-启动时刻-进程内自增序号：启动时刻前缀保证服务器重启后不与上一轮
 * 进程的号段相撞（09-09 生产事故教训——重启后序号从 1 重数，撞历史 round_id 导致
 * 网站幂等表一律跳过、K币不再发放）。
 */
public final class RoundIds {

    /** 服务器启动时刻（含在 roundId 中做唯一前缀；类首次加载 ≈ 服务器启动） */
    private static final long BOOT_EPOCH = System.currentTimeMillis();
    private static final AtomicInteger SEQ = new AtomicInteger(0);

    private RoundIds() {}

    /** 生成一个全新 roundId：serverId-启动时刻-进程内自增序号（线程安全） */
    public static String next() {
        return WebConfig.serverId() + "-" + BOOT_EPOCH + "-" + SEQ.incrementAndGet();
    }
}
