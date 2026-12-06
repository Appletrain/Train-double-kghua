package com.cowboymod.warden;

import com.cowboymod.warden.network.WardenAnimPayload;
import com.cowboymod.warden.particle.WardenParticles;
import com.cowboymod.warden.network.WardenArmAttackPayload;
import com.cowboymod.warden.network.WardenSoundPayload;
import com.cowboymod.warden.network.WardenVeilPayload;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.event.OnGameEnd;
import io.wifi.starrailexpress.event.OnGameStarted;
import io.wifi.starrailexpress.event.OnGameTrueStarted;
import io.wifi.starrailexpress.event.OnPlayerDeath;
import io.wifi.starrailexpress.event.OnPlayerKilledPlayer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import org.agmas.harpymodloader.config.HarpyModLoaderConfig;
import org.agmas.harpymodloader.events.GameInitializeEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 监守者服务端入口：在 CowboyMod.onInitialize() 里调用一次。
 *
 * tick 顺序固定（方案 §7.1）：
 *   1) WardenSoundLedger.tick  —— 记录本 tick 声音
 *   2) WardenServerTick.tick   —— 愤怒/档位/技能1/尖啸体/波纹下发
 *   3) WardenDarknessService.tick —— 深暗之域交替/共鸣黑暗/还原头盔
 */
public final class WardenServerInit {
    private static final Logger LOGGER = LoggerFactory.getLogger("western_cowboy/warden");
    private static final String WARDEN_ROLE_ID = "western_cowboy:warden";

    private WardenServerInit() {}

    public static void register() {
        // 每局初始化时（角色池创建之前）清掉监守者的自定义权重，
        // 保证它和普通杀手一样是 1.0。详见 enforceEqualKillerWeight()。
        GameInitializeEvent.EVENT.register((level, gameWorldComponent, players) -> enforceEqualKillerWeight());

        WardenItems.register();
        WardenSkills.register();
        WardenParticles.register();

        PayloadTypeRegistry.playS2C().register(WardenSoundPayload.TYPE, WardenSoundPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(WardenAnimPayload.TYPE, WardenAnimPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(WardenVeilPayload.TYPE, WardenVeilPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(WardenArmAttackPayload.TYPE, WardenArmAttackPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(WardenArmAttackPayload.TYPE, (payload, context) ->
                context.server().execute(() -> WardenArmAttackHandler.handle(context.player(), payload)));

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getPlayerList().getPlayers().isEmpty()) {
                WardenSoundLedger.clear();
                WardenRippleService.clear();
                com.cowboymod.warden.voice.WardenVoiceState.clear();
                // 空场静默清零：防止 active 残留导致下一局 600 档不广播音乐
                WardenMusicService.reset();
                return;
            }
            WardenSoundLedger.tick(server);
            WardenServerTick.tick(server);
            WardenDarknessService.tick(server);
        });

        // 受伤 = 声音来源（方案 §7.2）
        // 3.4.36：监守者的攻击真正落到玩家身上（普通伤害路径）也算「击中」→ 扣 75 愤怒，
        // 不必等击杀；空挥/被完全挡掉不会触发这里。
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamage, damageTaken, blocked) -> {
            if (entity instanceof Player player) WardenSoundLedger.mark(player);
            if (entity instanceof ServerPlayer victim
                    && source.getEntity() instanceof ServerPlayer attacker) {
                WardenHitAngerService.onHit(attacker, victim);
            }
        });

