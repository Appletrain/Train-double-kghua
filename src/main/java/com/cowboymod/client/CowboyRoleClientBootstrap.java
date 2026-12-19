package com.cowboymod.client;

import com.cowboymod.grenade.YuebingGrenade;
import com.cowboymod.grenade.client.YuebingAnimClient;
import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.client.WardenAnimClient;
import com.habitrain.lottery.api.skin.ProjectileSkinRendererRegistry;
import com.kghua.npcai.client.renderer.NpcModelRenderer;
import com.kghua.npcai.data.NpcModelData;
import io.wifi.starrailexpress.api.registry.RoleClientBootstrap;
import io.wifi.starrailexpress.contract.client.ClientCameraCutRegistry;
import io.wifi.starrailexpress.contract.client.RoleViewEvents;
import net.minecraft.client.renderer.texture.OverlayTexture;

public final class CowboyRoleClientBootstrap implements RoleClientBootstrap {
    @Override public void register(Context context) {
        ClientCameraCutRegistry.register(WardenConstants.ROLE_ID, WardenAnimClient.RESONANCE,
                WardenAnimClient::cameraShot);
        RoleViewEvents.registerOwnerOnlyTag(WardenConstants.SHRIEKER_MARKER);
        ProjectileSkinRendererRegistry.register(YuebingGrenade.ENTRY, (entity, yaw, tick, pose, buffers, light) -> {
            if (!YuebingGrenade.isAvailable()
                    || !(entity instanceof io.wifi.starrailexpress.content.entity.GrenadeEntity)) return false;
            var model = NpcModelData.get(YuebingAnimClient.FLY);
            if (model.isEmpty() || model.length() <= 0.0) return false;
            float t = ((entity.tickCount + tick) / 20.0F) % (float) model.length();
            NpcModelRenderer.renderModel(pose, buffers, model, t, yaw, light, OverlayTexture.NO_OVERLAY);
            return true;
        });
    }
}
