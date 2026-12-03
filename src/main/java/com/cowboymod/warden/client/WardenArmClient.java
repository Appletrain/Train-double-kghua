package com.cowboymod.warden.client;

import com.cowboymod.warden.network.WardenArmAttackPayload;
import io.wifi.starrailexpress.content.item.KnifeItem;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * 手臂的客户端行为：与 KnifeItem 完全相同的 4 格视线射线，
 * 命中玩家就把实体 id 发出去；没命中发 -1（服务端仍会进冷却）。
 */
public final class WardenArmClient {
    private WardenArmClient() {}

    public static void onUse(Player player, InteractionHand hand) {
        if (player == null) return;
        HitResult hit = KnifeItem.getKnifeTarget(player);
        int targetId = hit instanceof EntityHitResult entityHit ? entityHit.getEntity().getId() : -1;
        ClientPlayNetworking.send(new WardenArmAttackPayload(
                targetId, hand == InteractionHand.OFF_HAND ? 1 : 0));
    }
}
