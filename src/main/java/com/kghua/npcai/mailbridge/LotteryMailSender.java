package com.kghua.npcai.mailbridge;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.habitrain.lottery.api.player.HabiMailApi;
import com.kghua.npcai.service.RewardGranter;

/** Only retry the persisted intent key, including after a lost acknowledgement. */
final class LotteryMailSender {
    private LotteryMailSender() {}

    static boolean sendOnce(MailDeliveryStore.Payload payload, String key) {
        if (!payload.key().equals(key) || !HabiLotteryApi.isReady()) return false;
        RewardGranter.noteLegacyLottery(payload.gameId(), payload.lottery());
        boolean sent = LotteryOperations.mail().sendOnce(payload.recipient(), key,
            HabiMailApi.draft(payload.sender(), payload.title(), payload.content(), payload.expiresAt(),
                MailBridge.buildFactionCardRewards(payload.cards())));
        if (sent) MailBridge.invalidateUnread(payload.recipient());
        return sent;
    }
}
