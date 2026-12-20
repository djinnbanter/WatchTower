package dev.mcstatus.watchtower.core.ops.issues;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * One evaluation pass over the ledger. The clock is the pass's own time, parsed from {@code nowIso}, so a test
 * can run any sequence of passes without waiting.
 */
public final class Pass {

    private final String writer;
    private final String window;
    private final String nowIso;
    private final Instant now;
    private final JsonObject ops;
    private final List<IssuesLiveRecord> detected;
    private final Set<String> evaluatedKeys;
    private final DetectorSettings detectors;
    private final boolean backupTracking;
    private final JsonObject startupProfile;
    private final double diskFillWarnDays;
    private final boolean enrich;
    private final boolean prune;
    private final Instant runStart;

    private Pass(Builder b) {
        this.writer = b.writer;
        this.window = b.window;
        this.nowIso = b.nowIso;
        this.now = parse(b.nowIso);
        this.ops = b.ops;
        this.detected = List.copyOf(b.detected);
        this.evaluatedKeys = Set.copyOf(b.evaluatedKeys);
        this.detectors = b.detectors;
        this.backupTracking = b.backupTracking;
        this.startupProfile = b.startupProfile;
        this.diskFillWarnDays = b.diskFillWarnDays;
        this.enrich = b.enrich;
        this.prune = b.prune;
        this.runStart = b.runStart;
    }

    /** When this JVM started. The live and rule passes give it as the run start. */
    public static final Instant PROCESS_START =
            Instant.ofEpochMilli(java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime());

    public static Builder builder(String writer, String window, String nowIso) {
        return new Builder(writer, window, nowIso);
    }

    static Instant parse(String iso) {
        Instant t = tryParse(iso);
        return t != null ? t : Instant.now();
    }

    /** Both ISO forms the ledger writes (Z and offset), or null when the text is blank or not a time. */
    static Instant tryParse(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso.trim());
        } catch (DateTimeParseException ignored) {
            // fall through to the offset form
        }
        try {
            return OffsetDateTime.parse(iso.trim()).toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    public String writer() { return writer; }
    public String window() { return window; }
    public String nowIso() { return nowIso; }
    public Instant now() { return now; }
    public JsonObject ops() { return ops; }
    public List<IssuesLiveRecord> detected() { return detected; }
    public Set<String> evaluatedKeys() { return evaluatedKeys; }
    public DetectorSettings detectors() { return detectors; }
    public boolean backupTracking() { return backupTracking; }
    /** The startup profile of the latest boot, or null when the pass has none. */
    public JsonObject startupProfile() { return startupProfile; }
    /** The admin's disk-fill warn days, or 0 to use the rulebook limit. */
    public double diskFillWarnDays() { return diskFillWarnDays; }
    /**
     * True for the report merge: a detected row the ledger already holds is enriched (words, fix steps) and
     * keeps its status, as the report merge did before windows.
     */
    public boolean enrich() { return enrich; }
    /**
     * True when the pass trims old resolved rows afterwards. Only the live pass trims, with the admin's keep-days
     * setting. The rule pass holds only the built-in limits and the report pass may run before the conf is read
     * (onboarding discovery, the DR command line), so both turn it off.
     */
    public boolean prune() { return prune; }
    /** When this server process started, or null when unknown. A row last seen before it was saved by an earlier run. */
    public Instant runStart() { return runStart; }

    public static final class Builder {
        private final String writer;
        private final String window;
        private final String nowIso;
        private JsonObject ops = new JsonObject();
        private List<IssuesLiveRecord> detected = List.of();
        private final Set<String> evaluatedKeys = new HashSet<>();
        private DetectorSettings detectors = DetectorSettings.allOn();
        private boolean backupTracking = true;
        private JsonObject startupProfile;
        private double diskFillWarnDays;
        private boolean enrich;
        private boolean prune = true;
        private Instant runStart;

        private Builder(String writer, String window, String nowIso) {
            this.writer = writer;
            this.window = window;
            this.nowIso = nowIso;
        }

        public Builder ops(JsonObject v) { this.ops = v != null ? v : new JsonObject(); return this; }
        public Builder detected(List<IssuesLiveRecord> v) { this.detected = v != null ? v : List.of(); return this; }
        public Builder evaluatedKeys(Set<String> v) {
            this.evaluatedKeys.clear();
            if (v != null) {
                for (String k : v) {
                    this.evaluatedKeys.add(k.trim().toUpperCase(Locale.ROOT));
                }
            }
            return this;
        }
        public Builder detectors(DetectorSettings v) { this.detectors = v != null ? v : DetectorSettings.allOn(); return this; }
        public Builder backupTracking(boolean v) { this.backupTracking = v; return this; }
        public Builder startupProfile(JsonObject v) { this.startupProfile = v; return this; }
        public Builder diskFillWarnDays(double v) { this.diskFillWarnDays = v; return this; }
        public Builder enrich(boolean v) { this.enrich = v; return this; }
        public Builder prune(boolean v) { this.prune = v; return this; }
        public Builder runStart(Instant v) { this.runStart = v; return this; }
        public Pass build() { return new Pass(this); }
    }
}
