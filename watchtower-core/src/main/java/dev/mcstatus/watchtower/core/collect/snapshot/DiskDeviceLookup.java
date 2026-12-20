package dev.mcstatus.watchtower.core.collect.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds which real disks hold the server folder, so {@code /proc/diskstats} can be read for them.
 *
 * <p>The old lookup took the last word of the device column in {@code /proc/mounts}. On Docker that is
 * {@code overlay}, on LVM it is {@code ubuntu--vg-ubuntu--lv}; neither is a {@code /proc/diskstats} name, so disk
 * activity was never read. This class works from {@code /proc/self/mountinfo} (major:minor of the mount),
 * follows {@code /sys/dev/block/<maj:min>} up to the whole disk and down {@code slaves/} for device-mapper and
 * RAID, and for an overlay mount uses the mount that backs its upperdir. When none of that finds a disk it falls
 * back to the sum of every whole disk. All parsing is pure so tests can feed real-looking files.
 */
public final class DiskDeviceLookup {

    private static final Pattern PARTITION_NAME = Pattern.compile(
            "^(?:(?:sd|vd|xvd|hd)[a-z]+\\d+|(?:nvme\\d+n\\d+|mmcblk\\d+|loop\\d+)p\\d+)$");

    private DiskDeviceLookup() {
    }

    /** One line of mountinfo. {@code superOptions} is the field after the filesystem source. */
    public record Mount(String majMin, String root, String mountPoint, String fsType, String source,
                        String superOptions) {
        int major() {
            int colon = majMin.indexOf(':');
            try {
                return colon > 0 ? Integer.parseInt(majMin.substring(0, colon)) : 0;
            } catch (NumberFormatException e) {
                return 0;
            }
        }
    }

    /** One line of diskstats; only the fields the live page uses. */
    public record DiskStat(String name, long readsCompleted, long readSectors, long timeReadingMs,
                           long writesCompleted, long writeSectors, long timeWritingMs) {
    }

    /** What the lookup needs from sysfs. The real one reads {@code /sys}; tests give a map. */
    public interface Sysfs {
        /** Canonical sysfs path of {@code /sys/dev/block/<majMin>}, or null. */
        String pathOfDevNo(String majMin);

        /** Canonical sysfs path of {@code /sys/class/block/<name>}, or null. */
        String pathOfName(String name);

        /** Names listed in {@code <path>/slaves}. */
        List<String> slaves(String path);

        /** True when {@code <path>/partition} exists. */
        boolean isPartition(String path);
    }

    // ------------------------------------------------------------------ parsing

    public static List<Mount> parseMountInfo(List<String> lines) {
        List<Mount> out = new ArrayList<>();
        for (String line : lines) {
            String[] parts = line.trim().split(" ");
            int dash = -1;
            for (int i = 6; i < parts.length; i++) {
                if (parts[i].equals("-")) {
                    dash = i;
                    break;
                }
            }
            if (dash < 0 || parts.length < dash + 4) {
                continue;
            }
            out.add(new Mount(parts[2], unescape(parts[3]), unescape(parts[4]),
                    parts[dash + 1], unescape(parts[dash + 2]), parts[dash + 3]));
        }
        return out;
    }

