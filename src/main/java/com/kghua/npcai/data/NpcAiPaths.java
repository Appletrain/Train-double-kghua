package com.kghua.npcai.data;

import com.kghua.npcai.NpcAiLog;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * World-scoped storage path resolver for all server-side {@code npctalltome} data.
 *
 * <p>Resolves to {@code <world>/npctalltome} while a server/world is running so singleplayer
 * saves stay isolated from each other. Performs a one-time idempotent migration from the
 * legacy instance-level {@code <gameDir>/npctalltome} directory on first bind.</p>
 */
public final class NpcAiPaths {
    private static final String DIR_NAME = "npctalltome";
    private static final String MIGRATED_MARKER = ".migrated_to_world";

    private static volatile Path worldRoot;
    private static volatile Path testRootOverride;
    private static final List<Runnable> RESET_HOOKS = new CopyOnWriteArrayList<>();

    private NpcAiPaths() {}

    public static void registerResetHook(Runnable hook) {
        if (hook != null) {
            RESET_HOOKS.add(hook);
        }
    }

    public static synchronized void bindServer(MinecraftServer server) {
        if (server == null) {
            return;
        }
        Path target = server.getWorldPath(LevelResource.ROOT).resolve(DIR_NAME).toAbsolutePath().normalize();
        if (target.equals(worldRoot)) {
            return;
        }
        worldRoot = target;
        resetCaches();
        migrateLegacyIfNeeded(target);
    }

    public static synchronized void unbindServer() {
        worldRoot = null;
        resetCaches();
    }

    public static synchronized void setTestRoot(Path dir) {
        testRootOverride = dir == null ? null : dir.toAbsolutePath().normalize();
        resetCaches();
    }

    public static boolean isTestRootSet() {
        return testRootOverride != null;
    }

    public static Path root() {
        Path override = testRootOverride;
        if (override != null) {
            return override;
        }
        Path world = worldRoot;
        if (world != null) {
            return world;
        }
        return FabricLoader.getInstance().getGameDir().resolve(DIR_NAME).toAbsolutePath().normalize();
    }

    public static Path resolve(String first, String... more) {
        Path base = root().resolve(first);
        for (String part : more) {
            base = base.resolve(part);
        }
        return base;
    }

    public static void resetCaches() {
        for (Runnable hook : RESET_HOOKS) {
            try {
                hook.run();
            } catch (Throwable t) {
                NpcAiLog.LOGGER.warn("Failed resetting world storage cache", t);
            }
        }
    }

    private static void migrateLegacyIfNeeded(Path targetWorldRoot) {
        Path legacyRoot = FabricLoader.getInstance().getGameDir().resolve(DIR_NAME).toAbsolutePath().normalize();
        migrateLegacyIfNeeded(legacyRoot, targetWorldRoot);
    }

    static void migrateLegacyIfNeeded(Path legacyRoot, Path targetWorldRoot) {
        if (legacyRoot.equals(targetWorldRoot) || !Files.isDirectory(legacyRoot)) {
            return;
        }
        Path marker = legacyRoot.resolve(MIGRATED_MARKER);
        if (Files.exists(marker)) {
            return;
        }
        // Reserve outside the old directory so a read-only source can still be associated
        // with its first world. Never overwrite an existing (even incomplete) reservation.
        Path pending = legacyRoot.resolveSibling("." + DIR_NAME + ".migration_pending");
        String owner = "migrating_to=" + targetWorldRoot + "\n";
        try {
            try {
                Files.writeString(pending, owner, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                        StandardOpenOption.SYNC);
            } catch (FileAlreadyExistsException exists) {
                if (!owner.equals(Files.readString(pending))) {
                    NpcAiLog.LOGGER.warn("Legacy npctalltome migration reserved elsewhere or incomplete: {}", pending);
                    return;
                }
            }
            if (Files.exists(marker)) return;
            Files.createDirectories(targetWorldRoot);
            try (var stream = Files.walk(legacyRoot)) {
                for (Path src : stream.toList()) {
                    Path rel = legacyRoot.relativize(src);
                    String relStr = rel.toString();
                    if (relStr.isEmpty() || relStr.equals(MIGRATED_MARKER)) {
                        continue;
                    }
                    Path dst = targetWorldRoot.resolve(rel);
                    if (Files.isDirectory(src)) {
                        Files.createDirectories(dst);
                    } else if (!Files.exists(dst)) {
                        // A restart skips published files, so never publish a partial copy.
                        Path tmp = Files.createTempFile(dst.getParent(), ".npc-migration-", ".tmp");
                        try {
                            Files.copy(src, tmp, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                            Files.move(tmp, dst);
                        } finally {
                            Files.deleteIfExists(tmp);
                        }
                    }
                }
            }
            AtomicFiles.writeString(marker, "migrated_to=" + targetWorldRoot + "\n");
            Files.deleteIfExists(pending);
            NpcAiLog.LOGGER.info("Migrated legacy npctalltome data from {} to {}", legacyRoot, targetWorldRoot);
        } catch (IOException | UncheckedIOException e) {
            NpcAiLog.LOGGER.error("Failed migrating legacy npctalltome data from {} to {}", legacyRoot, targetWorldRoot, e);
        }
    }
}
