package dev.mcstatus.watchtower.core.collect.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.collect.snapshot.DiskDeviceLookup.DiskStat;
import dev.mcstatus.watchtower.core.collect.snapshot.DiskDeviceLookup.Mount;
import dev.mcstatus.watchtower.core.collect.snapshot.DiskDeviceLookup.Sysfs;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A4: the device lookup, fed files that look like the real ones. */
class DiskDeviceLookupTest {

    private static final String PCI = "/sys/devices/pci0000:00/0000:00:1f.2/ata1/host0/target0:0:0/0:0:0:0/block/";

    /** A fake /sys: devno and name to path, slaves by path, partition paths. */
    private static Sysfs sysfs(Map<String, String> byDevNo, Map<String, String> byName,
                               Map<String, List<String>> slaves, List<String> partitions) {
        return new Sysfs() {
            @Override
            public String pathOfDevNo(String majMin) {
                return byDevNo.get(majMin);
            }

            @Override
            public String pathOfName(String name) {
                return byName.get(name);
            }

            @Override
            public List<String> slaves(String path) {
                return slaves.getOrDefault(path, List.of());
            }

            @Override
            public boolean isPartition(String path) {
                return partitions.contains(path);
            }
        };
    }

    private static final List<String> DISKSTATS = List.of(
            "   7       0 loop0 120 0 2400 40 0 0 0 0 0 20 40 0 0 0 0 0 0",
            "   8       0 sda 91000 4000 5200000 31000 76000 9000 8800000 52000 0 41000 83000 0 0 0 0 800 1200",
            "   8       1 sda1 500 10 4000 90 20 0 160 10 0 60 100 0 0 0 0 0 0",
            "   8       2 sda2 90300 3990 5190000 30800 75000 8990 8790000 51900 0 40900 82700 0 0 0 0 0 0",
            "   8      16 sdb 1000 0 8000 300 2000 0 16000 700 0 800 1000 0 0 0 0 0 0",
            " 253       0 dm-0 90000 0 5150000 30000 74000 0 8700000 51000 0 40000 81000 0 0 0 0 0 0",
            "   1       0 ram0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0");

    @Test
    void mountinfoLineIsParsed() {
        List<Mount> mounts = DiskDeviceLookup.parseMountInfo(List.of(
                "36 35 98:0 /mnt1 /mnt2 rw,noatime master:1 - ext3 /dev/root rw,errors=continue",
                "70 60 8:2 / /srv/my\\040servers rw,relatime shared:4 shared:5 - ext4 /dev/sda2 rw"));
        assertEquals(2, mounts.size());
        assertEquals("98:0", mounts.get(0).majMin());
        assertEquals("/mnt2", mounts.get(0).mountPoint());
        assertEquals("ext3", mounts.get(0).fsType());
        assertEquals("/srv/my servers", mounts.get(1).mountPoint());
        assertEquals("8:2", mounts.get(1).majMin());
    }

    @Test
    void diskstatsLineIsParsed() {
        List<DiskStat> stats = DiskDeviceLookup.parseDiskstats(DISKSTATS);
        DiskStat sda = stats.stream().filter(s -> s.name().equals("sda")).findFirst().orElseThrow();
        assertEquals(5_200_000L, sda.readSectors());
        assertEquals(8_800_000L, sda.writeSectors());
        assertEquals(76_000L, sda.writesCompleted());
        assertEquals(52_000L, sda.timeWritingMs());
    }

    @Test
    void longestMountWins() {
        List<Mount> mounts = DiskDeviceLookup.parseMountInfo(List.of(
                "1 0 8:2 / / rw - ext4 /dev/sda2 rw",
                "2 1 8:16 / /srv rw - ext4 /dev/sdb rw",
                "3 1 8:1 / /srvother rw - ext4 /dev/sda1 rw"));
        assertEquals("8:16", DiskDeviceLookup.mountFor(mounts, "/srv/amp/server").majMin());
        assertEquals("8:1", DiskDeviceLookup.mountFor(mounts, "/srvother/x").majMin());
        assertEquals("8:2", DiskDeviceLookup.mountFor(mounts, "/home/me").majMin());
    }

