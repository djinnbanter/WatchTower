package dev.mcstatus.watchtower.core.collect.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The ledger behind the Players week view: one row per join, with the leave time and why the player left. It lives
 * in the {@code player_sessions} state section, so it follows whichever storage engine is on.
 *
 * <p>Rows are held in memory and written at most every 30 seconds, because the whole state document is read and
 * written on every state batch. Memory is the truth while the server runs; a flush replaces the section, so a
 * redone batch writes the same thing twice and nothing doubles.
 */
public final class PlayerSessionStore {

    public static final String SECTION = "player_sessions";
    public static final String KEY = "PLAYER_HISTORY_DAYS";
    public static final int DEFAULT_DAYS = 90;
    public static final int MIN_DAYS = 7;
    public static final int MAX_DAYS = 365;
    /** About 1.3 MB of state. Sized for roughly 275 sessions a day over 90 days. */
    public static final int MAX_ROWS = 25_000;
    public static final long FLUSH_EVERY_MILLIS = 30_000L;

    private static final System.Logger LOG = System.getLogger(PlayerSessionStore.class.getName());
    private static final long DAY = 86_400L;

    /** One session. {@code leave} is null while the player is still in. {@code reason} is null while open. */
    public record Row(String player, long join, Long leave, String reason) {
    }

    private final Path statePath;
    private final int days;
    private final int maxRows;
    private final LongSupplier clockMillis;
    private final Map<String, Row> rows = new HashMap<>();
    private boolean loaded;
    private boolean dirty;
    private long lastFlushMillis = Long.MIN_VALUE;

    public PlayerSessionStore(Path statePath, int retentionDays, LongSupplier clockMillis) {
        this(statePath, retentionDays, MAX_ROWS, clockMillis);
    }

    public PlayerSessionStore(Path statePath, int retentionDays, int maxRows, LongSupplier clockMillis) {
        this.statePath = statePath;
        this.days = retentionDays <= 0 ? 0 : Math.max(MIN_DAYS, Math.min(MAX_DAYS, retentionDays));
        this.maxRows = Math.max(100, maxRows);
        this.clockMillis = clockMillis;
    }

