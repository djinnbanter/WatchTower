package dev.mcstatus.watchtower.core.audit;

import com.google.gson.Gson;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Append-only JSONL audit trail for dashboard actions (watchtower/audit-log.jsonl). */
public final class AuditLog {
    public static final int MAX_ENTRIES = 2000;
    public static final int RETENTION_DAYS = 90;

    private static final Gson GSON = new Gson();
    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(AuditLog.class.getName());

    /** Test seam: when set, prune throws it. */
    static volatile IOException pruneFailureForTest;

    private AuditLog() {
    }

    /** Best effort: an audit write must never break the action it describes. A failure is held as a collection warning. */
    public static void append(Path auditPath, AuditEvent event) {
        if (auditPath == null || event == null) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(auditPath)) {
            // Auditing is not part of the action, so the action goes on. A warning keeps each failure visible.
            try {
                SafeFiles.append(auditPath, GSON.toJson(event) + System.lineSeparator());
            } catch (IOException | RuntimeException e) {
                CollectionWarnings.raise(RulebookText.say("text.common.audit_write_failed",
                        RulebookText.values("reason", reasonOf(e))));
                return;
            }
            try {
                prune(auditPath);
            } catch (IOException | RuntimeException e) {
                CollectionWarnings.raise(RulebookText.say("text.common.audit_prune_failed",
                        RulebookText.values("reason", reasonOf(e))));
            }
        }
    }

    /**
     * A short plain reason for the admin. The exception text can hold a full path, so it goes to the server log only.
     */
    private static String reasonOf(Exception e) {
        LOG.log(java.util.logging.Level.WARNING, "Audit log problem", e);
        if (e instanceof java.nio.file.AccessDeniedException) {
            return RulebookText.say("text.common.audit_reason_denied", java.util.Map.of());
        }
        if (e instanceof java.nio.file.NoSuchFileException || e instanceof java.io.FileNotFoundException) {
            return RulebookText.say("text.common.audit_reason_missing", java.util.Map.of());
        }
        if (e instanceof IOException) {
            return RulebookText.say("text.common.audit_reason_disk", java.util.Map.of());
        }
        return RulebookText.say("text.common.audit_reason_other", java.util.Map.of());
    }

    /** Reads every line. A byte that is not valid UTF-8 becomes a replacement character, so one bad byte stops nothing. */
    private static List<String> readLinesLenient(Path path) throws IOException {
        String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\r?\n", -1)) {
            lines.add(line);
        }
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    public static List<AuditEvent> read(Path auditPath, int limit) {
        if (auditPath == null || !Files.isRegularFile(auditPath)) {
            return List.of();
        }
        List<AuditEvent> parsed = new ArrayList<>();
        synchronized (WatchtowerPathLocks.lockFor(auditPath)) {
            try {
                for (String line : readLinesLenient(auditPath)) {
                    AuditEvent row = parseOrNull(line);
                    if (row != null) {
                        parsed.add(row);
                    }
                }
            } catch (IOException e) {
                return List.of();
            }
        }
        Collections.reverse(parsed);
        int cap = limit > 0 ? Math.min(limit, parsed.size()) : parsed.size();
        return List.copyOf(parsed.subList(0, cap));
    }

    private static void prune(Path auditPath) throws IOException {
        prune(auditPath, RETENTION_DAYS, MAX_ENTRIES);
    }

    /** Prunes {@code auditPath} in JSONL mode using explicit {@code retentionDays} (0 = keep until full) and {@code maxEntries}. */
    public static void prune(Path auditPath, int retentionDays, int maxEntries) throws IOException {
        IOException forced = pruneFailureForTest;
        if (forced != null) {
            throw forced;
        }
        if (auditPath == null || !Files.isRegularFile(auditPath)) {
            return;
        }
        List<String> lines = readLinesLenient(auditPath);
        Instant cutoff = retentionDays > 0 ? Instant.now().minus(retentionDays, ChronoUnit.DAYS) : null;
        int cap = Math.max(1, maxEntries);
        List<String> kept = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            AuditEvent row = parseOrNull(line);
            // A line that cannot be read is kept: it may be a row from a newer version or a half-written one.
            if (cutoff != null && row != null && isBefore(row.at(), cutoff)) {
                continue;
            }
            kept.add(line);
        }
        if (kept.size() > cap) {
            kept = new ArrayList<>(kept.subList(kept.size() - cap, kept.size()));
        }
        if (kept.size() == lines.size()) {
            return;
        }
        SafeFiles.writeString(auditPath, String.join(System.lineSeparator(), kept)
                + (kept.isEmpty() ? "" : System.lineSeparator()), Durability.SYNC);
    }

    /** Counts how many in-memory {@link AuditEvent} rows would be dropped under {@code retentionDays} and {@code maxEntries}. */
    public static int countWouldRemove(List<AuditEvent> rows, Instant now, int retentionDays, int maxEntries) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        Instant effectiveNow = now != null ? now : Instant.now();
        Instant cutoff = retentionDays > 0 ? effectiveNow.minus(retentionDays, ChronoUnit.DAYS) : null;
        int surviving = 0;
        for (AuditEvent row : rows) {
            if (cutoff != null && row != null && isBefore(row.at(), cutoff)) {
                continue;
            }
            surviving++;
        }
        int cap = Math.max(1, maxEntries);
        int kept = Math.min(surviving, cap);
        return Math.max(0, rows.size() - kept);
    }

    private static AuditEvent parseOrNull(String line) {
        if (line == null || line.isBlank()) {
            return null;
        }
        try {
            AuditEvent row = GSON.fromJson(line, AuditEvent.class);
            return row != null && row.event() != null ? row : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean isBefore(String isoInstant, Instant cutoff) {
        if (isoInstant == null) {
            return false;
        }
        try {
            return Instant.parse(isoInstant).isBefore(cutoff);
        } catch (RuntimeException e) {
            return false;
        }
    }
}
