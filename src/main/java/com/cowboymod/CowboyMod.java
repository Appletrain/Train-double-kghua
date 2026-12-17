package com.cowboymod;

import com.cowboymod.entity.CowboyPuppetEntity;
import com.cowboymod.network.CowboyDuelPacket;
import com.cowboymod.network.CowboyDuelSyncS2C;
import com.cowboymod.network.DuelExamOpenC2S;
import com.cowboymod.network.SkinIconUploadPacket;
import com.kghua.npcai.data.NpcAiPaths;
import io.wifi.starrailexpress.SREConfig;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.game.GameConstants;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

public class CowboyMod implements ModInitializer {
    public static final String MOD_ID = "western_cowboy";
    public static final Logger LOGGER = CowboyLog.LOGGER;
    // 本体 path 不能用 western_cowboy（与 namespace 同名）——官方 RoleArgumentType 对
    // `western_cowboy:xxx` 输入会截出 namespace 词 `western_cowboy`，而 getPath().startsWith()
    // 会幻影命中 path=western_cowboy 的本体 → 演员/影帝等子角色永远报「存在多重身份」
    // （huarolemods 等外部 mod 的 namespace 从不等于任何角色 path，故从不触发）。
    // 本体 path 改 cowboy 后，任何 western_cowboy:* 输入都只精确命中目标角色，互不冲突。
    public static final ResourceLocation COWBOY_ROLE_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "cowboy");
    public static final ResourceLocation KILLER_DUELIST_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "killer_duelist");
    public static final ResourceLocation NEUTRAL_DUELIST_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "neutral_duelist");
    public static SRERole WESTERN_COWBOY, KILLER_DUELIST, NEUTRAL_DUELIST;

    public static final EntityType<CowboyPuppetEntity> COWBOY_PUPPET =
        EntityType.Builder.of(CowboyPuppetEntity::new, MobCategory.MISC)
            .sized(0.6f, 1.8f).clientTrackingRange(64).updateInterval(20).build(null);

    @Override
    public void onInitialize() {
        LOGGER.info("Western Cowboy Addon initializing...");
        // 破法立场效果（牛仔对决中施加，显示名「破法立场」；禁背包/禁技能由 SRE 原生效果承担）
        Registry.register(BuiltInRegistries.MOB_EFFECT,
                ResourceLocation.fromNamespaceAndPath(MOD_ID, "spellbreak_stance"),
                new SpellBreakStanceEffect());
        Registry.register(BuiltInRegistries.ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cowboy_puppet"), COWBOY_PUPPET);
        FabricDefaultAttributeRegistry.register(COWBOY_PUPPET, CowboyPuppetEntity.createLivingAttributes());
        CowboyDuelPacket.register();
        CowboyDuelSyncS2C.registerType();
        DuelExamOpenC2S.register();
        SkinIconUploadPacket.register();

        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            NpcAiPaths.bindServer(server);
            WesternCowboyComponent.resetAll();
            try { DuelRecoveryStore.loadAndMarkRestarted(); }
            catch (Exception ex) { LOGGER.error("Duel recovery unavailable; new duels will fail closed", ex); }
        });
        ServerLifecycleEvents.SERVER_STARTED.register(LegacyActorRoleMigrator::migrate);
        ServerLifecycleEvents.SERVER_STOPPING.register(WesternCowboyComponent::endAllActiveDuelsOnServerStop);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> NpcAiPaths.unbindServer());
        ServerTickEvents.START_SERVER_TICK.register(WesternCowboyComponent::beforeServerTick);
        ServerTickEvents.END_SERVER_TICK.register(WesternCowboyComponent::tickServer);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                WesternCowboyComponent.onPlayerJoin(handler.getPlayer()));

        WESTERN_COWBOY = new WesternCowboyRole(COWBOY_ROLE_ID, 0xFFC4A46C, true, false, SRERole.MoodType.REAL, 100, false)
            .setCanPickUpRevolver(true).setCanSeeCoin(true).setCanUseInstinct(false)
            .setDefaultMax(1).setDefaultEnableChance(20).setDefaultEnableNeededPlayerCount(6).setCanBeRandomedByOtherRoles(true);

        TMMRoles.registerRole(WESTERN_COWBOY);

        // 让西部牛仔和列车普通角色使用相同的默认概率：不设置概率门槛，也不限制最低人数
        // 仅保留每局最多 1 人的上限，决斗相关角色不受此影响
        WESTERN_COWBOY.setDefaultEnableChance(-1).setDefaultEnableNeededPlayerCount(-1);

        // Killer-faction duelist — for killers entering duel
        KILLER_DUELIST = new WesternCowboyRole(KILLER_DUELIST_ID, 0xFF_884444, false, true, SRERole.MoodType.NONE, -1, false)
            .setDefaultMax(0).setDefaultEnableChance(0).setDefaultEnableNeededPlayerCount(0).setCanBeRandomedByOtherRoles(false);
        TMMRoles.registerRole(KILLER_DUELIST);

        // Neutral duelist — for non-killers
        NEUTRAL_DUELIST = new WesternCowboyRole(NEUTRAL_DUELIST_ID, 0xFF_888888, false, false, SRERole.MoodType.NONE, -1, false)
            .setDefaultMax(0).setDefaultEnableChance(0).setDefaultEnableNeededPlayerCount(0).setCanBeRandomedByOtherRoles(false);
        TMMRoles.registerRole(NEUTRAL_DUELIST);

        // 自家 /cowboy forcerole：修复 SRE 原版 /forceRole 对多身份角色的匹配 bug
        com.cowboymod.command.CowboyForceRoleCommand.register();
        // 监守者愤怒值测试命令：/cowboy warden anger set|add <player> <value>
        com.cowboymod.command.CowboyWardenAngerCommand.register();
        // 皮肤测试命令（3.4.55）：/cowboy skin give <player> yuebing（解锁 + 立刻装备）
        com.cowboymod.command.CowboySkinCommand.register();
        // 开箱池命令（3.4.64）：/cowboy cratepool [apply]（查看/立刻补池；启动时也会自动补一次）
        com.cowboymod.command.CowboyCratePoolCommand.register();

        // 十个新修饰符（用户 2026-11-13）：注册进上游 SREModifier 随机池 + 各效果的事件监听
        com.cowboymod.modifier.CowboyModifiers.register();
        // 修饰符调试命令：/cowboy modifier add|remove|list <player> <id>
        com.cowboymod.command.CowboyModifierCommand.register();

        // K币完成上报：游戏结束把完成名单发给网站（配合网站 K币系统 +10K币/人）
        com.cowboymod.game.KRewardReporter.register();

        // 局末聊天框广播：每局结束给全员发可点击消息「点击前往列车小网站！」
        com.cowboymod.game.GameEndAnnounce.register();

        // K卡投影纪念品（传说闪卡入游戏）：物品 + 变体数据组件（双侧注册）
        com.cowboymod.kcard.KcardMod.register();

        // Register empty shop entries for duelist roles
        try {
            Class<?> shopContent = Class.forName("io.wifi.starrailexpress.game.ShopContent");
            @SuppressWarnings("unchecked")
            var customEntries = (java.util.Map<ResourceLocation, java.util.List<?>>)
                shopContent.getDeclaredField("customEntries").get(null);
            // Put a 10000-gold lockpick so it's effectively unbuyable (blocks defaultKnifeEntries)
            Class<?> se = Class.forName("io.wifi.starrailexpress.util.ShopEntry");
            Class<?> st = Class.forName("dev.doctor4t.wathe.util.ShopEntry$Type");
            Object tool = Enum.valueOf((Class<Enum>) st, "TOOL");
            var lp = io.wifi.starrailexpress.index.TMMItems.LOCKPICK;
            var dummy = se.getConstructor(net.minecraft.world.item.ItemStack.class, int.class, st)
                .newInstance(new net.minecraft.world.item.ItemStack(lp), 10000, tool);
            var list = java.util.List.of(dummy);
            customEntries.put(KILLER_DUELIST_ID, list);
            customEntries.put(NEUTRAL_DUELIST_ID, list);
        } catch (Exception e) { LOGGER.warn("Failed to register duelist shop", e); }

        CowboyConfig.load();
        logStructureTemplatePresence();

        // Prevent duel revolver from dropping when shooting in arena
        io.wifi.starrailexpress.event.AllowShootRevolverDrop.EVENT.register((shooter, target) -> {
            for (var comp : WesternCowboyComponent.getAllActive()) {
                if (comp.isInArena() && comp.isDuelParticipant(shooter.getUUID()))
                    return io.wifi.starrailexpress.util.TrueFalseResult.FALSE;
            }
            return io.wifi.starrailexpress.util.TrueFalseResult.PASS;
        });

        // Intercept arena death (fires BEFORE body spawns) — we handle result ourselves.
        // 任何决斗参与者死亡（含决斗外因素）都拦截并按「本场决斗落败」结算：
        // 若 killer 不是另一名参与者，onDuelDeath 会把另一名参与者判胜并给盾；
        // 败者恢复后按巫毒补杀（"在决斗中失败！"），不再出现双方都不死。
        io.wifi.starrailexpress.event.AllowPlayerDeathWithKiller.EVENT.register((victim, killer, cause) -> {
            if (victim instanceof net.minecraft.server.level.ServerPlayer v) {
                WesternCowboyComponent comp = WesternCowboyComponent.findFightingDuel(v);
                if (comp != null) {
                    LOGGER.info("AllowPlayerDeathWithKiller intercepted for duel victim {}", v.getName().getString());
                    comp.onDuelDeath(v, killer instanceof net.minecraft.server.level.ServerPlayer k ? k : null);
                    return false; // Block death in arena — onDuelDeath resolves the duel
                }
            }
            return true;
        });

        // Safety net: also intercept AFTER shield (in case earlier SRE handlers
        // short-circuit the pre-shield AllowPlayerDeathWithKiller event)
        io.wifi.starrailexpress.event.AfterShieldAllowPlayerDeathWithKiller.EVENT.register((victim, killer, cause) -> {
            if (victim instanceof net.minecraft.server.level.ServerPlayer v) {
                WesternCowboyComponent comp = WesternCowboyComponent.findFightingDuel(v);
                if (comp != null) {
                    LOGGER.info("AfterShieldAllowPlayerDeathWithKiller intercepted for duel victim {}", v.getName().getString());
                    comp.onDuelDeath(v, killer instanceof net.minecraft.server.level.ServerPlayer k ? k : null);
                    return false;
                }
            }
            return true;
        });

        // Reset all cowboy state cleanly when a new game starts / ends (restoring any active duelists first)
        io.wifi.starrailexpress.event.OnGameStarted.EVENT.register(world -> {
            if (world instanceof ServerLevel sl) {
                WesternCowboyComponent.onMatchStarted(sl);
            }
            LOGGER.info("Western Cowboy: state reset on game started");
        });
        io.wifi.starrailexpress.event.OnGameTrueStarted.EVENT.register(world -> {
            if (world instanceof ServerLevel sl) {
                WesternCowboyComponent.onMatchStarted(sl);
            }
            LOGGER.info("Western Cowboy: state reset on game true started");
        });
        io.wifi.starrailexpress.event.OnGameEnd.EVENT.register((world, gameWorldComp) -> {
            if (world instanceof ServerLevel sl) {
                WesternCowboyComponent.endAllActiveDuels(sl, true);
            }
            LOGGER.info("Western Cowboy: state reset on game end");
        });

        // 决斗参与者死亡（无 killer 路径）+ 可叠加决斗护盾（拦截非决斗死亡并消耗一层）
        io.wifi.starrailexpress.event.AllowPlayerDeath.EVENT.register((player, deathReason) -> {
            if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                WesternCowboyComponent comp = WesternCowboyComponent.findFightingDuel(sp);
                if (comp != null) {
                    comp.onDuelDeath(sp, null);
                    return false;
                }
                if (WesternCowboyComponent.getShieldLayers(sp.getUUID()) > 0
                        && !WesternCowboyComponent.isExternalDeathThisTick(sp.getUUID())
                        && !isDuelParticipant(sp)) {
                    WesternCowboyComponent.consumeShield(sp.getUUID());
                    WesternCowboyComponent.syncPlayer(sp.getServer(), sp.getUUID());
                    sp.displayClientMessage(net.minecraft.network.chat.Component.literal("§e护盾抵消了这次死亡"), true);
                    sp.playNotifySound(net.minecraft.sounds.SoundEvents.ANVIL_LAND,
                            net.minecraft.sounds.SoundSource.MASTER, 0.5F, 1.0F);
                    return false;
                }
            }
            return true;
        });
        io.wifi.starrailexpress.event.AllowPlayerDeathWithKiller.EVENT.register((player, killer, deathReason) -> {
            if (player instanceof net.minecraft.server.level.ServerPlayer sp
                    && WesternCowboyComponent.getShieldLayers(sp.getUUID()) > 0
                    && !WesternCowboyComponent.isExternalDeathThisTick(sp.getUUID())
                    && !isDuelParticipant(sp)) {
                WesternCowboyComponent.consumeShield(sp.getUUID());
                WesternCowboyComponent.syncPlayer(sp.getServer(), sp.getUUID());
                sp.displayClientMessage(net.minecraft.network.chat.Component.literal("§e护盾抵消了这次死亡"), true);
                sp.playNotifySound(net.minecraft.sounds.SoundEvents.ANVIL_LAND,
                        net.minecraft.sounds.SoundSource.MASTER, 0.5F, 1.0F);
                return false;
            }
            return true;
        });

        // 监守者（3.3.0）：角色注册走 habitrain:role_extensions（WardenRoleExtension），
        // 这里只挂服务端 tick / 声音来源 / 护盾 / 生命周期清理。
        com.cowboymod.warden.WardenServerInit.register();

        // 皮肤包定义/音效/特效已迁移至 CowboySkinsRegistrar（habitrain_lottery_skins 入口点），
        // 此处仅保留网络包、服务端开关同步与开箱池生命周期钩子。
        com.cowboymod.grenade.YuebingGrenade.registerNetwork();
        com.cowboymod.knife.YiyiBlade.registerNetwork();
        com.cowboymod.knife.KgRevolverServerInit.register();
        com.cowboymod.knife.YiyiBladeActionServerInit.register();

        // 小镇做题家交卷回包：清除「决斗中做题」暂停标记（发卷由客户端 DuelExamClientBridge 通知）。
        ServerPlayNetworking.registerGlobalReceiver(
                org.agmas.noellesroles.packet.ProblemSetEventC2SPacket.ID,
                (payload, context) -> {
                    if (payload.forced()) {
                        com.cowboymod.duel.DuelExamTracker.consumed(context.player().getUUID());
                    }
                });

        LOGGER.info("Western Cowboy Addon initialized!");

        // Initialize Vengeance Agent role (HuaRoleMods addon) as a separate role
        new xiao.hua.Huarolemods().onInitialize();
    }

    private static boolean isDuelParticipant(net.minecraft.server.level.ServerPlayer sp) {
        for (var comp : WesternCowboyComponent.getAllActive()) {
            if (comp.isDuelParticipant(sp.getUUID()) && comp.isInArena()) return true;
        }
        return false;
    }

    // 赌徒在决斗中的死亡与其它角色一样由 AllowPlayerDeath 决斗拦截统一结算。

    private static void logStructureTemplatePresence() {
        if (CowboyConfig.structureTemplateParts.isEmpty()) {
            LOGGER.info("Western Cowboy: no multi-part structure template configured");
            return;
        }
        int found = 0;
        for (int i = 0; i < CowboyConfig.structureTemplateParts.size(); i++) {
            String path = "data/western_cowboy/structures/duel_arena_" + (i + 1) + ".nbt";
            try (var is = CowboyMod.class.getClassLoader().getResourceAsStream(path)) {
                if (is != null) {
                    found++;
                    LOGGER.info("Western Cowboy: found structure template part {}", path);
                } else {
                    LOGGER.warn("Western Cowboy: missing structure template part {}", path);
                }
            } catch (Exception e) {
                LOGGER.warn("Western Cowboy: failed to check structure template part {}", path, e);
            }
        }
        LOGGER.info("Western Cowboy: structure template parts found {}/{}", found, CowboyConfig.structureTemplateParts.size());
    }
}
