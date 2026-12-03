package com.cowboymod.kcard;

import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.NotNull;
import org.ladysnake.cca.api.v3.entity.EntityComponentFactoryRegistry;
import org.ladysnake.cca.api.v3.entity.EntityComponentInitializer;
import org.ladysnake.cca.api.v3.entity.RespawnCopyStrategy;

/**
 * K卡佩戴组件的 CCA 接线（照 {@code xiao.hua.cca.HuaRoleComponents} 先例）。
 * 由 {@code fabric.mod.json} 的 {@code entrypoints."cardinal-components"} 调用。
 *
 * <p>{@code ALWAYS_COPY} = 死亡保留（用户拍板口径④：重生后佩戴还在；重登由 playerdata 持久化保证）。
 * 同步接收者不在这里管——{@link KcardWearComponent} 不覆写 {@code shouldSyncWith}，
 * 默认「本人 + 所有追踪者」由 CCA 自动处理（见该类注释）。
 */
public class KcardWearComponents implements EntityComponentInitializer {
    @Override
    public void registerEntityComponentFactories(@NotNull EntityComponentFactoryRegistry registry) {
        registry.beginRegistration(Player.class, KcardWearComponent.KEY)
                .respawnStrategy(RespawnCopyStrategy.ALWAYS_COPY)
                .end(KcardWearComponent::new);
    }
}
