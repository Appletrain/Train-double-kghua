package com.kghua.npcai.webbridge;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe WebSocket client wrapper (Java 21 java.net.http):
 * - Generation-tagged listeners so stale sockets cannot corrupt newer sessions.
 * - Serialized outbound text queue so JDK 21 sendText never throws "Send pending".
 * - Future result propagation for async send failures.
 * - Bounded inbound frame accumulation to prevent memory exhaustion.
 */
public final class WebSocketClient {
    public static final int MAX_INBOUND_CHARS = 2 * 1024 * 1024;
    private static final long CONNECT_TIMEOUT_SECONDS = 15L;

    public interface Listener {
        void onOpen(long generation);
        void onText(long generation, String text);
        void onClose(long generation);
        void onError(long generation, Throwable t);
        default void onSendFailure(long generation, Throwable t) {}
    }

    private static final HttpClient SHARED_HTTP = HttpClient.newHttpClient();
    private final Object sendLock = new Object();
    private final AtomicLong generation = new AtomicLong(0);
    private CompletableFuture<Boolean> sendTail = CompletableFuture.completedFuture(true);
    private volatile WebSocket socket;
    private volatile Listener activeListener;
    private volatile long openGeneration = -1L;

    public long currentGeneration() {
        return generation.get();
    }

    public long connect(String url, String token, Listener l) {
        final long connGen = generation.incrementAndGet();
        this.activeListener = l;
        this.openGeneration = -1L;
        WebSocket previous = this.socket;
        this.socket = null;
        if (previous != null) {
            try {
                previous.abort();
            } catch (Throwable ignored) {
            }
        }
        synchronized (sendLock) {
            sendTail = CompletableFuture.completedFuture(true);
        }

        SHARED_HTTP.newWebSocketBuilder()
            .header("Authorization", "Bearer " + token)
            .buildAsync(URI.create(url), new WebSocket.Listener() {
                private final StringBuilder inbox = new StringBuilder();
                private boolean overflowed = false;

                @Override
                public void onOpen(WebSocket webSocket) {
                    if (generation.get() != connGen) {
                        webSocket.abort();
                        return;
                    }
                    socket = webSocket;
                    openGeneration = connGen;
                    webSocket.request(1);
                    if (l != null) {
                        l.onOpen(connGen);
                    }
                }

                @Override
                public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                    if (generation.get() != connGen) {
                        webSocket.abort();
                        return null;
                    }
                    if (overflowed) {
                        if (last) {
                            overflowed = false;
                            inbox.setLength(0);
                        }
                        webSocket.request(1);
                        return null;
                    }
                    if (inbox.length() + data.length() > MAX_INBOUND_CHARS) {
                        overflowed = true;
                        inbox.setLength(0);
                        if (l != null) {
                            l.onError(connGen, new IllegalStateException(
                                "WebSocket inbound frame exceeded " + MAX_INBOUND_CHARS + " chars"));
                        }
                        webSocket.abort();
                        return null;
                    }
                    inbox.append(data);
                    if (last) {
                        String msg = inbox.toString();
                        inbox.setLength(0);
                        if (l != null) {
                            l.onText(connGen, msg);
                        }
                    }
                    webSocket.request(1);
                    return null;
                }

                @Override
                public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                    if (generation.get() == connGen && l != null) {
                        l.onClose(connGen);
                    }
                    return null;
                }

                @Override
                public void onError(WebSocket webSocket, Throwable error) {
                    if (generation.get() == connGen && l != null) {
                        l.onError(connGen, error);
                    }
                }
            })
            .orTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .join();
        return connGen;
    }

    public boolean isOpen() {
        return socket != null && !socket.isOutputClosed() && openGeneration == generation.get();
    }

    public CompletableFuture<Boolean> sendAsync(String json) {
        if (json == null) {
            return CompletableFuture.completedFuture(false);
        }
        final long expectedGen = generation.get();
        WebSocket current = socket;
        if (current == null || current.isOutputClosed() || openGeneration != expectedGen) {
            return CompletableFuture.completedFuture(false);
        }
        synchronized (sendLock) {
            CompletableFuture<Boolean> next = sendTail.handle((ignored, err) -> null)
                .thenCompose(ignored -> {
                    WebSocket live = socket;
                    if (live == null || live.isOutputClosed() || generation.get() != expectedGen) {
                        return CompletableFuture.completedFuture(false);
                    }
                    try {
                        return live.sendText(json, true)
                            .thenApply(ws -> true)
                            .exceptionally(ex -> {
                                Listener listener = activeListener;
                                if (listener != null && generation.get() == expectedGen) {
                                    listener.onSendFailure(expectedGen, ex);
                                }
                                return false;
                            });
                    } catch (Throwable t) {
                        Listener listener = activeListener;
                        if (listener != null && generation.get() == expectedGen) {
                            listener.onSendFailure(expectedGen, t);
                        }
                        return CompletableFuture.completedFuture(false);
                    }
                });
            sendTail = next;
            return next;
        }
    }

    public void send(String json) {
        sendAsync(json);
    }

    public void close() {
        generation.incrementAndGet();
        openGeneration = -1L;
        activeListener = null;
        WebSocket s = socket;
        socket = null;
        if (s != null) {
            try {
                s.abort();
            } catch (Throwable ignored) {
            }
        }
    }
}