        // 死亡结算（3.4.26）：SRE 的死亡是「切成旁观者 + 发 PlayerDeathPayload」，
        // 不走原版 die()，所以 ServerLivingEntityEvents.AFTER_DEATH 在 SRE 对局里
        // 永远不会触发——监守者击杀 -75 以前挂在那里，实际从未生效。
        // 改挂 SRE 自己的死亡事件（在 SRERole/AllowPlayerDeath 全部死亡门通过后才发）。
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer dead && WardenRuntime.isWarden(dead)) {
                WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(dead);
                if (comp != null) WardenRuntime.cleanup(dead, comp);
            }
        });

        // 监守者死亡 → 立即移除尖啸体并清零（用户 2026-10-18 口径，方案 §0.1-8）。
        OnPlayerDeath.EVENT.register((victim, deathReason) -> {
            if (!(victim instanceof ServerPlayer dead)) return;
            if (!WardenRuntime.isWarden(dead)) return;
            WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(dead);
            if (comp != null) WardenRuntime.cleanup(dead, comp);
        });

        // 3.4.36：监守者愤怒 ≥600 时「击中玩家」就扣 75（不论是否击杀）。
        // 枪械/刀具/手臂即死不经过原版 hurt，OnPlayerKilledPlayer 是唯一可靠的命中信号；
        // 它在 SRE 死亡门之前发出，被角色规则否决的击杀同样算命中。
        // 与 AFTER_DAMAGE 路径同一 tick 的重复信号由 WardenHitAngerService 去重。
        OnPlayerKilledPlayer.EVENT.register((victim, killer, reason) ->
                WardenHitAngerService.onHit(killer, victim));

        // 使用物品 = 声音来源（方案 §7.2）
        UseItemCallback.EVENT.register((player, level, hand) -> {
            WardenSoundLedger.mark(player);
            return InteractionResultHolder.pass(player.getItemInHand(hand));
        });
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            WardenSoundLedger.mark(player);
            return net.minecraft.world.InteractionResult.PASS;
        });

        WardenInvincibilityHandler.register();

        // 开局：捕获本局总人数 N（固定值，含监守者本人）
        OnGameStarted.EVENT.register(WardenServerInit::applyRoster);
        OnGameTrueStarted.EVENT.register(WardenServerInit::applyRoster);

        // 回合结束：清尖啸体/黑暗/共鸣
        OnGameEnd.EVENT.register((level, gameWorld) -> {
            MinecraftServer server = level.getServer();
            WardenRuntime.cleanupAll(server);
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            WardenRuntime.cleanupAll(server);
            WardenSoundLedger.clear();
        });

        // 中途加入：补发当前专属音乐状态（愤怒 ≥600 期间）；
        // 3.4.46：顺手清掉旧版本残留的「深暗之幕」头盔物品（改为纯客户端全黑状态）。
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            WardenMusicService.syncTo(handler.getPlayer());
            WardenDarknessService.sweepLegacyVeil(handler.getPlayer());
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayer player = handler.getPlayer();
            if (player == null) return;
            WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
            if (comp != null) WardenRuntime.cleanup(player, comp);
            WardenDarknessService.clearFor(player);
            WardenSoundLedger.clearPlayer(player.getUUID());
            WardenRippleService.clearTarget(player.getUUID());
            WardenInvincibilityHandler.clearPlayer(player.getUUID());
            WardenHitAngerService.clear(player.getUUID());
        });
    }

    /**
     * 监守者的刷新概率必须和其他杀手一致（用户 2026-11-02 口径）。
     *
     * Harpymodloader 的 roleWeights 缺省 = 1.0；一旦服务器配置里给
     * western_cowboy:warden 单独写了 0.1 之类的值，它就会比普通杀手稀有 10 倍。
     * 这里在每局初始化、角色池创建之前删掉该键（只动监守者自己），
     * 使任何服务器都不需要手改 harpymodloader.json。
     *
     * 注意：角色「刷不刷」的人数门槛不在这里，由 WardenRoleExtension 锁定为
     * 24 人下限 + 不设上限 + 不掷概率骰（canSetSpawnInfoInConfig=false，
     * 因此 spawninfo 配置里的旧条目会被忽略）。
     */
    private static void enforceEqualKillerWeight() {
        try {
            HarpyModLoaderConfig config = HarpyModLoaderConfig.HANDLER.instance();
            if (config == null || config.roleWeights == null) return;
            Float removed = config.roleWeights.remove(WARDEN_ROLE_ID);
            if (removed != null && removed.floatValue() != 1.0F) {
                LOGGER.info("Warden sample weight forced to 1.0 (removed custom weight {})", removed);
            }
        } catch (Throwable t) {
            LOGGER.warn("Failed to sanitize warden role weight", t);
        }
    }

    private static void applyRoster(ServerLevel level) {
        SREGameWorldComponent game = SREGameWorldComponent.KEY.maybeGet(level).orElse(null);
        int starting = game == null ? 0 : game.getStartingPlayerCount();
        int roster = starting > 0 ? starting : level.players().size();
        if (roster <= 0) return;
        for (ServerPlayer player : level.players()) {
            if (!WardenRuntime.isWarden(player)) continue;
            WardenPlayerComponent.get(player).setRosterSize(roster);
        }
    }
}
