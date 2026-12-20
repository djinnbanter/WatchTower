package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.util.Times;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditLog;
import dev.mcstatus.watchtower.core.collect.JsonSnapshotStore;
import dev.mcstatus.watchtower.core.incident.IncidentReader;
import dev.mcstatus.watchtower.core.live.LiveHistoryFiles;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.live.LiveSeriesCodes;
import dev.mcstatus.watchtower.core.live.LiveSeriesRetention;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.report.JsonReportStore;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.ReportRef;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.storage.StorageSources.Source;

import dev.mcstatus.watchtower.core.fs.SafeFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Copies the eight JSON sources into a database. The JSON files are only read here; they are moved aside
 * by a later step, after {@link #META_DONE} is written.
 *
 * <p>Each source is read through the same adapter JSON mode uses, so the copy holds what the dashboard
 * would have shown. A source that cannot be read is skipped, recorded in {@link #META_SKIPPED}, and left
 * where it is. Every source is checked against what was read before the next one starts.
 */
public final class StorageImport {

    public static final String META_STARTED = "import_started_at";
    public static final String META_SKIPPED = "import_skipped";
    public static final String META_DONE = "imported_from_json_at";

    private static final long MIB = 1024L * 1024L;
    private static final Gson GSON = new Gson();

    /** A file the import could not read. {@code file} is relative to the watchtower folder, forward slashes. */
    public record Skipped(String file, String reason) {
    }

    public record Totals(long count, String first, String last) {
    }

    public record Result(Map<Source, Totals> totals, List<Skipped> skipped, List<Path> imported) {
    }

    @FunctionalInterface
    private interface SqlAction {
        void run(Connection c) throws SQLException;
    }

    /** One source, read and ready: what it holds, what could not be read, and how to write and check it. */
    private record Prepared(Totals totals, List<Skipped> skipped, SqlAction write, SqlAction verify) {
    }

    private StorageImport() {
    }

    /** Fails before any database file is made when the disk cannot hold a second copy of the records. */
    /** True when the watchtower folder already holds records saved as JSON by an earlier version (StorageEngineKind.forServer). */
    public static boolean jsonRecordsExist(Path serverDir) {
        return Files.isRegularFile(WatchtowerFiles.opsCache(serverDir))
                || Files.isRegularFile(WatchtowerFiles.state(serverDir))
                || Files.isRegularFile(WatchtowerFiles.liveHistory(serverDir))
                || Files.isRegularFile(WatchtowerFiles.performanceRollups(serverDir));
    }

    public static void checkDisk(Path serverDir, long freeBytes) throws StorageMoveException {
        long need = 2 * StorageSources.totalBytes(serverDir);
        if (freeBytes < need) {
            long needMb = (need + MIB - 1) / MIB;
            long hasMb = freeBytes / MIB;
            throw new StorageMoveException("The disk is too full to copy the records. WatchTower needs "
                    + needMb + " MB free and has " + hasMb + " MB.", null);
        }
    }

    /**
     * Copies every source, one at a time. {@code afterSourceCommit} runs once each source is written and
     * checked; a test uses it to stop the import part way.
     */
    public static Result run(Connection c, Path serverDir, Instant now, Consumer<Source> afterSourceCommit)
            throws StorageMoveException {
        Source current = null;
        try {
            c.setAutoCommit(true);
            SqliteLiveDao.putMeta(c, META_STARTED, now.toString());
            Map<Source, Totals> totals = new EnumMap<>(Source.class);
            List<Skipped> skipped = new ArrayList<>();
            List<Path> imported = new ArrayList<>();
            for (Source s : Source.values()) {
                current = s;
                Prepared p = prepare(serverDir, s, now);
                p.write().run(c);
                p.verify().run(c);
                Totals db = dbTotals(c, s);
                if (!db.equals(p.totals())) {
                    throw new MismatchException(s);
                }
                totals.put(s, p.totals());
                skipped.addAll(p.skipped());
                collectImported(serverDir, s, p.skipped(), imported);
                afterSourceCommit.accept(s);
            }
            current = null;
            JsonArray marks = new JsonArray();
            for (Skipped k : skipped) {
                marks.add(GSON.toJsonTree(k));
            }
            SqliteLiveDao.putMeta(c, META_SKIPPED, marks.toString());
            SqliteLiveDao.putMeta(c, META_DONE, now.toString());
            return new Result(totals, List.copyOf(skipped), List.copyOf(imported));
        } catch (MismatchException e) {
            throw new StorageMoveException("The copy of the " + e.source.plain()
                    + " did not match the JSON files.", null);
        } catch (SQLException | RuntimeException e) {
            String what = current == null ? "the records" : "the " + current.plain();
            throw new StorageMoveException("Copying " + what + " failed (" + StorageHealth.describe(e) + ").", e);
        }
    }

    public static final String META_CHART_BACKFILL = "chart_history_backfilled_at";

    /** Chart points and minute rows copied back by {@link #backfillChartHistory}. */
    public record Backfill(long livePoints, long rollupRows) {
    }

    /**
     * For a server that already moved to the database: the chart history the move set aside in the newest
     * {@code .migration-backup} folder is copied in once, for the time before what the database holds. Safe to
     * repeat: only older points are added, and the done mark stops later boots. Returns null when nothing was due.
     */
    public static Backfill backfillChartHistory(Connection c, Path serverDir, Instant now) throws SQLException {
        if (SqliteLiveDao.getMeta(c, META_CHART_BACKFILL) != null) {
            return null;
        }
        Path backups = WatchtowerFiles.root(serverDir).resolve(".migration-backup");
        if (!Files.isDirectory(backups)) {
            return null;
        }
        Path newest = null;
        try (var dirs = Files.list(backups)) {
            for (Path d : (Iterable<Path>) dirs.sorted(java.util.Comparator.reverseOrder())::iterator) {
                if (Files.isDirectory(d) && !d.getFileName().toString().endsWith("-replaced")
                        && (Files.exists(d.resolve(WatchtowerFiles.LIVE_HISTORY_FILENAME))
                        || Files.exists(d.resolve(WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME)))) {
                    newest = d;
                    break;
                }
            }
        } catch (IOException e) {
            return null;
        }
        if (newest == null) {
            return null;
        }
        Map<Integer, Long> liveStarts = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT series, MIN(epoch_sec) FROM live_points GROUP BY series");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                liveStarts.put(rs.getInt(1), rs.getLong(2));
            }
        }
        long rollupStart = Long.MAX_VALUE;
        try (PreparedStatement ps = c.prepareStatement("SELECT MIN(minute_epoch) FROM rollups");
                ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                long v = rs.getLong(1);
                if (!rs.wasNull()) {
                    rollupStart = v;
                }
            }
        }
        Prepared live = prepareLive(newest, liveStarts);
        Prepared rollups = prepareRollups(newest, rollupStart);
        c.setAutoCommit(true);
        try {
            live.write().run(c);
            rollups.write().run(c);
        } catch (SQLException | RuntimeException e) {
            throw e instanceof SQLException se ? se : new SQLException(e);
        }
        SqliteLiveDao.putMeta(c, META_CHART_BACKFILL, now.toString());
        return new Backfill(live.totals().count(), rollups.totals().count());
    }

    private static final class MismatchException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient Source source;

        MismatchException(Source source) {
            super("mismatch", null, false, false);
            this.source = source;
        }
    }

    /** What JSON mode shows for this source right now. */
    static Totals jsonTotals(Path serverDir, Source source) {
        return prepare(serverDir, source, Instant.now()).totals();
    }

    /** What the database holds for this source. */
    static Totals dbTotals(Connection c, Source source) throws SQLException {
        return switch (source) {
            case LIVE -> range(c, "SELECT COUNT(*), MIN(epoch_sec), MAX(epoch_sec) FROM live_points");
            case ROLLUPS -> {
                Totals t = range(c, "SELECT COUNT(*), MIN(minute_epoch), MAX(minute_epoch) FROM rollups");
                yield t.count() == 0 ? t : new Totals(t.count(),
                        Instant.ofEpochSecond(Long.parseLong(t.first())).toString(),
                        Instant.ofEpochSecond(Long.parseLong(t.last())).toString());
            }
            case OPS -> {
                JsonObject doc = SqliteOpsDao.load(c).document();
                yield new Totals(doc.has("issues_live") && doc.get("issues_live").isJsonArray()
                        ? doc.getAsJsonArray("issues_live").size() : 0, null, null);
            }
            case STATE -> new Totals(SqliteStateDao.load(c).document().size(), null, null);
            case AUDIT -> {
                long count = scalar(c, "SELECT COUNT(*) FROM audit_log");
                yield new Totals(count, text(c, "SELECT at FROM audit_log ORDER BY id ASC LIMIT 1"),
                        text(c, "SELECT at FROM audit_log ORDER BY id DESC LIMIT 1"));
            }
            case INCIDENTS -> textRange(c, "incidents", "incident_id");
            case REPORTS -> textRange(c, "reports", "report_id");
            case SNAPSHOTS -> textRange(c, "system_snapshots", "name");
        };
    }

    // ---- reading the JSON side ----

    /** What JSON mode would show for this source if the watchtower folder were {@code root} (the export checks its staging folder this way). */
    static Totals jsonTotalsAtRoot(Path root, Source source) {
        return prepareAtRoot(root, source, Instant.now()).totals();
    }

    private static Prepared prepare(Path serverDir, Source s, Instant now) {
        return prepareAtRoot(WatchtowerFiles.root(serverDir), s, now);
    }

    private static Prepared prepareAtRoot(Path root, Source s, Instant now) {
        return switch (s) {
            case LIVE -> prepareLive(root);
            case ROLLUPS -> prepareRollups(root);
            case OPS -> prepareDocument(root, WatchtowerFiles.OPS_CACHE_FILENAME, true, now);
            case STATE -> prepareDocument(root, WatchtowerFiles.STATE_FILENAME, false, now);
            case AUDIT -> prepareAudit(root, now);
            case INCIDENTS -> prepareIncidents(root);
            case REPORTS -> prepareReports(root);
            case SNAPSHOTS -> prepareSnapshots(root, now);
        };
    }

    private static final SqlAction NOTHING = c -> {
    };

    private static Prepared empty() {
        return new Prepared(new Totals(0, null, null), List.of(), NOTHING, NOTHING);
    }

    private static Prepared skipped(List<Skipped> skipped) {
        return new Prepared(new Totals(0, null, null), skipped, NOTHING, NOTHING);
    }

    private static String rel(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static List<Skipped> skippedFiles(Path root, List<Path> files, String reason) {
        List<Skipped> out = new ArrayList<>();
        for (Path f : files) {
            if (Files.exists(f)) {
                out.add(new Skipped(rel(root, f), reason));
            }
        }
        return out;
    }

    private static Prepared prepareLive(Path root) {
        return prepareLive(root, null);
    }

    /** {@code before} limits each series to points older than its entry; null takes everything. */
    private static Prepared prepareLive(Path root, Map<Integer, Long> before) {
        Path main = root.resolve(WatchtowerFiles.LIVE_HISTORY_FILENAME);
        Path tail = root.resolve(WatchtowerFiles.LIVE_HISTORY_TAIL_FILENAME);
        if (!Files.exists(main) && !Files.exists(tail)) {
            return empty();
        }
        LiveHistoryStore.FlushSnapshot snap;
        try {
            snap = LiveHistoryFiles.readMergedSnapshot(main);
        } catch (IOException | RuntimeException e) {
            return skipped(skippedFiles(root, List.of(main, tail),
                    "The chart history file could not be read."));
        }
        if (snap == null) {
            return empty();
        }
        Map<Integer, TreeMap<Long, Double>> bySeries = new TreeMap<>();
        for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : snap.series().entrySet()) {
            int code = LiveSeriesCodes.code(e.getKey());
            if (code <= 0) {
                continue;
            }
            TreeMap<Long, Double> points = bySeries.computeIfAbsent(code, k -> new TreeMap<>());
            for (LiveSeriesRetention.Point p : e.getValue()) {
                if (before != null && p.epochSec() >= before.getOrDefault(code, Long.MAX_VALUE)) {
                    continue;
                }
                points.put(p.epochSec(), p.value());
            }
        }
        long count = 0;
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (TreeMap<Long, Double> points : bySeries.values()) {
            if (points.isEmpty()) {
                continue;
            }
            count += points.size();
            min = Math.min(min, points.firstKey());
            max = Math.max(max, points.lastKey());
        }
        Totals totals = count == 0 ? new Totals(0, null, null)
                : new Totals(count, Long.toString(min), Long.toString(max));
        JsonObject latest = snap.latest();
        SqlAction write = c -> inTransaction(c, () -> {
            for (Map.Entry<Integer, TreeMap<Long, Double>> e : bySeries.entrySet()) {
                List<SqliteLiveDao.LivePointRow> rows = new ArrayList<>(e.getValue().size());
                e.getValue().forEach((t, v) -> rows.add(new SqliteLiveDao.LivePointRow(t, v)));
                SqliteLiveDao.insertPoints(c, e.getKey(), rows, 0, rows.size());
            }
            SqliteLiveDao.putMetaIfAbsent(c, "series_map", LiveSeriesCodes.seriesMapJson().toString());
            if (latest != null && latest.size() > 0) {
                SqliteLiveDao.putMeta(c, "live_latest", latest.toString());
            }
        });
        SqlAction verify = c -> {
            for (Map.Entry<Integer, TreeMap<Long, Double>> e : bySeries.entrySet()) {
                if (e.getValue().isEmpty()) {
                    continue;
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*), MIN(epoch_sec), MAX(epoch_sec) FROM live_points WHERE series = ?")) {
                    ps.setInt(1, e.getKey());
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getLong(1) != e.getValue().size() || rs.getLong(2) != e.getValue().firstKey()
                                || rs.getLong(3) != e.getValue().lastKey()) {
                            throw new MismatchException(Source.LIVE);
                        }
                    }
                }
            }
        };
        return new Prepared(totals, List.of(), write, verify);
    }

    private static Prepared prepareRollups(Path root) {
        return prepareRollups(root, Long.MAX_VALUE);
    }

    /** {@code beforeMinute} keeps only rows older than it (epoch seconds); Long.MAX_VALUE takes everything. */
    private static Prepared prepareRollups(Path root, long beforeMinute) {
        Path file = root.resolve(WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME);
        if (!Files.exists(file)) {
            return empty();
        }
        TreeMap<Long, JsonObject> byMinute = new TreeMap<>();
        try {
            JsonObject doc = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonArray rows = doc.has("rows") && doc.get("rows").isJsonArray() ? doc.getAsJsonArray("rows") : new JsonArray();
            for (JsonElement el : rows) {
                if (!el.isJsonObject() || !el.getAsJsonObject().has("ts")) {
                    continue;
                }
                try {
                    long minute = Instant.parse(el.getAsJsonObject().get("ts").getAsString()).getEpochSecond();
                    if (minute < beforeMinute) {
                        byMinute.put(minute, withFlags(el.getAsJsonObject()));
                    }
                } catch (RuntimeException unparseable) {
                    // a row with no usable time cannot be placed; JSON mode ignores it as well
                }
            }
        } catch (IOException | RuntimeException e) {
            return skipped(skippedFiles(root, List.of(file), "The performance history file could not be read."));
        }
        Totals totals = byMinute.isEmpty() ? new Totals(0, null, null)
                : new Totals(byMinute.size(), Instant.ofEpochSecond(byMinute.firstKey()).toString(),
                        Instant.ofEpochSecond(byMinute.lastKey()).toString());
        SqlAction write = c -> inTransaction(c, () -> {
            for (JsonObject row : byMinute.values()) {
                SqliteRollupDao.insert(c, row);
            }
        });
        return new Prepared(totals, List.of(), write, NOTHING);
    }

    /** The two flag columns cannot be empty; a row from an older version that lacks them reads as false. */
    private static JsonObject withFlags(JsonObject row) {
        JsonObject copy = row.deepCopy();
        for (String flag : List.of("world_save_pulse", "low_tps_flag")) {
            if (!copy.has(flag) || copy.get(flag).isJsonNull()) {
                copy.addProperty(flag, false);
            }
        }
        return copy;
    }

    /** The ops cache and the state file: one JSON object each, stored section by section. */
    private static Prepared prepareDocument(Path root, String fileName, boolean ops, Instant now) {
        Path file = root.resolve(fileName);
        if (!Files.exists(file)) {
            return empty();
        }
        JsonObject doc;
        try {
            // The adapters turn a broken file into an empty document, so parse here to tell the two apart.
            JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            doc = ops ? OpsCacheReader.load(file) : StateFile.loadReadOnly(file);
        } catch (IOException | RuntimeException e) {
            return skipped(skippedFiles(root, List.of(file), ops
                    ? "The issues and reports cache could not be read." : "The saved state could not be read."));
        }
        JsonObject expected = doc;
        String stamp = now.toString();
        long count = ops
                ? (doc.has("issues_live") && doc.get("issues_live").isJsonArray()
                        ? doc.getAsJsonArray("issues_live").size() : 0)
                : doc.size();
        SqlAction write = ops
                ? c -> SqliteOpsDao.writeDocument(c, expected, stamp)
                : c -> SqliteStateDao.apply(c, new ArrayList<>(expected.keySet()), List.of(), expected, true, stamp);
        SqlAction verify = c -> {
            JsonObject back = ops ? SqliteOpsDao.load(c).document() : SqliteStateDao.load(c).document();
            if (!back.equals(expected)) {
                throw new MismatchException(ops ? Source.OPS : Source.STATE);
            }
        };
        return new Prepared(new Totals(count, null, null), List.of(), write, verify);
    }

    private static Prepared prepareAudit(Path root, Instant now) {
        Path file = root.resolve(WatchtowerFiles.AUDIT_LOG_FILENAME);
        if (!Files.exists(file)) {
            return empty();
        }
        List<AuditEvent> newestFirst;
        try {
            boolean anyText = Files.readAllLines(file, StandardCharsets.UTF_8).stream().anyMatch(l -> !l.isBlank());
            // AuditLog.read steps over lines it cannot parse, so a file of nothing but such lines reads as empty.
            if (anyText && AuditLog.read(file, 1).isEmpty()) {
                return skipped(skippedFiles(root, List.of(file), "The audit log could not be read."));
            }
            newestFirst = AuditLog.read(file, AuditLog.MAX_ENTRIES);
        } catch (IOException | RuntimeException e) {
            return skipped(skippedFiles(root, List.of(file), "The audit log could not be read."));
        }
        String cutoff = now.minus(AuditLog.RETENTION_DAYS, ChronoUnit.DAYS).toString();
        List<AuditEvent> oldestFirst = new ArrayList<>(newestFirst.size());
        for (AuditEvent e : newestFirst) {
            if (e.at() == null || e.at().isEmpty() || e.at().compareTo(cutoff) >= 0) {
                oldestFirst.add(e);
            }
        }
        Collections.reverse(oldestFirst);
        Totals totals = oldestFirst.isEmpty() ? new Totals(0, null, null)
                : new Totals(oldestFirst.size(), nullToEmpty(oldestFirst.get(0).at()),
                        nullToEmpty(oldestFirst.get(oldestFirst.size() - 1).at()));
        SqlAction write = c -> SqliteAuditDao.insertAndCap(c, oldestFirst, now);
        return new Prepared(totals, List.of(), write, NOTHING);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static Prepared prepareIncidents(Path root) {
        Path dir = root.resolve(WatchtowerFiles.INCIDENTS_DIR);
        if (!Files.isDirectory(dir)) {
            return empty();
        }
        TreeMap<String, JsonObject> docs = new TreeMap<>();
        Map<String, Long> mtimes = new TreeMap<>();
        List<Skipped> skipped = new ArrayList<>();
        try (Stream<Path> list = Files.list(dir)) {
            List<Path> files = list.filter(p -> p.getFileName().toString().endsWith(".json")
                    && Files.isRegularFile(p)).sorted().toList();
            for (Path f : files) {
                String name = f.getFileName().toString();
                String id = name.substring(0, name.length() - ".json".length());
                try {
                    docs.put(id, IncidentReader.load(f));
                    mtimes.put(id, Files.getLastModifiedTime(f).toMillis());
                } catch (IOException | RuntimeException e) {
                    skipped.add(new Skipped(rel(root, f), "This incident file could not be read."));
                }
            }
        } catch (IOException e) {
            return skipped(List.of(new Skipped(WatchtowerFiles.INCIDENTS_DIR, "The incidents folder could not be read.")));
        }
        Totals totals = docs.isEmpty() ? new Totals(0, null, null)
                : new Totals(docs.size(), docs.firstKey(), docs.lastKey());
        SqlAction write = c -> {
            // SqliteIncidentDao.save commits each incident itself.
            for (Map.Entry<String, JsonObject> e : docs.entrySet()) {
                SqliteIncidentDao.save(c, e.getKey(), e.getValue(), e.getValue().toString(), mtimes.get(e.getKey()), 0);
            }
        };
        return new Prepared(totals, skipped, write, NOTHING);
    }

    private static Prepared prepareReports(Path root) {
        JsonReportStore store = new JsonReportStore(root);
        List<ReportRef> refs;
        try {
            refs = store.listEveryFactsFile();
        } catch (IOException | RuntimeException e) {
            return skipped(List.of(new Skipped("", "The report files could not be listed.")));
        }
        record Report(String id, String kind, long modifiedAtMs, String facts, String brief) {
        }
        TreeMap<String, Report> reports = new TreeMap<>();
        List<Skipped> skipped = new ArrayList<>();
        for (ReportRef ref : refs) {
            try {
                String facts = store.factsJson(ref.id());
                JsonParser.parseString(facts).getAsJsonObject();
                String kind = ReportNames.supportArtifact(ref.factsName()) ? "support" : "report";
                reports.put(ref.id(), new Report(ref.id(), kind, ref.modifiedAtMs(), facts, store.brief(ref.id())));
            } catch (IOException | RuntimeException e) {
                skipped.add(new Skipped(ref.factsName(), "This report file could not be read."));
            }
        }
        Totals totals = reports.isEmpty() ? new Totals(0, null, null)
                : new Totals(reports.size(), reports.firstKey(), reports.lastKey());
        SqlAction write = c -> inTransaction(c, () -> {
            for (Report r : reports.values()) {
                SqliteReportDao.save(c, r.id(), r.kind(), r.modifiedAtMs(), r.facts(), r.brief());
            }
        });
        SqlAction verify = c -> {
            for (SqliteReportDao.Row row : SqliteReportDao.load(c)) {
                Report r = reports.get(row.id());
                if (r == null || !r.facts().equals(row.facts())) {
                    throw new MismatchException(Source.REPORTS);
                }
            }
        };
        return new Prepared(totals, skipped, write, verify);
    }

    private static Prepared prepareSnapshots(Path root, Instant now) {
        JsonSnapshotStore store = new JsonSnapshotStore(root);
        record Snap(String name, String updatedAt, String payload) {
        }
        TreeMap<String, Snap> snaps = new TreeMap<>();
        List<Skipped> skipped = new ArrayList<>();
        for (String name : List.of("snapshot", "platform")) {
            String file = "snapshot".equals(name) ? WatchtowerFiles.SNAPSHOT_FILENAME : WatchtowerFiles.PLATFORM_FILENAME;
            try {
                String text = store.read(name);
                if (text == null) {
                    continue;
                }
                JsonObject doc = JsonParser.parseString(text).getAsJsonObject();
                Instant at = Instant.ofEpochMilli(store.savedAtMs(name));
                if (doc.has("polled_at")) {
                    try {
                        Instant polled = Instant.parse(doc.get("polled_at").getAsString());
                        if (!polled.isAfter(now)) {
                            at = polled;
                        }
                    } catch (RuntimeException ignored) {
                        // keep the file time
                    }
                }
                snaps.put(name, new Snap(name, at.toString(), text));
            } catch (IOException | RuntimeException e) {
                skipped.add(new Skipped(file, "This snapshot file could not be read."));
            }
        }
        Totals totals = snaps.isEmpty() ? new Totals(0, null, null)
                : new Totals(snaps.size(), snaps.firstKey(), snaps.lastKey());
        SqlAction write = c -> inTransaction(c, () -> {
            for (Snap s : snaps.values()) {
                SqliteSnapshotDao.save(c, s.name(), s.updatedAt(), s.payload());
            }
        });
        return new Prepared(totals, skipped, write, NOTHING);
    }

    private static void collectImported(Path serverDir, Source s, List<Skipped> skipped, List<Path> imported) {
        Path root = WatchtowerFiles.root(serverDir);
        List<String> skippedNames = skipped.stream().map(Skipped::file).toList();
        for (Path p : StorageSources.paths(serverDir, s)) {
            if (!Files.exists(p)) {
                continue;
            }
            if (Files.isDirectory(p)) {
                if (skipped.isEmpty()) {
                    imported.add(p);
                } else {
                    try (Stream<Path> list = Files.list(p)) {
                        list.filter(Files::isRegularFile).sorted()
                                .filter(f -> !skippedNames.contains(rel(root, f))).forEach(imported::add);
                    } catch (IOException e) {
                        // an unreadable folder was skipped as a whole
                    }
                }
            } else if (!skippedNames.contains(rel(root, p))) {
                imported.add(p);
            }
        }
    }

    // ---- the next boot: what to do with a database that may be half done ----

    public record Marks(String startedAt, String doneAt) {
        public boolean started() {
            return startedAt != null && !startedAt.isBlank();
        }

        public boolean done() {
            return doneAt != null && !doneAt.isBlank();
        }
    }

    public enum Plan { IMPORT, RESTART, FINISH_MOVES, KEEP_FOREIGN }

    public static Marks readMarks(Connection c) throws SQLException {
        return new Marks(SqliteLiveDao.getMeta(c, META_STARTED), SqliteLiveDao.getMeta(c, META_DONE));
    }

    /** Spec 5.8. Only a database that was already there can be half done or foreign. */
    public static Plan plan(boolean databaseExistedBefore, Marks marks) {
        if (!databaseExistedBefore) {
            return Plan.IMPORT;
        }
        if (marks.done()) {
            return Plan.FINISH_MOVES;
        }
        return marks.started() ? Plan.RESTART : Plan.KEEP_FOREIGN;
    }

    public static List<Skipped> readSkipped(Connection c) throws SQLException {
        return parseSkipped(SqliteLiveDao.getMeta(c, META_SKIPPED));
    }

    /** The skipped-files list as stored in meta; empty for null or blank. */
    public static List<Skipped> parseSkipped(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<Skipped> out = new ArrayList<>();
        for (JsonElement el : JsonParser.parseString(text).getAsJsonArray()) {
            JsonObject o = el.getAsJsonObject();
            out.add(new Skipped(o.get("file").getAsString(), o.get("reason").getAsString()));
        }
        return out;
    }

    private static final java.time.format.DateTimeFormatter STAMP =
            Times.pattern("yyyy-MM-dd-HHmmss").withZone(java.time.ZoneOffset.UTC);

    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(StorageImport.class.getName());

    /** UTC stamp used in the names of the migration and export folders. */
    public static String stamp(Instant now) {
        return STAMP.format(now);
    }

    public record MoveResult(Path folder, List<String> failed) {
    }

    /**
     * Moves the paths under {@code watchtower/.migration-backup/<stamp>/}, keeping each path relative to
     * {@code watchtower/}. A move that fails is logged and listed, and the rest carry on. Nothing is deleted.
     */
    public static MoveResult moveToMigrationBackup(Path serverDir, List<Path> paths, Instant now) {
        Path root = WatchtowerFiles.root(serverDir);
        Path folder = root.resolve(".migration-backup").resolve(stamp(now));
        List<String> failed = new ArrayList<>();
        for (Path p : paths) {
            String name = rel(root, p);
            try {
                Path target = folder.resolve(root.relativize(p));
                Files.createDirectories(target.getParent());
                SafeFiles.move(p, target);
            } catch (IOException | RuntimeException e) {
                LOG.log(java.util.logging.Level.WARNING,
                        "WatchTower could not move " + name + " into the migration backup: " + e);
                failed.add(name);
            }
        }
        return new MoveResult(folder, List.copyOf(failed));
    }

    /**
     * Every JSON source path on disk, less the files the import skipped. A folder that holds a skipped
     * file is listed file by file so the skipped file and the folder stay put. A skipped report keeps its
     * brief too, so the pair is never split.
     */
    public static List<Path> pathsToMove(Path serverDir, List<Skipped> skipped) {
        Path root = WatchtowerFiles.root(serverDir);
        List<String> keep = new ArrayList<>();
        for (Skipped k : skipped) {
            keep.add(k.file());
            String id = ReportNames.idFromFactsName(k.file());
            if (id != null) {
                keep.add(ReportNames.briefName(id));
            }
        }
        List<Path> out = new ArrayList<>();
        for (Path p : StorageSources.existingPaths(serverDir)) {
            String name = rel(root, p);
            if (keep.contains(name)) {
                continue;
            }
            boolean holdsSkipped = Files.isDirectory(p) && keep.stream().anyMatch(k -> k.startsWith(name + "/"));
            if (!holdsSkipped) {
                out.add(p);
                continue;
            }
            try (Stream<Path> list = Files.list(p)) {
                list.filter(Files::isRegularFile).sorted()
                        .filter(f -> !keep.contains(rel(root, f))).forEach(out::add);
            } catch (IOException e) {
                LOG.log(java.util.logging.Level.WARNING, "WatchTower could not list " + name + ": " + e);
            }
        }
        return out;
    }

    /** Removes the database and its two side files. Nothing else in the folder is touched. */
    public static void deleteDatabaseFiles(Path watchtowerDir) throws IOException {
        for (String suffix : List.of("", "-wal", "-shm")) {
            Files.deleteIfExists(watchtowerDir.resolve(WatchtowerFiles.DATABASE_FILENAME + suffix));
        }
    }

    // ---- writing and checking the database side ----

    @FunctionalInterface
    private interface Body {
        void run() throws SQLException;
    }

    private static void inTransaction(Connection c, Body body) throws SQLException {
        c.setAutoCommit(false);
        try {
            body.run();
            c.commit();
        } catch (Throwable t) {
            try {
                c.rollback();
            } catch (SQLException suppressed) {
                t.addSuppressed(suppressed);
            }
            throw t;
        } finally {
            try {
                c.setAutoCommit(true);
            } catch (SQLException ignored) {
                // the connection is discarded after a failed import
            }
        }
    }

    private static long scalar(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String text(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static Totals range(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            long count = rs.getLong(1);
            return count == 0 ? new Totals(0, null, null) : new Totals(count, rs.getString(2), rs.getString(3));
        }
    }

    private static Totals textRange(Connection c, String table, String column) throws SQLException {
        return range(c, "SELECT COUNT(*), MIN(" + column + "), MAX(" + column + ") FROM " + table);
    }
}
