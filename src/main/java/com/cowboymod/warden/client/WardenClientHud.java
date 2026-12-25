package com.cowboymod.warden.client;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenPlayerComponent;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import io.wifi.starrailexpress.api.RoleSkill;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.cca.SREAbilityPlayerComponent;
import io.wifi.starrailexpress.api.role.RoleClient;
import io.wifi.utils.client.betterrender.FakeGuiGraphics;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.agmas.noellesroles.client.AgentListenStepHandler;
import org.joml.Vector3f;

import java.util.List;
import java.util.Locale;

/**
 * 监守者 HUD（方案 §7.4 + §10.2）：
 * - 右下角技能面板：当前技能 / 技能 3 储存愤怒 / 冷却 / 切换提示；
 * - 声音波纹：worldToScreen 定位到固定发声点，画一个<b>无动画</b>的实线小圆环，
 *   原地停留 1s 后消失（3.4.24 用户口径：人多时降低渲染开销）。
 *
 * 由 {@link WardenClientInit} 注册到 RoleHudRenderCallback（只在本人是监守者时被调用）。
 */
public final class WardenClientHud {
    private WardenClientHud() {}

    /**
     * 大范围声音圆圈贴图（64×64 实线环，.mcmeta blur=true 线性过滤）。
     * 3.4.20 起不再用 sound_gui.png 的 5 帧精灵图：帧间跳变、第 5 帧偏暗再加线性
     * 淡出，会被看成「圆圈变大时一直频闪」。
     */
    private static final ResourceLocation RIPPLE_TEX =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "textures/gui/warden_ripple.png");

    public static void render(FakeGuiGraphics context, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) return;
        if (!WardenClient.isWardenView()) return;

        renderRipples(context, mc, player, deltaTracker);
        renderSkillPanel(context, mc, player);
    }

    // ---- 胸部波纹 ----

    private static void renderRipples(FakeGuiGraphics context, Minecraft mc, LocalPlayer player,
                                      DeltaTracker deltaTracker) {
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        double radius = comp != null ? comp.largeRadius() : WardenConstants.BASE_LARGE_RADIUS;
        double smallRadius = comp != null ? comp.smallRadius() : WardenConstants.BASE_SMALL_RADIUS;

        float partialTick = deltaTracker.getGameTimeDeltaPartialTick(true);
        Vec3 eye = player.getEyePosition(partialTick);
        long now = mc.level.getGameTime();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        PoseStack pose = context.pose();
        // 圆圈是「事件」：坐标在生成瞬间固定，只按本地剩余时间显示，不跟随玩家胸口。
        for (WardenClient.RippleView view : WardenClient.ripples()) {
            float remaining = (float) (view.endTick() - now) - partialTick;
            if (remaining <= 0.0F) continue;

            Player target = mc.level.getPlayerByUUID(view.target());
            if (target instanceof AbstractClientPlayer clientTarget) {
                // 目标进入小范围（只发光）或已被技能显形（发光轮廓）→ 圆圈让位。
                if (WardenClient.shouldBodyGlow(clientTarget)
                        || WardenClient.shouldSmallOutline(clientTarget)) continue;
                if (WardenConstants.chest(clientTarget).distanceTo(eye) <= smallRadius) continue;
            }

            Vector3f screen = AgentListenStepHandler.worldToScreen(view.x(), view.y(), view.z());
            if (Float.isNaN(screen.x)) continue;

            double distance = eye.distanceTo(new Vec3(view.x(), view.y(), view.z()));
            // 固定大小的「小圆圈」：只按距离轻微缩放（0.4~1.0 倍），不再随生命周期放大。
            float scale = distance <= 0.1D
                    ? 1.0F
                    : 0.4F + 0.6F * (float) Math.pow(Math.max(0.0D, 1.0D - distance / radius), 2.0D);

            // 3.4.24 用户口径：圆圈不做任何动画——原地停留 1s，直接把整段时间画成
            // 不透明小圆环，到时由服务端/本地 endTick 移除。人多时渲染开销最低。
            pose.pushPose();
            pose.translate((int) screen.x, (int) screen.y, 0.0F);
            pose.scale(scale, scale, 1.0F);
            // 必须走真实 GuiGraphics 立即绘制：FakeGuiGraphics.blit 只是把坐标
            // 塞进 OptimizedTextRenderer 的队列，等 endFrame（Gui.render 返回后）
            // 才用已还原成根节点的 pose 画，translate/scale 会全部丢失——
            // 这正是「圆圈固定在屏幕左上角」的根因（3.3.8，2026-10-19 用户反馈）。
            // worldToScreen 用的是 getGuiScaledWidth/Height，本来就是 GUI 坐标，无需再换算。
            // 圆圈 1s 生命期内始终不透明（无淡入/淡出），直接画一张实线圆环。
            // 仍走 GuiGraphics.setColor → RenderSystem.setShaderColor（ColorModulator），
            // position_tex 的 GUI blit 会吃这个颜色，画完复位。
            var gg = context.getDefaultGuiGraphics();
            gg.setColor(1.0F, 1.0F, 1.0F, 1.0F);
            // 64×64 纹理画进 32×32 四边形：整张贴图采样，靠 pose.scale 按距离缩放。
            gg.blit(RIPPLE_TEX,
                    -16, -16, 32, 32, 0.0F, 0.0F, 64, 64, 64, 64);
            gg.setColor(1.0F, 1.0F, 1.0F, 1.0F);
            pose.popPose();
        }
        RenderSystem.disableBlend();
    }

    // ---- 技能面板 ----

    private static void renderSkillPanel(FakeGuiGraphics context, Minecraft mc, LocalPlayer player) {
        SRERole role = RoleClient.getCachedPlayerRole();
        if (role == null) return;
        List<RoleSkill.Definition> defs = RoleSkill.getSelectableDefinitions(role);
        if (defs.isEmpty()) return;

        SREAbilityPlayerComponent ability = SREAbilityPlayerComponent.KEY.get(player);
        int selected = Math.floorMod(ability.getSelectedSkill(), defs.size());
        RoleSkill.Definition def = defs.get(selected);

        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);

        Font font = mc.font;
        int right = context.guiWidth() - 6;
        int y = context.guiHeight() - 78;

        drawRight(context, font, Component.translatable("hud.western_cowboy.warden.current_skill",
                Component.translatable(def.nameKey())), right, y, 0xFFFFFFFF);
        y += 12;

        // 本体愤怒值（用户 2026-10-19：右下角必须显示）
        if (comp != null) {
            drawRight(context, font, Component.translatable("hud.western_cowboy.warden.anger",
                    Component.literal(angerText(0, comp.getAnger()))), right, y, 0xFFFFAA00);
            y += 12;
            // 尖啸护体层数（3.5.6 用户口径）：≥600 无敌期间实时显示可抵挡攻击次数；
            // 愤怒跌破 600 时 shieldLayers 立即返回 0 → 本行立刻消失（不再绘制）。
            int shieldLayers = WardenConstants.shieldLayers(comp.getAnger());
            if (shieldLayers > 0) {
                drawRight(context, font, Component.translatable("hud.western_cowboy.warden.shield_layers",
                        Component.literal(Integer.toString(shieldLayers))), right, y, 0xFF55FFFF);
                y += 12;
            }
        }

        // 技能 3 多一行「储存愤怒值」，技能 1/2 只有冷却（用户设定原文）
        if (WardenConstants.SKILL_RESONANCE_ID.equals(def.id())) {
            boolean hasShrieker = comp != null && comp.hasShrieker();
            Component value = hasShrieker
                    ? Component.literal(angerText(1, comp.getShriekerAnger()))
                    : Component.translatable("hud.western_cowboy.warden.no_shrieker");
            drawRight(context, font,
                    Component.translatable("hud.western_cowboy.warden.stored_anger", value),
                    right, y, 0xFF55FFFF);
            y += 12;
        }

        SREAbilityPlayerComponent.SkillState state = ability.getSkillState(def.id());
        int cooldown = state == null ? 0 : Math.max(0, state.cooldown);
        if (cooldown > 0) {
            drawRight(context, font,
                    Component.translatable("hud.western_cowboy.warden.cooldown", (cooldown + 19) / 20),
                    right, y, 0xFFFF5555);
        } else {
            drawRight(context, font, Component.translatable("hud.western_cowboy.warden.ready"),
                    right, y, 0xFF55FF55);
        }
        y += 12;

        if (player.isShiftKeyDown()) {
            drawRight(context, font, Component.translatable("hud.western_cowboy.warden.switch_hint"),
                    right, y, 0xFFAAAAAA);
        }
    }

    /**
     * 愤怒值文本：保留两位小数（用户 2026-10-21 口径「右下角愤怒值显示小数点后两位」）。
     * 用 {@link Locale#ROOT} 固定小数点为「.」——按系统区域格式化的话德语等会变成
     * 「123,45」，与本 mod 其它数值文案不一致。
     */
    /** 3.4.47：两个槽位各自缓存（值没变就不重新格式化）——HUD 每帧都会画。 */
    private static final double[] ANGER_TEXT_VALUE = {Double.NaN, Double.NaN};
    private static final String[] ANGER_TEXT_CACHE = {"", ""};

    private static String angerText(int slot, double anger) {
        if (anger == ANGER_TEXT_VALUE[slot]) return ANGER_TEXT_CACHE[slot];
        ANGER_TEXT_VALUE[slot] = anger;
        return ANGER_TEXT_CACHE[slot] = String.format(Locale.ROOT, "%.2f", anger);
    }

    private static void drawRight(FakeGuiGraphics context, Font font, Component text,
                                  int right, int y, int color) {
        context.drawString(font, text, right - font.width(text), y, color, true);
    }
}
