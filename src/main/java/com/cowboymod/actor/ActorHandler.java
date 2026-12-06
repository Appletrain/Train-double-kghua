package com.cowboymod.actor;

import com.cowboymod.CowboyMod;
import com.cowboymod.actor.item.ActorItems;
import com.cowboymod.actor.network.ActorAudiencePayload;
import com.cowboymod.actor.network.ActorDisguisePayload;
import com.cowboymod.actor.network.ActorKillerDisguisePayload;
import io.wifi.starrailexpress.api.RoleSkill;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.SREConfig;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import io.wifi.starrailexpress.game.GameConstants;
import io.wifi.starrailexpress.event.AllowGameEnd;
import io.wifi.starrailexpress.event.AllowPlayerDeathWithKiller;
import io.wifi.starrailexpress.event.OnGameEnd;
import io.wifi.starrailexpress.event.OnGameStarted;
import io.wifi.starrailexpress.event.OnGameTrueStarted;
import io.wifi.starrailexpress.event.OnKillPlayerTriggered;
import io.wifi.starrailexpress.event.OnPlayerDeathWithKiller;
import io.wifi.starrailexpress.event.ShouldGiveKillerBalance;
import io.wifi.starrailexpress.game.GameUtils;
import io.wifi.starrailexpress.game.GameUtils.WinStatus;
import io.wifi.starrailexpress.index.TMMItems;
import io.wifi.starrailexpress.util.SREItemUtils;
import io.wifi.starrailexpress.util.TrueFalseResult;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.agmas.harpymodloader.component.WorldModifierComponent;
import org.agmas.harpymodloader.events.ModdedRoleAssigned;
import org.agmas.harpymodloader.events.ModifierAssigned;
import org.agmas.harpymodloader.events.ModifierRemoved;
import org.agmas.harpymodloader.events.OnGamePlayerRolesConfirm;
import org.agmas.harpymodloader.modifiers.SREModifier;
import org.agmas.noellesroles.Noellesroles;
import org.agmas.noellesroles.role.ModRoles;
import org.agmas.noellesroles.utils.RoleUtils;
import pro.fazeclan.river.stupid_express.StupidExpress;
import pro.fazeclan.river.stupid_express.constants.SERoles;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 「演员」状态机核心（静态，不建 CCA——noellesroles 源码要求 AI 不要新建 CCA）。
 *
 * 机制总览：
 * - 开局绑观众：等全部玩家角色落地后，70/30 掷骰——30% 概率从杀手池选观众、70% 从好人/中立池选
 *   （池空回退另一池；铁律：只能绑定「能取得胜利」的角色——好人、守望阵营、杀手、可独赢的中立、
 *   能自己结束游戏的杀手中立；风精灵/小丑/指挥官这类无法结束游戏的中立不可绑。
 *   无候选时本局不绑，下局重试；角色未全部落地时延迟重试，保证杀手在候选池），
 *   演员右下角灰色 HUD 常显「观众：&lt;名&gt;」，且观众在演员视角中持续灰色高亮（outline，S2C ActorAudiencePayload 驱动）
 * - 观众是好人/独赢中立：演员商店=演员专属商店（手铐/玩具枪）；观众是杀手/杀手方中立：演员在
 *   观众视角中随机扮演一个杀手身份（仅观众可见，其他杀手视角不显示），商店=精简杀手商店
 *   （开锁器/匕首）；2.2.0 起演员不再注册所扮演杀手身份的主动技能
 * - 谢幕时刻：存活集合 == {演员, 观众} 时开启，打字字幕广播（除观众外所有人可见），不限时
 * - 观众谢幕前死亡 → 演员变身：职业/物品/修饰符/余额全部继承观众，自己的清空，
 *   皮肤+头顶名切换成观众（全员 S2C 伪装），此后按观众职业的获胜条件自然结算
 * - 整局生效：演员击杀观众 → 观众不死，演员被巫毒魔法反噬而死（forceKillPlayer 不可取消），
 *   演员永远无法通过直接击杀观众来替代他
 * - 谢幕中观众击杀演员 → 谢幕完成：演员不会死亡，直接结算宣布「演员获胜！」（演员存活）
 * - 影帝局特例（影帝唯一获胜途径 = 谢幕时刻被演员击杀）：谢幕时刻演员击杀影帝 →
 *   演员不受反噬、影帝获胜且不死（存活获胜结束）；有影帝的谢幕时刻中：影帝意外死亡 →
 *   演员获胜；演员死亡（任何方式，含被影帝亲手击杀）→ 演员获胜
 * - 铁律「有影帝必有演员」：对局中存在影帝（含 forcerole 强制）时，必定有一名中立玩家为演员
 *   （无中立可用时退而求其次选非杀手），影帝本身也占一个中立位置
 * - 演员独赢出口：① 谢幕时刻中被观众亲手击杀 ② 游戏时间耗尽（演员存活即独赢）。
 *   演员存活期间阻断「一方阵营全灭」类结算（杀手或好人任一方全灭都不结束，同芙兰）；
 *   有独立获胜条件的角色（年兽/布谷/小偷/鹈鹕等）照常获胜，不受演员阻拦
 * - 影帝局：谢幕前影帝死亡（意外/掉线判死）→ 演员变「失忆患者」继续游戏（不再是演员）
 * - 谢幕时刻中观众以任何方式死亡（自杀/摔轨/跳车掉线等）→ 直接结束游戏，观众所在阵营获胜
 *   （观众是好人 → 好人获胜；杀手 → 杀手获胜；中立角色 → 按观众角色宣布获胜；影帝 → 演员获胜）
 * - 谢幕中演员意外死亡（摔轨等）→ 谢幕流产，按常规结算（观众阵营自然获胜；影帝局 → 演员获胜）
 */
public final class ActorHandler {
    private ActorHandler() {}

    private static UUID actorUuid = null;
    private static UUID audienceUuid = null;
    private static boolean bound = false;
    private static boolean transformed = false;
    private static boolean finaleActive = false;
    private static boolean finaleCompleted = false;
    private static TransformSnapshot pending = null;
    private static long pendingSetAtTick = -1;

    /** 观众是杀手/杀手方中立时，演员在观众视角随机扮演的杀手身份（null = 分支1/未绑定） */
    private static ResourceLocation disguiseRoleId = null;

    /** 最近一次绑定时的世界（ActorRole.getShopEntries 无 world 参数，用它查观众角色） */
    private static ServerLevel lastWorld = null;
    private static volatile boolean clientKillerSideAudience = false;

    public static void setClientKillerSideAudience(boolean value) {
        clientKillerSideAudience = value;
    }

    /** 影帝（有演员时 4% 概率生成并被绑定为观众）：影帝玩家 UUID（null = 本局无影帝） */
    private static UUID emperorUuid = null;
    /**
     * 守卫：本局影帝掷骰已消费（已生成 或 4% 未中签）——整局只掷一次，保证「有演员 4% 概率有影帝」
     * 的精确概率。配合 findEmperorPlayer 组件扫描：reset() 清掉标志后角色本体仍在组件里，不会重掷。
     */
    private static boolean emperorSpawnedThisGame = false;
    /** 谢幕武器（小刀+左轮）只发放一次 */
    private static boolean finaleWeaponsGranted = false;

