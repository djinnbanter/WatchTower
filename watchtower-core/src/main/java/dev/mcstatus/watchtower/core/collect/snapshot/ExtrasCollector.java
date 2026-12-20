package dev.mcstatus.watchtower.core.collect.snapshot;

import dev.mcstatus.watchtower.core.collect.LogPatterns;
import dev.mcstatus.watchtower.core.collect.ModJarMetadataCache;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.collect.world.DimensionStorageScanner;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.LogReader;
import dev.mcstatus.watchtower.core.util.Times;
import com.google.gson.Gson;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.fs.HostProbes;
import dev.mcstatus.watchtower.core.fs.ProcessResult;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

/**
 * Extended collectors: storage, security, bandwidth, load attribution, mods (ported from mc-status-extras.py).
 */
public final class ExtrasCollector {

    private static final Gson GSON = new Gson();

    private ExtrasCollector() {
    }

    public static JsonObject collectStorage(String serverDir) {
        JsonObject result = new JsonObject();
        String[] worldPaths = {
                serverDir + "/world",
                serverDir + "/DIM-1",
                serverDir + "/DIM1"
        };
        long worldTotal = 0;
        boolean worldFound = false;
        for (String wp : worldPaths) {
            if (Files.isDirectory(Path.of(wp))) {
                Long b = duBytes(wp);
                if (b != null) {
                    worldTotal += b;
                    worldFound = true;
                }
            }
        }
        if (worldFound) {
            result.addProperty("world_bytes", worldTotal);
            result.addProperty("world_gb", Math.round(worldTotal / (1024.0 * 1024.0 * 1024.0) * 100.0) / 100.0);
        }

        Long serverB = duBytes(serverDir);
        if (serverB != null) {
            result.addProperty("server_dir_bytes", serverB);
            result.addProperty("server_dir_gb", Math.round(serverB / (1024.0 * 1024.0 * 1024.0) * 100.0) / 100.0);
        }

        Path logsDir = Path.of(serverDir, "logs");
        if (Files.isDirectory(logsDir)) {
            Long lb = duBytes(logsDir.toString());
            if (lb != null) {
                result.addProperty("logs_bytes", lb);
                result.addProperty("logs_mb", Math.round(lb / (1024.0 * 1024.0) * 10.0) / 10.0);
            }
        }
        DimensionStorageScanner.attachCategoryBreakdowns(Path.of(serverDir), result);
        return result;
    }

