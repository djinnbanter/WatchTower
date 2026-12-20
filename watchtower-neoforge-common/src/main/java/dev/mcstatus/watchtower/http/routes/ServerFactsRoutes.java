package dev.mcstatus.watchtower.http.routes;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.WatchtowerConfStore;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelLabels;
import dev.mcstatus.watchtower.core.panel.PanelResolver;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@code GET /api/server-facts}: the versions the Settings and Setup boards list under "this server". Any signed-in
 * role may read it. It carries no folder paths and no host name. The answer is built once per server and kept,
 * because none of these facts change while the server runs. A fact the server cannot name is left out of the body,
 * not sent as null, so a client reads a missing key as "unknown".
 */
public final class ServerFactsRoutes {
    /** This mod only runs on NeoForge. The name is for people, so it is spelled the way NeoForge spells it. */
    static final String LOADER_NAME = "NeoForge";

    private static final Gson GSON = new Gson();
    private static final AtomicInteger BUILDS = new AtomicInteger();
    private static volatile Cached cached;

    private record Cached(ServerContext context, byte[] bytes) {
    }

    private ServerFactsRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/server-facts", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, true, ServerFactsRoutes::handle));
    }

    /** How many times the body was built. A test reads it to check the answer is kept. */
    public static int buildCountForTest() {
        return BUILDS.get();
    }

    private static void handle(Request req) throws IOException {
        ServerContext context = req.server();
        byte[] bytes = bytesFor(context);
        HttpExchange ex = req.exchange();
        Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static byte[] bytesFor(ServerContext context) {
        Cached now = cached;
        if (now != null && now.context() == context) {
            return now.bytes();
        }
        synchronized (ServerFactsRoutes.class) {
            now = cached;
            if (now != null && now.context() == context) {
                return now.bytes();
            }
            byte[] bytes = GSON.toJson(build(context)).getBytes(StandardCharsets.UTF_8);
            cached = new Cached(context, bytes);
            return bytes;
        }
    }

    /** The body. Public so a test can read it without a socket. */
    public static JsonObject build(ServerContext context) {
        BUILDS.incrementAndGet();
        JsonObject out = new JsonObject();
        out.addProperty("minecraft", text(context.minecraftVersion()));
        out.addProperty("loader", LOADER_NAME);
        put(out, "loader_version", context.loaderVersion());
        out.addProperty("java", text(System.getProperty("java.version")));
        put(out, "java_vendor", System.getProperty("java.vendor"));
        out.addProperty("watchtower", text(context.modVersion()));

        JsonObject spark = new JsonObject();
        boolean loaded = context.isModLoaded("spark");
        spark.addProperty("loaded", loaded);
        put(spark, "version", loaded ? context.modVersionOf("spark") : null);
        out.add("spark", spark);

        JsonObject panel = new JsonObject();
        put(panel, "name", panelName(context));
        // PanelInfo carries no version today, so panel.version is never sent until a detector reads one.
        out.add("panel", panel);
        return out;
    }

    private static String panelName(ServerContext context) {
        try {
            Map<String, String> map = new HashMap<>();
            WatchtowerConf conf = WatchtowerConfStore.forServerDir(context.serverDirectory()).currentFresh();
            map.putAll(conf.present());
            map.put("SERVER_DIR", context.serverDirectory().toAbsolutePath().toString());
            PanelInfo panel = PanelResolver.resolve(map, context.serverDirectory());
            String id = panel == null ? null : panel.panelId();
            if (id == null || id.isBlank() || "none".equals(id) || "unknown".equals(id)) {
                return null;
            }
            return PanelLabels.displayName(id);
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }

    /** Adds the key only when there is a value. */
    private static void put(JsonObject out, String key, String value) {
        if (value != null && !value.isBlank()) {
            out.addProperty(key, value.strip());
        }
    }
}
