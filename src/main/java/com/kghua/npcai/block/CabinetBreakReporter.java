package com.kghua.npcai.block;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.webbridge.WebBridge;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * K卡展示柜「拆毁链路」唯一注册点（10-06 展示柜重置）：门闸 + 退款上报 + 断线补发。
 *
 * <p>为什么不是覆写方块方法：1.21.1 原版 {@code Block} 没有可直接否决玩家破坏的覆写点
 * （实证：{@code ServerPlayerGameMode.destroyBlock} 流程 = canAttackBlock → GameMasterBlock →
 * blockActionRestricted → playerWillDestroy（不能取消）→ removeBlock）。Fabric API 的
 * {@link PlayerBlockBreakEvents#BEFORE} 返回 false 才是标准的服务端破坏 veto
 * （注入 {@code CallbackInfoReturnable<Boolean>}，在 removeBlock 之前）。
 *
 * <ol>
 *   <li><b>BEFORE 门闸</b>：非 {@link NpcAdminStorage#isAdmin} 拆柜 → 拒绝 + 提示
 *       （柜子里可能挂着别人花钱租的展示位，谁都能拆会拆成资产纠纷）；</li>
 *   <li><b>AFTER 上报</b>：破坏成功 → {@link #enqueue} 落盘 + 上行
 *       {@code kcard.cabinet.broken}（网站按位置把 active 租约逐条退还剩余天数 K币，
 *       退款含挖除当天 = ceil((expires_at−now)/86400000)×单价）；</li>
 *   <li><b>磁盘队列</b>：先落盘 {@code npctalltome/cabinet_broken.json} 再发送——
 *       拆柜瞬间断网/服务器重启都不丢（K币退款事件绝不允许静默丢失）；
 *       收到网站 {@code kcard.cabinet.brokenAck} 才移除队列项
 *       （{@link #ack}；未 ack 前重连会重发，网站侧重复上报幂等）。</li>
 * </ol>
 *
 * <p>防爆/防活塞在方块注册的 properties（{@code NpcAiMod.CABINET_PROPS}）里做——爆炸与
 * 活塞不经过玩家破坏事件，必须从机制上封死，否则租户剩余天数凭空蒸发。
 */
public final class CabinetBreakReporter {

    private static final Path FILE = FabricLoader.getInstance()
        .getGameDir().resolve("npctalltome").resolve("cabinet_broken.json");

    /** 队列上限（极端：断网期间拆 256 个柜子；超出丢最旧 + ERROR 日志人工核对）。 */
    private static final int MAX_PENDING = 256;

    /** 待上报条目（rid 用于 ack 精确移除；brokenAt 让网站只退「破坏时刻前开始」的租约）。 */
    public record Entry(String rid, String dimension, int x, int y, int z, long brokenAt, String breaker) {}

    private static final List<Entry> PENDING = new ArrayList<>();
    private static boolean loaded = false;

    private CabinetBreakReporter() {}

    /** 注册拆柜链路（KcardMod.register 调用；断线补发钩子在类初始化后立即生效）。 */
    public static void register() {
        // 断线补发钩子：与 KRewardReporter / MailBridge 并存（WebBridge 多钩子，追加不覆盖）
        WebBridge.addOnReady(CabinetBreakReporter::flush);

        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, entity) -> {
            if (!(state.getBlock() instanceof KcardDisplayCabinetBlock)) return true;   // 非柜子：不插手
            if (NpcAdminStorage.isAdmin(player.getUUID())) return true;
            if (player instanceof ServerPlayer sp) {
                sp.displayClientMessage(Component.literal(
                    "§c只有 NPC 管理员可以拆除 K卡展示柜！柜内可能还有玩家租用的展示位。"), true);
            }
            return false;   // fabric 标准 veto：取消本次破坏（removeBlock 不会发生）
        });

        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, entity) -> {
            if (!(state.getBlock() instanceof KcardDisplayCabinetBlock)) return;
            if (world.isClientSide) return;
            enqueue(world.dimension().location().toString(), pos,
                player.getGameProfile().getName());
        });
    }

    /**
     * 破坏成功 → 入队 + 落盘 + 立即尝试上报（AFTER 钩子 / 测试调用）。
     * <b>每次拆柜都新增独立条目</b>（不做位置去重），语义 = 「{@code brokenAt} 时刻该位置
     * 的 active 租约全部退款」；网站按 {@code starts_at < brokenAt} 过滤 → 拆→重建→再租的
     * 新租约不会被旧事件误退。
     */
    public static synchronized void enqueue(String dimension, BlockPos pos, String breaker) {
        ensureLoaded();
        Entry e = new Entry(UUID.randomUUID().toString(), dimension,
            pos.getX(), pos.getY(), pos.getZ(), System.currentTimeMillis(), breaker);
        if (PENDING.size() >= MAX_PENDING) {
            Entry drop = PENDING.remove(0);
            NpcAiMod.LOGGER.error("[展示柜] 退款上报队列已满，丢弃最旧一条（rid {}，位置 {} {} {} {}）——需线下核对退款",
                drop.rid(), drop.dimension(), drop.x(), drop.y(), drop.z());
        }
        PENDING.add(e);
        save();     // 先落盘（此刻起即使崩溃/重启也会补报）
        send(e);
    }

    /** 网站 ack → 移除条目并落盘，返回被移除的条目（用于给拆柜人定向提示；重复 ack 返回 null 无妨）。 */
    public static synchronized Entry take(String rid) {
        ensureLoaded();
        for (int i = 0; i < PENDING.size(); i++) {
            if (PENDING.get(i).rid().equals(rid)) {
                Entry e = PENDING.remove(i);
                save();
                return e;
            }
        }
        return null;
    }

    /** 全部待报项重发（重连就绪钩子触发；未 ack 的条目每轮都会重发，幂等无害）。 */
    public static synchronized void flush() {
        ensureLoaded();
        if (PENDING.isEmpty()) return;
        for (Entry e : List.copyOf(PENDING)) {
            send(e);
        }
        NpcAiMod.LOGGER.info("[展示柜] 重连补发 {} 条拆柜退款事件", PENDING.size());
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
        if (!WebBridge.sendReliable(out)) {
            NpcAiMod.LOGGER.warn("[展示柜] 网站未连接，拆柜退款事件（{} {} {} {}）已落盘，待重连补发",
                e.dimension(), e.x(), e.y(), e.z());
        }
    }

    // ---- 磁盘队列（TeleportPointStorage 同款模式；主线程调用，JSON 极小） ----

    private static void ensureLoaded() {
        if (!loaded) load();
    }

    private static void load() {
        loaded = true;
        PENDING.clear();
        if (!Files.exists(FILE)) return;
        try {
            String text = Files.readString(FILE, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            if (root.has("items")) {
                JsonArray arr = root.getAsJsonArray("items");
                for (var el : arr) {
                    try {
                        JsonObject o = el.getAsJsonObject();
                        PENDING.add(new Entry(
                            o.get("rid").getAsString(),
                            o.get("dimension").getAsString(),
                            o.get("x").getAsInt(), o.get("y").getAsInt(), o.get("z").getAsInt(),
                            o.get("brokenAt").getAsLong(),
                            o.has("breaker") ? o.get("breaker").getAsString() : ""));
                    } catch (Exception ignored) {
                        // 单条脏数据跳过，其余照常
                    }
                }
            }
            if (!PENDING.isEmpty()) {
                NpcAiMod.LOGGER.info("[展示柜] 载入 {} 条未确认的拆柜退款事件（等重连补发）", PENDING.size());
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("[展示柜] 拆柜退款队列读取失败（本次会话内队列按空处理，文件保留）", e);
        }
    }

    private static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            JsonObject root = new JsonObject();
            JsonArray arr = new JsonArray();
            for (Entry e : PENDING) {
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
            Files.writeString(FILE, new GsonBuilder().setPrettyPrinting().create().toJson(root),
                StandardCharsets.UTF_8);
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("[展示柜] 拆柜退款队列落盘失败", e);
        }
    }
}
