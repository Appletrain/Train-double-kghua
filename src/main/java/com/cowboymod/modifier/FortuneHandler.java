package com.cowboymod.modifier;

import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import org.agmas.harpymodloader.events.ResetPlayerEvent;

/**
 * 强运：任何方式获得的金币额外 +15%。
 *
 * <p><b>不做 {@code addToBalance} mixin</b>——上游大量收入是
 * {@code setBalance(balance + X)} 或直接 {@code shop.balance += X}（击杀奖励、小偷得手、
 * 强盗分钱、红包/工资、管理员 add…），只挂 {@code addToBalance} 会漏一大半。
 *
 * <p>改用 {@code SREModifier#setServerGameTickEvent} 做<b>余额增量观察器</b>：
 * {@code SREAbilityPlayerComponent#serverTick} 每 tick 对每个仍持有的修饰符回调一次
 * （注意它在 {@code isRunning()} 之外也会调，所以这里自己判）。
 * <ul>
 *   <li>第一次看到该玩家（或刚重置）只记录基线，不结算——避免开局初始金币/中途获得修饰符
 *       时把已有存款当成"收入"；</li>
 *   <li>之后 {@code cur > prev} 才结算：{@code bonus = round(delta * 0.15)}，
 *       {@code bonus > 0} 时加进真实余额，并把基线抬到 {@code cur + bonus}（自己加的钱不再滚一次）；</li>
 *   <li>{@code cur < prev}（消费/被扣）：只更新基线；</li>
 *   <li>存折取出是"取自己以前的钱"，{@code PassbookItem#withdrawMoney} 会打一个 1 tick 的
 *       skip 标记，这次正增量不结算。</li>
 * </ul>
 *
 * <p>修饰符被移除后 tick 回调自然不再发生（{@code removeModifier} 不发事件，所以不能靠事件清理）。
 */
public final class FortuneHandler {

    private static final float RATE = 0.15F;

    /** 正增量到达前多久内的 skip 标记有效（tick）。 */
    private static final long SKIP_WINDOW_TICKS = 4L;

    private static final Map<UUID, Integer> LAST_BALANCE = new HashMap<>();
    /** uuid → 该 gameTime 之前到达的正增量不结算（存折取出）。 */
    private static final Map<UUID, Long> SKIP_UNTIL = new HashMap<>();

    private FortuneHandler() {}

    public static void register() {
        CowboyModifiers.FORTUNE.setServerGameTickEvent(FortuneHandler::tick);
        ResetPlayerEvent.EVENT.register(player -> {
            LAST_BALANCE.remove(player.getUUID());
            SKIP_UNTIL.remove(player.getUUID());
        });
    }

    /** 存折取出自己以前的钱：下一次正增量不结算。 */
    public static void skipNextGain(ServerPlayer player) {
        if (player == null || player.level() == null) return;
        SKIP_UNTIL.put(player.getUUID(), player.level().getGameTime() + SKIP_WINDOW_TICKS);
    }

    /** 每局开始/结束时由 {@link ModifierLifecycle} 调用。 */
    public static void clearAll() {
        LAST_BALANCE.clear();
        SKIP_UNTIL.clear();
    }

    private static void tick(ServerPlayer player) {
        SREPlayerShopComponent shop = SREPlayerShopComponent.KEY.get(player);
        if (shop == null) return;

        UUID id = player.getUUID();
        int current = shop.balance;
        Integer previous = LAST_BALANCE.put(id, current);
        if (previous == null) return;               // 首次观察：只记基线
        if (current <= previous) return;            // 消费/被扣/不变

        SREGameWorldComponent gameWorld = SREGameWorldComponent.KEY.get(player.level());
        if (gameWorld == null || !gameWorld.isRunning()) return;

        Long skipUntil = SKIP_UNTIL.remove(id);
        if (skipUntil != null && player.level().getGameTime() <= skipUntil) return; // 取自己的存款，不算获得

        int bonus = Math.round((current - previous) * RATE);
        if (bonus <= 0) return;

        shop.addToBalance(bonus);
        LAST_BALANCE.put(id, current + bonus);
    }
}
