package dev.mcstatus.watchtower.core.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.collect.JsonSnapshotStore;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.live.LiveSeriesCodes;
import dev.mcstatus.watchtower.core.live.LiveSeriesRetention;
import dev.mcstatus.watchtower.core.live.PerformanceRollupWriter;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.storage.StorageSources.Source;

import dev.mcstatus.watchtower.core.fs.SafeFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Copies the database back into the eight JSON sources (spec 6.2, steps 2 to 6 and the step 7 rename).
 *
 * <p>Everything is written into {@code watchtower/.export-staging/} first and checked there. JSON files
 * already at a destination are moved to {@code .migration-backup/<stamp>-replaced/} before the staged
 * files move in, so nothing is overwritten. A failure puts everything back and discards the staging folder.
 */
public final class StorageExport {

    public static final String STAGING = ".export-staging";

    private static final Logger LOG = Logger.getLogger(StorageExport.class.getName());
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().create();
    private static final int LIVE_SAMPLE_INTERVAL_SEC = 1;
    private static final int LIVE_RETENTION_HOURS = 2160;
    private static final int ROLLUP_RETENTION_DAYS = 90;
    static final String LOW_DISK_BACKUP_LOG = "Skipped the backup before the export because the disk is low.";

    /**
     * @param totals      what each source holds, read back from the staged files
     * @param backup      the database backup, or null when it was skipped for low disk
     * @param disabledAs  always null here; the caller fills it in after {@link #disableDatabase}
     * @param replacedFolder where existing JSON files were moved, or null when none was in the way
     */
    public record Result(Map<Source, StorageImport.Totals> totals, Path backup, Path disabledAs, Path replacedFolder) {
    }

    private StorageExport() {
    }

    public static Result run(SqliteEngine engine, Path serverDir, Instant now, LongSupplier freeBytes,
            Consumer<Source> afterSourceWrite) throws StorageMoveException {
        Path root = WatchtowerFiles.root(serverDir);
        Path staging = root.resolve(STAGING);
        Source current = null;
        Mover mover = new Mover();
        try {
            discardStaging(root);
            Connection c = engine.connection();
            try (Statement st = c.createStatement()) {
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
            Path backup = backUp(engine, root, now, freeBytes);

            Files.createDirectories(staging);
            Map<Source, StorageImport.Totals> totals = new EnumMap<>(Source.class);
            for (Source s : Source.values()) {
                current = s;
                write(c, s, staging);
                StorageImport.Totals json = StorageImport.jsonTotalsAtRoot(staging, s);
                if (!json.equals(StorageImport.dbTotals(c, s))) {
                    throw new MismatchException(s);
                }
                verifyDocument(c, s, staging);
                totals.put(s, json);
                afterSourceWrite.accept(s);
            }
            current = null;

            Path replaced = mover.moveIn(serverDir, root, staging, now);
            deleteEmptyStaging(staging);
            return new Result(totals, backup, null, replaced);
        } catch (MismatchException e) {
            mover.rollBack();
            discardQuietly(root);
            throw new StorageMoveException("The copy of the " + e.source.plain()
                    + " did not match the database.", null);
        } catch (IOException | SQLException | RuntimeException e) {
            mover.rollBack();
            discardQuietly(root);
            String what = current == null ? "the records" : "the " + current.plain();
            throw new StorageMoveException("Copying " + what + " failed (" + StorageHealth.describe(e) + ").", e);
        }
    }

    /**
     * Renames the database and its side files out of the way. The name is {@code watchtower.db.disabled},
     * or {@code watchtower.db.disabled-<stamp>} when that name is taken. The engine must be closed first.
     */
    public static Path disableDatabase(Path watchtowerDir, Instant now) throws IOException {
        return disableDatabase(watchtowerDir, now, StorageExport::moveFile);
    }

    /** One rename, so a test can watch the order and cut the sequence short. */
    @FunctionalInterface
    interface FileMover {
        void move(Path from, Path to) throws IOException;
    }

    static Path disableDatabase(Path watchtowerDir, Instant now, FileMover mover) throws IOException {
        String base = WatchtowerFiles.DATABASE_FILENAME;
        String name = base + ".disabled";
        if (Files.exists(watchtowerDir.resolve(name))) {
            name = name + "-" + StorageImport.stamp(now);
        }
        Path target = watchtowerDir.resolve(name);
        // The main file moves first. A cut then leaves a -wal with no database, which the opener refuses
        // (ORPHAN_WAL). The other order could leave a database that opens and has lost what only its -wal held.
        List<Path[]> done = new java.util.ArrayList<>();
        try {
            Path main = watchtowerDir.resolve(base);
            mover.move(main, target);
            done.add(new Path[] {main, target});
            for (String suffix : List.of("-wal", "-shm")) {
                Path side = watchtowerDir.resolve(base + suffix);
                if (Files.exists(side)) {
                    Path to = watchtowerDir.resolve(name + suffix);
                    mover.move(side, to);
                    done.add(new Path[] {side, to});
                }
            }
        } catch (IOException | RuntimeException e) {
            for (int i = done.size() - 1; i >= 0; i--) {
                try {
                    mover.move(done.get(i)[1], done.get(i)[0]);
                } catch (IOException ignored) {
                    // the original failure is the one to report
                }
            }
            throw e;
        }
        return target;
    }

    /** Removes {@code .export-staging/}. It is WatchTower's own scratch folder; nothing else is touched. */
    public static void discardStaging(Path watchtowerDir) throws IOException {
        Path staging = watchtowerDir.resolve(STAGING);
        if (!Files.exists(staging)) {
            return;
        }
        List<Path> all;
        try (Stream<Path> walk = Files.walk(staging)) {
            all = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path p : all) {
            Files.deleteIfExists(p);
        }
    }

    private static void discardQuietly(Path root) {
        try {
            discardStaging(root);
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "WatchTower could not remove " + STAGING + " (" + StorageHealth.describe(e) + ").");
        }
    }

