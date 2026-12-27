package com.cowboymod;

import com.cowboymod.DuelRecoveryStore.Phase;
import com.cowboymod.DuelRecoveryStore.RecoveryEntry;
import com.cowboymod.DuelRecoveryStore.RecoveryResult;
import com.cowboymod.DuelRecoveryStore.Receipt;
import com.cowboymod.network.CowboyDuelRulesS2C;
import com.kghua.npcai.data.NpcAiPaths;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.Level;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** JavaExec self-test. Uses the production preparation/recovery/teardown state machines, no game server. */
public final class DuelRecoverySelfTest {
    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        rulesRoundTrip();
        receiptMustMatchSavedParticipant();
        isolated(DuelRecoverySelfTest::preparationFailure);
        isolated(DuelRecoverySelfTest::effectRollback);
        isolated(DuelRecoverySelfTest::pairMustCommitBeforeEffects);
        isolated(DuelRecoverySelfTest::inactiveRestartRestoresAssetsOnly);
        isolated(DuelRecoverySelfTest::modifierFailureRetriesWithoutInventoryOverwrite);
        isolated(DuelRecoverySelfTest::respawnMustNotReuseCompletedSteps);
        isolated(DuelRecoverySelfTest::ambiguousRestartDoesNotOverwrite);
        isolated(DuelRecoverySelfTest::confirmedPlayerReceiptSurvivesJournalFailure);
        isolated(DuelRecoverySelfTest::joinWaitsForRegisteredParticipant);
        isolated(DuelRecoverySelfTest::unconfirmedPlayerSaveRetriesWithoutReplayingAssets);
        isolated(DuelRecoverySelfTest::pendingLossRemainsUntilOriginalRoundEnds);
        isolated(DuelRecoverySelfTest::partialInventoryFailureNeedsReconciliation);
        isolated(DuelRecoverySelfTest::badDimensionAndNewInventoryRemainPending);
        isolated(DuelRecoverySelfTest::worldCleanupIsScoped);
        isolated(DuelRecoverySelfTest::corruptJournalFailsClosed);
        isolated(DuelRecoverySelfTest::legacyRecoveryRequiresReconciliation);
        isolated(DuelRecoverySelfTest::inaccessibleJournalIsNotAnEmptyJournal);
        isolated(DuelRecoverySelfTest::schemaMustBeExactAndExplicit);
        isolated(DuelRecoverySelfTest::postReplaceFailureFreezesStaleMemory);
        isolated(DuelRecoverySelfTest::resolutionCleanupAndAwardFailuresStillRecoverBoth);
        isolated(DuelRecoverySelfTest::sameCoordinatesInOtherDimensionAreOutsideArena);
    }

    private static void receiptMustMatchSavedParticipant() throws Exception {
        String nonce = "western_cowboy.duel:test:ACTIVE:" + UUID.randomUUID();
        var live = new CompoundTag();
        var tags = new ListTag();
        tags.add(StringTag.valueOf(nonce));
        live.put("Tags", tags);
        live.put("Inventory", new ListTag());
        live.putString("Dimension", "minecraft:overworld");
        live.put("Pos", new ListTag());
        WesternCowboyComponent.confirmDuelReceipt(nonce, live.copy(), live);
        fails(() -> WesternCowboyComponent.confirmDuelReceipt(nonce + "-stale", live.copy(), live));
        for (String field : List.of("Tags", "Inventory", "Dimension", "Pos")) {
            CompoundTag incomplete = live.copy();
            incomplete.remove(field);
            fails(() -> WesternCowboyComponent.confirmDuelReceipt(nonce, incomplete, live));
        }
    }

    private static void rulesRoundTrip() {
        var rules = new CowboyDuelRulesS2C(250, 24);
        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(
                io.netty.buffer.Unpooled.buffer(), net.minecraft.core.RegistryAccess.EMPTY);
        try {
            CowboyDuelRulesS2C.CODEC.encode(buf, rules);
            var decoded = CowboyDuelRulesS2C.CODEC.decode(buf);
            require(rules.equals(decoded) && !buf.isReadable() && decoded.withinRange(20 * 20),
                    "Configured duel rules must survive a packet round trip");
            require(decoded.costError().getString().contains("250") && decoded.rangeError().getString().contains("24"),
                    "Fee and range error messages must match the server rules");
        } finally {
            buf.release();
        }
    }

    private static void effectRollback(Path root) {
        require(!WesternCowboyComponent.canAffordDuel(199) && WesternCowboyComponent.canAffordDuel(200),
                "Default fee must be checked before starting a session");
        var speed = new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 600, 0);
        speed.update(new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 200, 1, true, false, false));
        var original = speed.save();
        var snapshot = WesternCowboyComponent.EffectSnapshot.capture(List.of(speed));
        var active = new java.util.HashMap<>(Map.of(MobEffects.MOVEMENT_SPEED, speed));
        snapshot.restore(active, key -> { throw new AssertionError("Removed unchanged effect"); },
                effect -> { throw new AssertionError("Reapplied unchanged effect"); });
        active.clear();
        active.put(MobEffects.MOVEMENT_SLOWDOWN, new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 5));
        snapshot.restore(active, active::remove, effect -> active.put(effect.getEffect(), effect));
        require(active.size() == 1 && original.equals(active.get(MobEffects.MOVEMENT_SPEED).save()),
                "Failed start lost original effect duration, amplifier, flags or hidden effect");
    }

    private static void preparationFailure(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        RecoveryEntry a = entry(first, "minecraft:overworld"), b = entry(second, "minecraft:overworld");
        second.failArm = true;
        fails(() -> DuelRecoveryStore.preparePair(a, first, b, second));
        require(first.inventory.equals(List.of("original-item")) && first.itemWrites == 0 && second.itemWrites == 0,
                "Arming failure must precede all inventory effects");
        WesternCowboyComponent session = new WesternCowboyComponent(first.uuid);
        set(session, "duelState", WesternCowboyComponent.DuelState.PREPARING);
        set(session, "duelTargetUuid", second.uuid);
        List<String> calls = new ArrayList<>();
        session.finishSession(() -> {
            calls.add("first");
            throw new IllegalStateException("injected first participant failure");
        }, () -> {
            calls.add("second");
            recover(second, false);
        }, () -> calls.add("refund"), () -> calls.add("cleanup"));
        require(calls.equals(List.of("cleanup", "first", "second", "refund")),
                "PREPARING teardown must run both recoveries even if first fails");
        require(session.getDuelState() == WesternCowboyComponent.DuelState.IDLE && !session.isInArena(),
                "Preparation exception must release the session");
        DuelRecoveryStore.recover(first.uuid, first, false);
        require(DuelRecoveryStore.get(first.uuid) == null && DuelRecoveryStore.get(second.uuid) == null,
                "No-effect prepared snapshots should retire without touching inventories");
    }

    private static void pairMustCommitBeforeEffects(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        RecoveryEntry a = entry(first, "minecraft:overworld"), b = entry(second, "minecraft:overworld");
        Path journal = root.resolve("duel_recovery.json");
        require(DuelRecoveryStore.get(first.uuid) == null, "Prime the empty in-memory journal before I/O injection");
        Files.createDirectory(journal); // Atomic replace of a directory must fail, even running as root.
        fails(() -> DuelRecoveryStore.preparePair(a, first, b, second));
        require(first.armCount == 0 && second.armCount == 0 && first.itemWrites == 0,
                "Both snapshots must commit before arming players or destructive effects");
        fails(() -> DuelRecoveryStore.get(first.uuid));
        require(first.armCount == 0 && second.armCount == 0,
                "Uncertain write must freeze stale cache, not publish or reuse either candidate");
        Files.delete(journal);
        NpcAiPaths.resetCaches();
        require(DuelRecoveryStore.get(first.uuid) == null && DuelRecoveryStore.get(second.uuid) == null,
                "Reload must prove failed write left no snapshots before a new preparation");
        DuelRecoveryStore.preparePair(a, first, b, second);
        require(first.armCount == 1 && second.armCount == 1
                && DuelRecoveryStore.get(first.uuid).phase == Phase.ACTIVE
                && DuelRecoveryStore.get(second.uuid).phase == Phase.ACTIVE
                && first.diskReceipt == Receipt.ACTIVE && second.diskReceipt == Receipt.ACTIVE,
                "Preparation must commit both ACTIVE entries only after both durable player receipts");
    }

    private static void inactiveRestartRestoresAssetsOnly(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        second.enterArena();
        DuelRecoveryStore.markPendingDeath(first.uuid);
        DuelRecoveryStore.loadAndMarkRestarted();
        require(DuelRecoveryStore.recover(first.uuid, first, false) == RecoveryResult.COMPLETE,
                "Offline/non-active round must still recover assets after restart");
        require(first.inventory.equals(List.of("original-item")) && first.position.equals("original-position"),
                "Restart recovery must restore actual inventory and position");
        require(first.modifierWrites == 0 && first.gameplayCalls == 0 && first.diskReceipt == Receipt.RESTORED,
                "Old-round modifiers/death must not leak into another round; player save must be confirmed");
        require(DuelRecoveryStore.get(first.uuid) == null && DuelRecoveryStore.get(second.uuid) != null,
                "Recovering one online player must preserve the other offline player's snapshot");
    }

    private static void modifierFailureRetriesWithoutInventoryOverwrite(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        first.failModifier = true;
        fails(() -> DuelRecoveryStore.recover(first.uuid, first, true));
        require(DuelRecoveryStore.get(first.uuid).phase == Phase.RESTORING && first.itemWrites == 1,
                "Modifier failure must retain the recovery and completed asset steps");
        first.inventory.add("new-item-after-restore");
        first.failModifier = false;
        DuelRecoveryStore.recover(first.uuid, first, true);
        require(first.itemWrites == 1 && first.inventory.contains("new-item-after-restore") && first.modifierWrites == 1,
                "Live retry must resume failed modifiers, not overwrite the already restored inventory");
        require(DuelRecoveryStore.get(first.uuid) == null, "Confirmed complete recovery must retire journal");
    }

    private static void respawnMustNotReuseCompletedSteps(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        first.failModifier = true;
        fails(() -> DuelRecoveryStore.recover(first.uuid, first, true));
        first.inventory = new ArrayList<>(List.of("new-respawn-inventory"));
        first.entityIdentity = new Object(); // UUID unchanged, player entity replaced without JOIN.
        first.failModifier = false;
        require(DuelRecoveryStore.recover(first.uuid, first, true) == RecoveryResult.NEEDS_RECONCILIATION,
                "A replaced entity cannot inherit old entity's completed restoration steps");
        require(first.itemWrites == 1 && first.inventory.equals(List.of("new-respawn-inventory"))
                && DuelRecoveryStore.get(first.uuid) != null,
                "Respawn ambiguity must preserve both new inventory and original journal");
    }

    private static void ambiguousRestartDoesNotOverwrite(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        first.failPosition = true;
        fails(() -> DuelRecoveryStore.recover(first.uuid, first, true));
        first.inventory.add("new-item");
        int writes = first.itemWrites;
        DuelRecoveryStore.loadAndMarkRestarted();
        require(DuelRecoveryStore.recover(first.uuid, first, false) == RecoveryResult.NEEDS_RECONCILIATION,
                "RESTORING after a restart without confirmed player receipt is ambiguous");
        require(first.itemWrites == writes && first.inventory.contains("new-item")
                && DuelRecoveryStore.get(first.uuid).phase == Phase.NEEDS_RECONCILIATION,
                "Ambiguous recovery must preserve new inventory and durable audit record");
    }

    private static void confirmedPlayerReceiptSurvivesJournalFailure(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        first.failAfterPlayerSave = true;
        fails(() -> DuelRecoveryStore.recover(first.uuid, first, true));
        require(first.diskReceipt == Receipt.RESTORED && DuelRecoveryStore.get(first.uuid).phase == Phase.RESTORING,
                "Injected crash must fall between confirmed player save and journal acknowledgement");
        first.inventory.add("new-item");
        first.failAfterPlayerSave = false;
        DuelRecoveryStore.loadAndMarkRestarted();
        DuelRecoveryStore.recover(first.uuid, first, false);
        require(first.itemWrites == 1 && first.inventory.contains("new-item") && DuelRecoveryStore.get(first.uuid) == null,
                "Durable RESTORED player receipt must retire stale journal without replaying inventory");
    }

    private static void joinWaitsForRegisteredParticipant(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        second.enterArena();
        Map<UUID, FakePlayer> pending = new java.util.LinkedHashMap<>();
        pending.put(first.uuid, first);
        pending.put(second.uuid, second);
        Map<UUID, FakePlayer> registered = new java.util.HashMap<>();
        registered.put(first.uuid, new FakePlayer()); // Another connection now owns this UUID.
        WesternCowboyComponent.completeRegisteredJoins(pending, registered::get, player -> recover(player, false));
        require(pending.isEmpty() && first.itemWrites == 0 && second.itemWrites == 0
                        && DuelRecoveryStore.get(first.uuid).phase == Phase.ACTIVE
                        && DuelRecoveryStore.get(second.uuid).phase == Phase.ACTIVE,
                "Replaced and disconnected login attempts must leave both journals untouched");

        pending.put(first.uuid, first);
        registered.put(first.uuid, first);
        WesternCowboyComponent.completeRegisteredJoins(pending, registered::get, player -> recover(player, false));
        require(first.confirmedRestores == 1 && first.itemWrites == 1 && DuelRecoveryStore.get(first.uuid) == null,
                "A registered reconnect must confirm restoration before retiring the journal");

        pending.put(second.uuid, second);
        registered.put(second.uuid, second);
        second.failBeforePlayerSave = true;
        fails(() -> WesternCowboyComponent.completeRegisteredJoins(pending, registered::get, p -> recover(p, false)));
        require(pending.isEmpty() && DuelRecoveryStore.pendingPlayers().contains(second.uuid)
                        && DuelRecoveryStore.get(second.uuid).phase == Phase.RESTORING,
                "Failed reconnect save must remain eligible for the periodic retry");
        second.failBeforePlayerSave = false;
        recover(second, false);
        require(second.confirmedRestores == 1 && second.itemWrites == 1 && DuelRecoveryStore.get(second.uuid) == null,
                "A reconnect save retry must not overwrite inventory twice");
    }

    private static void unconfirmedPlayerSaveRetriesWithoutReplayingAssets(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        first.failBeforePlayerSave = true;
        fails(() -> DuelRecoveryStore.recover(first.uuid, first, true));
        require(first.diskReceipt == Receipt.ACTIVE && DuelRecoveryStore.get(first.uuid).phase == Phase.RESTORING,
                "Unconfirmed player save must leave recovery pending");
        first.inventory.add("new-item");
        first.failBeforePlayerSave = false;
        DuelRecoveryStore.recover(first.uuid, first, true);
        require(first.itemWrites == 1 && first.inventory.contains("new-item") && DuelRecoveryStore.get(first.uuid) == null,
                "Live player-save retry must not replay completed inventory restoration");
    }

    private static void pendingLossRemainsUntilOriginalRoundEnds(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        DuelRecoveryStore.markPendingDeath(first.uuid);
        require(DuelRecoveryStore.recover(first.uuid, first, true) == RecoveryResult.WAITING_FOR_GAMEPLAY,
                "An original-round loss must remain durable until gameplay completion");
        require(first.gameplayCalls == 1 && DuelRecoveryStore.get(first.uuid).pendingVoodooDeath,
                "Scheduling a delayed death is not proof it happened");
        DuelRecoveryStore.markMatchEnded("minecraft:overworld");
        DuelRecoveryStore.recover(first.uuid, first, false);
        require(first.gameplayCalls == 1 && first.itemWrites == 1 && DuelRecoveryStore.get(first.uuid) == null,
                "Round end must discard old gameplay without replaying inventory");
    }

    private static void partialInventoryFailureNeedsReconciliation(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        first.failInventory = true;
        fails(() -> DuelRecoveryStore.recover(first.uuid, first, true));
        first.inventory.add("new-item");
        first.failInventory = false;
        require(DuelRecoveryStore.recover(first.uuid, first, true) == RecoveryResult.NEEDS_RECONCILIATION,
                "Partially failed inventory mutation cannot be assumed rolled back");
        require(first.itemWrites == 1 && first.inventory.contains("new-item"), "Must not replay uncertain setItem operations");
    }

    private static void badDimensionAndNewInventoryRemainPending(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        first.dimensionAvailable = false;
        fails(() -> DuelRecoveryStore.recover(first.uuid, first, false));
        require(first.itemWrites == 0 && DuelRecoveryStore.get(first.uuid) != null,
                "Missing dimension must not discard items or journal");
        first.dimensionAvailable = true;
        first.inventory.add("new-item");
        require(DuelRecoveryStore.recover(first.uuid, first, false) == RecoveryResult.NEEDS_RECONCILIATION,
                "Changed inventory must enter a durable reconciliation state");
        require(first.itemWrites == 0 && first.inventory.contains("new-item"),
                "ACTIVE receipt alone is insufficient to overwrite a changed inventory");
    }

    private static void worldCleanupIsScoped(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        RecoveryEntry a = entry(first, "minecraft:overworld"), b = entry(second, "minecraft:the_nether");
        DuelRecoveryStore.preparePair(a, first, b, second);
        DuelRecoveryStore.markMatchEnded("minecraft:overworld");
        require(DuelRecoveryStore.get(first.uuid).matchEnded && !DuelRecoveryStore.get(second.uuid).matchEnded,
                "World end may mark only its own pending recovery records");
        WesternCowboyComponent own = new WesternCowboyComponent(first.uuid);
        WesternCowboyComponent other = new WesternCowboyComponent(second.uuid);
        set(own, "arenaLevelKey", Level.OVERWORLD);
        set(other, "arenaLevelKey", Level.NETHER);
        set(own, "duelState", WesternCowboyComponent.DuelState.PREPARING);
        set(other, "duelState", WesternCowboyComponent.DuelState.FIGHTING);
        Map<UUID, WesternCowboyComponent> store = staticMap("STORE");
        Map<UUID, Integer> shields = staticMap("SHIELD_MAP"), voodoo = staticMap("PENDING_VOODOO");
        Map<UUID, ResourceKey<Level>> worlds = staticMap("PLAYER_WORLDS");
        store.put(first.uuid, own);
        store.put(second.uuid, other);
        shields.put(first.uuid, 1);
        shields.put(second.uuid, 2);
        voodoo.put(first.uuid, 10);
        voodoo.put(second.uuid, 15);
        worlds.put(first.uuid, Level.OVERWORLD);
        worlds.put(second.uuid, Level.NETHER);
        List<UUID> finished = new ArrayList<>();
        WesternCowboyComponent.clearWorldState(Level.OVERWORLD, c -> finished.add(c.getPlayerUuid()));
        require(finished.equals(List.of(first.uuid)) && !store.containsKey(first.uuid) && store.get(second.uuid) == other,
                "World cleanup must finish/remove only matching sessions");
        require(!shields.containsKey(first.uuid) && shields.get(second.uuid) == 2
                && voodoo.get(second.uuid) == 15 && other.getDuelState() == WesternCowboyComponent.DuelState.FIGHTING,
                "Another world's shield/death/timer/session must survive cleanup");
    }

    private static void corruptJournalFailsClosed(Path root) throws Exception {
        Path journal = root.resolve("duel_recovery.json");
        String broken = "{broken-recovery-file";
        Files.writeString(journal, broken);
        NpcAiPaths.resetCaches();
        fails(DuelRecoveryStore::loadAndMarkRestarted);
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        fails(() -> prepare(first, second));
        require(Files.readString(journal).equals(broken) && first.armCount == 0,
                "Unreadable journal must never be treated as an empty writable journal");
    }

    private static void legacyRecoveryRequiresReconciliation(Path root) throws Exception {
        FakePlayer player = new FakePlayer();
        RecoveryEntry legacy = new RecoveryEntry(player.uuid, "minecraft:overworld", 1, 2, 3, 0, 0,
                List.of("legacy-item"), List.of("legacy-modifier"), false, false);
        DuelRecoveryStore.put(legacy);
        DuelRecoveryStore.loadAndMarkRestarted();
        require(DuelRecoveryStore.recover(player.uuid, player, false) == RecoveryResult.NEEDS_RECONCILIATION
                && player.itemWrites == 0 && DuelRecoveryStore.get(player.uuid) != null,
                "Old journals without receipts cannot prove it is safe to replace a new inventory");
    }

    private static void inaccessibleJournalIsNotAnEmptyJournal(Path root) throws Exception {
        Path journal = root.resolve("duel_recovery.json");
        Files.writeString(journal, "existing-evidence");
        DuelRecoveryStore.setTestIo(new DuelRecoveryStore.JournalIo() {
            public String read(Path path) throws java.io.IOException {
                throw new java.nio.file.AccessDeniedException(path.toString());
            }
            public void write(Path path, String content) { throw new AssertionError("Must not write after inaccessible read"); }
        });
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        fails(() -> DuelRecoveryStore.get(first.uuid));
        fails(() -> prepare(first, second));
        require(first.armCount == 0 && Files.readString(journal).equals("existing-evidence"),
                "Access denied must preserve evidence and block production preparation");
    }

    private static void schemaMustBeExactAndExplicit(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        Path journal = root.resolve("duel_recovery.json");
        com.google.gson.JsonObject original = com.google.gson.JsonParser.parseString(Files.readString(journal)).getAsJsonObject();
        for (String invalid : List.of("2.5", "2.0", "\"2\"", "null", "true")) {
            com.google.gson.JsonObject malformed = original.deepCopy();
            malformed.add("schema", com.google.gson.JsonParser.parseString(invalid));
            String raw = malformed.toString();
            Files.writeString(journal, raw);
            NpcAiPaths.resetCaches();
            fails(() -> DuelRecoveryStore.get(first.uuid));
            fails(() -> prepare(new FakePlayer(), new FakePlayer()));
            require(Files.readString(journal).equals(raw), "Malformed schema must not be rewritten");
        }
        com.google.gson.JsonObject noSchema = original.deepCopy();
        noSchema.remove("schema");
        String raw = noSchema.toString();
        Files.writeString(journal, raw);
        NpcAiPaths.resetCaches();
        fails(() -> DuelRecoveryStore.get(first.uuid));
        require(Files.readString(journal).equals(raw), "Modern phases without schema must not masquerade as legacy");
    }

    private static void postReplaceFailureFreezesStaleMemory(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        DuelRecoveryStore.setTestIo(new DuelRecoveryStore.JournalIo() {
            public String read(Path path) throws java.io.IOException { return Files.readString(path); }
            public void write(Path path, String content) throws java.io.IOException {
                com.kghua.npcai.data.AtomicFiles.writeString(path, content);
                throw new java.io.IOException("injected failure after replacement, as in temporary-file cleanup");
            }
        });
        RecoveryEntry candidate = DuelRecoveryStore.get(first.uuid);
        candidate.matchEnded = true;
        fails(() -> DuelRecoveryStore.put(candidate));
        fails(() -> DuelRecoveryStore.get(second.uuid));
        fails(() -> DuelRecoveryStore.markPendingDeath(second.uuid));
        DuelRecoveryStore.setTestIo(null);
        require(DuelRecoveryStore.get(first.uuid).matchEnded && !DuelRecoveryStore.get(second.uuid).pendingVoodooDeath,
                "Reload must observe committed replacement and never let stale cache overwrite it");
    }

    private static void resolutionCleanupAndAwardFailuresStillRecoverBoth(Path root) throws Exception {
        FakePlayer first = new FakePlayer(), second = new FakePlayer();
        prepare(first, second);
        first.enterArena();
        second.enterArena();
        WesternCowboyComponent session = new WesternCowboyComponent(first.uuid);
        set(session, "duelState", WesternCowboyComponent.DuelState.FIGHTING);
        List<String> calls = new ArrayList<>();
        session.finishSession(() -> { calls.add("first"); recover(first, true); },
                () -> { calls.add("second"); recover(second, true); },
                () -> calls.add("refund"),
                () -> { calls.add("cleanup"); throw new IllegalStateException("arena cleanup failed"); },
                () -> { calls.add("award"); throw new IllegalStateException("shield award failed"); });
        require(calls.equals(List.of("cleanup", "award", "first", "second", "refund")),
                "Normal resolution must isolate cleanup and shield failures from both recoveries");
        require(first.itemWrites == 1 && second.itemWrites == 1
                && first.confirmedRestores == 1 && second.confirmedRestores == 1
                && DuelRecoveryStore.get(first.uuid) == null && DuelRecoveryStore.get(second.uuid) == null
                && session.getDuelState() == WesternCowboyComponent.DuelState.IDLE,
                "Normal resolution must recover both actual test inventories and release session without tick fallback");
    }

    private static void sameCoordinatesInOtherDimensionAreOutsideArena(Path root) throws Exception {
        WesternCowboyComponent session = new WesternCowboyComponent(UUID.randomUUID());
        set(session, "arenaLevelKey", Level.OVERWORLD);
        double x = (CowboyConfig.arenaMinX + CowboyConfig.arenaMaxX) / 2.0;
        double y = (CowboyConfig.arenaMinY + CowboyConfig.arenaMaxY) / 2.0;
        double z = (CowboyConfig.arenaMinZ + CowboyConfig.arenaMaxZ) / 2.0;
        require(session.isInArenaBounds(Level.OVERWORLD, x, y, z), "Arena center in owning dimension must be inside");
        require(!session.isInArenaBounds(Level.NETHER, x, y, z),
                "Identical coordinates in another dimension must trigger leave-arena cancellation");
        set(session, "arenaLevelKey", null);
        require(!session.isInArenaBounds(Level.OVERWORLD, x, y, z), "Missing arena dimension must fail closed");
    }

    private static RecoveryEntry entry(FakePlayer player, String dimension) {
        RecoveryEntry e = new RecoveryEntry(player.uuid, dimension, 1, 2, 3, 0, 0,
                List.copyOf(player.inventory), List.of("old-round-modifier"), false, false);
        e.duelId = "synthetic-duel";
        e.matchId = "synthetic-round";
        e.phase = Phase.PREPARED;
        e.problem = "";
        return e;
    }

    private static void prepare(FakePlayer a, FakePlayer b) throws Exception {
        DuelRecoveryStore.preparePair(entry(a, "minecraft:overworld"), a, entry(b, "minecraft:overworld"), b);
    }

    private static void recover(FakePlayer player, boolean sameMatch) {
        try { DuelRecoveryStore.recover(player.uuid, player, sameMatch); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }

    private static final class FakePlayer implements DuelRecoveryStore.RecoveryActions {
        final UUID uuid = UUID.randomUUID();
        List<String> inventory = new ArrayList<>(List.of("original-item"));
        String position = "original-position";
        Receipt diskReceipt = Receipt.UNKNOWN;
        int armCount, itemWrites, modifierWrites, gameplayCalls, confirmedRestores;
        boolean failArm, failInventory, failPosition, failModifier, failAfterPlayerSave, failBeforePlayerSave;
        boolean dimensionAvailable = true;

        void enterArena() { inventory = new ArrayList<>(List.of("duel-gun")); position = "arena"; }
        Object entityIdentity = new Object();
        public Object participantIdentity() { return entityIdentity; }
        public Receipt receipt(RecoveryEntry entry) { return diskReceipt; }
        public void validate(RecoveryEntry entry) {
            if (!dimensionAvailable) throw new IllegalStateException("missing dimension");
            if (!inventory.equals(List.of("duel-gun")) && !inventory.equals(entry.itemSnbt)) {
                throw new DuelRecoveryStore.ReconciliationRequired("new inventory requires reconciliation");
            }
        }
        public void armAndConfirm(RecoveryEntry entry) {
            require(uuid.equals(entry.playerUuid), "Armed a different player's receipt");
            if (failArm) throw new IllegalStateException("player save failed");
            armCount++;
            diskReceipt = Receipt.ACTIVE;
        }
        public void restoreInventory(RecoveryEntry entry) {
            itemWrites++;
            inventory = new ArrayList<>(entry.itemSnbt);
            if (failInventory) throw new IllegalStateException("setItem failed part-way");
        }
        public void restorePosition(RecoveryEntry entry) {
            if (failPosition) throw new IllegalStateException("teleport failed");
            position = "original-position";
        }
        public void restoreModifiers(RecoveryEntry entry) {
            if (failModifier) throw new IllegalStateException("modifier add failed");
            modifierWrites++;
        }
        public void saveAndConfirmRestored(RecoveryEntry entry) {
            require(uuid.equals(entry.playerUuid), "Restored a different player's receipt");
            if (failBeforePlayerSave) throw new IllegalStateException("player save not confirmed");
            diskReceipt = Receipt.RESTORED;
            confirmedRestores++;
            if (failAfterPlayerSave) throw new IllegalStateException("crash before journal commit");
        }
        public void scheduleGameplay(RecoveryEntry entry) { gameplayCalls++; }
    }

    private interface Checked { void run() throws Exception; }
    private interface Scenario { void run(Path root) throws Exception; }

    private static void fails(Checked action) throws Exception {
        try { action.run(); }
        catch (Exception expected) { return; }
        throw new AssertionError("Expected injected failure");
    }

    private static void isolated(Scenario scenario) throws Exception {
        Path root = Files.createTempDirectory("duel-recovery-self-test-");
        try {
            NpcAiPaths.setTestRoot(root);
            WesternCowboyComponent.resetAll();
            scenario.run(root);
        } finally {
            WesternCowboyComponent.resetAll();
            DuelRecoveryStore.setTestIo(null);
            NpcAiPaths.setTestRoot(null);
            try (var paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = WesternCowboyComponent.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }

    @SuppressWarnings("unchecked")
    private static <K, V> Map<K, V> staticMap(String name) throws Exception {
        Field field = WesternCowboyComponent.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<K, V>) field.get(null);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
