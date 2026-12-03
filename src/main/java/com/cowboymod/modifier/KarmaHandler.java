package com.cowboymod.modifier;

import io.wifi.starrailexpress.content.entity.PlayerBodyEntity;
import io.wifi.starrailexpress.event.OnDeathWithBody;
import io.wifi.starrailexpress.event.OnPlayerDeath;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.agmas.harpymodloader.events.ResetPlayerEvent;

/**
 * 因果：持有者死后，他杀死的所有玩家的尸体死因改成与他一致。
 *
 * <p><b>只用 {@code OnDeathWithBody} 记录</b>：它在 {@code GameMode.killPlayer} 里
 * 只在"真的死了 + 真的刷了尸体"之后触发（同时给出 killer、deathReason、body），
 * 一次建两张表。不能用 {@code OnPlayerKilledPlayer}——它在 {@code role.allowDeath} /
 * {@code AllowPlayerDeath*} 之前触发，被免死拦下的击杀也会被记进来。
 *
 * <p>尸体死因字符串口径与上游 {@code GameUtils.spawnBodyEntity} 一致：
 * {@code deathReason.toString()}（如 {@code starrailexpress:knife}）。
 *
 * <p>只改尸体（尸体检查/死亡方式文字），已经发出的聊天播报与回放不追溯。
 */
public final class KarmaHandler {

    /** killer → 他杀死的玩家（保序，便于日志排查） */
    private static final Map<UUID, Set<UUID>> KILLED_BY = new HashMap<>();
    /** victim → 尸体实体（用前检查 isRemoved） */
    private static final Map<UUID, PlayerBodyEntity> BODIES = new HashMap<>();

    private KarmaHandler() {}

    public static void register() {
        OnDeathWithBody.EVENT.register(KarmaHandler::onDeathWithBody);
        OnPlayerDeath.EVENT.register(KarmaHandler::onPlayerDeath);
        ResetPlayerEvent.EVENT.register(player -> clearPlayer(player.getUUID()));
    }

    /** 每局开始/结束时由 {@link ModifierLifecycle} 调用。 */
    public static void clearAll() {
        KILLED_BY.clear();
        BODIES.clear();
    }

    private static void clearPlayer(UUID uuid) {
        KILLED_BY.remove(uuid);
        BODIES.remove(uuid);
    }

    private static void onDeathWithBody(Player victim, Player killer, ResourceLocation deathReason,
                                        PlayerBodyEntity body) {
        if (!(victim instanceof ServerPlayer serverVictim)) return;
        if (body != null) {
            BODIES.put(serverVictim.getUUID(), body);
        }
        if (killer != null && killer != victim) {
            KILLED_BY.computeIfAbsent(killer.getUUID(), key -> new LinkedHashSet<>())
                    .add(serverVictim.getUUID());
        }
    }

    private static void onPlayerDeath(Player player, ResourceLocation deathReason) {
        if (!(player instanceof ServerPlayer serverPlayer)) return;
        if (!ModifierUtil.has(serverPlayer, CowboyModifiers.KARMA)) return;

        Set<UUID> victims = KILLED_BY.get(serverPlayer.getUUID());
        if (victims == null || victims.isEmpty()) return;

        String reason = deathReason == null ? "" : deathReason.toString();
        for (UUID victimId : victims) {
            PlayerBodyEntity body = BODIES.get(victimId);
            if (body == null || body.isRemoved()) continue;
            body.getComponent().setDeathReason(reason, true);
        }
    }
}
