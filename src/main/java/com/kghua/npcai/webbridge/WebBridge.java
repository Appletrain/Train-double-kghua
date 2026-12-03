package com.kghua.npcai.webbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 网站互通桥接：mod 作为 WebSocket 客户端主动连出到网站后端（面板服无法跑外部进程）。
 *  - 心跳 10s（在线数/上限/玩家名单），后端 30s 无心跳判离线
 *  - 游戏聊天上行事件 chat.game（未连接时丢弃不缓冲）
 *  - 断线指数退避重连 2s → 60s
 * 所有游戏状态读写都在主线程（onText/onClose 经 server.execute 回主线程）。
 */
public final class WebBridge {
    private static MinecraftServer server;

    /** 3.2.4：供同包 OfflineUuid 做在线玩家大小写无关解析（服务器未就绪/已停时为 null）。 */
    static MinecraftServer serverOrNull() {
        return server;
    }
    private static WebSocketClient client;
    private static ScheduledExecutorService reconnectPool;
    private static volatile boolean connected = false;
    private static volatile boolean suppressChatEcho = false;
    private static final AtomicLong reconnectDelayMs = new AtomicLong(0);
    private static final long BACKOFF_MIN_MS = 2_000;
    private static final long BACKOFF_MAX_MS = 60_000;
    /**
     * 本 JVM 进程的启动标识（进程级一次性 UUID，类加载时生成，**每次重连都不变**）。
     * 随 hello 上报给网站：网站对「成交后崩溃/超时」的重放做安全阀——mod 一重启 boot 就换，
     * 网站据此丢弃上一进程的旧单，绝不拿旧单二次执行。
     */
    private static final String BOOT_ID = UUID.randomUUID().toString();
    /**
     * 重连就绪（hello_ok）回调集合：断线期间积压事件在连接恢复后补发。
     * 多个上报方各自注册（KRewardReporter game.end / MailBridge 邮箱K币 mail.reward；
     * 09-09 单槽 Runnable 改多槽，避免后注册者覆盖先注册者的补发钩子）。
     */
    private static final List<Runnable> ON_READY_HOOKS = new CopyOnWriteArrayList<>();

    private WebBridge() {}

