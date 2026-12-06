package com.kghua.npcai.match;

import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.WebConfig;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** One round ID per world, shared by K rewards and match reporting; never recycled across boots. */
public final class RoundIds {
    private static final String BOOT_ID = UUID.randomUUID().toString();
    private static final AtomicLong SEQ = new AtomicLong();
    private static final Map<Object, String> ACTIVE = new IdentityHashMap<>();
    static { NpcAiPaths.registerResetHook(RoundIds::clear); }
    private RoundIds() {}
    public static String next() { return WebConfig.serverId() + "-" + BOOT_ID + "-" + SEQ.incrementAndGet(); }
    public static synchronized String forRound(Object world) {
        if (world == null) throw new IllegalArgumentException("Missing round world");
        return ACTIVE.computeIfAbsent(world, ignored -> next());
    }
    public static synchronized void resetRound(Object world) { ACTIVE.remove(world); }
    private static synchronized void clear() { ACTIVE.clear(); }
}
