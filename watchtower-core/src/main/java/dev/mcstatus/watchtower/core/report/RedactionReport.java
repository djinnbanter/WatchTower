package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What the redactor did to one pack: how many times each rule fired, in total and per entry. Counts only. The
 * report never holds a redacted value, a player name or a file path outside the pack, so it can travel inside the
 * pack as {@code redaction.json}.
 */
public final class RedactionReport {

    public static final String RULE_SECRET = "secret";
    public static final String RULE_IPV4 = "ipv4";
    public static final String RULE_IPV6 = "ipv6";
    public static final String RULE_UUID = "uuid";
    public static final String RULE_PLAYER_UUID = "player_uuid";
    public static final String RULE_PLAYER_NAME = "player_name";
    /** A user folder name in a path ({@code C:\Users\x}, {@code /home/x}) or a {@code USERNAME=} value became [USER]. */
    public static final String RULE_USER_PATH = "user_path";
    /** The name after {@code Setting user:} in a log line became {@code <player>}. */
    public static final String RULE_SETTING_USER = "setting_user";
    /** The machine host name became [HOST] in a support pack. */
    public static final String RULE_HOST_NAME = "host_name";
    /** A line over the writer's 1 MB cap was dropped whole. */
    public static final String RULE_OVERSIZE_LINES = "oversize_lines_removed";

    /** An archived .log.gz could not be read to the end; what was read is kept and a marker line added. */
    public static final String RULE_ARCHIVE_UNREADABLE = "archive_unreadable";
    /** An archived .log.gz was cut at the writer's size limit; a marker line was added. */
    public static final String RULE_ARCHIVE_CAPPED = "archive_capped";

    /** Receives one hit count for a rule. */
    @FunctionalInterface
    public interface Counter {
        Counter NONE = (rule, n) -> { };

        void hit(String rule, int n);
    }

    private final Map<String, Long> totals = new TreeMap<>();
    private final Map<String, Map<String, Long>> files = new LinkedHashMap<>();
    private final Set<String> truncated = new LinkedHashSet<>();
    private final Set<String> skipped = new LinkedHashSet<>();
    private final Set<String> raw = new LinkedHashSet<>();
    private int signedPackFiles;
    private boolean playerNamesHidden;

    public synchronized void setPlayerNamesHidden(boolean hidden) {
        this.playerNamesHidden = hidden;
    }

    /** A counter that adds to this report under {@code entry}. The entry is listed even if no rule fires. */
    public synchronized Counter forEntry(String entry) {
        Map<String, Long> perFile = files.computeIfAbsent(entry, k -> new TreeMap<>());
        return (rule, n) -> {
            if (n <= 0) {
                return;
            }
            synchronized (RedactionReport.this) {
                perFile.merge(rule, (long) n, Long::sum);
                totals.merge(rule, (long) n, Long::sum);
            }
        };
    }

    public synchronized void markTruncated(String entry) {
        truncated.add(entry);
    }

    public synchronized void markSkipped(String entry) {
        skipped.add(entry);
    }

    /** True when the entry was left out because it looked binary. */
    public synchronized boolean isSkipped(String entry) {
        return skipped.contains(entry);
    }

    /** A file copied into the pack as it is, with no redaction. Listed by pack entry name, never by value. */
    public synchronized void markRaw(String entry) {
        raw.add(entry);
    }

    /** A signed rulebook pack copied in as it is. It holds no user data, so it is not counted as unredacted. */
    public synchronized void markSignedPack(String entry) {
        forEntry(entry);
        signedPackFiles++;
    }

    public synchronized long total(String rule) {
        return totals.getOrDefault(rule, 0L);
    }

    public synchronized long total() {
        long sum = 0;
        for (long v : totals.values()) {
            sum += v;
        }
        return sum;
    }

    public synchronized long count(String entry, String rule) {
        Map<String, Long> perFile = files.get(entry);
        return perFile == null ? 0L : perFile.getOrDefault(rule, 0L);
    }

    /** The body of {@code redaction.json}. */
    public synchronized JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("schema", 1);
        root.addProperty("player_names_hidden", playerNamesHidden);
        root.addProperty("total", total());
        JsonObject rules = new JsonObject();
        totals.forEach(rules::addProperty);
        root.add("rules", rules);
        JsonObject perFiles = new JsonObject();
        files.forEach((entry, counts) -> {
            JsonObject o = new JsonObject();
            counts.forEach(o::addProperty);
            perFiles.add(entry, o);
        });
        root.add("files", perFiles);
        root.add("truncated", names(truncated));
        root.add("skipped", names(skipped));
        root.addProperty("raw_unredacted_files", raw.size());
        root.add("raw_unredacted_entries", names(raw));
        root.addProperty("signed_pack_files", signedPackFiles);
        return root;
    }

    private static JsonArray names(Set<String> set) {
        JsonArray a = new JsonArray();
        set.forEach(a::add);
        return a;
    }
}