    private static void deleteEmptyStaging(Path staging) throws IOException {
        // The files have moved out; the folders they sat in are ours and empty.
        if (!Files.exists(staging)) {
            return;
        }
        List<Path> all;
        try (Stream<Path> walk = Files.walk(staging)) {
            all = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path p : all) {
            Files.delete(p);
        }
    }

    private static Path backUp(SqliteEngine engine, Path root, Instant now, LongSupplier freeBytes) throws IOException {
        Path target = root.resolve("backups").resolve("before-export-" + StorageImport.stamp(now) + ".db");
        if (SqliteBackup.backupTo(engine, target, freeBytes)) {
            return target;
        }
        LOG.warning(LOW_DISK_BACKUP_LOG);
        return null;
    }

    /**
     * Writes every source as the usual JSON files into {@code watchtowerDir}, for a reader that must not
     * touch the live database (the recovery CLI). It runs no write statement on {@code c}, takes no
     * backup, and checks and moves nothing.
     */
    public static void stage(Connection c, Path watchtowerDir) throws IOException, SQLException {
        Files.createDirectories(watchtowerDir);
        for (Source s : Source.values()) {
            write(c, s, watchtowerDir);
        }
    }

    // ---- writing one source into the staging folder ----

    private static void write(Connection c, Source source, Path staging) throws IOException, SQLException {
        switch (source) {
            case LIVE -> writeLive(c, staging);
            case ROLLUPS -> PerformanceRollupWriter.writeFile(staging.resolve(WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME),
                    ROLLUP_RETENTION_DAYS, SqliteRollupDao.rowsBetween(c, 0, Long.MAX_VALUE));
            case OPS -> JsonOpsStore.writeDocument(staging.resolve(WatchtowerFiles.OPS_CACHE_FILENAME),
                    SqliteOpsDao.load(c).document());
            case STATE -> StateFile.writeDocument(staging.resolve(WatchtowerFiles.STATE_FILENAME),
                    SqliteStateDao.load(c).document());
            case AUDIT -> writeAudit(c, staging);
            case INCIDENTS -> writeIncidents(c, staging);
            case REPORTS -> writeReports(c, staging);
            case SNAPSHOTS -> writeSnapshots(c, staging);
        }
    }

    private static void writeLive(Connection c, Path staging) throws IOException, SQLException {
        Map<String, List<LiveSeriesRetention.Point>> series = new LinkedHashMap<>();
        for (String name : LiveSeriesCodes.NAMES) {
            List<LiveSeriesRetention.Point> points = new ArrayList<>();
            for (SqliteLiveDao.LivePointRow row : SqliteLiveDao.allPointsForSeries(c, LiveSeriesCodes.code(name))) {
                points.add(new LiveSeriesRetention.Point(row.epochSec(), row.value()));
            }
            series.put(name, points);
        }
        JsonObject latest = new JsonObject();
        String stored = SqliteLiveDao.getMeta(c, "live_latest");
        if (stored != null && !stored.isBlank()) {
            try {
                latest = JsonParser.parseString(stored).getAsJsonObject();
            } catch (RuntimeException unreadable) {
                // the latest-values block is only a convenience; the next sample refills it
            }
        }
        LiveHistoryStore.writeSnapshot(staging.resolve(WatchtowerFiles.LIVE_HISTORY_FILENAME),
                new LiveHistoryStore.FlushSnapshot(LiveHistoryStore.SCHEMA, LIVE_SAMPLE_INTERVAL_SEC,
                        LIVE_RETENTION_HOURS, latest, series));
    }

    private static void writeAudit(Connection c, Path staging) throws IOException, SQLException {
        List<AuditEvent> oldestFirst = SqliteAuditDao.load(c);
        if (oldestFirst.isEmpty()) {
            return;
        }
        StringBuilder text = new StringBuilder();
        for (AuditEvent e : oldestFirst) {
            text.append(SqliteAuditDao.payload(e)).append(System.lineSeparator());
        }
        SafeFiles.writeString(staging.resolve(WatchtowerFiles.AUDIT_LOG_FILENAME), text.toString());
    }