    public static void start(MinecraftServer srv) {
        server = srv;
        if (!WebConfig.enabled()) {
            NpcAiMod.LOGGER.info("[webbridge] 未启用（config/npcai-server.json web_bridge.enabled=false）");
            return;
        }

        // 游戏聊天上行（网页发言经 say 指令执行时用 suppressChatEcho 抑制回显）
        ServerMessageEvents.CHAT_MESSAGE.register((PlayerChatMessage message, ServerPlayer sender, ChatType.Bound params) -> {
            if (!connected || suppressChatEcho) return;
            JsonObject ev = new JsonObject();
            ev.addProperty("type", "event");
            JsonObject body = new JsonObject();
            body.addProperty("type", "chat.game");
            JsonObject data = new JsonObject();
            data.addProperty("serverId", WebConfig.serverId());
            data.addProperty("player", sender.getGameProfile().getName());
            data.addProperty("content", message.signedContent());
            body.add("data", data);
            ev.add("event", body);
            send(ev);
        });

        // 心跳：每 10 秒（200 tick）上报在线数/上限/玩家名单
        ServerTickEvents.END_SERVER_TICK.register(s -> {
            if (connected && s.getTickCount() % 200 == 0) {
                sendHeartbeat();
            }
        });

        client = new WebSocketClient();
        reconnectPool = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "webbridge-reconnect");
            t.setDaemon(true);
            return t;
        });
        reconnectDelayMs.set(0);
        scheduleConnect(0);
        NpcAiMod.LOGGER.info("[webbridge] 已启动，目标 {}", WebConfig.url());
    }

    public static void stop() {
        connected = false;
        if (client != null) {
            client.close();
            client = null;
        }
        if (reconnectPool != null) {
            reconnectPool.shutdownNow();
            reconnectPool = null;
        }
        server = null;
    }

    public static void send(JsonObject obj) {
        WebSocketClient c = client;
        if (c != null && connected) {
            c.send(obj.toString());
        }
    }

    /** 可靠发送（09-09）：已连接 → 发送并返回 true；未连接 → 返回 false，调用方自行缓冲等重连补发 */
    public static boolean sendReliable(JsonObject obj) {
        WebSocketClient c = client;
        if (c != null && connected) {
            c.send(obj.toString());
            return true;
        }
        return false;
    }

    /** 注册「连接就绪」回调（hello_ok 后触发；每次重连成功都会触发；多个上报方可并存） */
    public static void addOnReady(Runnable hook) {
        if (hook != null) ON_READY_HOOKS.add(hook);
    }

    /** 本 mod 版本（fabric.mod.json 的 version，构建时注自 gradle.properties）；异常/取不到回空串 */
    private static String modVersion() {
        try {
            return FabricLoader.getInstance().getModContainer("western_cowboy")
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("");
        } catch (Throwable t) {
            return "";
        }
    }

    // ---- 连接管理（reconnectPool 线程） ----

    private static void scheduleConnect(long delayMs) {
        ScheduledExecutorService pool = reconnectPool;
        if (pool == null || pool.isShutdown()) return;
        pool.schedule(() -> {
            MinecraftServer srv = server;
            if (srv == null || connected) return;
            WebSocketClient c = client;
            if (c == null) return;
            try {
                c.connect(WebConfig.url(), WebConfig.token(), new WebSocketClient.Listener() {
                    @Override
                    public void onOpen() {
                        // 握手：hello 携带 token + 服务器信息
                        JsonObject hello = new JsonObject();
                        hello.addProperty("type", "hello");
                        hello.addProperty("role", "mod");
                        hello.addProperty("token", WebConfig.token());
                        // 进程级启动标识：重连不变、重启必换（网站用它给成交后的重放做安全阀）
                        hello.addProperty("boot", BOOT_ID);
                        // 3.2.4：能力清单 + 版本。网站按 caps 门控新 UI（无 trade.quantity → 数量锁 1、
                        // 无 player.resolve → 绑定校验跳过）；数组只 advertise 本 jar 真实实现的命令。
                        JsonArray caps = new JsonArray();
                        caps.add("trade.quantity");
                        caps.add("player.resolve");
                        caps.add("player.diag");
                        // 3.2.5：战绩采集上线（game.match 事件 + game.matchAck 回执）
                        caps.add("game.match");
                        // 3.2.5：皮肤赠送（视频直播板块「送礼」——无此能力时网站皮肤礼物按不可用置灰）
                        caps.add("skin.gift");
                        // 3.4.53：主播专属周边皮肤自动发放（网站「主播好感度」6 级 + 粉丝团达标时调用；
                        // 无此能力时网站把发放标成 unsupported，10 分钟退避后自动重试——升到本版即自动补发）
                        caps.add("skin.grant");
                        // 3.4.63：主播专属皮肤「付费购买」——扣 1314 绿苹果 + 解锁（网站据此放出购买按钮；
                        // 无此能力时网站把购买入口显示成「游戏服务器更新后可购买」）
                        caps.add("skin.purchase");
                        // 3.4.99：皮肤官方回收（网站交易「官方回收」——无此能力时面板显示「服务器更新后可回收」）
                        caps.add("skin.burn");
                        // 3.2.6：对局开始上行（网站娱乐区预测据此置锁=本轮下注截止）
                        caps.add("game.start");
                        hello.add("caps", caps);
                        hello.addProperty("version", modVersion());
                        JsonObject s = new JsonObject();
                        s.addProperty("server_id", WebConfig.serverId());
                        s.addProperty("name", WebConfig.serverName());
                        s.addProperty("description", WebConfig.serverDescription());
                        s.addProperty("address", WebConfig.serverAddress());
                        hello.add("server", s);
                        c.send(hello.toString());
                    }

                    @Override
                    public void onText(String text) {
                        marshalToMain(() -> handleText(text));
                    }

                    @Override
                    public void onClose() {
                        connected = false;
                        NpcAiMod.LOGGER.warn("[webbridge] 连接断开，稍后重连");
                        scheduleReconnect();
                    }

                    @Override
                    public void onError(Throwable t) {
                        connected = false;
                        NpcAiMod.LOGGER.warn("[webbridge] 连接错误：{}", t.toString());
                        scheduleReconnect();
                    }
                });
            } catch (Exception e) {
                NpcAiMod.LOGGER.warn("[webbridge] 连接失败：{}", e.toString());
                scheduleReconnect();
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    /** 断线后指数退避：2s → 4s → 8s … 封顶 60s；连接成功后由 hello_ok 重置 */
    private static void scheduleReconnect() {
        long current = reconnectDelayMs.get();
        long next = Math.min(Math.max(current * 2, BACKOFF_MIN_MS), BACKOFF_MAX_MS);
        reconnectDelayMs.set(next);
        scheduleConnect(next);
    }

    private static void handleText(String text) {
        try {
            JsonObject msg = JsonParser.parseString(text).getAsJsonObject();
            String type = msg.has("type") ? msg.get("type").getAsString() : "";
            switch (type) {
                case "hello_ok" -> {
                    connected = true;
                    reconnectDelayMs.set(BACKOFF_MIN_MS);
                    NpcAiMod.LOGGER.info("[webbridge] 已连接网站后端");
                    sendHeartbeat();
                    for (Runnable hook : ON_READY_HOOKS) { // 断线积压事件补发（KRewardReporter/MailBridge）
                        try {
                            hook.run();
                        } catch (Exception e) {
                            NpcAiMod.LOGGER.warn("[webbridge] onReady 回调异常：{}", e.toString());
                        }
                    }
                }
                case "req" -> CommandDispatcher.dispatch(server, msg);
                case "error" -> NpcAiMod.LOGGER.warn("[webbridge] 后端错误：{}", text);
                default -> NpcAiMod.LOGGER.warn("[webbridge] 未知消息类型：{}", type);
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("[webbridge] 消息解析失败：{}", text, e);
        }
    }

    private static void sendHeartbeat() {
        MinecraftServer srv = server;
        if (srv == null) return;
        JsonObject hb = new JsonObject();
        hb.addProperty("type", "heartbeat");
        hb.addProperty("online", srv.getPlayerCount());
        hb.addProperty("max_players", srv.getMaxPlayers());
        JsonArray players = new JsonArray();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            players.add(p.getGameProfile().getName());
        }
        hb.add("players", players);
        send(hb);
    }

    // HttpClient 回调线程 → 主线程
    private static void marshalToMain(Runnable task) {
        MinecraftServer srv = server;
        if (srv == null) return;
        try {
            srv.execute(task);
        } catch (Exception e) {
            // 服务器已停止：直接在当前线程执行，保证 close 处理仍能清理状态
            task.run();
        }
    }

    /** 配置被线上修改后强制重连：重置退避并断开，onClose/onError 触发的重连约 2s 后发生，
     *  新 hello 携带最新 server_name/description/address，刷新网站服务器列表 */
    public static void forceReconnect() {
        connected = false;
        reconnectDelayMs.set(0);
        WebSocketClient c = client;
        if (c != null) {
            c.close();
        }
    }

    /** 网站发言以玩家身份 say 后，抑制 chat.game 回显（避免网站收到重复消息） */
    public static void suppressNextChatEcho() {
        suppressChatEcho = true;
    }

    public static void clearChatEchoSuppression() {
        suppressChatEcho = false;
    }
}