    /**
     * 局代（epoch）：onGameStarted 时 +1，reset() 不清——用于「每局只绑定一次」的强守卫。
     * 背景：SRE 落地循环（演员首次落地 → onRoleAssigned）→ OnGameStarted（reset 清 bound）→
     * Round snapshot 快照重放（再次 onRoleAssigned）→ 会导致同局重复绑定、观众被换人（实测每局两次）。
     * boundEpoch == gameEpoch 时视为本局已绑定，任何路径（含 reset 清过 bound 后的快照重放）直接短路；
     * onGameEnd 的 reset 不清 epoch，下局 OnGameStarted 自动 +1 获得全新 epoch，绑定正常重开。
     */
    private static int gameEpoch = 0;
    private static int boundEpoch = -1;
    /** 绑定延迟重试：角色未全部落地时延迟 20 tick 重试（保证杀手等后落地角色在候选池），最多 10 次兜底 */
    private static boolean bindRetryScheduled = false;
    private static int bindRetryTicksLeft = 0;
    private static ServerLevel bindRetryWorld = null;

    /**
     * 可扮演的杀手身份池（用户指定 25 角色）：
     * 静语者/瞬杀师/捷风/默剧杀手/冤仇代行/Dream/变形者/操纵师/毒师/交换者/模仿者/派对狂/
     * 破法者/潜行者/窃皮者/清道夫/忍者/亡语杀手/小镇做题家/阴谋家/幽灵/冤魂/炸弹客/扒手/蕾米莉亚。
     * - 静语者双候选：noellesroles 原版 + habi_role_port 覆盖版（用户环境两者都可能注册，运行时取本局开启者）
     * - 瞬杀师 = habi_role_port:instant_killer；捷风/默剧杀手 = habitrain_core:swift_wind / mime_killer
     *   （第三方 Habi 模组，经反编译客户端 jar 证实 namespace）
     * - 选池时过滤：实例必须存在（RoleUtils.getRole 非空，namespace 容错）且本局开启
     *   （StupidExpress.getEnableRoles(true)，禁用的角色无法扮演）
     */
    private static final List<ResourceLocation> KILLER_DISGUISE_POOL = List.of(
            ModRoles.SILENCER_ID,                                              // 静语者（noellesroles 原版）
            ResourceLocation.fromNamespaceAndPath("habi_role_port", "silencer"),        // 静语者（覆盖版候选）
            ResourceLocation.fromNamespaceAndPath("habi_role_port", "instant_killer"),  // 瞬杀师
            ResourceLocation.fromNamespaceAndPath("habitrain_core", "swift_wind"),      // 捷风
            ResourceLocation.fromNamespaceAndPath("habitrain_core", "mime_killer"),     // 默剧杀手
            ResourceLocation.fromNamespaceAndPath("huarolemods", "vengeance_agent"),    // 冤仇代行
            ModRoles.DREAM_ID,                                               // Dream
            ModRoles.MORPHLING_ID,                                           // 变形者
            ModRoles.MANIPULATOR_ID,                                         // 操纵师
            ModRoles.POISONER_ID,                                            // 毒师
            ModRoles.SWAPPER_ID,                                             // 交换者
            ModRoles.IMITATOR_ID,                                            // 模仿者
            ModRoles.PARTY_KILLER_ID,                                        // 派对狂
            ModRoles.SPELLBREAKER_ID,                                        // 破法者
            ModRoles.STALKER_ID,                                             // 潜行者
            ModRoles.SKINCRAWLER_ID,                                         // 窃皮者
            ModRoles.CLEANER_ID,                                             // 清道夫
            ModRoles.NINJA_ID,                                               // 忍者
            ModRoles.INSANE_KILLER_ID,                                       // 亡语杀手
            ModRoles.EXAMPLER_ID,                                            // 小镇做题家
            ModRoles.CONSPIRATOR_ID,                                         // 阴谋家
            ModRoles.PHANTOM_ID,                                             // 幽灵
            ModRoles.WRAITH_ASSASSIN_ID,                                     // 冤魂
            ModRoles.BOMBER_ID,                                              // 炸弹客
            ResourceLocation.fromNamespaceAndPath("stupid_express", "avaricious"),     // 扒手
            ResourceLocation.fromNamespaceAndPath("th_redhouse", "remilia"));          // 蕾米莉亚

    /** 观众死亡瞬间快照：职业 + 全背包物品副本 + 修饰符副本 + 金币余额 */
    private record TransformSnapshot(SRERole role, List<ItemStack> items,
            Set<SREModifier> modifiers, int balance) {}

    public static boolean isFinaleActive() {
        return finaleActive;
    }

    /** 该玩家是否还是演员（未变身） */
    public static boolean isActor(Player player) {
        return !transformed && actorUuid != null && player.getUUID().equals(actorUuid);
    }

    /** 演员是否存活（未变身）——谢幕时刻的核心判定 */
    public static boolean isActorAlive(ServerLevel world) {
        return actorUuid != null && !transformed && isAlive(world, actorUuid);
    }

    /** 当前演员绑定的观众 UUID（无观众 = null；演员全局唯一静态绑定，玩具枪掉落判定「别人」时排除观众） */
    public static UUID getAudienceUuid() {
        return audienceUuid;
    }

    public static void register() {
        OnGameStarted.EVENT.register(ActorHandler::onGameStarted);
        OnGameTrueStarted.EVENT.register(ActorHandler::onGameTrueStarted);
        OnGameEnd.EVENT.register((world, comp) -> onGameEnd(world));
        OnGamePlayerRolesConfirm.EVENT.register(ActorHandler::onRolesConfirm);
        ModdedRoleAssigned.EVENT.register(ActorHandler::onRoleAssigned);
        OnKillPlayerTriggered.EVENT.register(ActorHandler::onKillPlayerTriggered);
        OnPlayerDeathWithKiller.EVENT.register(ActorHandler::onPlayerDeath);
        AllowPlayerDeathWithKiller.EVENT.register(ActorHandler::allowDeath);
        AllowGameEnd.EVENT.register(ActorHandler::onAllowGameEnd);
        ServerTickEvents.END_SERVER_TICK.register(server -> tickBindRetry()); // 绑定延迟重试驱动
        // 演员击杀不赚钱：SRE 原版 killPlayer 流程按 shouldGiveKillerBalance 给击杀者发 moneyPerKill 赏金
        // （击杀非中立玩家时默认 TRUE）——演员击杀任何人也拿不到金币（返回 FALSE 短路发钱）
        ShouldGiveKillerBalance.EVENT.register((killer, victim, reason) ->
                isActor(killer) ? TrueFalseResult.FALSE : TrueFalseResult.PASS);
    }

    // ================= 开局 =================

    private static void onGameStarted(ServerLevel world) {
        // 早绑定状态快照：快照重放先于本事件时绑定已完成（boundEpoch 尚为旧 epoch），reset() 会清掉它们
        boolean preBound = bound;
        UUID preBoundAudience = audienceUuid;
        UUID preBoundEmperor = emperorUuid;
        ResourceLocation preDisguise = disguiseRoleId;
        reset();
        gameEpoch++; // 新局 epoch（reset 不清）——每局只绑定一次的守卫；OnGameStarted 必触发（实测 11/11 局）
        if (preBound) {
            // 早绑定路径（实测：[GAME REPLAY] 快照重放先于 OnGameStarted 的模式）：绑定在本局 epoch 递增前
            // 已成功，boundEpoch 记的是旧 epoch。reset() 清了 bound + epoch 变化会让下方 bindAudience 守卫失效
            // → 二次绑定换人。这里恢复全部绑定状态到新 epoch，视为本局已绑定。
            // 2.2.9 修复：2.2.3 只恢复了 bound/boundEpoch，漏掉 audienceUuid/emperorUuid/disguiseRoleId——
            // reset() 已把它们清成 null → 演员有 bound 无观众（右下角无「观众：X」、观众无灰色高亮、
            // 谢幕时刻永不触发、观众死亡不触发变身）；分支2 伪装身份也永久丢失。全部恢复。
            bound = true;
            boundEpoch = gameEpoch;
            audienceUuid = preBoundAudience;
            emperorUuid = preBoundEmperor;
            disguiseRoleId = preDisguise;
        }
        // 防跨局残留：上一局的杀手伪装技能注册与伪装身份广播全部清掉
        RoleSkill.unregister(ActorRole.ID);
        broadcastKillerDisguise(world, null, null);
        // 演员武器冷却表（防 SRE 配置重载把 ITEM_COOLDOWNS 清掉；幂等）
        GameConstants.ITEM_COOLDOWNS.put(ActorItems.ACTOR_REVOLVER, 300); // 15s
        GameConstants.ITEM_COOLDOWNS.put(ActorItems.ACTOR_KNIFE, SREConfig.instance().knifeCooldown * 20); // 默认 30s
        findActor(world);
        if (bound && disguiseRoleId != null) {
            // 早绑定恢复的伪装身份重发（上面刚清掉广播 → 客户端伪装已被清 → 重发恢复，依赖 actorUuid 已找）
            broadcastKillerDisguise(world, actorUuid, disguiseRoleId);
        }
        bindAudience(world); // 本局已绑（boundEpoch == gameEpoch）会自动短路；角色未全落地时延迟重试
    }

