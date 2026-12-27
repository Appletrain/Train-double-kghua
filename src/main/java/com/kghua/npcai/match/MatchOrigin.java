package com.kghua.npcai.match;

import com.kghua.npcai.webbridge.WebConfig;

import java.util.UUID;

/**
 * 双服对局来源标记（3.5.4 / 网站 v40，12-24）。
 *
 * <p>背景：Mike 的双服同步会把 Lottery {@code records/matches/<uuid>.json}（SRE {@code MatchRecord}）
 * 在两台服务器之间双向同步；记录本身没有来源字段，同步到另一台服后无法再分辨是在哪台服打的。
 * 这里在 ID **分配时**（SRE 公开扩展点 {@code MatchRecordStorageSpi.ALLOCATE_ID}）把来源写进 UUID
 * 的高 32 位（仍是合法 UUID，{@code UUID.fromString} / Lottery 同步扫描 / 3D 回放归档 / 文件名规则完全兼容）：
 * <ul>
 *   <li>{@code ac01c0de-...} = 一服 红苹果（server_id = habitatrain）</li>
 *   <li>{@code ac02c0de-...} = 二服 青苹果（其余 server_id）</li>
 * </ul>
 * 固定 32 位标记使旧随机 UUID 撞前缀概率降到 1/2^32 以下；剩余 96 位仍随机，碰撞可忽略。
 * 两服同步复制的是同一份 matchId，因此记录同步到另一台服后前缀不变；网站据此展示游玩服务器。
 * 旧记录没有该前缀时网站按「红苹果」兜底（二服开放前的历史都在一服）。
 *
 * <p>只使用 SRE 公开 API，不 Mixin、不改上游源码；若上游版本缺少该接口则静默跳过（网站按旧口径）。
 */
public final class MatchOrigin {
    public static final String RED_PREFIX = "ac01c0de";
    public static final String GREEN_PREFIX = "ac02c0de";
    public static final String PRIMARY_SERVER_ID = "habitatrain";

    private static final long TAG_MASK = 0xFFFFFFFF00000000L;
    private static final long RED_TAG = 0xAC01C0DEL << 32;
    private static final long GREEN_TAG = 0xAC02C0DEL << 32;

    private MatchOrigin() {}

    /** 按本服 WebBridge server_id 给 matchId 打来源前缀（非 UUID 原样返回，绝不破坏既有记录）。 */
    public static String tagMatchId(String fallback) {
        String serverId;
        try {
            serverId = WebConfig.serverId();
        } catch (Throwable ignored) {
            serverId = PRIMARY_SERVER_ID;
        }
        return tagMatchId(serverId, fallback);
    }

    static String tagMatchId(String serverId, String fallback) {
        if (fallback == null) return null;
        UUID uuid;
        try {
            uuid = UUID.fromString(fallback.trim());
        } catch (Throwable invalid) {
            return fallback;
        }
        boolean primary = PRIMARY_SERVER_ID.equalsIgnoreCase(String.valueOf(serverId).trim());
        long tag = primary ? RED_TAG : GREEN_TAG;
        long msb = (uuid.getMostSignificantBits() & ~TAG_MASK) | tag;
        return new UUID(msb, uuid.getLeastSignificantBits()).toString();
    }

    /** 从 matchId 读取来源（测试/排障用）：'R' 红苹果 / 'G' 青苹果 / 0 无标记 */
    public static char originOf(String matchId) {
        if (matchId == null) return 0;
        if (matchId.regionMatches(true, 0, RED_PREFIX, 0, RED_PREFIX.length())) return 'R';
        if (matchId.regionMatches(true, 0, GREEN_PREFIX, 0, GREEN_PREFIX.length())) return 'G';
        return 0;
    }
}
