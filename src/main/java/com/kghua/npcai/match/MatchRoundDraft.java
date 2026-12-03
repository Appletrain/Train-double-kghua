package com.kghua.npcai.match;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 逐局战绩草稿（3.2.5 / W4）：MatchRecorder 在服务器主线程独占读写（SRE 事件回调全在主线程）。
 */
final class MatchRoundDraft {

    /** 单局事件上限：击杀/死亡/技能/护盾都是高价值事件；超限后只停记明细（truncated 标记），聚合计数照常 */
    static final int MAX_EVENTS = 4000;

    /** 玩家快照：uuid 键（离线保留最后已知；局末对在线玩家整体刷新） */
    record PlayerSnap(String uuid, String name, String roleId, String side) {}

    /** 单条时间线事件：ts=相对开局毫秒 */
    record Event(long ts, String kind, String actor, String target, String detail) {}

    String roundId = "";
    String modeShort = "";
    String modeId = "";
    long startedAt = System.currentTimeMillis();

    final Map<String, PlayerSnap> players = new LinkedHashMap<>();
    final List<Event> events = new ArrayList<>();
    final Map<String, Integer> killsByName = new HashMap<>();
    final Map<String, Integer> deathsByName = new HashMap<>();
    boolean truncated = false;

    void addEvent(long ts, String kind, String actor, String target, String detail) {
        if (events.size() >= MAX_EVENTS) {
            truncated = true;
            return;
        }
        events.add(new Event(ts, kind, actor, target, detail));
    }
}
