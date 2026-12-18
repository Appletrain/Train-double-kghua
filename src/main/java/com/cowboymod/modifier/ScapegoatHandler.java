package com.cowboymod.modifier;

import io.wifi.starrailexpress.contract.match.PlayerParticipation;
import com.cowboymod.CowboyLog;
import io.wifi.starrailexpress.event.OnKillPlayerTriggered;
import io.wifi.starrailexpress.event.OnPlayerDeath;
import io.wifi.starrailexpress.event.OnPlayerDeathWithKiller;
import io.wifi.starrailexpress.game.GameUtils;
import io.wifi.starrailexpress.util.TrueFalseResult;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 替罪：每当有玩家被他杀时，持有替罪且存活的玩家独立掷骰；
 * 仅在替罪者实际承受替代死亡并确认死亡后，才取消原目标的死亡。
 */
public final class ScapegoatHandler {

    private static final ThreadLocal<Boolean> RESOLVING = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<UUID> PENDING_SCAPEGOAT_UUID = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> PENDING_SCAPEGOAT_DIED = new ThreadLocal<>();

    private ScapegoatHandler() {}

    public static void register() {
        OnKillPlayerTriggered.EVENT.register(ScapegoatHandler::onKillPlayerTriggered);
        OnPlayerDeath.EVENT.register((player, deathReason) -> markReplacementDied(player));
        OnPlayerDeathWithKiller.EVENT.register((victim, killer, deathReason) -> markReplacementDied(victim));
    }

    private static void markReplacementDied(@Nullable Player player) {
        UUID pending = PENDING_SCAPEGOAT_UUID.get();
        if (pending != null && player != null && pending.equals(player.getUUID())) {
            PENDING_SCAPEGOAT_DIED.set(Boolean.TRUE);
        }
    }

    public static boolean resolveReplacementDied(boolean deathEventObserved, boolean playerDeadOrSpectator) {
        return deathEventObserved || playerDeadOrSpectator;
    }

    public static boolean shouldCancelOriginalDeath(boolean replacementDied) {
        return replacementDied;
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
            if (!PlayerParticipation.isActive(candidate)) continue;
            if (ThreadLocalRandom.current().nextDouble() < CowboyModifiers.SCAPEGOAT_RATE) {
                hits.add(candidate);
            }
        }
        if (hits.isEmpty()) return TrueFalseResult.PASS;

        ServerPlayer scapegoat = hits.size() == 1
                ? hits.get(0)
                : hits.get(ThreadLocalRandom.current().nextInt(hits.size()));

        boolean prevResolving = RESOLVING.get();
        UUID prevPending = PENDING_SCAPEGOAT_UUID.get();
        Boolean prevDied = PENDING_SCAPEGOAT_DIED.get();

        RESOLVING.set(Boolean.TRUE);
        PENDING_SCAPEGOAT_UUID.set(scapegoat.getUUID());
        PENDING_SCAPEGOAT_DIED.set(Boolean.FALSE);
        boolean replacementDied;
        try {
            // 同死因、同凶手、非强制：走完整死亡管线
            GameUtils.killPlayer(scapegoat, spawnBody, serverKiller, deathReason, false);
            boolean eventObserved = Boolean.TRUE.equals(PENDING_SCAPEGOAT_DIED.get());
            boolean stateObserved = !scapegoat.isAlive() || scapegoat.isSpectator();
            replacementDied = resolveReplacementDied(eventObserved, stateObserved);
        } finally {
            RESOLVING.set(prevResolving);
            if (prevPending != null) {
                PENDING_SCAPEGOAT_UUID.set(prevPending);
            } else {
                PENDING_SCAPEGOAT_UUID.remove();
            }
            if (prevDied != null) {
                PENDING_SCAPEGOAT_DIED.set(prevDied);
            } else {
                PENDING_SCAPEGOAT_DIED.remove();
            }
        }

        if (shouldCancelOriginalDeath(replacementDied)) {
            ModifierUtil.actionBar(scapegoat, "§d你替他人承受了死亡");
            return TrueFalseResult.FALSE;
        }
        CowboyLog.LOGGER.debug(
            "Scapegoat replacement death for {} was blocked; original death proceeds",
            scapegoat.getGameProfile().getName());
        return TrueFalseResult.PASS;
    }
}
