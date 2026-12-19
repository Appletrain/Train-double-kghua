package com.cowboymod.warden;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.NotNull;
import org.ladysnake.cca.api.v3.component.ComponentKey;
import org.ladysnake.cca.api.v3.component.ComponentRegistry;
import org.ladysnake.cca.api.v3.entity.EntityComponentFactoryRegistry;
import org.ladysnake.cca.api.v3.entity.EntityComponentInitializer;
import org.ladysnake.cca.api.v3.entity.RespawnCopyStrategy;

/**
 * 监守者 CCA 注册：{@code western_cowboy:warden}，每个玩家一份，仅同步给本人。
 *
 * SRE 在绑定角色行为时登记组件键。此处仅提供 CCA 工厂，避免重复初始化与清理。
 */
public final class WardenComponents implements EntityComponentInitializer {
    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath(WardenConstants.MOD_ID, "warden");

    private static ComponentKey<WardenPlayerComponent> KEY;

    /**
     * 允许在 CCA entrypoint 之前（例如 v3 角色扩展 entrypoint）安全取键：
     * ComponentRegistry#getOrCreate 幂等，先拿到同一个 key，entrypoint 执行时再注册工厂。
     */
    public static ComponentKey<WardenPlayerComponent> key() {
        if (KEY == null) {
            KEY = ComponentRegistry.getOrCreate(ID, WardenPlayerComponent.class);
        }
        return KEY;
    }

    @Override
    public void registerEntityComponentFactories(@NotNull EntityComponentFactoryRegistry registry) {
        ComponentKey<WardenPlayerComponent> key = key();
        registry.beginRegistration(Player.class, key)
                .respawnStrategy(RespawnCopyStrategy.NEVER_COPY)
                .end(WardenPlayerComponent::new);
    }
}
