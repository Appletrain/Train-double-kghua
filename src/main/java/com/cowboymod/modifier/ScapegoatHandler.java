package com.cowboymod.modifier;

import io.wifi.starrailexpress.event.OnKillPlayerTriggered;
import io.wifi.starrailexpress.game.GameUtils;
import io.wifi.starrailexpress.util.TrueFalseResult;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

/**
 * 替罪：每当有玩家被<b>他杀</b>时，每个持有替罪的玩家独立掷 1%，命中则代替他去死。
 *
 * <p>挂在 {@code OnKillPlayerTriggered}——{@code GameMode.killPlayer} 的最早总闸门，
 * 返回 {@code FALSE} 可整条取消这次死亡（{@code forceDeath=true } 时上游会忽略返回值，
 * 所以这里也直接放行）。不用 {@code AllowPlayerDeath*}：那组事件在 4.3.0 里返回 false
 * 并不一定置 {@code canDeath=false}，不可靠。
 *
 * <p>口径（用户确认）：
 * <ul>
 *   <li>只有 {@code killer != null && killer != victim}（摔死/环境/自爆不触发）；</li>
 *   <li>同一名死者最多一个人替罪——多人同时中骰时随机挑一个；</li>
 *   <li>不替自己、不替凶手；</li>
 *   <li>替罪者走完整死亡管线（同样的 deathReason、同样的 killer），
 *       所以它自己的爆闪/招灾/因果照常触发，凶手也照常拿击杀奖励。</li>
 * </ul>
 *
 * <p>递归保护：替罪者死亡会再次进入本事件，{@link #RESOLVING} 期间直接 PASS，不连锁。
 */
public final class ScapegoatHandler {

    private static final ThreadLocal<Boolean> RESOLVING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private ScapegoatHandler() {}

    public static void register() {
        OnKillPlayerTriggered.EVENT.register(ScapegoatHandler::onKillPlayerTriggered);
    }

    private static TrueFalseResult onKillPlayerTriggered(Player victim, boolean spawnBody,
                                                         @Nullable Player killer,
                                                         ResourceLocation deathReason, boolean forceDeath) {
        if (forceDeath) return TrueFalseResult.PASS;
        if (RESOLVING.get()) return TrueFalseResult.PASS;
        if (!(victim instanceof ServerPlayer serverVictim)) return TrueFalseResult.PASS;
        if (!(killer instanceof ServerPlayer serverKiller)) return TrueFalseResult.PASS;
        if (serverKiller == serverVictim) return TrueFalseResult.PASS;

        ServerLevel level = serverVictim.serverLevel();
        List<ServerPlayer> hits = new ArrayList<>(2);
        for (ServerPlayer candidate : level.players()) {
            if (candidate == serverVictim || candidate == serverKiller) continue;
            if (!ModifierUtil.has(candidate, CowboyModifiers.SCAPEGOAT)) continue;
            if (!GameUtils.isPlayerAliveAndSurvival(candidate)) continue;
            if (ThreadLocalRandom.current().nextDouble() < CowboyModifiers.SCAPEGOAT_RATE) {
                hits.add(candidate);
            }
        }
        if (hits.isEmpty()) return TrueFalseResult.PASS;

        ServerPlayer scapegoat = hits.size() == 1
                ? hits.get(0)
                : hits.get(ThreadLocalRandom.current().nextInt(hits.size()));

        ModifierUtil.actionBar(scapegoat, "§d你替他人承受了死亡");

        RESOLVING.set(Boolean.TRUE);
        try {
            // 同死因、同凶手、非强制：走完整死亡管线
            GameUtils.killPlayer(scapegoat, spawnBody, serverKiller, deathReason, false);
        } finally {
            RESOLVING.set(Boolean.FALSE);
        }
        // 取消原死亡
        return TrueFalseResult.FALSE;
    }
}
