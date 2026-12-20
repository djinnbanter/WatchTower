package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.util.Times;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Moves a damaged {@code watchtower.db} aside into {@code watchtower/corrupt-quarantine/<yyyy-MM-dd_HH-mm-ss>/}
 * (spec A3). A folder without {@code resolved.txt} is pending; a recovery action marks it resolved. Nothing in a
 * quarantine folder is ever deleted.
 */
final class StorageQuarantine {

    static final String DIR = "corrupt-quarantine";
    static final String REASON_FILE = "reason.txt";
    static final String RESOLVED_FILE = "resolved.txt";

    private static final DateTimeFormatter FOLDER_NAME = Times.pattern("yyyy-MM-dd_HH-mm-ss");

    /** A quarantine folder still waiting for a recovery action, and the time it was made. */
    record Pending(Path folder, Instant since) {
    }

    /** Moves one file; a seam so tests can make a move fail. */
    interface Mover {
        void move(Path from, Path to) throws IOException;
    }

    static final Mover DEFAULT_MOVER = (from, to) -> SafeFiles.move(from, to, Durability.SYNC);

    /** Test seam: replaced to make a move fail; always {@link #DEFAULT_MOVER} in production. */
    static volatile Mover mover = DEFAULT_MOVER;

    private StorageQuarantine() {
    }

    /**
     * Moves {@code watchtower.db} and its {@code -wal} and {@code -shm} files (when present) into a new
     * quarantine folder, after writing {@code reason.txt}: one line with the reason and the ISO time.
     *
     * <p>When {@code reason.txt} cannot be written or {@code watchtower.db} cannot be moved, the folder this call
     * made is removed again and the error is thrown: nothing is pending, so the next boot checks the file again.
     * A {@code -wal} or {@code -shm} file that cannot be moved is renamed in place to
     * {@code <name>.quarantined-<folder name>}; when that fails too the error is thrown, and the main file stays in
     * the pending folder, so the next boot does not open a fresh database beside the old side file.
     */
    static Path quarantine(Path serverDir, String reason, Instant now) throws IOException {
        Path root = WatchtowerFiles.root(serverDir).resolve(DIR);
        Files.createDirectories(root);
        String base = FOLDER_NAME.format(now.atZone(Times.displayZone()));
        Path folder = null;
        for (int n = 1; folder == null; n++) {
            Path candidate = root.resolve(n == 1 ? base : base + "-" + n);
            try {
                Files.createDirectory(candidate);
                folder = candidate;
            } catch (FileAlreadyExistsException taken) {
                // a quarantine in the same second: try the next suffix
            }
        }
        Path database = WatchtowerFiles.database(serverDir);
        Path reasonFile = folder.resolve(REASON_FILE);
        try {
            String line = oneLine(reason) + " " + now;
            SafeFiles.writeString(reasonFile, line + System.lineSeparator(), Durability.SYNC);
            if (Files.exists(database)) {
                mover.move(database, folder.resolve(database.getFileName()));
            }
        } catch (IOException | RuntimeException e) {
            removeEmpty(folder, reasonFile, e);
            throw e;
        }
        for (String suffix : new String[] {"-wal", "-shm"}) {
            Path file = database.resolveSibling(database.getFileName() + suffix);
            if (Files.exists(file)) {
                try {
                    mover.move(file, folder.resolve(file.getFileName()));
                } catch (IOException moveFailed) {
                    // A side file left at its live name would be adopted by the next database made here.
                    // Rename it where it is; if that fails too, the quarantine has failed.
                    // Named after this call's folder, which carries the same-second suffix, so two quarantines
                    // in one second do not rename to the same name.
                    Path renamed = file.resolveSibling(file.getFileName() + ".quarantined-" + folder.getFileName());
                    try {
                        mover.move(file, renamed);
                        note(reasonFile, "renamed in place: " + file.getFileName() + " to " + renamed.getFileName());
                    } catch (IOException renameFailed) {
                        note(reasonFile, "left at its live name: " + file.getFileName()
                                + " could not be moved or renamed");
                        IOException stuck = new IOException("could not move or rename " + file.getFileName()
                                + " (" + oneLine(renameFailed.getMessage()) + ")", renameFailed);
                        stuck.addSuppressed(moveFailed);
                        throw stuck;
                    }
                }
            }
        }
        return folder;
    }

    /** Adds one line to {@code reason.txt}. The first line stays the reason and the time. Best effort. */
    private static void note(Path reasonFile, String line) {
        try {
            SafeFiles.append(reasonFile, line + System.lineSeparator());
        } catch (IOException ignored) {
            // the quarantine itself matters more than its note
        }
    }

    /** Removes the folder a failed quarantine made, so it does not count as pending. */
    private static void removeEmpty(Path folder, Path reasonFile, Exception cause) {
        try {
            Files.deleteIfExists(reasonFile);
            Files.deleteIfExists(folder);
        } catch (IOException cleanup) {
            cause.addSuppressed(cleanup);
        }
    }

    /** The newest quarantine folder without {@code resolved.txt}, if any. */
    static Optional<Pending> pending(Path serverDir) {
        return pendingFolders(serverDir).stream().max(Comparator.comparing(Pending::since)
                .thenComparing(p -> suffixNumber(p.folder())));
    }

    /** Writes {@code resolved.txt}, naming {@code action}, in every pending quarantine folder. */
    static void markResolved(Path serverDir, String action) throws IOException {
        String line = oneLine(action) + " " + Instant.now() + System.lineSeparator();
        for (Pending p : pendingFolders(serverDir)) {
            SafeFiles.writeString(p.folder().resolve(RESOLVED_FILE), line, Durability.SYNC);
        }
    }

    private static List<Pending> pendingFolders(Path serverDir) {
        Path root = WatchtowerFiles.root(serverDir).resolve(DIR);
        List<Pending> out = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        try (Stream<Path> children = Files.list(root)) {
            for (Path folder : (Iterable<Path>) children::iterator) {
                if (Files.isDirectory(folder) && !Files.exists(folder.resolve(RESOLVED_FILE))) {
                    out.add(new Pending(folder, since(folder)));
                }
            }
        } catch (IOException e) {
            // an unreadable quarantine root counts as no pending folder
        }
        return out;
    }

    /** The time on the last word of the first line of {@code reason.txt}; the folder's modified time when that cannot be read. */
    private static Instant since(Path folder) {
        try {
            String line = Files.readString(folder.resolve(REASON_FILE), StandardCharsets.UTF_8).strip()
                    .lines().findFirst().orElse("").strip();
            return Instant.parse(line.substring(line.lastIndexOf(' ') + 1));
        } catch (IOException | DateTimeParseException e) {
            try {
                return Files.getLastModifiedTime(folder).toInstant();
            } catch (IOException ignored) {
                return Instant.EPOCH;
            }
        }
    }

    private static int suffixNumber(Path folder) {
        String name = folder.getFileName().toString();
        int baseLength = "yyyy-MM-dd_HH-mm-ss".length();
        if (name.length() > baseLength + 1 && name.charAt(baseLength) == '-') {
            try {
                return Integer.parseInt(name.substring(baseLength + 1));
            } catch (NumberFormatException ignored) {
                // no suffix
            }
        }
        return 1;
    }

    private static String oneLine(String text) {
        return text == null ? "unknown" : text.replaceAll("\\R", " ").strip();
    }
}
