package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryPublicQueryAndSkinApi;
import net.fabricmc.loader.api.FabricLoader;

/** The NPC endpoint must still return a capability response with an older host installed. */
final class LotteryQueries {
    private LotteryQueries() {}

    static boolean available() {
        if (!FabricLoader.getInstance().isModLoaded("habitrain_lottery")) return false;
        try {
            return Host.available();
        } catch (LinkageError unavailable) {
            return false;
        }
    }

    private static final class Host {
        static boolean available() {
            return LotteryPublicQueryAndSkinApi.available();
        }
    }
}
