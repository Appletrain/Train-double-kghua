package com.cowboymod.mixin;

import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.cca.SRERoleWorldComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 旧存档迁移：演员（actor）/影帝（yidi）已经彻底删除，旧世界角色表里若还存着这两个
 * 路径，读取时落到 SRERoleWorldComponent#getRoleFromPath 的兜底分支。
 * 这里把这两个历史路径一次性映射成平民，避免旧局出现「无角色/空指针」。
 *
 * <p>只影响旧存档读取；新版本不再注册这两个角色，也不会再写入。
 */
@Mixin(SRERoleWorldComponent.class)
public abstract class LegacyActorRoleMigrationMixin {
    @Inject(method = "getRoleFromPath", at = @At("HEAD"), cancellable = true)
    private void cowboy$migrateLegacyActorRole(String path, CallbackInfoReturnable<SRERole> cir) {
        if ("actor".equals(path) || "yidi".equals(path)) {
            cir.setReturnValue(TMMRoles.CIVILIAN);
        }
    }
}
