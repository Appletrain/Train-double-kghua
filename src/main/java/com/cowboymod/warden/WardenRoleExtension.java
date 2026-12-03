package com.cowboymod.warden;

import com.habitrain.core.api.role.v2.RoleExtensionEntrypoint;
import com.habitrain.core.api.role.v2.RoleExtensionRegistrar;
import com.habitrain.core.api.role.v2.RoleKey;
import com.habitrain.core.api.role.v2.definition.RoleCompatibilityProfile;
import com.habitrain.core.api.role.v2.definition.RoleDefinition;
import com.habitrain.core.api.role.v2.definition.RoleEconomyProfile;
import com.habitrain.core.api.role.v2.definition.RoleFactionProfile;
import com.habitrain.core.api.role.v2.definition.RolePresentation;
import com.habitrain.core.api.role.v2.definition.RoleSpawnProfile;
import com.habitrain.core.api.role.v2.definition.RoleVisibilityProfile;
import com.habitrain.core.api.role.v2.skill.RoleSkillSpec;
import com.cowboymod.warden.shop.WardenShop;
import io.wifi.starrailexpress.api.SRERole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 监守者 v2 注册入口（{@code habitrain:role_extensions}）。
 *
 * 不调用 TMMRoles.registerRole / addRoleComponents：
 * core 的 RoleExtensionRegistry 会完成注册并把 componentKey 加入 COMPONENT_KEYS。
 *
 * 技能顺序 = 客户端切换顺序：0 深暗回响、1 音波尖啸、2 尖啸共鸣；
 * 第 4 个是隐藏的切换定义（shifted + modeSwitch），不进入可选列表/HUD。
 */
public class WardenRoleExtension implements RoleExtensionEntrypoint {
    private static final Logger LOGGER = LoggerFactory.getLogger("western_cowboy/warden");

    @Override
    public void register(RoleExtensionRegistrar registrar) {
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
                // 3.4.44：不要设置 book —— v2 的 RoleBookContent.of(...) 是 replaceAll 语义，
                // 会把列车原版介绍界面（简介/详细介绍/物品商店/初始物品/故事）整组清掉，
                // 换成我们自绘的纯文本页。角色介绍必须走原版标签页：
                //   简介   = 名字 + announcement.star.goals.warden + simple description
                //   详细介绍 = role.western_cowboy.warden.description
                //   商店   = WardenShop.entries()（物品图标 + 价格 + 悬停说明）
                //   故事   = star.story.role.warden
                .maxSprintTime(Integer.MAX_VALUE)
                .canSeeTime(true)
                .build();

        SRERole role = registrar.add(definition);
        if (role != null) {
            // 3.4.66：刷新参数只认 jar，拒绝 config/starrailexpress-spawninfo.json 覆盖。
            // 该文件里的角色条目是「第一次生成配置」时按当时的默认值落盘的，之后
            // 换 jar 也不会自动更新；旧条目里的 maxEnabledPlayer=24 会被当成上限
            // （>24 人永久归零），导致「24 人以下刷、24 人以上不刷」的倒挂。
            // 另外两个自建角色（西部牛仔、连环杀手）从来不用改配置，只是因为它们
            // 根本没有这个文件的条目、配置层从不去碰它们；这里把监守者设成同一类
            // 「不写配置」的角色，任何服务器（含已经存了旧条目的）都不需要手改。
            role.setCanSetSpawnInfoInConfig(false);
        }
        LOGGER.info("Registered warden role as {}", role == null ? "null" : role.identifier());
    }
}
