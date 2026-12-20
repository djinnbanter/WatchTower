package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.status.CrashReviewProjection;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Scan crash-reports directory (ported from {@code scan_crash_reports}).
 */
public final class CrashReportScanner {

    private CrashReportScanner() {
    }

    public static void scanCrashReports(String serverDir, JsonObject staging, double cutoff) {
        scanCrashReports(serverDir, staging, cutoff, ReportProgress.NOOP);
    }

    public static void scanCrashReports(
            String serverDir,
            JsonObject staging,
            double cutoff,
            ReportProgress progress
    ) {
        scanCrashReports(serverDir, staging, cutoff, progress, null);
    }

    /** Longest slice of an old crash file read for the report; the head holds the cause. */
    private static final int OLD_HEAD_BYTES = 32_768;

    /**
     * Same scan, plus older crashes nobody has reviewed. {@code acks} is the acknowledged-crashes object from
     * state; with {@code null} only files inside the window are read. An old unreviewed crash is listed in
     * {@code new_crash_reports} so the report counts it, but it adds no timeline event and is not the headline.
     */
    public static void scanCrashReports(
            String serverDir,
            JsonObject staging,
            double cutoff,
            ReportProgress progress,
            JsonObject acks
    ) {
        ReportProgress prog = progress != null ? progress : ReportProgress.NOOP;
        Path cr = Path.of(serverDir, "crash-reports");
        if (!Files.isDirectory(cr)) {
            prog.found("crashes", 0);
            return;
        }
        JsonObject mc = staging.getAsJsonObject("minecraft");
        JsonArray reports = mc.has("new_crash_reports")
                ? mc.getAsJsonArray("new_crash_reports")
                : new JsonArray();
        String newestSummary = "";

        List<Path> files;
        try (Stream<Path> stream = Files.list(cr)) {
            files = stream.filter(path -> path.getFileName().toString().endsWith(".txt"))
                    .sorted(Comparator.comparingLong(CrashReportScanner::mtime).reversed())
                    .toList();
        } catch (IOException e) {
            return;
        }

        int inWindow = 0;
        for (Path candidate : files) {
            if (mtime(candidate) >= cutoff) {
                inWindow++;
            }
        }
        prog.found("crashes", inWindow);
        if (inWindow > 0) {
            prog.units(0, inWindow);
            prog.detail("Found " + inWindow + " crash report" + (inWindow == 1 ? "" : "s") + "…");
        }

        List<String> installed = InstalledModIds.forServer(serverDir);
        int processed = 0;
        for (Path path : files) {
            double fileMtime = mtime(path);
            String fileName = path.getFileName().toString();
            if (fileMtime < cutoff) {
                if (acks == null || CrashReviewProjection.reviewed(acks, fileName)) {
                    continue;
                }
                reports.add(oldUnreviewedReport(path, fileName, fileMtime, installed));
                continue;
            }
            processed++;
            prog.units(processed, inWindow);
            prog.detail("Reading crash " + processed + "/" + inWindow + ": " + fileName);
            ZonedDateTime when = Instant.ofEpochSecond((long) fileMtime).atZone(ZoneId.systemDefault());
            String body = null;
            String label = "";
            String detail = fileName;
            try {
                body = Files.readString(path, StandardCharsets.UTF_8);
                label = detailsOf(body).displayLabel();
                if (!label.isBlank()) {
                    detail = label;
                }
            } catch (IOException ignored) {
                // skip
            }
            JsonObject report = new JsonObject();
            report.addProperty("file", fileName);
            report.addProperty("time", CollectSupport.iso(when));
            addReportFields(report, body, installed, false);
            String quote = report.get("quote").getAsString();
            String summary = body == null ? "" : detailsOf(body).summary();
            if (newestSummary.isEmpty()) {
                if (!label.isBlank()) {
                    newestSummary = label;
                } else if (!summary.isEmpty()) {
                    newestSummary = summary;
                }
            }
            reports.add(report);

            JsonObject ev = new JsonObject();
            ev.addProperty("time", CollectSupport.iso(when));
            ev.addProperty("type", "crash_report");
            ev.addProperty("source", "filesystem");
            ev.addProperty("detail", detail);
            ev.addProperty("importance", 10);
            JsonArray evArr = new JsonArray();
            evArr.add(CollectSupport.evidence("crash-reports/" + fileName, null, quote, CollectSupport.iso(when)));
            ev.add("evidence", evArr);
            CollectSupport.appendEvent(staging, ev);
        }
        mc.add("new_crash_reports", reports);
        if (!newestSummary.isEmpty()) {
            mc.addProperty("crash_summary", newestSummary);
        }
    }

    /** Rows of {@code new_crash_reports} that fall inside the report window (old unreviewed rows are skipped). */
    public static int countInWindow(com.google.gson.JsonArray reports) {
        int n = 0;
        if (reports == null) {
            return 0;
        }
        for (com.google.gson.JsonElement el : reports) {
            boolean before = el.isJsonObject()
                    && dev.mcstatus.watchtower.core.util.Json.bool(el.getAsJsonObject(), "before_window", false);
            if (!before) {
                n++;
            }
        }
        return n;
    }

