package dev.mcstatus.watchtower.core.collect.panel;

import dev.mcstatus.watchtower.core.collect.BackupClock;
import dev.mcstatus.watchtower.core.collect.LogPatterns;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.LogReader;
import dev.mcstatus.watchtower.core.util.Times;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.storage.PreMigrateBackups;
import dev.mcstatus.watchtower.core.panel.AmpDetector;
import dev.mcstatus.watchtower.core.panel.PanelPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Crafty panel audit log and backup discovery (ported from build_staging).
 */
public final class CraftyCollector {

    private static final Gson GSON = new Gson();
    private static final Pattern CRAFTY_UUID_DIR = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$",
            Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter AUDIT_TS = Times.pattern("yyyy-MM-dd HH:mm:ss,SSS");

    private CraftyCollector() {
    }

    public static void scanCraftyAudit(JsonObject staging, double cutoff, ReportConfig config) {
        String craftyApp = config.craftyApp();
        if (craftyApp == null || craftyApp.isBlank()) {
            return;
        }
        Path audit = Path.of(craftyApp, "logs", "audit.log");
        if (!Files.isRegularFile(audit)) {
            return;
        }

        List<JsonObject> cmds = new ArrayList<>();
        JsonObject counts = new JsonObject();
        counts.addProperty("start", 0);
        counts.addProperty("stop", 0);
        counts.addProperty("restart", 0);
        counts.addProperty("kill", 0);

        List<String> lines;
        try {
            lines = LogReader.readAllLines(audit, staging);
        } catch (IOException e) {
            return;
        }
        // The panel audit log covers every server on the panel. When this server's Crafty id is known
        // (setting, or a servers/<uuid> folder) a row that names a different server id is not ours.
        String ownId = craftyServerId(config.serverDir(), config.craftyServerUuid());
        if (ownId != null && !CRAFTY_UUID_DIR.matcher(ownId).matches()) {
            ownId = null;
        }
        int start = Math.max(0, lines.size() - 1000);
        for (int i = start; i < lines.size(); i++) {
            String line = lines.get(i);
            JsonObject row;
            try {
                row = GSON.fromJson(line, JsonObject.class);
            } catch (com.google.gson.JsonSyntaxException e) {
                continue;
            }
            String msg = Json.str(row, "log_msg", "");
            String t = Json.str(row, "time", "");
            if (ownId != null && namesOtherServer(msg, ownId)) {
                continue;
            }
            if (!msg.contains("start_server") && !msg.contains("stop_server")
                    && !msg.contains("restart_server") && !msg.contains("kill_server")
                    && !msg.contains("pregen")) {
                continue;
            }
            ZonedDateTime ts = null;
            if (!t.isEmpty()) {
                try {
                    ts = java.time.LocalDateTime.parse(t, AUDIT_TS)
                            .atZone(ZoneId.of("UTC"))
                            .withZoneSameInstant(ZoneId.systemDefault());
                    if (CollectSupport.epochSeconds(ts) < cutoff) {
                        continue;
                    }
                } catch (Exception ignored) {
                    ts = null;
                }
            }

            JsonObject cmd = new JsonObject();
            cmd.addProperty("time", t);
            cmd.addProperty("cmd", msg);
            cmds.add(cmd);

            if (msg.contains("start_server")) {
                counts.addProperty("start", counts.get("start").getAsInt() + 1);
            }
            if (msg.contains("stop_server")) {
                counts.addProperty("stop", counts.get("stop").getAsInt() + 1);
            }
            if (msg.contains("restart_server")) {
                counts.addProperty("restart", counts.get("restart").getAsInt() + 1);
            }
            if (msg.contains("kill_server")) {
                counts.addProperty("kill", counts.get("kill").getAsInt() + 1);
            }

            JsonObject event = new JsonObject();
            event.addProperty("time", t.isEmpty() ? "" : t.replace(" ", "T"));
            event.addProperty("type", "panel_command");
            event.addProperty("source", "audit");
            event.addProperty("detail", msg);
            event.addProperty("importance", 6);
            CollectSupport.appendEvent(staging, event);
        }

        if (!cmds.isEmpty()) {
            JsonObject optional = staging.getAsJsonObject("optional");
            JsonArray cmdArr = new JsonArray();
            int from = Math.max(0, cmds.size() - 20);
            for (int i = from; i < cmds.size(); i++) {
                cmdArr.add(cmds.get(i));
            }
            optional.add("crafty_commands", cmdArr);
            optional.add("panel_command_counts", counts);
        }
    }

