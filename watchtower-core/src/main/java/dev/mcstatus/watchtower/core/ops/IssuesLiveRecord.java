package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * One continuous issue ledger row ({@code ops-cache.issues_live[]}).
 */
public final class IssuesLiveRecord {

    /** Optional keys, written only on rows a rulebook rule raised. */
    public static final String RULE_ID = "rule_id";
    public static final String RULE_SOURCE = "rule_source";
    public static final String RULE_PRIORITY = "rule_priority";
    /** How many clean scans resolve a rule-made row. Missing or 0 means the default of 2. */
    public static final String RULE_RESOLVE_AFTER = "rule_resolve_after";
    /**
     * The exact old issue id a row moved from, written only when set. A conf regex written against the old id
     * is tested against it. Rows without it are written as before.
     */
    public static final String LEGACY_KEY = "legacy_key";
    /** How many episodes this issue has had, stored only from the second episode on. Missing means once. */
    public static final String OCCURRENCES = "occurrences";
    /**
     * What the stored words ({@code message}, {@code fix_steps}) were made with: the jar and rulebook versions. Written
     * only when known. A row with another stamp (or none) takes the words of the next detection.
     */
    public static final String TEXT_VERSION = "text_version";

    private final String id;
    private final String key;
    private final String severity;
    private final String status;
    private final String firstSeen;
    private final String lastSeen;
    private final String lastEvidenceAt;
    private final String evidenceFingerprint;
    private final String source;
    private final String message;
    private final List<String> evidenceRefs;
    private final List<String> fixSteps;
    private final List<String> players;
    private final String enrichedAt;
    private final String resolvedAt;
    private final String ruleId;
    private final String ruleSource;
    private final int rulePriority;
    private final int ruleResolveAfter;
    private final String window;
    private final int clearPasses;
    private final String clearSince;
    private final String resolvedReason;
    private final String supersededBy;
    private final String suppressedBy;
    private final String legacyKey;
    private final int occurrences;
    private final String textVersion;

    private IssuesLiveRecord(Builder b) {
        this.id = b.id;
        this.key = b.key != null && !b.key.isBlank() ? b.key : b.id;
        this.severity = b.severity != null ? b.severity : "warning";
        this.status = b.status != null ? b.status : IssuesLiveSchema.STATUS_OPEN;
        this.firstSeen = b.firstSeen;
        this.lastSeen = b.lastSeen;
        this.lastEvidenceAt = b.lastEvidenceAt;
        this.evidenceFingerprint = b.evidenceFingerprint != null ? b.evidenceFingerprint : "";
        this.source = b.source != null ? b.source : IssuesLiveSchema.SOURCE_OPS;
        this.message = b.message != null ? b.message : "";
        this.evidenceRefs = List.copyOf(b.evidenceRefs);
        this.fixSteps = List.copyOf(b.fixSteps);
        this.players = List.copyOf(b.players);
        this.enrichedAt = b.enrichedAt;
        this.resolvedAt = b.resolvedAt;
        this.ruleId = b.ruleId != null ? b.ruleId : "";
        this.ruleSource = b.ruleSource != null ? b.ruleSource : "";
        this.rulePriority = b.rulePriority;
        this.ruleResolveAfter = b.ruleResolveAfter;
        this.window = b.window != null ? b.window : "";
        this.clearPasses = b.clearPasses;
        this.clearSince = b.clearSince;
        this.resolvedReason = b.resolvedReason != null ? b.resolvedReason : "";
        this.supersededBy = b.supersededBy != null ? b.supersededBy : "";
        this.suppressedBy = b.suppressedBy != null ? b.suppressedBy : "";
        this.legacyKey = b.legacyKey != null ? b.legacyKey : "";
        this.occurrences = Math.max(0, b.occurrences);
        this.textVersion = b.textVersion != null ? b.textVersion : "";
    }

    public static Builder builder() {
        return new Builder();
    }

