package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.habitrain.core.api.role.v3.RoleForceApi;
import com.habitrain.core.api.role.v3.RoleKey;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.data.TestRoleEntry;
import com.kghua.npcai.data.TestRoleStorage;
import com.kghua.npcai.network.SaveTestRolePacket;
import com.kghua.npcai.network.SyncTestRolesPacket;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.event.OnGameEnd;
import io.wifi.starrailexpress.game.modes.SREMurderGameMode;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.agmas.harpymodloader.Harpymodloader;
import org.agmas.harpymodloader.events.GameInitializeEvent;
import org.agmas.harpymodloader.events.OnGamePlayerRolesConfirm;
import org.agmas.harpymodloader.modded_murder.PlayerRoleWeightManager;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * NPC 管理端「测试设置」（2026-10-21）：
 * 在配置的当天时间窗口内，每局以 chance% 的概率强制刷新指定角色，并从正常角色池移除该角色
 * （保证一局最多一个）。与角色卡互通：
 * - 角色已被自选卡预订 → 不强制（自选钩子会给他），池仍排除；
 * - 优先给同阵营职业卡持有者；持不同阵营卡的玩家绝不覆盖；
 * - 只有自选卡玩家会被排除在强制目标之外。
 */
public final class TestRoleService {
    private TestRoleService() {}

    /** 本局被测试板块排除出正常池的角色（id → 排除前的 ROLE_MAX 值，可能为 null）。 */
    private static final Map<ResourceLocation, Integer> SAVED_MAX = new HashMap<>();
    /** 本局实际生效（窗口内）的测试角色。 */
    private static final Set<ResourceLocation> ACTIVE_ROLES = new HashSet<>();
    /** 本局被强制指定的目标（用于兜底去重保留谁）。 */
    private static final Map<ResourceLocation, UUID> FORCED_TARGETS = new HashMap<>();

