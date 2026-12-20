package dev.mcstatus.watchtower.core.ops.issues;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * R11: the old issue ids and the rule ids that replace them, in one place. The one-time carry
 * ({@code IssueIdMigration}) and the conf mutes ({@code IssueSuppressionStore}) both read it.
 *
 * <p>A fixed old id maps to one rule id and a row key that equals it. An old id that carries a segment
 * ({@code WORLD_PRESSURE:item_storm:minecraft:overworld}) maps to the rule id for its kind, and its row key is the
 * rule id plus one sanitised segment per suffix, the same key the rule sink builds from {@code key_suffix}.
 * Three old ids split by window: a live {@code DISK_HIGH} is the disk jump and a report {@code DISK_HIGH} is the
 * 85 percent check; a live {@code TICK_LAG} is the tick lag and a report {@code TICK_LAG} is "can't keep up"; a live
 * {@code MSPT_HIGH} is an open non-critical lag incident and a report {@code MSPT_HIGH} is "ticks are slow right now".
 *
 * <p>The fingerprint a carried row gets is the one the new rule sends, see {@link #fingerprint}.
 */
public final class IssueIdMoves {

    /** The new row key and the rule that raises it. For a fixed id the two are equal. */
    public record Move(String key, String ruleId) {}

    private static final Map<String, String> EXACT = new HashMap<>();
    /** Old ids whose report-window half is a different rule from the live half. */
    private static final Map<String, String> REPORT_HALF = Map.of(
            "DISK_HIGH", "issue.disk.high",
            "TICK_LAG", "issue.lag.cant-keep-up",
            "MSPT_HIGH", "issue.lag.mspt-now");
    private static final Set<String> JOIN_KINDS = Set.of("mismatched-channel", "missing-mod", "wrong-version",
            "registry", "unknown-pack", "neoforge", "fabric", "forge", "unknown");
    private static final Set<String> WORLD_KINDS = Set.of("item-storm", "mob-spike", "chunk-save-backlog",
            "pregen-outrunning-disk", "heavy-chunk-generation");
    /** The world kinds that have a critical twin rule: the old row had one id and moved its severity to a second rule. */
    private static final Set<String> WORLD_CRITICAL_KINDS = Set.of("item-storm", "chunk-save-backlog",
            "pregen-outrunning-disk");
    private static final String WORLD_PREFIX = "issue.world.";
    private static final String CRITICAL = "-critical";
    private static final Set<String> SCRIPT_KINDS = Set.of("kubejs", "crafttweaker", "datapack-json", "datapack-registry", "datapack-vanilla", "reload-failed");

    static {
        String[][] rows = {
                {"SERVER_DOWN", "issue.server.down"}, {"ABNORMAL_STOP", "issue.server.abnormal-stop"},
                {"SESSION_ATTACH", "issue.session.attach"},
                {"SESSION_ATTACH_HISTORICAL", "issue.session.attach-historical"},
                {"OOM", "issue.memory.oom"}, {"OOM_HEAP", "issue.memory.oom-heap"},
                {"OOM_NATIVE", "issue.memory.oom-native"},
                {"SECURITY_BACKDOOR_MOD", "issue.security.backdoor-mod"},
                {"MOD_LOAD_FAILED", "issue.mod.load-failed"}, {"MOD_UPDATE_CONFLICT", "issue.mod.update-conflict"},
                {"CRASH_REPORT", "issue.crash.report-waiting"}, {"SOFT_HANG", "issue.server.soft-hang"},
                {"LOG_STALE", "issue.log.stale"}, {"PANEL_DOWN", "issue.panel.down"},
                {"MANUAL_REBOOT", "issue.host.manual-reboot"},
                {"BACKUP_NOT_FOUND", "issue.backup.not-found"},
                {"BACKUP_NOT_CONFIGURED", "issue.backup.not-configured"},
                {"BACKUP_STALE", "issue.backup.stale"}, {"BACKUP_VERIFY_FAILED", "issue.backup.verify-failed"},
                {"DISK_HIGH", "issue.disk.jump"}, {"DISK_FILL_PROJECTED", "issue.disk.fill-projected"},
                {"MEM_LOW", "issue.memory.low"}, {"GC_PRESSURE", "issue.gc.pressure"},
                {"TICK_LAG", "issue.lag.tick"}, {"MSPT_HIGH", "issue.lag.mspt-high"},
                {"TPS_LOW", "issue.lag.tps-low"},
                {"DH_PREGEN_STALL", "issue.pregen.dh-stall"}, {"DH_PREGEN_THROTTLE", "issue.pregen.dh-throttle"},
                {"CHUNKY_PREGEN_STALL", "issue.pregen.chunky-stall"},
                {"CHUNKY_PREGEN_DEGRADED", "issue.pregen.chunky-degraded"},
                {"CHUNKY_PREGEN_THROTTLE", "issue.pregen.chunky-throttle"},
                {"CHUNK_GEN_DURING_PREGEN", "issue.pregen.chunk-errors"},
                {"CORRUPTED_MOD_JAR", "issue.mod.corrupt-jar"}, {"CONFIG_CORRUPT", "issue.config.corrupt"},
                {"FORENSICS_INDEX_STALE", "issue.mod.index-stale"},
                {"CRASH_LOOP", "issue.server.crash-loop"}, {"MISSING_CRASH_REPORT", "issue.crash.report-missing"},
                {"MOD_SET_CHANGED", "issue.mod.set-changed"},
                {"CONNECTOR_PRESENT", "issue.mod.connector-present"}, {"DISK_LOW", "issue.disk.low"},
        };
        for (String[] r : rows) {
            EXACT.put(r[0], r[1]);
        }
    }

    private IssueIdMoves() {
    }

    /** Every rule id a fixed old id moves to, live half and report half. Family ids (a mod, a jar) are not here. */
    public static Set<String> fixedTargets() {
        Set<String> out = new java.util.TreeSet<>(EXACT.values());
        out.addAll(REPORT_HALF.values());
        return out;
    }

    /** The same segment the rule sink writes for a {@code key_suffix} fact: lower case, {@code [a-z0-9-]} only. */
    public static String segment(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "-").replaceAll("-{2,}", "-");
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) == '-') {
            start++;
        }
        while (end > start && s.charAt(end - 1) == '-') {
            end--;
        }
        return s.substring(start, end);
    }

    /**
     * A short stable tag for a jar name. Two jars whose names clean up to the same key segment each get this tag
     * on their key, so they stay two rows. The raw jar name is hashed, so the producer and the carry agree.
     */
    public static String clashHash(String rawJar) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-1")
                    .digest((rawJar == null ? "" : rawJar).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 3; i++) {
                sb.append(String.format("%02x", d[i] & 0xff));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Where an old id moves when its row is in the live window (or has no window and is a live row). */
    public static Optional<Move> live(String oldKey) {
        if (oldKey == null || oldKey.isBlank()) {
            return Optional.empty();
        }
        String k = oldKey.trim();
        String fixed = EXACT.get(k.toUpperCase(Locale.ROOT));
        if (fixed != null) {
            return Optional.of(new Move(fixed, fixed));
        }
        return family(k);
    }

    /**
     * {@link #live(String)} for a stored row: an old world row whose stored severity is critical moves to the
     * critical twin of its rule, so the row the live pass raises next is the row the carry made. Every other
     * row, and a warning row, moves as {@link #live(String)} says.
     */
    public static Optional<Move> live(String oldKey, String storedSeverity) {
        Optional<Move> move = live(oldKey);
        if (move.isEmpty() || storedSeverity == null || !"critical".equalsIgnoreCase(storedSeverity.trim())) {
            return move;
        }
        Optional<String> key = worldTwin(move.get().key());
        Optional<String> rule = worldTwin(move.get().ruleId());
        // live() only ever answers with the warning rule, so the twin of a world move is its critical one.
        if (key.isPresent() && rule.isPresent()) {
            return Optional.of(new Move(key.get(), rule.get()));
        }
        return move;
    }

    /** Where an old id moves when its row is in the report window. Same as {@link #live} but for the two splits. */
    public static Optional<Move> report(String oldKey) {
        if (oldKey == null || oldKey.isBlank()) {
            return Optional.empty();
        }
        String half = REPORT_HALF.get(oldKey.trim().toUpperCase(Locale.ROOT));
        if (half != null) {
            return Optional.of(new Move(half, half));
        }
        return live(oldKey);
    }

    /**
     * The id a report-window raiser writes for an old issue id: the new rule id when the id moved, the id itself for
     * a Java-only id that has no rule (DH_PREGEN_INFO, STORAGE_FALLBACK and the like) and for an id already new.
     */
    public static String reportId(String oldId) {
        return report(oldId).map(Move::key).orElse(oldId);
    }

    /** The old id behind a report-window id, or the id itself when it did not move. */
    public static String oldReportId(String id) {
        if (id == null) {
            return null;
        }
        for (String old : legacyIds(id)) {
            if (report(old).map(m -> m.key().equals(id)).orElse(false)) {
                return old;
            }
        }
        return id;
    }

    /** True when the issue id carry owns this old id, in either window. */
    public static boolean owns(String oldKey) {
        return live(oldKey).isPresent() || report(oldKey).isPresent();
    }

    /**
     * The fixed old ids that move to a new row key, for a conf regex written against them. Only ids that carry no
     * entity are listed here. An id with a segment is not guessed from the cleaned-up key: a carried row holds its
     * exact old key in {@code legacy_key}, and a row a built-in rule raises is stamped through {@link #legacyKeyFor}.
     */
    public static List<String> legacyIds(String newKey) {
        List<String> out = new ArrayList<>();
        if (newKey == null || newKey.isBlank()) {
            return out;
        }
        String k = newKey.trim().toLowerCase(Locale.ROOT);
        EXACT.forEach((old, id) -> {
            if (id.equals(k)) {
                out.add(old);
            }
        });
        REPORT_HALF.forEach((old, id) -> {
            if (id.equals(k) && !out.contains(old)) {
                out.add(old);
            }
        });
        if (k.equals("issue.external.oom")) {
            out.add("EXTERNAL_KILL:oom");
        } else if (k.equals("issue.external.panel-watchdog")) {
            out.add("EXTERNAL_KILL:panel_watchdog");
        }
        return out;
    }

    /**
     * The exact old issue id for a rule's row, built from the entity's raw values as the old Java raiser wrote
     * them. {@code raw} is the entity in the order the old id used it:
     * <ul>
     * <li>a fixed rule: none;</li>
     * <li>{@code issue.external.other}: the kill subtype;</li>
     * <li>{@code issue.mod.log}, {@code issue.mod.client-on-server}, {@code issue.world.risk-disabled}: the mod id;</li>
     * <li>{@code issue.mod.jar-drift}: the jar file name;</li>
     * <li>{@code issue.join.<kind>}: the mod ids behind the group;</li>
     * <li>{@code issue.world.<kind>}: the raw dimension id, such as {@code minecraft:the_nether};</li>
     * <li>{@code issue.script.<kind>}: the path with its line, or none for a kind-only row.</li>
     * </ul>
     * Empty when the rule has no old id or a needed value is missing.
     */
    public static Optional<String> legacyKeyFor(String ruleId, String... raw) {
        if (ruleId == null || ruleId.isBlank()) {
            return Optional.empty();
        }
        String id = ruleId.trim();
        String first = raw == null || raw.length == 0 || raw[0] == null ? "" : raw[0];
        for (Map.Entry<String, String> e : EXACT.entrySet()) {
            if (e.getValue().equals(id)) {
                return Optional.of(e.getKey());
            }
        }
        for (Map.Entry<String, String> e : REPORT_HALF.entrySet()) {
            if (e.getValue().equals(id)) {
                return Optional.of(e.getKey());
            }
        }
        switch (id) {
            case "issue.external.oom":
                return Optional.of("EXTERNAL_KILL:oom");
            case "issue.external.panel-watchdog":
                return Optional.of("EXTERNAL_KILL:panel_watchdog");
            case "issue.external.other":
                return first.isBlank() ? Optional.empty() : Optional.of("EXTERNAL_KILL:" + first);
            case "issue.mod.log":
                return first.isBlank() ? Optional.empty() : Optional.of(IssueKeyMoves.MOD_PREFIX + first);
            case "issue.mod.client-on-server":
                return first.isBlank() ? Optional.empty() : Optional.of("CLIENT_ON_SERVER:" + first);
            case "issue.mod.jar-drift":
                return first.isBlank() ? Optional.empty() : Optional.of("MOD_JAR_DRIFT:" + first);
            case "issue.world.risk-disabled":
                return first.isBlank() ? Optional.empty() : Optional.of("WORLD_RISK_DISABLED:" + first);
            default:
                break;
        }
        if (id.startsWith("issue.join.")) {
            String kind = id.substring("issue.join.".length()).replace('-', '_');
            return raw == null || raw.length == 0 ? Optional.empty()
                    : Optional.of(IssueKeyMoves.joinKey(kind, List.of(raw)));
        }
        if (id.startsWith(WORLD_PREFIX)) {
            String kind = id.substring(WORLD_PREFIX.length());
            if (kind.endsWith(CRITICAL) && WORLD_CRITICAL_KINDS.contains(kind.substring(0, kind.length() - CRITICAL.length()))) {
                kind = kind.substring(0, kind.length() - CRITICAL.length());
            }
            return WORLD_KINDS.contains(kind) && !first.isBlank()
                    ? Optional.of("WORLD_PRESSURE:" + kind.replace('-', '_') + ":" + first) : Optional.empty();
        }
        if (id.startsWith("issue.script.")) {
            String kind = id.substring("issue.script.".length());
            if (!SCRIPT_KINDS.contains(kind)) {
                return Optional.empty();
            }
            String head = "SILENT_FAIL:" + kind.replace('-', '_');
            return Optional.of(first.isBlank() ? head : head + "|" + first);
        }
        return Optional.empty();
    }

    /**
     * The old id of a join row: {@code JOIN_SYNC:<kind>|<mods hash>}. The kind is the raw one the entry carried
     * (an odd kind keeps its own word); the hash is the one the row key ends with.
     */
    public static Optional<String> legacyJoinKey(String kind, String modsHash) {
        if (modsHash == null || modsHash.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(IssueKeyMoves.JOIN_PREFIX + (kind == null ? "" : kind) + "|" + modsHash);
    }

    /** Every new row key an old id can move to (live first), for acks and mutes that are not tied to a window. */
    public static List<String> newKeys(String oldKey) {
        List<String> out = new ArrayList<>(2);
        live(oldKey).ifPresent(m -> out.add(m.key()));
        report(oldKey).ifPresent(m -> {
            if (!out.contains(m.key())) {
                out.add(m.key());
            }
        });
        // A mute or ack on the old world id covers the critical twin of the row it moved to.
        if (!out.isEmpty()) {
            worldTwin(out.get(0)).ifPresent(t -> {
                if (!out.contains(t)) {
                    out.add(t);
                }
            });
        }
        return out;
    }

    /**
     * The other severity of a world row key: {@code issue.world.item-storm.minecraft-overworld} and
     * {@code issue.world.item-storm-critical.minecraft-overworld} are one old row that split into two rules. Empty for a
     * key of a world kind that has no twin and for every other key.
     */
    public static Optional<String> worldTwin(String key) {
        if (key == null || !key.regionMatches(true, 0, WORLD_PREFIX, 0, WORLD_PREFIX.length())) {
            return Optional.empty();
        }
        String rest = key.substring(WORLD_PREFIX.length());
        int dot = rest.indexOf('.');
        String kind = dot < 0 ? rest : rest.substring(0, dot);
        String tail = dot < 0 ? "" : rest.substring(dot);
        String lower = kind.toLowerCase(Locale.ROOT);
        if (lower.endsWith(CRITICAL)) {
            String base = lower.substring(0, lower.length() - CRITICAL.length());
            return WORLD_CRITICAL_KINDS.contains(base) ? Optional.of(WORLD_PREFIX + base + tail) : Optional.empty();
        }
        return WORLD_CRITICAL_KINDS.contains(lower)
                ? Optional.of(WORLD_PREFIX + lower + CRITICAL + tail) : Optional.empty();
    }

    private static boolean starts(String k, String prefix) {
        return k.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static String dashed(String kind) {
        return kind.trim().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static Move withSegment(String ruleId, String raw) {
        String seg = segment(raw);
        return new Move(seg.isEmpty() ? ruleId : ruleId + "." + seg, ruleId);
    }

    private static Optional<Move> family(String k) {
        // LL2: the old advice id of the client-on-server hint is the known-issue rule now (the live row keys by mod).
        if ("advice.mod.client-on-server".equalsIgnoreCase(k)) {
            return Optional.of(new Move("issue.known.client-on-server", "issue.known.client-on-server"));
        }
        if (starts(k, IssueKeyMoves.MOD_PREFIX) && k.length() > IssueKeyMoves.MOD_PREFIX.length()) {
            return nonEmpty(k.substring(IssueKeyMoves.MOD_PREFIX.length()), "issue.mod.log");
        }
        if (starts(k, "MOD_LOG:")) {
            return nonEmpty(k.substring("MOD_LOG:".length()), "issue.mod.log");
        }
        if (starts(k, IssueKeyMoves.JOIN_PREFIX)) {
            String[] parts = k.substring(IssueKeyMoves.JOIN_PREFIX.length()).split("\\|", -1);
            // Only the grouped form has one bar. A per-player key is left for the lifecycle to supersede.
            if (parts.length != 2) {
                return Optional.empty();
            }
            String kind = dashed(parts[0]);
            return nonEmpty(parts[1], "issue.join." + (JOIN_KINDS.contains(kind) ? kind : "unknown"));
        }
        if (starts(k, "WORLD_PRESSURE:")) {
            String rest = k.substring("WORLD_PRESSURE:".length());
            int colon = rest.indexOf(':');
            if (colon < 0) {
                return Optional.empty();
            }
            String kind = dashed(rest.substring(0, colon));
            return WORLD_KINDS.contains(kind)
                    ? nonEmpty(rest.substring(colon + 1), "issue.world." + kind) : Optional.empty();
        }
        if (starts(k, "EXTERNAL_KILL:")) {
            String sub = k.substring("EXTERNAL_KILL:".length());
            if (sub.equalsIgnoreCase("oom")) {
                return Optional.of(new Move("issue.external.oom", "issue.external.oom"));
            }
            if (sub.equalsIgnoreCase("panel_watchdog")) {
                return Optional.of(new Move("issue.external.panel-watchdog", "issue.external.panel-watchdog"));
            }
            return sub.isBlank() ? Optional.empty() : Optional.of(withSegment("issue.external.other", sub));
        }
        if (starts(k, "SILENT_FAIL:")) {
            String rest = k.substring("SILENT_FAIL:".length());
            int bar = rest.indexOf('|');
            String kind = dashed(bar < 0 ? rest : rest.substring(0, bar));
            if (!SCRIPT_KINDS.contains(kind)) {
                return Optional.empty();
            }
            return Optional.of(withSegment("issue.script." + kind, bar < 0 ? "" : rest.substring(bar + 1)));
        }
        if (starts(k, "CLIENT_ON_SERVER:")) {
            return nonEmpty(k.substring("CLIENT_ON_SERVER:".length()), "issue.mod.client-on-server");
        }
        if (starts(k, "MOD_JAR_DRIFT:")) {
            return nonEmpty(k.substring("MOD_JAR_DRIFT:".length()), "issue.mod.jar-drift");
        }
        if (starts(k, "WORLD_RISK_DISABLED:")) {
            return nonEmpty(k.substring("WORLD_RISK_DISABLED:".length()), "issue.world.risk-disabled");
        }
        return Optional.empty();
    }

    private static Optional<Move> nonEmpty(String raw, String ruleId) {
        return segment(raw).isEmpty() ? Optional.empty() : Optional.of(withSegment(ruleId, raw));
    }

    /**
     * The fingerprint the new rule sends for a carried row, so the row is not read as changed evidence. It is the
     * rule id, plus {@code |<value>} for the three rules whose old fingerprint held a value the row must keep
     * apart: the kill time of an external kill, the start time of a soft hang and the status of a failed backup
     * check. Every other rule's fingerprint is its id. A rule that is written later must send the same string.
     */
    public static String fingerprint(Move move, String oldFingerprint) {
        String id = move.ruleId();
        String old = oldFingerprint == null ? "" : oldFingerprint;
        String value;
        if (id.startsWith("issue.external.")) {
            value = old.startsWith("external_kill:") ? afterColon(old.substring("external_kill:".length())) : "";
        } else if (id.equals("issue.server.soft-hang")) {
            value = old.startsWith("soft_hang:") ? old.substring("soft_hang:".length()) : "";
        } else if (id.equals("issue.backup.verify-failed")) {
            value = old.startsWith("backup:verify:") ? old.substring("backup:verify:".length()) : "";
        } else {
            return id;
        }
        return id + "|" + (value.isEmpty() ? "-" : value);
    }

    private static String afterColon(String s) {
        int i = s.indexOf(':');
        return i < 0 ? "" : s.substring(i + 1);
    }
}