    public static IssuesLiveRecord fromJson(JsonObject o) {
        if (o == null) {
            return null;
        }
        String id = Json.str(o, IssuesLiveSchema.ID, "");
        if (id.isBlank()) {
            id = Json.str(o, IssuesLiveSchema.KEY, "");
        }
        if (id.isBlank()) {
            return null;
        }
        Builder b = builder()
                .id(id)
                .key(Json.str(o, IssuesLiveSchema.KEY, "").isBlank() ? id : Json.str(o, IssuesLiveSchema.KEY, ""))
                .severity(Json.str(o, IssuesLiveSchema.SEVERITY, ""))
                .status(Json.str(o, IssuesLiveSchema.STATUS, ""))
                .firstSeen(Json.str(o, IssuesLiveSchema.FIRST_SEEN, ""))
                .lastSeen(Json.str(o, IssuesLiveSchema.LAST_SEEN, ""))
                .lastEvidenceAt(Json.str(o, IssuesLiveSchema.LAST_EVIDENCE_AT, ""))
                .evidenceFingerprint(Json.str(o, IssuesLiveSchema.EVIDENCE_FINGERPRINT, ""))
                .source(Json.str(o, IssuesLiveSchema.SOURCE, ""))
                .message(Json.str(o, IssuesLiveSchema.MESSAGE, ""))
                .enrichedAt(nullableStr(o, IssuesLiveSchema.ENRICHED_AT))
                .resolvedAt(nullableStr(o, IssuesLiveSchema.RESOLVED_AT))
                .ruleId(Json.str(o, RULE_ID, ""))
                .ruleSource(Json.str(o, RULE_SOURCE, ""))
                .window(Json.str(o, IssuesLiveSchema.WINDOW, ""))
                .clearSince(nullableStr(o, IssuesLiveSchema.CLEAR_SINCE))
                .resolvedReason(Json.str(o, IssuesLiveSchema.RESOLVED_REASON, ""))
                .supersededBy(Json.str(o, IssuesLiveSchema.SUPERSEDED_BY, ""))
                .suppressedBy(Json.str(o, IssuesLiveSchema.SUPPRESSED_BY, ""))
                .legacyKey(Json.str(o, LEGACY_KEY, ""))
                .textVersion(Json.str(o, TEXT_VERSION, ""));
        if (o.has(IssuesLiveSchema.CLEAR_PASSES) && o.get(IssuesLiveSchema.CLEAR_PASSES).isJsonPrimitive()
                && o.get(IssuesLiveSchema.CLEAR_PASSES).getAsJsonPrimitive().isNumber()) {
            b.clearPasses(o.get(IssuesLiveSchema.CLEAR_PASSES).getAsInt());
        }
        if (o.has(OCCURRENCES) && o.get(OCCURRENCES).isJsonPrimitive()
                && o.get(OCCURRENCES).getAsJsonPrimitive().isNumber()) {
            b.occurrences(o.get(OCCURRENCES).getAsInt());
        }
        if (o.has(RULE_PRIORITY) && o.get(RULE_PRIORITY).isJsonPrimitive()
                && o.get(RULE_PRIORITY).getAsJsonPrimitive().isNumber()) {
            b.rulePriority(o.get(RULE_PRIORITY).getAsInt());
        }
        if (o.has(RULE_RESOLVE_AFTER) && o.get(RULE_RESOLVE_AFTER).isJsonPrimitive()
                && o.get(RULE_RESOLVE_AFTER).getAsJsonPrimitive().isNumber()) {
            b.ruleResolveAfter(o.get(RULE_RESOLVE_AFTER).getAsInt());
        }
        for (String ref : stringList(o, IssuesLiveSchema.EVIDENCE_REFS)) {
            b.addEvidenceRef(ref);
        }
        for (String step : stringList(o, IssuesLiveSchema.FIX_STEPS)) {
            b.addFixStep(step);
        }
        for (String player : stringList(o, IssuesLiveSchema.PLAYERS)) {
            b.addPlayer(player);
        }
        return b.build();
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty(IssuesLiveSchema.ID, id);
        o.addProperty(IssuesLiveSchema.KEY, key);
        o.addProperty(IssuesLiveSchema.SEVERITY, severity);
        o.addProperty(IssuesLiveSchema.STATUS, status);
        if (firstSeen != null && !firstSeen.isBlank()) {
            o.addProperty(IssuesLiveSchema.FIRST_SEEN, firstSeen);
        }
        if (lastSeen != null && !lastSeen.isBlank()) {
            o.addProperty(IssuesLiveSchema.LAST_SEEN, lastSeen);
        }
        if (lastEvidenceAt != null && !lastEvidenceAt.isBlank()) {
            o.addProperty(IssuesLiveSchema.LAST_EVIDENCE_AT, lastEvidenceAt);
        }
        o.addProperty(IssuesLiveSchema.EVIDENCE_FINGERPRINT, evidenceFingerprint);
        o.addProperty(IssuesLiveSchema.SOURCE, source);
        o.addProperty(IssuesLiveSchema.MESSAGE, message);
        o.add(IssuesLiveSchema.EVIDENCE_REFS, toJsonArray(evidenceRefs));
        o.add(IssuesLiveSchema.FIX_STEPS, toJsonArray(fixSteps));
        if (enrichedAt != null) {
            o.addProperty(IssuesLiveSchema.ENRICHED_AT, enrichedAt);
        }
        if (resolvedAt != null) {
            o.addProperty(IssuesLiveSchema.RESOLVED_AT, resolvedAt);
        }
        if (!ruleId.isBlank()) {
            o.addProperty(RULE_ID, ruleId);
            o.addProperty(RULE_SOURCE, ruleSource);
            o.addProperty(RULE_PRIORITY, rulePriority);
            if (ruleResolveAfter > 0) {
                o.addProperty(RULE_RESOLVE_AFTER, ruleResolveAfter);
            }
        }
        if (!players.isEmpty()) {
            o.add(IssuesLiveSchema.PLAYERS, toJsonArray(players));
        }
        if (!window.isBlank()) {
            o.addProperty(IssuesLiveSchema.WINDOW, window);
        }
        if (clearPasses > 0) {
            o.addProperty(IssuesLiveSchema.CLEAR_PASSES, clearPasses);
        }
        if (clearSince != null && !clearSince.isBlank()) {
            o.addProperty(IssuesLiveSchema.CLEAR_SINCE, clearSince);
        }
        if (!resolvedReason.isBlank()) {
            o.addProperty(IssuesLiveSchema.RESOLVED_REASON, resolvedReason);
        }
        if (!supersededBy.isBlank()) {
            o.addProperty(IssuesLiveSchema.SUPERSEDED_BY, supersededBy);
        }
        if (!suppressedBy.isBlank()) {
            o.addProperty(IssuesLiveSchema.SUPPRESSED_BY, suppressedBy);
        }
        if (!legacyKey.isBlank()) {
            o.addProperty(LEGACY_KEY, legacyKey);
        }
        if (occurrences > 0) {
            o.addProperty(OCCURRENCES, occurrences);
        }
        if (!textVersion.isBlank()) {
            o.addProperty(TEXT_VERSION, textVersion);
        }
        return o;
    }

