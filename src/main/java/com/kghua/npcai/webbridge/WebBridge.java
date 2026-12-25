package com.kghua.npcai.webbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 网站互通桥接：mod 作为 WebSocket 客户端主动连出到网站后端。
 */
public final class WebBridge {
    private static final int MAX_LOG_TEXT_LEN = 512;
    private static final long BACKOFF_MIN_MS = 2_000;
    private static final long BACKOFF_MAX_MS = 60_000;
    private static final String BOOT_ID = UUID.randomUUID().toString();

    private static final AtomicLong SESSION_EPOCH = new AtomicLong();
    private static volatile MinecraftServer server;
    private static volatile WebSocketClient client;
    private static ScheduledExecutorService reconnectPool;
    private static volatile boolean connected = false;
    private static volatile long handshakeGeneration = -1L;
    private static volatile Set<String> peerAckCaps = Set.of();
    private static volatile boolean suppressChatEcho = false;
    private static final AtomicLong reconnectDelayMs = new AtomicLong(0);
    private static final AtomicBoolean LISTENERS_REGISTERED = new AtomicBoolean(false);
    private static final List<Runnable> ON_READY_HOOKS = new CopyOnWriteArrayList<>();
    private static final List<Runnable> ON_DISCONNECT_HOOKS = new CopyOnWriteArrayList<>();

    private WebBridge() {}

    static MinecraftServer serverOrNull() {
        return server;
    }

