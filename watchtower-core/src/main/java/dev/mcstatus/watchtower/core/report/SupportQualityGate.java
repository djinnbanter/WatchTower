package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.HangDumpWriter;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsModsTreeSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Preflight checklist for support packs. Never hard-blocks — warnings only in v1.
 */
public final class SupportQualityGate {

    public static final long INCIDENT_WINDOW_GRACE_SECONDS = 2L * 60L * 60L;

    public enum Status {
        PASS,
        WARN,
        SKIP
    }

    public record Check(String id, Status status, String message, boolean required) {
    }

    public record Summary(int pass, int warn, int skip) {
    }

    public record Result(
            Instant evaluatedAt,
            boolean overrideAllowed,
            Summary summary,
            List<Check> checks
    ) {
        public boolean hasWarnings() {
            for (Check c : checks) {
                if (c.status() == Status.WARN) {
                    return true;
                }
            }
            return false;
        }

        public JsonObject toJson() {
            JsonObject out = new JsonObject();
            out.addProperty("override_allowed", overrideAllowed);
            JsonObject sum = new JsonObject();
            sum.addProperty("pass", summary.pass());
            sum.addProperty("warn", summary.warn());
            sum.addProperty("skip", summary.skip());
            out.add("summary", sum);
            JsonArray arr = new JsonArray();
            for (Check c : checks) {
                arr.add(checkJson(c));
            }
            out.add("checks", arr);
            return out;
        }

        public JsonObject toManifestJson(boolean override) {
            JsonObject out = toJson();
            out.addProperty("evaluated_at", evaluatedAt.toString());
            out.addProperty("override", override);
            return out;
        }

        private static JsonObject checkJson(Check c) {
            JsonObject row = new JsonObject();
            row.addProperty("id", c.id());
            row.addProperty("status", c.status().name().toLowerCase(Locale.ROOT));
            row.addProperty("message", c.message());
            row.addProperty("required", c.required());
            return row;
        }
    }

    private SupportQualityGate() {
    }

    public static Result evaluate(
            Path serverDir,
            JsonObject opsDocument,
            JsonObject catalog,
            SupportComposeOptions options
    ) {
        return evaluate(serverDir, opsDocument, catalog, options, null, null);
    }

    /**
     * Same check, with the loader name and version taken from the facts (the ops document has no
     * server.loader). Pass null for either to fall back to the ops document.
     */
    public static Result evaluate(
            Path serverDir,
            JsonObject opsDocument,
            JsonObject catalog,
            SupportComposeOptions options,
            String loader,
            String loaderVersion
    ) {
        Instant at = Instant.now();
        SupportComposeOptions opts = options != null ? options : SupportComposeOptions.quickDefaults();
        JsonObject cat = catalog != null ? catalog : new JsonObject();
        JsonObject ops = opsDocument != null ? opsDocument : OpsCacheReader.empty();

        List<Check> checks = new ArrayList<>();
        checks.add(checkLogPresent(serverDir, opts));
        checks.add(checkModList(ops));
        checks.add(checkJavaLoader(ops, loader, loaderVersion));
        checks.add(checkSecretsRedacted());
        checks.add(checkCrashIfRelevant(opts, cat));
        checks.add(checkIncidentWindow(opts, cat));
        checks.add(checkHangDump(serverDir, ops, opts));

        int pass = 0;
        int warn = 0;
        int skip = 0;
        for (Check c : checks) {
            switch (c.status()) {
                case PASS -> pass++;
                case WARN -> warn++;
                case SKIP -> skip++;
            }
        }
        return new Result(at, true, new Summary(pass, warn, skip), List.copyOf(checks));
    }

    /** Fail-open single warn when catalog/evaluate cannot run fully. */
    public static Result failOpen(String message) {
        Check c = new Check(
                "gate_error",
                Status.WARN,
                message != null && !message.isBlank() ? message : "Could not fully check this pack.",
                false);
        return new Result(Instant.now(), true, new Summary(0, 1, 0), List.of(c));
    }

