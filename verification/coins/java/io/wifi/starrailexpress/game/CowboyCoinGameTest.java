package io.wifi.starrailexpress.game;

import io.wifi.starrailexpress.api.CoinOperationApi;
import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import org.agmas.harpymodloader.component.WorldModifierComponent;
import org.agmas.harpymodloader.modifiers.HMLModifiers;
import org.agmas.noellesroles.init.ModItems;

public final class CowboyCoinGameTest implements FabricGameTest {
    @GameTest(template = EMPTY_STRUCTURE)
    public void liveStorageAndFortune(GameTestHelper helper) {
        var world = helper.getLevel();
        var game = SREGameWorldComponent.KEY.get(world);
        var old = game.getGameStatus();
        var mods = WorldModifierComponent.KEY.get(world);
        var storage = HMLModifiers.getModifier(ResourceLocation.parse("western_cowboy:energy_storage"));
        var fortune = HMLModifiers.getModifier(ResourceLocation.parse("western_cowboy:fortune"));
        helper.assertTrue(storage != null && fortune != null, "Cowboy modifiers missing");
        try (var player = new LifecycleGameTest.TestPlayer(world, "coin_owner");
             var other = new LifecycleGameTest.TestPlayer(world, "coin_source")) {
            player.setGameMode(GameType.ADVENTURE);
            game.setGameStatus(SREGameWorldComponent.GameStatus.ACTIVE);
            game.addRole(player, TMMRoles.CIVILIAN, false);
            var id = player.getUUID();
            var shop = SREPlayerShopComponent.KEY.get(player);
            try {
                for (var kind : CoinOperationApi.Operation.values()) {
                    helper.assertFalse(CoinOperationApi.isBlocked(kind, player, other), "Unmodified payer blocked");
                }
                shop.setBalance(500);
                player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.PASSBOOK));
                ModItems.PASSBOOK.use(world, player, InteractionHand.MAIN_HAND);
                helper.assertTrue(shop.balance == 200, "Deposit failed");
                mods.addModifier(id, storage, false);
                mods.addModifier(id, fortune, false);
                for (var kind : CoinOperationApi.Operation.values()) {
                    helper.assertTrue(CoinOperationApi.isBlocked(kind, player, other), "Unguarded " + kind);
                    helper.assertFalse(CoinOperationApi.isBlocked(kind, other, player), "Wrong owner " + kind);
                }
                fortune.serverGameTickEvent(player);
                ModItems.PASSBOOK.use(world, player, InteractionHand.MAIN_HAND);
                shop.addToBalance(100);
                fortune.serverGameTickEvent(player);
                helper.assertTrue(shop.balance == 615, "Expected 615 after withdrawal and reward, got " + shop.balance);
                mods.removeModifier(id, storage, false);
                helper.assertFalse(CoinOperationApi.isBlocked(CoinOperationApi.Operation.THEFT, player, other),
                        "Stale protection after removal");
            } finally {
                mods.removeModifier(id, storage, false);
                mods.removeModifier(id, fortune, false);
                game.removeRole(player);
            }
        } finally {
            game.setGameStatus(old);
        }
        helper.succeed();
    }
}
