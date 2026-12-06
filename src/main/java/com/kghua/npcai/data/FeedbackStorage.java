package com.kghua.npcai.data;

import com.kghua.npcai.NpcAiLog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class FeedbackStorage {
    private static Path dir() {
        return NpcAiPaths.resolve("fankui");
    }

    public static void save(String playerName, boolean anonymous, String content) {
        long timestamp = System.currentTimeMillis();
        String fileName = FeedbackEntry.makeFileName(playerName, timestamp);
        Path file = dir().resolve(fileName);
        FeedbackEntry entry = new FeedbackEntry(fileName, playerName, anonymous, content, timestamp);
        AtomicFiles.writeStringAsync(file, entry.toFileContent(), "feedback");
        NpcAiLog.LOGGER.info("Queued feedback write: {}", file);
    }

    public static List<FeedbackEntry> loadAll() {
        List<FeedbackEntry> result = new ArrayList<>();
        try {
            Path d = dir();
            if (!Files.exists(d)) return result;
            List<Path> files;
            try (var stream = Files.list(d)) {
                files = stream.filter(p -> p.toString().endsWith(".txt"))
                    .sorted(Comparator.comparingLong((Path p) -> p.toFile().lastModified()).reversed())
                    .toList();
            }
            for (Path file : files) {
                try {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    if (lines.size() >= 3) {
                        String playerName = lines.get(0);
                        boolean anonymous = playerName.equals("匿名玩家");
                        long timestamp = parseTimestamp(file.getFileName().toString());
                        String content = String.join("\n", lines.subList(2, lines.size()));
                        result.add(new FeedbackEntry(file.getFileName().toString(), anonymous ? "" : playerName, anonymous, content, timestamp));
                    }
                } catch (IOException e) {
                    NpcAiLog.LOGGER.warn("Failed to read feedback {}", file, e);
                }
            }
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to list feedback files", e);
        }
        return result;
    }

    public static List<FeedbackEntry> loadSince(long sinceTimestamp) {
        return loadAll().stream()
            .filter(e -> e.timestamp() > sinceTimestamp)
            .sorted(Comparator.comparingLong(FeedbackEntry::timestamp).reversed())
            .toList();
    }

    private static long parseTimestamp(String fileName) {
        try {
            int idx = fileName.indexOf('_');
            if (idx > 0) {
                return Long.parseLong(fileName.substring(0, idx));
            }
        } catch (NumberFormatException ignored) {
        }
        return 0;
    }
}