    static Check checkSecretsRedacted() {
        String canary = String.join("\n",
                "password=watchtower-gate-canary",
                "peer 198.51.100.20",
                "uuid 00000000-1111-2222-3333-444444444444",
                "bare 7c1e4b9a2f3d4e8a9b6c1d2e3f4a5b6c");
        String scrubbed = SupportRedactor.redactText(canary);
        boolean leaked = scrubbed.contains("watchtower-gate-canary")
                || scrubbed.contains("198.51.100.20")
                || scrubbed.contains("00000000-1111-2222-3333-444444444444")
                || scrubbed.contains("7c1e4b9a2f3d4e8a9b6c1d2e3f4a5b6c");
        if (leaked) {
            return new Check(
                    "secrets_redacted",
                    Status.WARN,
                    "Secret scrubber failed a self-check — do not share this pack until WatchTower is updated.",
                    false);
        }
        return new Check(
                "secrets_redacted",
                Status.PASS,
                "Secrets, IPs, and UUIDs are stripped when the zip is built.",
                false);
    }

    private static Check checkLogPresent(Path serverDir, SupportComposeOptions opts) {
        List<SupportComposeOptions.LogSelection> sels = opts.logs();
        boolean wantsLogs = (sels != null && !sels.isEmpty()) || opts.includeLatestLogTail();
        if (!wantsLogs) {
            return new Check("log_present", Status.SKIP, "Logs turned off for this pack.", false);
        }
        Path logsDir = serverDir != null ? serverDir.resolve("logs") : null;
        List<String> names = new ArrayList<>();
        if (sels != null) {
            for (SupportComposeOptions.LogSelection sel : sels) {
                if (sel != null && sel.file() != null && !sel.file().isBlank()
                        && sel.mode() != SupportComposeOptions.LogMode.OFF) {
                    names.add(sel.file().trim());
                }
            }
        }
        if (names.isEmpty() && opts.includeLatestLogTail()) {
            names.add("latest.log");
        }
        boolean any = false;
        for (String name : names) {
            Path p = SupportSafePaths.resolveBasename(logsDir, name);
            if (p != null && Files.isRegularFile(p)) {
                any = true;
                break;
            }
        }
        if (any) {
            return new Check("log_present", Status.PASS, "Log file present for this pack.", false);
        }
        return new Check(
                "log_present",
                Status.WARN,
                "No log file on disk for this pack — Discord helpers usually need latest.log.",
                false);
    }

    private static Check checkModList(JsonObject ops) {
        JsonArray mods = OpsModsTreeSource.resolveModsArray(ops);
        if (mods != null && mods.size() > 0) {
            return new Check("mod_list", Status.PASS, "Mod list found in ops snapshot.", false);
        }
        return new Check(
                "mod_list",
                Status.WARN,
                "No mod list in the ops snapshot yet — wait for Scanning, then rebuild.",
                false);
    }

    private static Check checkJavaLoader(JsonObject ops, String loaderArg, String loaderVersionArg) {
        String javaVer = System.getProperty("java.version", "");
        if (javaVer == null || javaVer.isBlank()) {
            return new Check("java_loader", Status.WARN, "Java version missing on this process.", false);
        }
        String loader = loaderArg == null ? "" : loaderArg.trim();
        if (isBlankLoader(loader) && ops != null && ops.has("server") && ops.get("server").isJsonObject()) {
            JsonObject server = ops.getAsJsonObject("server");
            if (server.has("loader") && server.get("loader").isJsonPrimitive()) {
                loader = server.get("loader").getAsString();
            }
        }
        if (isBlankLoader(loader)) {
            return new Check(
                    "java_loader",
                    Status.WARN,
                    "WatchTower could not tell which mod loader this server runs.",
                    false);
        }
        if (loaderVersionArg != null && (loaderVersionArg.isBlank() || "unknown".equalsIgnoreCase(loaderVersionArg.trim()))) {
            return new Check(
                    "java_loader",
                    Status.WARN,
                    "WatchTower could not tell which version of the mod loader this server runs.",
                    false);
        }
        return new Check("java_loader", Status.PASS, "Java and loader recorded for this pack.", false);
    }

    private static boolean isBlankLoader(String v) {
        return v == null || v.isBlank() || "unknown".equalsIgnoreCase(v.trim());
    }

