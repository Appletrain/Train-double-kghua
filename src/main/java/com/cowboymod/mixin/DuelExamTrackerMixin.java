package com.cowboymod.mixin;

import com.cowboymod.duel.DuelExamTracker;
import io.wifi.starrailexpress.network.ServerPacketPreconditions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.UUID;

/**
 * 只镜像 SRE 强制试题的「发卷」时点，供决斗暂停使用，不改变 SRE 行为。
 *
 * <p>收卷不能挂在 {@code consumeForcedProblemSet}：那一步是客户端请求打开题面时执行，
 * 此时玩家刚拿到题、还没做完。真正的结束由 {@code ProblemSetEventC2SPacket} 回包在
 * CowboyMod 里清除（成功/失败都会回包）。TTL 仅作为客户端异常不回包的兜底。</p>
 */
@Mixin(ServerPacketPreconditions.class)
public abstract class DuelExamTrackerMixin {
    @Inject(method = "issueForcedProblemSet", at = @At("HEAD"))
    private static void cowboy$trackIssue(UUID player, long currentGameTime, long ttlTicks, CallbackInfo ci) {
        DuelExamTracker.issued(player, currentGameTime, ttlTicks);
    }
}
