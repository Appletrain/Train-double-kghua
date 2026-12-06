package com.cowboymod.kcard;

import com.kghua.npcai.data.NpcAiPaths;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Display cache is never an action credential. Each action needs its own correlated fresh reply. */
public final class KcardOwnershipCache {
    private KcardOwnershipCache() {}
    private record CacheEntry(Set<String> keys, long atMs, long ledgerVersion, String rid) {}
    private record Query(long generation, String rid, long atMs) {}
    private record PendingEntry(String variantKey, int action, int slot, long atMs, String rid, String dimension) {}
    public record Pending(String variantKey, int action, int slot) {}
    public static final int ACTION_SUMMON = 0, ACTION_WEAR = 1;
    private static final long TTL_MS = 30 * 60 * 1000L, PENDING_TTL_MS = 30_000L;
    private static final AtomicLong SEQUENCE = new AtomicLong();
    private static String session = UUID.randomUUID().toString();
    private static final Map<UUID, CacheEntry> CACHE = new HashMap<>();
    private static final Map<UUID, Long> VERSIONS = new HashMap<>();
    private static final Map<UUID, CacheEntry> AUTHORIZED = new HashMap<>();
    private static final Map<UUID, Query> QUERIES = new HashMap<>();
    private static final Map<UUID, PendingEntry> PENDING = new HashMap<>();
    static { NpcAiPaths.registerResetHook(KcardOwnershipCache::clearAll); }
    private static java.util.function.LongSupplier clock = () -> System.nanoTime() / 1_000_000L;
    private static long now() { return clock.getAsLong(); }
    static synchronized void setTestClock(java.util.function.LongSupplier value) {
        clock = value == null ? () -> System.nanoTime() / 1_000_000L : value;
        clearAll();
    }

    public static synchronized long issueQuery(UUID playerId) {
        if (playerId == null) return 0;
        long gen = SEQUENCE.incrementAndGet();
        QUERIES.put(playerId, new Query(gen, session + ":" + playerId + ":" + gen, now()));
        PENDING.remove(playerId);
        AUTHORIZED.remove(playerId);
        return gen;
    }
    public static synchronized String encodeRid(UUID playerId, long reqGen) {
        return playerId == null || reqGen <= 0 ? "" : session + ":" + playerId + ":" + reqGen;
    }
    public static void put(UUID playerId, Collection<String> keys) { acceptHoldings(playerId, "", -1, keys); }

    /** Missing rid/version is display-only. Supplied rid must match the entire opaque issued token. */
    public static synchronized boolean acceptHoldings(UUID playerId, String rid, long version, Collection<String> keys) {
        if (playerId == null || keys == null) return false;
        rid = rid == null ? "" : rid;
        Query q = QUERIES.get(playerId);
        if (!rid.isBlank() && (q == null || !q.rid().equals(rid) || now() - q.atMs() > PENDING_TTL_MS)) return false;
        if (version >= 0 && version < VERSIONS.getOrDefault(playerId, -1L)) return false;
        if (version >= 0) VERSIONS.put(playerId, version);
        CacheEntry entry = new CacheEntry(Set.copyOf(keys), now(), version, rid);
        CACHE.put(playerId, entry);
        CacheEntry auth = AUTHORIZED.get(playerId);
        if (!rid.isBlank() || (auth != null && version > auth.ledgerVersion())) {
            AUTHORIZED.remove(playerId);
            if (!rid.isBlank() && version >= 0) AUTHORIZED.put(playerId, entry);
        }
        return true;
    }
    public static synchronized boolean fresh(UUID id) {
        CacheEntry e = CACHE.get(id); return e != null && now() - e.atMs() < TTL_MS;
    }
    public static synchronized boolean owns(UUID id, String key) {
        CacheEntry e = CACHE.get(id); return e != null && e.keys().contains(key);
    }
    public static synchronized void setPending(UUID id, String key) { setPending(id, key, currentGen(id)); }
    public static synchronized void setPending(UUID id, String key, long gen) { setPending(id, key, gen, ""); }
    public static synchronized void setPending(UUID id, String key, long gen, String dimension) {
        pending(id, key, ACTION_SUMMON, -1, gen, dimension);
    }
    public static synchronized void setPendingWear(UUID id, String key, int slot) { setPendingWear(id, key, slot, currentGen(id)); }
    public static synchronized void setPendingWear(UUID id, String key, int slot, long gen) { setPendingWear(id, key, slot, gen, ""); }
    public static synchronized void setPendingWear(UUID id, String key, int slot, long gen, String dimension) {
        pending(id, key, ACTION_WEAR, slot, gen, dimension);
    }
    private static void pending(UUID id, String key, int action, int slot, long gen, String dimension) {
        Query query = QUERIES.get(id);
        if (query == null || query.generation() != gen || PENDING.containsKey(id)
                || now() - query.atMs() > PENDING_TTL_MS) return;
        String rid = query.rid();
        // A query becomes one immutable action intent, never a reply cached before that action.
        AUTHORIZED.remove(id);
        PENDING.put(id, new PendingEntry(key, action, slot, query.atMs(), rid, dimension));
    }
    public static Pending takePending(UUID id) { return takePending(id, ""); }
    public static Pending takePending(UUID id, String rid) { return takePending(id, rid, ""); }
    public static synchronized Pending takePending(UUID id, String rid, String dimension) {
        PendingEntry p = PENDING.get(id);
        if (p == null) return null;
        if (now() - p.atMs() > PENDING_TTL_MS || !Objects.equals(p.dimension(), dimension)) {
            clearPending(id); return null;
        }
        CacheEntry auth = AUTHORIZED.get(id);
        if (rid == null || rid.isBlank() || !p.rid().equals(rid) || auth == null || !rid.equals(auth.rid())) return null;
        PENDING.remove(id);
        AUTHORIZED.remove(id);
        QUERIES.remove(id);
        // Negative ownership is also consumed once; caller gives a denial, never a stale cached grant.
        if (!auth.keys().contains(p.variantKey())) return new Pending(p.variantKey(), -1, p.slot());
        return new Pending(p.variantKey(), p.action(), p.slot());
    }
    public static synchronized void clearPending(UUID id) { PENDING.remove(id); AUTHORIZED.remove(id); QUERIES.remove(id); }
    public static synchronized void invalidate(UUID id) {
        if (id == null) return; CACHE.remove(id); clearPending(id);
    }
    public static synchronized void invalidateAll() { clearAll(); }
    public static synchronized void clearPlayer(UUID id) { invalidate(id); }
    public static synchronized void clearAll() {
        CACHE.clear(); VERSIONS.clear(); AUTHORIZED.clear(); QUERIES.clear(); PENDING.clear(); session = UUID.randomUUID().toString();
    }
    public static synchronized List<UUID> expirePending() {
        List<UUID> expired = PENDING.entrySet().stream().filter(e -> now() - e.getValue().atMs() > PENDING_TTL_MS)
            .map(Map.Entry::getKey).toList();
        expired.forEach(KcardOwnershipCache::clearPending);
        List<UUID> expiredQueries = QUERIES.entrySet().stream()
            .filter(e -> now() - e.getValue().atMs() > PENDING_TTL_MS).map(Map.Entry::getKey).toList();
        expiredQueries.forEach(KcardOwnershipCache::clearPending);
        return expired;
    }
    private static long currentGen(UUID id) { Query q = QUERIES.get(id); return q == null ? 0 : q.generation(); }
    static long parseReqGen(String rid) {
        if (rid == null) return -1;
        try { return Long.parseLong(rid.substring(rid.lastIndexOf(':') + 1)); }
        catch (RuntimeException e) { return -1; }
    }
}
