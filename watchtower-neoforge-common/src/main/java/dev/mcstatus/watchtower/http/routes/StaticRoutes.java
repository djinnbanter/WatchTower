package dev.mcstatus.watchtower.http.routes;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

public final class StaticRoutes {
    private static final String WEB_PREFIX = "assets/watchtower/web/";
    private static final String FAVICON_ICO = WEB_PREFIX + "favicon.ico";
    private static final String FAVICON_PNG = WEB_PREFIX + "favicon-32.png";

    private StaticRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(new Route(
                "/",
                Set.of("GET"),
                Access.PUBLIC,
                null,
                0,
                Upload.NONE,
                false,
                false,
                req -> handleRoot(req.exchange())));
    }

    private static void handleRoot(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String favicon = faviconResource(path);
        if (favicon != null) {
            serveResource(ex, favicon, contentTypeForWebAsset(favicon));
            return;
        }
        if ("/".equals(path) || path.isEmpty() || path.endsWith(".html")) {
            serveDashboardIndex(ex);
            return;
        }
        String name = path.startsWith("/") ? path.substring(1) : path;
        if (name.isEmpty() || name.contains("..")) {
            DashboardHttpServer.send(ex, 404, "text/plain", "Not found");
            return;
        }
        serveResource(ex, WEB_PREFIX + name, contentTypeForWebAsset(name));
    }

    /**
     * The packaged file behind the two old browser favicon paths, or null for any other path. The svg, the 32 px png and
     * the touch icon are plain files under the web folder and need no special case. All are public, before sign-in.
     */
    static String faviconResource(String path) {
        if ("/favicon.ico".equals(path)) {
            return FAVICON_ICO;
        }
        if ("/favicon.png".equals(path)) {
            return FAVICON_PNG;
        }
        return null;
    }

    public static String cacheControl(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String file = name.replace('\\', '/');
        if (file.endsWith(".html")) {
            return "no-store";
        }
        // Plain text (the licence list) is never a hashed build file, even when its name ends in -eightchars.
        if (file.endsWith(".txt")) {
            return "private, max-age=300";
        }
        if (hashedAsset(file)) {
            return "public, max-age=31536000, immutable";
        }
        if (file.endsWith(".js") || file.endsWith(".mjs") || file.endsWith(".css")) {
            return "no-store";
        }
        if (file.endsWith(".png") || file.endsWith(".svg") || file.endsWith(".woff2") || file.endsWith(".ico")) {
            return "private, max-age=300";
        }
        return null;
    }

    /** Eight base64url characters before the extension, with a hyphen immediately before them. */
    private static boolean hashedAsset(String file) {
        if (!file.contains("/assets/") && !file.startsWith("assets/")) {
            return false;
        }
        int slash = file.lastIndexOf('/');
        String base = slash >= 0 ? file.substring(slash + 1) : file;
        int dot = base.lastIndexOf('.');
        if (dot < 9) {
            return false;
        }
        int hashAt = dot - 8;
        if (base.charAt(hashAt - 1) != '-') {
            return false;
        }
        for (int i = hashAt; i < dot; i++) {
            char c = base.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_')) {
                return false;
            }
        }
        return true;
    }

    private static void serveDashboardIndex(HttpExchange ex) throws IOException {
        try (InputStream in = StaticRoutes.class.getClassLoader().getResourceAsStream(WEB_PREFIX + "index.html")) {
            if (in == null) {
                DashboardHttpServer.send(ex, 404, "text/plain", "Not found: " + WEB_PREFIX + "index.html");
                return;
            }
            String html = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            html = injectEmbeddedFlag(html);
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            Headers h = ex.getResponseHeaders();
            DashboardAuthHttp.applySecurityHeaders(h);
            h.set("Content-Type", "text/html; charset=utf-8");
            h.set("Cache-Control", cacheControl("index.html"));
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    /**
     * Source {@code index.html} is shared with static preview (no embedded flag).
     * Inject {@code data-embedded="true"} so the browser uses LiveSource, not fixtures.
     * Must tolerate extra attrs on {@code <html>} (e.g. {@code data-skin="aero"}).
     */
    public static String injectEmbeddedFlag(String html) {
        if (html == null || html.contains("data-embedded=\"true\"")) {
            return html;
        }
        return html.replaceFirst(
                "(?i)(<html\\b)([^>]*)(>)",
                "$1$2 data-embedded=\"true\"$3"
        );
    }

    static String contentTypeForWebAsset(String name) {
        if (name.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (name.endsWith(".js") || name.endsWith(".mjs")) {
            return "application/javascript; charset=utf-8";
        }
        if (name.endsWith(".map")) {
            return "application/json; charset=utf-8";
        }
        if (name.endsWith(".woff")) {
            return "font/woff";
        }
        if (name.endsWith(".ttf")) {
            return "font/ttf";
        }
        if (name.endsWith(".png")) {
            return "image/png";
        }
        if (name.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (name.endsWith(".ico")) {
            return "image/x-icon";
        }
        if (name.endsWith(".json")) {
            return "application/json; charset=utf-8";
        }
        if (name.endsWith(".woff2")) {
            return "font/woff2";
        }
        if (name.endsWith(".txt")) {
            return "text/plain; charset=utf-8";
        }
        return "application/octet-stream";
    }

    private static void serveResource(HttpExchange ex, String classpath, String contentType) throws IOException {
        try (InputStream in = StaticRoutes.class.getClassLoader().getResourceAsStream(classpath)) {
            if (in == null) {
                DashboardHttpServer.send(ex, 404, "text/plain", "Not found: " + classpath);
                return;
            }
            byte[] bytes = in.readAllBytes();
            Headers h = ex.getResponseHeaders();
            DashboardAuthHttp.applySecurityHeaders(h);
            h.set("Content-Type", contentType);
            String cache = cacheControl(classpath);
            if (cache != null) {
                h.set("Cache-Control", cache);
            }
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }
}
