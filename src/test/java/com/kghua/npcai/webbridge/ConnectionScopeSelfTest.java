package com.kghua.npcai.webbridge;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Exercises WebBridge's production queue gate for both inbound and send-completion callbacks. */
public final class ConnectionScopeSelfTest {
    public static void main(String[] args) {
        Object world = new Object(), socket = new Object();
        ConnectionScope first = new ConnectionScope(world, socket, 1, 1);
        AtomicReference<ConnectionScope> current = new AtomicReference<>(first);
        List<Runnable> queued = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        for (ConnectionScope replacement : List.of(
                new ConnectionScope(new Object(), socket, 1, 1),
                new ConnectionScope(world, new Object(), 1, 1),
                new ConnectionScope(world, socket, 2, 1),
                new ConnectionScope(world, socket, 1, 2),
                new ConnectionScope(new Object(), new Object(), 2, 1))) {
            current.set(first);
            first.dispatch(queued::add, current::get, calls::incrementAndGet);
            first.dispatch(queued::add, current::get, calls::incrementAndGet);
            current.set(replacement);
            queued.forEach(Runnable::run);
            queued.clear();
            check(calls.get() == 0, "old ownership ran queued inbound/send completion");
            first.dispatch(queued::add, current::get, calls::incrementAndGet);
            check(queued.isEmpty(), "stale callback was queued");
        }
        current.set(first);
        try {
            first.dispatch(task -> { throw new RejectedExecutionException("server stopped"); },
                current::get, calls::incrementAndGet);
            throw new AssertionError("expected executor rejection");
        } catch (RejectedExecutionException expected) { }
        check(calls.get() == 0, "rejected task ran on network fallback");
        first.dispatch(queued::add, current::get, calls::incrementAndGet);
        queued.remove(0).run();
        check(calls.get() == 1, "current callback was not executed exactly once");
        System.out.println("ConnectionScopeSelfTest passed");
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
