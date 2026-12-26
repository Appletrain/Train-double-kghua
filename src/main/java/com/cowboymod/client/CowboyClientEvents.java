package com.cowboymod.client;

import com.cowboymod.grenade.client.YuebingAnimClient;
import com.cowboymod.grenade.client.YuebingBoomRenderer;
import com.cowboymod.knife.client.KgRevolverAnim;
import com.cowboymod.knife.client.NewYearRevolverAnim;
import com.cowboymod.knife.client.KgSwordAnim;
import com.cowboymod.knife.client.YiyiBladeAnim;
import com.cowboymod.knife.client.YiyiHolyBladeAnim;
import com.cowboymod.knife.client.YiyiBladeActionClient;
import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.client.KcardCabinetClientCache;
import com.cowboymod.kcard.client.KcardWearClientCache;
import com.cowboymod.modifier.CowboyModifiers;
import com.cowboymod.modifier.ModifierUtil;
import com.cowboymod.network.CowboyDuelPacket;
import com.cowboymod.network.CowboyDuelRulesS2C;
import com.cowboymod.warden.client.WardenAnimClient;
import com.cowboymod.warden.client.WardenAnimRenderer;
import com.cowboymod.warden.client.WardenClient;
import com.cowboymod.warden.client.WardenFistClient;
import com.cowboymod.warden.client.WardenFistRenderer;
import com.cowboymod.warden.client.WardenShopOverlay;
import com.habitrain.core.api.client.session.ClientSessionLifecycle;
import com.habitrain.core.api.role.v3.client.RoleInventoryPanelSpec;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.client.gui.screen.ingame.LimitedInventoryScreen;
import io.wifi.starrailexpress.contract.client.HudVisibilityGate;
import io.wifi.starrailexpress.contract.client.PlayerDimensionsAndRenderApi;
import io.wifi.starrailexpress.contract.client.PlayerPoseRenderRegistry;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import xiao.hua.client.gui.CooldownRenderer;
import xiao.hua.client.gui.KnifeCrosshairRenderer;
import xiao.hua.init.HuaItems;

public final class CowboyClientEvents {
    private CowboyClientEvents() {}

    static void register() {
        CowboyPoses.register();
        CowboyHandRenderer.register();
        CowboyWeaponEffects.register();
        registerDuelPanel();
        LimitedInventoryScreen.registerPanelAdapter(screen -> new WardenShopOverlay());
        PlayerDimensionsAndRenderApi.HIDE_PLAYER.register(player -> player instanceof AbstractClientPlayer target
                && (WardenClient.isHiddenPlayer(target) || WardenAnimClient.isEmerging(target)));
        PlayerDimensionsAndRenderApi.GLOW_PLAYER.register(player -> player instanceof AbstractClientPlayer target
                && (WardenClient.shouldSmallOutline(target) || WardenClient.shouldBodyGlow(target)));
        PlayerPoseRenderRegistry.BEFORE_PLAYER.register((player, partial, poses, buffers, light) -> {
            if (WardenAnimClient.isEmerging(player)) {
                WardenAnimRenderer.render(player, partial, poses, buffers, light);
                return true;
            }
            WardenFistRenderer.render(player, partial, poses, buffers, light);
            return false;
        });
        HudVisibilityGate.register(layer -> {
            LocalPlayer player = Minecraft.getInstance().player;
            if (player == null) return false;
            return switch (layer) {
                case LOW_SANITY -> ModifierUtil.has(player, CowboyModifiers.OBLIVION);
                case CROSSHAIR -> player.getMainHandItem().is(HuaItems.VENGEANCE_KNIFE);
                default -> false;
            };
        });
        HudRenderCallback.EVENT.register((graphics, delta) -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null && mc.player.getMainHandItem().is(HuaItems.VENGEANCE_KNIFE)) {
                if (!mc.options.hideGui && mc.options.getCameraType().isFirstPerson()) {
                    KnifeCrosshairRenderer.renderCrosshair(mc, mc.player, graphics);
                }
                CooldownRenderer.renderHud(mc.player, graphics);
            }
            drawVeil(graphics);
        });
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) ->
                ScreenEvents.afterRender(screen).register((view, graphics, mouseX, mouseY, delta) -> drawVeil(graphics)));
        ClientSessionLifecycle.registerParticipant(CowboyMod.MOD_ID, context -> {
            // Client-only caches. The integrated server keeps its authoritative duel and K-card state.
            CowboyDuelClientState.clear();
            WardenClient.resetSession();
            WardenAnimClient.clearAll();
            WardenFistClient.clearAll();
            KgRevolverAnim.clear();
            NewYearRevolverAnim.clear();
            KgSwordAnim.clear();
            YiyiBladeAnim.clear();
            YiyiHolyBladeAnim.clear();
            YuebingAnimClient.clear();
            YuebingBoomRenderer.clear();
            switch (context.trigger()) {
                case CONNECTION_INIT, DISCONNECT -> {
                    applyDuelRules(CowboyDuelRulesS2C.DEFAULTS);
                    YiyiBladeActionClient.clear();
                    KcardWearClientCache.clear();
                    KcardCabinetClientCache.clear();
                    com.kghua.npcai.data.NpcModelData.clearAllCaches();
                }
                default -> { /* Wear and cabinet snapshots last for the connection. */ }
            }
        });
    }

    private static void drawVeil(GuiGraphics graphics) {
        if (Minecraft.getInstance().player != null && !WardenAnimClient.isCinematicActive() && WardenClient.isVeilActive()) {
            graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), 0xFF000000);
        }
    }

    static void applyDuelRules(CowboyDuelRulesS2C rules) {
        CowboyDuelClientState.setRules(rules);
        registerDuelPanel(); // Replace the same panel ID so the static header reflects this server.
    }

    private static void registerDuelPanel() {
        var rules = CowboyDuelClientState.rules();
        RoleInventoryPanelSpec.Registry.register(new RoleInventoryPanelSpec.PlayerAvatarGridSpec(
                CowboyMod.COWBOY_ROLE_ID, 200,
                Component.translatable("cowboy.duel.select_with_rules", rules.costGold(), rules.distanceText()),
                player -> SREGameWorldComponent.KEY.get(player.level()).isRole(player, CowboyMod.WESTERN_COWBOY),
                (player, id, alive) -> {
                    var target = player.level().getPlayerByUUID(id);
                    return target != null && target != player && target.isAlive() && !target.isSpectator()
                            && rules.withinRange(player.distanceToSqr(target))
                            && player.connection.getListedOnlinePlayers().contains(player.connection.getPlayerInfo(id));
                },
                (graphics, id, x, y, size) -> {
                    int ticks = CowboyDuelClientState.getCooldownTicks();
                    if (ticks <= 0) return;
                    graphics.fill(x, y, x + size, y + size, 0x99000000);
                    graphics.drawString(Minecraft.getInstance().font, Integer.toString((ticks + 19) / 20), x, y, 0xFFFF0000);
                },
                (player, id) -> {
                    ClientPlayNetworking.send(new CowboyDuelPacket(id));
                    Minecraft.getInstance().setScreen(null);
                }));
    }

    public static void execute(Minecraft client, Runnable task) {
        long generation = ClientSessionLifecycle.currentGenerationId();
        client.execute(() -> {
            if (ClientSessionLifecycle.isGenerationValid(generation)) task.run();
        });
    }
}
