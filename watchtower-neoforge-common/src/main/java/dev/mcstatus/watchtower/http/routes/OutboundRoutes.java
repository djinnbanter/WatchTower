package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.PlayerRosterService;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.core.collect.world.PlayerDirectoryCollector;
import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.net.OutboundRefused;
import dev.mcstatus.watchtower.core.net.OutboundStatus;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpResponse;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Internet use (R52 T2c): the list of every call the server can make, and the player head proxy. The browser never
 * contacts crafthead.net; this server does, through {@code Outbound}, only for players it has seen, and keeps the
 * picture for 24 hours. The fetch runs on the dashboard's own request pool, never on the server thread.
 */
public final class OutboundRoutes {

    static final String AVATAR_PREFIX = "/api/avatar/";
    private static final int AVATAR_SIZE = 64;
    private static final Pattern UUID_PLAIN = Pattern.compile("[0-9a-fA-F]{32}");
    private static final Pattern UUID_DASHED = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final String USER_AGENT = "WatchTower/avatar";

    /** One picture fetched from the internet. */
    @FunctionalInterface
    interface Fetcher {
        byte[] fetch(String uuid) throws IOException;
    }

    private OutboundRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return routes(OutboundRoutes::fetchThroughTheDoor, OutboundRoutes::seenPlayers);
    }

    static List<Route> routes(Fetcher fetcher, Function<ServerContext, Set<String>> seen) {
        return List.of(
                new Route("/api/outbound", Set.of("GET"), Access.ROLE_OWNER, null, 0, Upload.NONE,
                        false, false, true, false, OutboundRoutes::handleList),
                new Route(AVATAR_PREFIX, Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, true, req -> handleAvatar(req, fetcher, seen)));
    }

    private static void handleList(Request req) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("off_copy", OutboundRefused.OFF_COPY);
        JsonArray calls = new JsonArray();
        for (OutboundStatus s : Internet.outbound().status()) {
            JsonObject row = new JsonObject();
            row.addProperty("name", s.name());
            row.addProperty("sends", s.sends());
            JsonArray hosts = new JsonArray();
            s.hosts().forEach(hosts::add);
            row.add("hosts", hosts);
            row.addProperty("conf_key", s.confKey());
            row.addProperty("on", s.on());
            row.addProperty("default_on", s.defaultOn());
            calls.add(row);
        }
        body.add("calls", calls);
        DashboardHttpServer.sendJson(req.exchange(), 200, body);
    }

    private static boolean avatarsOn() {
        return Internet.outbound().status().stream()
                .anyMatch(s -> s.name().equals(OutboundCalls.PLAYER_AVATARS.name()) && s.on());
    }

    private static void handleAvatar(Request req, Fetcher fetcher, Function<ServerContext, Set<String>> seen)
            throws IOException {
        HttpExchange ex = req.exchange();
        String path = ex.getRequestURI().getPath();
        String raw = path.length() > AVATAR_PREFIX.length() ? path.substring(AVATAR_PREFIX.length()) : "";
        String uuid = normalize(raw);
        if (uuid == null) {
            ErrorBody.send(ex, 400, "bad_request", RulebookText.say("text.outbound.avatar_bad_id", RulebookText.values()));
            return;
        }
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", RulebookText.say("text.outbound.avatar_server_not_ready", RulebookText.values()));
            return;
        }
        // Switched off means off for everyone, before anything about the player is said.
        if (!avatarsOn()) {
            ErrorBody.send(ex, 403, "turned_off", OutboundRefused.OFF_COPY);
            return;
        }
        // Only players this server has seen: the proxy is never an open fetcher.
        if (!seen.apply(server).contains(uuid)) {
            ErrorBody.send(ex, 404, "not_found", RulebookText.say("text.outbound.avatar_unknown_player", RulebookText.values()));
            return;
        }
        AvatarCache cache = new AvatarCache(WatchtowerPaths.watchtowerRoot(server).resolve("avatars"));
        Optional<byte[]> hit = cache.fresh(uuid);
        byte[] image = hit.orElse(null);
        if (image == null) {
            try {
                image = fetcher.fetch(uuid);
                if (imageType(image) == null) {
                    throw new IOException("The picture service sent something that is not an image.");
                }
                cache.put(uuid, image);
            } catch (OutboundRefused e) {
                if (e.reason() == OutboundRefused.Reason.OFF) {
                    ErrorBody.send(ex, 403, "turned_off", Internet.plainReason(e));
                    return;
                }
                Optional<byte[]> stale = cache.any(uuid);
                if (stale.isEmpty()) {
                    ErrorBody.send(ex, 502, "avatar_unavailable", Internet.plainReason(e));
                    return;
                }
                image = stale.get();
            } catch (IOException e) {
                Optional<byte[]> stale = cache.any(uuid);
                if (stale.isEmpty()) {
                    ErrorBody.send(ex, 502, "avatar_unavailable", RulebookText.say("text.outbound.avatar_fetch_failed", RulebookText.values()));
                    return;
                }
                image = stale.get();
            }
        }
        send(ex, image);
    }

    private static void send(HttpExchange ex, byte[] image) throws IOException {
        Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Content-Type", imageType(image));
        h.set("Cache-Control", "private, max-age=86400");
        ex.sendResponseHeaders(200, image.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(image);
        }
    }

    /** The 32-character lower-case form of a dashed or undashed player id, or null when it is neither. */
    static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        if (UUID_PLAIN.matcher(raw).matches() || UUID_DASHED.matcher(raw).matches()) {
            return raw.replace("-", "").toLowerCase(Locale.ROOT);
        }
        return null;
    }

    /** PNG by its first bytes (the picture service sends PNG only); anything else is not served. */
    static String imageType(byte[] b) {
        if (b == null) {
            return null;
        }
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        return null;
    }

    private static byte[] fetchThroughTheDoor(String uuid) throws IOException {
        URI uri = URI.create("https://crafthead.net/avatar/" + uuid + "/" + AVATAR_SIZE);
        HttpResponse<byte[]> response = Internet.outbound().get(
                OutboundCalls.PLAYER_AVATARS.name(), uri, Map.of("User-Agent", USER_AGENT));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("HTTP " + response.statusCode());
        }
        return response.body();
    }

    /** Every player this server has a record of, as 32-character ids. */
    private static Set<String> seenPlayers(ServerContext server) {
        Set<String> out = new HashSet<>();
        JsonArray players = PlayerRosterService.get().getRoster(server).getAsJsonArray("players");
        if (players == null) {
            return out;
        }
        players.forEach(el -> {
            if (el.isJsonObject() && el.getAsJsonObject().has("uuid")) {
                String id = PlayerDirectoryCollector.normalizeUuid(el.getAsJsonObject().get("uuid").getAsString());
                if (id != null && !id.startsWith("online:")) {
                    out.add(id);
                }
            }
        });
        return out;
    }
}