    public static Path backupDirForServer(ReportConfig config) {
        String configured = config.backupDir();
        if (configured != null && !configured.isBlank()) {
            Path p = configuredBackupPath(config.serverDir(), configured);
            return Files.isDirectory(p) ? p : null;
        }
        return null;
    }

    /** A relative folder is under the server directory. The process working directory is not a backup root. */
    public static Path configuredBackupPath(String serverDir, String configured) {
        Path candidate = Path.of(configured);
        if (!candidate.isAbsolute() && serverDir != null && !serverDir.isBlank()) {
            candidate = Path.of(serverDir).resolve(candidate).normalize();
        }
        return candidate;
    }

    public static List<Path> discoverBackupDirs(ReportConfig config, String serverDir) {
        List<Path> dirs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String extra : config.backupDirs()) {
            if (extra == null || extra.isBlank()) {
                continue;
            }
            Path configured = configuredBackupPath(serverDir, extra);
            addBackupDir(dirs, seen, configured);
            expandConfiguredBackupSubdirs(dirs, seen, configured, 2);
        }
        Path primary = backupDirForServer(config);
        if (primary != null) {
            addBackupDir(dirs, seen, primary);
            for (Path sub : backupSearchDirs(primary, serverDir)) {
                addBackupDir(dirs, seen, sub);
            }
        }
        if (!ownerSetBackupDir(config)) {
            addBackupDir(dirs, seen, ampLocalBackups(config, serverDir));
        }
        return dirs;
    }

    private static boolean ownerSetBackupDir(ReportConfig config) {
        if (config.backupDir() != null && !config.backupDir().isBlank()) {
            return true;
        }
        return config.backupDirs().stream().anyMatch(s -> s != null && !s.isBlank());
    }

    /** AMP's own {@code <instance>/Backups} folder, or null when this is not AMP or it is not there. */
    static Path ampLocalBackups(ReportConfig config, String serverDir) {
        if (serverDir == null || serverDir.isBlank()) {
            return null;
        }
        boolean knownAmp = "amp".equalsIgnoreCase(config.panelDetected());
        return AmpDetector.localBackupsDir(java.util.Map.of(), Path.of(serverDir), knownAmp).orElse(null);
    }

    private static void addBackupDir(List<Path> dirs, Set<String> seen, Path path) {
        if (path == null) {
            return;
        }
        try {
            if (!Files.isDirectory(path)) {
                return;
            }
            String key = path.toRealPath().toString();
            if (seen.add(key)) {
                dirs.add(path);
            }
        } catch (IOException e) {
            String key = path.toAbsolutePath().normalize().toString();
            if (seen.add(key)) {
                dirs.add(path);
            }
        }
    }

    public static List<Path> backupSearchDirs(Path backupDir, String serverDir) {
        List<Path> dirs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        addBackupDir(dirs, seen, backupDir);
        if (serverDir != null && !serverDir.isBlank()) {
            addBackupDir(dirs, seen, backupDir.resolve(Path.of(serverDir).getFileName()));
        }
        expandConfiguredBackupSubdirs(dirs, seen, backupDir, 2);
        return dirs;
    }

    private static void expandConfiguredBackupSubdirs(List<Path> dirs, Set<String> seen, Path root, int depth) {
        if (depth <= 0 || root == null || !Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> stream = Files.list(root)) {
            for (Path child : stream.filter(Files::isDirectory).toList()) {
                addBackupDir(dirs, seen, child);
                expandConfiguredBackupSubdirs(dirs, seen, child, depth - 1);
            }
        } catch (IOException ignored) {
            // optional expansion under user-configured path
        }
    }

    public static boolean backupMatchesServer(Path path, String serverDir) {
        String serverName = Path.of(serverDir).getFileName().toString().toLowerCase(Locale.ROOT);
        String uuidPrefix = serverName.length() >= 8 ? serverName.substring(0, 8) : serverName;
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.contains(uuidPrefix) || name.contains(serverName);
    }

    /**
     * Crafty, DiscoPanel, PufferPanel, MineOS, AMP, and similar layouts store backups under a
     * per-server directory (timestamp or generic filenames). Flat Wings stores use backup UUIDs.
     */
    public static boolean skipServerFilenameMatch(Path searchDir, String serverDir) {
        return backupSearchDirIsServerScoped(searchDir, serverDir)
                || backupSearchDirIsCraftyUuidFolder(searchDir)
                || backupSearchDirIsInstanceBackupsFolder(searchDir, serverDir)
                || backupSearchDirIsServerDataDir(searchDir, serverDir)
                || backupSearchDirIsFlatPanelStore(searchDir)
                || backupSearchDirIsMineOsServerBackup(searchDir, serverDir);
    }

    /** Crafty {@code backups/<server-uuid>/} — timestamp filenames do not embed the server id. */
    public static boolean backupSearchDirIsCraftyUuidFolder(Path searchDir) {
        if (searchDir == null) {
            return false;
        }
        Path parent = searchDir.getParent();
        if (parent == null || parent.getFileName() == null) {
            return false;
        }
        if (!"backups".equalsIgnoreCase(parent.getFileName().toString())) {
            return false;
        }
        Path fileName = searchDir.getFileName();
        return fileName != null && CRAFTY_UUID_DIR.matcher(fileName.toString()).matches();
    }

    /**
     * True when {@code dir} is {@code backups/<server-uuid>/} or any nested folder under it
     * (Crafty backup-job UUID subfolders).
     */
    public static boolean backupPathUnderCraftyServerBackup(Path dir, String serverDir, String craftyServerUuid) {
        String serverId = craftyServerId(serverDir, craftyServerUuid);
        if (serverId == null || dir == null) {
            return false;
        }
        Path walk = dir.normalize();
        while (walk != null) {
            Path parent = walk.getParent();
            if (parent != null && parent.getFileName() != null
                    && "backups".equalsIgnoreCase(parent.getFileName().toString())) {
                Path name = walk.getFileName();
                if (name != null && name.toString().equalsIgnoreCase(serverId)) {
                    return true;
                }
            }
            walk = parent;
        }
        return false;
    }

    public static boolean isUnderUserConfiguredBackupDir(Path dir, ReportConfig config) {
        if (dir == null || config == null) {
            return false;
        }
        Path normalized = normalizePath(dir);
        String primary = config.backupDir();
        if (primary != null && !primary.isBlank() && pathEqualsOrDescendant(normalized, Path.of(primary))) {
            return true;
        }
        for (String extra : config.backupDirs()) {
            if (extra != null && !extra.isBlank() && pathEqualsOrDescendant(normalized, Path.of(extra))) {
                return true;
            }
        }
        return false;
    }

    public static boolean trustBackupArchive(Path trustDir, String serverDir, ReportConfig config) {
        if (trustDir == null) {
            return false;
        }
        if (config != null && isUnderUserConfiguredBackupDir(trustDir, config)) {
            return true;
        }
        if (config != null && !ownerSetBackupDir(config)) {
            Path amp = ampLocalBackups(config, serverDir);
            if (amp != null && normalizePath(amp).equals(normalizePath(trustDir))) {
                return true;
            }
        }
        String craftyUuid = config != null ? config.craftyServerUuid() : "";
        return skipServerFilenameMatch(trustDir, serverDir)
                || backupPathUnderCraftyServerBackup(trustDir, serverDir, craftyUuid);
    }

    private static final Pattern AUDIT_SERVER_ID = Pattern.compile(
            "ID:\\s*([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})", Pattern.CASE_INSENSITIVE);

    /** True when the audit message carries a server id and it is not {@code ownId}. A row with no id is kept. */
    private static boolean namesOtherServer(String msg, String ownId) {
        Matcher m = AUDIT_SERVER_ID.matcher(msg);
        return m.find() && !m.group(1).equalsIgnoreCase(ownId);
    }

    private static String craftyServerId(String serverDir, String craftyServerUuid) {
        if (craftyServerUuid != null && !craftyServerUuid.isBlank()) {
            return craftyServerUuid;
        }
        if (serverDir != null && !serverDir.isBlank()) {
            return Path.of(serverDir).getFileName().toString();
        }
        return null;
    }

    private static Path normalizePath(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize();
        }
    }

    private static boolean pathEqualsOrDescendant(Path child, Path root) {
        Path r = normalizePath(root);
        Path c = normalizePath(child);
        return c.startsWith(r);
    }

    public static boolean backupSearchDirIsServerScoped(Path searchDir, String serverDir) {
        if (serverDir == null || serverDir.isBlank() || searchDir == null) {
            return false;
        }
        String serverName = Path.of(serverDir).getFileName().toString().toLowerCase(Locale.ROOT);
        if (serverName.isEmpty()) {
            return false;
        }
        Path fileName = searchDir.getFileName();
        if (fileName == null) {
            return false;
        }
        return fileName.toString().toLowerCase(Locale.ROOT).equals(serverName);
    }

    /** AMP {@code Instances/<name>/Backups/} and similar instance-local backup folders. */
    public static boolean backupSearchDirIsInstanceBackupsFolder(Path searchDir, String serverDir) {
        if (serverDir == null || serverDir.isBlank() || searchDir == null) {
            return false;
        }
        Path sd = Path.of(serverDir).normalize();
        Path parent = searchDir.getParent();
        if (parent == null || !parent.normalize().equals(sd)) {
            return false;
        }
        Path fileName = searchDir.getFileName();
        return fileName != null && "backups".equalsIgnoreCase(fileName.toString());
    }

    /** Multicraft world backups ({@code world.zip}) live in the server directory itself. */
    public static boolean backupSearchDirIsServerDataDir(Path searchDir, String serverDir) {
        if (serverDir == null || serverDir.isBlank() || searchDir == null) {
            return false;
        }
        return Path.of(serverDir).normalize().equals(searchDir.normalize());
    }

    /**
     * Pterodactyl/Pelican Wings local backups: {@code {backup-uuid}.tar.gz} in a flat node directory
     * (filename does not contain the server UUID).
     */
    public static boolean backupSearchDirIsFlatPanelStore(Path searchDir) {
        if (searchDir == null) {
            return false;
        }
        String norm = PanelPaths.normalizedPathString(searchDir);
        return norm.endsWith("/pterodactyl/backups")
                || norm.endsWith("/pelican/backups")
                || norm.equals("/var/lib/pterodactyl/backups")
                || norm.equals("/var/lib/pelican/backups");
    }

    /** MineOS: {@code .../backup/<server>/} or {@code .../archive/<server>/}. */
    public static boolean backupSearchDirIsMineOsServerBackup(Path searchDir, String serverDir) {
        if (serverDir == null || serverDir.isBlank() || searchDir == null) {
            return false;
        }
        String serverName = Path.of(serverDir).getFileName().toString().toLowerCase(Locale.ROOT);
        Path fileName = searchDir.getFileName();
        if (fileName == null || !fileName.toString().toLowerCase(Locale.ROOT).equals(serverName)) {
            return false;
        }
        Path parent = searchDir.getParent();
        if (parent == null || parent.getFileName() == null) {
            return false;
        }
        String parentName = parent.getFileName().toString().toLowerCase(Locale.ROOT);
        return "backup".equals(parentName) || "archive".equals(parentName);
    }

    public static List<Path> iterBackupCandidates(List<Path> searchDirs, String serverDir) {
        return iterBackupCandidates(searchDirs, serverDir, ReportConfig.builder().build());
    }

    public static List<Path> iterBackupCandidates(List<Path> searchDirs, String serverDir, ReportConfig config) {
        List<Path> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Path root : searchDirs) {
            for (Path p : collectBackupEntries(root)) {
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                String key;
                try {
                    key = p.toRealPath().toString();
                } catch (IOException e) {
                    key = p.toAbsolutePath().normalize().toString();
                }
                if (seen.contains(key)) {
                    continue;
                }
                String low = p.getFileName().toString().toLowerCase(Locale.ROOT);
                boolean suffixMatch = false;
                for (String sfx : LogPatterns.BACKUP_SUFFIXES) {
                    if (low.endsWith(sfx)) {
                        suffixMatch = true;
                        break;
                    }
                }
                if (!suffixMatch) {
                    continue;
                }
                Path trustDir = p.getParent() != null ? p.getParent() : root;
                if (!trustBackupArchive(trustDir, serverDir, config)
                        && serverDir != null && !serverDir.isBlank() && !backupMatchesServer(p, serverDir)) {
                    continue;
                }
                seen.add(key);
                candidates.add(p);
            }
        }
        return candidates;
    }

    public static void scanBackups(JsonObject staging, String serverDir, double cutoff, ReportConfig config) {
        JsonObject optional = staging.getAsJsonObject("optional");
        List<Path> searchDirs = discoverBackupDirs(config, serverDir);
        if (searchDirs.isEmpty()) {
            JsonObject unconfigured = new JsonObject();
            unconfigured.addProperty("status", "unconfigured");
            unconfigured.addProperty("hint", "Choose a backup folder in the dashboard Backups tab, or set BACKUP_DIR / BACKUP_DIRS in watchtower/watchtower.conf");
            optional.add("last_backup", unconfigured);
            return;
        }

        BackupScanStats stats = scanBackupDirs(searchDirs, serverDir, config);
        List<Path> candidates = stats.candidates();

        JsonArray searchedArr = new JsonArray();
        searchDirs.forEach(p -> searchedArr.add(p.toString()));

        if (candidates.isEmpty()) {
            JsonObject notFound = new JsonObject();
            notFound.addProperty("status", "not_found");
            notFound.addProperty("dir", searchDirs.getFirst().toString());
            notFound.addProperty("reason", stats.reason());
            notFound.addProperty("files_seen", stats.filesSeen());
            notFound.addProperty("files_matching_suffix", stats.filesMatchingSuffix());
            notFound.addProperty("files_matching_server", stats.filesMatchingServer());
            notFound.add("search_dirs", searchedArr);
            notFound.addProperty("searched_dirs", searchDirs.size());
            notFound.addProperty("inventory_count", 0);
            attachVolumeRelation(notFound, serverDir, searchDirs);
            optional.add("last_backup", notFound);
            return;
        }

        candidates.sort(Comparator.comparingLong(p -> {
            try {
                return -Files.getLastModifiedTime(p).toMillis();
            } catch (IOException e) {
                return 0;
            }
        }));

        Path newest = candidates.getFirst();
        long mtime;
        long size;
        try {
            mtime = Files.getLastModifiedTime(newest).toMillis() / 1000L;
            size = Files.size(newest);
        } catch (IOException e) {
            return;
        }

        ZonedDateTime when = Instant.ofEpochSecond(mtime).atZone(ZoneId.systemDefault());
        double sizeGb = Math.round(size / (1024.0 * 1024.0 * 1024.0) * 10.0) / 10.0;
        boolean inLookback = mtime >= cutoff;
        long ageSec = Instant.now().getEpochSecond() - mtime;
        // A backup time more than 5 minutes ahead of the clock has no known age; a smaller lead counts as now.
        boolean ageUnknown = BackupClock.isAhead(ageSec * 1000L);
        ageSec = BackupClock.clampedAgeMs(ageSec * 1000L) / 1000L;
        int warnDays = config.backupWarnDays();
        boolean warnStale = !ageUnknown && ageSec > (long) warnDays * 86400L;
        double ageDays = Math.round(ageSec / 86400.0 * 10.0) / 10.0;
        double ageHours = Math.round(ageSec / 3600.0 * 10.0) / 10.0;

        JsonObject lastBackup = new JsonObject();
        // status tracks warn threshold only — LOOKBACK_HOURS must not become "stale"/failure
        lastBackup.addProperty("status", warnStale ? "stale" : "success");
        lastBackup.addProperty("path", newest.getFileName().toString());
        lastBackup.addProperty("size_gb", sizeGb);
        lastBackup.addProperty("time", CollectSupport.iso(when));
        lastBackup.addProperty("dir", searchDirs.getFirst().toString());
        lastBackup.add("search_dirs", searchedArr);
        lastBackup.addProperty("searched_dirs", searchDirs.size());
        lastBackup.addProperty("newest_on_disk", CollectSupport.iso(when));
        lastBackup.addProperty("newest_size_gb", sizeGb);
        if (ageUnknown) {
            BackupClock.markAgeUnknown(lastBackup, true);
        } else {
            lastBackup.addProperty("age_days", ageDays);
            lastBackup.addProperty("age_hours", ageHours);
        }
        lastBackup.addProperty("warn_days", warnDays);
        lastBackup.addProperty("stale", warnStale);
        // Informational vs caller cutoff (BAU continuous scans pass a 24h cutoff; deep audit may use LOOKBACK_HOURS)
        lastBackup.addProperty("in_lookback", inLookback);

        JsonArray inventory = buildBackupInventory(candidates, serverDir, 15);
        if (candidates.size() > 15) {
            // The list holds the 15 newest files. Say so, so a reader does not take a short list for a short history.
            lastBackup.addProperty("inventory_truncated", true);
        }
        lastBackup.addProperty("inventory_count", inventory.size());
        attachVolumeRelation(lastBackup, serverDir, searchDirs);
        optional.add("backup_inventory", inventory);
        optional.add("last_backup", lastBackup);
    }

    /**
     * Whether configured backup folders share the server's filesystem volume
     * ({@link java.nio.file.FileStore}). Used by Storage UI copy — backups may
     * live on the same disk or a separate one / NAS.
     */
    static void attachVolumeRelation(JsonObject lastBackup, String serverDir, List<Path> searchDirs) {
        if (lastBackup == null || searchDirs == null || searchDirs.isEmpty()
                || serverDir == null || serverDir.isBlank()) {
            return;
        }
        Path server = Path.of(serverDir);
        int same = 0;
        int separate = 0;
        for (Path dir : searchDirs) {
            Boolean eq = sameFileStore(server, dir);
            if (eq == null) {
                continue;
            }
            if (eq) {
                same++;
            } else {
                separate++;
            }
        }
        if (same == 0 && separate == 0) {
            lastBackup.addProperty("volume_relation", "unknown");
            return;
        }
        if (same > 0 && separate == 0) {
            lastBackup.addProperty("same_volume", true);
            lastBackup.addProperty("volume_relation", "same");
        } else if (separate > 0 && same == 0) {
            lastBackup.addProperty("same_volume", false);
            lastBackup.addProperty("volume_relation", "separate");
        } else {
            lastBackup.addProperty("same_volume", false);
            lastBackup.addProperty("volume_relation", "mixed");
        }
    }

    /**
     * @return true/false when both paths resolve to an existing FileStore; null if unknown
     */
    static Boolean sameFileStore(Path a, Path b) {
        if (a == null || b == null) {
            return null;
        }
        try {
            Path aa = existingAncestor(a);
            Path bb = existingAncestor(b);
            if (aa == null || bb == null) {
                return null;
            }
            return Files.getFileStore(aa).equals(Files.getFileStore(bb));
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    private static Path existingAncestor(Path path) {
        Path p = path.toAbsolutePath().normalize();
        while (p != null && !Files.exists(p)) {
            p = p.getParent();
        }
        return p;
    }

    private static JsonArray buildBackupInventory(List<Path> candidates, String serverDir, int limit) {
        JsonArray inventory = new JsonArray();
        int count = Math.min(limit, candidates.size());
        for (int i = 0; i < count; i++) {
            Path p = candidates.get(i);
            try {
                long mtime = Files.getLastModifiedTime(p).toMillis() / 1000L;
                long size = Files.size(p);
                ZonedDateTime when = Instant.ofEpochSecond(mtime).atZone(ZoneId.systemDefault());
                double sizeGb = Math.round(size / (1024.0 * 1024.0 * 1024.0) * 10.0) / 10.0;
                long rowAgeSec = Instant.now().getEpochSecond() - mtime;
                boolean rowAgeUnknown = BackupClock.isAhead(rowAgeSec * 1000L);
                double ageDays = Math.round(Math.max(0L, rowAgeSec) / 86400.0 * 10.0) / 10.0;
                JsonObject row = new JsonObject();
                row.addProperty("path", p.toString());
                row.addProperty("filename", p.getFileName().toString());
                row.addProperty("size_gb", sizeGb);
                row.addProperty("time", CollectSupport.iso(when));
                if (rowAgeUnknown) {
                    row.addProperty("age_unknown", true);
                } else {
                    row.addProperty("age_days", ageDays);
                }
                row.addProperty("matches_server",
                        backupMatchesServer(p, serverDir)
                                || skipServerFilenameMatch(p.getParent(), serverDir));
                inventory.add(row);
            } catch (IOException ignored) {
                // skip unreadable entry
            }
        }
        return inventory;
    }

    private record BackupScanStats(
            List<Path> candidates,
            int filesSeen,
            int filesMatchingSuffix,
            int filesMatchingServer,
            String reason
    ) {
    }

    private static BackupScanStats scanBackupDirs(List<Path> searchDirs, String serverDir, ReportConfig config) {
        List<Path> candidates = new ArrayList<>();
        int filesSeen = 0;
        int suffixMatch = 0;
        int serverMatch = 0;
        Set<String> seen = new HashSet<>();
        for (Path root : searchDirs) {
            for (Path p : collectBackupEntries(root)) {
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                filesSeen++;
                // A storage pre-migrate copy is never a server backup, whatever folder it sits in.
                if (PreMigrateBackups.isPreMigrate(p)) {
                    continue;
                }
                String key;
                try {
                    key = p.toRealPath().toString();
                } catch (IOException e) {
                    key = p.toAbsolutePath().normalize().toString();
                }
                if (seen.contains(key)) {
                    continue;
                }
                String low = p.getFileName().toString().toLowerCase(Locale.ROOT);
                boolean hasSuffix = false;
                for (String sfx : LogPatterns.BACKUP_SUFFIXES) {
                    if (low.endsWith(sfx)) {
                        hasSuffix = true;
                        break;
                    }
                }
                if (!hasSuffix) {
                    continue;
                }
                suffixMatch++;
                Path trustDir = p.getParent() != null ? p.getParent() : root;
                if (!trustBackupArchive(trustDir, serverDir, config)
                        && serverDir != null && !serverDir.isBlank() && !backupMatchesServer(p, serverDir)) {
                    continue;
                }
                seen.add(key);
                serverMatch++;
                candidates.add(p);
            }
        }
        String reason;
        if (filesSeen == 0) {
            reason = "empty";
        } else if (suffixMatch == 0) {
            reason = "no_suffix_match";
        } else if (serverMatch == 0) {
            reason = "no_server_match";
        } else {
            reason = "none";
        }
        return new BackupScanStats(candidates, filesSeen, suffixMatch, serverMatch, reason);
    }

    /**
     * Lists regular files in {@code root}, plus archives in nested subdirectories (Crafty
     * {@code backups/<server-uuid>/<backup-job-uuid>/} layout).
     */
    public static List<Path> collectBackupEntries(Path root) {
        List<Path> entries = new ArrayList<>();
        collectBackupEntriesRecursive(root, entries, 0, 3);
        return entries;
    }

    private static void collectBackupEntriesRecursive(Path dir, List<Path> entries, int depth, int maxDepth) {
        if (depth > maxDepth || !Files.isDirectory(dir)) {
            return;
        }
        List<Path> subdirs = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                if (Files.isRegularFile(p)) {
                    entries.add(p);
                } else if (Files.isDirectory(p)) {
                    subdirs.add(p);
                }
            }
        } catch (IOException ignored) {
            return;
        }
        if (depth < maxDepth) {
            for (Path sub : subdirs) {
                collectBackupEntriesRecursive(sub, entries, depth + 1, maxDepth);
            }
        }
    }
}
