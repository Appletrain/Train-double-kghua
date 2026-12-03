package com.kghua.npcai.webbridge;

import com.kghua.npcai.data.PlayerNameIndex;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;

/**
 * 玩家名 → UUID 解析（3.2.4 起三级；W3「网站数据与游戏内不连通、全部显示 0」修复的核心汇聚点）。
 *
 * <ol>
 *   <li><b>在线玩家</b>：{@code getPlayerByName} 大小写无关命中，用实际 UUID + 游戏内精确名；</li>
 *   <li><b>名字索引</b>：{@code npctalltome/players_index.json}（JOIN 写入 + usercache 播种），
 *       大小写无关命中——「网站 game_id 大小写/拼写与游戏内不一致 → 数据全 0」就在这一级治好；</li>
 *   <li><b>MD5 兜底</b>：{@code MD5("OfflinePlayer:"+name)}（与 Minecraft 原版离线规则一致），
 *       名字从未被服务器见过时维持旧行为。</li>
 * </ol>
 *
 * <p>{@link #of(String)} 签名不变（31 个旧调用点零改动）；行为变化只在「在线/索引能给出更真实的
 * UUID」时发生——这正是本站要修的病。索引文件缺失/损坏时自动退化为旧的纯 MD5 行为。
 */
public final class OfflineUuid {
    private OfflineUuid() {}

    /** 解析结果：uuid + 命中级别（online/index/offline）+ 已知的精确名字（纯兜底时为输入原文）。 */
    public record Resolved(UUID uuid, String source, String exactName) {}

    /** 兼容旧调用点的第一入口：在线级用 WebBridge 持有的服务器实例（未就绪时为 null，跳过该级）。 */
    public static UUID of(String playerName) {
        return resolve(playerName, WebBridge.serverOrNull()).uuid();
    }

    public static Resolved resolve(String playerName) {
        return resolve(playerName, WebBridge.serverOrNull());
    }

    public static Resolved resolve(String playerName, MinecraftServer server) {
        String name = playerName == null ? "" : playerName.trim();
        ServerPlayer online = onlineHit(server, name);
        if (online != null) {
            return new Resolved(online.getUUID(), "online", online.getGameProfile().getName());
        }
        PlayerNameIndex.Entry indexed = PlayerNameIndex.lookup(name);
        if (indexed != null) {
            return new Resolved(indexed.uuid(), "index", indexed.name());
        }
        return new Resolved(md5Of(name), "offline", name);
    }

    /** 在线命中（大小写无关）；并发变更/未就绪等任何异常一律按未命中处理，交给下一级。 */
    public static ServerPlayer onlineHit(MinecraftServer server, String playerName) {
        if (server == null || playerName == null || playerName.isBlank()) return null;
        String name = playerName.trim();
        try {
            // 快照迭代：玩家表在 JOIN/退出时会被改动，直接迭代原表可能 CME
            for (ServerPlayer p : List.copyOf(server.getPlayerList().getPlayers())) {
                if (p.getGameProfile().getName().equalsIgnoreCase(name)) return p;
            }
        } catch (Exception ignored) {
            // 极端情况（players 表并发变更）：按未命中处理
        }
        return null;
    }

    /** 纯 MD5 规则：{@code MD5("OfflinePlayer:" + name)}，version 3 UUID（与 Minecraft 离线模式一致）。 */
    public static UUID md5Of(String playerName) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                .digest(("OfflinePlayer:" + playerName).getBytes(StandardCharsets.UTF_8));
            byte[] uuidBytes = new byte[16];
            System.arraycopy(digest, 0, uuidBytes, 0, 16);
            uuidBytes[6] &= 0x0f; // clear version
            uuidBytes[6] |= 0x30; // version 3
            uuidBytes[8] &= 0x3f; // clear variant
            uuidBytes[8] |= 0x80; // variant IETF
            long msb = 0, lsb = 0;
            for (int i = 0; i < 8; i++) msb = (msb << 8) | (uuidBytes[i] & 0xff);
            for (int i = 8; i < 16; i++) lsb = (lsb << 8) | (uuidBytes[i] & 0xff);
            return new UUID(msb, lsb);
        } catch (Exception e) {
            return UUID.nameUUIDFromBytes(playerName.getBytes(StandardCharsets.UTF_8));
        }
    }
}
