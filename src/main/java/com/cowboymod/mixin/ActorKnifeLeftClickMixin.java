package com.cowboymod.mixin;

import com.cowboymod.actor.ActorRole;
import com.cowboymod.actor.item.ActorItems;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.game.GameUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 道具刀无法左键击退（09-01）：演员手持道具刀对玩家左键（attack）→ 直接取消（打不到人）。
 * 仿基座 VeteranKnifeLeftClickMixin（写死角色检查的做法），角色判定用 instanceof ActorRole
 * （cowboy 自己的角色类，不依赖基座内部角色枚举），再校验主手是道具刀（商店发的那把，
 * 见 ActorItems.isActorKnife）——普通杀手的刀不受影响。
 */
@Mixin(ServerPlayer.class)
public abstract class ActorKnifeLeftClickMixin {

    @Inject(method = "attack", at = @At("HEAD"), cancellable = true)
    private void onActorKnifeAttack(Entity target, CallbackInfo ci) {
        if (!(target instanceof Player targetPlayer)) return;
        if (!GameUtils.isPlayerAliveAndSurvivalIgnoreShitSplit(targetPlayer)) return;
        ServerPlayer attacker = (ServerPlayer) (Object) this;
        SREGameWorldComponent game = SREGameWorldComponent.KEY.get(attacker.level());
        if (game == null) return;
        if (!(game.getRole(attacker) instanceof ActorRole)) return;
        ItemStack mainHand = attacker.getItemInHand(InteractionHand.MAIN_HAND);
        if (ActorItems.isActorKnife(mainHand)) {
            ci.cancel();
        }
    }
}
