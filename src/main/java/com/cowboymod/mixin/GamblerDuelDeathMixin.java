package com.cowboymod.mixin;

import com.cowboymod.WesternCowboyComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.agmas.noellesroles.game.roles.neutral.gambler.GamblerHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 赌徒在牛仔决斗中自杀/被杀：
 *
 * <p>赌徒的死亡由 SRE 的 {@code GamblerHandler} 优先接管（可能取消死亡并换身份）。
 * 决斗必须在它之前结算，否则它返回 false 后事件链直接结束，牛仔这边永远收不到死亡。
 * 因此 HEAD 先让另一方获胜并冻结赌徒快照，RETURN 再根据赌徒被动是否真的让玩家死亡，
 * 决定恢复决斗前快照还是彻底删除。裁决逻辑本身完全交给 SRE，不做任何修改。</p>
 */
@Mixin(GamblerHandler.class)
public abstract class GamblerDuelDeathMixin {
    @Inject(method = "onGamblerDeath", at = @At("HEAD"))
    private static void cowboy$resolveDuelBeforeGambler(Player victim, Player killer,
                                                        ResourceLocation cause,
                                                        CallbackInfoReturnable<Boolean> cir) {
        if (victim instanceof ServerPlayer sp) {
            WesternCowboyComponent.onGamblerDuelDeath(sp, cause);
        }
    }

    @Inject(method = "onGamblerDeath", at = @At("RETURN"))
    private static void cowboy$finishGamblerDuel(Player victim, Player killer,
                                                 ResourceLocation cause,
                                                 CallbackInfoReturnable<Boolean> cir) {
        if (victim instanceof ServerPlayer sp) {
            WesternCowboyComponent.finishGamblerDuelDeath(sp, cir.getReturnValueZ());
        }
    }
}
