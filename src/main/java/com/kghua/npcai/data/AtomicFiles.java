package com.kghua.npcai.data;

import com.kghua.npcai.NpcAiLog;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Atomic file write helper with optional single-thread ordered off-tick persistence.
 * Writes go to a sibling temporary file and atomically replace the target.
 */
public final class AtomicFiles {
    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "npcai-io");
        t.setDaemon(true);
        return t;
    });

    private AtomicFiles() {}

    public static void writeString(Path target, String content) throws IOException {
        writeBytes(target, content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8));
    }

    public static void writeBytes(Path target, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path dir = parent != null ? parent : Path.of(".");
        Path tmp = Files.createTempFile(dir, target.getFileName().toString() + "-", ".tmp");
        try {
            Files.write(tmp, bytes);
            moveAtomicReplace(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public static void writeNbt(Path target, CompoundTag tag) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path dir = parent != null ? parent : Path.of(".");
        Path tmp = Files.createTempFile(dir, target.getFileName().toString() + "-", ".tmp");
        try {
            NbtIo.write(tag, tmp);
            moveAtomicReplace(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public static CompletableFuture<Void> writeStringAsync(Path target, String content, String context) {
        return submitIo(() -> {
            try {
                writeString(target, content);
            } catch (IOException e) {
                NpcAiLog.LOGGER.error("Async write failed ({}): {}", context, target, e);
            }
        });
    }

    public static CompletableFuture<Void> submitIo(Runnable task) {
        if (task == null) {
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.runAsync(task, IO_EXECUTOR);
    }

    /**
     * Drains all currently queued async I/O tasks on server shutdown before unbinding world paths.
     */
    public static void flushAsync() {
        try {
            CompletableFuture.runAsync(() -> {}, IO_EXECUTOR).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            NpcAiLog.LOGGER.warn("Timed out draining async storage writes", e);
        }
    }

    private static void moveAtomicReplace(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