    private static void writeIncidents(Connection c, Path staging) throws IOException, SQLException {
        List<SqliteIncidentDao.Row> rows = SqliteIncidentDao.load(c).newestFirst();
        if (rows.isEmpty()) {
            return;
        }
        Path dir = Files.createDirectories(staging.resolve(WatchtowerFiles.INCIDENTS_DIR));
        for (SqliteIncidentDao.Row row : rows) {
            Path file = dir.resolve(row.id() + ".json");
            SafeFiles.writeString(file, PRETTY.toJson(row.document()) + System.lineSeparator());
            Files.setLastModifiedTime(file, FileTime.fromMillis(row.modifiedAtMs()));
        }
    }

    private static void writeReports(Connection c, Path staging) throws IOException, SQLException {
        for (SqliteReportDao.Row row : SqliteReportDao.load(c)) {
            Path facts = staging.resolve(ReportNames.factsName(row.id()));
            SafeFiles.writeString(facts, row.facts());
            if (row.brief() != null) {
                SafeFiles.writeString(staging.resolve(ReportNames.briefName(row.id())), row.brief());
            }
            Files.setLastModifiedTime(facts, FileTime.fromMillis(row.modifiedAtMs()));
        }
    }

    private static void writeSnapshots(Connection c, Path staging) throws IOException, SQLException {
        JsonSnapshotStore store = new JsonSnapshotStore(staging);
        for (SqliteSnapshotDao.Row row : SqliteSnapshotDao.load(c)) {
            store.write(row.name(), row.payload());
            Path file = staging.resolve("snapshot".equals(row.name())
                    ? WatchtowerFiles.SNAPSHOT_FILENAME : WatchtowerFiles.PLATFORM_FILENAME);
            try {
                Files.setLastModifiedTime(file, FileTime.from(Instant.parse(row.updatedAt())));
            } catch (RuntimeException unparseable) {
                // the file keeps the time it was written; the document's own polled_at still wins on read
            }
        }
    }

    /** The two documents are compared whole; a matching count alone would let a changed field through. */
    private static void verifyDocument(Connection c, Source source, Path staging) throws IOException, SQLException {
        if (source == Source.OPS) {
            if (!OpsCacheReader.load(staging.resolve(WatchtowerFiles.OPS_CACHE_FILENAME))
                    .equals(SqliteOpsDao.load(c).document())) {
                throw new MismatchException(source);
            }
        } else if (source == Source.STATE) {
            if (!StateFile.loadReadOnly(staging.resolve(WatchtowerFiles.STATE_FILENAME))
                    .equals(SqliteStateDao.load(c).document())) {
                throw new MismatchException(source);
            }
        }
    }

    private static final class MismatchException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient Source source;

        MismatchException(Source source) {
            super("mismatch", null, false, false);
            this.source = source;
        }
    }

    // ---- step 6: move aside, move in, and undo on failure ----

    private record Step(Path from, Path to) {
    }

    private static final class Mover {
        private final List<Step> asideDone = new ArrayList<>();
        private final List<Step> placedDone = new ArrayList<>();

        Path moveIn(Path serverDir, Path root, Path staging, Instant now) throws IOException {
            Path replacedFolder = root.resolve(".migration-backup").resolve(StorageImport.stamp(now) + "-replaced");
            boolean anyAside = false;
            for (Path existing : StorageSources.existingPaths(serverDir)) {
                Path target = replacedFolder.resolve(root.relativize(existing));
                Files.createDirectories(target.getParent());
                moveFile(existing, target);
                asideDone.add(new Step(existing, target));
                anyAside = true;
            }
            List<Path> staged;
            try (Stream<Path> walk = Files.walk(staging)) {
                staged = walk.filter(Files::isRegularFile).sorted().toList();
            }
            for (Path file : staged) {
                Path dest = root.resolve(staging.relativize(file));
                Files.createDirectories(dest.getParent());
                moveFile(file, dest);
                placedDone.add(new Step(file, dest));
            }
            return anyAside ? replacedFolder : null;
        }

        /** Best effort: put placed files back into staging and the moved-aside files back where they were. */
        void rollBack() {
            for (int i = placedDone.size() - 1; i >= 0; i--) {
                Step s = placedDone.get(i);
                try {
                    Files.createDirectories(s.from().getParent());
                    moveFile(s.to(), s.from());
                } catch (IOException | RuntimeException e) {
                    LOG.log(Level.WARNING, "WatchTower could not undo the export move of " + s.to().getFileName() + ".");
                }
            }
            for (int i = asideDone.size() - 1; i >= 0; i--) {
                Step s = asideDone.get(i);
                try {
                    Files.createDirectories(s.from().getParent());
                    moveFile(s.to(), s.from());
                } catch (IOException | RuntimeException e) {
                    LOG.log(Level.WARNING, "WatchTower could not put back " + s.from().getFileName() + ".");
                }
            }
        }
    }

    private static void moveFile(Path from, Path to) throws IOException {
        SafeFiles.move(from, to);
    }
}
