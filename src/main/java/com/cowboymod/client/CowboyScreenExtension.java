package com.cowboymod.client;

import com.cowboymod.CowboyMod;
import io.wifi.starrailexpress.client.gui.screen.ingame.LimitedInventoryScreen;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import org.agmas.noellesroles.client.PlayerPaginationHelper;
import org.agmas.noellesroles.client.RoleScreenHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * 皮肤/库存界面里的牛仔目标选择组件（替代 CowboyScreenMixin）。
 * 走 SRE 公开扩展点 {@code SRERole#setAddChild} 在商店界面初始化时注入，
 * 翻页渲染走 Fabric Screen AFTER_RENDER 事件，不再 Mixin LimitedInventoryScreen。
 */
public final class CowboyScreenExtension {

    private static final WeakHashMap<LimitedInventoryScreen, RoleScreenHelper<PlayerInfo>> HELPERS =
            new WeakHashMap<>();

    private static final PlayerPaginationHelper.PaginationTextProvider TEXT_PROVIDER =
            new PlayerPaginationHelper.PaginationTextProvider() {
                public String getPageTranslationKey() { return "cowboy.screen.page"; }
                public String getPrevTranslationKey() { return "cowboy.screen.prev"; }
                public String getNextTranslationKey() { return "cowboy.screen.next"; }
            };

    private CowboyScreenExtension() {}

    public static void register() {
        CowboyMod.WESTERN_COWBOY.setAddChild(CowboyScreenExtension::onAddChild);
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!(screen instanceof LimitedInventoryScreen lis)) return;
            RoleScreenHelper<PlayerInfo> helper = HELPERS.get(lis);
            if (helper == null) {
                helper = newHelper(lis);
                HELPERS.put(lis, helper);
            }
            // 在 Screen.init TAIL 注入，保持与上游商店按钮/翻页按钮相同的渲染与点击顺序
            helper.onInit(lis);
            RoleScreenHelper<PlayerInfo> activeHelper = helper;
            ScreenEvents.afterRender(screen).register((s, graphics, mouseX, mouseY, tickDelta) ->
                    activeHelper.onRender(graphics, lis));
        });
    }

    private static RoleScreenHelper<PlayerInfo> newHelper(LimitedInventoryScreen screen) {
        return new RoleScreenHelper<>(
                screen.player, CowboyMod.WESTERN_COWBOY,
                (x, y, e, idx) -> createWidget(screen, x, y, e, idx),
                TEXT_PROVIDER, null, CowboyScreenExtension::getEligible);
    }

    private static void onAddChild(LimitedInventoryScreen screen) {
        HELPERS.computeIfAbsent(screen, CowboyScreenExtension::newHelper);
    }

    private static CowboyPlayerWidget createWidget(LimitedInventoryScreen screen, int x, int y,
                                                   PlayerInfo e, int idx) {
        Minecraft c = Minecraft.getInstance();
        if (c.player == null || c.level == null) return null;
        CowboyPlayerWidget w = new CowboyPlayerWidget(screen, x, y, e.getProfile().getId(), e, idx);
        screen.addDrawableChild(w);
        return w;
    }

    private static List<PlayerInfo> getEligible() {
        Minecraft c = Minecraft.getInstance();
        if (c.player == null || c.getConnection() == null || c.level == null) return List.of();
        UUID me = c.player.getUUID();
        double max = 18.0 * 18.0;
        List<PlayerInfo> out = new ArrayList<>();
        for (PlayerInfo e : c.getConnection().getListedOnlinePlayers()) {
            if (e == null) continue;
            UUID id = e.getProfile().getId();
            if (id.equals(me)) continue;
            var wp = c.level.players().stream()
                    .filter(p -> p.getUUID().equals(id)).findFirst().orElse(null);
            if (wp == null || !wp.isAlive() || wp.isSpectator()) continue;
            if (c.player.distanceToSqr(wp) > max) continue;
            out.add(e);
        }
        return out;
    }
}
