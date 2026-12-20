package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.PlayerEndReason;
import dev.mcstatus.watchtower.core.collect.world.PlayerSessionStore;
import dev.mcstatus.watchtower.core.collect.world.PlayerWeekBuilder;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the player session ledger: fed from the live log tail and topped up from the 600 s window scan. It runs on
 * the background scan threads only. The rows sit in memory and reach the state file at most every 30 seconds.
 */
public final class PlayerSessionService {

    private static volatile PlayerSessionService INSTANCE = new PlayerSessionService();

    private PlayerSessionStore store;
    private Path storeState;

    private PlayerSessionService() {
    }

    public static PlayerSessionService get() {
        return INSTANCE;
    }

    /** The store for this server's state file. Reads the conf once per store, so a bad value warns once. */
    public synchronized PlayerSessionStore store(ServerContext server) {
        Path state = WatchtowerPaths.statePath(server);
        if (store == null || !state.equals(storeState)) {
            String raw = WatchtowerConfStore.forServerDir(server.serverDirectory()).currentFresh()
                    .raw(ConfKeys.PLAYER_HISTORY_DAYS.name()).orElse("");
            int days = PlayerSessionStore.resolveDays(raw, line -> ModRuntime.logger().warn(line));
            store = new PlayerSessionStore(state, days, System::currentTimeMillis);
            storeState = state;
        }
        return store;
    }

    /** Adds what one tail scan saw: joins, leaves with their reasons, and refused joins. Never throws. */
    public void feed(ServerContext server, OpsLogTailScanner.ScanResult scan) {
        try {
            PlayerSessionStore s = store(server);
            for (JsonObject ev : scan.activityEvents()) {
                String type = text(ev, "type");
                String player = cleanName(text(ev, "detail"));
                Long when = epoch(text(ev, "time"));
                if (player == null || when == null) {
                    continue;
                }
                if ("player_join".equals(type)) {
                    s.record(player, when, null, null);
                } else if ("player_leave".equals(type)) {
                    String reason = text(ev, "end_reason");
                    closeOpen(s, player, when, reason == null ? PlayerEndReason.LEFT : reason);
                }
            }
            for (JsonObject rej : scan.joinRejections()) {
                String player = cleanName(text(rej, "player"));
                Long when = epoch(text(rej, "time"));
                if (player != null && when != null) {
                    s.record(player, when, when, PlayerEndReason.TURNED_AWAY);
                }
            }
            s.flushIfDue();
        } catch (RuntimeException e) {
            ModRuntime.logger().debug("Player history update failed: {}", e.toString());
        }
    }

    /** The newest open row of the player gets the leave; with no open row the leave is ignored. */
    private static void closeOpen(PlayerSessionStore s, String player, long leave, String reason) {
        PlayerSessionStore.Row open = s.findOpen(player, leave);
        if (open != null) {
            s.record(open.player(), open.join(), leave, reason);
        }
    }

    /** Sessions from the 600 s window scan: adds missing rows and closes open ones the scan saw end. */
    public void topUp(ServerContext server, List<JsonObject> sessions) {
        try {
            PlayerSessionStore s = store(server);
            for (JsonObject o : sessions) {
                String player = cleanName(text(o, "player"));
                Long join = epoch(text(o, "join"));
                if (player == null || join == null) {
                    continue;
                }
                Long leave = epoch(text(o, "leave"));
                s.record(player, join, leave, text(o, "end_reason"));
            }
            s.flushIfDue();
        } catch (RuntimeException e) {
            ModRuntime.logger().debug("Player history top-up failed: {}", e.toString());
        }
    }

    /** The body of GET /api/players/week. */
    public JsonObject week(ServerContext server) {
        return week(server, null);
    }

    /** The same body for the 7 days ending at {@code before} (null means the last 7 days). */
    public JsonObject week(ServerContext server, Instant before) {
        Set<String> online = new HashSet<>();
        Map<String, String> uuids = new HashMap<>();
        for (JsonElement el : rosterPlayers(server)) {
            JsonObject p = el.getAsJsonObject();
            String name = text(p, "name");
            if (name == null) {
                continue;
            }
            String key = name.toLowerCase(Locale.ROOT);
            String uuid = text(p, "uuid");
            if (uuid != null && !uuid.startsWith("online:")) {
                uuids.put(key, uuid);
            }
            if (p.has("online") && p.get("online").getAsBoolean()) {
                online.add(key);
            }
        }
        return PlayerWeekBuilder.build(store(server).rows(), online, uuids, Instant.now(), ZoneId.systemDefault(), before);
    }

    /** Adds {@code last_seen} to each offline row of a players roster whose name has a closed visit in the ledger. */
    public void addLastSeen(JsonObject roster, ServerContext server) {
        try {
            Map<String, Long> seen = PlayerWeekBuilder.lastSeenByName(store(server).rows());
            for (JsonElement el : roster.has("players") && roster.get("players").isJsonArray()
                    ? roster.getAsJsonArray("players") : new JsonArray()) {
                JsonObject p = el.getAsJsonObject();
                String name = text(p, "name");
                boolean online = p.has("online") && p.get("online").getAsBoolean();
                Long at = name == null ? null : seen.get(name.toLowerCase(Locale.ROOT));
                if (!online && at != null) {
                    p.addProperty("last_seen", Instant.ofEpochSecond(at).toString());
                } else {
                    p.remove("last_seen");
                }
            }
        } catch (RuntimeException e) {
            ModRuntime.logger().debug("Player last seen failed: {}", e.toString());
        }
    }

    private static JsonArray rosterPlayers(ServerContext server) {
        JsonObject roster = PlayerRosterService.get().getRoster(server);
        return roster.has("players") && roster.get("players").isJsonArray() ? roster.getAsJsonArray("players") : new JsonArray();
    }

    /** Writes any waiting rows now (a world stop). */
    public synchronized void flushNow() {
        if (store != null) {
            store.flush();
        }
    }

    /** A world stop: write what is waiting, then forget the store so the next start reads the conf again. */
    public static void resetInstanceForStop() {
        PlayerSessionService s = INSTANCE;
        synchronized (s) {
            s.flushNow();
            s.store = null;
            s.storeState = null;
        }
    }

    /** Test only: serves this ledger for this state file. */
    synchronized void installStoreForTest(Path statePath, PlayerSessionStore seeded) {
        store = seeded;
        storeState = statePath;
    }

    static void installForTest(PlayerSessionService replacement) {
        INSTANCE = replacement;
    }

    static void restoreForTest() {
        INSTANCE = new PlayerSessionService();
    }

    /** A joined-name from the log, without a trailing address such as {@code [/1.2.3.4:5555]}. */
    static String cleanName(String raw) {
        if (raw == null) {
            return null;
        }
        String n = raw.strip();
        int bracket = n.indexOf("[/");
        if (bracket > 0) {
            n = n.substring(0, bracket);
        }
        return n.isBlank() || "?".equals(n) ? null : n;
    }

    private static String text(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static Long epoch(String iso) {
        if (iso == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(iso).toEpochSecond();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
