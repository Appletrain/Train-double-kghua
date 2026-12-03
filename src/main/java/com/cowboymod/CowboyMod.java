package com.cowboymod;

import com.cowboymod.actor.ActorHandler;
import com.cowboymod.actor.ActorRole;
import com.cowboymod.actor.EmperorRole;
import com.cowboymod.actor.item.ActorItems;
import com.cowboymod.actor.network.ActorAudiencePayload;
import com.cowboymod.actor.network.ActorDisguisePayload;
import com.cowboymod.actor.network.ActorKillerDisguisePayload;
import com.cowboymod.entity.CowboyPuppetEntity;
import com.cowboymod.network.CowboyDuelPacket;
import com.cowboymod.network.SkinIconUploadPacket;
import io.wifi.starrailexpress.SREConfig;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.game.GameConstants;
import net.fabricmc.api.ModInitializer;
import org.agmas.noellesroles.role.ModRoles;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class CowboyMod implements ModInitializer {
    public static final String MOD_ID = "western_cowboy";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    // 本体 path 不能用 western_cowboy（与 namespace 同名）——官方 RoleArgumentType 对
    // `western_cowboy:xxx` 输入会截出 namespace 词 `western_cowboy`，而 getPath().startsWith()
    // 会幻影命中 path=western_cowboy 的本体 → 演员/影帝等子角色永远报「存在多重身份」
    // （huarolemods 等外部 mod 的 namespace 从不等于任何角色 path，故从不触发）。
    // 本体 path 改 cowboy 后，任何 western_cowboy:* 输入都只精确命中目标角色，互不冲突。
    public static final ResourceLocation COWBOY_ROLE_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "cowboy");
    public static final ResourceLocation KILLER_DUELIST_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "killer_duelist");
    public static final ResourceLocation NEUTRAL_DUELIST_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "neutral_duelist");
    public static SRERole WESTERN_COWBOY, KILLER_DUELIST, NEUTRAL_DUELIST, ACTOR, EMPEROR;

    // 演员/影帝（2.2.0 机制调整后重新上线：商店改精简、演员无杀手商店与杀手技能；2026-08-29）。
    // 改 false 重新构建部署即下线；注意 ActorHandler 直接访问 ACTOR/EMPEROR 静态字段，必须与其一起开关
    public static final boolean ENABLE_ACTOR_ROLES = true;

    public static final EntityType<CowboyPuppetEntity> COWBOY_PUPPET =
        EntityType.Builder.of(CowboyPuppetEntity::new, MobCategory.MISC)
            .sized(0.6f, 1.8f).clientTrackingRange(64).updateInterval(20).build("cowboy_puppet");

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
        SkinIconUploadPacket.register();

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

        if (ENABLE_ACTOR_ROLES) {
            // Actor role（演员，独赢中立）：状态机 + 伪装 S2C
            ACTOR = TMMRoles.registerRole(new ActorRole());
            // Emperor role（影帝，独赢中立，紫色）：有演员的对局 10% 概率生成，被演员直接绑定为观众
            EMPEROR = TMMRoles.registerRole(new EmperorRole());
            // 演员相关角色：变形者 + 影帝（单向 addRelatedRole，只在演员的角色介绍页「相关角色」分组渲染）
            // 注：变形者 = ModRoles.MORPHLING（noellesroles:morphling，中文名见其 lang；SKINCRAWLER 是「窃皮者」，勿混淆）
            ACTOR.addRelatedRole(ModRoles.MORPHLING, EMPEROR);
            ActorHandler.register();
            PayloadTypeRegistry.playS2C().register(ActorDisguisePayload.TYPE, ActorDisguisePayload.CODEC);

            // 演员专属武器：玩具枪 / 道具小刀（独立冷却 15s / 原版刀 CD）。
            // SRE 冷却按物品查表，必须注册新物品并写入 ITEM_COOLDOWNS
            // （SRE 的 GameConstants.init 在 mod 初始化期先执行，这里 put 不会被清；开局再补一次防配置重载）
            // 刀对齐 SRE 原版匕首：SREConfig.knifeCooldown × 20 tick（默认 30s=600）
            ActorItems.register();
            GameConstants.ITEM_COOLDOWNS.put(ActorItems.ACTOR_REVOLVER, 300); // 15s
            GameConstants.ITEM_COOLDOWNS.put(ActorItems.ACTOR_KNIFE, SREConfig.instance().knifeCooldown * 20); // 默认 30s

            // 观众身份同步（S2C，仅发给演员本人）：右下角 HUD + 灰色高亮
            PayloadTypeRegistry.playS2C().register(ActorAudiencePayload.TYPE, ActorAudiencePayload.CODEC);
            // 杀手伪装身份同步（S2C，全员广播）：观众是杀手方时演员的伪装身份
            PayloadTypeRegistry.playS2C().register(ActorKillerDisguisePayload.TYPE, ActorKillerDisguisePayload.CODEC);
        }
        // 自家 /cowboy forcerole：修复 SRE 原版 /forceRole 对 western_cowboy:actor 的多重身份 bug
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
            var lp = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("noellesroles", "lockpick"));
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

        // 演员的玩具枪 / 巡警手枪：击杀别的玩家不掉落（死亡时仍正常掉落）
        io.wifi.starrailexpress.event.AllowShootRevolverDrop.EVENT.register((shooter, target) -> {
            if (ActorHandler.isActor(shooter)
                    && (shooter.getMainHandItem().is(ActorItems.ACTOR_REVOLVER)
                        || shooter.getMainHandItem().is(org.agmas.noellesroles.init.ModItems.PATROLLER_REVOLVER)))
                return io.wifi.starrailexpress.util.TrueFalseResult.FALSE;
            return io.wifi.starrailexpress.util.TrueFalseResult.PASS;
        });

        // Intercept arena death (fires BEFORE body spawns) — we handle result ourselves
        // This is the PRIMARY duel death handler: prevents death in arena and resolves the duel.
        io.wifi.starrailexpress.event.AllowPlayerDeathWithKiller.EVENT.register((victim, killer, cause) -> {
            if (victim instanceof net.minecraft.server.level.ServerPlayer v
                    && killer instanceof net.minecraft.server.level.ServerPlayer k) {
                for (var comp : WesternCowboyComponent.getAllActive()) {
                    if (comp.isInArena() && comp.isDuelParticipant(v.getUUID())) {
                        LOGGER.info("AllowPlayerDeathWithKiller intercepted for duel victim {}", v.getName().getString());
                        comp.onDuelDeath(v, k);
                        return false; // Block death in arena — onDuelDeath resolves the duel
                    }
                }
            }
            return true;
        });

        // Safety net: also intercept AFTER shield (in case earlier SRE handlers
        // short-circuit the pre-shield AllowPlayerDeathWithKiller event)
        io.wifi.starrailexpress.event.AfterShieldAllowPlayerDeathWithKiller.EVENT.register((victim, killer, cause) -> {
            if (victim instanceof net.minecraft.server.level.ServerPlayer v
                    && killer instanceof net.minecraft.server.level.ServerPlayer k) {
                for (var comp : WesternCowboyComponent.getAllActive()) {
                    if (comp.isInArena() && comp.isDuelParticipant(v.getUUID())) {
                        LOGGER.info("AfterShieldAllowPlayerDeathWithKiller intercepted for duel victim {}", v.getName().getString());
                        comp.onDuelDeath(v, k);
                        return false;
                    }
                }
            }
            return true;
        });

        // Reset all cowboy state when a new game starts / ends
        io.wifi.starrailexpress.event.OnGameStarted.EVENT.register(world -> {
            WesternCowboyComponent.resetAll();
            LOGGER.info("Western Cowboy: state reset on game started");
        });
        io.wifi.starrailexpress.event.OnGameTrueStarted.EVENT.register(world -> {
            WesternCowboyComponent.resetAll();
            LOGGER.info("Western Cowboy: state reset on game true started");
        });
        io.wifi.starrailexpress.event.OnGameEnd.EVENT.register((world, gameWorldComp) -> {
            WesternCowboyComponent.resetAll();
            LOGGER.info("Western Cowboy: state reset on game end");
        });

        // Stackable duel shield: intercept non-duel deaths and consume one layer
        io.wifi.starrailexpress.event.AllowPlayerDeath.EVENT.register((player, deathReason) -> {
            if (player instanceof net.minecraft.server.level.ServerPlayer sp
                    && WesternCowboyComponent.getShieldLayers(sp.getUUID()) > 0
                    && !isDuelParticipant(sp)) {
                WesternCowboyComponent.consumeShield(sp.getUUID());
                sp.displayClientMessage(net.minecraft.network.chat.Component.literal("§e护盾抵消了这次死亡"), true);
                sp.playNotifySound(net.minecraft.sounds.SoundEvents.ANVIL_LAND,
                        net.minecraft.sounds.SoundSource.MASTER, 0.5F, 1.0F);
                return false;
            }
            return true;
        });
        io.wifi.starrailexpress.event.AllowPlayerDeathWithKiller.EVENT.register((player, killer, deathReason) -> {
            if (player instanceof net.minecraft.server.level.ServerPlayer sp
                    && WesternCowboyComponent.getShieldLayers(sp.getUUID()) > 0
                    && !isDuelParticipant(sp)) {
                WesternCowboyComponent.consumeShield(sp.getUUID());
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

        // 玥饼手雷（3.4.54）：YueBing423 主播周边手雷皮肤（皮肤定义 / SRE 皮肤表 / 爆炸 impact / S2C 包）
        com.cowboymod.grenade.YuebingGrenade.register();

        // 一一刃（3.4.73）：yiyiyiyi1 主播专属刀皮（6 段动画，含左键攻击；
        //   第三人称 = 由作者「第三人称」动画反解的 3D 物品模型）
        com.cowboymod.knife.YiyiBlade.register();
        // 一一圣刃（3.4.73）：同主播专属球棒皮（3 段动画；
        //   第三人称 = 由作者「第三人称位置」动画反解，双手握点/朝向同模型）
        com.cowboymod.knife.YiyiHolyBlade.register();
        // kg 左轮（3.4.80）：枪皮（4 段动画 + 8 个 jar 内音效 + 枪口烟/火光 + 第三人称手臂联动）
        com.cowboymod.knife.KgRevolver.register();
        com.cowboymod.knife.KgRevolverServerInit.register();
        // K护手剑（3.4.85）：球棒皮，4 段动画（拿出 + 挥动1/2/3，每段播完停在末帧）
        com.cowboymod.knife.KgSword.register();
        // 一一刃动作开关（3.4.88）：按玩家持久化 + 登录/变更时全量同步（第三人称是否外放）
        com.cowboymod.knife.YiyiBladeActionServerInit.register();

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