    /**
     * The crash files the pack builder adds by itself: the newest crash_last_n, capped by
     * max_crash_files. Same rule as SupportEvidenceCollector.collectCrashes.
     */
    static List<String> autoCrashNames(SupportComposeOptions opts, JsonObject catalog) {
        List<String> out = new ArrayList<>();
        if (!opts.includeCrashes() || opts.crashLastN() <= 0
                || !catalog.has("crashes") || !catalog.get("crashes").isJsonArray()) {
            return out;
        }
        List<long[]> idx = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (JsonElement el : catalog.getAsJsonArray("crashes")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String file = row.has("file") && row.get("file").isJsonPrimitive()
                    ? row.get("file").getAsString()
                    : (row.has("name") && row.get("name").isJsonPrimitive() ? row.get("name").getAsString() : "");
            if (file.isBlank() || !file.endsWith(".txt")) {
                continue;
            }
            long mt = row.has("mtime") && row.get("mtime").isJsonPrimitive() ? row.get("mtime").getAsLong() : 0L;
            idx.add(new long[] {mt, names.size()});
            names.add(file);
        }
        idx.sort((x, y) -> Long.compare(y[0], x[0]));
        int limit = opts.crashLastN();
        if (opts.maxCrashFiles() > 0) {
            limit = Math.min(limit, opts.maxCrashFiles());
        }
        for (int i = 0; i < idx.size() && out.size() < limit; i++) {
            out.add(names.get((int) idx.get(i)[1]));
        }
        return out;
    }

    private static List<String> effectiveCrashSelection(SupportComposeOptions opts, JsonObject catalog) {
        List<String> selected = opts.crashFiles();
        if (selected != null && !selected.isEmpty()) {
            return selected;
        }
        return autoCrashNames(opts, catalog);
    }

    private static boolean crashRelevant(SupportComposeOptions opts) {
        SupportComposeOptions.Preset p = opts.preset();
        if (p == SupportComposeOptions.Preset.SERVER_TRIAGE || p == SupportComposeOptions.Preset.FULL_EVIDENCE) {
            return true;
        }
        String cat = opts.category() != null ? opts.category().toLowerCase(Locale.ROOT) : "";
        return cat.contains("crash") || cat.contains("lag") || cat.contains("server");
    }

    private static Check checkCrashIfRelevant(SupportComposeOptions opts, JsonObject catalog) {
        if (!crashRelevant(opts)) {
            return new Check(
                    "crash_if_relevant",
                    Status.SKIP,
                    "Crash reports are optional for this pack type.",
                    false);
        }
        List<String> selected = effectiveCrashSelection(opts, catalog);
        if (selected != null && !selected.isEmpty()) {
            return new Check("crash_if_relevant", Status.PASS, "Crash report selected.", false);
        }
        int catalogCrashes = 0;
        if (catalog.has("crashes") && catalog.get("crashes").isJsonArray()) {
            catalogCrashes = catalog.getAsJsonArray("crashes").size();
        }
        if (catalogCrashes > 0) {
            return new Check(
                    "crash_if_relevant",
                    Status.WARN,
                    "This pack type usually needs a crash report — pick one if the incident crashed.",
                    false);
        }
        return new Check(
                "crash_if_relevant",
                Status.SKIP,
                "No crash reports on disk to attach.",
                false);
    }

    /** The day of the crash as the owner reads it, like "25 Nov". */
    private static String crashDay(long epochSeconds) {
        return dev.mcstatus.watchtower.core.util.Times.pattern("d MMM", java.util.Locale.ENGLISH)
                .format(java.time.Instant.ofEpochSecond(epochSeconds).atZone(java.time.ZoneId.systemDefault()));
    }