    @Test
    void plainPartitionResolvesToItsDisk() {
        List<Mount> mounts = DiskDeviceLookup.parseMountInfo(List.of(
                "26 1 8:2 / / rw,relatime - ext4 /dev/sda2 rw"));
        Sysfs fs = sysfs(Map.of("8:2", PCI + "sda/sda2"), Map.of(),
                Map.of(), List.of(PCI + "sda/sda2"));
        assertEquals(List.of("sda"),
                DiskDeviceLookup.resolveDisks(mounts, "/home/mc/server", fs, DiskDeviceLookup.parseDiskstats(DISKSTATS)));
    }

    @Test
    void nvmePartitionResolvesToItsDisk() {
        String ns = "/sys/devices/pci0000:00/0000:00:1d.0/0000:03:00.0/nvme/nvme0/nvme0n1/";
        List<Mount> mounts = DiskDeviceLookup.parseMountInfo(List.of(
                "26 1 259:3 / / rw,relatime - ext4 /dev/nvme0n1p2 rw"));
        Sysfs fs = sysfs(Map.of("259:3", ns + "nvme0n1p2"), Map.of(),
                Map.of(), List.of(ns + "nvme0n1p2"));
        assertEquals(List.of("nvme0n1"), DiskDeviceLookup.resolveDisks(mounts, "/srv/mc", fs, List.of()));
    }

    /** AMP on Ubuntu: the folder is on /dev/mapper/ubuntu--vg-ubuntu--lv, a dm device over sda2. */
    @Test
    void lvmOnSdaFollowsSlavesToTheDisk() {
        List<Mount> mounts = DiskDeviceLookup.parseMountInfo(List.of(
                "29 1 253:0 / / rw,relatime shared:1 - ext4 /dev/mapper/ubuntu--vg-ubuntu--lv rw",
                "31 29 8:1 / /boot/efi rw,relatime shared:15 - vfat /dev/sda1 rw"));
        String dm = "/sys/devices/virtual/block/dm-0";
        Sysfs fs = sysfs(Map.of("253:0", dm),
                Map.of("sda2", PCI + "sda/sda2"),
                Map.of(dm, List.of("sda2")),
                List.of(PCI + "sda/sda2"));
        List<String> disks = DiskDeviceLookup.resolveDisks(mounts, "/home/amp/.ampdata/instances/mc", fs,
                DiskDeviceLookup.parseDiskstats(DISKSTATS));
        assertEquals(List.of("sda"), disks);
        DiskStat sum = DiskDeviceLookup.sum(DiskDeviceLookup.parseDiskstats(DISKSTATS), disks);
        assertNotNull(sum);
        assertEquals(8_800_000L, sum.writeSectors(), "the lvm read must come from the disk, not from dm-0");
    }

    @Test
    void raidSlavesAreSummed() {
        List<Mount> mounts = DiskDeviceLookup.parseMountInfo(List.of("5 1 9:0 / / rw - ext4 /dev/md0 rw"));
        String md = "/sys/devices/virtual/block/md0";
        Sysfs fs = sysfs(Map.of("9:0", md),
                Map.of("sda", PCI + "sda", "sdb", PCI + "sdb"),
                Map.of(md, List.of("sda", "sdb")), List.of());
        assertEquals(List.of("sda", "sdb"), DiskDeviceLookup.resolveDisks(mounts, "/x", fs, List.of()));
        DiskStat sum = DiskDeviceLookup.sum(DiskDeviceLookup.parseDiskstats(DISKSTATS), List.of("sda", "sdb"));
        assertEquals(8_800_000L + 16_000L, sum.writeSectors());
        assertEquals("sda+sdb", sum.name());
    }

    /** Overlay whose upperdir sits on a mount this process can see: use that mount's disk. */
    @Test
    void overlayUsesTheMountBehindItsUpperdir() {
        List<Mount> mounts = DiskDeviceLookup.parseMountInfo(List.of(
                "26 1 8:2 / / rw,relatime - ext4 /dev/sda2 rw",
                "90 26 0:55 / /srv/server rw,relatime - overlay overlay "
                        + "rw,lowerdir=/var/lib/docker/overlay2/l/A,upperdir=/var/lib/docker/overlay2/abc/diff,"
                        + "workdir=/var/lib/docker/overlay2/abc/work"));
        Sysfs fs = sysfs(Map.of("8:2", PCI + "sda/sda2"), Map.of(), Map.of(), List.of(PCI + "sda/sda2"));
        assertEquals(List.of("sda"), DiskDeviceLookup.resolveDisks(mounts, "/srv/server/world", fs,
                DiskDeviceLookup.parseDiskstats(DISKSTATS)));
    }

