package com.cowboymod.kcard;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

public final class KcardAuthorizationSelfTest {
    public static void main(String[] args) {
        AtomicLong clock = new AtomicLong(100);
        KcardOwnershipCache.setTestClock(clock::get);
        try {
            UUID id = UUID.randomUUID(), other = UUID.randomUUID();
            String card = "card|gold|white|";
            KcardOwnershipCache.put(id, List.of(card));
            check(KcardOwnershipCache.fresh(id), "display cache not stored");
            check(KcardOwnershipCache.takePending(id, "") == null, "display cache granted action");
            long gen = KcardOwnershipCache.issueQuery(id);
            String rid = KcardOwnershipCache.encodeRid(id, gen);
            KcardOwnershipCache.setPending(id, card, gen, "world:a");
            KcardOwnershipCache.acceptHoldings(id, "", -1, List.of(card));
            check(KcardOwnershipCache.takePending(id, "", "world:a") == null, "legacy response granted action");
            check(!KcardOwnershipCache.acceptHoldings(other, rid, 1, List.of(card)), "wrong player rid accepted");
            check(!KcardOwnershipCache.acceptHoldings(id, "wrong:" + gen, 1, List.of(card)), "rid suffix alone matched");
            KcardOwnershipCache.acceptHoldings(id, rid, -1, List.of(card));
            check(KcardOwnershipCache.takePending(id, rid, "world:a") == null, "missing version granted action");
            KcardOwnershipCache.acceptHoldings(id, rid, 1, List.of(card));
            // A legacy empty display must not overwrite the separate correlated authorization snapshot.
            KcardOwnershipCache.acceptHoldings(id, "", -1, List.of());
            var granted = KcardOwnershipCache.takePending(id, rid, "world:a");
            check(granted != null && granted.action() == KcardOwnershipCache.ACTION_SUMMON, "correlated snapshot lost");
            check(KcardOwnershipCache.takePending(id, rid, "world:a") == null, "reply consumed twice");
            long next = KcardOwnershipCache.issueQuery(id);
            KcardOwnershipCache.setPending(id, card, next, "world:a");
            String nextRid = KcardOwnershipCache.encodeRid(id, next);
            KcardOwnershipCache.acceptHoldings(id, nextRid, 2, List.of());
            check(KcardOwnershipCache.takePending(id, nextRid, "world:a").action() == -1, "sold card granted from old cache");
            next = KcardOwnershipCache.issueQuery(id);
            KcardOwnershipCache.setPendingWear(id, card, 1, next, "world:a");
            nextRid = KcardOwnershipCache.encodeRid(id, next);
            KcardOwnershipCache.acceptHoldings(id, nextRid, 3, List.of(card));
            check(KcardOwnershipCache.takePending(id, nextRid, "world:b") == null, "cross-world action granted");
            next = KcardOwnershipCache.issueQuery(id);
            String raceRid = KcardOwnershipCache.encodeRid(id, next);
            KcardOwnershipCache.setPendingWear(id, card, 1, next, "world:a");
            KcardOwnershipCache.setPending(id, "other-card", next, "world:a");
            KcardOwnershipCache.acceptHoldings(id, raceRid, 4, List.of(card));
            var immutableAction = KcardOwnershipCache.takePending(id, raceRid, "world:a");
            check(immutableAction != null && immutableAction.action() == KcardOwnershipCache.ACTION_WEAR
                && immutableAction.slot() == 1, "query action intent was replaced");

            next = KcardOwnershipCache.issueQuery(id);
            raceRid = KcardOwnershipCache.encodeRid(id, next);
            KcardOwnershipCache.setPending(id, card, next, "world:a");
            KcardOwnershipCache.acceptHoldings(id, raceRid, 5, List.of(card));
            KcardOwnershipCache.acceptHoldings(id, raceRid, -1, List.of(card));
            check(KcardOwnershipCache.takePending(id, raceRid, "world:a") == null,
                "incomplete correlated reply left previous authorization usable");
            KcardOwnershipCache.acceptHoldings(id, raceRid, 5, List.of(card));
            KcardOwnershipCache.acceptHoldings(id, "", 6, List.of());
            check(KcardOwnershipCache.takePending(id, raceRid, "world:a") == null,
                "newer display ledger left older authorization usable");

            com.google.gson.JsonObject reply = com.google.gson.JsonParser.parseString(
                "{\"version\":1,\"items\":[{\"cardId\":\"card\",\"finish\":\"gold\",\"back\":\"white\",\"fx\":\"none\",\"count\":1}]}").getAsJsonObject();
            check(KcardWebHandler.isAuthoritativeSnapshot(reply), "complete production snapshot rejected");
            check(KcardWebHandler.authorizationVersion(reply) == 1, "exact production version rejected");
            reply.addProperty("version", 1.5);
            check(KcardWebHandler.authorizationVersion(reply) == -1, "fractional ledger version truncated");
            reply.addProperty("version", "2");
            check(KcardWebHandler.authorizationVersion(reply) == -1, "string ledger version authorized");
            var holding = reply.getAsJsonArray("items").get(0).getAsJsonObject();
            holding.remove("fx");
            check(!KcardWebHandler.isAuthoritativeSnapshot(reply), "missing variant field authorized");
            holding.addProperty("fx", "none");
            holding.remove("count");
            check(!KcardWebHandler.isAuthoritativeSnapshot(reply), "missing ownership count authorized");
            holding.addProperty("count", 0.5);
            check(!KcardWebHandler.isAuthoritativeSnapshot(reply), "fractional count authorized");
            holding.addProperty("count", 1);
            reply.addProperty("error", "offline");
            check(!KcardWebHandler.isAuthoritativeSnapshot(reply), "error response authorized");

            next = KcardOwnershipCache.issueQuery(id);
            KcardOwnershipCache.setPending(id, card, next);
            String expiredRid = KcardOwnershipCache.encodeRid(id, next);
            clock.addAndGet(30_001);
            check(!KcardOwnershipCache.acceptHoldings(id, expiredRid, 4, List.of(card)), "expired reply accepted");
            check(KcardOwnershipCache.expirePending().contains(id), "expired pending not cleaned");
            KcardOwnershipCache.clearPlayer(id);
            next = KcardOwnershipCache.issueQuery(id);
            check(!rid.equals(KcardOwnershipCache.encodeRid(id, next)), "disconnect reused action ID");
            check(!KcardOwnershipCache.acceptHoldings(id, rid, 5, List.of(card)), "old connection reply accepted");
            KcardOwnershipCache.clearAll();
            next = KcardOwnershipCache.issueQuery(id);
            check(!rid.equals(KcardOwnershipCache.encodeRid(id, next)), "world reset reused session");
            System.out.println("KcardAuthorizationSelfTest passed");
        } finally { KcardOwnershipCache.setTestClock(null); }
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
