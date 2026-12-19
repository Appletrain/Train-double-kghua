package com.cowboymod.warden;

import com.habitrain.core.api.role.v3.RoleBehaviorBootstrap;
import com.habitrain.core.api.role.v3.RoleBindings;
import com.habitrain.core.api.role.v3.RoleKey;
import com.habitrain.core.api.role.v3.definition.RoleCompatibilityProfile;
import com.habitrain.core.api.role.v3.definition.RoleDefinition;
import com.habitrain.core.api.role.v3.definition.RoleEconomyProfile;
import com.habitrain.core.api.role.v3.definition.RoleFactionProfile;
import com.habitrain.core.api.role.v3.definition.RolePresentation;
import com.habitrain.core.api.role.v3.definition.RoleSpawnProfile;
import com.habitrain.core.api.role.v3.definition.RoleVisibilityProfile;
import com.habitrain.core.api.role.v3.skill.RoleSkillSpec;
import com.cowboymod.warden.shop.WardenShop;
import io.wifi.starrailexpress.api.SRERole;
import net.fabricmc.loader.api.FabricLoader;
import org.agmas.noellesroles.config.SpawnInfoConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 西部牛仔角色包的 v3 行为入口（{@code sre:role_bootstrap}）。
 *
 * 服务端数据包声明角色 ID，启动回调绑定原生角色和监守者的受管行为。
 * SRE 在接受行为描述后收集角色组件键。
 *
 * 技能顺序 = 客户端切换顺序：0 深暗回响、1 音波尖啸、2 尖啸共鸣；
 * 第 4 个是隐藏的切换定义（shifted + modeSwitch），不进入可选列表/HUD。
 */
public class WardenRoleExtension implements RoleBehaviorBootstrap {
    private static final Logger LOGGER = LoggerFactory.getLogger("western_cowboy/warden");

    @Override
    public void register(io.wifi.starrailexpress.api.registry.RoleBootstrap.Context context) {
        com.cowboymod.CowboyMod.prepareRoleBehaviors();
        xiao.hua.init.HuaRoles.register();
        context.bindBehavior(com.cowboymod.CowboyMod.WESTERN_COWBOY);
        context.bindBehavior(com.cowboymod.CowboyMod.KILLER_DUELIST);
        context.bindBehavior(com.cowboymod.CowboyMod.NEUTRAL_DUELIST);
        context.bindBehavior(xiao.hua.init.HuaRoles.VENGEANCE_AGENT);
        RoleBehaviorBootstrap.super.register(context);
    }