    public String id() { return id; }
    public String key() { return key; }
    public String severity() { return severity; }
    public String status() { return status; }
    public String firstSeen() { return firstSeen; }
    public String lastSeen() { return lastSeen; }
    public String lastEvidenceAt() { return lastEvidenceAt; }
    public String evidenceFingerprint() { return evidenceFingerprint; }
    public String source() { return source; }
    public String message() { return message; }
    public List<String> evidenceRefs() { return evidenceRefs; }
    public List<String> fixSteps() { return fixSteps; }
    /** Players behind a join-clinic row, newest first. Empty on every other row. */
    public List<String> players() { return players; }
    public String enrichedAt() { return enrichedAt; }
    public String resolvedAt() { return resolvedAt; }
    public String ruleId() { return ruleId; }
    public String ruleSource() { return ruleSource; }
    public int rulePriority() { return rulePriority; }
    public int ruleResolveAfter() { return ruleResolveAfter; }
    /** Empty means a row with no window, which is every row written by older versions. */
    public String window() { return window; }
    public int clearPasses() { return clearPasses; }
    public String clearSince() { return clearSince; }
    public String resolvedReason() { return resolvedReason; }
    public String supersededBy() { return supersededBy; }
    public String suppressedBy() { return suppressedBy; }
    /** The exact old issue id this row moved from, or empty. */
    public String legacyKey() { return legacyKey; }
    /** Episodes so far when 2 or more. 0 means no count is stored, which reads as one episode. */
    public int occurrences() { return occurrences; }
    /** The jar and rulebook versions the stored words were made with, or empty (rows saved by older versions). */
    public String textVersion() { return textVersion; }

    public String normalizedKey() {
        return key.trim().toUpperCase(Locale.ROOT);
    }

    public Builder toBuilder() {
        Builder b = builder()
                .id(id)
                .key(key)
                .severity(severity)
                .status(status)
                .firstSeen(firstSeen)
                .lastSeen(lastSeen)
                .lastEvidenceAt(lastEvidenceAt)
                .evidenceFingerprint(evidenceFingerprint)
                .source(source)
                .message(message)
                .enrichedAt(enrichedAt)
                .resolvedAt(resolvedAt)
                .ruleId(ruleId)
                .ruleSource(ruleSource)
                .rulePriority(rulePriority)
                .ruleResolveAfter(ruleResolveAfter)
                .window(window)
                .clearPasses(clearPasses)
                .clearSince(clearSince)
                .resolvedReason(resolvedReason)
                .supersededBy(supersededBy)
                .suppressedBy(suppressedBy)
                .legacyKey(legacyKey)
                .occurrences(occurrences)
                .textVersion(textVersion);
        evidenceRefs.forEach(b::addEvidenceRef);
        fixSteps.forEach(b::addFixStep);
        players.forEach(b::addPlayer);
        return b;
    }

