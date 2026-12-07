package com.cowboymod.actor.client;

import com.cowboymod.actor.ActorRole;
import com.cowboymod.actor.EmperorRole;
import com.cowboymod.actor.network.ActorAudiencePayload;
import com.cowboymod.actor.network.ActorDisguisePayload;
import com.cowboymod.actor.network.ActorKillerDisguisePayload;
import io.wifi.starrailexpress.api.RoleSkill;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.client.SREClient;
import io.wifi.starrailexpress.client.gui.RoleNameRenderer;
import io.wifi.starrailexpress.client.util.ClientSkinCache;
import io.wifi.starrailexpress.event.OnGettingPlayerSkin;
import io.wifi.starrailexpress.event.OnGettingPlayerSkin.PlayerSkinResult;
import io.wifi.starrailexpress.event.client.OnRenderRoleName;
import io.wifi.starrailexpress.event.client.RoleInstinctEvents;
import io.wifi.starrailexpress.game.GameUtils;
import io.wifi.starrailexpress.util.Color;
import io.wifi.starrailexpress.util.TrueFalseAndCustomResult;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import org.agmas.noellesroles.client.event.RoleHudRenderCallback;
import org.agmas.noellesroles.role.ModRoles;
import org.agmas.noellesroles.utils.RoleUtils;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 演员客户端：
 * 1. 伪装：演员 → 观众 的皮肤 + 头顶名覆盖（与变形者/窃皮者同思路）
 * 2. 观众 HUD：屏幕右下角灰色「观众：&lt;名&gt;」（ActorAudiencePayload 驱动）
 * 3. 观众直觉发光：OBSERVER_HIGHLIGHT_EVENT 注册直觉高亮（SRE 官方管线，同小丑/冤仇代行），
 *    观众灰色透墙发光（任意距离定位，常驻）+ 25 格内其他存活玩家金色发光（小丑透视）。
 *    直觉统一：观众是好人/杀手完全一致（无杀手直觉、无狼人红色）——2.2.6 起取消扮演杀手的杀手直觉
 * 4. 杀手伪装（观众是杀手/杀手方中立时，ActorKillerDisguisePayload 驱动）：
 *    - 观众视角：演员显示为随机杀手身份（透墙金色/角色色 + 头顶杀手名 + 同伙标签），
 *      其他玩家视角不显示任何伪装
 *    - 演员视角：「扮演：X」金色 HUD 提示；2.2.0 起演员不再注册伪装身份的主动技能
 */
public final class ActorClient {
    private ActorClient() {}

    /** 演员 UUID → 观众 UUID（皮肤伪装映射） */
    private static final Map<UUID, UUID> SKINS = new ConcurrentHashMap<>();

    /** 观众 HUD/高亮状态（仅演员本人收到 ActorAudiencePayload） */
    private static volatile UUID audienceId = null;
    private static volatile String audienceName = null;
    private static volatile boolean isActor = false;

    /** 分支2（观众是杀手方）状态：观众自知 + 演员伪装身份（ActorKillerDisguisePayload 全员广播） */
    private static volatile boolean isAudience = false;
    private static volatile ResourceLocation killerDisguiseId = null;

    /** 25 格小丑透视距离 */
    private static final double OBSERVER_RANGE = 25.0;

    /** 影帝伪装：演员准星对准影帝（自己的观众）时显示的随机平民身份（按观众缓存，换观众重掷防闪烁） */
    private static volatile ResourceLocation civilianDisguiseId = null;
    private static volatile UUID civilianDisguiseAudience = null;

    /** 平民伪装池：SERoles 无平民角色 → TMMRoles.CIVILIAN + noellesroles 10 个好人角色 */
    private static final List<ResourceLocation> CIVILIAN_DISGUISE_POOL = List.of(
            TMMRoles.CIVILIAN.identifier(),
            ModRoles.PATROLLER.identifier(),
            ModRoles.DOCTOR.identifier(),
            ModRoles.ATTENDANT.identifier(),
            ModRoles.CHEF.identifier(),
            ModRoles.ACCOUNTANT.identifier(),
            ModRoles.SINGER.identifier(),
            ModRoles.ATHLETE.identifier(),
            ModRoles.PSYCHOLOGIST.identifier(),
            ModRoles.PHOTOGRAPHER.identifier(),
            ModRoles.PAINTER.identifier()
    );

