package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.PlayerDirectoryCollector;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Cached player roster for the dashboard session tab.
 */
public final class PlayerRosterService {
    private static final PlayerRosterService INSTANCE = new PlayerRosterService();

    private final AtomicReference<JsonObject> cached = new AtomicReference<>(new JsonObject());

    private PlayerRosterService() {
    }

    public static PlayerRosterService get() {
        return INSTANCE;
    }

    /** Poll-scheduler hook: keeps the scanned directory. */
    public void publish(JsonObject directory) {
        cached.set(directory.deepCopy());
    }

    /** Answers from the directory the poll published. It never scans: the poll scheduler owns that. */
    public JsonObject getRoster(ServerContext server) {
        JsonObject base = cached.get();
        JsonObject copy = base != null ? base.deepCopy() : new JsonObject();
        if (server == null) {
            return copy;
        }
        // Before the first poll the directory is empty; the answer still carries the scan header fields.
        if (!copy.has("scanned_at")) {
            copy.addProperty("scanned_at", java.time.format.DateTimeFormatter.ISO_INSTANT.format(java.time.Instant.now()));
        }
        if (!copy.has("world_name")) {
            copy.addProperty("world_name", PlayerDirectoryCollector.resolveWorldName(server.serverDirectory()));
        }
        return overlayOnline(copy, sampleOnline(server));
    }

    /** Shared roster scan for ops-cache poll and dashboard API. */
    public static JsonObject scanRoster(ServerContext server) {
        String serverDir = server.serverDirectory().toAbsolutePath().toString();
        return PlayerDirectoryCollector.collect(
                serverDir,
                sampleOnline(server),
                WatchtowerPaths.statePath(server));
    }

    static JsonObject overlayOnline(JsonObject roster, List<PlayerDirectoryCollector.OnlinePlayer> onlinePlayers) {
        JsonArray players = roster.has("players") ? roster.getAsJsonArray("players") : new JsonArray();
        Map<String, JsonObject> byUuid = new HashMap<>();
        Map<String, JsonObject> byName = new HashMap<>();
        for (JsonElement el : players) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject p = el.getAsJsonObject();
            if (p.has("uuid")) {
                String storedKey = PlayerDirectoryCollector.normalizeUuid(p.get("uuid").getAsString());
                if (storedKey != null) {
                    byUuid.put(storedKey, p);
                }
            }
            if (p.has("name")) {
                byName.put(p.get("name").getAsString().toLowerCase(Locale.ROOT), p);
            }
            p.addProperty("online", false);
            p.remove("ping");
            p.remove("dimension");
        }

        Set<String> seen = new HashSet<>();
        for (PlayerDirectoryCollector.OnlinePlayer op : onlinePlayers) {
            if (op.name() == null || op.name().isBlank()) {
                continue;
            }
            String uuid = PlayerDirectoryCollector.normalizeUuid(op.uuid());
            JsonObject row = uuid != null ? byUuid.get(uuid) : null;
            if (row != null) {
                String oldName = row.has("name") ? row.get("name").getAsString().toLowerCase(Locale.ROOT) : null;
                row.addProperty("name", op.name());
                if (oldName != null && byName.get(oldName) == row) {
                    byName.remove(oldName);
                }
                byName.put(op.name().toLowerCase(Locale.ROOT), row);
            } else {
                row = byName.get(op.name().toLowerCase(Locale.ROOT));
            }
            if (row == null) {
                row = new JsonObject();
                row.addProperty("name", op.name());
                row.addProperty("uuid", uuid != null ? uuid : "online:" + op.name().toLowerCase(Locale.ROOT));
                players.add(row);
            }
            row.addProperty("online", true);
            row.addProperty("ping", op.ping());
            if (op.dimension() != null && !op.dimension().isBlank()) {
                row.addProperty("dimension", op.dimension());
            }
            seen.add(row.get("uuid").getAsString());
        }