    public static void start(MinecraftServer srv) {
        stop();
        SESSION_EPOCH.incrementAndGet();
        server = srv;
        connected = false;
        handshakeGeneration = -1L;
        peerAckCaps = Set.of();
        if (!WebConfig.enabled()) {
            NpcAiLog.LOGGER.info("[webbridge] 未启用（config/npcai-server.json web_bridge.enabled=false）");
            return;
        }
        String targetUrl = WebConfig.url();
        boolean allowInsecure = WebConfig.allowInsecureWs();
        if (!WebConfig.isEndpointAllowed(targetUrl, allowInsecure)) {
            NpcAiLog.LOGGER.error("[webbridge] 已拒绝连接不安全的非回环明文 ws:// 地址 {}（请改用 wss:// 或显式配置 allow_insecure_ws=true）",
            targetUrl);
            return;
        }

        if (LISTENERS_REGISTERED.compareAndSet(false, true)) {
            ServerMessageEvents.CHAT_MESSAGE.register((PlayerChatMessage message, ServerPlayer sender, ChatType.Bound params) -> {
                if (!isReady() || suppressChatEcho) return;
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

            ServerTickEvents.END_SERVER_TICK.register(s -> {
                if (s != server) return;
                if (isReady() && s.getTickCount() % 200 == 0) sendHeartbeat();
                if (s.getTickCount() % 20 == 0) {
                    com.cowboymod.game.KRewardQueue.flush();
                    com.kghua.npcai.mailbridge.MailRewardQueue.flush();
                    com.kghua.npcai.match.MatchUploadQueue.flush();
                    com.kghua.npcai.block.CabinetBreakReporter.flush();
                }
            });
        }

        if (client != null) {
            client.close();
        }
        client = new WebSocketClient();
        if (reconnectPool != null) {
            reconnectPool.shutdownNow();
        }
        reconnectPool = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "webbridge-reconnect");
            t.setDaemon(true);
            return t;
        });
        reconnectDelayMs.set(0);
        scheduleConnect(0);
        NpcAiLog.LOGGER.info("[webbridge] 已启动，目标 {}", targetUrl);
    }

    public static void stop() {
        SESSION_EPOCH.incrementAndGet();
        resetSessionState();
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

    public static boolean isReady() {
        WebSocketClient c = client;
        return connected && c != null && c.isOpen() && handshakeGeneration == c.currentGeneration();
    }

    public static boolean peerSupportsAck(String capability) {
        return capability != null && peerAckCaps.contains(capability);
    }

    public static void send(JsonObject obj) {
        sendTracked(obj, null, null);
    }

    /**
     * Submits a message over an authenticated session; callers requiring persistence across async
     * socket errors should use {@link #sendTracked}.
     */
    public static boolean sendReliable(JsonObject obj) {
        return sendTracked(obj, null, err -> NpcAiLog.LOGGER.warn("[webbridge] 异步发送失败：{}", err == null ? "unknown" : err.toString()));
    }

    /**
     * Sends {@code obj} asynchronously once the WebSocket handshake is established and reports
     * the actual JDK {@code sendText} CompletableFuture completion back to the server main thread.
     *
     * @return false immediately if the bridge session is not ready; true if queued on transport.
     */
    public static boolean sendTracked(JsonObject obj, Runnable onSuccess, Consumer<Throwable> onFailure) {
        WebSocketClient c = client;
        MinecraftServer owner = server;
        long epoch = SESSION_EPOCH.get();
        if (obj == null || c == null || owner == null || !isReady()) return false;
        ConnectionScope scope = new ConnectionScope(owner, c, epoch, c.currentGeneration());
        if (!scope.matches(currentScope())) return false;
        CompletableFuture<Boolean> future = c.sendAsync(obj.toString());
        future.whenComplete((ok, err) -> marshalToMain(owner, scope, () -> {
            if (Boolean.TRUE.equals(ok) && err == null) {
                if (onSuccess != null) onSuccess.run();
            } else {
                Throwable cause = err != null ? err : new IllegalStateException("WebSocket send returned false");
                resetSessionState();
                c.close();
                try {
                    if (onFailure != null) onFailure.accept(cause);
                } finally {
                    scheduleReconnect();
                }
            }
        }));
        return true;
    }

    /**
     * Sends a response frame and executes {@code afterSent} after {@code sendText} future settles.
     */
    public static void sendWithCallback(JsonObject obj, Runnable afterSent) {
        WebSocketClient c = client;
        MinecraftServer owner = server;
        ConnectionScope scope = new ConnectionScope(owner, c, SESSION_EPOCH.get(),
            c == null ? -1L : c.currentGeneration());
        if (!scope.matches(currentScope())) return;
        if (obj == null || c == null || !c.isOpen()) {
            marshalToMain(owner, scope, afterSent);
            return;
        }
        c.sendAsync(obj.toString()).whenComplete((ok, err) ->
            marshalToMain(owner, scope, afterSent));
    }

    public static void addOnReady(Runnable hook) {
        if (hook != null && !ON_READY_HOOKS.contains(hook)) {
            ON_READY_HOOKS.add(hook);
        }
    }

    public static void addOnDisconnect(Runnable hook) {
        if (hook != null && !ON_DISCONNECT_HOOKS.contains(hook)) {
            ON_DISCONNECT_HOOKS.add(hook);
        }
    }

    private static String modVersion() {
        try {
            return FabricLoader.getInstance().getModContainer("western_cowboy")
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("");
        } catch (Throwable t) {
            return "";
        }
    }

    private static void resetSessionState() {
        connected = false;
        handshakeGeneration = -1L;
        peerAckCaps = Set.of();
        for (Runnable hook : ON_DISCONNECT_HOOKS) {
            try {
                hook.run();
            } catch (Throwable t) {
                NpcAiLog.LOGGER.warn("[webbridge] disconnect hook error: {}", t.toString());
            }
        }
    }

    private static void scheduleConnect(long delayMs) {
        ScheduledExecutorService pool = reconnectPool;
        MinecraftServer srv = server;
        WebSocketClient c = client;
        long epoch = SESSION_EPOCH.get();
        ConnectionScope scheduled = new ConnectionScope(srv, c, epoch, c == null ? -1L : c.currentGeneration());
        if (pool == null || pool.isShutdown() || srv == null || c == null) return;
        pool.schedule(() -> {
            if (!scheduled.matches(currentScope()) || connected) return;
            String url = WebConfig.url();
            if (!WebConfig.isEndpointAllowed(url, WebConfig.allowInsecureWs())) {
                NpcAiLog.LOGGER.error("[webbridge] 配置地址 {} 未启用 TLS 且未允许 allow_insecure_ws，停止连接", url);
                return;
            }
            long connectingGeneration = c.currentGeneration() + 1;
            try {
                c.connect(url, WebConfig.token(), new WebSocketClient.Listener() {
                    @Override
                    public void onOpen(long connGen) {
                        if (!owns(srv, c, epoch)) { c.close(); return; }
                        if (!new ConnectionScope(srv, c, epoch, connGen).matches(currentScope())) return;
                        JsonObject hello = new JsonObject();
                        hello.addProperty("type", "hello");
                        hello.addProperty("role", "mod");
                        hello.addProperty("token", WebConfig.token());
                        hello.addProperty("boot", BOOT_ID);
                        JsonArray caps = new JsonArray();
                        caps.add("trade.quantity");
                        caps.add("player.resolve");
                        caps.add("player.diag");
                        caps.add("game.match");
                        caps.add("match.sync");
                        caps.add(PlayerSyncView.COMMAND);
                        caps.add("skin.gift");
                        caps.add("skin.grant");
                        caps.add("skin.purchase");
                        caps.add("skin.burn");
                        caps.add("game.start");
                        caps.add("game.end");
                        caps.add("game.endAck");
                        caps.add("mail.rewardAck");
                        caps.add("kcard.reqId");
                        caps.add("map.authors");
                        hello.add("caps", caps);
                        hello.addProperty("version", modVersion());
                        JsonObject s = new JsonObject();
                        s.addProperty("server_id", WebConfig.serverId());
                        s.addProperty("name", WebConfig.serverName());
                        s.addProperty("description", WebConfig.serverDescription());
                        s.addProperty("address", WebConfig.serverAddress());
                        hello.add("server", s);
                        ConnectionScope scope = new ConnectionScope(srv, c, epoch, connGen);
                        c.sendAsync(hello.toString()).whenComplete((ok, err) -> {
                            if (err != null || !Boolean.TRUE.equals(ok)) {
                                marshalToMain(srv, scope, () -> {
                                    resetSessionState();
                                    c.close();
                                    NpcAiLog.LOGGER.warn("[webbridge] 握手发送失败，稍后重连");
                                    scheduleReconnect();
                                });
                            }
                        });
                        // An open socket without hello_ok must not stall all reliable queues forever.
                        if (!pool.isShutdown()) pool.schedule(() -> marshalToMain(srv, scope, () -> {
                            if (!connected) {
                                resetSessionState();
                                c.close();
                                NpcAiLog.LOGGER.warn("[webbridge] 握手确认超时，稍后重连");
                                scheduleReconnect();
                            }
                        }), 15, TimeUnit.SECONDS);
                    }

                    @Override
                    public void onText(long connGen, String text) {
                        ConnectionScope scope = new ConnectionScope(srv, c, epoch, connGen);
                        marshalToMain(srv, scope, () -> handleText(srv, scope, connGen, text));
                    }

                    @Override
                    public void onClose(long connGen) {
                        marshalToMain(srv, new ConnectionScope(srv, c, epoch, connGen), () -> {
                            resetSessionState();
                            c.close();
                            NpcAiLog.LOGGER.warn("[webbridge] 连接断开，稍后重连");
                            scheduleReconnect();
                        });
                    }

                    @Override
                    public void onError(long connGen, Throwable t) {
                        marshalToMain(srv, new ConnectionScope(srv, c, epoch, connGen), () -> {
                            resetSessionState();
                            c.close();
                            NpcAiLog.LOGGER.warn("[webbridge] 连接错误：{}", t == null ? "unknown" : t.toString());
                            scheduleReconnect();
                        });
                    }

                    @Override
                    public void onSendFailure(long connGen, Throwable t) {
                        NpcAiLog.LOGGER.warn("[webbridge] 发送异常：{}", t == null ? "unknown" : t.toString());
                    }
                });
            } catch (Exception e) {
                ConnectionScope failed = new ConnectionScope(srv, c, epoch, connectingGeneration);
                marshalToMain(srv, failed, () -> {
                    resetSessionState();
                    c.close();
                    NpcAiLog.LOGGER.warn("[webbridge] 连接失败：{}", e.toString());
                    scheduleReconnect();
                });
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private static void scheduleReconnect() {
        long current = reconnectDelayMs.get();
        long next = Math.min(Math.max(current * 2, BACKOFF_MIN_MS), BACKOFF_MAX_MS);
        reconnectDelayMs.set(next);
        scheduleConnect(next);
    }

    private static void handleText(MinecraftServer owner, ConnectionScope scope, long connGen, String text) {
        if (!scope.matches(currentScope())) return;
        try {
            JsonObject msg = JsonParser.parseString(text).getAsJsonObject();
            String type = msg.has("type") ? msg.get("type").getAsString() : "";
            switch (type) {
                case "hello_ok" -> {
                    connected = true;
                    handshakeGeneration = connGen;
                    peerAckCaps = parseAckCaps(msg);
                    reconnectDelayMs.set(BACKOFF_MIN_MS);
                    NpcAiLog.LOGGER.info("[webbridge] 已连接网站后端 (ackCaps={})", peerAckCaps.size());
                    sendHeartbeat();
                    for (Runnable hook : ON_READY_HOOKS) {
                        try {
                            hook.run();
                        } catch (Exception e) {
                            NpcAiLog.LOGGER.warn("[webbridge] onReady 回调异常：{}", e.toString());
                        }
                    }
                }
                case "req" -> {
                    if (!connected || handshakeGeneration != connGen) {
                        NpcAiLog.LOGGER.warn("[webbridge] 拒绝握手完成前收到的 req");
                        return;
                    }
                    CommandDispatcher.dispatch(owner, msg);
                }
                case "error" -> NpcAiLog.LOGGER.warn("[webbridge] 后端错误：{}", truncateForLog(text));
                default -> NpcAiLog.LOGGER.warn("[webbridge] 未知消息类型：{}", type);
            }
        } catch (Exception e) {
            NpcAiLog.LOGGER.error("[webbridge] 消息解析失败：{}", truncateForLog(text), e);
        }
    }

    private static Set<String> parseAckCaps(JsonObject helloOk) {
        Set<String> caps = new HashSet<>();
        readStringArray(helloOk, "caps", caps);
        readStringArray(helloOk, "ackEvents", caps);
        return Set.copyOf(caps);
    }

    private static void readStringArray(JsonObject root, String key, Set<String> out) {
        if (root == null || !root.has(key) || !root.get(key).isJsonArray()) {
            return;
        }
        for (JsonElement el : root.getAsJsonArray(key)) {
            if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                String s = el.getAsString().trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
    }

    static String truncateForLog(String text) {
        if (text == null) return "";
        if (text.length() <= MAX_LOG_TEXT_LEN) return text;
        return text.substring(0, MAX_LOG_TEXT_LEN) + "...(truncated,len=" + text.length() + ")";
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
        if (peerAckCaps.contains(PlayerSyncView.COMMAND)) hb.add("playerSync", PlayerSyncView.read(srv));
        send(hb);
    }

    private static boolean owns(MinecraftServer owner, WebSocketClient socket, long epoch) {
        return owner != null && owner == server && socket != null && socket == client
            && epoch == SESSION_EPOCH.get();
    }

    private static ConnectionScope currentScope() {
        WebSocketClient socket = client;
        return new ConnectionScope(server, socket, SESSION_EPOCH.get(),
            socket == null ? -1L : socket.currentGeneration());
    }

    private static void marshalToMain(MinecraftServer owner, ConnectionScope scope, Runnable task) {
        if (owner == null || scope == null || task == null) return;
        try {
            scope.dispatch(owner::execute, WebBridge::currentScope, task);
        } catch (Exception e) {
            NpcAiLog.LOGGER.debug("[webbridge] 主线程已停止，跳过投递任务: {}", e.toString());
        }
    }

    public static void forceReconnect() {
        SESSION_EPOCH.incrementAndGet();
        resetSessionState();
        reconnectDelayMs.set(0);
        WebSocketClient c = client;
        if (c != null) {
            // A connect already blocking in the reconnect executor must never resurrect this
            // config/session after close. Retire its entire client identity, not just its counter.
            client = new WebSocketClient();
            c.close();
        }
        scheduleConnect(100);
    }

    public static void suppressNextChatEcho() {
        suppressChatEcho = true;
    }

    public static void clearChatEchoSuppression() {
        suppressChatEcho = false;
    }
}
