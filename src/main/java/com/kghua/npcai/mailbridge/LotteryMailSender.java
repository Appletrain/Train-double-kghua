package com.kghua.npcai.mailbridge;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.habitrain.lottery.api.player.HabiMailApi;
import com.kghua.npcai.service.RewardGranter;

/** Narrow internal bridge pinned to habitrain_lottery 1.1.66 (SHA-256 recorded in task research).
 * Its public HabiMailApi has no stable-ID send overload. Never substitute ordinary send if this
 * internal method is missing: callers retain their durable intent and require an upgrade.
 */
final class LotteryMailSender {
    private LotteryMailSender() {}

    static boolean sendOnce(MailDeliveryStore.Payload payload, String key) {
        if (!HabiLotteryApi.isReady()) return false;
        RewardGranter.noteLegacyLottery(payload.gameId(), payload.lottery());
        boolean sent = LotteryOperations.current().sendOnce(payload.recipient(), key,
            HabiMailApi.draft(payload.sender(), payload.title(), payload.content(), payload.expiresAt(),
                MailBridge.buildFactionCardRewards(payload.cards())));
        if (sent) MailBridge.invalidateUnread(payload.recipient());
        return sent;
    }
}
