package com.cowboymod;

import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.cca.SRERoleWorldComponent;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 旧存档迁移（替代 LegacyActorRoleMigrationMixin）：演员（actor）/影帝（yidi）已删除，
 * 旧世界的角色表里若仍存 {@code western_cowboy:actor} / {@code western_cowboy:yidi}，
 * 旧实现会在 SRERoleWorldComponent#getRoleFromPath 读取时映射成平民。
 *
 * <p>改法：服务端启动完成（世界组件已加载）后只读扫描各维度的
 * {@code data/cardinal_world_components.dat}，找出角色表（含 roles 复合标签的组件）里
 * 这两条历史路径对应的玩家 UUID，再通过公开的 {@code SRERoleWorldComponent#getRoles()}
 * 写入平民并同步。只读存档文件，不修改任何磁盘 NBT。</p>
 */
public final class LegacyActorRoleMigrator {

    private LegacyActorRoleMigrator() {}

    public static void migrate(MinecraftServer server) {
        if (server == null) return;
        Path worldRoot = server.getWorldPath(LevelResource.ROOT);
        for (ServerLevel level : server.getAllLevels()) {
            try {
                Path dataFile = componentDataPath(worldRoot, level);
                if (dataFile == null || !Files.isRegularFile(dataFile)) continue;
                List<UUID> legacyPlayers = findLegacyActorUuids(dataFile);
                if (legacyPlayers.isEmpty()) continue;
                SRERoleWorldComponent roleComponent = SRERoleWorldComponent.KEY.get(level);
                if (roleComponent == null) continue;
                var roles = roleComponent.getRoles();
                boolean changed = false;
                for (UUID uuid : legacyPlayers) {
                    if (roles.putIfAbsent(uuid, TMMRoles.CIVILIAN) == null) changed = true;
                }
                if (changed) {
                    roleComponent.sync();
                    CowboyMod.LOGGER.info("[legacy] Migrated {} legacy actor/yidi role(s) to civilian in {}",
                            legacyPlayers.size(), level.dimension().location());
                }
            } catch (Exception ex) {
                CowboyMod.LOGGER.warn("[legacy] Actor role migration skipped for {}", level.dimension().location(), ex);
            }
        }
    }

    private static Path componentDataPath(Path worldRoot, ServerLevel level) {
        var dim = level.dimension().location();
        String path = dim.getPath();
        if ("minecraft".equals(dim.getNamespace())) {
            if ("overworld".equals(path)) return worldRoot.resolve("data/cardinal_world_components.dat");
            if ("the_nether".equals(path)) return worldRoot.resolve("DIM-1/data/cardinal_world_components.dat");
            if ("the_end".equals(path)) return worldRoot.resolve("DIM1/data/cardinal_world_components.dat");
        }
        return worldRoot.resolve("dimensions").resolve(dim.getNamespace()).resolve(path)
                .resolve("data/cardinal_world_components.dat");
    }

    private static List<UUID> findLegacyActorUuids(Path dataFile) throws Exception {
        List<UUID> out = new ArrayList<>();
        CompoundTag root;
        try (InputStream in = Files.newInputStream(dataFile)) {
            root = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
        }
        CompoundTag data = root.contains("data", Tag.TAG_COMPOUND) ? root.getCompound("data") : root;
        if (!data.contains("cardinal_components", Tag.TAG_COMPOUND)) return out;
        CompoundTag components = data.getCompound("cardinal_components");
        for (String componentKey : components.getAllKeys()) {
            if (!components.contains(componentKey, Tag.TAG_COMPOUND)) continue;
            CompoundTag component = components.getCompound(componentKey);
            if (!component.contains("roles", Tag.TAG_COMPOUND)) continue;
            CompoundTag roles = component.getCompound("roles");
            for (String uuidKey : roles.getAllKeys()) {
                if (!roles.contains(uuidKey, Tag.TAG_STRING)) continue;
                String rolePath = roles.getString(uuidKey);
                String path = rolePath.contains(":") ? rolePath.substring(rolePath.indexOf(':') + 1) : rolePath;
                if (!"actor".equals(path) && !"yidi".equals(path)) continue;
                try {
                    out.add(UUID.fromString(uuidKey));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return out;
    }
}