    /**
     * Reads util and await from `iostat -x` output by header name. `-x 1 2` prints two reports and the
     * first is the average since boot, so the last row for the device wins. Empty when no header or row.
     */
    static JsonObject parseIostat(List<String> lines, String device) {
        JsonObject out = new JsonObject();
        List<String> header = null;
        List<String> row = null;
        List<String> rowHeader = null;
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty()) {
                continue;
            }
            String[] cols = t.split("\\s+");
            if (cols[0].equalsIgnoreCase("Device") || cols[0].equalsIgnoreCase("Device:")) {
                header = List.of(cols);
            } else if (header != null && cols[0].equals(device) && cols.length == header.size()) {
                row = List.of(cols);
                rowHeader = header;
            }
        }
        if (row == null) {
            return out;
        }
        int util = rowHeader.indexOf("%util");
        int rAwait = rowHeader.indexOf("r_await");
        int wAwait = rowHeader.indexOf("w_await");
        int await = rowHeader.indexOf("await");
        try {
            Double utilVal = util >= 0 ? Double.valueOf(row.get(util)) : null;
            Double awaitVal = null;
            if (rAwait >= 0 && wAwait >= 0) {
                awaitVal = Math.max(Double.parseDouble(row.get(rAwait)), Double.parseDouble(row.get(wAwait)));
            } else if (await >= 0) {
                awaitVal = Double.valueOf(row.get(await));
            }
            if (utilVal == null || awaitVal == null) {
                return new JsonObject();
            }
            out.addProperty("device", device);
            out.addProperty("util_pct", utilVal);
            out.addProperty("await_ms", awaitVal);
            out.addProperty("source", "iostat");
            return out;
        } catch (NumberFormatException e) {
            return new JsonObject();
        }
    }

    public static JsonObject collectDiskIo(String serverDir) {
        String device = resolveBlockDevice(serverDir);
        if (device == null) {
            return null;
        }

        for (String[] cmd : new String[][]{
                {"iostat", "-x", "1", "2"},
                {"sar", "-d", "1", "2"}
        }) {
            try {
                ProcessResult res = ProcessRunner.shared().run(List.of(cmd), Duration.ofSeconds(15), true);
                if (res.unavailable() || res.timedOut() || res.exit() == -1) {
                    continue;
                }
                String out = res.stdout().strip();
                if (out.isEmpty()) {
                    continue;
                }
                String[] lines = out.split("\\R");
                for (int i = lines.length - 1; i >= 0; i--) {
                    String line = lines[i];
                    if (!line.contains(device) || line.toLowerCase(Locale.ROOT).startsWith("device")) {
                        continue;
                    }
                    String[] cols = line.trim().split("\\s+");
                    if ("sar".equals(cmd[0]) && cols.length >= 5) {
                        try {
                            JsonObject io = new JsonObject();
                            io.addProperty("device", device);
                            io.add("util_pct", null);
                            io.addProperty("tps", Double.parseDouble(cols[2]));
                            io.addProperty("source", "sar");
                            return io;
                        } catch (NumberFormatException ignored) {
                            // try next line
                        }
                    }
                }
            } catch (Exception ignored) {
                // try next command
            }
        }
        return null;
    }

    public static int countMods(String serverDir) {
        Path modsDir = Path.of(serverDir, "mods");
        if (!Files.isDirectory(modsDir)) {
            return 0;
        }
        // Same rule as the running server's count: regular files whose name ends in .jar, any case.
        return ModJarMetadataCache.countEnabledJars(ModJarMetadataCache.fingerprintModsDir(modsDir));
    }

    /**
     * Fallback mod list from jar filenames when snapshot mods are unavailable.
     */
    public static JsonArray listModsFromDir(String serverDir) {
        return ModJarMetadataReader.listModsFromDir(serverDir);
    }

    public static JsonObject computeLoadAttribution(
            boolean dhPregenActive,
            Integer playersOnline,
            Integer concurrentAtWorstLag,
            Integer verdictPlayers) {
        int players = playersOnline != null ? playersOnline : 0;
        int atLag = concurrentAtWorstLag != null ? concurrentAtWorstLag : players;
        if (verdictPlayers != null) {
            atLag = verdictPlayers;
        }

        String verdict = "unknown";
        if (dhPregenActive && atLag == 0) {
            verdict = "likely_pregen";
        } else if (atLag > 0 && !dhPregenActive) {
            verdict = "likely_gameplay";
        } else if (dhPregenActive && atLag > 0) {
            verdict = "mixed";
        } else if (dhPregenActive) {
            verdict = "likely_pregen";
        } else if (atLag > 0) {
            verdict = "likely_gameplay";
        }

        JsonObject result = new JsonObject();
        result.addProperty("dh_pregen_active", dhPregenActive);
        result.addProperty("players_online", players);
        result.addProperty("concurrent_at_worst_lag", atLag);
        result.addProperty("verdict", verdict);
        return result;
    }

    public static JsonObject collectSecurity(
            ZonedDateTime windowStart,
            String craftyAuditPath,
            List<String> mcLogPaths) {
        return collectSecurity(windowStart, craftyAuditPath, mcLogPaths, null);
    }

    /** Same, and unreadable bytes in any log read go to the staging warnings (staging may be null). */
    public static JsonObject collectSecurity(
            ZonedDateTime windowStart,
            String craftyAuditPath,
            List<String> mcLogPaths,
            JsonObject staging) {
        JsonObject result = new JsonObject();
        result.addProperty("failed_ssh", 0);
        result.addProperty("failed_crafty", 0);
        result.addProperty("failed_mc", 0);
        Set<String> ips = new HashSet<>();

        String sinceArg = windowStart != null
                ? windowStart.format(Times.pattern("yyyy-MM-dd HH:mm:ss"))
                : "24 hours ago";

        Instant now = Instant.now();
        Instant since = windowStart != null ? windowStart.toInstant() : now.minusSeconds(86400);
        java.time.ZoneId zone = Times.displayZone();
        int failedSsh = countSshFailuresJournal(sinceArg, ips);
        result.addProperty("failed_ssh", failedSsh);

        if (failedSsh == 0) {
            for (String path : List.of("/var/log/auth.log", "/var/log/auth.log.1")) {
                if (!Files.isRegularFile(Path.of(path))) {
                    continue;
                }
                int n = countSshFailuresFile(path, ips, staging, since, now, zone);
                result.addProperty("failed_ssh", n);
                if (n > 0) {
                    break;
                }
            }
        }

        if (craftyAuditPath != null && Files.isRegularFile(Path.of(craftyAuditPath))) {
            try {
                result.addProperty("failed_crafty", countCraftyFailures(
                        LogReader.readAllLines(Path.of(craftyAuditPath), staging), since, ips));
            } catch (IOException ignored) {
                // skip
            }
        }

        for (String path : mcLogPaths) {
            if (!Files.isRegularFile(Path.of(path))) {
                continue;
            }
            try {
                for (String line : LogReader.readAllLines(Path.of(path), staging)) {
                    if (LogPatterns.MC_AUTH_FAIL.matcher(line).find()) {
                        result.addProperty("failed_mc", result.get("failed_mc").getAsInt() + 1);
                    }
                }
            } catch (IOException ignored) {
                // skip
            }
        }

        int privateCount = 0;
        int publicCount = 0;
        for (String ipS : ips) {
            try {
                InetAddress addr = InetAddress.getByName(ipS);
                if (addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress()) {
                    privateCount++;
                } else {
                    publicCount++;
                }
            } catch (Exception ignored) {
                // skip invalid
            }
        }

        JsonArray ipArr = new JsonArray();
        ips.stream().sorted().forEach(ipArr::add);
        result.add("unique_ips", ipArr);
        result.addProperty("unique_ip_count", ips.size());
        result.addProperty("private_ip_count", privateCount);
        result.addProperty("public_ip_count", publicCount);
        return result;
    }

    public static JsonObject readProcNetDev() {
        Path procNet = Path.of("/proc/net/dev");
        if (!Files.isRegularFile(procNet)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(procNet, StandardCharsets.UTF_8);
            JsonObject best = null;
            for (int i = 2; i < lines.size(); i++) {
                String line = lines.get(i);
                int colon = line.indexOf(':');
                if (colon < 0) {
                    continue;
                }
                String iface = line.substring(0, colon).strip();
                if ("lo".equals(iface)) {
                    continue;
                }
                String[] cols = line.substring(colon + 1).trim().split("\\s+");
                if (cols.length < 9) {
                    continue;
                }
                long rx = Long.parseLong(cols[0]);
                long tx = Long.parseLong(cols[8]);
                JsonObject candidate = new JsonObject();
                candidate.addProperty("interface", iface);
                candidate.addProperty("rx_bytes", rx);
                candidate.addProperty("tx_bytes", tx);
                if (best == null
                        || rx + tx > best.get("rx_bytes").getAsLong() + best.get("tx_bytes").getAsLong()) {
                    best = candidate;
                }
            }
            return best;
        } catch (IOException | NumberFormatException e) {
            return null;
        }
    }

    /**
     * Cumulative read/write bytes for the block device backing {@code serverDir} (Linux /proc/diskstats).
     */
    public static JsonObject readServerDiskIo(String serverDir) {
        Path diskstats = Path.of("/proc/diskstats");
        if (serverDir == null || serverDir.isBlank() || !Files.isRegularFile(diskstats)) {
            return null;
        }
        try {
            var stats = DiskDeviceLookup.parseDiskstats(Files.readAllLines(diskstats, StandardCharsets.UTF_8));
            var disks = DiskDeviceLookup.resolveOnHost(serverDir, stats);
            var sum = disks.isEmpty() ? null : DiskDeviceLookup.sum(stats, disks);
            return sum == null ? null : diskIoObject(sum);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static JsonObject diskIoObject(DiskDeviceLookup.DiskStat s) {
        JsonObject io = new JsonObject();
        io.addProperty("device", s.name());
        io.addProperty("read_bytes", s.readSectors() * 512L);
        io.addProperty("write_bytes", s.writeSectors() * 512L);
        io.addProperty("reads_completed", s.readsCompleted());
        io.addProperty("writes_completed", s.writesCompleted());
        io.addProperty("time_reading_ms", s.timeReadingMs());
        io.addProperty("time_writing_ms", s.timeWritingMs());
        io.addProperty("source", "diskstats");
        return io;
    }

    public static JsonObject readProcDiskstats(String device) {
        if (device == null || device.isBlank()) {
            return null;
        }
        Path diskstats = Path.of("/proc/diskstats");
        if (!Files.isRegularFile(diskstats)) {
            return null;
        }
        try {
            for (String line : Files.readAllLines(diskstats, StandardCharsets.UTF_8)) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length < 14) {
                    continue;
                }
                String name = parts[2];
                if (!device.equals(name) && !name.startsWith(device)) {
                    continue;
                }
                long readSectors = Long.parseLong(parts[5]);
                long writeSectors = Long.parseLong(parts[9]);
                long writesCompleted = Long.parseLong(parts[7]);
                long timeWritingMs = Long.parseLong(parts[10]);
                long readsCompleted = Long.parseLong(parts[3]);
                long timeReadingMs = Long.parseLong(parts[6]);
                JsonObject io = new JsonObject();
                io.addProperty("device", name);
                io.addProperty("read_bytes", readSectors * 512L);
                io.addProperty("write_bytes", writeSectors * 512L);
                io.addProperty("reads_completed", readsCompleted);
                io.addProperty("writes_completed", writesCompleted);
                io.addProperty("time_reading_ms", timeReadingMs);
                io.addProperty("time_writing_ms", timeWritingMs);
                io.addProperty("source", "diskstats");
                return io;
            }
        } catch (IOException | NumberFormatException e) {
            return null;
        }
        return null;
    }

    public static Double storageDeltaMb(long currentBytes, JsonArray history, double hours) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        double target = Instant.now().getEpochSecond() - hours * 3600.0;
        JsonObject past = null;
        List<JsonObject> sorted = new ArrayList<>();
        for (var el : history) {
            sorted.add(el.getAsJsonObject());
        }
        sorted.sort((a, b) -> Double.compare(
                a.has("ts") ? a.get("ts").getAsDouble() : 0,
                b.has("ts") ? b.get("ts").getAsDouble() : 0));
        for (JsonObject entry : sorted) {
            double ts = entry.has("ts") ? entry.get("ts").getAsDouble() : 0;
            if (ts <= target) {
                past = entry;
            }
        }
        if (past == null && !sorted.isEmpty()) {
            past = sorted.getFirst();
        }
        if (past == null || !past.has("world_bytes")) {
            return null;
        }
        long delta = currentBytes - past.get("world_bytes").getAsLong();
        return Math.round(delta / (1024.0 * 1024.0) * 10.0) / 10.0;
    }

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(ExtrasCollector.class.getName());
    private static final java.util.concurrent.atomic.AtomicBoolean JOURNAL_CAP_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * The journal read keeps only the last {@link ProcessRunner#DEFAULT_MAX_BYTES} bytes. When it hit that cap the
     * SSH failure count covers only the tail of the window, so say so once per JVM.
     */
    static void noteJournalCap(ProcessResult res) {
        if (res != null && res.truncated() && JOURNAL_CAP_LOGGED.compareAndSet(false, true)) {
            LOG.info("WatchTower: the journal for the SSH failure count was longer than "
                    + ProcessRunner.DEFAULT_MAX_BYTES + " bytes; only the newest part was read, so the count may be low.");
        }
    }

    static void resetJournalCapNoteForTest() {
        JOURNAL_CAP_LOGGED.set(false);
    }

    private static int countSshFailuresJournal(String sinceArg, Set<String> ips) {
        try {
            ProcessResult res = ProcessRunner.shared().run(
                    List.of("journalctl", "--since", sinceArg, "-q", "--no-pager"),
                    Duration.ofSeconds(30), ProcessRunner.DEFAULT_MAX_BYTES, Map.of(), true, true);
            if (res.unavailable() || res.timedOut() || res.exit() == -1) {
                return 0;
            }
            noteJournalCap(res);
            int count = 0;
            for (String line : res.stdout().split("\\R")) {
                if (LogPatterns.SSH_FAIL.matcher(line).find()) {
                    count++;
                }
                Matcher m = LogPatterns.IPV4.matcher(line);
                while (m.find()) {
                    ips.add(m.group(1));
                }
            }
            return count;
        } catch (Exception e) {
            return 0;
        }
    }

    private static final java.util.regex.Pattern SYSLOG_TS = java.util.regex.Pattern.compile(
            "^([A-Z][a-z]{2})\\s+(\\d{1,2})\\s+(\\d{2}):(\\d{2}):(\\d{2})\\b");
    private static final java.util.regex.Pattern ISO_TS = java.util.regex.Pattern.compile(
            "^(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2}):(\\d{2})(?:[.,]\\d+)?(Z|[+-]\\d{2}:?\\d{2})?");
    private static final List<String> MONTHS = List.of(
            "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec");

    /** Time of a syslog or ISO log line, or null when the line has none. */
    static Instant lineInstant(String line, Instant now, java.time.ZoneId zone) {
        try {
            java.util.regex.Matcher iso = ISO_TS.matcher(line);
            if (iso.find()) {
                java.time.LocalDateTime ldt = java.time.LocalDateTime.of(
                        Integer.parseInt(iso.group(1)), Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3)),
                        Integer.parseInt(iso.group(4)), Integer.parseInt(iso.group(5)), Integer.parseInt(iso.group(6)));
                String off = iso.group(7);
                if (off == null) {
                    return ldt.atZone(zone).toInstant();
                }
                if (off.equals("Z")) {
                    return ldt.toInstant(java.time.ZoneOffset.UTC);
                }
                String o = off.contains(":") ? off : off.substring(0, 3) + ":" + off.substring(3);
                return ldt.toInstant(java.time.ZoneOffset.of(o));
            }
            java.util.regex.Matcher sys = SYSLOG_TS.matcher(line);
            if (sys.find()) {
                int month = MONTHS.indexOf(sys.group(1)) + 1;
                if (month == 0) {
                    return null;
                }
                int year = now.atZone(zone).getYear();
                Instant t = java.time.LocalDateTime.of(year, month, Integer.parseInt(sys.group(2)),
                        Integer.parseInt(sys.group(3)), Integer.parseInt(sys.group(4)), Integer.parseInt(sys.group(5)))
                        .atZone(zone).toInstant();
                if (t.isAfter(now.plusSeconds(86400))) {
                    t = java.time.LocalDateTime.of(year - 1, month, Integer.parseInt(sys.group(2)),
                            Integer.parseInt(sys.group(3)), Integer.parseInt(sys.group(4)),
                            Integer.parseInt(sys.group(5))).atZone(zone).toInstant();
                }
                return t;
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /**
     * Counts ssh failures in lines that fall inside the window. Lines with no readable time are skipped,
     * and only in-window lines add to {@code ips}.
     */
    static int countSshFailuresLines(
            List<String> lines, Instant since, Instant now, java.time.ZoneId zone, Set<String> ips) {
        int count = 0;
        for (String line : lines) {
            Instant t = lineInstant(line, now, zone);
            if (t == null || t.isBefore(since) || t.isAfter(now.plusSeconds(86400))) {
                continue;
            }
            if (LogPatterns.SSH_FAIL.matcher(line).find()) {
                count++;
            }
            Matcher m = LogPatterns.IPV4.matcher(line);
            while (m.find()) {
                ips.add(m.group(1));
            }
        }
        return count;
    }

    private static final DateTimeFormatter CRAFTY_TS = Times.pattern("yyyy-MM-dd HH:mm:ss,SSS");

    /** Counts failed-login audit lines whose UTC {@code time} is inside the window; IPs from those lines only. */
    static int countCraftyFailures(List<String> lines, Instant since, Set<String> ips) {
        int count = 0;
        for (String raw : lines) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            try {
                JsonObject rec = GSON.fromJson(line, JsonObject.class);
                String time = Json.str(rec, "time", "");
                if (time.isEmpty()) {
                    continue;
                }
                Instant t = java.time.LocalDateTime.parse(time, CRAFTY_TS).toInstant(java.time.ZoneOffset.UTC);
                if (t.isBefore(since)) {
                    continue;
                }
                String action = (Json.str(rec, "action", "") + Json.str(rec, "event", "")).toLowerCase(Locale.ROOT);
                if (action.contains("fail") || action.contains("denied") || action.contains("invalid")) {
                    count++;
                }
                String sip = rec.has("source_ip") && !rec.get("source_ip").isJsonNull()
                        ? rec.get("source_ip").getAsString()
                        : Json.str(rec, "ip", "");
                if (!sip.isEmpty()) {
                    ips.add(sip);
                }
            } catch (RuntimeException ignored) {
                // skip
            }
        }
        return count;
    }

    private static int countSshFailuresFile(
            String path, Set<String> ips, JsonObject staging, Instant since, Instant now, java.time.ZoneId zone) {
        try {
            return countSshFailuresLines(LogReader.readAllLines(Path.of(path), staging), since, now, zone, ips);
        } catch (IOException ignored) {
            return 0;
        }
    }

    private static Long duBytes(String path) {
        // strict: a non-zero exit gives null, as before
        return new HostProbes(ProcessRunner.shared()).duBytes(path, Duration.ofSeconds(120), true);
    }

    /**
     * True when the filesystem backing {@code serverDir} looks networked (NFS/CIFS/SMB/FUSE).
     */
    public static boolean isNetworkFilesystem(String serverDir) {
        String fstype = resolveMountFsType(serverDir);
        if (fstype == null) {
            return false;
        }
        String t = fstype.toLowerCase(Locale.ROOT);
        return t.contains("nfs") || t.contains("cifs") || t.contains("smb")
                || t.contains("fuse") || t.equals("9p") || t.contains("gluster");
    }

    /**
     * Timed write+fsync probe (≤4 KiB) under {@code watchtower/.io-probe.tmp}.
     * Returns {@code write_latency_ms} or null on failure / network mounts.
     */
    public static JsonObject probeWriteLatency(String serverDir) {
        if (serverDir == null || serverDir.isBlank() || isNetworkFilesystem(serverDir)) {
            return null;
        }
        Path dir = WatchtowerFiles.root(Path.of(serverDir));
        Path probe = dir.resolve(".io-probe.tmp");
        try {
            Files.createDirectories(dir);
            byte[] payload = new byte[4096];
            long start = System.nanoTime();
            try (var channel = java.nio.channels.FileChannel.open(probe,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.WRITE,
                    java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
                channel.write(java.nio.ByteBuffer.wrap(payload));
                channel.force(true);
            }
            double ms = (System.nanoTime() - start) / 1_000_000.0;
            JsonObject out = new JsonObject();
            out.addProperty("write_latency_ms", Math.round(ms * 10.0) / 10.0);
            out.addProperty("latency_source", "fsync_probe");
            return out;
        } catch (Exception e) {
            return null;
        } finally {
            try {
                Files.deleteIfExists(probe);
            } catch (IOException ignored) {
            }
        }
    }

    public static String resolveMountFsType(String serverDir) {
        try {
            Path serverPath = Path.of(serverDir).toAbsolutePath().normalize();
            Path mount = serverPath;
            while (mount != null && !Files.exists(mount)) {
                mount = mount.getParent();
            }
            while (mount != null && !mount.equals(mount.getRoot())) {
                if (isMountPoint(mount)) {
                    break;
                }
                mount = mount.getParent();
            }
            if (mount == null) {
                mount = serverPath.getRoot();
            }
            Path mounts = Path.of("/proc/mounts");
            if (!Files.isRegularFile(mounts)) {
                return null;
            }
            String mountStr = mount.toString();
            for (String line : Files.readAllLines(mounts, StandardCharsets.UTF_8)) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 3 && parts[1].equals(mountStr)) {
                    return parts[2];
                }
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private static String resolveBlockDevice(String serverDir) {
        try {
            Path serverPath = Path.of(serverDir).toAbsolutePath().normalize();
            Path mount = serverPath;
            while (mount != null && !Files.exists(mount)) {
                mount = mount.getParent();
            }
            while (mount != null && !mount.equals(mount.getRoot())) {
                if (mount.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                    // isMount check via parent walk
                }
                if (isMountPoint(mount)) {
                    break;
                }
                mount = mount.getParent();
            }
            if (mount == null) {
                mount = serverPath.getRoot();
            }
            Path mounts = Path.of("/proc/mounts");
            if (!Files.isRegularFile(mounts)) {
                return null;
            }
            String mountStr = mount.toString();
            for (String line : Files.readAllLines(mounts, StandardCharsets.UTF_8)) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 2 && parts[1].equals(mountStr)) {
                    String dev = parts[0];
                    int slash = dev.lastIndexOf('/');
                    return slash >= 0 ? dev.substring(slash + 1) : dev;
                }
            }
        } catch (IOException ignored) {
            // fall through
        }
        return null;
    }

    private static boolean isMountPoint(Path path) {
        try {
            Path parent = path.getParent();
            if (parent == null) {
                return true;
            }
            return !Files.exists(parent) || !Files.getFileStore(path).equals(Files.getFileStore(parent));
        } catch (IOException e) {
            return path.getParent() == null;
        }
    }
}