    /** mountinfo writes space, tab, newline and backslash as octal escapes. */
    static String unescape(String s) {
        if (s.indexOf('\\') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && isOctal(s, i + 1)) {
                sb.append((char) Integer.parseInt(s.substring(i + 1, i + 4), 8));
                i += 3;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isOctal(String s, int from) {
        if (from + 3 > s.length()) {
            return false;
        }
        for (int i = from; i < from + 3; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '7') {
                return false;
            }
        }
        return true;
    }

    public static List<DiskStat> parseDiskstats(List<String> lines) {
        List<DiskStat> out = new ArrayList<>();
        for (String line : lines) {
            String[] p = line.trim().split("\\s+");
            if (p.length < 11) {
                continue;
            }
            try {
                out.add(new DiskStat(p[2], Long.parseLong(p[3]), Long.parseLong(p[5]), Long.parseLong(p[6]),
                        Long.parseLong(p[7]), Long.parseLong(p[9]), Long.parseLong(p[10])));
            } catch (NumberFormatException ignored) {
                // a short or odd line: skip it
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ lookup

    /** The mount whose mount point is the longest prefix of {@code path}; later lines win a tie. */
    public static Mount mountFor(List<Mount> mounts, String path) {
        Mount best = null;
        int bestLen = -1;
        for (Mount m : mounts) {
            if (covers(m.mountPoint(), path) && m.mountPoint().length() >= bestLen) {
                best = m;
                bestLen = m.mountPoint().length();
            }
        }
        return best;
    }

    private static boolean covers(String mountPoint, String path) {
        if (mountPoint.equals("/")) {
            return path.startsWith("/");
        }
        return path.equals(mountPoint) || path.startsWith(mountPoint + "/");
    }

    static boolean isNetworkOrFuse(String fsType) {
        String t = fsType.toLowerCase(Locale.ROOT);
        return t.contains("nfs") || t.contains("cifs") || t.contains("smb") || t.contains("fuse")
                || t.equals("9p") || t.contains("gluster") || t.equals("virtiofs");
    }

    /**
     * The whole-disk names behind {@code serverDir}, in {@code /proc/diskstats} spelling. Empty when the folder is on
     * a network mount. Never empty on a plain host: it falls back to every whole disk in {@code stats}.
     */
    public static List<String> resolveDisks(List<Mount> mounts, String serverDir, Sysfs sysfs,
                                            List<DiskStat> stats) {
        Mount mount = mountFor(mounts, serverDir);
        if (mount != null && isNetworkOrFuse(mount.fsType())) {
            return List.of();
        }
        if (mount != null && "overlay".equals(mount.fsType())) {
            String upper = optionValue(mount.superOptions(), "upperdir");
            Mount backing = upper != null ? mountFor(mounts, upper) : null;
            if (backing != null && !"overlay".equals(backing.fsType())) {
                mount = backing;
            } else {
                mount = null;
            }
        }
        if (mount != null && mount.major() != 0) {
            Set<String> names = new LinkedHashSet<>();
            collectWholeDisks(sysfs.pathOfDevNo(mount.majMin()), sysfs, names, 0);
            if (!names.isEmpty()) {
                return new ArrayList<>(names);
            }
        }
        return wholeDisks(stats, sysfs);
    }

    private static void collectWholeDisks(String path, Sysfs sysfs, Set<String> out, int depth) {
        if (path == null || depth > 6) {
            return;
        }
        if (sysfs.isPartition(path)) {
            path = parentPath(path);
            if (path == null) {
                return;
            }
        }
        List<String> slaves = sysfs.slaves(path);
        if (slaves == null || slaves.isEmpty()) {
            out.add(lastSegment(path));
            return;
        }
        for (String slave : slaves) {
            collectWholeDisks(sysfs.pathOfName(slave), sysfs, out, depth + 1);
        }
    }

    /** Every whole physical disk in diskstats: no partitions, loop, ram, zram, device-mapper or md. */
    public static List<String> wholeDisks(List<DiskStat> stats, Sysfs sysfs) {
        List<String> out = new ArrayList<>();
        for (DiskStat s : stats) {
            String n = s.name();
            if (n.startsWith("loop") || n.startsWith("ram") || n.startsWith("zram") || n.startsWith("dm-")
                    || n.startsWith("md") || n.startsWith("sr") || n.startsWith("fd")) {
                continue;
            }
            String path = sysfs.pathOfName(n);
            boolean partition = path != null ? sysfs.isPartition(path) : PARTITION_NAME.matcher(n).matches();
            if (!partition) {
                out.add(n);
            }
        }
        return out;
    }

    /** Sums the counters of the named disks. Null when none of them is in {@code stats}. */
    public static DiskStat sum(List<DiskStat> stats, List<String> disks) {
        long r = 0, rs = 0, tr = 0, w = 0, ws = 0, tw = 0;
        int hits = 0;
        for (DiskStat s : stats) {
            if (disks.contains(s.name())) {
                hits++;
                r += s.readsCompleted();
                rs += s.readSectors();
                tr += s.timeReadingMs();
                w += s.writesCompleted();
                ws += s.writeSectors();
                tw += s.timeWritingMs();
            }
        }
        return hits == 0 ? null : new DiskStat(String.join("+", disks), r, rs, tr, w, ws, tw);
    }

    private static String optionValue(String options, String key) {
        for (String o : options.split(",")) {
            if (o.startsWith(key + "=")) {
                return o.substring(key.length() + 1);
            }
        }
        return null;
    }

    private static String lastSegment(String path) {
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }

    private static String parentPath(String path) {
        int i = path.lastIndexOf('/');
        return i > 0 ? path.substring(0, i) : null;
    }

    // ------------------------------------------------------------------ the real host

    /** Reads {@code /sys} for real. */
    public static Sysfs hostSysfs() {
        return new Sysfs() {
            @Override
            public String pathOfDevNo(String majMin) {
                return real(Path.of("/sys/dev/block", majMin));
            }

            @Override
            public String pathOfName(String name) {
                return real(Path.of("/sys/class/block", name));
            }

            @Override
            public List<String> slaves(String path) {
                Path dir = Path.of(path, "slaves");
                List<String> out = new ArrayList<>();
                if (Files.isDirectory(dir)) {
                    try (var stream = Files.newDirectoryStream(dir)) {
                        for (Path p : stream) {
                            out.add(p.getFileName().toString());
                        }
                    } catch (IOException ignored) {
                        // no slaves
                    }
                }
                return out;
            }

            @Override
            public boolean isPartition(String path) {
                return Files.exists(Path.of(path, "partition"));
            }

            private String real(Path link) {
                try {
                    return Files.exists(link) ? link.toRealPath().toString().replace('\\', '/') : null;
                } catch (IOException e) {
                    return null;
                }
            }
        };
    }

    /** Disks behind {@code serverDir} on this host, or an empty list when it is not Linux or nothing resolves. */
    public static List<String> resolveOnHost(String serverDir, List<DiskStat> stats) {
        Path mountinfo = Path.of("/proc/self/mountinfo");
        if (!Files.isRegularFile(mountinfo)) {
            return List.of();
        }
        try {
            List<Mount> mounts = parseMountInfo(Files.readAllLines(mountinfo, StandardCharsets.UTF_8));
            String abs = realFolder(serverDir);
            if (abs == null) {
                return List.of();
            }
            return resolveDisks(mounts, abs, hostSysfs(), stats);
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /**
     * The server folder with symlinks resolved, so a link to another disk finds that disk. Falls back to the plain
     * absolute path when the folder cannot be resolved; null when the text is not a path at all.
     */
    static String realFolder(String serverDir) {
        try {
            Path p = Path.of(serverDir);
            try {
                return p.toRealPath().toString().replace('\\', '/');
            } catch (IOException e) {
                return p.toAbsolutePath().normalize().toString().replace('\\', '/');
            }
        } catch (RuntimeException e) {
            return null;
        }
    }
}