    /**
     * Crashes the report lists, counted once by file name: the in-window rows of {@code minecraft.new_crash_reports}
     * plus the rows of {@code optional.crash_summaries}. A pack built from the live cache has only the second list,
     * a fresh scan has the first, and the brief must count what the crash list and the timeline show.
     */
    public static int countForFacts(JsonObject facts) {
        java.util.Set<String> files = new java.util.LinkedHashSet<>();
        int unnamed = 0;
        JsonObject mc = facts != null && facts.has("minecraft") && facts.get("minecraft").isJsonObject()
                ? facts.getAsJsonObject("minecraft") : null;
        if (mc != null && mc.has("new_crash_reports") && mc.get("new_crash_reports").isJsonArray()) {
            for (com.google.gson.JsonElement el : mc.getAsJsonArray("new_crash_reports")) {
                if (!el.isJsonObject()) {
                    unnamed++;
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                if (dev.mcstatus.watchtower.core.util.Json.bool(row, "before_window", false)) {
                    continue;
                }
                if (row.has("file") && !row.get("file").isJsonNull()) {
                    files.add(row.get("file").getAsString());
                } else {
                    unnamed++;
                }
            }
        }
        JsonObject optional = facts != null && facts.has("optional") && facts.get("optional").isJsonObject()
                ? facts.getAsJsonObject("optional") : null;
        if (optional != null && optional.has("crash_summaries") && optional.get("crash_summaries").isJsonArray()) {
            for (com.google.gson.JsonElement el : optional.getAsJsonArray("crash_summaries")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("file")
                        && !el.getAsJsonObject().get("file").isJsonNull()) {
                    files.add(el.getAsJsonObject().get("file").getAsString());
                }
            }
        }
        return files.size() + unnamed;
    }

    private static JsonObject oldUnreviewedReport(Path path, String fileName, double fileMtime,
            List<String> installed) {
        ZonedDateTime when = Instant.ofEpochSecond((long) fileMtime).atZone(ZoneId.systemDefault());
        Head head = null;
        try {
            head = readHead(path, OLD_HEAD_BYTES);
        } catch (IOException ignored) {
            // still listed: an unreadable file is still an unreviewed crash
        }
        JsonObject report = new JsonObject();
        report.addProperty("file", fileName);
        // Older than the report window: counters that mean "inside the window" must skip this row.
        report.addProperty("before_window", true);
        report.addProperty("time", CollectSupport.iso(when));
        addReportFields(report, head == null ? null : head.text(), installed, head != null && head.cut());
        return report;
    }

    /** The head of a crash file. {@code cut}: the file goes on after it; the text then ends at its last whole line. */
    record Head(String text, boolean cut, int bytes) {
    }

    static Head readHead(Path path, int max) throws IOException {
        byte[] head;
        boolean cut;
        try (java.io.InputStream in = Files.newInputStream(path)) {
            head = in.readNBytes(max);
            cut = head.length == max && in.read() >= 0;
        }
        String text = new String(head, StandardCharsets.UTF_8);
        if (cut) {
            int end = Math.max(text.lastIndexOf('\n'), text.lastIndexOf('\r'));
            text = end < 0 ? text : text.substring(0, end + 1);
        }
        return new Head(text, cut, head.length);
    }

    /**
     * The fields every reader of a crash file puts in its row: the report, the old unreviewed report and the live scan.
     * {@code body} null: the file could not be read. {@code cut}: the body is only the head of the file.
     */
    public static void addReportFields(JsonObject report, String body, List<String> installed, boolean cut) {
        if (body == null) {
            report.addProperty("quote", "");
            report.addProperty("summary", "");
            return;
        }
        String[] lines = body.split("\\R");
        String quote = lines.length > 0 ? lines[0] : "";
        report.addProperty("quote", quote.length() > 200 ? quote.substring(0, 200) : quote);
        CrashDetails details = detailsOf(body);
        report.addProperty("summary", details.summary());
        if (!details.modFile().isBlank()) {
            report.addProperty("mod_file", details.modFile());
        }
        if (!details.exception().isBlank()) {
            report.addProperty("exception", details.exception());
        }
        CrashReportParser.parse(body, installed, cut).applyTo(report);
        String said = CrashReportParser.loaderSaid(body);
        if (!said.isEmpty()) {
            report.addProperty("loader_said", dev.mcstatus.watchtower.core.report.SupportRedactor.redactText(said));
        }
        if (CrashReportParser.clientReport(body)) {
            report.addProperty("client_report", true);
        }
        String memoryLine = memoryLine(body);
        if (memoryLine != null) {
            report.addProperty("memory_line", memoryLine);
        }
    }

    /** The details of the report itself, without a log or a second report pasted into the file. */
    static CrashDetails detailsOf(String body) {
        return CrashDetails.parse(CrashReportParser.ownPart(body));
    }

    private static final java.util.regex.Pattern MEMORY_LINE = java.util.regex.Pattern.compile("(?m)^\\s*Memory:\\s*(.+)$");

    /** The System Details Memory line (used / total up to max), or null. The heap hint reads its figures. */
    static String memoryLine(String body) {
        java.util.regex.Matcher m = MEMORY_LINE.matcher(body == null ? "" : body);
        return m.find() ? m.group(1).trim() : null;
    }

    public static String parseCrashSummary(String text) {
        String[] lines = text.split("\\R");
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.startsWith("Description:")) {
                String desc = trimmed.substring("Description:".length()).strip();
                return desc.length() > 200 ? desc.substring(0, 200) : desc;
            }
            if (trimmed.contains("Caused by:")) {
                return trimmed.length() > 200 ? trimmed.substring(0, 200) : trimmed;
            }
            if (trimmed.contains("Mod File:") || trimmed.contains("Failure message:")) {
                return trimmed.length() > 200 ? trimmed.substring(0, 200) : trimmed;
            }
        }
        int limit = Math.min(30, lines.length);
        for (int i = 0; i < limit; i++) {
            String s = lines[i].strip();
            if (!s.isEmpty() && !s.startsWith("----") && !s.contains("Time:")) {
                return s.length() > 200 ? s.substring(0, 200) : s;
            }
        }
        return "";
    }

    private static long mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis() / 1000L;
        } catch (IOException e) {
            return 0;
        }
    }
}