    private static Check checkIncidentWindow(SupportComposeOptions opts, JsonObject catalog) {
        List<String> selected = effectiveCrashSelection(opts, catalog);
        if (selected == null || selected.isEmpty()) {
            return new Check(
                    "incident_window",
                    Status.SKIP,
                    "No crash selected — skip log coverage check.",
                    false);
        }
        Long crashMtime = maxCrashMtime(catalog, selected);
        Long logMtime = maxLogMtime(catalog, opts);
        if (crashMtime == null || logMtime == null) {
            return new Check(
                    "incident_window",
                    Status.SKIP,
                    "Could not verify log coverage for this crash.",
                    false);
        }
        long delta = Math.abs(crashMtime - logMtime);
        if (logMtime > crashMtime + INCIDENT_WINDOW_GRACE_SECONDS) {
            // The log was written long after the crash: the server has run again since, so the log shows a later
            // run and the crash lines have usually been rotated out.
            return new Check(
                    "incident_window",
                    Status.WARN,
                    RulebookText.say("text.outbound.pack_log_after_crash", RulebookText.values("day", crashDay(crashMtime))),
                    false);
        }
        boolean ok = delta <= INCIDENT_WINDOW_GRACE_SECONDS;
        if (ok) {
            return new Check(
                    "incident_window",
                    Status.PASS,
                    "Selected log looks close enough to the crash time.",
                    false);
        }
        return new Check(
                "incident_window",
                Status.WARN,
                "Selected log may not cover the crash time — check you picked the right log.",
                false);
    }

    /**
     * Size limit for a hang dump. Normally the pack's zip limit. With all_evidence there is no
     * limit, so use the free space on the server disk instead of Long.MAX.
     */
    static long hangBudget(SupportComposeOptions opts, Path serverDir) {
        if (opts == null) {
            return SupportComposeOptions.HARD_BUDGET_BYTES;
        }
        if (opts.isUncapped()) {
            try {
                long free = java.nio.file.Files.getFileStore(serverDir).getUsableSpace();
                if (free > 0) {
                    return free;
                }
            } catch (java.io.IOException | RuntimeException e) {
                // fall through to the ceiling
            }
            return SupportComposeOptions.FULL_EVIDENCE_MAX_BYTES;
        }
        long hard = opts.maxZipEvidenceBytes();
        return hard > 0 ? hard : SupportComposeOptions.HARD_BUDGET_BYTES;
    }

    private static Check checkHangDump(Path serverDir, JsonObject ops, SupportComposeOptions opts) {
        long hard = hangBudget(opts, serverDir);
        HangPresence presence = inspectHangs(serverDir, hard);
        boolean softHangContext = softHangContext(ops);

        if (presence.packable()) {
            return new Check(
                    "hang_dump",
                    Status.PASS,
                    softHangContext
                            ? "Hang dump is present and small enough to pack."
                            : "Hang dump included under watchtower/hangs.",
                    false);
        }
        if (presence.presentButOverBudget()) {
            return new Check(
                    "hang_dump",
                    Status.WARN,
                    "Hang dump on disk is too large for this pack's size limit — it will be omitted.",
                    false);
        }
        if (softHangContext) {
            return new Check(
                    "hang_dump",
                    Status.WARN,
                    "No hang dump on disk — enable SOFT_HANG_THREAD_DUMP or attach stacks another way.",
                    false);
        }
        return new Check(
                "hang_dump",
                Status.SKIP,
                "No soft-hang context for this pack.",
                false);
    }

    private record HangPresence(boolean packable, boolean presentButOverBudget) {
        static HangPresence none() {
            return new HangPresence(false, false);
        }
    }

