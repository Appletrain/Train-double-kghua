package com.cowboymod;

import com.cowboymod.client.CowboyDuelClientState;
import com.cowboymod.modifier.FortuneWithdrawalTest;
import com.cowboymod.modifier.ScapegoatHandler;
import com.cowboymod.network.CowboyDuelSyncS2C;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.habitrain.lottery.api.skin.SkinRegistrar;
import com.kghua.npcai.data.NpcAiPaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public final class GameplayAndAssetsSelfTest {
    public static void main(String[] args) throws Exception {
        var legacy = new CowboyConfig.ConfigData();
        legacy.configVersion = 1;
        legacy.duelCostGold = 85;
        legacy.duelCooldownSeconds = 100;
        legacy.arenaCenterX = 7000;
        legacy.structureSpawnAX = 36;
        legacy.structureSpawnAY = 7;
        legacy.structureSpawnAZ = 74;
        legacy.structureSpawnBZ = 62;
        CowboyConfig.migrateV1(legacy);
        require(legacy.configVersion == 2 && legacy.structureSpawnAX == 34
                && legacy.structureSpawnAY == 3 && legacy.structureSpawnAZ == 78, "v2 default spawn");
        require(legacy.duelCostGold == 85 && legacy.duelCooldownSeconds == 100
                && legacy.arenaCenterX == 7000 && legacy.structureSpawnBZ == 62, "custom settings lost");

        // 1) P2-01 Cost & Client HUD isolated state
        require(CowboyConfig.duelCostGold == 200, "Duel cost must remain 200 gold");
        CowboyDuelClientState.apply(new CowboyDuelSyncS2C(
            WesternCowboyComponent.DuelState.COUNTDOWN.ordinal(), 60, 700, 0, 2));
        require(CowboyDuelClientState.getDuelState() == WesternCowboyComponent.DuelState.COUNTDOWN, "HUD state mismatch");
        require(CowboyDuelClientState.getShieldLayers() == 2, "Shield layers mismatch");
        CowboyDuelClientState.tickClient();
        require(CowboyDuelClientState.getCountdownTicks() == 59, "Client countdown should decrement");
        CowboyDuelClientState.clear();
        require(CowboyDuelClientState.getDuelState() == WesternCowboyComponent.DuelState.IDLE
            && CowboyDuelClientState.getShieldLayers() == 0, "Disconnect clear failed");

        // 2) P1-03 / P1-04 DuelRecoveryStore persistence & restart handling
        Path dir = Files.createTempDirectory("cowboy-duel-test-");
        try {
            NpcAiPaths.setTestRoot(dir);
            UUID uid = UUID.randomUUID();
            DuelRecoveryStore.put(new DuelRecoveryStore.RecoveryEntry(
                uid, "minecraft:the_nether", 12.5, 70.0, -30.0, 90.0f, 0.0f,
                List.of(), List.of("western_cowboy:scapegoat"), false, false));
            DuelRecoveryStore.markPendingDeath(uid);

            NpcAiPaths.resetCaches();
            DuelRecoveryStore.loadAndMarkRestarted();
            DuelRecoveryStore.RecoveryEntry loaded = DuelRecoveryStore.get(uid);
            require(loaded != null && "minecraft:the_nether".equals(loaded.dimensionId),
                "Original dimension must survive reload");
            require(loaded.matchEnded && !loaded.pendingVoodooDeath,
                "Restart recovery must mark matchEnded=true and cancel pending voodoo death");
            require(loaded.phase == DuelRecoveryStore.Phase.NEEDS_RECONCILIATION,
                "Legacy put/field compatibility must not authorize blind inventory recovery without a receipt");
            DuelRecoveryStore.remove(uid);
            require(DuelRecoveryStore.get(uid) == null, "Entry removal failed");
        } finally {
            NpcAiPaths.setTestRoot(null);
            try (var stream = Files.walk(dir)) {
                for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }

        // 3) P2-09 Scapegoat death replacement semantics
        require(!ScapegoatHandler.resolveReplacementDied(false, false),
            "Blocked scapegoat death must not count as died");
        require(!ScapegoatHandler.shouldCancelOriginalDeath(false),
            "Original target must still die when scapegoat survived");
        require(ScapegoatHandler.resolveReplacementDied(true, false),
            "Observed OnPlayerDeath must count as died");
        require(ScapegoatHandler.resolveReplacementDied(false, true),
            "Spectator/dead state after killPlayer must count as died");
        require(ScapegoatHandler.shouldCancelOriginalDeath(true),
            "Original death should be canceled only after scapegoat died");

        // 4) P2-05 Skin provider entrypoint & Mixin / Resource verification (P1-02 / P2-04)
        require(SkinRegistrar.class.isAssignableFrom(CowboySkinsRegistrar.class),
            "CowboySkinsRegistrar must implement SkinRegistrar");
        ClassLoader cl = GameplayAndAssetsSelfTest.class.getClassLoader();
        try (var is = cl.getResourceAsStream("fabric.mod.json")) {
            require(is != null, "Missing fabric.mod.json on test runtime classpath");
            String raw = new String(is.readAllBytes());
            require(raw.contains("habitrain_lottery_skins") && raw.contains("CowboySkinsRegistrar"),
                "fabric.mod.json missing habitrain_lottery_skins entrypoint");
            require(raw.contains("habitrain_lottery:skin_api"),
                "fabric.mod.json missing habitrain_lottery:skin_api metadata");
        }
        FortuneWithdrawalTest.verify();
        verifyMixinClasses(cl, "western_cowboy.mixins.json");
        require(cl.getResource("huarolemods.mixins.json") == null, "Retired Hua mixins packaged");
        require(CowboyMechanics.vengeanceCooldown(6) == 600, "Six players give a 30-second vengeance cooldown");
        require(CowboyMechanics.vengeanceCooldown(12) == 500, "Twelve players give a 25-second vengeance cooldown");
        require(CowboyMechanics.vengeanceCooldown(40) == 200, "Vengeance cooldown must not fall below ten seconds");

        String[] requiredResources = {
            "assets/starrailexpress/models/item/skins/grenade/yuebing.json",
            "assets/starrailexpress/models/item/skins/knife/yiyi_blade.json",
            "assets/starrailexpress/models/item/skins/bat/yiyi_holy_blade.json",
            "assets/starrailexpress/models/item/skins/revolver/kg_revolver.json",
            "assets/starrailexpress/models/item/skins/bat/kg_sword.json",
            "assets/western_cowboy/sounds.json",
            "assets/western_cowboy/sounds/kg_revolver/shot.ogg",
            "data/western_cowboy/structures/duel_arena_1.nbt",
            "npcai-server.template.json"
        };
        for (String res : requiredResources) {
            try (var is = cl.getResourceAsStream(res)) {
                require(is != null, "Missing packaged resource: " + res);
            }
        }
    }

    private static void verifyMixinClasses(ClassLoader cl, String resource) throws Exception {
        try (var is = cl.getResourceAsStream(resource)) {
            require(is != null, "Missing mixin config: " + resource);
            JsonObject obj = JsonParser.parseString(new String(is.readAllBytes())).getAsJsonObject();
            String pkg = obj.get("package").getAsString();
            require(obj.get("required").getAsBoolean() && obj.getAsJsonObject("injectors").get("defaultRequire").getAsInt() == 1,
                    "Every vanilla adapter must fail on a missing target");
            var expected = new java.util.HashSet<>(List.of("client.WardenShriekerRenderMixin",
                    "client.WardenCameraMixin", "client.YuebingThrownItemMixin"));
            for (String section : new String[]{"mixins", "client"}) {
                if (!obj.has(section)) continue;
                for (JsonElement el : obj.getAsJsonArray(section)) {
                    String cls = pkg + "." + el.getAsString();
                    require(expected.remove(el.getAsString()), "Unexpected or duplicate vanilla adapter: " + cls);
                    require(!cls.equals("com.cowboymod.mixin.DuelExamTrackerMixin"),
                            "Exam status must come from the server's pending problem set");
                    require(!List.of("modifier.ThiefStorageMixin", "modifier.BanditStorageMixin",
                            "modifier.PassbookStorageMixin", "client.HudStoreRendererMaskMixin",
                            "client.StoreRendererMaskMixin", "client.VendingMachineMoneyMaskMixin").contains(el.getAsString()),
                            "Coin rules must be registered through the SRE APIs: " + cls);
                    String classResource = cls.replace('.', '/') + ".class";
                    require(cl.getResource(classResource) != null, "Missing compiled mixin class: " + cls);
                }
            }
            require(expected.isEmpty(), "Missing vanilla adapters: " + expected);
        }
    }

    private static void require(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