    private static void onGameTrueStarted(ServerLevel world) {
        // 双保险：个别模式 OnGameStarted 先于角色分配
        if (actorUuid == null) findActor(world);
        if (!bound) bindAudience(world);
    }

    /**
     * 主路径：角色分配确认时（角色尚未落地，SREMurderGameMode.assignRole 分配表确认回调）改角色表。
     * 本局有演员时 4% 概率把一名随机玩家（非演员；不换掉唯一的杀手）的角色替换为影帝。
     * 该路径在 addRole 之前修改，无 changeRole 重入、无重复播报，是首选；
     * 无 OnGamePlayerRolesConfirm 事件的模式（部分 funny 模式）走 onRoleAssigned 里的 maybeSpawnEmperor 兜底。
     * 注意：4% 未中签也必须置 emperorSpawnedThisGame——否则兜底路径会二次掷骰，概率变成 ~7.84%。
     */
    private static void onRolesConfirm(ServerLevel world, Map<Player, SRERole> roleAssignments) {
        if (emperorSpawnedThisGame) return;
        // 铁律「有影帝必有演员」：分配表已有影帝（如 forcerole 先手）但无演员 → 强制一名中立玩家为演员
        ensureActorWithEmperor(roleAssignments);
        boolean hasActor = false;
        for (SRERole r : roleAssignments.values()) {
            if (r instanceof ActorRole) { hasActor = true; break; }
        }
        if (!hasActor) return; // 无演员 → 影帝绝不生成（有影帝必有演员）
        if (world.random.nextInt(10000) >= 400) {
            emperorSpawnedThisGame = true; // 4% 未中签：本局掷骰已消费，不再有影帝
            return;
        }
        long killerCount = 0;
        for (SRERole r : roleAssignments.values()) {
            if (r != null && r.isKiller()) killerCount++;
        }
        List<Player> candidates = new ArrayList<>();
        for (Map.Entry<Player, SRERole> e : roleAssignments.entrySet()) {
            if (e.getValue() instanceof ActorRole) continue;
            if (killerCount == 1 && e.getValue() != null && e.getValue().isKiller()) continue; // 不换掉唯一杀手（防死局）
            candidates.add(e.getKey());
        }
        if (candidates.isEmpty()) return;
        Player target = candidates.get(world.random.nextInt(candidates.size()));
        roleAssignments.put(target, CowboyMod.EMPEROR);
        emperorUuid = target.getUUID();
        emperorSpawnedThisGame = true;
        CowboyMod.LOGGER.info("Actor: 影帝生成！{} 成为影帝（主路径）", target.getName().getString());
    }

    private static void onRoleAssigned(Player player, SRERole role) {
        if (role instanceof EmperorRole) {
            // 影帝落地（含 forcerole 强制影帝）：记录 UUID；兜底铁律「有影帝必有演员」——
            // 无 OnGamePlayerRolesConfirm 的模式（部分 funny 模式）走这里强制中立演员
            emperorUuid = player.getUUID();
            if (!(player instanceof ServerPlayer sp)) return;
            ensureActorWithEmperor(sp.serverLevel());
            return;
        }
        if (!(role instanceof ActorRole)) return;
        actorUuid = player.getUUID();
        if (!(player instanceof ServerPlayer sp)) return;
        ServerLevel world = sp.serverLevel();
        // 影帝掷骰必须在 bindAudience 之前：bindAudience 会短路绑定影帝。
        // 守卫 = 标志 + 组件扫描（onGameStarted 的 reset() 会清标志，但角色本体在组件里，不会重掷）
        if (!emperorSpawnedThisGame && findEmperorPlayer(world) == null) {
            maybeSpawnEmperor(world); // 兜底路径：无 OnGamePlayerRolesConfirm 的模式（部分 funny 模式）
        }
        if (!bound) {
            bindAudience(world);
        } else if (emperorUuid != null && !emperorUuid.equals(audienceUuid)) {
            rebindToEmperor(world); // 开局已绑普通观众（角色分配晚于 OnGameStarted 的怪时序）→ 重绑影帝
        }
    }

    private static void onGameEnd(ServerLevel world) {
        // 清演员的观众 HUD（防跨局残留），再全员清伪装
        if (actorUuid != null) {
            ServerPlayer actor = world.getServer().getPlayerList().getPlayer(actorUuid);
            if (actor != null) sendAudience(actor, null, null);
        }
        broadcastDisguise(world, null, null, null); // 防跨局假名/皮肤残留
        broadcastKillerDisguise(world, null, null); // 防跨局杀手伪装残留
        reset();
    }

