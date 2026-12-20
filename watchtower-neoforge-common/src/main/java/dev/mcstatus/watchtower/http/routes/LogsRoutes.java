package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.LogTail;
import dev.mcstatus.watchtower.QueryParams;
import dev.mcstatus.watchtower.core.collect.ModLogAnalyzer;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.report.ForensicsZipUtil;
import dev.mcstatus.watchtower.core.report.SupportSafePaths;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class LogsRoutes {
    private static final int MAX_LOG_BYTES = 16 * 1024 * 1024;
    private static final int DEFAULT_LOG_TAIL = 2000;
    private static final int MAX_LOG_TAIL = 200000;
    /** Most lines GET /api/mods/log-lines answers with; the answer says when there were more. */
    static final int MOD_LINES_CAP = 2_000;
    private static final Pattern MOD_ID = Pattern.compile("[a-z0-9_.\\-]{1,64}");

    private LogsRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/logs/list", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, LogsRoutes::handleLogsList),
                // Alias for older dashboard builds that called /api/logs/index
                new Route("/api/logs/index", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, LogsRoutes::handleLogsList),
                new Route("/api/logs/content", Set.of("GET"), Access.ROLE_ADMIN, null, 0, Upload.NONE,
                        false, false, true, false, LogsRoutes::handleLogsContent),
                // Beta.5: every line of this start's log that counts for one mod (the See all popup).
                new Route("/api/mods/log-lines", Set.of("GET"), Access.ROLE_ADMIN, null, 0, Upload.NONE,
                        false, false, true, false, LogsRoutes::handleModLogLines));
    }

    private static void handleLogsList(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        if (req.server() == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        Path logsDir = req.server().serverDirectory().resolve("logs");
        JsonArray files = new JsonArray();
        if (Files.isDirectory(logsDir)) {
            List<JsonObject> rows = new ArrayList<>();
            try (Stream<Path> stream = Files.list(logsDir)) {
                stream.filter(Files::isRegularFile)
                        .filter(p -> {
                            String name = p.getFileName().toString();
                            return "latest.log".equals(name)
                                    || "debug.log".equals(name)
                                    || name.endsWith(".log.gz");
                        })
                        .forEach(p -> {
                            try {
                                String name = p.getFileName().toString();
                                JsonObject row = new JsonObject();
                                row.addProperty("name", name);
                                row.addProperty("size", Files.size(p));
                                row.addProperty("mtime", Files.getLastModifiedTime(p).toMillis() / 1000L);
                                row.addProperty("gz", name.endsWith(".gz"));
                                rows.add(row);
                            } catch (IOException ignored) {
                            }
                        });
            }
            rows.sort(Comparator.comparingLong((JsonObject o) -> o.get("mtime").getAsLong()).reversed());
            for (JsonObject row : rows) {
                files.add(row);
            }
        }
        JsonObject out = new JsonObject();
        out.add("files", files);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleLogsContent(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        if (req.server() == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        Map<String, String> query = req.query();
        String file = query.get("file");
        int tail = QueryParams.intParam(query, "tail", DEFAULT_LOG_TAIL);
        if (file == null || file.isBlank()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Missing file parameter");
            return;
        }
        if (!SupportSafePaths.isSafeBasename(file)) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Invalid file");
            return;
        }
        if (!(file.endsWith(".log") || file.endsWith(".log.gz"))) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Invalid file type");
            return;
        }
        final int tailLines = tailLinesFor(tail);
        Path logPath = SupportSafePaths.resolveBasename(req.server().serverDirectory().resolve("logs"), file);
        if (logPath == null || !Files.isRegularFile(logPath)) {
            DashboardHttpServer.send(ex, 404, "text/plain", "Log file not found");
            return;
        }
        long size = Files.size(logPath);
        LogTail.Result tailResult = LogTail.read(logPath, tailLines, MAX_LOG_BYTES);
        StringBuilder sb = new StringBuilder();
        for (String line : tailResult.lines()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line);
        }
        int emitted = tailResult.lines().size();
        boolean truncated = tailResult.truncated();
        DashboardHttpServer.sendJson(ex, 200, contentBody(file, sb.toString(), truncated, size, emitted));
    }

    private static void handleModLogLines(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        if (req.server() == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String mod = req.query().get("mod");
        if (mod == null || !MOD_ID.matcher(mod).matches()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Invalid mod parameter");
            return;
        }
        String pointsAt = req.query().get("points_at");
        if (pointsAt != null && !MOD_ID.matcher(pointsAt).matches()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Invalid points_at parameter");
            return;
        }
        Path serverDir = req.server().serverDirectory();
        Path log = serverDir.resolve("logs").resolve("latest.log");
        // One reading of the mods folder: the same choice LogScanner.installedIds and knownMods make, jars first.
        String dir = serverDir.toString();
        dev.mcstatus.watchtower.core.collect.mods.InstalledModIds.Reading jars =
                dev.mcstatus.watchtower.core.collect.mods.InstalledModIds.readingForServer(dir);
        java.util.Set<String> installed;
        dev.mcstatus.watchtower.core.collect.mods.KnownModIds known;
        if (!jars.ids().isEmpty()) {
            installed = new java.util.LinkedHashSet<>();
            jars.ids().forEach(id -> installed.add(id.toLowerCase(java.util.Locale.ROOT)));
            known = jars.known();
        } else {
            installed = LogScanner.installedIds(dir);
            known = dev.mcstatus.watchtower.core.collect.mods.KnownModIds.of(installed);
        }
        ModLogAnalyzer.ModLines found = ModLogAnalyzer.linesFor(log, mod, pointsAt, MOD_LINES_CAP, installed, known);
        DashboardHttpServer.sendJson(ex, 200, modLinesBody(mod, pointsAt, found));
    }

    /** The /api/mods/log-lines answer. */
    static JsonObject modLinesBody(String mod, ModLogAnalyzer.ModLines found) {
        return modLinesBody(mod, null, found);
    }

    /** Same, echoing {@code points_at} when the lines were filtered by it. */
    static JsonObject modLinesBody(String mod, String pointsAt, ModLogAnalyzer.ModLines found) {
        JsonObject out = new JsonObject();
        out.addProperty("mod", mod);
        if (pointsAt != null) {
            out.addProperty("points_at", pointsAt);
        }
        out.addProperty("total", found.total());
        out.addProperty("truncated", found.truncated());
        out.addProperty("log_missing", found.logMissing());
        JsonArray lines = new JsonArray();
        for (ModLogAnalyzer.Line line : found.lines()) {
            JsonObject row = new JsonObject();
            if (line.time() != null) {
                row.addProperty("time", line.time());
            }
            if (line.level() != null) {
                row.addProperty("level", line.level());
            }
            row.addProperty("text", line.text());
            if (line.file() != null) {
                row.addProperty("file", line.file());
            }
            if (line.missing() != null) {
                row.addProperty("missing", line.missing());
            }
            lines.add(row);
        }
        out.add("lines", lines);
        return out;
    }

    /** Lines to read for a {@code tail} value: 0 or less means all lines the byte cap allows. */
    static int tailLinesFor(int tail) {
        return tail <= 0 ? MAX_LOG_TAIL : Math.min(MAX_LOG_TAIL, tail);
    }

    static int maxLogBytes() {
        return MAX_LOG_BYTES;
    }

    /** The /api/logs/content answer. */
    static JsonObject contentBody(String file, String content, boolean truncated, long size, int lines) {
        JsonObject out = new JsonObject();
        out.addProperty("file", file);
        out.addProperty("content", content);
        out.addProperty("truncated", truncated);
        out.addProperty("size", size);
        out.addProperty("lines", lines);
        if (truncated) {
            out.addProperty("notice", RulebookText.say("text.logs.truncated",
                    RulebookText.values("lines", lines, "size", ForensicsZipUtil.formatSize(size))));
        }
        return out;
    }
}