    private static HangPresence inspectHangs(Path serverDir, long hardBudget) {
        if (serverDir == null) {
            return HangPresence.none();
        }
        Path dir = WatchtowerFiles.hangsDir(serverDir);
        if (!Files.isDirectory(dir)) {
            return HangPresence.none();
        }
        boolean any = false;
        boolean anyPackable = false;
        boolean anyOver = false;
        try (var stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                String n = p.getFileName().toString();
                if (!Files.isRegularFile(p) || !(n.endsWith(".txt") || n.endsWith(".log"))) {
                    continue;
                }
                any = true;
                long size = Files.size(p);
                long counted = Math.min(size, HangDumpWriter.MAX_BYTES);
                if (counted <= hardBudget) {
                    anyPackable = true;
                } else {
                    anyOver = true;
                }
            }
        } catch (Exception ignored) {
            return HangPresence.none();
        }
        if (anyPackable) {
            return new HangPresence(true, false);
        }
        if (any && anyOver) {
            return new HangPresence(false, true);
        }
        return HangPresence.none();
    }

    private static boolean softHangContext(JsonObject ops) {
        if (ops == null || !ops.has(OpsCacheSchema.SOFT_HANG) || !ops.get(OpsCacheSchema.SOFT_HANG).isJsonObject()) {
            return false;
        }
        JsonObject soft = ops.getAsJsonObject(OpsCacheSchema.SOFT_HANG);
        if (soft.has(OpsCacheSchema.SOFT_HANG_ACTIVE)
                && soft.get(OpsCacheSchema.SOFT_HANG_ACTIVE).isJsonPrimitive()
                && soft.get(OpsCacheSchema.SOFT_HANG_ACTIVE).getAsBoolean()) {
            return true;
        }
        if (soft.has(OpsCacheSchema.SOFT_HANG_STALL_SECONDS)
                && soft.get(OpsCacheSchema.SOFT_HANG_STALL_SECONDS).isJsonPrimitive()
                && soft.get(OpsCacheSchema.SOFT_HANG_STALL_SECONDS).getAsLong() > 0) {
            return true;
        }
        return soft.has(OpsCacheSchema.SOFT_HANG_RECOVERED_AT)
                && soft.get(OpsCacheSchema.SOFT_HANG_RECOVERED_AT).isJsonPrimitive()
                && !soft.get(OpsCacheSchema.SOFT_HANG_RECOVERED_AT).getAsString().isBlank();
    }

    private static Long maxCrashMtime(JsonObject catalog, List<String> selected) {
        if (!catalog.has("crashes") || !catalog.get("crashes").isJsonArray()) {
            return null;
        }
        Long max = null;
        for (JsonElement el : catalog.getAsJsonArray("crashes")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String file = row.has("file") && row.get("file").isJsonPrimitive()
                    ? row.get("file").getAsString()
                    : (row.has("name") && row.get("name").isJsonPrimitive()
                    ? row.get("name").getAsString() : "");
            if (file.isBlank() || !matchesSelected(selected, file)) {
                continue;
            }
            if (!row.has("mtime") || !row.get("mtime").isJsonPrimitive()) {
                continue;
            }
            long mt = row.get("mtime").getAsLong();
            if (max == null || mt > max) {
                max = mt;
            }
        }
        return max;
    }

    private static Long maxLogMtime(JsonObject catalog, SupportComposeOptions opts) {
        if (!catalog.has("logs") || !catalog.get("logs").isJsonArray()) {
            return null;
        }
        List<String> wanted = new ArrayList<>();
        for (SupportComposeOptions.LogSelection sel : opts.logs()) {
            if (sel != null && sel.file() != null && !sel.file().isBlank()
                    && sel.mode() != SupportComposeOptions.LogMode.OFF) {
                wanted.add(sel.file().trim());
            }
        }
        if (wanted.isEmpty() && opts.includeLatestLogTail()) {
            wanted.add("latest.log");
        }
        Long max = null;
        for (JsonElement el : catalog.getAsJsonArray("logs")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String name = row.has("name") && row.get("name").isJsonPrimitive()
                    ? row.get("name").getAsString() : "";
            if (name.isBlank() || !matchesSelected(wanted, name)) {
                continue;
            }
            if (!row.has("mtime") || !row.get("mtime").isJsonPrimitive()) {
                continue;
            }
            long mt = row.get("mtime").getAsLong();
            if (max == null || mt > max) {
                max = mt;
            }
        }
        return max;
    }

    private static boolean matchesSelected(List<String> selected, String file) {
        String bare = file.replace('\\', '/');
        int slash = bare.lastIndexOf('/');
        if (slash >= 0) {
            bare = bare.substring(slash + 1);
        }
        for (String s : selected) {
            if (s == null || s.isBlank()) {
                continue;
            }
            String sb = s.replace('\\', '/');
            int ss = sb.lastIndexOf('/');
            if (ss >= 0) {
                sb = sb.substring(ss + 1);
            }
            if (sb.equalsIgnoreCase(bare) || s.equalsIgnoreCase(file)) {
                return true;
            }
        }
        return false;
    }
}