    private static String nullableStr(JsonObject o, String k) {
        String s = Json.str(o, k, "");
        return s.isBlank() ? null : s;
    }

    private static List<String> stringList(JsonObject o, String k) {
        List<String> out = new ArrayList<>();
        if (!o.has(k) || !o.get(k).isJsonArray()) {
            return out;
        }
        for (JsonElement el : o.getAsJsonArray(k)) {
            if (el.isJsonPrimitive()) {
                out.add(el.getAsString());
            }
        }
        return out;
    }

    private static JsonArray toJsonArray(List<String> items) {
        JsonArray a = new JsonArray();
        for (String s : items) {
            a.add(s);
        }
        return a;
    }

    public static final class Builder {
        private String id;
        private String key;
        private String severity = "warning";
        private String status = IssuesLiveSchema.STATUS_OPEN;
        private String firstSeen;
        private String lastSeen;
        private String lastEvidenceAt;
        private String evidenceFingerprint = "";
        private String source = IssuesLiveSchema.SOURCE_OPS;
        private String message = "";
        private final List<String> evidenceRefs = new ArrayList<>();
        private final List<String> fixSteps = new ArrayList<>();
        private final List<String> players = new ArrayList<>();
        private String enrichedAt;
        private String resolvedAt;
        private String ruleId = "";
        private String ruleSource = "";
        private int rulePriority;
        private int ruleResolveAfter;
        private String window = "";
        private int clearPasses;
        private String clearSince;
        private String resolvedReason = "";
        private String supersededBy = "";
        private String suppressedBy = "";
        private String legacyKey = "";
        private int occurrences;
        private String textVersion = "";

        public Builder id(String v) { this.id = v; return this; }
        public Builder key(String v) { this.key = v; return this; }
        public Builder severity(String v) {
            if (v != null && !v.isBlank()) this.severity = v;
            return this;
        }
        public Builder status(String v) {
            if (v != null && !v.isBlank()) this.status = v;
            return this;
        }
        public Builder firstSeen(String v) { this.firstSeen = v; return this; }
        public Builder lastSeen(String v) { this.lastSeen = v; return this; }
        public Builder lastEvidenceAt(String v) { this.lastEvidenceAt = v; return this; }
        public Builder evidenceFingerprint(String v) {
            this.evidenceFingerprint = v != null ? v : "";
            return this;
        }
        public Builder source(String v) {
            if (v != null && !v.isBlank()) this.source = v;
            return this;
        }
        public Builder message(String v) { this.message = v != null ? v : ""; return this; }
        public Builder addEvidenceRef(String v) {
            if (v != null && !v.isBlank()) this.evidenceRefs.add(v);
            return this;
        }
        public Builder clearEvidenceRefs() { this.evidenceRefs.clear(); return this; }
        public Builder addFixStep(String v) {
            if (v != null && !v.isBlank()) this.fixSteps.add(v);
            return this;
        }
        public Builder clearFixSteps() { this.fixSteps.clear(); return this; }
        public Builder addPlayer(String v) {
            if (v != null && !v.isBlank()) this.players.add(v);
            return this;
        }
        public Builder clearPlayers() { this.players.clear(); return this; }
        public Builder enrichedAt(String v) { this.enrichedAt = v; return this; }
        public Builder resolvedAt(String v) { this.resolvedAt = v; return this; }
        public Builder legacyKey(String v) { this.legacyKey = v != null ? v : ""; return this; }
        public Builder ruleId(String v) { this.ruleId = v != null ? v : ""; return this; }
        public Builder ruleSource(String v) { this.ruleSource = v != null ? v : ""; return this; }
        public Builder rulePriority(int v) { this.rulePriority = v; return this; }
        public Builder ruleResolveAfter(int v) { this.ruleResolveAfter = v; return this; }
        public Builder window(String v) { this.window = v != null ? v : ""; return this; }
        public Builder clearPasses(int v) { this.clearPasses = Math.max(0, v); return this; }
        public Builder clearSince(String v) { this.clearSince = v; return this; }
        public Builder resolvedReason(String v) { this.resolvedReason = v != null ? v : ""; return this; }
        public Builder supersededBy(String v) { this.supersededBy = v != null ? v : ""; return this; }
        public Builder suppressedBy(String v) { this.suppressedBy = v != null ? v : ""; return this; }
        public Builder occurrences(int v) { this.occurrences = Math.max(0, v); return this; }
        public Builder textVersion(String v) { this.textVersion = v != null ? v : ""; return this; }

        public IssuesLiveRecord build() {
            Objects.requireNonNull(id, "id");
            if (id.isBlank()) throw new IllegalArgumentException("id blank");
            return new IssuesLiveRecord(this);
        }
    }
}
