package com.kghua.npcai.data;

import com.kghua.npcai.NpcAiLog;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class NpcDataManager {
    public static final UUID SINGLETON_NPC_UUID = new UUID(0, 1);
    private static final Map<UUID, NpcData> CACHE = new ConcurrentHashMap<>();
    private static volatile boolean loadedAll = false;

    static {
        NpcAiPaths.registerResetHook(NpcDataManager::resetCache);
    }

    private static Path dataDir() {
        return NpcAiPaths.resolve("npc_data");
    }

    private static void resetCache() {
        CACHE.clear();
        loadedAll = false;
    }

    public static NpcData get(UUID npcUuid) {
        return CACHE.computeIfAbsent(npcUuid, NpcDataManager::load);
    }

    public static void saveAll() {
        for (NpcData data : CACHE.values()) {
            if (data.isDirty()) {
                save(data);
            }
        }
    }

    public static void save(NpcData data) {
        try {
            Path file = dataDir().resolve(data.getNpcUuid().toString() + ".nbt");
            AtomicFiles.writeNbt(file, data.toNbt());
            data.clearDirty();
            NpcAiLog.LOGGER.info("Saved NPC data: {}", file);
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to save NPC data for {}", data.getNpcUuid(), e);
        }
    }

    private static NpcData load(UUID uuid) {
        try {
            Path file = dataDir().resolve(uuid.toString() + ".nbt");
            if (Files.exists(file)) {
                CompoundTag tag = NbtIo.read(file);
                if (tag != null) {
                    return NpcData.fromNbt(uuid, tag);
                }
            }
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to load NPC data for {}", uuid, e);
        }
        return new NpcData(uuid);
    }

    public static synchronized Collection<NpcData> loadAll() {
        if (!loadedAll) {
            loadedAll = true;
            Path dir = dataDir();
            try {
                if (Files.exists(dir)) {
                    try (var stream = Files.list(dir)) {
                        stream.filter(p -> p.getFileName().toString().endsWith(".nbt"))
                            .forEach(p -> {
                                try {
                                    String name = p.getFileName().toString();
                                    UUID uuid = UUID.fromString(name.substring(0, name.length() - 4));
                                    if (!CACHE.containsKey(uuid)) {
                                        NpcData data = load(uuid);
                                        if (data != null && !data.isDeleted()) {
                                            CACHE.put(uuid, data);
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                            });
                    }
                }
            } catch (IOException e) {
                NpcAiLog.LOGGER.error("Failed to load all NPC data", e);
            }
        }
        return List.copyOf(CACHE.values());
    }

    /**
     * 查找任意一个未删除的 NPC 数据 UUID（优先第一个/单例，其次其他）。
     * 用于"找任意 NPC"的场景（地图组传送面板、装备同步等）。
     */
    public static UUID findAnyNpcUuid() {
        if (CACHE.containsKey(SINGLETON_NPC_UUID)) {
            NpcData first = CACHE.get(SINGLETON_NPC_UUID);
            if (first != null && !first.isDeleted()) return SINGLETON_NPC_UUID;
        }
        for (var entry : CACHE.entrySet()) {
            if (!entry.getValue().isDeleted()) return entry.getKey();
        }
        return null;
    }

    /**
     * 模型 NPC 体系（S3）的主数据：<b>所有模型 NPC 共用同一份数据</b>（用户口径），
     * 也即所有面板（管理端/用户端）读写的那一份。
     *
     * <p>取数顺序：磁盘全量加载 → {@link #findAnyNpcUuid}（优先单例 UUID(0,1)，兼容旧数据）
     * → 都没有则<b>惰性创建</b>单例并立即落盘（管理员放下第一个模型 NPC 时即有可用数据，
     * 不需要任何创建指令）。旧 NPC 数据永不删除：一旦存在就继续沿用第一份。
     */
    public static NpcData mainNpcData() {
        loadAll();
        UUID u = findAnyNpcUuid();
        if (u == null) {
            u = SINGLETON_NPC_UUID;
            NpcData fresh = get(u);
            save(fresh);   // 立即落盘：崩溃也不能让刚放置的模型 NPC 丢数据
        }
        return get(u);
    }

    public static void delete(UUID npcUuid) {
        NpcData data = CACHE.remove(npcUuid);
        Path file = dataDir().resolve(npcUuid.toString() + ".nbt");
        if (Files.exists(file)) {
            if (data == null) {
                data = load(npcUuid);
            }
            data.setDeleted(true);
            save(data);
            NpcAiLog.LOGGER.info("Soft-deleted NPC data (kept on disk): {}", npcUuid);
        }
    }

    /**
     * 新创建 NPC 时重置位置数据（09-10 用户需求，根治「创建就被拉走/卡没」）：
     * 坐标 + 活动范围中心都重置为新创建坐标 —— 第一个 NPC 复用单例 UUID，
     * 旧存档残留的漫游中心（RoamX/Y/Z）会把新 NPC 一路拉向旧位置甚至拉没。
     * 只重置位置相关字段；皮肤/名称/装备/跟随模式/传送点/半径等一律保留。
     * 立即落盘：saveAll 每 5 分钟才跑一次，创建后若崩溃不能让旧数据复活。
     */
    public static void resetPositionOnCreate(UUID uuid, double x, double y, double z) {
        NpcData data = get(uuid);
        data.setPos(x, y, z);
        data.setRoamCenter(x, y, z);
        save(data);
    }
}
