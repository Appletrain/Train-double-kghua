package com.kghua.npcai.webbridge;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.CompletionStage;

/**
 * 极简 WebSocket 客户端封装（Java 21 内置 java.net.http，零新依赖）。
 * 回调运行在 HttpClient 线程上，调用方需自行 marshal 回主线程。
 */
public final class WebSocketClient {
    public interface Listener {
        void onOpen();
        void onText(String text);
        void onClose();
        void onError(Throwable t);
    }

    private final HttpClient http = HttpClient.newHttpClient();
    private volatile WebSocket socket;

    public void connect(String url, String token, Listener l) {
        http.newWebSocketBuilder()
            .header("Authorization", "Bearer " + token)
            .buildAsync(URI.create(url), new WebSocket.Listener() {
                @Override
                public void onOpen(WebSocket webSocket) {
                    socket = webSocket;
                    webSocket.request(1);
                    l.onOpen();
                }

                // 10-06 修复：JDK WebSocket 会把一条较大消息分多次 onText 送达（last=false … 最后一次 true，
                // 官方 javadoc 示例即要求累积）。必须攒到 last 才算整条，否则大帧（约几 KB 以上，如 289 项
                // 的 trade.repair ≈20KB）整个被当残缺 JSON 丢弃——表现为无 resp、无断连、命令静默失效。
                private final StringBuilder inbox = new StringBuilder();

                @Override
                public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                    inbox.append(data);
                    if (last) {
                        String msg = inbox.toString();
                        inbox.setLength(0);
                        l.onText(msg);
                    }
                    webSocket.request(1);
                    return null;
                }

                @Override
                public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                    l.onClose();
                    return null;
                }

                @Override
                public void onError(WebSocket webSocket, Throwable error) {
                    l.onError(error);
                }
            })
            .join();
    }

    public boolean isOpen() {
        return socket != null && !socket.isOutputClosed();
    }

    /** WebSocket.send* 线程安全：可从主线程或调度线程调用 */
    public void send(String json) {
        WebSocket s = socket;
        if (s != null && !s.isOutputClosed()) {
            s.sendText(json, true);
        }
    }

    public void close() {
        WebSocket s = socket;
        if (s != null) {
            s.abort();
        }
    }
}