    /** Inside a container the upperdir is a host path and its mount is not visible: sum the whole disks. */
    @Test
    void overlayWithUnseenUpperdirFallsBackToWholeDisks() {
        List<Mount> mounts = DiskDeviceLookup.parseMountInfo(List.of(
                "1234 1100 0:56 / / rw,relatime master:1 - overlay overlay "
                        + "rw,lowerdir=/var/lib/docker/overlay2/l/ABC,upperdir=/var/lib/docker/overlay2/abc/diff,"
                        + "workdir=/var/lib/docker/overlay2/abc/work",
                "1240 1234 0:59 / /proc rw,nosuid - proc proc rw"));
        Sysfs fs = sysfs(Map.of(),
                Map.of("sda", PCI + "sda", "sda1", PCI + "sda/sda1", "sda2", PCI + "sda/sda2", "sdb", PCI + "sdb"),
                Map.of(), List.of(PCI + "sda/sda1", PCI + "sda/sda2"));
        List<String> disks = DiskDeviceLookup.resolveDisks(mounts, "/data/server", fs,
                DiskDeviceLookup.parseDiskstats(DISKSTATS));
        assertEquals(List.of("sda", "sdb"), disks, "no loop, ram, partitions or dm-0");
    }

    @Test
    void networkMountGivesNoDisk() {
        List<Mount> mounts = DiskDeviceLookup.parseMountInfo(List.of(
                "40 1 0:44 / /mnt/nas rw - nfs4 nas:/export rw,vers=4.2"));
        Sysfs fs = sysfs(Map.of(), Map.of(), Map.of(), List.of());
        assertTrue(DiskDeviceLookup.resolveDisks(mounts, "/mnt/nas/mc", fs,
                DiskDeviceLookup.parseDiskstats(DISKSTATS)).isEmpty());
    }

    @Test
    void sumOfUnknownDiskIsNull() {
        assertNull(DiskDeviceLookup.sum(DiskDeviceLookup.parseDiskstats(DISKSTATS), List.of("sdz")));
    }

    @Test
    void wholeDisksUseNameShapeWhenSysfsHasNothing() {
        List<DiskStat> stats = DiskDeviceLookup.parseDiskstats(List.of(
                "259 0 nvme0n1 1 0 1 1 1 0 1 1 0 1 1",
                "259 1 nvme0n1p1 1 0 1 1 1 0 1 1 0 1 1",
                "179 0 mmcblk0 1 0 1 1 1 0 1 1 0 1 1",
                "179 1 mmcblk0p1 1 0 1 1 1 0 1 1 0 1 1",
                "252 0 zram0 1 0 1 1 1 0 1 1 0 1 1"));
        assertEquals(List.of("nvme0n1", "mmcblk0"),
                DiskDeviceLookup.wholeDisks(stats, sysfs(Map.of(), Map.of(), Map.of(), List.of())));
    }

    // Gate-fix, review M2/M3: a symlinked server folder resolves to its real place; a bad path does not throw.
    @Test
    void aSymlinkedServerFolderResolvesToTheRealOne(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp)
            throws Exception {
        java.nio.file.Path real = java.nio.file.Files.createDirectory(temp.resolve("real"));
        java.nio.file.Path link = temp.resolve("link");
        try {
            java.nio.file.Files.createSymbolicLink(link, real);
        } catch (java.io.IOException | UnsupportedOperationException | SecurityException e) {
            // Windows without the symlink right: a path that goes round through a sub folder still has to land on the real one.
            link = java.nio.file.Files.createDirectory(real.resolve("sub")).resolve("..");
        }
        assertEquals(real.toRealPath().toString().replace('\\', '/'), DiskDeviceLookup.realFolder(link.toString()));
    }

    @Test
    void aFolderThatDoesNotExistKeepsItsAbsolutePath() {
        String got = DiskDeviceLookup.realFolder("no-such-folder-wt-gatefix/sub/../x");
        assertNotNull(got);
        assertTrue(got.endsWith("no-such-folder-wt-gatefix/x"), got);
    }

    @Test
    void textThatIsNotAPathGivesNoFolderAndNoThrow() {
        assertNull(DiskDeviceLookup.realFolder("bad\u0000path"));
        assertTrue(DiskDeviceLookup.resolveOnHost("bad\u0000path", List.of()).isEmpty());
    }
}