    /** 从存活玩家里随机挑一名观众（不限阵营，排除演员与旁观者） */
    private static void findActor(ServerLevel world) {
        SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(world);
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            if (comp.getRole(p) instanceof ActorRole) {
                actorUuid = p.getUUID();
                return;
            }
        }
    }

    /**
     * 兜底路径（无 OnGamePlayerRolesConfirm 事件的模式）：演员落地时掷骰 4%，用 changeRole 把随机玩家改为影帝。
     * changeRole 会重入 ModdedRoleAssigned，但守卫（标志 + 组件扫描）只放行一次。
     * clearOldItems=false + 显式 clearItem：清掉原角色的初始物品（防原杀手带刀破坏「天然无武器」设定）。
     */
    private static void maybeSpawnEmperor(ServerLevel world) {
        if (emperorSpawnedThisGame || findEmperorPlayer(world) != null) return;
        if (world.random.nextInt(10000) >= 400) return; // 4%
        SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(world);
        long killerCount = 0;
        List<ServerPlayer> candidates = new ArrayList<>();
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            if (p.getUUID().equals(actorUuid)) continue;
            if (!GameUtils.isPlayerAliveAndSurvival(p)) continue;
            SRERole r = comp.getRole(p);
            if (r == null) continue;
            if (r.isKiller()) killerCount++;
            candidates.add(p);
        }
        if (killerCount == 1) {
            candidates.removeIf(p -> comp.getRole(p).isKiller()); // 不换掉唯一杀手（防死局）
        }
        if (candidates.isEmpty()) return;
        Collections.shuffle(candidates);
        ServerPlayer target = candidates.get(0);
        RoleUtils.changeRole(target, CowboyMod.EMPEROR, true, false, false);
        SREItemUtils.clearItem(target);
        emperorUuid = target.getUUID();
        emperorSpawnedThisGame = true;
        CowboyMod.LOGGER.info("Actor: 影帝生成！{} 成为影帝（兜底路径）", target.getName().getString());
    }

    /**
     * 铁律「有影帝必有演员」（分配表版，onRolesConfirm 用）：
     * 分配表里已有影帝但无演员时，强制一名中立玩家为演员（影帝本身占一个中立位置，
     * 演员也必须是中立位；无中立可用时退而求其次选非杀手玩家）。
     * 直接改分配表（角色未落地），无 changeRole 重入。
     */
    private static void ensureActorWithEmperor(Map<Player, SRERole> roleAssignments) {
        boolean hasActor = false, hasEmperor = false;
        for (SRERole r : roleAssignments.values()) {
            if (r instanceof ActorRole) hasActor = true;
            if (r instanceof EmperorRole) hasEmperor = true;
        }
        if (!hasEmperor || hasActor) return;
        Player target = null;
        for (Map.Entry<Player, SRERole> e : roleAssignments.entrySet()) {
            if (e.getValue() instanceof EmperorRole) continue;
            if (e.getValue() != null && e.getValue().isNeutrals()) { target = e.getKey(); break; } // 优先中立位
        }
        if (target == null) {
            for (Map.Entry<Player, SRERole> e : roleAssignments.entrySet()) {
                if (e.getValue() instanceof EmperorRole) continue;
                if (e.getValue() != null && !e.getValue().isKiller()) { target = e.getKey(); break; } // 无中立 → 非杀手
            }
        }
        if (target == null) {
            CowboyMod.LOGGER.warn("Actor: 有影帝但无可用中立/好人玩家，无法强制演员");
            return;
        }
        roleAssignments.put(target, CowboyMod.ACTOR);
        CowboyMod.LOGGER.info("Actor: 有影帝无演员，强制 {} 为演员（优先中立）", target.getName().getString());
    }

    /**
     * 铁律「有影帝必有演员」（运行时兜底版，onRoleAssigned 影帝落地时用）：
     * 场上存在影帝但无演员时，用 changeRole 强制一名存活中立玩家为演员
     * （无中立 → 非杀手；全杀手则放弃并告警）。changeRole 会重入 onRoleAssigned 演员分支
     * 完成 actorUuid 绑定，守卫（组件扫描）保证只执行一次。
     */
    private static void ensureActorWithEmperor(ServerLevel world) {
        if (findEmperorPlayer(world) == null) return;
        SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(world);
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            if (comp.getRole(p) instanceof ActorRole) return; // 已有演员
        }
        List<ServerPlayer> candidates = new ArrayList<>();
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            if (!GameUtils.isPlayerAliveAndSurvival(p)) continue;
            SRERole r = comp.getRole(p);
            if (r == null || r instanceof EmperorRole) continue;
            if (r.isNeutrals()) candidates.add(p); // 优先中立位
        }
        if (candidates.isEmpty()) {
            for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
                if (!GameUtils.isPlayerAliveAndSurvival(p)) continue;
                SRERole r = comp.getRole(p);
                if (r == null || r instanceof EmperorRole || r.isKiller()) continue;
                candidates.add(p); // 无中立 → 非杀手
            }
        }
        if (candidates.isEmpty()) {
            CowboyMod.LOGGER.warn("Actor: 有影帝但无可用中立/好人玩家，无法强制演员");
            return;
        }
        Collections.shuffle(candidates);
        ServerPlayer target = candidates.get(0);
        RoleUtils.changeRole(target, CowboyMod.ACTOR, true, false, false);
        CowboyMod.LOGGER.info("Actor: 有影帝无演员，强制 {} 为演员（运行时兜底）", target.getName().getString());
    }

    /** 已绑普通观众后影帝才生成（怪时序兜底）→ 重绑影帝，重走分支初始化（影帝中立 → 分支1） */
    private static void rebindToEmperor(ServerLevel world) {
        if (emperorUuid == null || !bound || emperorUuid.equals(audienceUuid)) return;
        ServerPlayer emperor = world.getServer().getPlayerList().getPlayer(emperorUuid);
        if (emperor == null || !GameUtils.isPlayerAliveAndSurvival(emperor)) return; // 影帝离线则保持原观众
        CowboyMod.LOGGER.info("Actor: 已绑普通观众，重绑影帝 {}", emperorUuid);
        audienceUuid = emperorUuid;
        bound = true;
        initAudienceBranch(world);
    }

    private static void bindAudience(ServerLevel world) {
        // epoch 守卫：本局已绑定则短路（reset 清 bound 后的快照重放/OnGameStarted 双触发路径也挡得住）
        if (actorUuid == null || boundEpoch == gameEpoch) return;
        lastWorld = world;
        // 角色未全部落地时延迟重试：保证杀手等后落地角色在候选池
        // （实测根因：首次绑定早于全落地 → 杀手被排除 → 「永远只绑好人」）
        if (!allAliveRolesAssigned(world)) {
            scheduleBindRetry(world);
            return;
        }
        // 影帝优先：有影帝时直接绑定（影帝 isNeutralForKiller=false → 铁律 isBindableRole 也放行，可绑 ✓）
        ServerPlayer emperor = findEmperorPlayer(world);
        if (emperor != null) {
            audienceUuid = emperor.getUUID();
            emperorUuid = audienceUuid;
            bound = true;
            boundEpoch = gameEpoch;
            initAudienceBranch(world);
            CowboyMod.LOGGER.info("Actor: 演员 {} 绑定观众（影帝）{}", actorUuid, audienceUuid);
            return;
        }
        SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(world);
        // 70/30 阵营分池（用户需求）：30% 从杀手池选观众，70% 从好人/中立池选；池空回退另一池
        boolean pickKiller = world.random.nextInt(100) < 30; // 70% 好人/中立，30% 杀手
        List<ServerPlayer> killerPool = new ArrayList<>();
        List<ServerPlayer> goodPool = new ArrayList<>();
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            if (p.getUUID().equals(actorUuid)) continue;
            if (!GameUtils.isPlayerAliveAndSurvival(p)) continue;
            SRERole role = comp.getRole(p);
            if (!isBindableRole(role)) continue; // 铁律：无法取得胜利的角色不可绑为观众
            if (role.isKiller()) killerPool.add(p);
            else goodPool.add(p);
        }
        List<ServerPlayer> chosen = pickKiller ? killerPool : goodPool;
        if (chosen.isEmpty()) chosen = pickKiller ? goodPool : killerPool; // 池空回退另一池
        if (chosen.isEmpty()) {
            // 铁律拒绝全服（如只剩风精灵/小丑等不可绑中立）→ 本局不绑定，下局开局重试
            CowboyMod.LOGGER.info("Actor: 无可绑观众（铁律过滤后无候选），本局演员无观众");
            return;
        }
        Collections.shuffle(chosen);
        audienceUuid = chosen.get(0).getUUID();
        bound = true;
        boundEpoch = gameEpoch;
        initAudienceBranch(world);
        SRERole chosenRole = comp.getRole(audienceUuid);
        CowboyMod.LOGGER.info("Actor: 演员 {} 绑定观众 {}（{}阵营，掷骰{}%{}池）", actorUuid, audienceUuid,
                chosenRole != null && chosenRole.isKiller() ? "杀手" : "好人/中立",
                pickKiller ? "中" : "未中", pickKiller ? "杀手" : "好人");
    }

    /** 全部在线玩家是否都已落地（角色组件非空）——绑定须在全落地后进行，保证杀手在候选池 */
    private static boolean allAliveRolesAssigned(ServerLevel world) {
        SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(world);
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            if (comp.getRole(p) == null) return false;
        }
        return true;
    }

    /** 角色未全部落地 → 延迟 20 tick 重试绑定（END_SERVER_TICK 驱动；最多 10 次 = 200 tick 兜底，防死循环） */
    private static void scheduleBindRetry(ServerLevel world) {
        if (bindRetryScheduled) return;
        bindRetryScheduled = true;
        bindRetryTicksLeft = 20;
        bindRetryWorld = world;
    }

    private static void tickBindRetry() {
        if (bindRetryTicksLeft <= 0) return;
        if (--bindRetryTicksLeft > 0) return;
        bindRetryScheduled = false;
        ServerLevel world = bindRetryWorld;
        bindRetryWorld = null;
        if (world == null || actorUuid == null || boundEpoch == gameEpoch) return;
        bindAudience(world); // 角色仍不全落地时内部会重新 scheduleBindRetry
    }

    /** 场上是否有影帝玩家（按角色组件查，角色落地后即有效） */
    private static ServerPlayer findEmperorPlayer(ServerLevel world) {
        SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(world);
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            if (comp.getRole(p) instanceof EmperorRole) return p;
        }
        return null;
    }

    /** 当前观众是否为影帝（按角色组件查，离线玩家也能查） */
    private static boolean isEmperorAudience(ServerLevel world) {
        if (audienceUuid == null) return false;
        return SREGameWorldComponent.KEY.get(world).getRole(audienceUuid) instanceof EmperorRole;
    }

    /**
     * 铁律：演员只能绑定「能取得胜利」的角色为观众。
     * - 好人 / 守望阵营：随阵营获胜 ✓
     * - 杀手：随杀手获胜 ✓
     * - 独赢中立（不跟随杀手）：可独赢 ✓
     * - 跟随杀手获胜的中立：只有能自己结束游戏的（canUseKiller）才能获胜；
     *   风精灵/小丑/指挥官这类无击杀能力、无法结束游戏的杀手中立 ✗
     */
    private static boolean isBindableRole(SRERole role) {
        if (role == null) return false;
        if (role.isInnocent() || role.isVigilanteTeam()) return true;
        if (role.isKiller()) return true;
        if (role.isNeutrals()) {
            return role.canUseKiller() || !role.isNeutralForKiller();
        }
        return false;
    }

    /**
     * 绑定后按观众阵营初始化分支：
     * - 观众是杀手/杀手方中立 → 随机扮演杀手身份：商店=精简杀手商店（ActorRole.getShopEntries 按此判断）、
     *   伪装身份广播全员（观众视角显示为该杀手，其他杀手不可见）；2.2.0 起不再注册伪装身份的主动技能
     * - 否则 → 演员专属商店（手铐/玩具枪），无伪装
     */
    private static void initAudienceBranch(ServerLevel world) {
        SRERole audienceRole = SREGameWorldComponent.KEY.get(world).getRole(audienceUuid);
        boolean killerSide = audienceRole != null
                && (audienceRole.isKiller() || audienceRole.isNeutralForKiller());
        RoleSkill.unregister(ActorRole.ID); // 清残留（幂等）
        if (!killerSide) {
            disguiseRoleId = null;
            broadcastKillerDisguise(world, null, null);
            ServerPlayer actor = world.getServer().getPlayerList().getPlayer(actorUuid);
            ServerPlayer audience = audienceUuid != null
                    ? world.getServer().getPlayerList().getPlayer(audienceUuid) : null;
            if (actor != null && audience != null) {
                sendAudience(actor, audienceUuid, audience.getName().getString());
            }
            CowboyMod.LOGGER.info("Actor: 观众 {}（{}）走演员专属商店分支",
                    audienceUuid, audienceRole == null ? "?" : audienceRole.identifier().getPath());
            return;
        }
        // 分支2：随机杀手身份。仅能扮演「本局开启」的角色（池 ∩ 本局开启）：
        // - 实例必须存在（RoleUtils.getRole 非空，第三方候选 namespace 容错）
        // - 本局开启 = StupidExpress.getEnableRoles(true)（已含 ROLE_MAX 每局额度判断；
        //   被禁用的角色无法扮演）
        Set<ResourceLocation> enabledIds = new HashSet<>();
        try {
            for (SRERole r : StupidExpress.getEnableRoles(true)) {
                enabledIds.add(r.identifier());
            }
        } catch (Exception e) {
            CowboyMod.LOGGER.warn("Actor: getEnableRoles(true) 查询失败，回退仅按配置过滤", e);
            for (SRERole r : StupidExpress.getEnableRoles(false)) {
                enabledIds.add(r.identifier());
            }
        }
        List<ResourceLocation> pool = new ArrayList<>();
        for (ResourceLocation id : KILLER_DISGUISE_POOL) {
            if (RoleUtils.getRole(id) != null && enabledIds.contains(id)) {
                pool.add(id);
            }
        }
        if (pool.isEmpty()) {
            // 池内角色本局全部禁用 → 演员不扮演（与分支1 disguise=null 一致）
            disguiseRoleId = null;
            broadcastKillerDisguise(world, null, null);
            CowboyMod.LOGGER.info("Actor: 观众 {} 是杀手方（{}）但伪装池全禁用，演员不扮演",
                    audienceUuid, audienceRole.identifier().getPath());
            return;
        }
        Collections.shuffle(pool);
        disguiseRoleId = pool.get(0);
        // 注意：演员不注册伪装杀手的主动技能（2.2.0 机制调整：演员只有商店里的道具，无杀手技能）
        broadcastKillerDisguise(world, actorUuid, disguiseRoleId);
        // 观众自知「我是观众」（仅分支2需要：观众视角的演员伪装显示依赖此标志；
        // 分支1观众行为与平常无异，无需知晓）
        ServerPlayer actor = world.getServer().getPlayerList().getPlayer(actorUuid);
        ServerPlayer audience = world.getServer().getPlayerList().getPlayer(audienceUuid);
        if (actor != null && audience != null) {
            sendAudience(actor, audienceUuid, audience.getName().getString());
        }
        if (audience != null) {
            ServerPlayNetworking.send(audience, new ActorAudiencePayload(audienceUuid, audience.getName().getString(), false, true));
        }
        CowboyMod.LOGGER.info("Actor: 观众 {} 是杀手方（{}），演员扮演杀手身份 {}",
                audienceUuid, audienceRole.identifier().getPath(), disguiseRoleId);
    }

    /** 观众是否为杀手/杀手方中立（ActorRole.getShopEntries 据此选商店） */
    static boolean isKillerSideAudience() {
        if (lastWorld == null) return clientKillerSideAudience;
        if (actorUuid == null || audienceUuid == null || !bound) return false;
        SRERole role = SREGameWorldComponent.KEY.get(lastWorld).getRole(audienceUuid);
        return role != null && (role.isKiller() || role.isNeutralForKiller());
    }

    // ================= 每 tick =================

    public static void tick(ServerPlayer player, SREGameWorldComponent gameWorldComponent) {
        ServerLevel world = player.serverLevel();

        // 1. 兜底绑定
        if (!bound) bindAudience(world);

        // 2. 观众 HUD 同步（S2C，每 20 tick 保活；变身后演员已是观众，不再显示）
        //    客户端据此渲染右下角灰色「观众：<名>」与观众的灰色高亮；观众死亡 → 清除
        if (!transformed && bound && actorUuid != null && player.getUUID().equals(actorUuid)
                && world.getGameTime() % 20 == 0) {
            ServerPlayer audience = audienceUuid != null
                    ? world.getServer().getPlayerList().getPlayer(audienceUuid) : null;
            if (audience != null && GameUtils.isPlayerAliveAndSurvival(audience)) {
                sendAudience(player, audienceUuid, audience.getName().getString());
            } else {
                sendAudience(player, null, null);
            }
            // 分支2伪装身份保活（掉线重连的演员/观众需要重收）
            if (disguiseRoleId != null) {
                broadcastKillerDisguise(world, actorUuid, disguiseRoleId);
            }
        }

        // 3. 过期快照清理（死亡被护盾等取消而观众仍活着 → 快照作废）
        if (pending != null && world.getGameTime() - pendingSetAtTick > 100) {
            ServerPlayer audience = world.getServer().getPlayerList().getPlayer(audienceUuid);
            if (audience != null && GameUtils.isPlayerAliveAndSurvival(audience)) {
                pending = null;
                CowboyMod.LOGGER.info("Actor: 观众快照过期作废（死亡被取消）");
            }
        }

        // 4. 谢幕触发（checkWin 里也会触发一次，这里兜底）
        maybeStartFinale(world);

        // 注意：谢幕时刻中观众死亡【不流产】——finaleActive 保持 true，
        // 结算判定（checkWin）会直接以观众所在阵营获胜结束游戏（含掉线被 SRE 判死的情况）。
    }

    /** 存活集合 == {演员, 观众} 且双方存活 → 开启谢幕时刻（幂等） */
    public static void maybeStartFinale(ServerLevel world) {
        if (finaleActive || transformed || !bound || actorUuid == null || audienceUuid == null) return;
        if (!isAlive(world, actorUuid) || !isAlive(world, audienceUuid)) return;
        int survivors = 0;
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            if (!GameUtils.isPlayerAliveAndSurvival(p)) continue;
            if (!p.getUUID().equals(actorUuid) && !p.getUUID().equals(audienceUuid)) return;
            survivors++;
        }
        if (survivors != 2) return;
        finaleActive = true;
        // 影帝局：开启瞬间发放普通小刀+左轮（只发一次；影帝天然无武器，此时才获得攻击手段）
        if (isEmperorAudience(world) && !finaleWeaponsGranted) {
            finaleWeaponsGranted = true;
            ServerPlayer emperor = world.getServer().getPlayerList().getPlayer(audienceUuid);
            if (emperor != null) {
                if (!SREItemUtils.insertStackInFreeSlot(emperor, new ItemStack(TMMItems.KNIFE))) {
                    emperor.drop(new ItemStack(TMMItems.KNIFE), false); // 背包满兜底：掉落
                }
                if (!SREItemUtils.insertStackInFreeSlot(emperor, new ItemStack(TMMItems.REVOLVER))) {
                    emperor.drop(new ItemStack(TMMItems.REVOLVER), false);
                }
                CowboyMod.LOGGER.info("Actor: 谢幕时刻开启，影帝获得小刀与左轮！");
            }
        }
        broadcastFinale(world);
        CowboyMod.LOGGER.info("Actor: 谢幕时刻开启！演员={} 观众={}", actorUuid, audienceUuid);
    }

    private static boolean isAlive(ServerLevel world, UUID uuid) {
        if (uuid == null) return false;
        ServerPlayer p = world.getServer().getPlayerList().getPlayer(uuid);
        return p != null && GameUtils.isPlayerAliveAndSurvival(p);
    }

    /**
     * 谢幕时刻中观众已死（死亡事件落定，或掉线被 SRE 判死）→ 直接结束游戏，观众所在阵营获胜。
     * 观众是好人 → PASSENGERS；观众是杀手 → KILLERS；中立观众 → CUSTOM（由 ActorRole.win() 覆写宣布角色获胜）；
     * 观众是影帝 → CUSTOM（演员获胜，影帝唯一获胜途径 = 谢幕中被演员击杀）。
     * 返回 null = 观众还活着或未处于谢幕时刻（不干预结算）。
     *
     * @param declareCustom 返回 CUSTOM 前是否立即 customWinnerWin：checkWin 语境（false）由
     *                      CustomWinnerClass 调 win() 覆写处理；AllowGameEnd 兜底语境（true）没有
     *                      win() 回调，必须在这里声明
     */
    static WinStatus audienceFactionWin(ServerLevel world, boolean declareCustom) {
        if (!finaleActive || audienceUuid == null || isAlive(world, audienceUuid)) {
            return null;
        }
        if (isEmperorAudience(world)) {
            // 影帝唯一获胜途径 = 谢幕中被演员击杀（allowDeath 拦截直接宣布）；此处影帝已死 → 演员获胜
            CowboyMod.LOGGER.info("Actor: 谢幕时刻影帝死亡（意外），演员获胜");
            if (declareCustom) {
                RoleUtils.customWinnerWin(world, ActorRole.ID.getPath(), ActorRole.COLOR);
            }
            return WinStatus.CUSTOM;
        }
        SRERole role = SREGameWorldComponent.KEY.get(world).getRole(audienceUuid);
        if (role == null) {
            // 兜底（理论不可达：SRE 死亡/掉线不移除角色）：放行常规结算避免死局
            CowboyMod.LOGGER.warn("Actor: 谢幕时刻观众角色缺失，按好人阵营放行结算");
            return WinStatus.PASSENGERS;
        }
        if (role.isInnocent()) {
            CowboyMod.LOGGER.info("Actor: 谢幕时刻观众死亡（好人角色 {}），好人阵营获胜", role.identifier().getPath());
            return WinStatus.PASSENGERS;
        }
        if (role.isKiller()) {
            CowboyMod.LOGGER.info("Actor: 谢幕时刻观众死亡（杀手角色 {}），杀手阵营获胜", role.identifier().getPath());
            return WinStatus.KILLERS;
        }
        // 中立观众（鹈鹕/饕餮等）：按观众角色宣布独赢 ——「观众所在的阵营」= 观众角色本身
        CowboyMod.LOGGER.info("Actor: 谢幕时刻观众死亡（中立角色 {}），{} 获胜", role.identifier().getPath(), role.identifier().getPath());
        if (declareCustom) {
            RoleUtils.customWinnerWin(world, role.identifier().getPath(), role.color());
        }
        return WinStatus.CUSTOM;
    }

    /**
     * ActorRole.win() 覆写用：谢幕时刻中中立观众死亡时，宣布观众角色获胜（而不是演员）。
     * 返回 true = 已宣布（跳过演员 win）；false = 走演员正常独赢。
     */
    static boolean declareAudienceWin(ServerLevel world) {
        if (!finaleActive || audienceUuid == null || isAlive(world, audienceUuid)) {
            return false;
        }
        if (isEmperorAudience(world)) {
            // 影帝意外死亡 → 演员获胜（影帝唯一获胜途径 = 谢幕中被演员击杀）
            RoleUtils.customWinnerWin(world, ActorRole.ID.getPath(), ActorRole.COLOR);
            CowboyMod.LOGGER.info("Actor: 谢幕时刻影帝死亡（意外），演员获胜");
            return true;
        }
        SRERole role = SREGameWorldComponent.KEY.get(world).getRole(audienceUuid);
        if (role == null || role.isInnocent() || role.isKiller()) {
            return false; // 好人/杀手观众不会走 CUSTOM 路径
        }
        RoleUtils.customWinnerWin(world, role.identifier().getPath(), role.color());
        CowboyMod.LOGGER.info("Actor: 谢幕时刻中立观众死亡，{} 获胜", role.identifier().getPath());
        return true;
    }

    // ================= 击杀/死亡 =================

    /** 观众死亡最早期快照（修饰符在此刻仍完整，之后死亡流水线会转移 CURSED 等） */
    private static TrueFalseResult onKillPlayerTriggered(Player victim, boolean spawnBody, Player killer,
            ResourceLocation deathReason, boolean forceDeath) {
        if (!finaleActive && !transformed && actorUuid != null && audienceUuid != null
                && victim.getUUID().equals(audienceUuid) && isAlive((ServerLevel) victim.level(), actorUuid)) {
            pending = snapshot(victim);
            pendingSetAtTick = victim.level().getGameTime();
        }
        return TrueFalseResult.PASS; // 不取消死亡，只记录
    }

    private static TransformSnapshot snapshot(Player audience) {
        SRERole role = SREGameWorldComponent.KEY.get(audience.level()).getRole(audience);
        List<ItemStack> items = new ArrayList<>();
        for (int i = 0; i < audience.getInventory().getContainerSize(); i++) {
            ItemStack stack = audience.getInventory().getItem(i);
            if (!stack.isEmpty()) items.add(stack.copy());
        }
        Set<SREModifier> modifiers = new HashSet<>(
                WorldModifierComponent.KEY.get(audience.level()).getModifiers(audience.getUUID()));
        int balance = 0;
        SREPlayerShopComponent shop = SREPlayerShopComponent.KEY.get(audience);
        if (shop != null) balance = shop.balance;
        return new TransformSnapshot(role, items, modifiers, balance);
    }

    /** 死亡落定：演员死 → 谢幕完成/流产；观众死 → 变身 */
    private static void onPlayerDeath(Player victim, Player killer, ResourceLocation deathReason) {
        UUID v = victim.getUUID();
        if (actorUuid != null && v.equals(actorUuid)) {
            if (finaleActive && isEmperorAudience((ServerLevel) victim.level())) {
                // 影帝局谢幕：演员死亡（任何方式，含被影帝亲手击杀）→ 一律演员获胜
                finaleActive = false;
                finaleCompleted = true;
                CowboyMod.LOGGER.info("Actor: 影帝局谢幕落幕：演员死亡（任何方式），演员获胜");
            } else if (finaleActive) {
                // 兜底：非影帝观众击杀演员的常规路径已被 allowDeath 拦截（演员不死、直接获胜），
                // 到这里只剩绕过拦截的击杀管道（极罕见）或环境死亡
                if (killer != null && audienceUuid != null && killer.getUUID().equals(audienceUuid)) {
                    finaleActive = false;
                    finaleCompleted = true; // 观众谢幕了演员 → 演员独赢
                    CowboyMod.LOGGER.info("Actor: 谢幕完成！演员被观众击杀（兜底路径）");
                } else {
                    finaleActive = false; // 反噬/环境死亡 → 谢幕流产
                    CowboyMod.LOGGER.info("Actor: 谢幕时刻流产（演员死亡）");
                }
            }
            // 演员已死 → 清除观众 HUD
            if (victim instanceof ServerPlayer deadActor) sendAudience(deadActor, null, null);
            return;
        }
        if (audienceUuid != null && v.equals(audienceUuid)) {
            if (!finaleActive && isEmperorAudience((ServerLevel) victim.level())) {
                // 影帝死亡（谢幕前意外/掉线判死等）→ 演员变失忆患者，不继承影帝角色
                convertToAmnesiac((ServerLevel) victim.level());
            } else if (pending != null && !finaleActive) {
                transform((ServerLevel) victim.level());
            }
            pending = null;
        }
    }

    /**
     * 死亡拦截（整局生效，不限于谢幕时刻）：
     * 1. 演员击杀影帝观众（谢幕时刻）→ 影帝获胜且不死（存活获胜结束），演员不受反噬
     * 2. 演员击杀普通观众 → 观众不死，演员被巫毒魔法反噬（forceKill 跳过一切取消点，必死）
     * 3. 非影帝观众击杀演员（谢幕时刻）→ 演员不死亡，直接结束游戏演员获胜
     * 影帝击杀演员不在这里拦截——走 onPlayerDeath 影帝局分支（演员获胜）。
     */
    private static boolean allowDeath(Player victim, Player killer, ResourceLocation deathReason) {
        ServerLevel world = (ServerLevel) victim.level();
        if (!transformed && actorUuid != null && audienceUuid != null
                && victim.getUUID().equals(audienceUuid) && killer != null && killer.getUUID().equals(actorUuid)) {
            if (finaleActive && isEmperorAudience(world)) {
                // 谢幕时刻演员击杀影帝 = 影帝唯一获胜途径：影帝获胜且不死（存活获胜结束）；
                // 演员不受反噬，此处直接结算宣布影帝获胜
                finaleActive = false;
                finaleCompleted = true;
                RoleUtils.customWinnerWin(world, EmperorRole.ID.getPath(), EmperorRole.COLOR);
                CowboyMod.LOGGER.info("Actor: 谢幕时刻演员击杀影帝，影帝获胜，影帝存活！");
                return false; // 影帝不死
            }
            CowboyMod.LOGGER.info("Actor: 演员击杀观众，触发巫毒反噬！");
            ServerPlayer actor = world.getServer().getPlayerList().getPlayer(actorUuid);
            if (actor != null) {
                GameUtils.forceKillPlayer(actor, true, null, Noellesroles.id("voodoo"));
            }
            return false; // 观众不死
        }
        // 谢幕时刻非影帝观众击杀演员 → 演员不死亡，直接演员获胜（谢幕完成）
        if (!transformed && finaleActive && actorUuid != null && audienceUuid != null
                && victim.getUUID().equals(actorUuid) && killer != null && killer.getUUID().equals(audienceUuid)
                && !isEmperorAudience(world)) {
            finaleActive = false;
            finaleCompleted = true;
            RoleUtils.customWinnerWin(world, ActorRole.ID.getPath(), ActorRole.COLOR);
            CowboyMod.LOGGER.info("Actor: 谢幕时刻观众击杀演员，演员获胜（演员存活）！");
            return false; // 演员不死
        }
        return true;
    }

    /** 结算：谢幕完成 → 演员独赢；谢幕中观众死亡 → 观众阵营获胜；谢幕进行中演员存活 → 双保险阻断 */
    private static WinStatus onAllowGameEnd(ServerLevel world, WinStatus winStatus, boolean isLooseEnd) {
        if (isLooseEnd) return WinStatus.NOT_MODIFY;
        if (finaleCompleted && actorUuid != null && audienceUuid != null
                && !isAlive(world, actorUuid) && isAlive(world, audienceUuid)) {
            // 影帝局：影帝唯一获胜途径 = 谢幕中被演员击杀（allowDeath 已直接宣布），
            // 走到这里的影帝局落幕必然是演员死亡 → 演员获胜；非影帝局 → 演员独赢
            RoleUtils.customWinnerWin(world, ActorRole.ID.getPath(), ActorRole.COLOR);
            CowboyMod.LOGGER.info("Actor: {}", isEmperorAudience(world)
                    ? "影帝局谢幕落幕：演员死亡（任何方式），演员获胜"
                    : "演员独赢！");
            return WinStatus.CUSTOM;
        }
        // 谢幕时刻中观众死亡 → 直接结束，观众所在阵营获胜
        // （兜底：正常情况下 checkWin 已在 CustomWinnerClass 存活循环短路，这里防其他模式/意外路径）
        WinStatus audienceWin = audienceFactionWin(world, true);
        if (audienceWin != null) {
            return audienceWin;
        }
        if (isActorAlive(world)) {
            // 演员存活兜底（镜像 ActorRole.checkWin 的分流）：TIME → 演员独赢（兜底语境没有
            // win() 回调，必须直接 customWinnerWin）；KILLERS/PASSENGERS → 独立获胜者已在
            // CustomWinnerClass 等前面的监听器检查过且未达成，这里 NONE 阻断（演员在，游戏不结束）；
            // 其余 → 放行
            if (winStatus == WinStatus.TIME) {
                RoleUtils.customWinnerWin(world, ActorRole.ID.getPath(), ActorRole.COLOR);
                CowboyMod.LOGGER.info("Actor: 时间耗尽，演员独赢！");
                return WinStatus.CUSTOM;
            }
            if (winStatus == WinStatus.KILLERS || winStatus == WinStatus.PASSENGERS) {
                return WinStatus.NONE;
            }
            return WinStatus.NOT_MODIFY;
        }
        return WinStatus.NOT_MODIFY;
    }

    // ================= 变身（观众谢幕前死亡 → 演员扮演观众） =================

    /**
     * 顺序照用户指定：先给身份（观众职业，触发身份道具）→ 清空（自己的+刚发的身份道具）
     * → 修饰符（清自己的，继承观众快照∩当前的）→ 物品全复制 → 皮肤/名字伪装。
     * 观众本体完全不碰（SRE 死亡不移除职业/道具）。
     */
    private static void transform(ServerLevel world) {
        if (transformed || pending == null || pending.role() == null) {
            pending = null;
            return;
        }
        ServerPlayer actor = world.getServer().getPlayerList().getPlayer(actorUuid);
        if (actor == null || !GameUtils.isPlayerAliveAndSurvival(actor)) {
            pending = null;
            return;
        }
        ServerPlayer audience = world.getServer().getPlayerList().getPlayer(audienceUuid);
        String audienceName = audience != null ? audience.getName().getString() : null;

        // 1. 换成观众职业（record 留痕，addStats=false 不计入演员的统计；身份道具随后统一清空）
        RoleUtils.changeRole(actor, pending.role(), true, false, false);

        // 2. 清空演员背包（自己的 + 刚发的身份道具）
        SREItemUtils.clearItem(actor);

        // 3a. 移除演员自身全部修饰符（事件 + 组件同步，照 ChangeModifierCommand 顺序）
        WorldModifierComponent wmc = WorldModifierComponent.KEY.get(world);
        Set<SREModifier> own = new HashSet<>(wmc.getModifiers(actorUuid));
        for (SREModifier mod : own) {
            ModifierRemoved.EVENT.invoker().removeModifier(actor, mod);
            wmc.removeModifier(actorUuid, mod, false);
        }
        wmc.sync();
        // 3b. 继承观众修饰符（快照 ∩ 观众当前，防已转移走的 CURSED 之类双份）
        if (audience != null) {
            Set<SREModifier> audienceNow = wmc.getModifiers(audienceUuid);
            for (SREModifier mod : pending.modifiers()) {
                if (audienceNow.contains(mod)) {
                    wmc.addModifier(actorUuid, mod, false);
                    ModifierAssigned.EVENT.invoker().assignModifier(actor, mod);
                }
            }
            wmc.sync();
        }

        // 4. 物品全复制（放不下则掉落，handleLocksmithDeath 范式）
        for (ItemStack stack : pending.items()) {
            ItemStack copy = stack.copy();
            if (!SREItemUtils.insertStackInFreeSlot(actor, copy)) {
                actor.drop(copy, false);
            }
        }

        // 5. 继承观众金币余额
        SREPlayerShopComponent actorShop = SREPlayerShopComponent.KEY.get(actor);
        if (actorShop != null) {
            actorShop.balance = pending.balance();
        }

        // 6. 皮肤 + 头顶名伪装（全员 S2C）；演员不再是演员 → 杀手伪装清除
        broadcastDisguise(world, actorUuid, audienceUuid, audienceName);
        broadcastKillerDisguise(world, null, null);

        // 7. 变身后不再是演员 → 清除观众 HUD/高亮
        sendAudience(actor, null, null);

        // 8. 状态落定
        transformed = true;
        finaleActive = false;
        pending = null;
        CowboyMod.LOGGER.info("Actor: 演员已扮演观众 {}（职业 {}）", audienceName, actorUuid);
    }

    // ================= 失忆转换（观众是影帝且影帝死亡 → 演员变失忆患者） =================

    /**
     * 影帝死亡（谢幕前意外死亡/掉线判死等）→ 演员不继承影帝角色，而是变成「失忆患者」
     * （SERoles.AMNESIAC，SRE 内嵌纯 NormalRole）。变身后不再是演员：
     * 清除一切演员状态（伪装/观众 HUD/技能），游戏按常规结算（收尾同 transform）。
     * 影帝谢幕中死亡不转换——谢幕中观众死亡按观众阵营正常结算（onPlayerDeath 已分流）。
     */
    private static void convertToAmnesiac(ServerLevel world) {
        ServerPlayer actor = world.getServer().getPlayerList().getPlayer(actorUuid);
        if (actor == null || !GameUtils.isPlayerAliveAndSurvival(actor)) {
            pending = null;
            return;
        }
        // 换成失忆患者（record 留痕，addStats=false；身份道具随后统一清空）
        RoleUtils.changeRole(actor, SERoles.AMNESIAC, true, false, false);
        // 清空背包（演员自己的 + 刚发的身份道具）
        SREItemUtils.clearItem(actor);
        // 演员不再是演员 → 清除伪装/观众 HUD/高亮/技能（null payload 全员清除，客户端自动复位）
        broadcastDisguise(world, actorUuid, null, null);
        broadcastKillerDisguise(world, null, null);
        sendAudience(actor, null, null);
        RoleSkill.unregister(ActorRole.ID);
        // 状态落定（transformed=true → isActorAlive=false → 此后按正常结算）
        transformed = true;
        finaleActive = false;
        finaleCompleted = false;
        pending = null;
        CowboyMod.LOGGER.info("Actor: 影帝死亡，演员失忆（变失忆患者）");
    }

    // ================= 广播 =================

    /** 观众 HUD 同步（仅发给演员本人；audienceId == null → 清除） */
    private static void sendAudience(ServerPlayer actor, UUID audienceId, String audienceName) {
        boolean actorFlag = audienceId != null;
        boolean killerSide = actorFlag && isKillerSideAudience();
        ServerPlayNetworking.send(actor, new ActorAudiencePayload(audienceId, audienceName, actorFlag, killerSide));
    }

    /** 谢幕时刻提示：屏幕中间红色粗体大字「谢幕时刻」（原版 title，3 秒）；普通观众跳过，影帝观众可见 */
    private static void broadcastFinale(ServerLevel world) {
        Component title = Component.translatable("cowboy.actor.finale.title")
                .withStyle(ChatFormatting.BOLD).withStyle(ChatFormatting.RED);
        boolean skipAudience = !isEmperorAudience(world); // 影帝（作为观众）能看到谢幕提示，其他观众看不到
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            if (skipAudience && audienceUuid != null && p.getUUID().equals(audienceUuid)) continue;
            p.connection.send(new ClientboundSetTitlesAnimationPacket(5, 50, 5)); // 淡入 5t + 停留 50t + 淡出 5t = 3 秒
            p.connection.send(new ClientboundSetTitleTextPacket(title));
        }
    }

    /** actorId == null → 全员清除伪装（游戏结束防残留） */
    private static void broadcastDisguise(ServerLevel world, UUID actorId, UUID audienceId, String audienceName) {
        ActorDisguisePayload payload = new ActorDisguisePayload(actorId, audienceId, audienceName);
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            ServerPlayNetworking.send(p, payload);
        }
    }

    /** 杀手伪装身份广播（全员；actorId == null → 清除——游戏结束/分支1/未绑定防残留） */
    private static void broadcastKillerDisguise(ServerLevel world, UUID actorId, ResourceLocation disguiseRoleId) {
        ActorKillerDisguisePayload payload = new ActorKillerDisguisePayload(actorId, disguiseRoleId);
        for (ServerPlayer p : world.getServer().getPlayerList().getPlayers()) {
            ServerPlayNetworking.send(p, payload);
        }
    }

    private static void reset() {
        actorUuid = null;
        audienceUuid = null;
        bound = false;
        transformed = false;
        finaleActive = false;
        finaleCompleted = false;
        pending = null;
        pendingSetAtTick = -1;
        disguiseRoleId = null;
        lastWorld = null;
        emperorUuid = null;
        emperorSpawnedThisGame = false;
        finaleWeaponsGranted = false;
        bindRetryScheduled = false;
        bindRetryTicksLeft = 0;
        bindRetryWorld = null;
        // 注意：gameEpoch/boundEpoch 不清——epoch 守卫跨 reset 生效，保证一局只绑一次（下局 OnGameStarted 自动 +1）
    }
}
