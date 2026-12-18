package com.kghua.npcai.server;

import io.wifi.starrailexpress.contract.economy.EconomyEvents.LedgerCategory;

import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.data.CerebellumDetailStore;
import com.kghua.npcai.data.CerebellumSettings;
import com.kghua.npcai.data.CerebellumStorage;
import com.kghua.npcai.data.CompensationRule;
import com.kghua.npcai.data.CompensationStorage;
import com.kghua.npcai.player.PlayerPendingTracker;
import com.kghua.npcai.service.DeathPushService;
import com.kghua.npcai.service.FactionCardQuotaService;
import io.wifi.starrailexpress.api.SREGameModes;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.event.OnPlayerDeath;
import io.wifi.starrailexpress.event.OnPlayerKilledPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ScoreAccess;
import net.minecraft.world.scores.Scoreboard;

import java.util.UUID;

public class DeathEventHandler {

    public static void register() {
        OnPlayerDeath.EVENT.register(DeathEventHandler::onPlayerDeath);
        OnPlayerKilledPlayer.EVENT.register(DeathEventHandler::onPlayerKilledPlayer);
        // 游戏结束时结算小脑惩罚：按 UUID 给在线真实玩家累计"待执行惩罚"，
        // 不立即执行，等玩家下次成为杀手阵营角色时消耗
        io.wifi.starrailexpress.event.OnGameEnd.EVENT.register(DeathEventHandler::onGameEnd);
        // 游戏初始化（早于游戏状态 ACTIVE，所有模式通用）：清空本局触发守卫
        org.agmas.harpymodloader.events.GameInitializeEvent.EVENT.register(DeathEventHandler::onGameInitialize);
        // 角色分配确认前（addRole/给物品之前）：把待执行惩罚玩家【随机到】的杀手身份直接替换成强盗，
        // 让开局物品/修饰符直接按强盗身份给（标准模式/躲猫猫走此事件）；
        // 杀手中立角色与身份卡选择（直选/自选/管理员强推）的杀手豁免，不消耗待执行
        org.agmas.harpymodloader.events.OnGamePlayerRolesConfirm.EVENT.register(DeathEventHandler::onBeforeAssignRole);
        // 兜底：未走分配确认事件的其他模式（funny 模式等），在玩家被分配角色时强制强盗 + 修饰符
        org.agmas.harpymodloader.events.ModdedRoleAssigned.EVENT.register(DeathEventHandler::onModdedRoleAssigned);
        // 小脑变悍匪 → 必须绑定一个钳工生成（镜像正常 occupation：随机到悍匪固定有钳工）：
        // Path A 在分配表内直接替换（onBeforeAssignRole），Path B 兜底在游戏真正开始后补绑；
        // 绑定钳工开局获得 50 金币（grantPenaltyFitterCoin），正常刷新生成的钳工不给
        io.wifi.starrailexpress.event.OnGameTrueStarted.EVENT.register(DeathEventHandler::ensurePenaltyFitter);
        org.agmas.harpymodloader.events.ModdedRoleAssigned.EVENT.register(DeathEventHandler::grantPenaltyFitterCoin);
        // 本局已受小脑惩罚的玩家：基座随机分配的修饰符一出现就移除，并补齐缺失的强制修饰符
        org.agmas.harpymodloader.events.ModifierAssigned.EVENT.register(DeathEventHandler::onModifierAssigned);
        // 持续确保：每 20 tick 检查一次惩罚玩家的修饰符集合 = 勾选集合（覆盖随机分配0个/时序等所有情况），
        // 并驱动自制小脑诅咒效果（每30s随机发光3s或失明5s，击杀不继承）
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (CEREBELLUM_TRIGGERED_THIS_GAME.isEmpty()) return;
            if (server.getTickCount() % 20 != 0) return;
            long now = System.currentTimeMillis();
            boolean curseOn = CerebellumStorage.getSettings().isCursedEnabled();
            for (UUID uuid : CEREBELLUM_TRIGGERED_THIS_GAME) {
                ServerPlayer sp = server.getPlayerList().getPlayer(uuid);
                if (sp == null) continue;
                // 小脑诅咒：每30s随机获得发光3s或失明5s（自制效果，不施加基座 cursed 修饰符）
                if (curseOn) {
                    long last = CURSE_LAST_APPLY.getOrDefault(uuid, 0L);
                    if (now - last >= 30000L) {
                        CURSE_LAST_APPLY.put(uuid, now);
                        boolean glow = sp.getRandom().nextBoolean();
                        sp.addEffect(new MobEffectInstance(
                            glow ? MobEffects.GLOWING : MobEffects.BLINDNESS,
                            glow ? 60 : 100, 0));
                    }
                }
                ensureForcedModifiers(sp);
            }
        });
    }

    // 被队友误杀的玩家（victim UUID → 死亡时用于补偿匹配"被队友误杀"）
    private static final java.util.Set<UUID> TEAMMATE_KILLS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    // 一局游戏内已触发小脑惩罚的玩家（防止同局多次角色分配重复消耗惩罚）
    private static final java.util.Set<UUID> CEREBELLUM_TRIGGERED_THIS_GAME = java.util.concurrent.ConcurrentHashMap.newKeySet();
    // 一局游戏内已计小脑次数的玩家（递进模式"连续N局没小脑"判定：本局小脑过 → 不累计干净回合）
    private static final java.util.Set<UUID> XIAONAO_COUNTED_THIS_GAME = java.util.concurrent.ConcurrentHashMap.newKeySet();
    // 小脑诅咒（自制效果）：每位惩罚玩家上次触发随机效果的时间戳（每30s一次）
    private static final java.util.Map<UUID, Long> CURSE_LAST_APPLY = new java.util.concurrent.ConcurrentHashMap<>();
    // 小脑惩罚绑定生成的钳工（UUID）：角色分配落定为钳工时发 50 金币（仅一次）。
    // 正常随机刷新/occupation 绑定的钳工不在其中，不会获得金币。
    private static final java.util.Set<UUID> PENALTY_FITTERS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    // 本局是否已走过开局分配确认主路径（OnGamePlayerRolesConfirm）：
    // 若已走过，则所有开局随机杀手惩罚已在 onBeforeAssignRole 处理完毕，兜底路径 onModdedRoleAssigned 不再执行，
    // 彻底避免起义军/起义者/梦者/失忆等局中 RoleUtils.changeRole 误触小脑强制悍匪与诅咒。
    private static final java.util.concurrent.atomic.AtomicBoolean ROLES_CONFIRMED_THIS_GAME =
        new java.util.concurrent.atomic.AtomicBoolean(false);
    // 本局是否已正式开局（OnGameTrueStarted，安全时间结束之后）：兜底路径绝不在局中触发。
    private static final java.util.concurrent.atomic.AtomicBoolean GAME_TRUE_STARTED_THIS_GAME =
        new java.util.concurrent.atomic.AtomicBoolean(false);
    // 本局已收到过首次角色分配的玩家 UUID：兜底路径仅允许对玩家的首次开局分配生效，局中二次转职一律放行。
    private static final java.util.Set<UUID> INITIAL_ASSIGNED_THIS_GAME =
        java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 游戏结束时结算小脑惩罚：
     * 只遍历在线真实玩家（按 UUID 结算，不再扫计分板全部条目，根除假玩家/改名错罚），
     * 小脑次数 ≥ 所需次数 → 扣分、惩罚次数 +1、待执行次数 +1（存 cerebellum.json，可叠加），
     * 不在下局立即执行，等玩家下次成为杀手阵营角色时消耗。
     * 离线玩家的分数留在计分板，下次在线时某局结束自动结算。
     */
    private static void onGameEnd(net.minecraft.server.level.ServerLevel serverLevel, Object gameWorldComponent) {
        try {
            // 09-09 模式白名单：非 谋杀/职业轮选 模式整局不观察——不结算惩罚、不扣小脑次数、
            // 不做递进"干净回合"恢复，所有小脑状态原样保留到下一场观察局（惩罚保留）；
            // 本局内守卫照常清理，防 TEAMMATE_KILLS 等误杀标记残留到下一局。
            if (!isCerebellumTrackedMode(serverLevel)) {
                NpcAiMod.LOGGER.info("小脑榜：本局模式非 谋杀/职业轮选（{}），整局不观察——跳过结算，小脑状态保留",
                    modeIdentifierOf(serverLevel));
                clearRoundState();
                return;
            }
            MinecraftServer server = serverLevel.getServer();
            CerebellumSettings settings = CerebellumStorage.getSettings();
            int maxRequired = settings.getRequiredDeaths();
            if (maxRequired <= 0) return;
            boolean progressive = settings.isProgressiveEnabled();

            Scoreboard scoreboard = server.getScoreboard();
            Objective currentObj = scoreboard.getObjective("kgxnbang");
            Objective punishObj = scoreboard.getObjective("kgxnbang_punish");
            if (currentObj == null) return;

            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                try {
                    UUID uuid = player.getUUID();
                    ScoreAccess scoreAccess = scoreboard.getOrCreatePlayerScore(player, currentObj);
                    int score = scoreAccess.get();
                    // 递进模式：每人阈值独立（受惩罚递减、连续干净恢复）；正常模式：全员=设置值
                    int required = progressive
                        ? CerebellumStorage.getCurrentRequired(uuid, maxRequired)
                        : maxRequired;
                    if (score >= required) {
                        // 结算：减 required 次，惩罚次数 +1，待执行次数 +1
                        scoreAccess.set(score - required);
                        if (punishObj != null) {
                            ScoreAccess p = scoreboard.getOrCreatePlayerScore(player, punishObj);
                            p.set(p.get() + 1);
                        }
                        CerebellumStorage.settlePenalty(uuid, required);
                        if (progressive) {
                            // 递进模式：惩罚后阈值递减 1（最低 1），清零连续干净回合
                            CerebellumStorage.decreaseCurrentRequired(uuid, maxRequired);
                        }
                        NpcAiMod.LOGGER.info("小脑惩罚结算：{} 小脑次数 {} -> {}，惩罚次数+1，待执行+1{}",
                            player.getScoreboardName(), score, score - required,
                            progressive ? "，递进阈值 -> " + CerebellumStorage.getCurrentRequired(uuid, maxRequired) : "");
                    } else if (progressive) {
                        // 递进模式恢复机制：本局没小脑 → 连续干净回合 +1；达到恢复回合数 → 阈值恢复上一级
                        if (!XIAONAO_COUNTED_THIS_GAME.contains(uuid)) {
                            CerebellumStorage.tickCleanRound(uuid, maxRequired, settings.getRecoveryRounds());
                        } else {
                            CerebellumStorage.resetCleanRounds(uuid); // 本局小脑过：干净回合清零
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            clearRoundState();
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("Failed to settle cerebellum penalty at game end", e);
        }
    }

    /** 当前局 SRE 模式 id（仅日志用，取不到返回 "?"） */
    private static String modeIdentifierOf(net.minecraft.server.level.ServerLevel level) {
        try {
            SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(level);
            return comp != null && comp.gameMode != null && comp.gameMode.identifier != null
                ? comp.gameMode.identifier.toString() : "?";
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 清空一局内的小脑守卫（局末结算完成 / 非观察模式局早退共用，防残留到下局） */
    private static void clearRoundState() {
        TEAMMATE_KILLS.clear();
        CEREBELLUM_TRIGGERED_THIS_GAME.clear(); // 下局重新可触发
        XIAONAO_COUNTED_THIS_GAME.clear(); // 递进模式本局小脑标记，下局重新可触发
        CURSE_LAST_APPLY.clear();
        PENALTY_FITTERS.clear();
        ROLES_CONFIRMED_THIS_GAME.set(false);
        GAME_TRUE_STARTED_THIS_GAME.set(false);
        INITIAL_ASSIGNED_THIS_GAME.clear();
        DeathPushService.clearRound(); // 死亡推送的「每局每人一次」守卫，下局重新可推
    }

    /**
     * 游戏初始化（任何模式开局前必触发）：清空本局触发守卫，覆盖异常重启场景。
     */
    private static void onGameInitialize(net.minecraft.server.level.ServerLevel serverLevel,
                                         SREGameWorldComponent gameWorldComponent,
                                         java.util.List<ServerPlayer> readyPlayerList) {
        CEREBELLUM_TRIGGERED_THIS_GAME.clear();
        XIAONAO_COUNTED_THIS_GAME.clear();
        CURSE_LAST_APPLY.clear();
        PENALTY_FITTERS.clear();
        ROLES_CONFIRMED_THIS_GAME.set(false);
        GAME_TRUE_STARTED_THIS_GAME.set(false);
        INITIAL_ASSIGNED_THIS_GAME.clear();
        DeathPushService.clearRound();
    }

    /**
     * 角色分配确认前（addRole/给物品/给修饰符之前）：
     * 把待执行惩罚玩家的杀手身份在分配表里直接替换成悍匪，
     * 使开局物品/修饰符直接按悍匪身份给，不再先给原身份的物品。
     * 强制修饰符延后到分配流程结束后施加（基座 assignModifiers 会先清空全部修饰符再按概率随机给）。
     */
    private static void onBeforeAssignRole(net.minecraft.server.level.ServerLevel level,
                                           java.util.Map<net.minecraft.world.entity.player.Player,
                                               io.wifi.starrailexpress.api.SRERole> roleMap) {
        try {
            if (roleMap == null) return;
            ROLES_CONFIRMED_THIS_GAME.set(true);
            // 09-09 模式白名单：非 谋杀/职业轮选 局整局不观察——待执行惩罚不在本局消耗、
            // 不替换悍匪，原样保留到下一场观察局玩家随机到杀手时再执行
            if (!isCerebellumTrackedMode(level)) {
                NpcAiMod.LOGGER.info("小脑榜：本局非观察模式，跳过分配前悍匪替换（待执行惩罚保留）");
                return;
            }
            for (var it = roleMap.entrySet().iterator(); it.hasNext(); ) {
                var entry = it.next();
                net.minecraft.world.entity.player.Player p = entry.getKey();
                io.wifi.starrailexpress.api.SRERole role = entry.getValue();
                if (!(p instanceof ServerPlayer sp)) continue;
                // 仅"真杀手阵营"角色触发：杀手中立（isNeutralForKiller）与独赢中立不算。
                // 不用 SRE 的 isKillerTeamRoleStatic——它把杀手中立也算进杀手阵营，且还有 10 处全局调用点不能动。
                if (role == null || !isRealKillerRole(role)) continue;
                // 本局身份来自身份卡（直选写 ForcePlayerTeam / 自选写 FORCED_MODDED_ROLE_FLIP，
                // 管理员 forcerole 共用后者无法区分）：不算"随机到杀手"→ 不变悍匪、不消耗待执行，
                // 惩罚保留到玩家真正随机到杀手的那一把
                if (isCardForcedRole(sp.getUUID())) continue;
                if (CerebellumStorage.getPendingCount(sp.getUUID()) <= 0) continue;
                // 本局已触发过则跳过
                if (!CEREBELLUM_TRIGGERED_THIS_GAME.add(sp.getUUID())) continue;

                CerebellumStorage.consumePending(sp.getUUID());
                io.wifi.starrailexpress.api.SRERole gangster = resolveGangstersRole();
                if (gangster != null) {
                    entry.setValue(gangster); // 分配表直接替换成悍匪，后续 addRole/物品按悍匪给
                    NpcAiMod.LOGGER.info("小脑惩罚：{} 分配前直接将身份替换为悍匪（原 {}）",
                        sp.getName().getString(), role.identifier());
                    // 绑定一个钳工（镜像 occupation 1:1：随机到悍匪固定有钳工；已有钳工则跳过）
                    bindPenaltyFitterInMap(level, roleMap, sp);
                } else {
                    NpcAiMod.LOGGER.warn("小脑惩罚：{} 悍匪角色获取失败，本次不替换身份", sp.getName().getString());
                }
                // 施加强制修饰符：基座随机修饰符分配（assignModifiers）会先清空全部修饰符再按概率随机给，
                // 因此延后到分配流程结束后执行（此时清除残留并全量施加勾选的修饰符）
                MinecraftServer server = sp.getServer();
                if (server != null) {
                    server.execute(() -> applyForcedModifiers(sp));
                }
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("Failed to override role before assignment", e);
        }
    }

    /**
     * 兜底路径（仅限未走分配确认事件的其他模式，如部分 funny 模式，且仅在开局首次分配阶段生效）：
     * 玩家开局首次被分配杀手阵营角色时，立即强制悍匪 + 清除已有修饰符 + 施加勾选修饰符。
     * 局中转职（如起义军、反叛者、梦者、失忆患者等调用 RoleUtils.changeRole）一律不触发。
     */
    private static void onModdedRoleAssigned(ServerPlayer player, io.wifi.starrailexpress.api.SRERole role) {
        try {
            if (player == null || role == null) return;
            // 标准模式已在 OnGamePlayerRolesConfirm（onBeforeAssignRole）完成开局替换，
            // 或本局已进入正式对局（OnGameTrueStarted），兜底路径一律不再触发。
            if (ROLES_CONFIRMED_THIS_GAME.get() || GAME_TRUE_STARTED_THIS_GAME.get()) {
                return;
            }
            // 每名玩家仅开局首次角色分配允许进入兜底路径，后续任何局中转职（起义军/梦者/失忆等）直接跳过。
            if (!INITIAL_ASSIGNED_THIS_GAME.add(player.getUUID())) {
                return;
            }
            // 09-09 模式白名单：非 谋杀/职业轮选 局整局不观察——兜底惩罚路径同样跳过，
            // 待执行惩罚保留到观察局（主路径 onBeforeAssignRole 亦已同闸）
            if (!isCerebellumTrackedMode(player.level())) {
                return;
            }
            // 仅"真杀手阵营"角色触发（杀手中立/独赢中立不算；不用 SRE isKillerTeamRoleStatic，见 onBeforeAssignRole）
            if (!isRealKillerRole(role)) return;
            // 本局身份来自身份卡（直选/自选，与管理员的 FORCED_MODDED_ROLE_FLIP 共用表）：
            // 不算随机到杀手 → 不消耗待执行，惩罚保留
            if (isCardForcedRole(player.getUUID())) return;
            if (CerebellumStorage.getPendingCount(player.getUUID()) <= 0) return;
            // 本局已触发过则跳过（分配前主路径已处理，或 changeRole 重入本事件）
            if (!CEREBELLUM_TRIGGERED_THIS_GAME.add(player.getUUID())) return;

            // 先消耗待执行惩罚（再执行惩罚内容），防止重入时重复消耗
            CerebellumStorage.consumePending(player.getUUID());

            MinecraftServer server = player.getServer();
            if (server == null) return;
            // 玩家已离线则跳过
            if (server.getPlayerList().getPlayer(player.getUUID()) == null) {
                NpcAiMod.LOGGER.warn("小脑惩罚：{} 执行时已离线，惩罚内容跳过", player.getName().getString());
                return;
            }

            // 强制悍匪角色（多重兜底获取 + 命令兜底）
            io.wifi.starrailexpress.api.SRERole gangster = resolveGangstersRole();
            boolean roleChanged = false;
            if (gangster != null) {
                try {
                    org.agmas.noellesroles.utils.RoleUtils.changeRole(player, gangster);
                    roleChanged = true;
                    NpcAiMod.LOGGER.info("小脑惩罚：{} changeRole -> {}", player.getName().getString(), gangster.identifier());
                } catch (Exception e) {
                    NpcAiMod.LOGGER.error("小脑惩罚：{} changeRole 失败", player.getName().getString(), e);
                }
            }
            if (!roleChanged) {
                // 命令兜底（管理端 changeRole <玩家> gangsters 同路径）
                try {
                    executeCommand(server, "changeRole " + player.getName().getString() + " gangsters",
                        player.getName().getString());
                    roleChanged = true;
                    NpcAiMod.LOGGER.info("小脑惩罚：{} 通过命令强制悍匪成功", player.getName().getString());
                } catch (Exception e) {
                    NpcAiMod.LOGGER.error("小脑惩罚：{} 命令强制悍匪失败", player.getName().getString(), e);
                }
            }
            if (!roleChanged) {
                NpcAiMod.LOGGER.error("小脑惩罚：{} 悍匪角色获取与命令均失败，仅施加修饰符", player.getName().getString());
            }

            // 清除已有修饰符并施加勾选修饰符（延后到分配流程结束后，基座 assignModifiers 会先清空全部修饰符）
            server.execute(() -> applyForcedModifiers(player));
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("Failed to apply cerebellum punishment", e);
        }
    }

    /**
     * 清除玩家已有修饰符（覆盖原身份的修饰符）并施加勾选的惩罚修饰符。
     * 每环节独立 try-catch，一个失败不影响其他环节，并记录详细日志便于排查。
     */
    private static void applyForcedModifiers(ServerPlayer player) {
        try {
            org.agmas.harpymodloader.component.WorldModifierComponent wmc =
                org.agmas.harpymodloader.component.WorldModifierComponent.KEY.get(player.serverLevel());
            CerebellumSettings settings = CerebellumStorage.getSettings();
            // 记录当前惩罚设置，便于排查勾选是否已保存到服务端
            NpcAiMod.LOGGER.info("小脑惩罚执行：{} 当前惩罚设置 [诅咒={}, 高大={}, 晕血症={}, 纳税={}, 偏执={}, 沙哑={}]",
                player.getName().getString(),
                settings.isCursedEnabled(), settings.isTallEnabled(), settings.isHemophobiaEnabled(),
                settings.isTaxedEnabled(), settings.isParanoidEnabled(), settings.isHoarseEnabled());

            // 清除玩家身上已有的所有修饰符（覆盖原身份开局修饰符）
            try {
                java.util.Set<org.agmas.harpymodloader.modifiers.SREModifier> existing =
                    wmc.getModifiers(player.getUUID());
                for (org.agmas.harpymodloader.modifiers.SREModifier m :
                        new java.util.HashSet<>(existing)) {
                    wmc.removeModifier(player.getUUID(), m);
                    NpcAiMod.LOGGER.info("小脑惩罚：{} 清除原有修饰符 {}", player.getName().getString(), m.identifier());
                }
            } catch (Exception e) {
                NpcAiMod.LOGGER.error("小脑惩罚：{} 清除原有修饰符失败", player.getName().getString(), e);
            }

            int applied = 0;
            // 小脑诅咒：不施加基座 cursed 修饰符（击杀会继承），改为自制效果——
            // 每30s随机发光3s或失明5s，由周期 tick 驱动，击杀者不继承
            if (settings.isCursedEnabled()) {
                CURSE_LAST_APPLY.put(player.getUUID(), System.currentTimeMillis());
                applied++;
                NpcAiMod.LOGGER.info("小脑惩罚：{} 启用自制小脑诅咒（30s周期随机发光/失明）", player.getName().getString());
            }
            if (settings.isTallEnabled() && applyModifier(wmc, player, CerebellumSettings.MOD_TALL)) applied++;
            if (settings.isHemophobiaEnabled() && applyModifier(wmc, player, CerebellumSettings.MOD_HEMOPHOBIA)) applied++;
            if (settings.isTaxedEnabled() && applyModifier(wmc, player, CerebellumSettings.MOD_TAXED)) applied++;
            if (settings.isParanoidEnabled() && applyModifier(wmc, player, CerebellumSettings.MOD_PARANOID)) applied++;
            if (settings.isHoarseEnabled() && applyModifier(wmc, player, CerebellumSettings.MOD_HOARSE)) applied++;

            player.sendSystemMessage(Component.literal("§c小脑惩罚执行：你已被变为杀手阵营角色"
                + (applied > 0 ? "，并受到惩罚修饰" : "")));
            NpcAiMod.LOGGER.info("小脑惩罚执行：{} 修饰符施加 {} 个，剩余待执行 {}",
                player.getName().getString(), applied,
                CerebellumStorage.getPendingCount(player.getUUID()));
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("小脑惩罚：{} 修饰符施加失败", player.getName().getString(), e);
        }
    }

    /**
     * 本局已受小脑惩罚的玩家：基座随机分配的修饰符（ModifierAssigned 事件）出现时立即移除，
     * 并补齐缺失的强制修饰符。施加强制修饰符也会触发本事件，但强制集合内的放行。
     */
    private static void onModifierAssigned(net.minecraft.world.entity.player.Player player,
                                           org.agmas.harpymodloader.modifiers.SREModifier modifier) {
        try {
            if (player == null || modifier == null || modifier.identifier() == null) return;
            if (!(player instanceof ServerPlayer sp)) return;
            if (!CEREBELLUM_TRIGGERED_THIS_GAME.contains(sp.getUUID())) return;
            if (isForcedModifier(modifier.identifier())) return; // 强制修饰符放行
            // 随机分配的修饰符立即移除，并确保强制修饰符完整
            org.agmas.harpymodloader.component.WorldModifierComponent wmc =
                org.agmas.harpymodloader.component.WorldModifierComponent.KEY.get(sp.level());
            wmc.removeModifier(sp.getUUID(), modifier);
            NpcAiMod.LOGGER.info("小脑惩罚：{} 移除随机分配的修饰符 {}", sp.getName().getString(), modifier.identifier());
            ensureForcedModifiers(sp);
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("小脑惩罚：拦截随机修饰符异常", e);
        }
    }

    /**
     * 持续确保玩家的修饰符集合 = 当前勾选的惩罚修饰符集合：
     * 移除所有不在勾选集合内的修饰符，补上缺失的勾选修饰符。
     * 无提示消息，由事件与周期 tick 调用，保证最终状态正确。
     */
    private static void ensureForcedModifiers(ServerPlayer sp) {
        try {
            if (sp == null || sp.getServer() == null) return;
            org.agmas.harpymodloader.component.WorldModifierComponent wmc =
                org.agmas.harpymodloader.component.WorldModifierComponent.KEY.get(sp.serverLevel());
            CerebellumSettings settings = CerebellumStorage.getSettings();
            java.util.Set<org.agmas.harpymodloader.modifiers.SREModifier> current =
                wmc.getModifiers(sp.getUUID());
            // 移除不在勾选集合内的修饰符（随机分配的残留）
            for (org.agmas.harpymodloader.modifiers.SREModifier m : new java.util.HashSet<>(current)) {
                if (m.identifier() == null) continue;
                if (!isForcedModifier(m.identifier())) {
                    wmc.removeModifier(sp.getUUID(), m);
                    NpcAiMod.LOGGER.info("小脑惩罚：{} 清理非强制修饰符 {}", sp.getName().getString(), m.identifier());
                }
            }
            // 补上缺失的勾选修饰符（全量确保；诅咒为自制效果，无需 HML 修饰符）
            applyModifier(wmc, sp, CerebellumSettings.MOD_TALL, settings.isTallEnabled());
            applyModifier(wmc, sp, CerebellumSettings.MOD_HEMOPHOBIA, settings.isHemophobiaEnabled());
            applyModifier(wmc, sp, CerebellumSettings.MOD_TAXED, settings.isTaxedEnabled());
            applyModifier(wmc, sp, CerebellumSettings.MOD_PARANOID, settings.isParanoidEnabled());
            applyModifier(wmc, sp, CerebellumSettings.MOD_HOARSE, settings.isHoarseEnabled());
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("小脑惩罚：确保强制修饰符异常", e);
        }
    }

    /** 该修饰符 ID 是否为当前勾选的惩罚修饰符（诅咒为自制效果，不在 HML 修饰符集合内） */
    private static boolean isForcedModifier(ResourceLocation id) {
        CerebellumSettings settings = CerebellumStorage.getSettings();
        return (settings.isTallEnabled() && CerebellumSettings.MOD_TALL.equals(id))
            || (settings.isHemophobiaEnabled() && CerebellumSettings.MOD_HEMOPHOBIA.equals(id))
            || (settings.isTaxedEnabled() && CerebellumSettings.MOD_TAXED.equals(id))
            || (settings.isParanoidEnabled() && CerebellumSettings.MOD_PARANOID.equals(id))
            || (settings.isHoarseEnabled() && CerebellumSettings.MOD_HOARSE.equals(id));
    }

    /** 施加单个修饰符（若启用），未注册时跳过并记录日志 */
    private static void applyModifier(org.agmas.harpymodloader.component.WorldModifierComponent wmc,
                                      ServerPlayer player, ResourceLocation id, boolean enabled) {
        if (!enabled) return;
        try {
            org.agmas.harpymodloader.modifiers.SREModifier mod =
                org.agmas.harpymodloader.modifiers.HMLModifiers.getModifier(id);
            if (mod == null) {
                NpcAiMod.LOGGER.warn("小脑惩罚：修饰符 {} 未注册，已跳过", id);
                return;
            }
            wmc.addModifier(player.getUUID(), mod);
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("小脑惩罚：修饰符 {} 施加异常", id, e);
        }
    }

    /**
     * 小脑惩罚只对"真杀手阵营"角色生效：canUseKiller 且非对杀手中立。
     * 杀手中立（isNeutralForKiller，如杀手中立卡指定）与独赢中立都不算——
     * 不用 SRE 的 isKillerTeamRoleStatic（它把杀手中立也算进杀手阵营，且全局 10 处调用点不能动）。
     */
    private static boolean isRealKillerRole(io.wifi.starrailexpress.api.SRERole role) {
        return role != null && role.canUseKiller() && !role.isNeutralForKiller();
    }

    /**
     * 本局身份是否来自身份卡（直选写 ForcePlayerTeam / 自选写 FORCED_MODDED_ROLE_FLIP；
     * 管理员 /cowboy forcerole 与自选共用 FORCED_MODDED_ROLE_FLIP，技术上无法区分，同样豁免）。
     * 两张表在 SREMurderGameMode.assignRole 的 L165-168 才清空，本类两个回调（OnGamePlayerRolesConfirm
     * / 开局 ModdedRoleAssigned）执行时都还能查到；游戏内 changeRole 时表已清空 → 查不到 → 视为随机。
     */
    private static boolean isCardForcedRole(UUID uuid) {
        return org.agmas.harpymodloader.Harpymodloader.FORCED_MODDED_ROLE_FLIP.containsKey(uuid)
            || org.agmas.harpymodloader.modded_murder.PlayerRoleWeightManager.ForcePlayerTeam.containsKey(uuid);
    }

    /**
     * 获取悍匪角色（多重兜底）：
     * 1. 注册表按完整 ID 查询（noellesroles:gangsters）
     * 2. 遍历注册表匹配 path 为 gangsters 的角色
     * 3. ModRoles.GANGSTERS 静态字段（可能被其他 mod 替换，放最后）
     */
    private static io.wifi.starrailexpress.api.SRERole resolveGangstersRole() {
        try {
            io.wifi.starrailexpress.api.SRERole role = org.agmas.noellesroles.utils.RoleUtils.getRole(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("noellesroles", "gangsters"));
            if (role != null) return role;
        } catch (Exception e) {
            NpcAiMod.LOGGER.warn("小脑惩罚：注册表查询悍匪角色异常", e);
        }
        try {
            for (io.wifi.starrailexpress.api.SRERole r : io.wifi.starrailexpress.api.TMMRoles.ROLES.values()) {
                if (r.identifier() != null
                    && ("gangsters".equalsIgnoreCase(r.identifier().getPath())
                        || "noellesroles:gangsters".equalsIgnoreCase(r.identifier().toString()))) {
                    return r;
                }
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.warn("小脑惩罚：遍历注册表查找悍匪角色异常", e);
        }
        try {
            return org.agmas.noellesroles.role.ModRoles.GANGSTERS;
        } catch (Exception e) {
            NpcAiMod.LOGGER.warn("小脑惩罚：ModRoles.GANGSTERS 获取失败", e);
        }
        return null;
    }

    /**
     * 获取钳工角色（多重兜底）：
     * 1. 注册表按完整 ID 查询（noellesroles:fitter）
     * 2. 遍历注册表匹配 path 为 fitter 的角色
     * 3. ModRoles.FITTER 静态字段（可能被其他 mod 替换，放最后）
     */
    private static io.wifi.starrailexpress.api.SRERole resolveFitterRole() {
        try {
            io.wifi.starrailexpress.api.SRERole role = org.agmas.noellesroles.utils.RoleUtils.getRole(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("noellesroles", "fitter"));
            if (role != null) return role;
        } catch (Exception e) {
            NpcAiMod.LOGGER.warn("小脑惩罚：注册表查询钳工角色异常", e);
        }
        try {
            for (io.wifi.starrailexpress.api.SRERole r : io.wifi.starrailexpress.api.TMMRoles.ROLES.values()) {
                if (r.identifier() != null
                    && ("fitter".equalsIgnoreCase(r.identifier().getPath())
                        || "noellesroles:fitter".equalsIgnoreCase(r.identifier().toString()))) {
                    return r;
                }
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.warn("小脑惩罚：遍历注册表查找钳工角色异常", e);
        }
        try {
            return org.agmas.noellesroles.role.ModRoles.FITTER;
        } catch (Exception e) {
            NpcAiMod.LOGGER.warn("小脑惩罚：ModRoles.FITTER 获取失败", e);
        }
        return null;
    }

    /**
     * 小脑变悍匪 → 绑定钳工（Path A：分配表内直接替换一名好人为钳工，保持阵营计数不变）。
     * 镜像 occupation 1:1 不变式：仅当分配表内钳工数 < 悍匪数 时才绑定——正常随机到悍匪的情形，
     * 基座已按 occupation 绑过钳工，此处不会重复绑定；绑定钳工由 grantPenaltyFitterCoin 发 50 金币。
     */
    private static void bindPenaltyFitterInMap(net.minecraft.server.level.ServerLevel level,
                                               java.util.Map<net.minecraft.world.entity.player.Player,
                                                   io.wifi.starrailexpress.api.SRERole> roleMap,
                                               net.minecraft.server.level.ServerPlayer penalized) {
        try {
            int gangsters = 0, fitters = 0;
            for (io.wifi.starrailexpress.api.SRERole r : roleMap.values()) {
                if (r == null || r.identifier() == null) continue;
                String path = r.identifier().getPath();
                if ("gangsters".equalsIgnoreCase(path)) gangsters++;
                else if ("fitter".equalsIgnoreCase(path)) fitters++;
            }
            if (fitters >= gangsters) return; // 已有匹配钳工（正常 occupation 或已绑定过）
            io.wifi.starrailexpress.api.SRERole fitter = resolveFitterRole();
            if (fitter == null) return;
            java.util.List<net.minecraft.world.entity.player.Player> candidates = new java.util.ArrayList<>();
            for (var entry : roleMap.entrySet()) {
                net.minecraft.world.entity.player.Player p = entry.getKey();
                if (p.equals(penalized)) continue;
                io.wifi.starrailexpress.api.SRERole role = entry.getValue();
                if (role == null || role.identifier() == null || !role.isInnocent()) continue;
                if ("fitter".equalsIgnoreCase(role.identifier().getPath())) continue;
                candidates.add(p);
            }
            if (candidates.isEmpty()) return;
            net.minecraft.world.entity.player.Player chosen =
                candidates.get(level.getRandom().nextInt(candidates.size()));
            roleMap.put(chosen, fitter);
            PENALTY_FITTERS.add(chosen.getUUID());
            NpcAiMod.LOGGER.info("小脑惩罚：{} 变悍匪，绑定钳工 {}", penalized.getName().getString(), chosen.getName().getString());
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("小脑惩罚：绑定钳工异常", e);
        }
    }

    /**
     * 兜底（Path B：未走分配表确认事件的其他模式，funny 模式等）：小脑惩罚本局已触发且场上无钳工时，
     * 随机一名好人 changeRole 为钳工并标记（50 金币随后由 grantPenaltyFitterCoin 发放）。
     */
    private static void ensurePenaltyFitter(net.minecraft.server.level.ServerLevel level) {
        try {
            GAME_TRUE_STARTED_THIS_GAME.set(true);
            if (CEREBELLUM_TRIGGERED_THIS_GAME.isEmpty()) return;
            io.wifi.starrailexpress.cca.SREGameWorldComponent comp =
                io.wifi.starrailexpress.cca.SREGameWorldComponent.KEY.get(level);
            for (net.minecraft.server.level.ServerPlayer p : level.getServer().getPlayerList().getPlayers()) {
                io.wifi.starrailexpress.api.SRERole role = comp.getRole(p);
                if (role != null && role.identifier() != null
                    && "fitter".equalsIgnoreCase(role.identifier().getPath())) return;
            }
            io.wifi.starrailexpress.api.SRERole fitter = resolveFitterRole();
            if (fitter == null) return;
            java.util.List<net.minecraft.server.level.ServerPlayer> candidates = new java.util.ArrayList<>();
            for (net.minecraft.server.level.ServerPlayer p : level.getServer().getPlayerList().getPlayers()) {
                if (CEREBELLUM_TRIGGERED_THIS_GAME.contains(p.getUUID())) continue;
                if (comp.isInnocent(p)) candidates.add(p);
            }
            if (candidates.isEmpty()) return;
            net.minecraft.server.level.ServerPlayer chosen =
                candidates.get(level.getRandom().nextInt(candidates.size()));
            org.agmas.noellesroles.utils.RoleUtils.changeRole(chosen, fitter);
            PENALTY_FITTERS.add(chosen.getUUID());
            NpcAiMod.LOGGER.info("小脑惩罚：兜底绑定钳工 {}", chosen.getName().getString());
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("小脑惩罚：兜底绑定钳工异常", e);
        }
    }

    /**
     * 小脑惩罚绑定生成的钳工：角色分配/变更落定为钳工的一刻发 50 金币（仅一次）。
     * 正常刷新生成的钳工不在 PENALTY_FITTERS 中，不会获得金币。
     */
    private static void grantPenaltyFitterCoin(net.minecraft.server.level.ServerPlayer player,
                                               io.wifi.starrailexpress.api.SRERole role) {
        try {
            if (player == null || role == null || role.identifier() == null) return;
            if (!PENALTY_FITTERS.contains(player.getUUID())) return;
            if (!"fitter".equalsIgnoreCase(role.identifier().getPath())) return;
            PENALTY_FITTERS.remove(player.getUUID());
            io.wifi.starrailexpress.cca.SREPlayerShopComponent shop =
                io.wifi.starrailexpress.cca.SREPlayerShopComponent.KEY.get(player);
            if (shop != null) {
                shop.award(50, LedgerCategory.MODIFIER_EFFECT);
                NpcAiMod.LOGGER.info("小脑惩罚：绑定钳工 {} 开局获得 50 金币", player.getName().getString());
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("小脑惩罚：发放钳工金币异常", e);
        }
    }

    /** 施加单个修饰符（未注册时跳过并记录日志），返回是否成功施加 */
    private static boolean applyModifier(org.agmas.harpymodloader.component.WorldModifierComponent wmc,
                                         ServerPlayer player, ResourceLocation id) {
        try {
            org.agmas.harpymodloader.modifiers.SREModifier mod =
                org.agmas.harpymodloader.modifiers.HMLModifiers.getModifier(id);
            if (mod == null) {
                NpcAiMod.LOGGER.warn("小脑惩罚：修饰符 {} 未注册，已跳过", id);
                return false;
            }
            wmc.addModifier(player.getUUID(), mod);
            return true;
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("小脑惩罚：修饰符 {} 施加异常", id, e);
            return false;
        }
    }

    /**
     * 小脑榜/小脑惩罚模式白名单（09-09 需求 2）：只有 谋杀（murder）+ 职业轮选（role_rotation）
     * 两种模式才观察小脑——局内任何形式的小脑（错杀好人/杀手互杀/手雷互杀/好人互脑）都不在
     * 其他模式计数；局末结算、递进恢复同样跳过，待执行惩罚原样保留到下一场观察局再消耗
     * （赌徒/邪恶战争等其他模式开局的整局 = 小脑系统不观察）。
     * 直接读 SREGameWorldComponent 的 public gameMode 字段，不用 getGameMode()——
     * 它在 gameMode==null 时兜底返回 MURDER，会把"未开局/模式已清空"误判成谋杀局；
     * 拿不到模式（非列车局内）→ false，保守不观察。
     */
    private static boolean isCerebellumTrackedMode(SREGameWorldComponent comp) {
        try {
            if (comp == null || comp.gameMode == null || comp.gameMode.identifier == null) return false;
            return comp.gameMode.identifier.equals(SREGameModes.MURDER_ID);
        } catch (Throwable t) {
            return false; // 拿不到模式一律不观察（保守）
        }
    }

    private static boolean isCerebellumTrackedMode(Level level) {
        try {
            return isCerebellumTrackedMode(level == null ? null : SREGameWorldComponent.KEY.get(level));
        } catch (Throwable t) {
            return false; // 组件/模式异常一律不观察（保守）
        }
    }

    private static boolean isCerebellumTrackedMode(ServerPlayer player) {
        return player != null && isCerebellumTrackedMode(player.level());
    }

    private static void onPlayerDeath(Player victim, ResourceLocation deathReason) {
        if (!(victim instanceof ServerPlayer serverVictim)) return;
        MinecraftServer server = serverVictim.getServer();
        if (server == null) return;

        // 网站宣传推送（09-17）：任何死亡都推，每局每人一次，末行可点击跳转小网站。
        // 放在方法最前面 + 自带 try/catch：后面的补偿/小脑逻辑怎么走都不影响这条推送，
        // 这条推送失败也绝不打断补偿/小脑
        DeathPushService.pushOnDeath(serverVictim);

        String reasonStr = deathReason != null ? deathReason.toString() : "";

        // 被队友误杀：由 OnPlayerKilledPlayer 标记，死亡时匹配"被队友误杀"补偿规则
        if (TEAMMATE_KILLS.remove(serverVictim.getUUID())) {
            reasonStr = "western_cowboy:teammate_kill";
        }

        // 补偿规则
        for (CompensationRule rule : CompensationStorage.getAll()) {
            if (!reasonStr.equals(rule.getDeathReason())) continue;

            CompensationStorage.incrementDeathCount(serverVictim.getUUID());
            int count = CompensationStorage.getDeathCount(serverVictim.getUUID());
            if (count >= rule.getRequiredDeaths()) {
                for (CompensationRule.CommandEntry entry : rule.getCommands()) {
                    executeCommand(server, entry.command, serverVictim.getName().getString());
                }
                CompensationStorage.resetDeathCount(serverVictim.getUUID());
            }
        }

        // 小脑死亡（错杀好人）：SRE 将误杀者以 shot_innocent 处死，
        // 因此因小脑死亡的 victim 就是小脑玩家 → 小脑次数 +1
        CerebellumSettings settings = CerebellumStorage.getSettings();
        if (settings.isWrongKillInnocentEnabled()
            && ("noellesroles:shot_innocent".equals(reasonStr) || "starrailexpress:shot_innocent".equals(reasonStr))
            && isCerebellumTrackedMode(serverVictim)) { // 09-09：只计谋杀/职业轮选模式
            // 恋人修饰符豁免：有恋人修饰符者小脑别人不增加次数（恋人"真爱"免罚）
            if (hasLoverModifier(serverVictim)) {
                PlayerPendingTracker.takeLastXiaoNaoVictim(serverVictim.getUUID()); // 丢弃待补记录
                NpcAiMod.LOGGER.info("小脑榜：{} 有恋人修饰符，豁免本次小脑计数", serverVictim.getName().getString());
            } else {
                // 被小脑玩家：OnTeammateKilledTeammate 先于 shot_innocent 处死触发，取其中记录的受害者 UUID/名
                UUID victimUuid = PlayerPendingTracker.takeLastXiaoNaoVictim(serverVictim.getUUID());
                String victimName = null;
                if (victimUuid != null) {
                    ServerPlayer victimPlayer = server.getPlayerList().getPlayer(victimUuid);
                    victimName = victimPlayer != null ? victimPlayer.getName().getString()
                        : CerebellumStorage.getBeCerebellumedName(victimUuid);
                }
                CerebellumStorage.incrementDeathCount(serverVictim.getUUID());
                incrementCerebellumScore(server, serverVictim);
                XIAONAO_COUNTED_THIS_GAME.add(serverVictim.getUUID()); // 递进模式：本局小脑过
                CerebellumDetailStore.add(serverVictim.getUUID(), serverVictim.getName().getString(),
                    CerebellumDetailStore.KIND_CIVILIAN_SELF_KILL, victimUuid, victimName);
                // 被脑榜统一写入点：每日重置检查 + 被脑计数 +1 + 被脑榜计分板 +1 + 自动补偿（每日一次）
                onBeCerebellumed(server, victimUuid, victimName);
                NpcAiMod.LOGGER.info("小脑榜：{} 因小脑死亡（shot_innocent），小脑次数 +1，被小脑玩家={}",
                    serverVictim.getName().getString(), victimName == null ? "未知" : victimName);
                // 单次小脑立即惩罚（与累计次数/待执行惩罚独立）：扣除当日身份卡可用次数
                applyCardUsePenalty(serverVictim);
            }
        } else if (settings.isWrongKillInnocentEnabled() && reasonStr.contains("innocent")) {
            NpcAiMod.LOGGER.info("小脑榜：检测到 innocent 死亡原因但未匹配：{}（victim={}）", reasonStr, serverVictim.getName().getString());
        }
    }

    // 注意：SRE 事件签名是 (victim, killer, reason) —— killer 是击杀者，victim 是死者
    private static void onPlayerKilledPlayer(ServerPlayer victim, ServerPlayer killer, OnPlayerKilledPlayer.DeathReason reason) {
        if (killer == null || victim == null) return;
        MinecraftServer server = killer.getServer();
        if (server == null) return;

        CerebellumSettings settings = CerebellumStorage.getSettings();
        if (killer == victim) return;

        SREGameWorldComponent world = SREGameWorldComponent.KEY.get(killer.level());

        // 队友误杀判定：好人杀好人 或 杀手杀杀手（中立不算）
        boolean killerIsKiller = world.isKillerTeam(killer);
        boolean victimIsKiller = world.isKillerTeam(victim);
        boolean killerIsInnocent = world.isInnocent(killer);
        boolean victimIsInnocent = world.isInnocent(victim);
        boolean sameSide = (killerIsKiller && victimIsKiller) || (killerIsInnocent && victimIsInnocent);
        if (sameSide) {
            TEAMMATE_KILLS.add(victim.getUUID());
        }

        // 好人互脑（脑人击杀被脑好人）：被脑玩家计数需等击杀者小脑死亡（shot_innocent 处死）确认后
        // 在 onPlayerDeath 计入——这里先记录击杀者→被击杀者。必须在 onPlayerKilledPlayer 记录：
        // 本事件先于 SRE 的 OnTeammateKilledTeammate 触发，而 SRE XiaoNaoHandler 注册更早，
        // 其处死可能先于 OnTeammateKilledTeammate 里的记录执行，不提前记录则处死时取不到被脑玩家。
        if (killerIsInnocent && victimIsInnocent && isCerebellumTrackedMode(killer)) {
            PlayerPendingTracker.recordXiaoNaoVictim(killer.getUUID(), victim.getUUID());
            NpcAiMod.LOGGER.info("小脑榜：好人互脑 {} 击杀 {}，待击杀者小脑死亡后计被脑玩家",
                killer.getName().getString(), victim.getName().getString());
        }

        if (!killerIsKiller || !victimIsKiller) return;

        boolean shouldCount = false;
        if (settings.isKillerTeamKillNoGrenadeEnabled() && reason != OnPlayerKilledPlayer.DeathReason.GRENADE) {
            shouldCount = true;
        }
        if (settings.isKillerTeamKillGrenadeOnlyEnabled() && reason == OnPlayerKilledPlayer.DeathReason.GRENADE) {
            shouldCount = true;
        }

        if (shouldCount && isCerebellumTrackedMode(killer)) { // 09-09：只计谋杀/职业轮选模式
            // 恋人修饰符豁免：有修饰符的杀手击杀队友也不计算
            if (hasLoverModifier(killer)) {
                NpcAiMod.LOGGER.info("小脑榜：杀手 {} 有恋人修饰符，豁免本次小脑计数", killer.getName().getString());
            } else {
                // 杀手互杀/手雷互杀：击杀者（killer）小脑次数 +1，被小脑玩家=被击杀的队友
                CerebellumStorage.incrementDeathCount(killer.getUUID());
                incrementCerebellumScore(server, killer);
                XIAONAO_COUNTED_THIS_GAME.add(killer.getUUID()); // 递进模式：本局小脑过
                String kind = reason == OnPlayerKilledPlayer.DeathReason.GRENADE
                    ? CerebellumDetailStore.KIND_KILLER_TEAMKILL_GRENADE
                    : CerebellumDetailStore.KIND_KILLER_TEAMKILL;
                CerebellumDetailStore.add(killer.getUUID(), killer.getName().getString(), kind,
                    victim.getUUID(), victim.getName().getString());
                onBeCerebellumed(server, victim.getUUID(), victim.getName().getString());
                NpcAiMod.LOGGER.info("小脑榜：杀手互杀 {} 击杀 {}，killer 小脑 +1", killer.getName().getString(), victim.getName().getString());
                // 单次小脑立即惩罚（与累计次数/待执行惩罚独立）：扣除当日身份卡可用次数
                applyCardUsePenalty(killer);
            }
        }
    }

    /**
     * 单次小脑立即惩罚：扣除玩家当日身份卡（阵营卡）可用次数。
     *
     * <p>与 {@link CerebellumStorage} 的累计次数/待执行惩罚完全独立：每触发一次小脑
     * （错杀好人或杀手互杀，且未被恋人豁免）就执行一次；扣除量由管理端
     * {@code cardUsePenaltyAmount} 设置，点击开关为 {@code cardUsePenaltyEnabled}。
     * 次数由 Mike 的 habitrain-lottery 每日阵营卡配额统一管理（含突破上限卡带来的额外次数），
     * 已为 0 时不会扣成负数。这里只调用对方 1.2.1 的公开类/方法，不修改对方仓库。
     * </p>
     */
    private static void applyCardUsePenalty(ServerPlayer player) {
        if (player == null) return;
        CerebellumSettings settings = CerebellumStorage.getSettings();
        if (!settings.isCardUsePenaltyEnabled()) return;
        int amount = settings.getCardUsePenaltyAmount();
        if (amount <= 0) return;
        int deducted;
        try {
            deducted = FactionCardQuotaService.deduct(player, amount);
        } catch (Throwable failure) {
            NpcAiMod.LOGGER.warn("小脑惩罚：扣除 {} 身份卡次数失败", player.getName().getString(), failure);
            return;
        }
        if (deducted <= 0) {
            NpcAiMod.LOGGER.info("小脑惩罚：{} 今日身份卡次数已为 0，本次无可扣除", player.getName().getString());
            return;
        }
        int remaining = FactionCardQuotaService.remaining(player);
        player.sendSystemMessage(Component.literal(
            "§c小脑惩罚：今日身份卡使用次数 -" + deducted + "（剩余 " + remaining + " 次）"));
        NpcAiMod.LOGGER.info("小脑惩罚：{} 身份卡次数 -{}（剩余 {}）",
            player.getName().getString(), deducted, remaining);
    }

    /**
     * 小脑次数 +1（以计分板当前分数为基准，不再覆盖计分板）：
     * 游戏开始前的惩罚扣分不会被这里覆盖回去。
     */
    private static void incrementCerebellumScore(MinecraftServer server, Player player) {
        Scoreboard scoreboard = server.getScoreboard();
        Objective objective = scoreboard.getObjective("kgxnbang");
        if (objective == null) {
            objective = scoreboard.addObjective(
                "kgxnbang",
                net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                Component.literal("小脑榜"),
                net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER,
                false,
                null
            );
        }
        ScoreAccess access = scoreboard.getOrCreatePlayerScore(
            net.minecraft.world.scores.ScoreHolder.forNameOnly(player.getScoreboardName()),
            objective
        );
        access.set(access.get() + 1); // 计分板权威：读当前分数 +1，惩罚扣分保留
        // 惩罚次数不动（计分板权威）
    }

    /**
     * 被脑榜统一写入点（09-01）：每日清空检查 → 被脑计数 +1（跨天自动归零）→
     * 被脑榜计分板（kgxnbang_becerebellumed，管理员可调）+1 → 自动补偿检查（每日一次）。
     * 两处小脑死亡路径（shot_innocent / 杀手互杀）与 JOIN 兜底共用，幂等。
     */
    private static void onBeCerebellumed(MinecraftServer server, UUID victimUuid, String victimName) {
        if (victimUuid == null) return;
        // 跨天惰性清空被脑次数（返回 true 表示本次发生重置 → 顺带清空计分板）
        if (CerebellumStorage.ensureBeDailyReset()) {
            clearBeScoreboard(server);
        }
        CerebellumStorage.incrementBeCerebellumedCount(victimUuid, victimName);
        incrementBeCerebellumedScore(server, victimUuid, victimName);
        // 自动补偿：被脑次数 ≥ 阈值且今日未发 → 发一次补偿邮箱（被脑 4 次阈值 2 不会发第二次）
        NpcAiMod.checkAutoCompensation(server, victimUuid);
    }

    /**
     * 被脑榜计分板（kgxnbang_becerebellumed，显示名「被脑榜」）+1：
     * 与 kgxnbang（小脑榜）同机制，ScoreHolder.forNameOnly(玩家名)，离线玩家也能记名。
     */
    private static void incrementBeCerebellumedScore(MinecraftServer server, UUID victimUuid, String victimName) {
        if (server == null || victimUuid == null) return;
        Scoreboard scoreboard = server.getScoreboard();
        Objective objective = scoreboard.getObjective("kgxnbang_becerebellumed");
        if (objective == null) {
            objective = scoreboard.addObjective(
                "kgxnbang_becerebellumed",
                net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                Component.literal("被脑榜"),
                net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER,
                false,
                null
            );
        }
        String name = victimName != null && !victimName.isEmpty() ? victimName : victimUuid.toString().substring(0, 8);
        ScoreAccess access = scoreboard.getOrCreatePlayerScore(
            net.minecraft.world.scores.ScoreHolder.forNameOnly(name), objective);
        access.set(access.get() + 1); // 计分板权威：读当前分数 +1（管理员调整的分数保留基准）
    }

    /** 被脑榜每日清空：被脑次数归零时顺带把计分板全部条目清零（JOIN 兜底与统一写入点共用） */
    public static void clearBeScoreboard(MinecraftServer server) {
        if (server == null) return;
        Scoreboard scoreboard = server.getScoreboard();
        Objective objective = scoreboard.getObjective("kgxnbang_becerebellumed");
        if (objective == null) return;
        for (net.minecraft.world.scores.PlayerScoreEntry entry : scoreboard.listPlayerScores(objective)) {
            ScoreAccess access = scoreboard.getOrCreatePlayerScore(
                net.minecraft.world.scores.ScoreHolder.forNameOnly(entry.owner()), objective);
            access.set(0);
        }
        NpcAiMod.LOGGER.info("被脑榜：每日重置，被脑次数与计分板已清空");
    }

    /**
     * 恋人修饰符检查：有恋人修饰符者小脑别人不增加次数（含杀手击杀队友）。
     * 恋人修饰符由基座 mod 注册（identifier 含 lover，如 noellesroles:lover）。
     */
    private static boolean hasLoverModifier(ServerPlayer player) {
        if (player == null || player.level() == null) return false;
        try {
            org.agmas.harpymodloader.component.WorldModifierComponent wmc =
                org.agmas.harpymodloader.component.WorldModifierComponent.KEY.get(player.level());
            for (org.agmas.harpymodloader.modifiers.SREModifier m : wmc.getModifiers(player.getUUID())) {
                net.minecraft.resources.ResourceLocation id = m.identifier();
                if (id != null && id.toString().contains("lover")) return true;
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.warn("小脑榜：恋人修饰符检查异常（{}）", player.getName().getString(), e);
        }
        return false;
    }

    private static void executeCommand(MinecraftServer server, String command, String playerName) {
        if (server == null || command == null || command.trim().isEmpty()) return;
        String processed = command.replace("{player}", playerName);
        net.minecraft.commands.CommandSourceStack source = server.createCommandSourceStack()
            .withSuppressedOutput()
            .withPermission(4);
        server.getCommands().performPrefixedCommand(source, processed);
    }
}