    /**
     * 影帝的平民伪装：按观众缓存随机（换观众重掷、同一观众固定——防准星移开再移回时名字闪烁）。
     * 运行时过滤未加载/已移除的角色，CIVILIAN 恒在兜底。audience == null → 清除缓存返回 null。
     */
    private static ResourceLocation civilianDisguiseFor(UUID audience) {
        if (audience != null && audience.equals(civilianDisguiseAudience) && civilianDisguiseId != null) {
            return civilianDisguiseId;
        }
        civilianDisguiseAudience = audience;
        civilianDisguiseId = null;
        if (audience == null) return null;
        List<ResourceLocation> pool = CIVILIAN_DISGUISE_POOL.stream()
                .filter(id -> RoleUtils.getRole(id) != null)
                .toList();
        if (pool.isEmpty()) {
            civilianDisguiseId = TMMRoles.CIVILIAN.identifier();
        } else {
            Minecraft client = Minecraft.getInstance();
            civilianDisguiseId = pool.get(
                    client.level != null ? client.level.random.nextInt(pool.size()) : 0);
        }
        return civilianDisguiseId;
    }

    public static void register() {
        ClientPlayNetworking.registerGlobalReceiver(ActorDisguisePayload.TYPE,
            (payload, ctx) -> ctx.client().execute(() -> {
                if (payload.actorId() == null) {
                    // 清除包：只清自己的键，不碰其他系统写入的头顶名
                    for (UUID id : SKINS.keySet()) {
                        RoleNameRenderer.displayTags.remove(id);
                    }
                    SKINS.clear();
                    return;
                }
                if (payload.audienceId() != null && payload.audienceName() != null) {
                    SKINS.put(payload.actorId(), payload.audienceId());
                    RoleNameRenderer.displayTags.put(payload.actorId(), payload.audienceName());
                } else {
                    SKINS.remove(payload.actorId());
                    RoleNameRenderer.displayTags.remove(payload.actorId());
                }
            }));

        // 观众身份同步：audienceId == null → 清除（观众死亡/演员变身/演员死亡/游戏结束）
        // 分支2 时观众本人也会收到（isActor=false, isAudience=true），驱动演员伪装显示
        ClientPlayNetworking.registerGlobalReceiver(ActorAudiencePayload.TYPE,
            (payload, ctx) -> ctx.client().execute(() -> {
                isActor = payload.isActor();
                audienceId = payload.audienceId();
                audienceName = payload.audienceName();
                com.cowboymod.actor.ActorHandler.setClientKillerSideAudience(payload.killerSideAudience());
                UUID selfId = ctx.client().player != null ? ctx.client().player.getUUID() : null;
                if (!isActor && payload.audienceId() != null && payload.audienceId().equals(selfId)) {
                    isAudience = true; // 我是观众（分支2）
                } else if (!isActor) {
                    isAudience = false;
                }
            }));

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            for (UUID id : SKINS.keySet()) {
                RoleNameRenderer.displayTags.remove(id);
            }
            SKINS.clear();
            audienceId = null;
            audienceName = null;
            isActor = false;
            isAudience = false;
            killerDisguiseId = null;
            civilianDisguiseId = null;
            civilianDisguiseAudience = null;
            com.cowboymod.actor.ActorHandler.setClientKillerSideAudience(false);
        });

        // 杀手伪装身份同步（全员广播；actorId == null → 清除）
        ClientPlayNetworking.registerGlobalReceiver(ActorKillerDisguisePayload.TYPE,
            (payload, ctx) -> ctx.client().execute(() -> {
                if (payload.actorId() == null || payload.disguiseRoleId() == null) {
                    killerDisguiseId = null;
                    if (!isActor) isAudience = false;
                    RoleSkill.unregister(ActorRole.ID); // 清技能栏注册（演员客户端）
                    return;
                }
                killerDisguiseId = payload.disguiseRoleId();
            }));

        // 右下角灰色「观众：<名>」
        HudRenderCallback.EVENT.register(ActorClient::renderAudienceHud);

        // 扮演杀手时右下角提示「扮演：<杀手名>」（魔术师同款管线 RoleHudRenderCallback，金色）
        RoleHudRenderCallback.EVENT.register(ActorRole.ID, (context, tickCounter) -> {
            Minecraft client = Minecraft.getInstance();
            if (client.player == null || SREClient.isPlayerSpectator()) return;
            if (!isActor || killerDisguiseId == null) return;
            SRERole disguise = RoleUtils.getRole(killerDisguiseId);
            if (disguise == null) return;
            Component roleText = Component.translatable("announcement.star.role." + killerDisguiseId.getPath());
            Component fullText = Component.translatable("cowboy.actor.cosplay", roleText)
                    .withStyle(ChatFormatting.GOLD);
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            int tw = client.font.width(fullText);
            context.drawString(client.font, fullText, sw - tw - 10, sh - 35, 0xFFD700);
        });

        // 演员直觉发光：走 SRE 官方直觉高亮管线（OBSERVER_HIGHLIGHT_EVENT，按查看者角色 ID 注册 → 仅演员本人触发）。
        // OBSERVER 块在管线 !instinctEnabled 拦截（InstinctManager）之前执行 → 观众灰色可无条件常驻。
        // 统一直觉（观众是好人/杀手完全一致，无杀手直觉——2.2.6 起取消扮演杀手的杀手直觉与狼人红色）：
        //  - 观众：任意距离灰色定位（常驻、不限距离，不需直觉，直觉下同样为灰色；观众是杀手也不发光，不暴露身份）
        //  - 其他存活玩家：25 格内金色（演员色，小丑透视）——仅直觉开启（按 Alt）时显示
        //  - 25 格外：无任何高亮（disallow 短路 SRE 兜底绿色）
        // 观众死亡 → 演员变身成观众（服务端 changeRole 成观众职业，继承观众的一切含直觉）→ 演员身份
        // 消失 → OBSERVER 按 ActorRole.ID 查不到函数自动失效 → 透视归观众角色的原版直觉（用户确认方向）。
        // 仍要 !isActor disallow 的原因：客户端 isActor 清除包（sendAudience null）可能先于角色变更包
        // 到达 → 窗口期 self 角色还是 ActorRole 且 isActor=false → 若 pass 会漏到 SRE 管线末尾对存活
        // 玩家兜底渲染平民绿（CIVILIAN.color()，无限距离）→ 2.2.6 的全员绿就是这么来的。disallow 短路。
        RoleInstinctEvents.OBSERVER_HIGHLIGHT_EVENT.register(ActorRole.ID, (client, self, target, hasInstinct) -> {
            if (!(target instanceof Player p)) {
                return TrueFalseAndCustomResult.pass();
            }
            if (!GameUtils.isPlayerAliveAndSurvival(p) || p.getUUID().equals(self.getUUID())) {
                return TrueFalseAndCustomResult.pass();
            }
            if (!isActor) {
                return TrueFalseAndCustomResult.disallow(); // 无观众（观众已死/未绑定）→ 演员透视随变身移交观众角色，此处短路
            }
            if (audienceId != null && p.getUUID().equals(audienceId)) {
                return TrueFalseAndCustomResult.custom(Color.GRAY.getRGB()); // 观众灰色常亮（任意距离、无条件；观众是杀手也不发光）
            }
            if (hasInstinct && self.distanceTo(p) <= OBSERVER_RANGE) {
                return TrueFalseAndCustomResult.custom(ActorRole.COLOR); // 25 格小丑透视（金色）
            }
            // 25 格外不显示任何高亮：disallow（isFalse）短路掉 SRE 的兜底绿色
            return TrueFalseAndCustomResult.disallow();
        });

        // 观众视角的演员伪装色：所有查看演员的客户端都会触发（注册键 = 演员角色 ID），
        // 只有观众客户端（isAudience）返回伪装杀手的角色色 → 透墙金色/角色色；
        // 其他玩家 pass → 视角内不显示任何伪装（用户要求：仅观众显示，其他杀手不显示）
        RoleInstinctEvents.TARGET_HIGHLIGHT_EVENT.register(ActorRole.ID, (client, self, target, hasInstinct) -> {
            if (!isAudience || killerDisguiseId == null) {
                return TrueFalseAndCustomResult.pass();
            }
            SRERole disguise = RoleUtils.getRole(killerDisguiseId);
            if (disguise == null) {
                return TrueFalseAndCustomResult.pass();
            }
            return TrueFalseAndCustomResult.custom(disguise.color());
        });

        // 演员视角：准星对准观众时显示观众真实身份（同杀手看队友的红色角色名管线；
        // 不论观众身份——分支1/分支2 都生效）。观众本人对准自己不会触发（target 是观众本人 ≠ 观众）。
        OnRenderRoleName.RENDER_PLAYER_ROLE.register((player, target, context, tickCounter, renderer) -> {
            if (target == null) return null;
            if (isActor && audienceId != null && target instanceof Player tp
                    && tp.getUUID().equals(audienceId) && !tp.getUUID().equals(player.getUUID())) {
                SRERole aRole = SREClient.gameComponent != null ? SREClient.gameComponent.getRole(tp) : null;
                if (aRole != null) {
                    if (aRole instanceof EmperorRole) {
                        // 影帝伪装：显示随机一个平民身份（演员视角专用；普通玩家看影帝本就隐形，不泄漏）
                        ResourceLocation civil = civilianDisguiseFor(tp.getUUID());
                        if (civil != null) {
                            return TrueFalseAndCustomResult.custom(RoleUtils.getRoleNameWithColor(civil));
                        }
                    }
                    return TrueFalseAndCustomResult.custom(RoleUtils.getRoleNameWithColor(aRole.identifier()));
                }
            }
            // 观众视角的演员头顶名：显示伪装杀手的角色名（魔术师同款展示管线）
            if (isAudience && killerDisguiseId != null && isActorRole(target)) {
                return TrueFalseAndCustomResult.custom(RoleUtils.getRoleNameWithColor(killerDisguiseId));
            }
            return TrueFalseAndCustomResult.pass();
        });

        // 观众视角的演员同伙标签（杀手看同伙的「同伙」字样）
        OnRenderRoleName.RENDER_PLAYER_COHORT.register((player, target, context, tickCounter, renderer) -> {
            if (target == null) return null;
            if (isAudience && killerDisguiseId != null && isActorRole(target)) {
                return TrueFalseAndCustomResult.allow();
            }
            return TrueFalseAndCustomResult.pass();
        });

        // 注意：事件内禁止 player.getSkin()（会递归崩溃）——用 ClientSkinCache 查观众皮肤
        OnGettingPlayerSkin.EVENT.register((player, originalSkin) -> {
            UUID targetId = SKINS.get(player.getUUID());
            if (targetId == null || targetId.equals(player.getUUID()))
                return PlayerSkinResult.SKIP;
            PlayerInfo info = ClientSkinCache.getCachedPlayerInfo(targetId);
            if (info == null && Minecraft.getInstance().getConnection() != null) {
                info = Minecraft.getInstance().getConnection().getPlayerInfo(targetId);
            }
            if (info != null && info.getSkin() != null) {
                return PlayerSkinResult.playerSkin(info.getSkin());
            }
            return PlayerSkinResult.SKIP;
        });
    }

    private static boolean isActorRole(Player target) {
        return SREClient.gameComponent != null
                && SREClient.gameComponent.getRole(target) instanceof ActorRole;
    }

    private static void renderAudienceHud(GuiGraphics gui, DeltaTracker tickDelta) {
        if (!isActor || audienceName == null) return;
        Font font = Minecraft.getInstance().font;
        Component text = Component.translatable("cowboy.actor.actionbar", audienceName);
        int x = gui.guiWidth() - font.width(text) - 8;
        int y = gui.guiHeight() - font.lineHeight - 8;
        gui.drawString(font, text, x, y, 0xFFAAAAAA); // 灰色
    }
}
