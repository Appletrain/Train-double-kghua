package com.kghua.npcai.webbridge;

import com.cowboymod.kcard.KcardOwnershipCache;
import com.kghua.npcai.data.MailBindingStorage;
import com.kghua.npcai.data.MailRecord;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.data.Questionnaire;
import com.kghua.npcai.data.QuestionnaireStorage;
import com.kghua.npcai.service.QuestionnaireService;
import com.kghua.npcai.service.TrainStateService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public final class SecurityAndProtocolSelfTest {
    public static void main(String[] args) throws Exception {
        // 1) P1-07 Rest-area & multi-world player state / teleport restriction
        require(TrainStateService.resolveTeleportRestricted(false, false, false, false, false),
            "Unavailable MatchRestStateApi must fail closed for non-admin");
        require(!TrainStateService.resolveTeleportRestricted(true, false, false, true, true),
            "NPC admin must remain exempt");
        require(TrainStateService.resolveTeleportRestricted(false, true, true, false, false),
            "Resting player in lobby must have teleport restricted");
        require("dead".equals(TrainStateService.resolvePlayerState(true, true, false, false, false)),
            "Resting player in lobby must resolve to dead");
        require("dead".equals(TrainStateService.resolvePlayerState(false, false, false, false, true)),
            "Participant in another running level with unavailable rest API must resolve to dead");
        require("playing".equals(TrainStateService.resolvePlayerState(true, false, true, true, false)),
            "Alive player in running world must resolve to playing");

        // 2) P2-02 Backward-compatible WebBridge TLS checks
        require(WebConfig.isEndpointAllowed("wss://example.invalid/ws", false), "wss:// must be allowed");
        require(WebConfig.isEndpointAllowed("ws://127.0.0.1:3000/ws", false), "127.0.0.1 ws:// must be allowed");
        require(WebConfig.isEndpointAllowed("ws://localhost:3000/ws", false), "localhost ws:// must be allowed");
        require(WebConfig.isEndpointAllowed("ws://[::1]:3000/ws", false), "IPv6 ::1 ws:// must be allowed");
        require(!WebConfig.isEndpointAllowed("ws://example.com:3000/ws", false),
            "Non-loopback ws:// must be rejected when allow_insecure_ws=false");
        require(WebConfig.isEndpointAllowed("ws://example.com:3000/ws", true),
            "Non-loopback ws:// must be allowed when allow_insecure_ws=true");
        require(!WebConfig.isEndpointAllowed("http://127.0.0.1:3000/ws", true),
            "Non-websocket scheme must always be rejected");

        // 3) P2-03 K-card query request generation, version guard & invalidation
        UUID playerId = UUID.randomUUID();
        long gen1 = KcardOwnershipCache.issueQuery(playerId);
        KcardOwnershipCache.setPending(playerId, "card_a|gold|white|", gen1);
        long gen2 = KcardOwnershipCache.issueQuery(playerId);
        KcardOwnershipCache.setPendingWear(playerId, "card_b|prism|black|", 1, gen2);
        require(!KcardOwnershipCache.acceptHoldings(
                playerId, KcardOwnershipCache.encodeRid(playerId, gen1), 10L, List.of("card_a|gold|white|")),
            "Stale reqId response must be rejected");
        require(KcardOwnershipCache.takePending(playerId, KcardOwnershipCache.encodeRid(playerId, gen1)) == null,
            "Stale response must not consume newer pending wear action");
        require(KcardOwnershipCache.acceptHoldings(
                playerId, KcardOwnershipCache.encodeRid(playerId, gen2), 10L, List.of("card_b|prism|black|")),
            "Current reqId response must be accepted");
        require(KcardOwnershipCache.owns(playerId, "card_b|prism|black|"), "Accepted variant should be owned");
        require(!KcardOwnershipCache.acceptHoldings(playerId, "", 9L, List.of()),
            "Older ledgerVersion must not overwrite newer snapshot");
        KcardOwnershipCache.invalidate(playerId);
        require(!KcardOwnershipCache.fresh(playerId), "Invalidation must clear cached snapshot");
        // Backward-compat when legacy website omits rid/version
        require(KcardOwnershipCache.acceptHoldings(playerId, "", -1L, List.of("card_legacy|silver|white|")),
            "Legacy omitted rid/version must still work after invalidation");
        require(KcardOwnershipCache.owns(playerId, "card_legacy|silver|white|"), "Legacy snapshot not stored");
        require(KcardOwnershipCache.takePending(playerId, "") == null,
            "Legacy omitted rid/version must never authorize a new action");

        // 4) P2-08 & P1-11 Questionnaire validation & UUID-first mail dedup
        Path dir = Files.createTempDirectory("npcai-q-test-");
        try {
            NpcAiPaths.setTestRoot(dir);
            long now = System.currentTimeMillis();

            Questionnaire expired = new Questionnaire(UUID.randomUUID());
            expired.setTitle("Expired");
            expired.setQuestions(List.of("Q1"));
            expired.setEndAt(now - 60_000L);
            expired.setCreatedAt(now);
            require(QuestionnaireStorage.save(expired), "Expired questionnaire save");
            expectValidation(() -> QuestionnaireService.submitValidated(null, playerId, "Tester", expired.getId(), List.of("A1")),
                "Expired questionnaire must be rejected");

            Questionnaire active = new Questionnaire(UUID.randomUUID());
            active.setTitle("Active");
            active.setQuestions(List.of("Q1", "Q2"));
            active.setStartAt(now - 60_000L);
            active.setEndAt(now + 600_000L);
            active.setCreatedAt(now);
            require(QuestionnaireStorage.save(active), "Active questionnaire save");

            expectValidation(() -> QuestionnaireService.submitValidated(null, playerId, "Tester", active.getId(), List.of("only_one")),
                "Mismatched answer count must be rejected");
            expectValidation(() -> QuestionnaireService.submitValidated(
                    null, playerId, "Tester", active.getId(), List.of("x".repeat(QuestionnaireService.MAX_ANSWER_LENGTH + 1), "ok")),
                "Oversized answer must be rejected");

            // Succeeds and records UUID even if mailbox isn't booted yet (mailSent=false)
            QuestionnaireService.submitValidated(null, playerId, "Tester", active.getId(), List.of("A1", "A2"));
            Questionnaire reloaded = QuestionnaireStorage.get(active.getId());
            require(reloaded != null && reloaded.hasResponded(playerId, "RenamedTester"),
                "UUID dedup must match even if player renamed");

            expectValidation(() -> QuestionnaireService.submitValidated(null, playerId, "RenamedTester", active.getId(), List.of("A1", "A2")),
                "Duplicate submission by UUID must be rejected");

            // UUID + legacy name compatibility on MailBindingStorage and MailRecord
            MailBindingStorage.Binding binding = MailBindingStorage.get();
            binding.mailedPlayers.add("LegacyName");
            UUID second = UUID.randomUUID();
            binding.markMailed(second, "NewUser");
            require(binding.hasMailed(null, "legacyname"), "Legacy case-insensitive name must match");
            require(binding.hasMailed(second, "ChangedName"), "UUID record must match after rename");

            MailRecord mr = new MailRecord(UUID.randomUUID());
            mr.setSendMode(1);
            mr.setPlayerNames(List.of("Alice"));
            require(mr.shouldSendTo("alice"), "Whitelist should match case-insensitively");
            mr.addDeliveredPlayer(second, "Bob");
            require(mr.hasDeliveredPlayer(second, "BobRenamed"), "MailRecord UUID dedup failed");
        } finally {
            NpcAiPaths.setTestRoot(null);
            try (var stream = Files.walk(dir)) {
                for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void expectValidation(ThrowingRunnable task, String message) throws Exception {
        try {
            task.run();
            throw new AssertionError(message);
        } catch (WebException expected) {
            if (!"E_VALIDATION".equals(expected.code)) {
                throw new AssertionError("Expected E_VALIDATION, got " + expected.code + ": " + expected.getMessage());
            }
        }
    }

    private static void require(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
