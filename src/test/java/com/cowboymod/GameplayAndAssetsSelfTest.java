package com.cowboymod;

import com.cowboymod.client.CowboyDuelClientState;
import com.cowboymod.modifier.FortuneWithdrawalTest;
import com.cowboymod.modifier.ScapegoatHandler;
import com.cowboymod.network.CowboyDuelRulesS2C;
import com.cowboymod.network.CowboyDuelSyncS2C;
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
        var defaults = CowboyDuelClientState.rules();
        require(defaults.costGold() == 200 && defaults.withinRange(18 * 18) && !defaults.withinRange(20 * 20),
                "Legacy server defaults changed");
        try {
            CowboyConfig.duelCostGold = 250;
            CowboyConfig.maxTargetDistance = 24;
            var configured = CowboyDuelRulesS2C.configured();
            CowboyDuelClientState.setRules(configured);
            CowboyDuelClientState.clear();
            require(CowboyDuelClientState.rules().costGold() == 250
                    && CowboyDuelClientState.rules().withinRange(20 * 20)
                    && configured.withinRange(24 * 24) && !configured.withinRange(24 * 24 + 1)
                    && "24".equals(configured.distanceText()), "Panel must use the server's configured rules");
            require(!WesternCowboyComponent.canAffordDuel(249) && WesternCowboyComponent.canAffordDuel(250),
                    "Configured fee boundary mismatch");
        } finally {
            CowboyConfig.duelCostGold = defaults.costGold();
            CowboyConfig.maxTargetDistance = defaults.maxDistance();
            CowboyDuelClientState.setRules(CowboyDuelRulesS2C.DEFAULTS);
        }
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
            var fabric = JsonParser.parseString(raw).getAsJsonObject();
            require(!fabric.has("mixins") && !fabric.has("accessWidener"), "Bypassed public client hooks");
            require(fabric.getAsJsonObject("entrypoints").getAsJsonArray("sre:role_client_bootstrap")
                    .contains(new com.google.gson.JsonPrimitive("com.cowboymod.client.CowboyRoleClientBootstrap")),
                    "Missing camera and projectile bindings");
            require(raw.contains("habitrain_lottery_skins") && raw.contains("CowboySkinsRegistrar"),
                "fabric.mod.json missing habitrain_lottery_skins entrypoint");
            require(raw.contains("habitrain_lottery:skin_api"),
                "fabric.mod.json missing habitrain_lottery:skin_api metadata");
        }
        FortuneWithdrawalTest.verify();
        require(cl.getResource("western_cowboy.mixins.json") == null, "Retired western mixins packaged");
        require(cl.getResource("western_cowboy.accesswidener") == null, "Retired cooldown widener packaged");
        require(cl.getResource("com/cowboymod/client/CowboyRoleClientBootstrap.class") != null, "Missing client bindings");
        require(cl.getResource("huarolemods.mixins.json") == null, "Retired Hua mixins packaged");
        require(CowboyMechanics.vengeanceCooldown(6) == 600, "Six players give a 30-second vengeance cooldown");
        require(CowboyMechanics.vengeanceCooldown(12) == 500, "Twelve players give a 25-second vengeance cooldown");
        require(CowboyMechanics.vengeanceCooldown(40) == 200, "Vengeance cooldown must not fall below ten seconds");

        String[] requiredResources = {
            "assets/starrailexpress/models/item/skins/grenade/yuebing.json",
            "assets/starrailexpress/models/item/skins/knife/yiyi_blade.json",
            "assets/starrailexpress/models/item/skins/bat/yiyi_holy_blade.json",
            "assets/starrailexpress/models/item/skins/revolver/kg_revolver.json",
            "assets/starrailexpress/models/item/skins/revolver/newyear_crimson.json",
            "assets/starrailexpress/models/item/skins/revolver/newyear_lantern.json",
            "assets/starrailexpress/models/item/skins/revolver/newyear_midnight.json",
            "assets/starrailexpress/models/item/skins/bat/kg_sword.json",
            "assets/western_cowboy/sounds.json",
            "assets/western_cowboy/sounds/kg_revolver/shot.ogg",
            "assets/western_cowboy/sounds/newyear_revolver/shot.ogg",
            "assets/western_cowboy/sounds/newyear_revolver/draw.ogg",
            "assets/western_cowboy/sounds/newyear_revolver/action.ogg",
            "assets/western_cowboy/newyear_crimson_draw.txt",
            "assets/western_cowboy/newyear_lantern_draw.txt",
            "assets/western_cowboy/newyear_midnight_draw.txt",
            "data/western_cowboy/structures/duel_arena_1.nbt",
            "npcai-server.template.json"
        };
        for (String res : requiredResources) {
            try (var is = cl.getResourceAsStream(res)) {
                require(is != null, "Missing packaged resource: " + res);
            }
        }

        // 5) 64x64 2D flat skin icon coverage gate (all 8 weapon skins)
        String[] requiredSkinIcons = {
            "assets/starrailexpress/textures/gui/skin_icons/bat/kg_sword.png",
            "assets/starrailexpress/textures/gui/skin_icons/bat/yiyi_holy_blade.png",
            "assets/starrailexpress/textures/gui/skin_icons/grenade/yuebing.png",
            "assets/starrailexpress/textures/gui/skin_icons/knife/yiyi_blade.png",
            "assets/starrailexpress/textures/gui/skin_icons/revolver/kg_revolver.png",
            "assets/starrailexpress/textures/gui/skin_icons/revolver/newyear_crimson.png",
            "assets/starrailexpress/textures/gui/skin_icons/revolver/newyear_lantern.png",
            "assets/starrailexpress/textures/gui/skin_icons/revolver/newyear_midnight.png"
        };
        for (String iconRes : requiredSkinIcons) {
            try (var is = cl.getResourceAsStream(iconRes)) {
                require(is != null, "Missing 64x64 skin icon: " + iconRes);
                byte[] header = is.readNBytes(24);
                require(header.length == 24
                        && header[0] == (byte) 0x89 && header[1] == (byte) 0x50
                        && header[2] == (byte) 0x4E && header[3] == (byte) 0x47
                        && header[12] == 'I' && header[13] == 'H'
                        && header[14] == 'D' && header[15] == 'R',
                        "Invalid PNG header for skin icon: " + iconRes);
                var bb = java.nio.ByteBuffer.wrap(header, 16, 8);
                int w = bb.getInt();
                int h = bb.getInt();
                require(w == 64 && h == 64,
                        "Expected 64x64 skin icon for " + iconRes + ", got " + w + "x" + h);
            }
        }
    }

    private static void require(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