    /** Reads the conf value: 0 keeps until full, positive values clamp to 7..365 and warn once when changed. */
    public static int resolveDays(String raw, Consumer<String> warn) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_DAYS;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            warn.accept(KEY + " must be 0 (keep until full) or a whole number of days from " + MIN_DAYS + " to " + MAX_DAYS + ", not \""
                    + raw.trim() + "\". WatchTower keeps " + DEFAULT_DAYS + " days.");
            return DEFAULT_DAYS;
        }
        if (parsed == 0) {
            return 0;
        }
        int clamped = Math.max(MIN_DAYS, Math.min(MAX_DAYS, parsed));
        if (clamped != parsed) {
            warn.accept(KEY + " must be 0 or from " + MIN_DAYS + " to " + MAX_DAYS + " days, not " + parsed
                    + ". WatchTower keeps " + clamped + " days.");
        }
        return clamped;
    }

    public int retentionDays() {
        return days;
    }

    private static String key(String player, long join) {
        return player.toLowerCase(Locale.ROOT) + "|" + join;
    }

    /**
     * Adds a session or closes an open one. The same player and join time is one row. A row that already has a
     * leave time is not changed again.
     */
    public synchronized void record(String player, long join, Long leave, String reason) {
        if (player == null || player.isBlank()) {
            return;
        }
        ensureLoaded();
        String k = key(player, join);
        Row old = rows.get(k);
        for (long d = 1; old == null && d <= 2; d++) {
            // The "logged in with entity id" line and "joined the game" land a moment apart: one session.
            old = rows.get(key(player, join - d));
            if (old == null) {
                old = rows.get(key(player, join + d));
            }
            if (old != null) {
                k = key(player, old.join());
                join = old.join();
            }
        }
        if (old == null) {
            rows.put(k, new Row(player, join, leave, leave == null ? null : reason));
            dirty = true;
        } else if (old.leave() == null && leave != null) {
            rows.put(k, new Row(old.player(), join, leave, reason));
            dirty = true;
        }
    }

    /** The newest open row of this player that began at or before {@code at}, or null. */
    public synchronized Row findOpen(String player, long at) {
        ensureLoaded();
        Row best = null;
        for (Row r : rows.values()) {
            if (r.leave() == null && r.player().equalsIgnoreCase(player) && r.join() <= at
                    && (best == null || r.join() > best.join())) {
                best = r;
            }
        }
        return best;
    }

    /** Drops rows past the retention (when days > 0) and, beyond the row cap, the oldest ones. */
    public synchronized void prune() {
        ensureLoaded();
        if (days > 0) {
            long cutoff = clockMillis.getAsLong() / 1000 - days * DAY;
            if (rows.values().removeIf(r -> (r.leave() != null ? r.leave() : r.join()) < cutoff)) {
                dirty = true;
            }
        }
        if (rows.size() > maxRows) {
            List<Row> sorted = sortedRows();
            for (int i = 0; i < sorted.size() - maxRows; i++) {
                Row r = sorted.get(i);
                rows.remove(key(r.player(), r.join()));
            }
            dirty = true;
        }
    }

    /** Returns how many stored session rows in {@code state} would be removed under {@code retentionDays} and {@code maxRows}. */
    public static int countWouldRemove(JsonObject state, long nowSec, int retentionDays, int maxRows) {
        if (state == null || !state.has(SECTION) || !state.get(SECTION).isJsonObject()) {
            return 0;
        }
        JsonObject sec = state.getAsJsonObject(SECTION);
        if (!sec.has("rows") || !sec.get("rows").isJsonArray()) {
            return 0;
        }
        JsonArray arr = sec.getAsJsonArray("rows");
        int total = arr.size();
        if (total == 0) {
            return 0;
        }
        long cutoff = retentionDays > 0 ? nowSec - (long) retentionDays * DAY : Long.MIN_VALUE;
        int surviving = 0;
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject o = el.getAsJsonObject();
            long join = o.has("join") && o.get("join").isJsonPrimitive() ? o.get("join").getAsLong() : 0L;
            long ref = o.has("leave") && o.get("leave").isJsonPrimitive() ? o.get("leave").getAsLong() : join;
            if (retentionDays <= 0 || ref >= cutoff) {
                surviving++;
            }
        }
        int cap = Math.max(100, maxRows);
        int kept = Math.min(surviving, cap);
        return Math.max(0, total - kept);
    }

    /** All rows, oldest join first. A copy. */
    public synchronized List<Row> rows() {
        ensureLoaded();
        return sortedRows();
    }

    private List<Row> sortedRows() {
        List<Row> out = new ArrayList<>(rows.values());
        out.sort(Comparator.comparingLong(Row::join).thenComparing(r -> r.player().toLowerCase(Locale.ROOT)));
        return out;
    }

    /** Writes the rows when something changed and 30 seconds have passed since the last write. */
    public synchronized boolean flushIfDue() {
        ensureLoaded();
        if (!dirty) {
            return false;
        }
        long now = clockMillis.getAsLong();
        if (lastFlushMillis != Long.MIN_VALUE && now - lastFlushMillis < FLUSH_EVERY_MILLIS) {
            return false;
        }
        return flush();
    }

    /** Writes the rows now. False when nothing was written. */
    public synchronized boolean flush() {
        ensureLoaded();
        if (!loaded) {
            return false;
        }
        prune();
        JsonArray array = new JsonArray();
        for (Row r : sortedRows()) {
            JsonObject o = new JsonObject();
            o.addProperty("p", r.player());
            o.addProperty("j", r.join());
            if (r.leave() != null) {
                o.addProperty("l", r.leave());
            }
            if (r.reason() != null) {
                o.addProperty("r", r.reason());
            }
            array.add(o);
        }
        JsonObject section = new JsonObject();
        section.addProperty("v", 1);
        section.add("rows", array);
        try {
            StateManager.batch(statePath, e -> e.document().add(SECTION, section));
        } catch (IOException | RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not save the player history: {0}", e.toString());
            lastFlushMillis = clockMillis.getAsLong();
            return false;
        }
        dirty = false;
        lastFlushMillis = clockMillis.getAsLong();
        return true;
    }

    /**
     * The section as a support pack may carry it: only the last 7 days, and each name replaced by a code from a fresh
     * per-call token table, so the same player is still one player and nobody is named.
     */
    public static JsonObject forSharing(JsonObject section, long nowEpoch) {
        return forSharing(section, nowEpoch, dev.mcstatus.watchtower.core.report.support.PlayerTokens.hiding());
    }

    /**
     * As above, with the pack's own token table, so a player has the same token here as in the pack's logs when the
     * pack hides names. When the pack keeps names, the session ledger is still coded (as it always was), with a fresh
     * table for this pack only, so no fixed hash can be matched against a list of names.
     */
    public static JsonObject forSharing(JsonObject section, long nowEpoch,
            dev.mcstatus.watchtower.core.report.support.PlayerTokens tokens) {
        JsonArray kept = new JsonArray();
        long cutoff = nowEpoch - 7 * DAY;
        dev.mcstatus.watchtower.core.report.support.PlayerTokens table =
                tokens != null && tokens.isHiding() ? tokens
                        : dev.mcstatus.watchtower.core.report.support.PlayerTokens.hiding();
        if (section != null && section.get("rows") instanceof JsonArray rows) {
            for (JsonElement el : rows) {
                if (!el.isJsonObject() || !el.getAsJsonObject().has("p") || !el.getAsJsonObject().has("j")) {
                    continue;
                }
                JsonObject o = el.getAsJsonObject();
                long end = o.has("l") ? o.get("l").getAsLong() : o.get("j").getAsLong();
                if (end < cutoff) {
                    continue;
                }
                JsonObject copy = o.deepCopy();
                String name = o.get("p").getAsString();
                table.addPlayer(name, null);
                String code = table.tokenForName(name);
                copy.addProperty("p", code == null ? "player" : code);
                kept.add(copy);
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("v", 1);
        out.add("rows", kept);
        return out;
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        try {
            JsonObject doc = StateManager.loadStateObject(statePath);
            JsonElement section = doc == null ? null : doc.get(SECTION);
            if (section != null && section.isJsonObject() && section.getAsJsonObject().get("rows") instanceof JsonArray a) {
                for (JsonElement el : a) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject o = el.getAsJsonObject();
                    if (!o.has("p") || !o.has("j")) {
                        continue;
                    }
                    String p = o.get("p").getAsString();
                    long j = o.get("j").getAsLong();
                    Long l = o.has("l") ? o.get("l").getAsLong() : null;
                    String r = o.has("r") ? o.get("r").getAsString() : null;
                    rows.putIfAbsent(key(p, j), new Row(p, j, l, r));
                }
            }
            loaded = true;
        } catch (IOException | RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not read the player history: {0}", e.toString());
        }
    }
}
