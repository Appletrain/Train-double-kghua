package com.cowboymod;

import com.cowboymod.DuelRecoveryStore.RecoveryEntry;
import com.cowboymod.duel.DuelExamTracker;
import com.cowboymod.entity.CowboyPuppetEntity;
import com.cowboymod.network.CowboyDuelSyncS2C;
import com.cowboymod.warden.WardenDarknessService;
import com.cowboymod.warden.WardenRuntime;
import io.wifi.starrailexpress.cca.ParticipationComponent;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.content.entity.PlayerBodyEntity;
import net.minecraft.network.chat.Component;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.storage.LevelResource;
import java.nio.file.Path;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.agmas.harpymodloader.component.WorldModifierComponent;
import org.agmas.harpymodloader.modifiers.SREModifier;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class WesternCowboyComponent {
    private static final Map<UUID, WesternCowboyComponent> STORE = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> SHIELD_MAP = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> PENDING_VOODOO = new ConcurrentHashMap<>();
    private static final Map<UUID, ResourceLocation> PENDING_VOODOO_REASON = new ConcurrentHashMap<>();
    /** 本 tick 内刚走「真实死亡」的决斗参与者，护盾不得再拦这次死亡。 */
    private static final Set<UUID> EXTERNAL_DEATH_TICK = ConcurrentHashMap.newKeySet();
    /** 赌徒被动可能取消死亡：先冻结快照，等 SRE 的赌徒结算返回后再决定恢复/删除。 */
    private static final Set<UUID> GAMBLER_DEATH_PENDING = ConcurrentHashMap.newKeySet();
    /** 决斗正常分出胜负的败者死亡理由（显示为决斗失败，实际仍走巫毒击杀）。 */
    public static final ResourceLocation DUEL_LOSS_REASON =
            ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "duel_loss");
    /** 离开决斗场/掉线超时的败者死亡理由（显示为违背决斗意志，实际仍走巫毒击杀）。 */
    public static final ResourceLocation DUEL_DESERT_REASON =
            ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "duel_desert");
    private static final Map<UUID, ResourceKey<Level>> PLAYER_WORLDS = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, String> MATCHES = new HashMap<>();
    private static final String RECEIPT_PREFIX = "western_cowboy.duel:";

    // Keep existing network ordinals stable.
    public enum DuelState { IDLE, COUNTDOWN, FIGHTING, ENDING, PREPARING }

    private static int cooldownTicks() { return Math.max(1, CowboyConfig.duelCooldownSeconds) * 20; }
    private static int countdownTicksConfig() { return Math.max(1, CowboyConfig.countdownSeconds) * 20; }
    private static int duelDurationTicksConfig() { return Math.max(5, CowboyConfig.duelDurationSeconds) * 20; }
    private static double maxTargetDistanceConfig() { return Math.max(1.0D, CowboyConfig.maxTargetDistance); }

    private static volatile net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> spellbreakStanceCache;

    private static net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> spellbreakStance() {
        var holder = spellbreakStanceCache;
        if (holder == null) {
            holder = net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.getHolderOrThrow(
                net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.MOB_EFFECT,
                    ResourceLocation.fromNamespaceAndPath("western_cowboy", "spellbreak_stance")));
            spellbreakStanceCache = holder;
        }
        return holder;
    }

    public static WesternCowboyComponent get(Player p) {
        if (!(p instanceof ServerPlayer sp)) {
            return null;
        }
        return STORE.computeIfAbsent(sp.getUUID(), u -> new WesternCowboyComponent(u));
    }

    public static WesternCowboyComponent getExisting(UUID uuid) {
        return uuid == null ? null : STORE.get(uuid);
    }

    public static List<WesternCowboyComponent> getAllActive() {
        return new ArrayList<>(STORE.values());
    }

    public static void resetAll() {
        STORE.clear();
        SHIELD_MAP.clear();
        PENDING_VOODOO.clear();
        PENDING_VOODOO_REASON.clear();
        EXTERNAL_DEATH_TICK.clear();
        GAMBLER_DEATH_PENDING.clear();
        PLAYER_WORLDS.clear();
        MATCHES.clear();
        DuelExamTracker.clear();
    }

    public static boolean isDuelActive(UUID uuid) {
        if (uuid == null) return false;
        for (WesternCowboyComponent comp : getAllActive()) {
            DuelState state = comp.duelState;
            if (state == DuelState.IDLE) continue;
            if (uuid.equals(comp.cowboyUuid) || uuid.equals(comp.duelTargetUuid)) return true;
        }
        return false;
    }

    /** 找到该玩家当前正在 FIGHTING、尚未结算的决斗会话。 */
    public static WesternCowboyComponent findFightingDuel(ServerPlayer player) {
        if (player == null || player.getServer() == null) return null;
        UUID id = player.getUUID();
        for (WesternCowboyComponent comp : getAllActive()) {
            if (comp.duelState != DuelState.FIGHTING || comp.duelResolved) continue;
            if (id.equals(comp.cowboyUuid) || id.equals(comp.duelTargetUuid)) return comp;
        }
        return null;
    }

    public static void markExternalDeathThisTick(UUID uuid) {
        if (uuid != null) EXTERNAL_DEATH_TICK.add(uuid);
    }

    public static boolean isExternalDeathThisTick(UUID uuid) {
        return uuid != null && EXTERNAL_DEATH_TICK.contains(uuid);
    }

    /**
     * 赌徒在决斗中死亡：在 SRE 的 {@code GamblerHandler.onGamblerDeath} 之前结算决斗，
     * 让另一名参与者直接获胜；赌徒自身的「可能取消死亡并换身份」逻辑照常执行。
     */
    public static void onGamblerDuelDeath(ServerPlayer victim, ResourceLocation cause) {
        // 掉线不是「死亡」：必须留给决斗 tick 的 2s 宽限 + 登录恢复，不能在这里删快照。
        if (cause != null && "disconnected".equals(cause.getPath())) return;
        WesternCowboyComponent comp = findFightingDuel(victim);
        if (comp == null) return;
        GAMBLER_DEATH_PENDING.add(victim.getUUID());
        comp.onDuelExternalDeath(victim, true);
    }

    /**
     * SRE 赌徒死亡结算返回后：死亡被取消则恢复决斗前快照；真正死亡则删除快照。
     */
    public static void finishGamblerDuelDeath(ServerPlayer victim, boolean died) {
        if (victim == null || !GAMBLER_DEATH_PENDING.remove(victim.getUUID())) return;
        if (died) {
            DuelRecoveryStore.remove(victim.getUUID());
        } else {
            recoverPlayer(victim);
        }
    }

    public static int getShieldLayers(UUID uuid) {
        return uuid == null ? 0 : SHIELD_MAP.getOrDefault(uuid, 0);
    }

    public static boolean consumeShield(UUID uuid) {
        if (uuid == null) return false;
        Integer prev = SHIELD_MAP.get(uuid);
        if (prev == null || prev <= 0) return false;
        if (prev == 1) SHIELD_MAP.remove(uuid);
        else SHIELD_MAP.put(uuid, prev - 1);
        return true;
    }

    /** 检查玩家是否处于安全时间（安全时间内不能购买物品，也不能开启决斗） */
    @SuppressWarnings("unchecked")
    public static boolean isSafeTime(ServerPlayer sp) {
        if (sp == null) return false;
        try {
            Class<?> modEffects = Class.forName("org.agmas.noellesroles.init.ModEffects");
            Object safeTime = modEffects.getField("SAFE_TIME").get(null);
            if (safeTime == null) return false;
            return sp.hasEffect((net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>) safeTime);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 服务端发起决斗唯一入口：在创建 STORE 记录前先校验角色、对局与参与资格。
     */
    public static String tryStartDuelFor(ServerPlayer sp, UUID targetUuid) {
        if (sp == null || targetUuid == null || sp.getServer() == null) {
            return "error.ineligible";
        }
        ServerLevel w = sp.serverLevel();
        SREGameWorldComponent game = SREGameWorldComponent.KEY.get(w);
        ParticipationComponent participation = ParticipationComponent.KEY.get(w);
        if (game.getGameStatus() != SREGameWorldComponent.GameStatus.ACTIVE
                || game.getRole(sp) != CowboyMod.WESTERN_COWBOY
                || !participation.isParticipating(sp) || !sp.isAlive() || sp.isSpectator() || sp.isCreative()) {
            return "error.ineligible";
        }
        WesternCowboyComponent comp = STORE.computeIfAbsent(sp.getUUID(), u -> new WesternCowboyComponent(u));
        return comp.tryStartDuel(sp, targetUuid);
    }

    /** 检查两名玩家是否正处于同一场尚未结算的 FIGHTING 状态决斗中。 */
    public static boolean isDuelPairFighting(ServerPlayer a, ServerPlayer b) {
        if (a == null || b == null) return false;
        UUID aId = a.getUUID();
        UUID bId = b.getUUID();
        for (var comp : getAllActive()) {
            if (comp.duelState != DuelState.FIGHTING || comp.duelResolved) continue;
            UUID cowUuid = comp.cowboyUuid;
            UUID tgtUuid = comp.duelTargetUuid;
            if (tgtUuid == null) continue;
            if ((cowUuid.equals(aId) && tgtUuid.equals(bId))
                    || (tgtUuid.equals(aId) && cowUuid.equals(bId))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 仿照傀儡师：枪/刀命中瞬间直接结束决斗。
     * 如果 shooter 和 victim 是同一组牛仔决斗的双方，则取消这次攻击并把 victim 视为被击中者。
     */
    public static boolean onDuelHit(ServerPlayer shooter, ServerPlayer victim) {
        if (shooter == null || victim == null) return false;
        if (!shooter.isAlive() || shooter.isSpectator() || !victim.isAlive() || victim.isSpectator()) return false;
        if (shooter.serverLevel() != victim.serverLevel()) return false;
        for (var comp : getAllActive()) {
            if (comp.duelState != DuelState.FIGHTING || comp.duelResolved) continue;
            UUID cowUuid = comp.cowboyUuid;
            UUID tgtUuid = comp.duelTargetUuid;
            boolean shooterIsCowboy = cowUuid.equals(shooter.getUUID());
            boolean shooterIsTarget = tgtUuid != null && tgtUuid.equals(shooter.getUUID());
            boolean victimIsCowboy = cowUuid.equals(victim.getUUID());
            boolean victimIsTarget = tgtUuid != null && tgtUuid.equals(victim.getUUID());
            if ((shooterIsCowboy && victimIsTarget) || (shooterIsTarget && victimIsCowboy)) {
                if (!comp.isInArenaBounds(shooter) || !comp.isInArenaBounds(victim)) return false;
                CowboyLog.LOGGER.info("Duel hit intercepted: shooter={}, victim={}",
                        shooter.getName().getString(), victim.getName().getString());
                comp.onDuelDeath(victim, shooter);
                return true;
            }
        }
        return false;
    }

    /**
     * 服务端统一 tick（挂在 END_SERVER_TICK）：即使牛仔断线或中途换出牛仔角色，
     * 正在进行的决斗仍能持续推进并正常结算/恢复，不会卡死。
     */
    public static void tickServer(MinecraftServer server) {
        if (server == null) return;
        EXTERNAL_DEATH_TICK.clear();

        // Delayed gameplay is valid only for the original, still-active round.
        for (UUID victimId : new ArrayList<>(PENDING_VOODOO.keySet())) {
            int next = PENDING_VOODOO.get(victimId) - 1;
            if (next > 0) {
                PENDING_VOODOO.put(victimId, next);
                // 失败方回到原位后的延迟死亡窗口内同样保持破法（禁背包/禁技能），不能操作。
                try {
                    RecoveryEntry pendingEntry = DuelRecoveryStore.get(victimId);
                    if (pendingEntry != null && sameActiveMatch(server, pendingEntry)) {
                        ServerPlayer pending = server.getPlayerList().getPlayer(victimId);
                        if (pending != null && pending.isAlive() && !pending.isSpectator()) {
                            applyDuelEffects(pending);
                        }
                    }
                } catch (Exception ex) {
                    if (next % 20 == 0) CowboyLog.LOGGER.error("Delayed duel loss effect refresh failed for {}", victimId, ex);
                }
                continue;
            }
            PENDING_VOODOO.remove(victimId);
            ResourceLocation voodooReason = PENDING_VOODOO_REASON.remove(victimId);
            try {
                RecoveryEntry e = DuelRecoveryStore.get(victimId);
                if (e == null || !sameActiveMatch(server, e)) continue;
                ServerPlayer victim = server.getPlayerList().getPlayer(victimId);
                if (victim == null) continue; // Journal retains the pending loss for login.
                if (victim.isAlive() && !victim.isSpectator()) {
                    // 决斗败者的巫毒处决不能被自己的决斗护盾抵消（否则会双方都不死）。
                    markExternalDeathThisTick(victimId);
                    killByVoodoo(victim, voodooReason);
                }
                if (!victim.isAlive() || victim.isSpectator()) {
                    if (e.phase == DuelRecoveryStore.Phase.RESTORED) {
                        DuelRecoveryStore.remove(victimId);
                    } else {
                        e.pendingVoodooDeath = false;
                        DuelRecoveryStore.put(e);
                    }
                } else {
                    CowboyLog.LOGGER.warn("Duel loss not observed for {}; keeping recovery record", victimId);
                }
            } catch (Exception ex) {
                CowboyLog.LOGGER.error("Failed finishing delayed duel loss for {}", victimId, ex);
            }
        }

        for (WesternCowboyComponent comp : getAllActive()) {
            try { comp.serverTickSession(server); }
            catch (Exception ex) {
                CowboyLog.LOGGER.error("Duel tick failed; rolling back {}", comp.cowboyUuid, ex);
                comp.forceEndDuel(server, false, true);
            }
        }
        if (server.getTickCount() % 20 == 0) {
            try {
                for (UUID uuid : DuelRecoveryStore.pendingPlayers()) {
                    if (!isDuelActive(uuid)) {
                        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
                        if (player != null) recoverPlayer(player);
                    }
                }
            } catch (Exception ex) {
                if (server.getTickCount() % 200 == 0) CowboyLog.LOGGER.error("Duel recovery tick blocked", ex);
            }
        }
    }

    public static void onPlayerJoin(ServerPlayer player) {
        if (player == null || player.getServer() == null) return;
        DuelRecoveryStore.participantReloaded(player.getUUID());
        // A reconnect ends the live duel before applying its journal, never restore under a running tick.
        for (WesternCowboyComponent comp : getAllActive()) {
            if (comp.isDuelParticipant(player.getUUID()) && comp.duelState != DuelState.IDLE) {
                comp.forceEndDuel(player.getServer(), false, true);
            }
        }
        recoverPlayer(player);
        try {
            RecoveryEntry entry = DuelRecoveryStore.get(player.getUUID());
            if (entry != null && entry.phase == DuelRecoveryStore.Phase.NEEDS_RECONCILIATION) {
                CowboyLog.LOGGER.error("Duel recovery requires manual reconciliation: player={}, duel={}, reason={}",
                        player.getUUID(), entry.duelId, entry.problem);
                player.sendSystemMessage(Component.literal("§c决斗恢复记录需要管理员核对，未覆盖当前背包。"), false);
            }
        } catch (Exception ex) { CowboyLog.LOGGER.error("Cannot inspect recovery on login", ex); }
        syncPlayer(player.getServer(), player.getUUID());
    }

    /** 中止当前所有仍在场地中的决斗（愚者会议前 / 难民复活前等服务端公共时点调用）。 */
    public static void cancelAllArenaDuels() {
        for (WesternCowboyComponent comp : getAllActive()) {
            try {
                if (comp.isInArena()) comp.cancelDuelForRefugee();
            } catch (Exception ex) {
                CowboyLog.LOGGER.warn("cancelAllArenaDuels error", ex);
            }
        }
    }

    /**
     * 难民复活（RefugeeComponent#SavePlayersStats，首次复活前）前置检查：
     * 原实现挂在 SavePlayersStats HEAD 取消所有决斗；改用服务端 tick 开头读取公开的
     * pendingRevivals 状态，在本次 tick 即将执行首次复活前完成同样的清理。
     */
    public static void beforeServerTick(MinecraftServer server) {
        if (server == null) return;
        for (ServerLevel level : server.getAllLevels()) {
            try {
                var refugee = pro.fazeclan.river.stupid_express.modifier.refugee.cca.RefugeeComponent.KEY
                        .getNullable(level);
                if (refugee == null || refugee.isAnyRevivals) continue;
                var gameTime = io.wifi.starrailexpress.cca.SREGameTimeComponent.KEY.getNullable(level);
                if (gameTime != null && gameTime.timeFrozen) continue;
                long now = level.getGameTime();
                boolean revivalDue = false;
                for (var data : refugee.getPendingRevivals()) {
                    if (!data.isRevive() && now + 1L >= data.getRevivalTime()) {
                        revivalDue = true;
                        break;
                    }
                }
                if (revivalDue) cancelAllArenaDuels();
            } catch (Throwable t) {
                CowboyLog.LOGGER.error("Refugee duel guard failed", t);
            }
        }
    }

    private static boolean sameActiveMatch(MinecraftServer server, RecoveryEntry entry) {
        ServerLevel original = server.getLevel(entry.dimensionKey());
        return !entry.matchEnded && entry.matchId != null
                && entry.matchId.equals(MATCHES.get(entry.dimensionKey())) && original != null
                && SREGameWorldComponent.KEY.get(original).getGameStatus() == SREGameWorldComponent.GameStatus.ACTIVE;
    }

    private static void recoverPlayer(ServerPlayer player) {
        try {
            RecoveryEntry entry = DuelRecoveryStore.get(player.getUUID());
            if (entry == null) return;
            if (entry.phase == DuelRecoveryStore.Phase.NEEDS_RECONCILIATION) return;
            boolean sameMatch = sameActiveMatch(player.getServer(), entry);
            DuelRecoveryStore.recover(player.getUUID(), new PlayerRecoveryActions(player), sameMatch);
        } catch (Exception ex) {
            CowboyLog.LOGGER.error("Duel recovery failed for {}; snapshot retained for retry/reconciliation",
                    player.getUUID(), ex);
        }
    }

    /** New-round boundary: invalidate old gameplay before restoring assets. */
    public static void onMatchStarted(ServerLevel world) {
        endAllActiveDuels(world, true);
        DuelExamTracker.clear();
        MATCHES.put(world.dimension(), UUID.randomUUID().toString());
    }

    public static void endAllActiveDuels(ServerLevel world, boolean matchEnded) {
        if (world == null || world.getServer() == null) return;
        MinecraftServer server = world.getServer();
        ResourceKey<Level> targetDim = world.dimension();
        if (matchEnded) {
            MATCHES.remove(targetDim);
            try { DuelRecoveryStore.markMatchEnded(targetDim.location().toString()); }
            catch (Exception ex) { CowboyLog.LOGGER.error("Failed marking ended duel round {}", targetDim, ex); }
        }
        clearWorldState(targetDim, comp -> comp.forceEndDuel(server, matchEnded, !matchEnded));
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.serverLevel() == world) syncPlayer(server, player.getUUID());
        }
    }

    static void clearWorldState(ResourceKey<Level> targetDim, java.util.function.Consumer<WesternCowboyComponent> finish) {
        for (WesternCowboyComponent comp : getAllActive()) {
            boolean ownWorld = targetDim.equals(comp.arenaLevelKey)
                    || targetDim.equals(PLAYER_WORLDS.get(comp.cowboyUuid));
            if (!ownWorld) continue;
            finish.accept(comp);
            STORE.remove(comp.cowboyUuid, comp);
        }
        for (UUID uuid : new ArrayList<>(PLAYER_WORLDS.keySet())) {
            if (!targetDim.equals(PLAYER_WORLDS.get(uuid))) continue;
            SHIELD_MAP.remove(uuid);
            PENDING_VOODOO.remove(uuid);
            PENDING_VOODOO_REASON.remove(uuid);
            PLAYER_WORLDS.remove(uuid);
        }
    }

    public static void endAllActiveDuelsOnServerStop(MinecraftServer server) {
        if (server == null) return;
        MATCHES.clear();
        try { DuelRecoveryStore.markAllMatchEnded(); }
        catch (Exception ex) { CowboyLog.LOGGER.error("Failed marking stopped duel rounds", ex); }
        for (WesternCowboyComponent comp : getAllActive()) {
            try { comp.forceEndDuel(server, true, false); }
            catch (Exception ex) { CowboyLog.LOGGER.error("Failed stopping duel {}", comp.cowboyUuid, ex); }
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) recoverPlayer(player);
        resetAll(); // Only memory; incomplete recovery journal is never cleared.
    }

    private static final class PlayerRecoveryActions implements DuelRecoveryStore.RecoveryActions {
        private final ServerPlayer player;
        private List<ItemStack> decoded;

        private PlayerRecoveryActions(ServerPlayer player) { this.player = player; }

        @Override
        public Object participantIdentity() { return player; }

        private String prefix(RecoveryEntry e) { return RECEIPT_PREFIX + e.duelId + ":"; }

        private CompoundTag readPlayerFile() throws Exception {
            Path path = player.getServer().getWorldPath(LevelResource.PLAYER_DATA_DIR)
                    .resolve(player.getUUID() + ".dat");
            try (var in = java.nio.file.Files.newInputStream(path)) {
                return NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
            }
        }

        private boolean hasTag(CompoundTag data, String tag) {
            var tags = data.getList("Tags", Tag.TAG_STRING);
            for (int i = 0; i < tags.size(); i++) if (tag.equals(tags.getString(i))) return true;
            return false;
        }

        private void saveWithReceipt(RecoveryEntry e, String state) throws Exception {
            String tag = prefix(e) + state + ":" + UUID.randomUUID();
            player.getTags().removeIf(t -> t.startsWith(RECEIPT_PREFIX));
            if (!player.addTag(tag)) throw new IllegalStateException("Cannot add player recovery receipt");
            // Vanilla may swallow player-save I/O errors. A fresh nonce and actual NBT verification,
            // not the method returning, are the confirmation. This is not cross-file atomicity/fsync.
            player.getServer().getPlayerList().saveAll();
            CompoundTag disk = readPlayerFile();
            CompoundTag live = player.saveWithoutId(new CompoundTag());
            if (!hasTag(disk, tag) || !Objects.equals(disk.get("Inventory"), live.get("Inventory"))
                    || !Objects.equals(disk.get("Dimension"), live.get("Dimension"))
                    || !Objects.equals(disk.get("Pos"), live.get("Pos"))) {
                throw new IllegalStateException("Player save not confirmed; recovery journal retained");
            }
        }

        @Override
        public DuelRecoveryStore.Receipt receipt(RecoveryEntry e) throws Exception {
            CompoundTag disk = readPlayerFile();
            for (String tag : player.getTags()) {
                if (!tag.startsWith(prefix(e)) || !hasTag(disk, tag)) continue;
                if (tag.startsWith(prefix(e) + "RESTORED:")) return DuelRecoveryStore.Receipt.RESTORED;
                if (tag.startsWith(prefix(e) + "ACTIVE:")) return DuelRecoveryStore.Receipt.ACTIVE;
            }
            return DuelRecoveryStore.Receipt.UNKNOWN;
        }

        @Override
        public void validate(RecoveryEntry e) {
            if (player.getServer().getLevel(e.dimensionKey()) == null) {
                throw new IllegalStateException("Recovery dimension unavailable: " + e.dimensionId);
            }
            decoded = DuelRecoveryStore.deserializeItems(e.itemSnbt, player.getServer().registryAccess());
            if (decoded.size() != player.getInventory().getContainerSize()) {
                throw new IllegalStateException("Recovery inventory size mismatch");
            }
            // The receipt alone survives later saves. Also require either the original inventory or
            // the strictly controlled duel loadout. New inventory contents require manual review.
            List<ItemStack> current = new ArrayList<>();
            boolean liveSession = STORE.values().stream().anyMatch(comp -> e.duelId.equals(comp.duelId)
                    && comp.duelState != DuelState.IDLE && comp.isDuelParticipant(player.getUUID()));
            // A live PREPARING rollback can have cleared the gun loadout but not teleported yet.
            // After restart that evidence is gone, so require the controlled arena location as well.
            boolean controlled = liveSession || (player.serverLevel().dimension().equals(e.dimensionKey())
                    && player.getX() >= CowboyConfig.arenaMinX && player.getX() <= CowboyConfig.arenaMaxX
                    && player.getY() >= CowboyConfig.arenaMinY && player.getY() <= CowboyConfig.arenaMaxY
                    && player.getZ() >= CowboyConfig.arenaMinZ && player.getZ() <= CowboyConfig.arenaMaxZ);
            var revolver = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(
                    ResourceLocation.fromNamespaceAndPath("trainmurdermystery", "revolver"));
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                ItemStack stack = player.getInventory().getItem(i);
                current.add(stack.copy());
                if (!stack.isEmpty() && (i != 0 || stack.getItem() != revolver || stack.getCount() != 1
                        || !stack.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME)
                        || !"牛仔左轮".equals(stack.get(net.minecraft.core.component.DataComponents.CUSTOM_NAME).getString()))) {
                    controlled = false;
                }
            }
            if (!controlled && !e.itemSnbt.equals(DuelRecoveryStore.serializeItems(current,
                    player.getServer().registryAccess()))) {
                throw new DuelRecoveryStore.ReconciliationRequired("Participant inventory changed; refusing blind overwrite");
            }
        }

        @Override
        public void armAndConfirm(RecoveryEntry e) throws Exception {
            List<ItemStack> current = new ArrayList<>();
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                current.add(player.getInventory().getItem(i).copy());
            }
            if (!e.itemSnbt.equals(DuelRecoveryStore.serializeItems(current, player.getServer().registryAccess()))) {
                throw new IllegalStateException("Inventory snapshot changed during preparation");
            }
            // Decode/encode roundtrip is a precondition too: no successful journal of empty codec fallbacks.
            if (!e.itemSnbt.equals(DuelRecoveryStore.serializeItems(DuelRecoveryStore.deserializeItems(
                    e.itemSnbt, player.getServer().registryAccess()), player.getServer().registryAccess()))) {
                throw new IllegalStateException("Inventory snapshot is not losslessly decodable");
            }
            saveWithReceipt(e, "ACTIVE");
        }

        @Override
        public void restoreInventory(RecoveryEntry e) {
            // Fully decode before the first mutation, including retries using a fresh adapter.
            if (decoded == null) decoded = DuelRecoveryStore.deserializeItems(e.itemSnbt,
                    player.getServer().registryAccess());
            clearDuelEffects(player);
            player.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
            player.getInventory().clearContent();
            for (int i = 0; i < decoded.size(); i++) player.getInventory().setItem(i, decoded.get(i).copy());
            player.getInventory().setChanged();
            player.containerMenu.broadcastChanges();
        }

        @Override
        public void restorePosition(RecoveryEntry e) {
            ServerLevel level = player.getServer().getLevel(e.dimensionKey());
            if (level == null) throw new IllegalStateException("Recovery dimension unavailable");
            tpBack(player, level, e.position(), e.yaw, e.pitch);
            if (player.serverLevel() != level || player.position().distanceToSqr(e.position()) > 0.01) {
                throw new IllegalStateException("Recovery teleport was not applied");
            }
        }

        @Override
        public void restoreModifiers(RecoveryEntry e) {
            ServerLevel level = player.getServer().getLevel(e.dimensionKey());
            WorldModifierComponent wmc = WorldModifierComponent.KEY.get(level);
            if (wmc == null) throw new IllegalStateException("Recovery modifier component unavailable");
            List<SREModifier> mods = DuelRecoveryStore.resolveModifiers(e.modifierIds);
            for (SREModifier mod : mods) {
                Set<SREModifier> existing = wmc.getModifiers(player);
                if (existing == null || !existing.contains(mod)) wmc.addModifier(e.playerUuid, mod);
                existing = wmc.getModifiers(player);
                if (existing == null || !existing.contains(mod)) throw new IllegalStateException("Modifier restore rejected");
            }
        }

        @Override
        public void saveAndConfirmRestored(RecoveryEntry e) throws Exception { saveWithReceipt(e, "RESTORED"); }

        // Keep the verified receipt after journal deletion. It is inert and is retired only when
        // a subsequent fully snapshotted duel starts; removing it earlier adds a commit window.

        @Override
        public void scheduleGameplay(RecoveryEntry e) {
            // 失败方回到原位后延迟 2s（40t）死亡；期间保持破法，禁止开背包与使用技能。
            PENDING_VOODOO.putIfAbsent(e.playerUuid, 40);
            PENDING_VOODOO_REASON.putIfAbsent(e.playerUuid, e.voodooReasonResource());
            if (player.isAlive() && !player.isSpectator()) {
                applyDuelEffects(player);
            }
        }
    }

    public static void syncPlayer(MinecraftServer server, UUID uuid) {
        if (server == null || uuid == null) return;
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        if (player == null) return;
        WesternCowboyComponent owner = STORE.get(uuid);
        DuelState state = DuelState.IDLE;
        int countdown = 0;
        int timer = 0;
        int cooldown = owner != null ? owner.duelCooldownTicks : 0;
        if (owner != null && (owner.duelState == DuelState.COUNTDOWN || owner.duelState == DuelState.FIGHTING)) {
            state = owner.duelState;
            countdown = owner.countdownTicks;
            timer = owner.duelTimerTicks;
        } else {
            for (WesternCowboyComponent comp : getAllActive()) {
                if ((comp.duelState == DuelState.COUNTDOWN || comp.duelState == DuelState.FIGHTING)
                        && comp.isDuelParticipant(uuid)) {
                    state = comp.duelState;
                    countdown = comp.countdownTicks;
                    timer = comp.duelTimerTicks;
                    break;
                }
            }
        }
        CowboyDuelSyncS2C.send(player, state, countdown, timer, cooldown, getShieldLayers(uuid));
    }

    private final UUID cowboyUuid;
    private DuelState duelState = DuelState.IDLE;
    private UUID duelTargetUuid;
    private int duelCooldownTicks = 0;
    private int countdownTicks = 0, duelTimerTicks = 0;
    /** 任一方离开决斗场/掉线的宽限；满 40t（2s）才结束，避免瞬断直接判负。 */
    private int leaveGraceTicks = 0;
    // 全员做题暂停期间锁定双方视角（每 tick 回写进入暂停时的 yaw/pitch）。
    private boolean examPaused = false;
    private float examCowYaw, examCowPitch, examTgtYaw, examTgtPitch;
    private boolean isInArena = false;
    private ServerLevel arenaLevel;
    private ResourceKey<Level> arenaLevelKey;
    private ResourceKey<Level> cowDim, tgtDim;
    private Vec3 cowPos, tgtPos;
    private float cowYaw, cowPitch, tgtYaw, tgtPitch;
    private int cowPuppet = -1, tgtPuppet = -1;
    private final Map<UUID, List<ItemStack>> saved = new HashMap<>();
    private List<SREModifier> savedCowboyMods, savedTargetMods;
    private boolean duelResolved = false;
    private DuelState snapshotState;
    private int snapshotCountdown, snapshotTimer;
    private boolean refugeeCanceled = false;
    private boolean goldCharged;
    private boolean goldRefunded;
    private String duelId;

    WesternCowboyComponent(UUID uuid) {
        this.cowboyUuid = uuid;
    }

    private static void applyDuelEffects(ServerPlayer p) {
        if (p == null) return;
        var spellbreak = spellbreakStance();
        var skillBan = org.agmas.noellesroles.init.ModEffects.SKILL_BANED;
        var inventoryBan = org.agmas.noellesroles.init.ModEffects.INVENTORY_BANED;
        // 决斗场地内绝对公平：每 tick 清除双方所有外部效果（风精灵永久隐身等），
        // 只保留决斗自身施加的三种；角色被动若每 tick 重新施加，会持续被这里清掉。
        for (MobEffectInstance active : new ArrayList<>(p.getActiveEffects())) {
            var effect = active.getEffect();
            if (effect.value() == spellbreak.value()
                    || effect.value() == skillBan.value()
                    || effect.value() == inventoryBan.value()) continue;
            p.removeEffect(effect);
        }
        p.addEffect(new MobEffectInstance(spellbreak, 5, 0, false, false, true));
        p.addEffect(new MobEffectInstance(skillBan, 5, 0, false, false, true));
        p.addEffect(new MobEffectInstance(inventoryBan, 5, 0, false, false, true));
        p.removeEffect(MobEffects.BLINDNESS);
        p.removeEffect(MobEffects.DARKNESS);
    }

    /** 全员做题暂停：把视角拉回进入暂停时的朝向。 */
    private static void lockView(ServerPlayer p, float yaw, float pitch) {
        p.teleportTo(p.serverLevel(), p.getX(), p.getY(), p.getZ(),
                Collections.emptySet(), yaw, pitch);
    }

    private static void clearDuelEffects(ServerPlayer p) {
        if (p == null) return;
        p.removeEffect(spellbreakStance());
        p.removeEffect(org.agmas.noellesroles.init.ModEffects.SKILL_BANED);
        p.removeEffect(org.agmas.noellesroles.init.ModEffects.INVENTORY_BANED);
    }

    // ===== Tick =====
    private void serverTickSession(MinecraftServer server) {
        if (duelCooldownTicks > 0 && duelState == DuelState.IDLE) {
            duelCooldownTicks--;
            if (duelCooldownTicks == 0 || duelCooldownTicks % 20 == 0) {
                syncPlayer(server, cowboyUuid);
            }
        }

        if (duelState == DuelState.PREPARING) {
            // 拉取瞬间即施加破法；准备阶段每 tick 续上，直到倒计时/决斗阶段接管。
            ServerPlayer prepSp = server.getPlayerList().getPlayer(cowboyUuid);
            if (prepSp != null) applyDuelEffects(prepSp);
            ServerPlayer prepTsp = getTargetPlayer(server);
            if (prepTsp != null) applyDuelEffects(prepTsp);
            return;
        }

        if (duelState != DuelState.COUNTDOWN && duelState != DuelState.FIGHTING) {
            return;
        }

        ServerPlayer sp = server.getPlayerList().getPlayer(cowboyUuid);
        ServerPlayer tsp = getTargetPlayer(server);
        ServerLevel arena = resolveArenaLevel(server);
        long now = server.overworld() == null ? 0L : server.overworld().getGameTime();

        if (duelState == DuelState.COUNTDOWN) {
            if (sp != null && (sp.isSpectator() || !sp.isAlive())) {
                if (!duelResolved) resolveDuel(server, duelTargetUuid, DUEL_LOSS_REASON);
                return;
            }
            if (tsp != null && (tsp.isSpectator() || !tsp.isAlive())) {
                if (!duelResolved) resolveDuel(server, cowboyUuid, DUEL_LOSS_REASON);
                return;
            }
            if (sp == null || tsp == null) {
                leaveGraceTicks++;
                if (leaveGraceTicks < 40) {
                    if (leaveGraceTicks % 20 == 0) syncBoth(server);
                    return;
                }
                UUID winner = sp != null ? cowboyUuid : tsp != null ? duelTargetUuid : null;
                if (!duelResolved) resolveDuel(server, winner, DUEL_DESERT_REASON);
                return;
            }
            leaveGraceTicks = 0;
            countdownTicks--;
            ServerLevel targetArena = arena != null ? arena : sp.serverLevel();
            sp.teleportTo(targetArena, CowboyConfig.spawnAX, CowboyConfig.spawnAY, CowboyConfig.spawnAZ,
                    Collections.emptySet(), CowboyConfig.spawnAYaw, 0.0f);
            applyDuelEffects(sp);
            sp.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 5, 255, false, false));

            tsp.teleportTo(targetArena, CowboyConfig.spawnBX, CowboyConfig.spawnBY, CowboyConfig.spawnBZ,
                    Collections.emptySet(), CowboyConfig.spawnBYaw, 0.0f);
            applyDuelEffects(tsp);
            tsp.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 5, 255, false, false));

            if (countdownTicks <= 0) {
                duelState = DuelState.FIGHTING;
                sp.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
                tsp.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
                syncBoth(server);
            } else if (countdownTicks % 20 == 0) {
                syncBoth(server);
            }
            return;
        }

        if (duelState == DuelState.FIGHTING) {
            // 先处理真正的死亡（做题/战斗），死亡方立即判负，另一方直接胜。
            if (tsp != null && (tsp.isSpectator() || !tsp.isAlive())) {
                if (!duelResolved) resolveDuel(server, cowboyUuid, DUEL_LOSS_REASON);
                return;
            }
            if (sp != null && (sp.isSpectator() || !sp.isAlive())) {
                if (!duelResolved) resolveDuel(server, duelTargetUuid, DUEL_LOSS_REASON);
                return;
            }

            // 离开决斗（掉线/离场）：给 2s 宽限；仍在场的一方最终判胜。
            boolean missing = sp == null || tsp == null;
            boolean outOfBounds = !missing && (!isInArenaBounds(sp) || !isInArenaBounds(tsp));
            if (missing || outOfBounds) {
                leaveGraceTicks++;
                if (leaveGraceTicks < 40) {
                    if (sp != null) applyDuelEffects(sp);
                    if (tsp != null) applyDuelEffects(tsp);
                    if (leaveGraceTicks % 20 == 0) syncBoth(server);
                    return;
                }
                UUID winner = sp != null && !sp.isSpectator() && sp.isAlive() ? cowboyUuid
                        : tsp != null && !tsp.isSpectator() && tsp.isAlive() ? duelTargetUuid : null;
                if (!duelResolved) resolveDuel(server, winner, DUEL_DESERT_REASON);
                return;
            }
            leaveGraceTicks = 0;

            // 全员做题：决斗时间暂停、双方停留原地；做题死亡由死亡事件走「另一方直接胜」。
            // 先做完的一方仍被定身，直到双方都交卷才恢复计时与移动。
            if (DuelExamTracker.isActive(cowboyUuid, now) || DuelExamTracker.isActive(duelTargetUuid, now)) {
                if (!examPaused) {
                    examPaused = true;
                    examCowYaw = sp.getYRot();
                    examCowPitch = sp.getXRot();
                    examTgtYaw = tsp.getYRot();
                    examTgtPitch = tsp.getXRot();
                }
                applyDuelEffects(sp);
                applyDuelEffects(tsp);
                sp.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 5, 255, false, false));
                tsp.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 5, 255, false, false));
                lockView(sp, examCowYaw, examCowPitch);
                lockView(tsp, examTgtYaw, examTgtPitch);
                if (now % 20 == 0) syncBoth(server);
                return;
            }
            examPaused = false;

            duelTimerTicks--;
            applyDuelEffects(sp);
            applyDuelEffects(tsp);

            if (isOtherworldActive(tsp)) {
                CowboyLog.LOGGER.info("Duel cancelled: target {} entered otherworld during duel",
                        tsp.getName().getString());
                cancelDuelLeave(server, sp, tsp);
                return;
            }
            if (duelTimerTicks <= 0) {
                resolveDuel(server, null, null);
            } else if (duelTimerTicks % 20 == 0) {
                syncBoth(server);
            }
        }
    }

    // ===== Start Duel =====
    public String tryStartDuel(ServerPlayer sp, UUID targetUuid) {
        if (sp == null || targetUuid == null || sp.getServer() == null) return "error.ineligible";
        ServerLevel w = sp.serverLevel();
        SREGameWorldComponent game = SREGameWorldComponent.KEY.get(w);
        ParticipationComponent participation = ParticipationComponent.KEY.get(w);
        if (game.getGameStatus() != SREGameWorldComponent.GameStatus.ACTIVE
                || game.getRole(sp) != CowboyMod.WESTERN_COWBOY
                || !participation.isParticipating(sp) || !sp.isAlive() || sp.isSpectator() || sp.isCreative()) {
            return "error.ineligible";
        }
        if (sp.getUUID().equals(targetUuid) || isDuelActive(sp.getUUID()) || isDuelActive(targetUuid)) {
            return "error.target";
        }
        for (WesternCowboyComponent duel : STORE.values()) {
            if (duel.duelState != DuelState.IDLE && duel.arenaLevelKey != null && duel.arenaLevelKey.equals(w.dimension())) {
                return "error.arena_busy";
            }
        }
        if (duelCooldownTicks > 0) return "error.cooldown";
        if (isSafeTime(sp)) return "error.safe_time";
        if (isFoolMeetingActive()) return "error.cooldown";
        if (isRefugeeMomentActive(sp)) return "error.cooldown";

        ServerPlayer tsp = w.getServer().getPlayerList().getPlayer(targetUuid);
        if (tsp == null || tsp.serverLevel() != w || !tsp.isAlive() || tsp.isSpectator() || tsp.isCreative()
                || game.getRole(tsp) == null || !participation.isParticipating(tsp)) {
            return "error.target";
        }
        double maxDist = maxTargetDistanceConfig();
        if (sp.distanceToSqr(tsp) > maxDist * maxDist) return "error.too_far";
        if (!WardenRuntime.isWarden(tsp) && isPsychoActive(tsp)) {
            CowboyLog.LOGGER.info("Duel blocked by psycho: target={} psychoTicks={}",
                    tsp.getName().getString(), psychoTicks(tsp));
            return "error.madness";
        }
        if (isOtherworldActive(tsp)) return "error.otherworld";
        try {
            if (DuelRecoveryStore.get(cowboyUuid) != null || DuelRecoveryStore.get(targetUuid) != null) {
                return "error.target";
            }
        } catch (Exception ex) {
            CowboyLog.LOGGER.error("Duel start refused: recovery journal unavailable", ex);
            return "error.target";
        }

        duelState = DuelState.PREPARING; // Rollback must work before isInArena/COUNTDOWN.
        arenaLevel = w;
        arenaLevelKey = w.dimension();
        duelTargetUuid = targetUuid;
        duelId = UUID.randomUUID().toString();
        duelResolved = false;
        goldCharged = goldRefunded = false;
        snapshotState = null;
        PLAYER_WORLDS.put(cowboyUuid, w.dimension());
        PLAYER_WORLDS.put(targetUuid, w.dimension());
        String matchId = MATCHES.computeIfAbsent(w.dimension(), ignored -> UUID.randomUUID().toString());
        try {
            // 拉取瞬间（进入 PREPARING 的第一步）双方立即获得破法：禁开背包 + 禁技能。
            applyDuelEffects(sp);
            applyDuelEffects(tsp);
            cowDim = sp.serverLevel().dimension();
            cowPos = sp.position();
            cowYaw = sp.getYRot();
            cowPitch = sp.getXRot();
            tgtDim = tsp.serverLevel().dimension();
            tgtPos = tsp.position();
            tgtYaw = tsp.getYRot();
            tgtPitch = tsp.getXRot();
            saveInv(sp);
            saveInv(tsp);
            savedCowboyMods = captureMods(sp);
            savedTargetMods = captureMods(tsp);
            RecoveryEntry cow = recoverySnapshot(sp, cowDim, cowPos, cowYaw, cowPitch, savedCowboyMods, matchId);
            RecoveryEntry target = recoverySnapshot(tsp, tgtDim, tgtPos, tgtYaw, tgtPitch, savedTargetMods, matchId);
            DuelRecoveryStore.preparePair(cow, new PlayerRecoveryActions(sp), target, new PlayerRecoveryActions(tsp));

            if (!deductGold(sp)) {
                // addToBalance can change balance before its sync throws; refund only a verified debit.
                forceEndDuel(w.getServer(), false, true);
                return "error.not_enough_gold";
            }
            goldCharged = true;
            duelCooldownTicks = cooldownTicks();
            WardenDarknessService.clearFor(sp);
            WardenDarknessService.clearFor(tsp);
            sp.removeEffect(MobEffects.DARKNESS);
            sp.removeEffect(MobEffects.BLINDNESS);
            tsp.removeEffect(MobEffects.DARKNESS);
            tsp.removeEffect(MobEffects.BLINDNESS);
            DuelArenaBuilder.build(w);
            expandPlayArea(w);
            clearCapturedMods(sp, savedCowboyMods);
            clearCapturedMods(tsp, savedTargetMods);
            cowPuppet = spawnPuppet(sp, cowPos, cowYaw);
            tgtPuppet = spawnPuppet(tsp, tgtPos, tgtYaw);
            clearAndGun(sp);
            clearAndGun(tsp);
            tp(sp, w, CowboyConfig.spawnAX, CowboyConfig.spawnAY, CowboyConfig.spawnAZ, CowboyConfig.spawnAYaw);
            tp(tsp, w, CowboyConfig.spawnBX, CowboyConfig.spawnBY, CowboyConfig.spawnBZ, CowboyConfig.spawnBYaw);
            duelState = DuelState.COUNTDOWN;
            countdownTicks = countdownTicksConfig();
            duelTimerTicks = duelDurationTicksConfig();
            isInArena = true;
            syncBoth(w.getServer());
            return null;
        } catch (Throwable t) {
            CowboyLog.LOGGER.error("Failed starting duel cleanly, rolling back PREPARING session", t);
            duelCooldownTicks = 0;
            forceEndDuel(w.getServer(), false, true);
            return "error.target";
        }
    }

    private RecoveryEntry recoverySnapshot(ServerPlayer p, ResourceKey<Level> dim, Vec3 pos,
                                           float yaw, float pitch, List<SREModifier> mods, String matchId) {
        List<String> itemsSnbt = DuelRecoveryStore.serializeItems(saved.get(p.getUUID()), p.getServer().registryAccess());
        List<String> modIds = new ArrayList<>();
        for (SREModifier mod : mods) {
            if (mod == null || mod.identifier() == null) throw new IllegalStateException("Unidentified duel modifier");
            modIds.add(mod.identifier().toString());
        }
        RecoveryEntry entry = new RecoveryEntry(p.getUUID(), DuelRecoveryStore.dimensionId(p.getServer(), dim),
                pos.x, pos.y, pos.z, yaw, pitch, itemsSnbt, modIds, false, false);
        entry.duelId = duelId;
        entry.matchId = matchId;
        entry.phase = DuelRecoveryStore.Phase.PREPARED;
        entry.problem = "";
        return entry;
    }

    // ===== Leave Arena Detection =====
    private boolean isInArenaBounds(ServerPlayer sp) {
        return sp != null && isInArenaBounds(sp.serverLevel().dimension(), sp.getX(), sp.getY(), sp.getZ());
    }

    boolean isInArenaBounds(ResourceKey<Level> dimension, double x, double y, double z) {
        return arenaLevelKey != null && arenaLevelKey.equals(dimension)
                && x >= CowboyConfig.arenaMinX && x <= CowboyConfig.arenaMaxX
                && y >= CowboyConfig.arenaMinY && y <= CowboyConfig.arenaMaxY
                && z >= CowboyConfig.arenaMinZ && z <= CowboyConfig.arenaMaxZ;
    }

    private void cancelDuelLeave(MinecraftServer server, ServerPlayer sp, ServerPlayer tsp) {
        UUID tgtCopy = duelTargetUuid;
        forceEndDuel(server, false, true);
        duelCooldownTicks = 0;
        if (sp != null) {
            sp.sendSystemMessage(Component.literal("§e决斗取消 — 有人离开了决斗场地"), false);
            syncPlayer(server, sp.getUUID());
        }
        if (tsp != null) {
            tsp.sendSystemMessage(Component.literal("§e决斗取消 — 有人离开了决斗场地"), false);
            syncPlayer(server, tsp.getUUID());
        } else if (tgtCopy != null) {
            syncPlayer(server, tgtCopy);
        }
    }

    private void refundGold(ServerPlayer sp) {
        if (!goldCharged || goldRefunded) return;
        if (sp == null) {
            CowboyLog.LOGGER.error("Duel refund deferred to manual check: offline player={}, duel={}, gold={}",
                    cowboyUuid, duelId, CowboyConfig.duelCostGold);
            return;
        }
        try {
            Class<?> shopComp = Class.forName("io.wifi.starrailexpress.cca.SREPlayerShopComponent");
            var key = shopComp.getField("KEY").get(null);
            Class<?> ccaKey = Class.forName("org.ladysnake.cca.api.v3.component.ComponentKey");
            var comp = ccaKey.getMethod("get", Object.class).invoke(key, sp);
            if (comp == null) throw new IllegalStateException("Shop component unavailable for duel refund");
            comp.getClass().getMethod("addToBalance", int.class).invoke(comp, CowboyConfig.duelCostGold);
            goldRefunded = true;
        } catch (Exception ex) {
            CowboyLog.LOGGER.error("Duel refund unconfirmed for player={}, duel={}; manual check required",
                    cowboyUuid, duelId, ex);
        }
    }

    // ===== Refugee Moment =====
    public void cancelDuelForRefugee() {
        if (!isInArena || duelState == DuelState.IDLE) return;
        MinecraftServer server = arenaLevel != null ? arenaLevel.getServer() : null;
        if (server == null) return;
        try {
            forceEndDuel(server, false, true);
            duelCooldownTicks = 0;
            refugeeCanceled = true;
            syncPlayer(server, cowboyUuid);
        } catch (Exception e) {
            CowboyLog.LOGGER.warn("cancelDuelForRefugee error", e);
        }
    }

    public void saveDuelSnapshot() {
        if (!isInArena || duelState == DuelState.IDLE) return;
        snapshotState = duelState;
        snapshotCountdown = countdownTicks;
        snapshotTimer = duelTimerTicks;
    }

    // ===== Death Intercepted =====
    public void onDuelDeath(ServerPlayer victim, ServerPlayer killer) {
        CowboyLog.LOGGER.info("onDuelDeath called: victim={}, killer={}, state={}, resolved={}",
                victim.getName().getString(), killer != null ? killer.getName().getString() : "null",
                duelState, duelResolved);
        if (duelState != DuelState.FIGHTING || duelResolved) {
            CowboyLog.LOGGER.info("onDuelDeath skipped (not fighting or already resolved)");
            return;
        }
        UUID winner = killer != null ? killer.getUUID() : null;
        if (winner == null || (!winner.equals(cowboyUuid) && !winner.equals(duelTargetUuid))) {
            winner = victim.getUUID().equals(cowboyUuid) ? duelTargetUuid : cowboyUuid;
        }
        duelResolved = true;
        victim.setHealth(victim.getMaxHealth());
        victim.setAbsorptionAmount(0);
        MinecraftServer server = victim.getServer();
        if (server != null) {
            resolveDuel(server, winner, DUEL_LOSS_REASON);
        }
    }

    /**
     * 真实死亡路径（赌徒自杀换身份、做题失败等）：允许本次死亡落地，
     * 另一名参与者直接获胜；死亡方不再恢复快照/不再走巫毒补杀。
     */
    public void onDuelExternalDeath(ServerPlayer victim) {
        onDuelExternalDeath(victim, false);
    }

    public void onDuelExternalDeath(ServerPlayer victim, boolean keepVictimRecovery) {
        if (victim == null) return;
        if (duelState != DuelState.FIGHTING || duelResolved) return;
        UUID winner = victim.getUUID().equals(cowboyUuid) ? duelTargetUuid : cowboyUuid;
        duelResolved = true;
        markExternalDeathThisTick(victim.getUUID());
        DuelExamTracker.consumed(victim.getUUID());
        MinecraftServer server = victim.getServer();
        if (server == null) return;
        UUID victimId = victim.getUUID();
        UUID tgtCopy = duelTargetUuid;
        boolean roundActive = false;
        try {
            RecoveryEntry entry = DuelRecoveryStore.get(cowboyUuid);
            roundActive = entry != null && sameActiveMatch(server, entry);
        } catch (Exception ex) {
            CowboyLog.LOGGER.error("Cannot authorize external duel death result {}", duelId, ex);
        }
        boolean cowboyWins = roundActive && winner != null && winner.equals(cowboyUuid);
        boolean targetWins = roundActive && winner != null && tgtCopy != null && winner.equals(tgtCopy);

        finishSession(
                () -> {
                    if (cowboyUuid.equals(victimId)) {
                        // 真正死亡：清掉快照，避免复活/重连时把死者恢复回决斗现场。
                        // 赌徒被动可能取消死亡：保留快照，等 onGamblerDeath 返回后再决定。
                        if (!keepVictimRecovery) DuelRecoveryStore.remove(victimId);
                    } else {
                        restoreParticipant(server, cowboyUuid, true, false, null, cowboyWins);
                    }
                },
                () -> {
                    if (tgtCopy != null) {
                        if (tgtCopy.equals(victimId)) {
                            if (!keepVictimRecovery) DuelRecoveryStore.remove(victimId);
                        } else {
                            restoreParticipant(server, tgtCopy, false, false, null, targetWins);
                        }
                    }
                },
                () -> { },
                () -> cleanupSessionArena(server),
                () -> {
                    if (cowboyWins) addShield(cowboyUuid);
                    else if (targetWins) addShield(tgtCopy);
                });

        syncPlayer(server, cowboyUuid);
        if (tgtCopy != null) syncPlayer(server, tgtCopy);
    }

    // ===== Resolve Duel (hit, disconnect, or timeout) =====
    private void resolveDuel(MinecraftServer server, UUID winnerUuid, ResourceLocation voodooReason) {
        if (duelState == DuelState.IDLE || duelState == DuelState.ENDING) return;
        UUID tgtCopy = duelTargetUuid;
        boolean roundActive = false;
        try {
            RecoveryEntry entry = DuelRecoveryStore.get(cowboyUuid);
            roundActive = entry != null && sameActiveMatch(server, entry);
        } catch (Exception ex) { CowboyLog.LOGGER.error("Cannot authorize duel gameplay result {}", duelId, ex); }
        boolean cowboyWins = roundActive && winnerUuid != null && winnerUuid.equals(cowboyUuid);
        boolean targetWins = roundActive && winnerUuid != null && tgtCopy != null && winnerUuid.equals(tgtCopy);

        finishSession(
                () -> restoreParticipant(server, cowboyUuid, true, false,
                        targetWins ? voodooReason : null, cowboyWins),
                () -> { if (tgtCopy != null) restoreParticipant(server, tgtCopy, false, false,
                        cowboyWins ? voodooReason : null, targetWins); },
                () -> { },
                () -> cleanupSessionArena(server),
                () -> {
                    if (cowboyWins) addShield(cowboyUuid);
                    else if (targetWins) addShield(tgtCopy);
                });

        syncPlayer(server, cowboyUuid);
        if (tgtCopy != null) syncPlayer(server, tgtCopy);
    }

    private void forceEndDuel(MinecraftServer server, boolean matchEnded, boolean refundCowboy) {
        if (server == null) return;
        finishSession(
                () -> restoreParticipant(server, cowboyUuid, true, matchEnded, null, false),
                () -> { if (duelTargetUuid != null) restoreParticipant(server, duelTargetUuid, false, matchEnded, null, false); },
                () -> { if (refundCowboy) refundGold(server.getPlayerList().getPlayer(cowboyUuid)); },
                () -> cleanupSessionArena(server));
    }

    /** Same production teardown for PREPARING failures and established sessions; fault-testable without a server. */
    void finishSession(Runnable firstRecovery, Runnable secondRecovery, Runnable refund, Runnable cleanup) {
        finishSession(firstRecovery, secondRecovery, refund, cleanup, () -> { });
    }

    void finishSession(Runnable firstRecovery, Runnable secondRecovery, Runnable refund,
                       Runnable cleanup, Runnable award) {
        if (duelState == DuelState.IDLE && !isInArena) return;
        duelState = DuelState.ENDING;
        duelResolved = true;
        try {
            for (Runnable step : List.of(cleanup, award, firstRecovery, secondRecovery, refund)) {
                try { step.run(); }
                catch (Exception ex) { CowboyLog.LOGGER.error("Duel teardown step failed; continuing other participant, duel={}", duelId, ex); }
            }
        } finally {
            saved.clear();
            savedCowboyMods = savedTargetMods = null;
            duelState = DuelState.IDLE;
            duelTargetUuid = null;
            isInArena = false;
            countdownTicks = duelTimerTicks = 0;
            leaveGraceTicks = 0;
            examPaused = false;
        }
    }

    private void restoreParticipant(MinecraftServer server, UUID uuid, boolean isCowboy,
                                    boolean matchEnded, ResourceLocation voodooReason, boolean notifyWinShield) {
        // Isolate each participant: one failure must not skip the other or erase its journal.
        try {
            RecoveryEntry entry = DuelRecoveryStore.get(uuid);
            if (entry == null) {
                // Preparation may fail before snapshots were committed; still clear any 破法 applied at pull.
                ServerPlayer player = server.getPlayerList().getPlayer(uuid);
                if (player != null) clearDuelEffects(player);
                return;
            }
            if (matchEnded) {
                entry.matchEnded = true;
                entry.pendingVoodooDeath = false;
                DuelRecoveryStore.put(entry);
            } else if (voodooReason != null && sameActiveMatch(server, entry)) {
                DuelRecoveryStore.markPendingDeath(uuid,
                        DUEL_DESERT_REASON.equals(voodooReason) ? "desert" : "loss");
            }
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player == null) return;
            DuelRecoveryStore.RecoveryResult result = DuelRecoveryStore.recover(uuid,
                    new PlayerRecoveryActions(player), !matchEnded && sameActiveMatch(server, entry));
            if (notifyWinShield && result != DuelRecoveryStore.RecoveryResult.NEEDS_RECONCILIATION
                    && !matchEnded && sameActiveMatch(server, entry)) {
                player.sendSystemMessage(Component.literal("§a决斗胜利！获得一层护盾"), false);
            }
        } catch (Exception ex) {
            CowboyLog.LOGGER.error("Failed restoring duel participant {}; retained snapshot, duel={}", uuid, duelId, ex);
        }
    }

    private void cleanupSessionArena(MinecraftServer server) {
        try {
            ServerLevel arena = resolveArenaLevel(server);
            rmPuppet(arena, cowPuppet);
            rmPuppet(arena, tgtPuppet);
            // A PREPARING failure before arena construction must not delete unrelated entities.
            if (isInArena || cowPuppet > 0 || tgtPuppet > 0) cleanupArenaEntities(arena);
        } catch (Exception ex) {
            CowboyLog.LOGGER.error("Failed cleaning duel arena {}; participants still recover independently", duelId, ex);
        } finally {
            cowPuppet = tgtPuppet = -1;
        }
    }

    private ServerLevel resolveArenaLevel(MinecraftServer server) {
        if (server != null && arenaLevelKey != null) {
            ServerLevel resolved = server.getLevel(arenaLevelKey);
            if (resolved != null) return resolved;
        }
        return arenaLevel;
    }

    private void cleanupArenaEntities(ServerLevel level) {
        if (level == null) return;
        AABB bounds = new AABB(
                CowboyConfig.arenaMinX, CowboyConfig.arenaMinY, CowboyConfig.arenaMinZ,
                CowboyConfig.arenaMaxX, CowboyConfig.arenaMaxY, CowboyConfig.arenaMaxZ
        );
        for (Entity entity : level.getEntities(null, bounds)) {
            if (entity instanceof PlayerBodyEntity ||
                entity instanceof ItemEntity ||
                entity instanceof ExperienceOrb ||
                entity instanceof AbstractArrow ||
                entity instanceof Projectile ||
                entity instanceof AreaEffectCloud ||
                entity instanceof PrimedTnt) {
                entity.discard();
            }
        }
    }

    private void addShield(UUID uuid) {
        if (uuid != null) {
            SHIELD_MAP.merge(uuid, 1, Integer::sum);
        }
    }

    public int getShieldLayers() {
        return getShieldLayers(cowboyUuid);
    }

    private static void killByVoodoo(Player v, ResourceLocation deathReason) {
        try {
            ResourceLocation reason = deathReason != null
                    ? deathReason
                    : ResourceLocation.fromNamespaceAndPath("noellesroles", "voodoo");
            Class<?> gu = Class.forName("io.wifi.starrailexpress.game.GameUtils");
            gu.getMethod("forceKillPlayer",
                    Player.class, boolean.class,
                    Player.class,
                    ResourceLocation.class)
                    .invoke(null, v, true, null, reason);
        } catch (Exception e) {
            CowboyLog.LOGGER.warn("killByVoodoo failed", e);
        }
    }

    private boolean deductGold(ServerPlayer sp) {
        try {
            Class<?> shopComp = Class.forName("io.wifi.starrailexpress.cca.SREPlayerShopComponent");
            var key = shopComp.getField("KEY").get(null);
            Class<?> ccaKey = Class.forName("org.ladysnake.cca.api.v3.component.ComponentKey");
            var comp = ccaKey.getMethod("get", Object.class).invoke(key, sp);
            if (comp == null) return false;
            int balance = shopComp.getField("balance").getInt(comp);
            if (balance < CowboyConfig.duelCostGold) return false;
            int expected = balance - CowboyConfig.duelCostGold;
            try {
                comp.getClass().getMethod("addToBalance", int.class).invoke(comp, -CowboyConfig.duelCostGold);
            } finally {
                // SRE sets balance before syncing. InvocationTargetException is not proof of no debit.
                goldCharged = shopComp.getField("balance").getInt(comp) == expected;
            }
            return goldCharged;
        } catch (Exception e) {
            CowboyLog.LOGGER.warn("Gold deduct failed", e);
            return false;
        }
    }

    private void expandPlayArea(ServerLevel w) {
        try {
            Class<?> areasCls = Class.forName("io.wifi.starrailexpress.cca.AreasWorldComponent");
            var key = areasCls.getField("KEY").get(null);
            Class<?> ccaKey = Class.forName("org.ladysnake.cca.api.v3.component.ComponentKey");
            var comp = ccaKey.getMethod("get", Object.class).invoke(key, w);
            if (comp == null) return;
            var orig = comp.getClass().getMethod("getPlayArea").invoke(comp);
            if (orig == null) return;
            AABB box = (AABB) orig;
            double nx = Math.min(box.minX, CowboyConfig.arenaMinX);
            double ny = Math.min(box.minY, CowboyConfig.arenaMinY);
            double nz = Math.min(box.minZ, CowboyConfig.arenaMinZ);
            double mx = Math.max(box.maxX, CowboyConfig.arenaMaxX);
            double my = Math.max(box.maxY, CowboyConfig.arenaMaxY);
            double mz = Math.max(box.maxZ, CowboyConfig.arenaMaxZ);
            var nb = new AABB(nx, ny, nz, mx, my, mz);
            comp.getClass().getMethod("setPlayArea", AABB.class).invoke(comp, nb);
        } catch (Exception e) {
            CowboyLog.LOGGER.warn("expandPlayArea failed", e);
        }
    }

    private static int psychoTicks(ServerPlayer sp) {
        try {
            Class<?> compCls = Class.forName("io.wifi.starrailexpress.cca.SREPlayerPsychoComponent");
            var key = compCls.getField("KEY").get(null);
            Class<?> ccaKey = Class.forName("org.ladysnake.cca.api.v3.component.ComponentKey");
            var comp = ccaKey.getMethod("get", Object.class).invoke(key, sp);
            if (comp == null) return -1;
            return (int) comp.getClass().getMethod("getPsychoTicks").invoke(comp);
        } catch (Exception e) { return -1; }
    }

    private static boolean isPsychoActive(ServerPlayer sp) {
        return psychoTicks(sp) > 0;
    }

    private static boolean isOtherworldActive(ServerPlayer sp) {
        try {
            Class<?> compCls = Class.forName("org.agmas.noellesroles.game.roles.killer.ma_chen_xu.MaChenXuPlayerComponent");
            var key = compCls.getField("KEY").get(null);
            Class<?> ccaKey = Class.forName("org.ladysnake.cca.api.v3.component.ComponentKey");
            var comp = ccaKey.getMethod("get", Object.class).invoke(key, sp);
            if (comp == null) return false;
            return (boolean) compCls.getField("otherworldActive").get(comp);
        } catch (Exception e) { return false; }
    }

    private static boolean isFoolMeetingActive() {
        try {
            Class<?> tam = Class.forName(
                    "org.agmas.noellesroles.game.roles.innocence.fool.TarotAssemblyManager");
            return tam.getField("havingMeeting").getBoolean(null);
        } catch (Exception e) { return false; }
    }

    private static boolean isRefugeeMomentActive(ServerPlayer sp) {
        try {
            Class<?> rc = Class.forName(
                    "pro.fazeclan.river.stupid_express.modifier.refugee.cca.RefugeeComponent");
            var key = rc.getField("KEY").get(null);
            Class<?> ccaKey = Class.forName("org.ladysnake.cca.api.v3.component.ComponentKey");
            var comp = ccaKey.getMethod("get", Object.class).invoke(key, sp.serverLevel());
            if (comp == null) return false;
            return (boolean) comp.getClass().getField("isAnyRevivals").get(comp)
                    || (boolean) comp.getClass().getField("isPendingRestore").get(comp);
        } catch (Exception e) { return false; }
    }

    public boolean isDuelParticipant(UUID uuid) {
        return uuid != null && (uuid.equals(cowboyUuid) || uuid.equals(duelTargetUuid));
    }

    private List<SREModifier> captureMods(ServerPlayer sp) {
        List<SREModifier> captured = new ArrayList<>();
        WorldModifierComponent wmc = WorldModifierComponent.KEY.get(sp.serverLevel());
        if (wmc == null) throw new IllegalStateException("Modifier component unavailable during duel preparation");
        HashSet<SREModifier> mods = wmc.getModifiers(sp);
        if (mods == null) return captured; // Upstream uses no set for a player without modifiers.
        for (SREModifier mod : new ArrayList<>(mods)) {
            String name = mod.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            String idStr = mod.identifier() != null ? mod.identifier().toString().toLowerCase(Locale.ROOT) : "";
            if (name.contains("split") || name.contains("lover") || idStr.contains("split") || idStr.contains("lover")) continue;
            captured.add(mod);
        }
        return captured;
    }

    private void clearCapturedMods(ServerPlayer sp, List<SREModifier> captured) {
        WorldModifierComponent wmc = WorldModifierComponent.KEY.get(sp.serverLevel());
        if (wmc == null) throw new IllegalStateException("Modifier component unavailable during duel start");
        for (SREModifier mod : captured) {
            wmc.removeModifier(sp.getUUID(), mod);
            Set<SREModifier> remaining = wmc.getModifiers(sp);
            if (remaining != null && remaining.contains(mod)) throw new IllegalStateException("Modifier removal rejected");
        }
    }

    private static void tp(ServerPlayer sp, ServerLevel level, double x, double y, double z, float yaw) {
        sp.stopSleeping();
        sp.stopRiding();
        sp.teleportTo(level, x, y, z, Collections.emptySet(), yaw, 0.0f);
        sp.setDeltaMovement(0.0D, 0.0D, 0.0D);
        sp.fallDistance = 0.0F;
    }

    private static void tpBack(ServerPlayer sp, ServerLevel targetLevel, Vec3 pos, float yaw, float pitch) {
        if (sp == null || pos == null) return;
        ServerLevel level = targetLevel != null ? targetLevel : sp.serverLevel();
        sp.teleportTo(level, pos.x, pos.y, pos.z, Collections.emptySet(), yaw, pitch);
    }

    private int spawnPuppet(ServerPlayer o, Vec3 pos, float yaw) {
        var p = new CowboyPuppetEntity(CowboyMod.COWBOY_PUPPET, o.serverLevel());
        p.setOwner(o);
        p.moveTo(pos.x, pos.y, pos.z, yaw, 0);
        o.serverLevel().addFreshEntity(p);
        return p.getId();
    }

    private void rmPuppet(ServerLevel level, int id) {
        if (level == null || id <= 0) return;
        var e = level.getEntity(id);
        if (e instanceof CowboyPuppetEntity) e.discard();
    }

    private void saveInv(Player p) {
        List<ItemStack> b = new ArrayList<>();
        var inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) b.add(inv.getItem(i).copy());
        saved.put(p.getUUID(), b);
    }

    private void clearAndGun(Player p) {
        var inv = p.getInventory();
        inv.clearContent();
        var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(
                ResourceLocation.fromNamespaceAndPath("trainmurdermystery", "revolver"));
        if (item != null) {
            var g = new ItemStack(item);
            g.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, Component.literal("牛仔左轮"));
            inv.setItem(0, g);
        }
    }

    private ServerPlayer getTargetPlayer(MinecraftServer server) {
        if (duelTargetUuid == null || server == null) return null;
        return server.getPlayerList().getPlayer(duelTargetUuid);
    }

    private void syncBoth(MinecraftServer server) {
        syncPlayer(server, cowboyUuid);
        if (duelTargetUuid != null) syncPlayer(server, duelTargetUuid);
    }

    // ===== Getters =====
    public UUID getPlayerUuid() { return cowboyUuid; }
    public DuelState getDuelState() { return duelState; }
    public int getCooldownTicks() { return duelCooldownTicks; }
    public int getCountdownTicks() { return countdownTicks; }
    public int getDuelTimerTicks() { return duelTimerTicks; }
    public Vec3 getCowPos() { return cowPos; }
    public boolean isRefugeeCanceled() { return refugeeCanceled; }
    public void clearRefugeeCanceled() { refugeeCanceled = false; }
    public UUID getDuelTargetUuid() { return duelTargetUuid; }
    public boolean isInArena() { return isInArena; }
}