    @Override
    public void register(RoleBindings registrar) {
        RoleDefinition definition = RoleDefinition.builder(RoleKey.of(WardenConstants.MOD_ID, "warden"))
                .presentation(RolePresentation.builder()
                        .color(0xFF0E3B36)
                        .moodType(SRERole.MoodType.FAKE)
                        .nameKey("role.western_cowboy.warden.name")
                        .descriptionKey("role.western_cowboy.warden.description")
                        .simpleDescriptionKey("role.western_cowboy.warden.simple")
                        .objectivesKey("role.western_cowboy.warden.objectives")
                        .icon("western_cowboy:textures/role/warden.png")
                        .build())
                .faction(RoleFactionProfile.builder().killer().build())
                .spawn(RoleSpawnProfile.builder()
                        .defaultMax(1)
                        // 2026-11-02 用户最终口径：只在 24 人及以上刷新，刷新权重与其他杀手一致。
                        //   needPlayerCount(24) = 人数下限；< 24 人时 getRoundMaxCount() 直接归零
                        //   maxPlayerCount(-1)  = 不设人数上限（★ 这里填 24 会变成「最多 24 人」，
                        //                         即 25 人以上反而永远不刷——10-30 的线上配置就踩过这个坑）
                        //   enableChance(-1)    = 不掷每局概率骰（0..10000；100 = 1%，10000 = 100%）
                        // Core builder 默认是 100/0（enableChance=100 只有 1% 过骰、maxPlayerCount=0
                        // 让任何非空对局归零），必须显式覆盖成 -1。
                        // ★ 服务端 config/starrailexpress-spawninfo.json 会覆盖这里的默认值：
                        //   western_cowboy:warden = {minEnabledPlayer:24, maxEnabledPlayer:-1,
                        //                            enableChance:-1, maxSpawn:1}
                        // ★ harpymodloader.json 的 roleWeights 里不要给 warden 单独写 0.1/其它小于 1 的
                        //   权重；缺省即 1.0，与普通杀手同权重。
                        .enableChance(-1)
                        .needPlayerCount(24)
                        .maxPlayerCount(-1)
                        .build())
                .compatibility(RoleCompatibilityProfile.builder()
                        .componentKey(WardenComponents.key())
                        .canBeRandomed()
                        .occupiedRoleCount(1)
                        .build())
                .visibility(RoleVisibilityProfile.builder()
                        .canUseInstinct()
                        // 3.4.19 用户口径：监守者开直觉（直觉=夜视）时必须有夜视效果
                        .instinctNightVision()
                        .canSeeTeammateKiller(true)
                        .build())
                .economy(RoleEconomyProfile.builder()
                        .live(WardenShop::entries)
                        .build())
                .skills(
                        RoleSkillSpec.of(WardenSkills.DEEP_DARK_ECHO),
                        RoleSkillSpec.of(WardenSkills.SONIC_SCREECH),
                        RoleSkillSpec.of(WardenSkills.SHRIEK_RESONANCE),
                        RoleSkillSpec.of(WardenSkills.SWITCH_SKILL))
                // 3.4.44：不要设置 book —— v3 的 RoleBookContent.of(...) 是 replaceAll 语义，
                // 会把列车原版介绍界面（简介/详细介绍/物品商店/初始物品/故事）整组清掉，
                // 换成我们自绘的纯文本页。角色介绍必须走原版标签页：
                //   简介   = 名字 + announcement.star.goals.warden + simple description
                //   详细介绍 = role.western_cowboy.warden.description
                //   商店   = WardenShop.entries()（物品图标 + 价格 + 悬停说明）
                //   故事   = star.story.role.warden
                .maxSprintTime(Integer.MAX_VALUE)
                .canSeeTime(true)
                .build();

        SRERole role = registrar.bind(definition);
        if (role != null) {
            // 2026-12-10：允许 xiaoyu 的「角色概率生成修改终端」直接修改监守者的
            // 概率/每局上限/最低人数/最高人数（终端只接受 canSetSpawnInfoInConfig=true 的角色）。
            // 旧版 jar 为了让服务器忽略 spawninfo 里的倒挂旧条目而锁成 false；现在改为
            // 首次启动时一次性修复旧条目（maxEnabledPlayer 24 -> -1），之后完全交给配置层。
            role.setCanSetSpawnInfoInConfig(true);
            migrateLegacyWardenSpawnConfig(role);
        }
        LOGGER.info("Registered warden role as {}", role == null ? "null" : role.identifier());
    }

    /**
     * 一次性迁移：旧版默认生成的 western_cowboy:warden 条目是
     * min=24 / maxPlayer=24 / chance=-1 / maxSpawn=1，其中 maxPlayer=24 会被当作
     * 「最多 24 人」，导致 24 人以上永远不刷。把它改成 -1（不设上限）后写回配置，
     * 并落一个标记文件，之后不再覆盖管理员（或 xiaoyu 终端）的任何修改。
     */
    private static void migrateLegacyWardenSpawnConfig(SRERole role) {
        try {
            Path marker = FabricLoader.getInstance().getConfigDir()
                    .resolve("western_cowboy-warden-spawn-v2.migrated");
            if (Files.exists(marker)) {
                return;
            }
            SpawnInfoConfig config = SpawnInfoConfig.instance();
            SpawnInfoConfig.SpawnInfo entry = config.roleDetails.maps.get(role.identifier());
            if (entry != null
                    && entry.minEnabledPlayer == 24
                    && entry.maxEnabledPlayer == 24
                    && entry.enableChance == -1
                    && entry.maxSpawn == 1) {
                entry.maxEnabledPlayer = -1;
                SpawnInfoConfig.HANDLER.save();
                LOGGER.info("Migrated legacy warden spawn config: maxEnabledPlayer 24 -> -1");
            }
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, "migrated");
        } catch (Throwable failure) {
            LOGGER.warn("Failed to migrate legacy warden spawn config", failure);
        }
    }
}
