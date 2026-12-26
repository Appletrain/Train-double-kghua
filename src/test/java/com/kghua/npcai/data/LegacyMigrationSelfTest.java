package com.kghua.npcai.data;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class LegacyMigrationSelfTest {
    public static void run(Path root) throws IOException {
        Path legacy = Files.createDirectories(root.resolve("npctalltome"));
        Path first = root.resolve("first/npctalltome");
        Path second = root.resolve("second/npctalltome");
        String ledger = "settlement_ledger.json";
        Files.writeString(legacy.resolve(ledger), "old");
        Files.writeString(legacy.resolve("titles.json"), "old");

        // Fail after reserving the first world. A different world cannot take over.
        Files.writeString(first.getParent(), "blocked");
        NpcAiPaths.migrateLegacyIfNeeded(legacy, first);
        Files.delete(first.getParent());
        NpcAiPaths.migrateLegacyIfNeeded(legacy, second);
        if (Files.exists(second)) throw new AssertionError("Another world claimed a pending migration");

        Files.createDirectories(first);
        Files.writeString(first.resolve("titles.json"), "current");
        NpcAiPaths.migrateLegacyIfNeeded(legacy, first);
        if (!"old".equals(Files.readString(first.resolve(ledger)))
                || !"current".equals(Files.readString(first.resolve("titles.json")))) {
            throw new AssertionError("Resume must copy missing files and preserve current world data");
        }
        if (!Files.isRegularFile(legacy.resolve(".migrated_to_world"))) throw new AssertionError("Missing marker");
        NpcAiPaths.migrateLegacyIfNeeded(legacy, second);
        if (Files.exists(second)) throw new AssertionError("Replayed a completed migration");
    }
}
