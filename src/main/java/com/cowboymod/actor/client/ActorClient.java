package com.cowboymod.actor.client;

import com.cowboymod.actor.ActorRole;
import com.cowboymod.actor.EmperorRole;
import com.cowboymod.actor.network.ActorAudiencePayload;
import com.cowboymod.actor.network.ActorDisguisePayload;
import com.cowboymod.actor.network.ActorKillerDisguisePayload;
import io.wifi.starrailexpress.api.InstinctType;
import io.wifi.starrailexpress.api.RoleSkill;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.cca.SREGameTimeComponent;
import io.wifi.starrailexpress.client.SREClient;
import io.wifi.starrailexpress.client.gui.RoleNameRenderer;
import io.wifi.starrailexpress.client.util.ClientSkinCache;
import io.wifi.starrailexpress.event.OnGettingPlayerSkin;
import io.wifi.starrailexpress.event.OnGettingPlayerSkin.PlayerSkinResult;
import io.wifi.starrailexpress.event.client.OnRenderRoleName;
import io.wifi.starrailexpress.event.client.RoleInstinctEvents;
import io.wifi.starrailexpress.game.GameConstants;
import io.wifi.starrailexpress.game.GameUtils;
import io.wifi.starrailexpress.util.Color;
import io.wifi.starrailexpress.util.TrueFalseAndCustomResult;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import org.agmas.noellesroles.client.event.RoleHudRenderCallback;
import org.agmas.noellesroles.game.roles.innocence.magician.MagicianPlayerComponent;
import org.agmas.noellesroles.role.ModRoles;
import org.agmas.noellesroles.role.touhou.RedHouseRoles;
import org.agmas.noellesroles.role.touhou.THLostForestRoles;
import org.agmas.noellesroles.utils.RoleUtils;
import pro.fazeclan.river.stupid_express.StupidExpress;
import pro.fazeclan.river.stupid_express.constants.SERoles;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 演员客户端：
 * 1. 伪装：演员 → 观众 的皮肤 + 头顶名覆盖（与变形者/窃皮者同思路）
 * 2. 观众 HUD：屏幕右下角灰色「观众：&lt;名&gt;」（ActorAudiencePayload 驱动）
 * 3. 观众直觉发光：OBSERVER_HIGHLIGHT_EVENT 注册直觉高亮（SRE 官方管线，同小丑/冤仇代行），
 *    观众灰色透墙发光（任意距离定位）+ 25 格内其他存活玩家金色发光（小丑透视）
 * 4. 杀手伪装（观众是杀手/杀手方中立时，ActorKillerDisguisePayload 驱动）：
 *    - 观众视角：演员显示为随机杀手身份（透墙金色/角色色 + 头顶杀手名 + 同伙标签），
 *      其他玩家视角不显示任何伪装
 *    - 演员视角：动态注册伪装身份的主动技能（RoleSkill），技能栏（UnifiedSkillHud）可切换/施放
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
        // 分支2 时观众本人也会收到（audienceId == 自己 → isAudience），驱动演员伪装显示
        ClientPlayNetworking.registerGlobalReceiver(ActorAudiencePayload.TYPE,
            (payload, ctx) -> ctx.client().execute(() -> {
                isActor = payload.audienceId() != null;
                audienceId = payload.audienceId();
                audienceName = payload.audienceName();
                if (payload.audienceId() != null && payload.audienceId().equals(
                        ctx.client().player != null ? ctx.client().player.getUUID() : null)) {
                    isAudience = true; // 我是观众（分支2）
                } else if (!isActor) {
                    isAudience = false;
                }
                ensureKillerSkills();
            }));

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
                ensureKillerSkills();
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
        // OBSERVER 块在管线 !instinctEnabled 拦截（InstinctManager）之前执行 → 分支1 的观众灰色可无条件常驻。
        // 三态（ActorRole 已开 setCanUseInstinctAndNightVision，Alt 直觉+夜视对小丑同款生效）：
        //  1) 不扮演杀手（killerDisguiseId == null）：
        //     - 观众：任意距离灰色定位（常驻、不限距离，不需直觉，直觉下同样为灰色）
        //     - 其他存活玩家：25 格内金色（演员色，小丑透视）——仅直觉开启（按 Alt）时显示
        //  2) 扮演杀手（killerDisguiseId != null）：直觉 = 该杀手的直觉（disguiseInstinct 按伪装角色的
        //     InstinctType 语义渲染：DEFAULT/KILLER_INSTINCT → 模拟杀手直觉红/橙/白色阶）。
        //     需 hasInstinct；不开直觉则无任何高亮（扮演杀手时观众也不灰——观众定位靠准星身份名）
        RoleInstinctEvents.OBSERVER_HIGHLIGHT_EVENT.register(ActorRole.ID, (client, self, target, hasInstinct) -> {
            if (!(target instanceof Player p)) {
                return TrueFalseAndCustomResult.pass();
            }
            if (!GameUtils.isPlayerAliveAndSurvival(p) || p.getUUID().equals(self.getUUID())) {
                return TrueFalseAndCustomResult.pass();
            }
            if (!isActor) {
                return TrueFalseAndCustomResult.pass(); // 非演员（变身后）不生效
            }
            SRERole disguise = killerDisguiseId != null ? RoleUtils.getRole(killerDisguiseId) : null;
            if (disguise != null) {
                // 扮演杀手：直觉 = 该杀手的直觉（需按 Alt 开启）
                if (!hasInstinct) {
                    return TrueFalseAndCustomResult.pass();
                }
                return disguiseInstinct(disguise, self, p);
            }
            // 不扮演杀手
            if (audienceId != null && p.getUUID().equals(audienceId)) {
                return TrueFalseAndCustomResult.custom(Color.GRAY.getRGB()); // 观众灰色常驻
            }
            if (hasInstinct && self.distanceTo(p) <= OBSERVER_RANGE) {
                return TrueFalseAndCustomResult.custom(ActorRole.COLOR); // 25 格小丑透视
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

    /**
     * 演员客户端：把伪装身份的主动技能动态注册到演员角色下（UnifiedSkillHud 按角色查技能栏）。
     * 服务端在绑定分支2时已做同样注册（G 键施放走 RoleSkill.beginUse → 伪装身份技能）。
     * 幂等：已注册或状态未就绪（非演员/无伪装身份）则跳过；两个 payload 到达顺序不定，都触发本方法。
     */
    private static void ensureKillerSkills() {
        if (!isActor || killerDisguiseId == null) return;
        if (RoleSkill.isRegistered(ActorRole.ID)) return;
        SRERole disguise = RoleUtils.getRole(killerDisguiseId);
        if (disguise == null) return;
        List<RoleSkill.Definition> definitions = RoleSkill.getDefinitions(disguise);
        if (definitions.isEmpty()) return;
        RoleSkill.register(ActorRole.ID, definitions.toArray(new RoleSkill.Definition[0]));
    }

    private static void renderAudienceHud(GuiGraphics gui, DeltaTracker tickDelta) {
        if (!isActor || audienceName == null) return;
        Font font = Minecraft.getInstance().font;
        Component text = Component.translatable("cowboy.actor.actionbar", audienceName);
        int x = gui.guiWidth() - font.width(text) - 8;
        int y = gui.guiHeight() - font.lineHeight - 8;
        gui.drawString(font, text, x, y, 0xFFAAAAAA); // 灰色
    }

    /**
     * 扮演杀手时的直觉：按伪装杀手角色的 ToggledOnInstinctType 语义渲染——「直觉变成该杀手的直觉」。
     * - NONE → 该杀手不开直觉，不高亮
     * - OBSERVER_ROLE_COLOR → 伪装角色色（同小丑的观察者色）
     * - TARGET_ROLE_COLOR → 目标玩家角色色
     * - CUSTOM → 固定色；CUSTOM_WITH_FUNCTION → 动态求值（循环解析，最多 8 层防死循环）
     * - DEFAULT / KILLER_INSTINCT → 杀手直觉（killerInstinctColor 模拟红/橙/白色阶 + 目标特殊色）
     */
    private static TrueFalseAndCustomResult<Integer> disguiseInstinct(SRERole disguise, LocalPlayer self, Player target) {
        InstinctType t = disguise.getToggledOnInstinctType();
        int guard = 0;
        while (t.isCustomWithFunction() && guard++ < 8) {
            SRERole selfRole = SREClient.gameComponent != null ? SREClient.gameComponent.getRole(self) : null;
            SRERole targetRole = SREClient.gameComponent != null ? SREClient.gameComponent.getRole(target) : null;
            t = t.getTrueInstinct(self, target, selfRole, targetRole);
        }
        if (t.isNone()) {
            return TrueFalseAndCustomResult.disallow(); // 该杀手不开直觉 → 强制不高亮（同原版 NONE → no()）
        }
        if (t.isObserverRoleColor()) {
            return TrueFalseAndCustomResult.custom(disguise.color());
        }
        if (t.isTargetRoleColor()) {
            SRERole targetRole = SREClient.gameComponent != null ? SREClient.gameComponent.getRole(target) : null;
            if (targetRole == null) {
                return TrueFalseAndCustomResult.disallow(); // 同原版：无目标角色信息 → 不显示
            }
            return TrueFalseAndCustomResult.custom(targetRole.color());
        }
        if (t.isCustom()) {
            return TrueFalseAndCustomResult.custom(t.getColor());
        }
        // DEFAULT / KILLER_INSTINCT → 杀手直觉
        return killerInstinctColor(self, target);
    }

    /**
     * 模拟 SRE 杀手直觉（InstinctManager.getDefaultKillerAliveInstinct 的目标判断分支）。
     * self 判断分支（布袋鬼里世界/指挥官/强盗/蕾米莉亚/马晨旭/DIO 等）跳过——演员不是该角色本体，
     * 无法获得基于自我角色的直觉；基于目标的特殊色与红/橙/白 fallback 全部保留，观感与真杀手一致。
     */
    private static TrueFalseAndCustomResult<Integer> killerInstinctColor(LocalPlayer self, Player target) {
        SRERole targetRole = SREClient.gameComponent != null ? SREClient.gameComponent.getRole(target) : null;
        if (targetRole == null) {
            return TrueFalseAndCustomResult.custom(Color.WHITE.getRGB());
        }
        // 魔术师/辉夜：杀手直觉看伪装身份（同 InstinctManager L315-319）
        if (isRole(target, ModRoles.MAGICIAN) || isRole(target, THLostForestRoles.KAGUYA)) {
            ResourceLocation disguiseId = MagicianPlayerComponent.KEY.get(target).getDisguiseRoleId();
            if (disguiseId != null) {
                SRERole d = RoleUtils.getRole(disguiseId);
                if (d != null) targetRole = d;
            }
        }
        // 目标特殊色（全部照抄 InstinctManager 的 target 分支）
        if (targetRole.identifier().equals(ModRoles.PUPPETEER_ID)) {
            return TrueFalseAndCustomResult.custom(ModRoles.PUPPETEER.color());
        }
        if (targetRole.identifier().equals(ModRoles.VULTURE_ID)) {
            return TrueFalseAndCustomResult.custom(ModRoles.VULTURE.color());
        }
        if (targetRole.identifier().equals(ModRoles.ADMIRER_ID)) {
            return TrueFalseAndCustomResult.custom(ModRoles.ADMIRER.color());
        }
        if (targetRole.identifier().equals(ModRoles.EXECUTIONER_ID)) {
            return TrueFalseAndCustomResult.custom(ModRoles.EXECUTIONER.color());
        }
        if (targetRole.identifier().equals(ModRoles.JESTER_ID)) {
            return TrueFalseAndCustomResult.custom(Color.PINK.getRGB()); // 小丑粉
        }
        if (targetRole.identifier().equals(ModRoles.LOST_KILLER_ID)) {
            return TrueFalseAndCustomResult.custom(TMMRoles.CIVILIAN.color()); // 迷失杀手看平民色
        }
        if (targetRole.identifier().equals(ModRoles.PRANKSTER_ID)) {
            return TrueFalseAndCustomResult.disallow(); // 捣蛋鬼对杀手直觉不可见（同原版 disallow）
        }
        // 失忆者：配置开启「以不同颜色发光」时才显示其角色色（同原版 L446-483）
        if (targetRole.identifier().equals(SERoles.AMNESIAC.identifier())
                && StupidExpress.CONFIG.rolesSection.amnesiacSection.amnesiacGlowsDifferently) {
            return TrueFalseAndCustomResult.custom(SERoles.AMNESIAC.color());
        }
        if (targetRole.identifier().equals(ModRoles.INFECTED_ID)) {
            return TrueFalseAndCustomResult.custom(new Color(0, 100, 0).getRGB()); // 感染深绿
        }
        if (targetRole.identifier().equals(ModRoles.MORTICIAN_BODYMAKER_ID)) {
            return TrueFalseAndCustomResult.custom(new Color(180, 180, 180).getRGB()); // 葬仪淡灰
        }
        if (targetRole.identifier().equals(ModRoles.MEATBALL_ID)) {
            if (self.distanceTo(target) <= 4.0) {
                return TrueFalseAndCustomResult.custom(new Color(0, 0, 180).getRGB()); // 肉汁近距深蓝
            }
        }
        if (targetRole.identifier().equals(ModRoles.GAMBLER_ID)) {
            return TrueFalseAndCustomResult.disallow(); // 赌徒对杀手直觉不可见（同原版 disallow）
        }
        if (targetRole.identifier().equals(RedHouseRoles.FURANDORU_ID)) {
            if (SREGameTimeComponent.KEY.get(self.level()).getTime() >= GameConstants.getFurandoruSafeLine()) {
                return TrueFalseAndCustomResult.disallow(); // 芙兰朵露安全线后不可见（同原版 disallow）
            }
        }
        // fallback：杀手红 / 杀手方中立橙 / 平民白
        if (targetRole.canUseKiller()) {
            return TrueFalseAndCustomResult.custom(Color.RED.getRGB());
        }
        if (targetRole.isNeutralForKiller()) {
            return TrueFalseAndCustomResult.custom(Color.ORANGE.getRGB());
        }
        return TrueFalseAndCustomResult.custom(TMMRoles.CIVILIAN.color());
    }

    private static boolean isRole(Player player, SRERole role) {
        return SREClient.gameComponent != null && SREClient.gameComponent.isRole(player, role);
    }
}
