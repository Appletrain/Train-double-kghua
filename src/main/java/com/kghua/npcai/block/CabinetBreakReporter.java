package com.kghua.npcai.block;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.WebBridge;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * K卡展示柜「拆毁链路」唯一注册点（10-06 展示柜重置）：门闸 + 退款上报 + 断线补发。
 *
 * <ol>
 *   <li><b>BEFORE 门闸</b>：非 {@link NpcAdminStorage#isAdmin} 拆柜 → 拒绝 + 提示；</li>
 *   <li><b>AFTER 上报</b>：破坏成功 → {@link #enqueue} 落盘 + 上行 {@code kcard.cabinet.broken}；</li>
 *   <li><b>磁盘队列</b>：先写盘 {@code npctalltome/cabinet_broken.json} 再发送；不按 256 阈值丢旧条目，
 *       损坏/悬空链接失败封闭且保留原文件；收到 {@code kcard.cabinet.brokenAck} 才移除并写盘。</li>
 * </ol>
 */
public final class CabinetBreakReporter {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int BATCH_LIMIT = 4;

    static {
        NpcAiPaths.registerResetHook(CabinetBreakReporter::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("cabinet_broken.json");
    }

    private static synchronized void resetCache() {
        PENDING.clear();
        RETRY_AT.clear();
        ATTEMPTS.clear();
        loaded = false;
        loadFailure = null;
    }

    /** 待上报条目（rid 用于 ack 精确移除；brokenAt 让网站只退「破坏时刻前开始」的租约）。 */
    public record Entry(String rid, String dimension, int x, int y, int z, long brokenAt, String breaker) {}

    private static final List<Entry> PENDING = new ArrayList<>();
    private static final Map<String, Long> RETRY_AT = new HashMap<>();
    private static final Map<String, Integer> ATTEMPTS = new HashMap<>();
    private static boolean loaded = false;
    private static IOException loadFailure = null;

    private CabinetBreakReporter() {}

    /** 注册拆柜链路（KcardMod.register 调用；断线补发钩子在类初始化后立即生效）。 */
    public static void register() {
        WebBridge.addOnReady(CabinetBreakReporter::flush);

        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, entity) -> {
            if (!(state.getBlock() instanceof KcardDisplayCabinetBlock)) return true;
            if (NpcAdminStorage.isAdmin(player.getUUID())) return true;
            if (player instanceof ServerPlayer sp) {
                sp.displayClientMessage(Component.literal(
                    "§c只有 NPC 管理员可以拆除 K卡展示柜！柜内可能还有玩家租用的展示位。"), true);
            }
            return false;
        });

        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, entity) -> {
            if (!(state.getBlock() instanceof KcardDisplayCabinetBlock)) return;
            if (world.isClientSide) return;
            enqueue(world.dimension().location().toString(), pos,
                player.getGameProfile().getName());
        });
    }

    /**
     * 破坏成功 → 先写盘再发送；损坏或写盘失败时拒绝覆写并记录 ERROR 以便人工核对。
     */
    public static synchronized void enqueue(String dimension, BlockPos pos, String breaker) {
        if (!ensureLoaded()) {
            NpcAiLog.LOGGER.error("[展示柜] 退款队列不可读，保留原文件；请人工核对本次拆柜退款 ({} {} {} {} by {})",
                dimension, pos.getX(), pos.getY(), pos.getZ(), breaker, loadFailure);
            return;
        }
        Entry e = new Entry(UUID.randomUUID().toString(), dimension,
            pos.getX(), pos.getY(), pos.getZ(), System.currentTimeMillis(), breaker == null ? "" : breaker);
        List<Entry> candidate = new ArrayList<>(PENDING);
        candidate.add(e);
        if (!persist(candidate)) {
            NpcAiLog.LOGGER.error("[展示柜] 拆柜退款落盘失败（rid {}，位置 {} {} {} {}）——需线下核对退款",
                e.rid(), e.dimension(), e.x(), e.y(), e.z());
            return;
        }
        flush();
    }

    /** 网站 ack → 落盘成功后移除并返回条目；重复/不存在或写盘失败返回 null。 */
    public static synchronized Entry take(String rid) {
        if (rid == null || rid.isBlank() || !ensureLoaded()) return null;
        for (int i = 0; i < PENDING.size(); i++) {
            if (PENDING.get(i).rid().equals(rid)) {
                List<Entry> candidate = new ArrayList<>(PENDING);
                Entry removed = candidate.remove(i);
                if (!persist(candidate)) {
                    return null;
                }
                RETRY_AT.remove(rid);
                ATTEMPTS.remove(rid);
                return removed;
            }
        }
        return null;
    }

    public static synchronized int pendingCount() {
        return ensureLoaded() ? PENDING.size() : -1;
    }

    /** 重连就绪与周期调用：按 2s..60s 退避限量重发未确认拆柜退款事件。 */
    public static synchronized void flush() {
        if (!WebBridge.isReady() || !ensureLoaded() || PENDING.isEmpty()) return;
        long nowMs = System.nanoTime() / 1_000_000L;
        List<Entry> due = new ArrayList<>();
        for (Entry e : PENDING) {
            if (due.size() >= BATCH_LIMIT) break;
            Long deadline = RETRY_AT.get(e.rid());
            if (deadline != null && nowMs < deadline) continue;
            int attempt = Math.min(ATTEMPTS.getOrDefault(e.rid(), 0) + 1, 6);
            ATTEMPTS.put(e.rid(), attempt);
            RETRY_AT.put(e.rid(), nowMs + Math.min(60_000L, 2_000L << (attempt - 1)));
            due.add(e);
        }
        if (due.isEmpty()) return;
        for (Entry e : due) {
            PENDING.remove(e);
            PENDING.add(e);
            send(e);
        }
    }

    private static void send(Entry e) {
        JsonObject out = new JsonObject();
        out.addProperty("type", "event");
        JsonObject ev = new JsonObject();
        ev.addProperty("type", "kcard.cabinet.broken");
        JsonObject data = new JsonObject();
        data.addProperty("rid", e.rid());
        data.addProperty("dimension", e.dimension());
        data.addProperty("x", e.x());
        data.addProperty("y", e.y());
        data.addProperty("z", e.z());
        data.addProperty("brokenAt", e.brokenAt());
        data.addProperty("breaker", e.breaker());
        ev.add("data", data);
        out.add("event", ev);
        if (!WebBridge.sendTracked(out, null, err ->
                NpcAiLog.LOGGER.warn("[展示柜] 拆柜退款发送失败，保留待确认 (rid={}): {}", e.rid(), err.toString()))) {
            NpcAiLog.LOGGER.warn("[展示柜] 网站未连接，拆柜退款事件（{} {} {} {}）已落盘，待重连补发",
                e.dimension(), e.x(), e.y(), e.z());
        }
    }

    private static boolean ensureLoaded() {
        if (loadFailure != null) return false;
        if (loaded) return true;
        Path path = file();
        List<Entry> candidate = new ArrayList<>();
        try {
            boolean absent = false;
            try {
                Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException missing) {
                absent = true;
            }
            if (!absent) {
                String text = Files.readString(path, StandardCharsets.UTF_8);
                JsonObject root = JsonParser.parseString(text).getAsJsonObject();
                if (!root.has("items") || !root.get("items").isJsonArray()) {
                    throw new IOException("Missing items array in cabinet_broken.json");
                }
                JsonArray arr = root.getAsJsonArray("items");
                for (var el : arr) {
                    JsonObject o = el.getAsJsonObject();
                    if (!o.has("rid") || !o.get("rid").isJsonPrimitive()
                            || !o.getAsJsonPrimitive("rid").isString()
                            || o.get("rid").getAsString().isBlank()
                            || !o.has("dimension") || !o.get("dimension").isJsonPrimitive()
                            || !o.getAsJsonPrimitive("dimension").isString()
                            || o.get("dimension").getAsString().isBlank()) {
                        throw new IOException("Invalid cabinet broken entry identity");
                    }
                    candidate.add(new Entry(
                        o.get("rid").getAsString(),
                        o.get("dimension").getAsString(),
                        o.get("x").getAsBigDecimal().intValueExact(),
                        o.get("y").getAsBigDecimal().intValueExact(),
                        o.get("z").getAsBigDecimal().intValueExact(),
                        o.get("brokenAt").getAsBigDecimal().longValueExact(),
                        o.has("breaker") && o.get("breaker").isJsonPrimitive()
                            ? o.get("breaker").getAsString() : ""));
                }
            }
            PENDING.clear();
            PENDING.addAll(candidate);
            loaded = true;
            if (!PENDING.isEmpty()) {
                NpcAiLog.LOGGER.info("[展示柜] 载入 {} 条未确认的拆柜退款事件（等重连补发）", PENDING.size());
            }
            return true;
        } catch (Exception e) {
            loadFailure = e instanceof IOException io ? io : new IOException("Corrupt cabinet_broken.json", e);
            NpcAiLog.LOGGER.error("[展示柜] 拆柜退款队列读取失败，已封闭变更并保留原文件", e);
            return false;
        }
    }

    private static boolean persist(List<Entry> candidate) {
        JsonObject root = new JsonObject();
        JsonArray arr = new JsonArray();
        for (Entry e : candidate) {
            JsonObject o = new JsonObject();
            o.addProperty("rid", e.rid());
            o.addProperty("dimension", e.dimension());
            o.addProperty("x", e.x());
            o.addProperty("y", e.y());
            o.addProperty("z", e.z());
            o.addProperty("brokenAt", e.brokenAt());
            o.addProperty("breaker", e.breaker());
            arr.add(o);
        }
        root.add("items", arr);
        try {
            AtomicFiles.writeString(file(), GSON.toJson(root));
            PENDING.clear();
            PENDING.addAll(candidate);
            return true;
        } catch (Exception e) {
            loaded = false;
            NpcAiLog.LOGGER.error("[展示柜] 拆柜退款队列落盘失败，保留原盘态", e);
            return false;
        }
    }
}
