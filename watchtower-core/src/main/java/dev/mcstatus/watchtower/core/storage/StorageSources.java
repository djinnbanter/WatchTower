package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** The eight kinds of JSON records the database replaces, and where they sit on disk. */
public final class StorageSources {

    /** The order is the order the import copies them in. */
    public enum Source {
        LIVE("chart history"),
        ROLLUPS("performance history"),
        OPS("issues and reports cache"),
        STATE("saved state"),
        AUDIT("audit log"),
        INCIDENTS("incidents"),
        REPORTS("reports"),
        SNAPSHOTS("snapshots");

        private final String plain;

        Source(String plain) {
            this.plain = plain;
        }

        /** Name for a sentence shown to the admin. */
        public String plain() {
            return plain;
        }
    }

    private StorageSources() {
    }

    /** Where the source lives. Report files are listed from disk; the others are fixed names that may not exist. */
    public static List<Path> paths(Path serverDir, Source source) {
        Path root = WatchtowerFiles.root(serverDir);
        return switch (source) {
            case LIVE -> List.of(root.resolve(WatchtowerFiles.LIVE_HISTORY_FILENAME),
                    root.resolve(WatchtowerFiles.LIVE_HISTORY_TAIL_FILENAME));
            case ROLLUPS -> List.of(root.resolve(WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME));
            case OPS -> List.of(root.resolve(WatchtowerFiles.OPS_CACHE_FILENAME));
            case STATE -> List.of(root.resolve(WatchtowerFiles.STATE_FILENAME));
            case AUDIT -> List.of(root.resolve(WatchtowerFiles.AUDIT_LOG_FILENAME));
            case INCIDENTS -> List.of(root.resolve(WatchtowerFiles.INCIDENTS_DIR));
            case REPORTS -> reportFiles(root);
            case SNAPSHOTS -> List.of(root.resolve(WatchtowerFiles.SNAPSHOT_FILENAME),
                    root.resolve(WatchtowerFiles.PLATFORM_FILENAME));
        };
    }

    /** Every path of every source that exists now. */
    public static List<Path> existingPaths(Path serverDir) {
        List<Path> out = new ArrayList<>();
        for (Source s : Source.values()) {
            for (Path p : paths(serverDir, s)) {
                if (Files.exists(p)) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    /** Bytes the eight sources take on disk. A folder counts everything below it. */
    public static long totalBytes(Path serverDir) {
        long total = 0;
        for (Path p : existingPaths(serverDir)) {
            total += sizeOf(p);
        }
        return total;
    }

    private static long sizeOf(Path p) {
        try {
            if (Files.isRegularFile(p)) {
                return Files.size(p);
            }
            if (!Files.isDirectory(p)) {
                return 0;
            }
            try (Stream<Path> walk = Files.walk(p)) {
                long sum = 0;
                for (Path f : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                    sum += Files.size(f);
                }
                return sum;
            }
        } catch (IOException e) {
            return 0;
        }
    }

    private static List<Path> reportFiles(Path root) {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        try (Stream<Path> list = Files.list(root)) {
            list.filter(Files::isRegularFile).sorted().forEach(p -> {
                String name = p.getFileName().toString();
                boolean facts = name.startsWith(WatchtowerFiles.FACTS_PREFIX) && name.endsWith(".json");
                boolean brief = name.startsWith(WatchtowerFiles.BRIEF_PREFIX) && name.endsWith(".txt");
                if (facts || brief) {
                    out.add(p);
                }
            });
        } catch (IOException e) {
            return out;
        }
        return out;
    }
}
