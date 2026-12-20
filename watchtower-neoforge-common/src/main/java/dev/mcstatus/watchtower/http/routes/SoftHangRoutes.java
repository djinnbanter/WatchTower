package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.SupportSafePaths;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

public final class SoftHangRoutes {
    private SoftHangRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/soft-hang/dump", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, SoftHangRoutes::handleSoftHangDump));
    }

    private static void handleSoftHangDump(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String file = req.query().get("file");
        Path hangsDir = WatchtowerFiles.hangsDir(server.serverDirectory());
        Path target = null;
        if (file != null && !file.isBlank()) {
            String bare = file.substring(Math.max(file.lastIndexOf('/'), file.lastIndexOf('\\')) + 1);
            if (!SupportSafePaths.isSafeBasename(bare)) {
                DashboardHttpServer.send(ex, 400, "text/plain", "Invalid file");
                return;
            }
            if (!(bare.endsWith(".txt") || bare.endsWith(".log"))) {
                DashboardHttpServer.send(ex, 400, "text/plain", "Invalid file type");
                return;
            }
            target = SupportSafePaths.resolveBasename(hangsDir, bare);
        } else if (Files.isDirectory(hangsDir)) {
            try (var stream = Files.list(hangsDir)) {
                target = stream
                        .filter(p -> {
                            String n = p.getFileName().toString();
                            return Files.isRegularFile(p) && (n.endsWith(".txt") || n.endsWith(".log"));
                        })
                        .max((a, b) -> {
                            try {
                                return Files.getLastModifiedTime(a).compareTo(Files.getLastModifiedTime(b));
                            } catch (Exception e) {
                                return 0;
                            }
                        })
                        .orElse(null);
            }
        }
        if (target == null || !Files.isRegularFile(target)) {
            DashboardHttpServer.send(ex, 404, "text/plain", "Hang dump not found");
            return;
        }
        final int maxChars = 256 * 1024;
        String raw = Files.readString(target, StandardCharsets.UTF_8);
        boolean truncated = raw.length() > maxChars;
        if (truncated) {
            raw = raw.substring(0, maxChars);
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("file", target.getFileName().toString());
        out.addProperty("path", "watchtower/hangs/" + target.getFileName());
        out.addProperty("content", raw);
        out.addProperty("truncated", truncated);
        out.addProperty("size", Files.size(target));
        DashboardHttpServer.sendJson(ex, 200, out);
    }
}