    public static void register() {
        GameInitializeEvent.EVENT.register(TestRoleService::onGameInitialize);
        OnGamePlayerRolesConfirm.EVENT.register(TestRoleService::dedupe);
        OnGameEnd.EVENT.register((level, game) -> restoreExclusions(false));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> restoreExclusions(false));
        NpcAiLog.LOGGER.info("NPC AI: TestRoleService registered");
    }

    // ---------------- 对局钩子 ----------------

    private static void onGameInitialize(ServerLevel level, SREGameWorldComponent gameWorldComponent,
                                        List<ServerPlayer> players) {
        // 上一局异常未收到 OnGameEnd 时兜底恢复（只在值仍是我们写的 0 时恢复，避免覆盖本局 InitModRolesMax 的新值）
        restoreExclusions(true);
        ACTIVE_ROLES.clear();
        FORCED_TARGETS.clear();

        if (gameWorldComponent == null
                || !(gameWorldComponent.getGameMode() instanceof SREMurderGameMode)) {
            return;
        }
        if (players == null || players.isEmpty()) return;

        long now = System.currentTimeMillis();
        List<TestRoleEntry> active = new ArrayList<>();
        for (TestRoleEntry entry : TestRoleStorage.getAll()) {
            if (entry.isActive(now)) active.add(entry);
        }
        if (active.isEmpty()) return;

        Set<String> seenRoles = new HashSet<>();
        Set<UUID> chosen = new HashSet<>();
        for (TestRoleEntry entry : active) {
            if (!seenRoles.add(entry.roleId())) continue;
            ResourceLocation roleId = ResourceLocation.tryParse(entry.roleId());
            SRERole role = roleId == null ? null : TMMRoles.getRole(roleId);
            if (role == null) {
                NpcAiLog.LOGGER.warn("[TestRole] 角色不存在，跳过：{}", entry.roleId());
                continue;
            }

            // 窗口内一律从正常角色池移除（无论本次掷骰是否命中）
            ACTIVE_ROLES.add(roleId);
            excludeFromPool(roleId);

            int roll = ThreadLocalRandom.current().nextInt(100) + 1; // 1..100
            boolean hit = roll <= entry.chance();
            NpcAiLog.LOGGER.info("[TestRole] role={} chance={}% roll={} hit={}",
                    roleId, entry.chance(), roll, hit);
            if (!hit) continue;

            // 角色已被玩家自己锁定：自选卡（SelfSelectForces）或 /forceRole、其它
            // RoleForceApi.queueExact（都写 FORCED_MODDED_ROLE_FLIP）。那就是这位玩家的身份，
            // 测试板块绝不能再随机塞给第二个人——否则分配确认时会有两个该角色，
            // 去重反而把玩家本人改成平民（2026-10-21 用户实机问题）。
            if (isRoleClaimed(roleId)) {
                NpcAiLog.LOGGER.info("[TestRole] {} 已被玩家用角色卡/指令锁定，跳过随机强制", roleId);
                continue;
            }

            ServerPlayer target = pickTarget(role, players, chosen);
            if (target == null) {
                NpcAiLog.LOGGER.warn("[TestRole] {} 命中但找不到可强制目标（其余玩家都持不同阵营的角色卡）", roleId);
                continue;
            }
            if (RoleForceApi.instance().queueExact(target, RoleKey.of(roleId))) {
                chosen.add(target.getUUID());
                FORCED_TARGETS.put(roleId, target.getUUID());
                NpcAiLog.LOGGER.info("[TestRole] 强制 {} -> {} ({})",
                        roleId, target.getName().getString(), target.getUUID());
            } else {
                NpcAiLog.LOGGER.error("[TestRole] queueExact 失败：{} -> {}",
                        roleId, target.getName().getString());
            }
        }
    }

    /**
     * 该角色是否已被玩家自己锁定：
     * 自选卡（SelfSelectForces），或 /forceRole / RoleForceApi.queueExact（FORCED_MODDED_ROLE_FLIP）。
     */
    private static boolean isRoleClaimed(ResourceLocation roleId) {
        if (LotteryOperations.current().roleTaken(roleId)) return true;
        for (SRERole forced : Harpymodloader.FORCED_MODDED_ROLE_FLIP.values()) {
            if (forced != null && roleId.equals(forced.identifier())) return true;
        }
        return false;
    }

    /**
     * 选择强制目标：
     * 1) 排除已被本局其他测试角色选中、自选卡玩家、已有精确强制身份（/forceRole 等）、
     *    持不同阵营角色卡的玩家；
     * 2) 优先同阵营（ForcePlayerTeam == roleType）的职业卡持有者；
     * 3) 其次无卡玩家；都没有则放弃。
     */
    private static ServerPlayer pickTarget(SRERole role, List<ServerPlayer> players, Set<UUID> chosen) {
        int roleType = PlayerRoleWeightManager.getRoleType(role);
        List<ServerPlayer> eligible = new ArrayList<>();
        List<ServerPlayer> preferred = new ArrayList<>();
        for (ServerPlayer player : players) {
            if (player == null || chosen.contains(player.getUUID())) continue;
            if (LotteryOperations.current().hasSelection(player.getUUID())) continue;
            // 玩家已有精确强制身份（指令 / 其它模组 queueExact）：绝不覆盖
            if (Harpymodloader.FORCED_MODDED_ROLE_FLIP.containsKey(player.getUUID())) continue;
            Integer forced = PlayerRoleWeightManager.ForcePlayerTeam.get(player.getUUID());
            if (forced != null && forced != roleType) continue; // 绝不覆盖不同阵营的角色卡
            eligible.add(player);
            if (forced != null && forced == roleType) preferred.add(player);
        }
        List<ServerPlayer> pool = preferred.isEmpty() ? eligible : preferred;
        if (pool.isEmpty()) return null;
        return pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
    }

    /**
     * 兜底去重：同伴角色扩展（expandWithCompanionRoles）不查 ROLE_MAX，理论上可能把测试角色
     * 额外加一份。这里在分配确认事件的最后把多余的改平民，确保一局最多一个。
     */
    private static void dedupe(ServerLevel level, Map<Player, SRERole> roleAssignments) {
        if (roleAssignments == null || roleAssignments.isEmpty() || ACTIVE_ROLES.isEmpty()) return;
        for (ResourceLocation roleId : ACTIVE_ROLES) {
            List<Player> holders = new ArrayList<>();
            for (Map.Entry<Player, SRERole> e : roleAssignments.entrySet()) {
                SRERole r = e.getValue();
                if (r != null && roleId.equals(r.identifier())) holders.add(e.getKey());
            }
            if (holders.size() <= 1) continue;

            // 优先保留玩家自己用角色卡/指令锁定的那个人（这才是“我的身份”）；
            // 测试系统随机塞的目标只能排在其后，绝不能再把玩家本人改成平民。
            UUID keepUuid = claimHolder(roleId, holders);
            if (keepUuid == null) keepUuid = FORCED_TARGETS.get(roleId);
            Player keeper = null;
            if (keepUuid != null) {
                for (Player p : holders) {
                    if (keepUuid.equals(p.getUUID())) { keeper = p; break; }
                }
            }
            if (keeper == null) keeper = holders.get(0);
            for (Player p : holders) {
                if (p == keeper) continue;
                roleAssignments.put(p, TMMRoles.CIVILIAN);
                NpcAiLog.LOGGER.warn("[TestRole] {} 出现重复，{} 改为平民",
                        roleId, p.getName().getString());
            }
        }
    }

    /**
     * 在重复持有者中找“玩家自己锁定”的那位（自选卡或 /forceRole 等精确强制），
     * 并排除测试系统自己随机塞的目标。找不到返回 null。
     */
    private static UUID claimHolder(ResourceLocation roleId, List<Player> holders) {
        UUID testTarget = FORCED_TARGETS.get(roleId);
        for (Player p : holders) {
            UUID id = p.getUUID();
            if (id.equals(testTarget)) continue;
            if (roleId.equals(LotteryOperations.current().selection(id))) return id;
            SRERole forced = Harpymodloader.FORCED_MODDED_ROLE_FLIP.get(id);
            if (forced != null && roleId.equals(forced.identifier())) return id;
        }
        return null;
    }

    // ---------------- 池排除 / 恢复 ----------------

    private static void excludeFromPool(ResourceLocation roleId) {
        if (EXCLUDED_ADD(roleId)) {
            SAVED_MAX.put(roleId, Harpymodloader.ROLE_MAX.get(roleId));
        }
        Harpymodloader.setRoleMaximum(roleId, 0);
    }

    private static boolean EXCLUDED_ADD(ResourceLocation roleId) {
        // ACTIVE_ROLES 先行占位；这里用 SAVED_MAX 是否已存在判断是否首次排除
        return !SAVED_MAX.containsKey(roleId);
    }

    /**
     * 恢复被测试板块改写的 ROLE_MAX。
     *
     * @param onlyIfStillZero true 时只在当前值仍为 0（我们写的）时恢复，避免覆盖本局其它系统新算的值
     */
    private static void restoreExclusions(boolean onlyIfStillZero) {
        if (SAVED_MAX.isEmpty()) {
            ACTIVE_ROLES.clear();
            FORCED_TARGETS.clear();
            return;
        }
        for (Map.Entry<ResourceLocation, Integer> e : SAVED_MAX.entrySet()) {
            ResourceLocation roleId = e.getKey();
            if (onlyIfStillZero) {
                Integer current = Harpymodloader.ROLE_MAX.get(roleId);
                if (current == null || current != 0) continue;
            }
            if (e.getValue() == null) {
                Harpymodloader.ROLE_MAX.remove(roleId);
            } else {
                Harpymodloader.ROLE_MAX.put(roleId, e.getValue());
            }
        }
        SAVED_MAX.clear();
        ACTIVE_ROLES.clear();
        FORCED_TARGETS.clear();
    }

    // ---------------- 管理端保存 / 同步 ----------------

    /** @return null = 成功；否则为错误提示 */
    public static String saveFromAdmin(ServerPlayer player, SaveTestRolePacket packet) {
        ResourceLocation roleId = packet.roleId() == null ? null : ResourceLocation.tryParse(packet.roleId());
        if (roleId == null) return "角色 ID 无效";
        if (TMMRoles.getRole(roleId) == null) return "找不到该角色";

        int chance = packet.chance();
        if (chance < 1 || chance > 100) return "出现概率必须在 1%~100%";

        int startMinute = packet.startMinute();
        int endMinute = packet.endMinute();
        if (startMinute < 0 || startMinute >= 1440) return "开始时间无效";
        if (endMinute > 1440 || endMinute <= startMinute) return "结束时间必须晚于开始时间（最晚 24:00）";

        ZoneId zone = ZoneId.systemDefault();
        LocalTime now = LocalTime.now(zone);
        int nowMinute = now.getHour() * 60 + now.getMinute();
        if (startMinute < nowMinute - 2) return "开始时间不能早于当前时间";
        if (endMinute <= nowMinute) return "结束时间必须晚于当前时间";

        LocalDate today = LocalDate.now(zone);
        long startMs = today.atStartOfDay(zone).plusMinutes(startMinute).toInstant().toEpochMilli();
        long endMs = today.atStartOfDay(zone).plusMinutes(endMinute).toInstant().toEpochMilli();

        TestRoleStorage.add(new TestRoleEntry(
                UUID.randomUUID().toString(),
                roleId.toString(),
                chance,
                startMs,
                endMs,
                player.getName().getString(),
                System.currentTimeMillis()));
        NpcAiLog.LOGGER.info("[TestRole] 管理员 {} 添加：role={} chance={}% {}~{}min",
                player.getName().getString(), roleId, chance, startMinute, endMinute);
        return null;
    }

    /** @return null = 成功；否则为错误提示 */
    public static String removeFromAdmin(ServerPlayer player, String id) {
        if (id == null || id.isBlank()) return "条目无效";
        if (!TestRoleStorage.remove(id)) return "条目不存在或已被删除";
        NpcAiLog.LOGGER.info("[TestRole] 管理员 {} 删除条目 {}", player.getName().getString(), id);
        return null;
    }

    /** 构造当前测试角色列表的同步包（打开管理端时单独发送）。 */
    public static SyncTestRolesPacket buildSyncPacket() {
        List<SyncTestRolesPacket.Entry> entries = new ArrayList<>();
        for (TestRoleEntry e : TestRoleStorage.getAll()) {
            entries.add(new SyncTestRolesPacket.Entry(
                    e.id(), e.roleId(), e.chance(), e.startMs(), e.endMs()));
        }
        return new SyncTestRolesPacket(entries);
    }

    /** 把最新列表推送给所有在线 NPC 管理员。 */
    public static void sync(MinecraftServer server) {
        if (server == null) return;
        SyncTestRolesPacket packet = buildSyncPacket();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (NpcAdminStorage.isAdmin(player.getUUID())) {
                ServerPlayNetworking.send(player, packet);
            }
        }
    }
}