        int onlineCount = 0;
        for (JsonElement el : players) {
            if (el.isJsonObject() && el.getAsJsonObject().has("online")
                    && el.getAsJsonObject().get("online").getAsBoolean()) {
                onlineCount++;
            }
        }
        roster.add("players", players);
        roster.addProperty("online_count", onlineCount);
        roster.addProperty("known_count", players.size());
        return roster;
    }

    /** The last list the server thread read. Other threads answer from it and never touch the live player list. */
    private static volatile List<PlayerDirectoryCollector.OnlinePlayer> tickOnline = List.of();

    /** A world stop: the next server start must not show this world's players. */
    public static void resetForStop() {
        tickOnline = List.of();
        INSTANCE.cached.set(new JsonObject());
    }

    /** Reads the online players on the tick and keeps the list for the other threads. */
    public static void recordOnline(ServerContext server) {
        if (server != null && ServerThread.isCurrent()) {
            List<PlayerDirectoryCollector.OnlinePlayer> fresh = readOnline(server);
            tickOnline = fresh;
            INSTANCE.cached.updateAndGet(base -> mergeNewlySeen(base, fresh));
        }
    }

    /**
     * Adds players seen online who are not in the published directory yet, shaped like a fresh scan row
     * (name, uuid, online false; no ping, dimension or playtime). The next poll replaces the directory.
     */
    static JsonObject mergeNewlySeen(JsonObject base, List<PlayerDirectoryCollector.OnlinePlayer> online) {
        if (online.isEmpty()) {
            return base;
        }
        JsonArray players = base != null && base.has("players") && base.get("players").isJsonArray()
                ? base.getAsJsonArray("players") : new JsonArray();
        Set<String> uuids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (JsonElement el : players) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject p = el.getAsJsonObject();
            if (p.has("uuid")) {
                String key = PlayerDirectoryCollector.normalizeUuid(p.get("uuid").getAsString());
                uuids.add(key != null ? key : p.get("uuid").getAsString());
            }
            if (p.has("name")) {
                names.add(p.get("name").getAsString().toLowerCase(Locale.ROOT));
            }
        }
        // Read-only pass first: the directory is copied only when someone new turns up, so the usual tick copies nothing.
        List<JsonObject> added = new ArrayList<>();
        for (PlayerDirectoryCollector.OnlinePlayer op : online) {
            if (op == null || op.name() == null || op.name().isBlank()) {
                continue;
            }
            String lower = op.name().toLowerCase(Locale.ROOT);
            String uuid = PlayerDirectoryCollector.normalizeUuid(op.uuid());
            if (uuid == null) {
                uuid = "online:" + lower;
            }
            if (uuids.contains(uuid) || names.contains(lower)) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("name", op.name());
            row.addProperty("uuid", uuid);
            row.addProperty("online", false);
            added.add(row);
            uuids.add(uuid);
            names.add(lower);
        }
        if (added.isEmpty()) {
            return base;
        }
        JsonObject copy = base != null ? base.deepCopy() : new JsonObject();
        JsonArray out = copy.has("players") && copy.get("players").isJsonArray()
                ? copy.getAsJsonArray("players") : new JsonArray();
        for (JsonObject row : added) {
            out.add(row);
        }
        copy.add("players", out);
        copy.addProperty("known_count", out.size());
        return copy;
    }

    private static List<PlayerDirectoryCollector.OnlinePlayer> sampleOnline(ServerContext server) {
        if (ServerThread.isCurrent()) {
            List<PlayerDirectoryCollector.OnlinePlayer> fresh = readOnline(server);
            tickOnline = fresh;
            return fresh;
        }
        return tickOnline;
    }

    private static List<PlayerDirectoryCollector.OnlinePlayer> readOnline(ServerContext server) {
        List<PlayerDirectoryCollector.OnlinePlayer> out = new ArrayList<>();
        for (var player : server.onlinePlayers()) {
            out.add(new PlayerDirectoryCollector.OnlinePlayer(
                    player.name(),
                    player.uuid(),
                    player.ping(),
                    player.dimension()));
        }
        return List.copyOf(out);
    }

    /** Test hook: forget the kept list and the scanned roster. */
    static void clearForTest() {
        tickOnline = List.of();
        INSTANCE.cached.set(new JsonObject());
    }
}
