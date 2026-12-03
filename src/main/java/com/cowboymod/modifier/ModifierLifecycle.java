package com.cowboymod.modifier;

import io.wifi.starrailexpress.event.OnGameEnd;
import io.wifi.starrailexpress.event.OnGameStarted;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;

/**
 * 修饰符运行期状态的生命周期清理。
 *
 * <p>所有效果本身都是"用时实时查 {@code WorldModifierComponent}"，这里只清
 * {@link KarmaHandler} / {@link FortuneHandler} / {@link SpiritSenseHandler} 的静态缓存，
 * 防止跨局串味。
 */
public final class ModifierLifecycle {

    private ModifierLifecycle() {}

    public static void register() {
        OnGameStarted.EVENT.register(level -> clearAll());
        OnGameEnd.EVENT.register((level, gameWorld) -> clearAll());
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> clearAll());
    }

    private static void clearAll() {
        KarmaHandler.clearAll();
        FortuneHandler.clearAll();
        SpiritSenseHandler.clearAll();
    }
}
