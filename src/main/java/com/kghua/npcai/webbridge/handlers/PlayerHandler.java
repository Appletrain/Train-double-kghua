package com.kghua.npcai.webbridge.handlers;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.kghua.npcai.data.CerebellumStorage;
import com.kghua.npcai.data.PlayerNameIndex;
import com.kghua.npcai.service.HabiAssets;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * 玩家名解析与数据诊断（3.2.4 / W3「数据与游戏内不连通、全部显示 0」修复）：
 *
 * <ul>
 *   <li>{@code player.resolve {name}} → 名字→UUID 三级解析结果。网站「绑定规范化」用：
 *       命中在线/索引时返回游戏内精确拼写与实际 UUID（found=false 表示只有 MD5 兜底，
 *       名字从未被服务器见过——绑定保持原样即可）。</li>
 *   <li>{@code player.diag {name}} → 全链诊断，网站管理端「数据诊断」页用：
 *       三级命中明细 + 各数据源按「解析 UUID / MD5 兜底 UUID」两种口径的命中对照。
 *       两者的差就是「全 0」的来源——game_id 拼写与游戏内不一致时，旧口径的 MD5
 *       指向一个不存在的玩家，而解析口径能查到他真正的数据。</li>
 * </ul>
 *
 * <p>诊断口径与网站 /me 页底层一致：playStats=SRE 退服落盘 / mail=habitrain 邮箱 /
 * cerebellumPending=小脑待执行 / greenApples=绿苹果（只读数，绝不写）。
 */
public class PlayerHandler implements CommandDispatcher.Handler {

    /** SRE 战绩落盘目录（与 StatsService 离线口径同源）。 */
    private static final Path PLAY_STATS_DIR = FabricLoader.getInstance()
        .getConfigDir().resolve("play_stats");

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String name = HandlerUtil.optString(args, "name", "").trim();
        if (name.isBlank()) throw new WebException("E_VALIDATION", "缺少 name");
        return switch (cmd) {
            case "player.resolve" -> resolve(server, name);
            default -> diag(server, name);
        };
    }

    private JsonObject resolve(MinecraftServer server, String name) {
        OfflineUuid.Resolved r = OfflineUuid.resolve(name, server);
        JsonObject o = new JsonObject();
        o.addProperty("input", name);
        o.addProperty("found", !"offline".equals(r.source()));
        o.addProperty("name", r.exactName());
        o.addProperty("uuid", r.uuid().toString());
        o.addProperty("source", r.source());
        return o;
    }

    private JsonObject diag(MinecraftServer server, String name) {
        OfflineUuid.Resolved r = OfflineUuid.resolve(name, server);
        UUID offlineUuid = OfflineUuid.md5Of(name);

        JsonObject o = new JsonObject();
        o.addProperty("input", name);

        // 第一级：在线命中（含游戏内精确拼写）
        ServerPlayer online = OfflineUuid.onlineHit(server, name);
        if (online != null) {
            JsonObject on = new JsonObject();
            on.addProperty("name", online.getGameProfile().getName());
            on.addProperty("uuid", online.getUUID().toString());
            o.add("online", on);
        } else {
            o.add("online", null);
        }

        // 第二级：名字索引命中
        PlayerNameIndex.Entry indexed = PlayerNameIndex.lookup(name);
        if (indexed != null) {
            JsonObject ix = new JsonObject();
            ix.addProperty("name", indexed.name());
            ix.addProperty("uuid", indexed.uuid().toString());
            o.add("index", ix);
        } else {
            o.add("index", null);
        }

        JsonObject resolved = new JsonObject();
        resolved.addProperty("uuid", r.uuid().toString());
        resolved.addProperty("source", r.source());
        resolved.addProperty("exactName", r.exactName());
        o.add("resolved", resolved);
        o.addProperty("offlineUuid", offlineUuid.toString());
        o.addProperty("sameAsOffline", r.uuid().equals(offlineUuid));
        o.addProperty("indexSize", PlayerNameIndex.size());

        // 各数据源命中对照：resolved=三级解析口径（修复后的行为）/ offline=旧纯 MD5 口径
        JsonObject files = new JsonObject();
        files.add("playStats", existsPair(
            PLAY_STATS_DIR.resolve(r.uuid() + ".json"),
            PLAY_STATS_DIR.resolve(offlineUuid + ".json")));
        files.add("mailCount", countPair(
            () -> mailCount(r.uuid()), () -> mailCount(offlineUuid)));
        files.add("cerebellumPending", countPair(
            () -> CerebellumStorage.getPendingCount(r.uuid()),
            () -> CerebellumStorage.getPendingCount(offlineUuid)));
        files.add("greenApples", countPair(
            () -> HabiAssets.greenApples(r.uuid()), () -> HabiAssets.greenApples(offlineUuid)));
        o.add("files", files);
        return o;
    }

    /** {resolved, offline} 两口径的布尔命中（文件存在性）。 */
    private static JsonObject existsPair(Path resolved, Path offline) {
        JsonObject o = new JsonObject();
        o.addProperty("resolved", Files.exists(resolved));
        o.addProperty("offline", Files.exists(offline));
        return o;
    }

    /** {resolved, offline} 两口径的计数；-1 = 该数据源未就绪/读取失败。 */
    private static JsonObject countPair(IntGetter resolved, IntGetter offline) {
        JsonObject o = new JsonObject();
        o.addProperty("resolved", safeCount(resolved));
        o.addProperty("offline", safeCount(offline));
        return o;
    }

    private interface IntGetter {
        int get();
    }

    private static int safeCount(IntGetter g) {
        try {
            return g.get();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 邮箱邮件数（habitrain 落盘，无副作用只读）；存储未就绪返回 -1。 */
    private static int mailCount(UUID uuid) {
        if (!HabiLotteryApi.isReady()) return -1;
        var mails = LotteryOperations.current().inbox(uuid);
        return mails == null ? 0 : mails.size();
    }
}
