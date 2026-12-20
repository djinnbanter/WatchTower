package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.SupportRedactor;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.TimeParse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Which saved rows of caught errors a crash has told. A row keeps the ids of its errors: a short hash of the key, and of the
 * two texts a crash row may show (see {@link CrashStack.Caught}), all of masked text, so no text of a log is kept. It goes when
 * a later crash tells every error it holds: the server stopped on an error with the same key (the log), or a crash row of the
 * same mod shows the same text (a report). A text with no message is too common to tell anything. A row with more errors than
 * are kept stays.
 */
public final class ToldErrors {

    private static final String ERRORS = "errors";
    private static final String MORE = "errors_more";
    private static final String TOLD = "told_error";
    private static final int MAX_ERRORS = 8;
    /** The exception text of a crash row has at most this many characters. */
    private static final int CRASH_TEXT = 200;
    /** A report is written just before the last lines of its log. */
    private static final long SLACK_SECONDS = 60;

    private ToldErrors() {
    }

    /** Keeps one error on a row. */
    static void add(JsonObject row, CrashStack.Caught error) {
        if (error == null || error.key().isBlank()) {
            return;
        }
        JsonArray one = ids(error);
        JsonObject from = new JsonObject();
        JsonArray list = new JsonArray();
        list.add(one);
        from.add(ERRORS, list);
        merge(row, from);
    }

    /** The three hashes of an error. An error that was read back from a state file is hashes already. */
    static JsonArray ids(CrashStack.Caught error) {
        JsonArray one = new JsonArray();
        boolean read = HASH.matcher(error.key()).matches();
        one.add(read ? error.key() : hash(error.key()));
        one.add(read ? error.head() : textHash(error.head()));
        one.add(read ? error.shown() : textHash(error.shown()));
        return one;
    }

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{16}");

    /** The hash of an error key ({@link CrashStack#errorKey}) or of an exception text, of masked text. */
    static String hash(String text) {
        int at = text.lastIndexOf('\n');
        String masked = at < 0 ? SupportRedactor.redactLine(text) : SupportRedactor.redactLine(text.substring(0, at)) + text.substring(at);
        try {
            byte[] sum = MessageDigest.getInstance("SHA-256").digest(masked.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sum, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The hash of an exception text as a crash row shows it, or "" when it has no message. */
    private static String textHash(String text) {
        String s = CrashStack.plainHead(text);
        s = SupportRedactor.redactLine(s.length() > CRASH_TEXT ? s.substring(0, CRASH_TEXT) : s);
        return s.contains(": ") ? hash(s.length() > CRASH_TEXT ? s.substring(0, CRASH_TEXT) : s) : "";
    }

    /** Adds the errors of an earlier row of the same key. */
    public static void merge(JsonObject row, JsonObject earlier) {
        if (!earlier.has(ERRORS) && !earlier.has(MORE)) {
            return;
        }
        Set<JsonElement> all = new LinkedHashSet<>(list(earlier, ERRORS).asList());
        all.addAll(list(row, ERRORS).asList());
        JsonArray kept = new JsonArray();
        all.stream().limit(MAX_ERRORS).forEach(kept::add);
        row.add(ERRORS, kept);
        if (all.size() > MAX_ERRORS || earlier.has(MORE)) {
            row.addProperty(MORE, true);
        }
    }

    /** Takes the ids out of a document that leaves the server: they are only for the next scan. */
    public static void strip(JsonObject doc) {
        JsonObject block = doc.has(OpsCacheSchema.SILENT_FAILS) && doc.get(OpsCacheSchema.SILENT_FAILS).isJsonObject()
                ? doc.getAsJsonObject(OpsCacheSchema.SILENT_FAILS) : new JsonObject();
        for (JsonElement e : list(block, OpsCacheSchema.SILENT_FAILS_ENTRIES)) {
            if (e.isJsonObject()) {
                stripRow(e.getAsJsonObject());
            }
        }
    }

    /** The same for one row. */
    public static void stripRow(JsonObject row) {
        row.remove(ERRORS);
        row.remove(MORE);
    }

    /** Says that the server stopped on the error with this hash, and the mod it proves or null. It is no row and is never saved. */
    static JsonObject marker(String mod, String key) {
        JsonObject out = new JsonObject();
        out.addProperty(TOLD, key);
        if (mod != null) {
            out.addProperty("mod_id", mod);
        }
        return out;
    }

    /** The text of a marker that tells the whole row with this key. */
    static String rowKey(String key) {
        return "row:" + key;
    }

    /** True for the marker of the row with this key. */
    static boolean isRowMarker(JsonObject marker, String key) {
        return rowKey(key).equals(Json.str(marker, TOLD, ""));
    }

    public static boolean isMarker(JsonObject row) {
        return row != null && row.has(TOLD);
    }

    /** True when the markers tell every error of the row, or the row itself. */
    public static boolean toldBy(JsonObject row, List<JsonObject> incoming) {
        if (incoming == null) {
            return false;
        }
        if (incoming.stream().anyMatch(m -> isMarker(m) && isRowMarker(m, Json.str(row, "key", "")))) {
            return true;
        }
        return every(row, e -> incoming.stream().anyMatch(m -> isMarker(m)
                && (mod(row).isEmpty() || Json.str(m, "mod_id", "").isEmpty() || mod(row).equals(Json.str(m, "mod_id", "")))
                && e.get(0).getAsString().equals(Json.str(m, TOLD, ""))));
    }

    /** True when the crash rows tell every error of the row, and none of these crashes is older than the row. */
    public static boolean toldBy(JsonObject row, JsonObject crashes) {
        JsonArray entries = list(crashes == null ? new JsonObject() : crashes, "entries");
        if (entries.isEmpty() || mod(row).isEmpty()) {
            return false;
        }
        long since = seenEpoch(row);
        return every(row, e -> {
            for (JsonElement el : entries) {
                if (el.isJsonObject() && mod(row).equals(Json.str(el.getAsJsonObject(), "primary_mod_id", ""))
                        && number(el.getAsJsonObject(), "mtime") + SLACK_SECONDS >= since
                        && shows(Json.str(el.getAsJsonObject(), "exception", ""), e)) {
                    return true;
                }
            }
            return false;
        });
    }

    private static boolean shows(String exception, JsonArray error) {
        String shown = textHash(exception);
        return !shown.isEmpty() && (shown.equals(error.get(1).getAsString()) || shown.equals(error.get(2).getAsString()));
    }

    private static boolean every(JsonObject row, java.util.function.Predicate<JsonArray> told) {
        JsonArray errors = list(row, ERRORS);
        if (errors.isEmpty() || row.has(MORE)) {
            return false;
        }
        for (JsonElement e : errors) {
            if (!e.isJsonArray() || e.getAsJsonArray().size() != 3 || !told.test(e.getAsJsonArray())) {
                return false;
            }
        }
        return true;
    }

    private static String mod(JsonObject row) {
        return Json.str(row, "mod_id", "");
    }

    /** The log time of the row, else the time it was last read. */
    private static long seenEpoch(JsonObject row) {
        Instant at = TimeParse.parseTime(Json.str(row, "time", null));
        return at != null ? at.getEpochSecond() : number(row, "last_seen_epoch");
    }

    private static long number(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() && o.get(key).getAsJsonPrimitive().isNumber()
                ? o.get(key).getAsLong() : 0L;
    }

    private static JsonArray list(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonArray() ? o.getAsJsonArray(key) : new JsonArray();
    }
}
