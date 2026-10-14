package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.DiskProjectionAnalyzer;
import dev.mcstatus.watchtower.core.condition.ClientOnServerCondition;
import dev.mcstatus.watchtower.core.condition.JoinClinicCondition;
import dev.mcstatus.watchtower.core.condition.ModJarDriftCondition;
import dev.mcstatus.watchtower.core.condition.SilentFailCondition;
import dev.mcstatus.watchtower.core.condition.SoftHangCondition;
import dev.mcstatus.watchtower.core.condition.WorldPressureCondition;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackWords;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Maps existing ops-cache peeks into {@link IssuesLiveRecord} detections (no StagingBuilder).
 */
public final class IssuesLiveEvaluators {

    /** BAU Issues freshness gate for backups — not report {@code LOOKBACK_HOURS}. */
    public static final double BACKUP_FRESH_HOURS = 24.0;

    /** Default disk-fill warn window when callers omit {@code DISK_FILL_WARN_DAYS}. */
    public static final double DEFAULT_DISK_FILL_WARN_DAYS = 14.0;

    private IssuesLiveEvaluators() {
    }

    public static List<IssuesLiveRecord> fromLagIssues(JsonObject cache) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (cache == null || !cache.has(OpsCacheSchema.LAG_ISSUES)) {
            return out;
        }
        JsonObject block = cache.getAsJsonObject(OpsCacheSchema.LAG_ISSUES);
        if (block == null || !block.has(OpsCacheSchema.LAG_ISSUES_ENTRIES)) {
            return out;
        }
        JsonArray entries = block.getAsJsonArray(OpsCacheSchema.LAG_ISSUES_ENTRIES);
        boolean anyCritical = false;
        boolean anyWarn = false;
        String bestMsg = "Tick lag detected";
        String incidentRef = null;
        int openCount = 0;
        for (JsonElement el : entries) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            if (e.has("resolved") && e.get("resolved").getAsBoolean()) {
                continue;
            }
            openCount++;
            String sev = str(e, "severity");
            if ("critical".equalsIgnoreCase(sev) || "error".equalsIgnoreCase(sev)) {
                anyCritical = true;
            } else {
                anyWarn = true;
            }
            String msg = str(e, "message");
            if (msg.isBlank()) {
                msg = str(e, "summary");
            }
            if (!msg.isBlank()) {
                bestMsg = msg;
            }
            String iid = str(e, "incident_id");
            if (!iid.isBlank()) {
                incidentRef = "incident:" + iid;
            }
        }
        if (openCount == 0) {
            return out;
        }
        String key = anyCritical ? "TICK_LAG" : "MSPT_HIGH";
        // Stable fingerprint — severity band only (not open entry count; count drift reopens reviewed).
        IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                .id(key)
                .key(key)
                .severity(anyCritical ? "critical" : "warning")
                .message(bestMsg)
                .source(IssuesLiveSchema.SOURCE_LIVE)
                .evidenceFingerprint(anyCritical ? "lag:c" : "lag:w")
                .addEvidenceRef("ops:lag_issues");
        if (incidentRef != null) {
            b.addEvidenceRef(incidentRef);
        }
        out.add(b.build());
        return out;
    }

    public static List<IssuesLiveRecord> fromLogStale(JsonObject cache) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (cache == null || !cache.has(OpsCacheSchema.LOG_STALE) || !cache.get(OpsCacheSchema.LOG_STALE).isJsonObject()) {
            return out;
        }
        JsonObject stale = cache.getAsJsonObject(OpsCacheSchema.LOG_STALE);
        // Canonical LogStaleEvaluator field is {@code active}; tolerate legacy {@code stale}.
        boolean isStale = bool(stale, "active") || bool(stale, "stale");
        if (!isStale) {
            return out;
        }
        String msg = str(stale, "message");
        if (msg.isBlank()) {
            msg = "Server log looks stale — the process may have stopped writing.";
        }
        IssuesLiveRecord row = IssuesLiveRecord.builder()
                .id("LOG_STALE")
                .key("LOG_STALE")
                .severity("warning")
                .message(msg)
                .source(IssuesLiveSchema.SOURCE_OPS)
                .evidenceFingerprint("log_stale")
                .addEvidenceRef("ops:log_stale")
                .build();
        row = IntelligencePackWords.apply(row, "LOG_STALE", null, IntelligencePackCatalog.activeRules());
        out.add(row);
        return out;
    }

    public static List<IssuesLiveRecord> fromDisk(JsonObject cache) {
        return fromDisk(cache, DEFAULT_DISK_FILL_WARN_DAYS);
    }

    public static List<IssuesLiveRecord> fromDisk(JsonObject cache, double warnDays) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (cache == null) {
            return out;
        }
        double warn = warnDays > 0 ? warnDays : DEFAULT_DISK_FILL_WARN_DAYS;
        if (cache.has(OpsCacheSchema.DISK_PROJECTION) && cache.get(OpsCacheSchema.DISK_PROJECTION).isJsonObject()) {
            JsonObject proj = cache.getAsJsonObject(OpsCacheSchema.DISK_PROJECTION);
            if (DiskProjectionAnalyzer.shouldRaiseIssue(proj, warn)) {
                String msg = str(proj, "message");
                if (msg.isBlank()) {
                    msg = "Disk may fill at the current growth rate.";
                }
                // Stable fingerprint — do not embed days_until_full (reopens reviewed on daily drift).
                IssuesLiveRecord row = IssuesLiveRecord.builder()
                        .id("DISK_FILL_PROJECTED")
                        .key("DISK_FILL_PROJECTED")
                        .severity("warning")
                        .message(msg)
                        .source(IssuesLiveSchema.SOURCE_OPS)
                        .evidenceFingerprint("disk_fill_projected")
                        .addEvidenceRef("ops:disk_projection")
                        .build();
                row = IntelligencePackWords.apply(
                        row, "DISK_FILL_PROJECTED", null, IntelligencePackCatalog.activeRules());
                out.add(row);
            }
        }
        if (cache.has(OpsCacheSchema.DISK_JUMP) && cache.get(OpsCacheSchema.DISK_JUMP).isJsonObject()) {
            JsonObject jump = cache.getAsJsonObject(OpsCacheSchema.DISK_JUMP);
            boolean active = jump.has("active") && jump.get("active").getAsBoolean();
            if (active) {
                String msg = str(jump, "message");
                if (msg.isBlank()) {
                    msg = "Sudden disk free-space drop detected.";
                }
                IssuesLiveRecord row = IssuesLiveRecord.builder()
                        .id("DISK_HIGH")
                        .key("DISK_HIGH")
                        .severity("warning")
                        .message(msg)
                        .source(IssuesLiveSchema.SOURCE_OPS)
                        .evidenceFingerprint("disk_jump")
                        .addEvidenceRef("ops:disk_jump")
                        .build();
                row = IntelligencePackWords.apply(row, "DISK_HIGH", null, IntelligencePackCatalog.activeRules());
                out.add(row);
            }
        }
        return out;
    }

    public static List<IssuesLiveRecord> fromBackups(JsonObject cache, boolean trackingEnabled) {
        return fromBackups(cache, trackingEnabled, BACKUP_FRESH_HOURS);
    }

    public static List<IssuesLiveRecord> fromBackups(
            JsonObject cache, boolean trackingEnabled, double staleHours) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (!trackingEnabled || cache == null) {
            return out;
        }
        if (!cache.has(OpsCacheSchema.BACKUPS_LIVE) || !cache.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()) {
            return out;
        }
        JsonObject backups = cache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE);
        double gate = staleHours > 0 ? staleHours : BACKUP_FRESH_HOURS;
        // Status/age live on last_backup (see OpsCacheWriter.applyBackupsLive); top-level is legacy/fallback.
        JsonObject last = null;
        if (backups.has("last_backup") && backups.get("last_backup").isJsonObject()) {
            last = backups.getAsJsonObject("last_backup");
        }
        JsonObject src = last != null ? last : backups;
        String status = str(src, "status");
        if (status.isBlank() && last == null) {
            status = str(backups, "overall");
        }
        if ("unconfigured".equalsIgnoreCase(status)) {
            return out;
        }

        String msg = str(src, "message");
        if (msg.isBlank() && last == null) {
            msg = str(backups, "message");
        }

        if ("missing".equalsIgnoreCase(status) || "not_found".equalsIgnoreCase(status)) {
            if (msg.isBlank()) {
                msg = "No backup archive found.";
            }
            IssuesLiveRecord row = IssuesLiveRecord.builder()
                    .id("BACKUP_NOT_FOUND")
                    .key("BACKUP_NOT_FOUND")
                    .severity("warning")
                    .message(msg)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .evidenceFingerprint("backup:not_found")
                    .addEvidenceRef("ops:backups_live")
                    .build();
            row = IntelligencePackWords.apply(
                    row, "BACKUP_NOT_FOUND", null, IntelligencePackCatalog.activeRules());
            out.add(row);
            return out;
        }

        Double ageHours = dbl(src, "age_hours");
        if (ageHours == null) {
            Double ageDays = dbl(src, "age_days");
            if (ageDays != null) {
                ageHours = ageDays * 24.0;
            }
        }
        boolean overFreshWindow = ageHours != null && ageHours > gate;
        boolean warnStale = "stale".equalsIgnoreCase(status) || bool(src, "stale");
        if (overFreshWindow || warnStale) {
            if (msg.isBlank()) {
                msg = formatBackupStaleMessage(gate);
            }
            // Stable fingerprint — do not embed hourly age (reopens reviewed on every poll).
            IssuesLiveRecord row = IssuesLiveRecord.builder()
                    .id("BACKUP_STALE")
                    .key("BACKUP_STALE")
                    .severity("warning")
                    .message(msg)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .evidenceFingerprint("backup:stale")
                    .addEvidenceRef("ops:backups_live")
                    .build();
            row = IntelligencePackWords.apply(row, "BACKUP_STALE", null, IntelligencePackCatalog.activeRules());
            out.add(row);
        }

        IssuesLiveRecord verifyIssue = fromBackupVerify(backups);
        if (verifyIssue != null) {
            out.add(verifyIssue);
        }
        return out;
    }

    static String formatBackupStaleMessage(double staleHours) {
        if (staleHours >= 48 && Math.abs(staleHours % 24.0) < 0.01) {
            int days = (int) Math.round(staleHours / 24.0);
            return "No backup in the last " + days + " day" + (days == 1 ? "" : "s") + ".";
        }
        if (Math.abs(staleHours - Math.rint(staleHours)) < 0.01) {
            int hours = (int) Math.rint(staleHours);
            return "No backup in the last " + hours + " hour" + (hours == 1 ? "" : "s") + ".";
        }
        return String.format(Locale.US, "No backup in the last %.1f hours.", staleHours);
    }

    /** Newest inventory row with broken/suspicious light verify. */
    static IssuesLiveRecord fromBackupVerify(JsonObject backups) {
        if (backups == null || !backups.has("inventory") || !backups.get("inventory").isJsonArray()) {
            return null;
        }
        JsonArray inv = backups.getAsJsonArray("inventory");
        if (inv.isEmpty()) {
            return null;
        }
        JsonObject newest = null;
        for (JsonElement el : inv) {
            if (el.isJsonObject()) {
                newest = el.getAsJsonObject();
                break; // inventory is newest-first from CraftyCollector
            }
        }
        if (newest == null || !newest.has("verify") || !newest.get("verify").isJsonObject()) {
            return null;
        }
        String vStatus = str(newest.getAsJsonObject("verify"), "status");
        if (!"broken".equalsIgnoreCase(vStatus) && !"suspicious".equalsIgnoreCase(vStatus)) {
            return null;
        }
        String file = str(newest, "filename");
        if (file.isBlank()) {
            file = str(newest, "path");
        }
        String message = "Newest backup failed integrity check (" + vStatus + ")"
                + (file.isBlank() ? "." : ": " + file);
        IssuesLiveRecord row = IssuesLiveRecord.builder()
                .id("BACKUP_VERIFY_FAILED")
                .key("BACKUP_VERIFY_FAILED")
                .severity("warning")
                .message(message)
                .source(IssuesLiveSchema.SOURCE_OPS)
                .evidenceFingerprint("backup:verify:" + vStatus.toLowerCase(Locale.ROOT))
                .addEvidenceRef("ops:backups_live")
                .build();
        return IntelligencePackWords.apply(
                row, "BACKUP_VERIFY_FAILED", null, IntelligencePackCatalog.activeRules());
    }

    public static List<IssuesLiveRecord> fromModIssues(JsonObject cache) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (cache == null || !cache.has(OpsCacheSchema.MOD_ISSUES)) {
            return out;
        }
        JsonObject block = cache.getAsJsonObject(OpsCacheSchema.MOD_ISSUES);
        if (block == null || !block.has(OpsCacheSchema.MOD_ISSUES_ENTRIES)) {
            return out;
        }
        for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.MOD_ISSUES_ENTRIES)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            String id = str(e, "id");
            if (id.isBlank()) {
                id = str(e, "issue_id");
            }
            if (id.isBlank()) {
                id = str(e, "mod_id");
                if (!id.isBlank()) {
                    id = "MOD_LOG:" + id;
                }
            }
            if (id.isBlank()) {
                continue;
            }
            String msg = str(e, "message");
            if (msg.isBlank()) {
                msg = str(e, "summary");
            }
            if (msg.isBlank()) {
                msg = "Mod issue detected";
            }
            IssuesLiveRecord row = IssuesLiveRecord.builder()
                    .id(id)
                    .key(id)
                    .severity(str(e, "severity").isBlank() ? "warning" : str(e, "severity"))
                    .message(msg)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .evidenceFingerprint("mod:" + id)
                    .addEvidenceRef("ops:mod_issues")
                    .build();
            row = IntelligencePackWords.apply(row, "MOD_ISSUES", null, IntelligencePackCatalog.activeRules());
            out.add(row);
        }
        return out;
    }

    public static List<IssuesLiveRecord> fromModJarDrift(JsonObject cache) {
        return ModJarDriftCondition.detect(cache);
    }

    public static List<IssuesLiveRecord> fromClientOnServer(JsonObject cache, boolean enabled) {
        return ClientOnServerCondition.detect(cache, enabled);
    }

    /**
     * Continuous issue from a post-mortem {@code external_kill} ops-cache verdict.
     */
    public static List<IssuesLiveRecord> fromExternalKill(JsonObject cache, boolean enabled) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (!enabled || cache == null) {
            return out;
        }
        if (!cache.has(OpsCacheSchema.EXTERNAL_KILL) || !cache.get(OpsCacheSchema.EXTERNAL_KILL).isJsonObject()) {
            return out;
        }
        JsonObject ek = cache.getAsJsonObject(OpsCacheSchema.EXTERNAL_KILL);
        String subtype = str(ek, OpsCacheSchema.EXTERNAL_KILL_SUBTYPE);
        if (subtype.isBlank()) {
            return out;
        }
        String id = "EXTERNAL_KILL:" + subtype;
        String label = str(ek, "display_label");
        if (label.isBlank()) {
            if ("oom".equals(subtype)) {
                label = "Killed by the OS out-of-memory killer";
            } else if ("panel_watchdog".equals(subtype)) {
                label = "Force-killed from outside the server";
            } else {
                label = "External kill (" + subtype + ")";
            }
        }
        IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                .id(id)
                .key(id)
                .severity("warning")
                .message(label)
                .source(IssuesLiveSchema.SOURCE_OPS)
                .evidenceFingerprint("external_kill:" + subtype + ":" + str(ek, OpsCacheSchema.EXTERNAL_KILL_KILLED_AT))
                .addEvidenceRef("ops:external_kill");
        int hintCount = 0;
        if (ek.has("fix_hints") && ek.get("fix_hints").isJsonArray()) {
            for (JsonElement h : ek.getAsJsonArray("fix_hints")) {
                if (h.isJsonPrimitive()) {
                    String step = h.getAsString();
                    if (!step.isBlank()) {
                        b.addFixStep(step);
                        hintCount++;
                    }
                }
            }
        }
        if (hintCount == 0) {
            b.addFixStep("Open Crashes for the full external-kill fix plan.");
        }
        IssuesLiveRecord row = b.build();
        row = IntelligencePackWords.apply(
                row, subtype, "EXTERNAL_KILL_DETECT_ENABLED", IntelligencePackCatalog.activeRules());
        out.add(row);
        return out;
    }

    /**
     * Continuous issue when the dedicated server process is up but ticks have stalled.
     */
    public static List<IssuesLiveRecord> fromSoftHang(JsonObject cache) {
        return dev.mcstatus.watchtower.core.condition.SoftHangCondition.detect(cache);
    }

    /**
     * Continuous issues from ops-cache {@code silent_fails} (KubeJS / CraftTweaker / datapack / reload).
     */
    public static List<IssuesLiveRecord> fromSilentFails(JsonObject cache, boolean enabled) {
        return dev.mcstatus.watchtower.core.condition.SilentFailCondition.detect(cache, enabled);
    }


    /**
     * Continuous issues from ops-cache {@code world_pressure.classifiers}.
     */
    public static List<IssuesLiveRecord> fromWorldPressure(JsonObject cache, boolean enabled) {
        return dev.mcstatus.watchtower.core.condition.WorldPressureCondition.detect(cache, enabled);
    }

    /**
     * Disabled jar still has world dimension folders / high world_risk (1.1.19).
     */
    public static List<IssuesLiveRecord> fromWorldRiskDisabled(JsonObject cache, boolean enabled) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (!enabled || cache == null) {
            return out;
        }
        JsonArray mods = null;
        if (cache.has("mods_light") && cache.get("mods_light").isJsonObject()) {
            JsonObject light = cache.getAsJsonObject("mods_light");
            if (light.has("mods") && light.get("mods").isJsonArray()) {
                mods = light.getAsJsonArray("mods");
            }
        }
        if (mods == null) {
            return out;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            boolean disabled = mod.has("disabled") && mod.get("disabled").getAsBoolean();
            if (!disabled) {
                continue;
            }
            if (!mod.has("world_risk") || !mod.get("world_risk").isJsonObject()) {
                continue;
            }
            JsonObject risk = mod.getAsJsonObject("world_risk");
            String level = str(risk, "level");
            if (!"high".equalsIgnoreCase(level)) {
                continue;
            }
            String modId = str(mod, "id");
            if (modId.isBlank()) {
                modId = str(mod, "mod_id");
            }
            if (modId.isBlank()) {
                continue;
            }
            String jar = str(mod, "jar_file");
            if (jar.isBlank()) {
                jar = str(mod, "jar");
            }
            String id = "WORLD_RISK_DISABLED:" + modId;
            String msg = "Disabled mod " + modId + " still looks tied to the world"
                    + (jar.isBlank() ? "" : " (" + jar + ")");
            IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                    .id(id)
                    .key(id)
                    .severity("warning")
                    .message(msg)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .evidenceFingerprint("world_risk_disabled:" + modId)
                    .addEvidenceRef("ops:mods_light")
                    .addFixStep("Enable the jar again, or migrate/remove that mod's world data offline before leaving it disabled");
            if (risk.has("reasons") && risk.get("reasons").isJsonArray()) {
                for (JsonElement r : risk.getAsJsonArray("reasons")) {
                    if (r.isJsonPrimitive()) {
                        b.addFixStep("Evidence: " + r.getAsString());
                    }
                }
            }
            IssuesLiveRecord row = b.build();
            row = IntelligencePackWords.apply(
                    row, "WORLD_RISK_DISABLED", "WORLD_RISK_ENABLED", IntelligencePackCatalog.activeRules());
            out.add(row);
            if (out.size() >= 20) {
                break;
            }
        }
        return out;
    }

    public static List<IssuesLiveRecord> fromJoinClinic(JsonObject cache, boolean enabled) {
        return dev.mcstatus.watchtower.core.condition.JoinClinicCondition.detect(cache, enabled);
    }

    /**
     * Merge all cheap detections into the ledger; resolve lag/log_stale/disk/backup keys when evidence clears.
     */
    public static List<IssuesLiveRecord> evaluateAndMerge(
            JsonObject cache,
            List<IssuesLiveRecord> existing,
            boolean backupTrackingEnabled,
            String nowIso
    ) {
        return evaluateAndMerge(cache, existing, backupTrackingEnabled, nowIso,
                DEFAULT_DISK_FILL_WARN_DAYS, DetectorSettings.allOn(), BACKUP_FRESH_HOURS);
    }

    public static List<IssuesLiveRecord> evaluateAndMerge(
            JsonObject cache,
            List<IssuesLiveRecord> existing,
            boolean backupTrackingEnabled,
            String nowIso,
            double diskFillWarnDays
    ) {
        return evaluateAndMerge(cache, existing, backupTrackingEnabled, nowIso, diskFillWarnDays,
                DetectorSettings.allOn(), BACKUP_FRESH_HOURS);
    }

    public static List<IssuesLiveRecord> evaluateAndMerge(
            JsonObject cache,
            List<IssuesLiveRecord> existing,
            boolean backupTrackingEnabled,
            String nowIso,
            double diskFillWarnDays,
            DetectorSettings detectors,
            double backupStaleHours
    ) {
        if (detectors == null) {
            detectors = DetectorSettings.allOn();
        }
        List<IssuesLiveRecord> detected = new ArrayList<>();
        detected.addAll(fromLagIssues(cache));
        detected.addAll(fromLogStale(cache));
        detected.addAll(fromDisk(cache, diskFillWarnDays));
        detected.addAll(fromBackups(cache, backupTrackingEnabled, backupStaleHours));
        detected.addAll(fromModIssues(cache));
        detected.addAll(ModJarDriftCondition.detect(cache));
        detected.addAll(ClientOnServerCondition.detect(cache, detectors.clientOnServer()));
        detected.addAll(fromExternalKill(cache, detectors.externalKill()));
        detected.addAll(SoftHangCondition.detect(cache));
        detected.addAll(SilentFailCondition.detect(cache, detectors.silentFail()));
        detected.addAll(WorldPressureCondition.detect(cache, detectors.worldPressure()));
        detected.addAll(JoinClinicCondition.detect(cache, detectors.joinClinic()));
        detected.addAll(fromWorldRiskDisabled(cache, detectors.worldRisk()));

        List<IssuesLiveRecord> cur = existing;
        for (IssuesLiveRecord d : detected) {
            cur = IssuesLiveStore.upsert(cur, d, nowIso);
        }

        // Explicit clears for known condition keys when not detected this pass
        boolean hasLag = detected.stream().anyMatch(r ->
                "TICK_LAG".equals(r.normalizedKey()) || "MSPT_HIGH".equals(r.normalizedKey()) || "TPS_LOW".equals(r.normalizedKey()));
        if (!hasLag) {
            cur = IssuesLiveStore.resolve(cur, "TICK_LAG", nowIso);
            cur = IssuesLiveStore.resolve(cur, "MSPT_HIGH", nowIso);
            cur = IssuesLiveStore.resolve(cur, "TPS_LOW", nowIso);
        }
        boolean hasLogStale = detected.stream().anyMatch(r -> "LOG_STALE".equals(r.normalizedKey()));
        if (!hasLogStale) {
            cur = IssuesLiveStore.resolve(cur, "LOG_STALE", nowIso);
        }
        boolean hasSoftHang = detected.stream().anyMatch(r -> "SOFT_HANG".equals(r.normalizedKey()));
        if (!hasSoftHang) {
            cur = IssuesLiveStore.resolve(cur, "SOFT_HANG", nowIso);
        }
        boolean hasDiskFill = detected.stream().anyMatch(r -> "DISK_FILL_PROJECTED".equals(r.normalizedKey()));
        if (!hasDiskFill) {
            cur = IssuesLiveStore.resolve(cur, "DISK_FILL_PROJECTED", nowIso);
        }
        boolean hasDiskHigh = detected.stream().anyMatch(r -> "DISK_HIGH".equals(r.normalizedKey()));
        if (!hasDiskHigh) {
            cur = IssuesLiveStore.resolve(cur, "DISK_HIGH", nowIso);
        }
        boolean hasBackup = detected.stream().anyMatch(r ->
                r.normalizedKey().startsWith("BACKUP_"));
        if (!hasBackup) {
            cur = IssuesLiveStore.resolve(cur, "BACKUP_STALE", nowIso);
            cur = IssuesLiveStore.resolve(cur, "BACKUP_VERIFY_FAILED", nowIso);
            cur = IssuesLiveStore.resolve(cur, "BACKUP_NOT_FOUND", nowIso);
        }
        // Mod peek keys clear when absent from this pass (otherwise fixed log errors stick open)
        java.util.Set<String> detectedKeys = new java.util.HashSet<>();
        for (IssuesLiveRecord d : detected) {
            detectedKeys.add(d.normalizedKey());
        }
        for (IssuesLiveRecord r : List.copyOf(cur)) {
            String k = r.normalizedKey();
            if (k.startsWith("MOD_") && !detectedKeys.contains(k)) {
                cur = IssuesLiveStore.resolve(cur, k, nowIso);
            }
            if (k.startsWith("CLIENT_ON_SERVER") && !detectedKeys.contains(k)) {
                cur = IssuesLiveStore.resolve(cur, k, nowIso);
            }
            if (k.startsWith("EXTERNAL_KILL") && !detectedKeys.contains(k)) {
                cur = IssuesLiveStore.resolve(cur, k, nowIso);
            }
            if (k.startsWith("SILENT_FAIL") && !detectedKeys.contains(k)) {
                cur = IssuesLiveStore.resolve(cur, k, nowIso);
            }
            if (k.startsWith("WORLD_PRESSURE") && !detectedKeys.contains(k)) {
                cur = IssuesLiveStore.resolve(cur, k, nowIso);
            }
            if (k.startsWith("JOIN_SYNC") && !detectedKeys.contains(k)) {
                cur = IssuesLiveStore.resolve(cur, k, nowIso);
            }
            if (k.startsWith("WORLD_RISK_DISABLED") && !detectedKeys.contains(k)) {
                cur = IssuesLiveStore.resolve(cur, k, nowIso);
            }
        }
        return cur;
    }

    private static String str(JsonObject o, String k) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) {
            return "";
        }
        try {
            return o.get(k).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static Double dbl(JsonObject o, String k) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) {
            return null;
        }
        try {
            return o.get(k).getAsDouble();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean bool(JsonObject o, String k) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) {
            return false;
        }
        try {
            return o.get(k).getAsBoolean();
        } catch (Exception e) {
            return false;
        }
    }
}
