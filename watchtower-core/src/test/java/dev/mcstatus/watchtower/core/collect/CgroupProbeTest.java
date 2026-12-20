package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CgroupProbeTest {

    @TempDir
    Path temp;

    @Test
    void readsCgroupV2MemoryAndCpu() throws Exception {
        Path cgroupRoot = temp.resolve("cgroup");
        Path slice = cgroupRoot.resolve("user.slice/test.slice");
        Files.createDirectories(slice);
        Files.writeString(slice.resolve("memory.max"), "2147483648", StandardCharsets.UTF_8);
        Files.writeString(slice.resolve("memory.current"), "1073741824", StandardCharsets.UTF_8);
        Files.writeString(slice.resolve("cpu.max"), "200000 100000", StandardCharsets.UTF_8);
        Path selfCgroup = temp.resolve("self.cgroup");
        Files.writeString(selfCgroup, "0::/user.slice/test.slice" + System.lineSeparator());

        CgroupProbe.MemoryReading mem = CgroupProbe.readMemory(selfCgroup, cgroupRoot, temp.resolve("meminfo"));
        assertEquals("cgroup_v2", mem.ramSource());
        assertEquals(2.0, mem.totalGb(), 0.01);
        assertEquals(1.0, mem.usedGb(), 0.01);

        CgroupProbe.CpuReading cpu = CgroupProbe.readCpuLimit(selfCgroup, cgroupRoot);
        assertEquals("cgroup_v2", cpu.cpuSource());
        assertEquals(2.0, cpu.limitCores(), 0.01);
    }

    @Test
    void appliesToSystemJson() throws Exception {
        Path cgroupRoot = temp.resolve("cgroup");
        Path slice = cgroupRoot.resolve("docker/abc");
        Files.createDirectories(slice);
        Files.writeString(slice.resolve("memory.max"), "4294967296", StandardCharsets.UTF_8);
        Files.writeString(slice.resolve("memory.current"), "2147483648", StandardCharsets.UTF_8);
        Files.writeString(slice.resolve("cpu.max"), "100000 100000", StandardCharsets.UTF_8);
        Path selfCgroup = temp.resolve("self.cgroup");
        Files.writeString(selfCgroup, "0::/docker/abc" + System.lineSeparator());

        JsonObject system = new JsonObject();
        CgroupProbe.applyToSystem(system, selfCgroup, cgroupRoot, temp.resolve("meminfo"));

        assertEquals(4.0, system.get("mem_total_gb").getAsDouble(), 0.01);
        assertEquals(2.0, system.get("mem_used_gb").getAsDouble(), 0.01);
        assertEquals("cgroup_v2", system.get("ram_source").getAsString());
        assertEquals(1.0, system.get("cpu_limit_cores").getAsDouble(), 0.01);
    }

    @Test
    void fallsBackToProcWhenNoCgroup() throws Exception {
        Path meminfo = temp.resolve("meminfo");
        Files.writeString(meminfo, """
                MemTotal:       16384000 kB
                MemAvailable:    8192000 kB
                """, StandardCharsets.UTF_8);

        CgroupProbe.MemoryReading mem = CgroupProbe.readMemory(temp.resolve("missing"), temp.resolve("cgroup"), meminfo);
        assertEquals("proc", mem.ramSource());
        assertNotNull(mem.totalGb());
        assertNotNull(mem.usedGb());
        assertTrue(mem.usedGb() > 0);
    }

    @Test
    void readsCgroupV2CpuUsageNanos() throws Exception {
        Path cgroupRoot = temp.resolve("cgroup");
        Path slice = cgroupRoot.resolve("docker/abc");
        Files.createDirectories(slice);
        Files.writeString(slice.resolve("cpu.stat"), """
                usage_usec 2500000
                user_usec 2000000
                system_usec 500000
                """, StandardCharsets.UTF_8);
        Path selfCgroup = temp.resolve("self.cgroup");
        Files.writeString(selfCgroup, "0::/docker/abc" + System.lineSeparator());

        Long nanos = CgroupProbe.readCpuUsageNanos(selfCgroup, cgroupRoot);
        assertNotNull(nanos);
        assertEquals(2_500_000_000L, nanos);
    }

    @Test
    void readsCgroupV1CpuacctUsageNanos() throws Exception {
        Path cgroupRoot = temp.resolve("cgroup");
        Path cpuacct = cgroupRoot.resolve("cpuacct/docker/xyz");
        Files.createDirectories(cpuacct);
        Files.writeString(cpuacct.resolve("cpuacct.usage"), "5000000000", StandardCharsets.UTF_8);
        Path memory = cgroupRoot.resolve("memory/docker/xyz");
        Files.createDirectories(memory);
        Path selfCgroup = temp.resolve("self.cgroup");
        Files.writeString(selfCgroup, "12:cpu,cpuacct:/docker/xyz" + System.lineSeparator()
                + "11:memory:/docker/xyz" + System.lineSeparator());

        Long nanos = CgroupProbe.readCpuUsageNanos(selfCgroup, cgroupRoot);
        assertNotNull(nanos);
        assertEquals(5_000_000_000L, nanos);
    }

    private static final long GIB = 1024L * 1024L * 1024L;

    private Path v2(long max, long current, String stat) throws Exception {
        Path cgroupRoot = temp.resolve("cgroup");
        Path slice = cgroupRoot.resolve("docker/c1");
        Files.createDirectories(slice);
        Files.writeString(slice.resolve("memory.max"), Long.toString(max), StandardCharsets.UTF_8);
        Files.writeString(slice.resolve("memory.current"), Long.toString(current), StandardCharsets.UTF_8);
        if (stat != null) {
            Files.writeString(slice.resolve("memory.stat"), stat, StandardCharsets.UTF_8);
        }
        Path self = temp.resolve("self.cgroup");
        Files.writeString(self, "0::/docker/c1\n");
        return self;
    }

    private Path v1(long limit, long usage, String stat) throws Exception {
        Path cgroupRoot = temp.resolve("cgroup");
        Path dir = cgroupRoot.resolve("memory/docker/c1");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("memory.limit_in_bytes"), Long.toString(limit), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("memory.usage_in_bytes"), Long.toString(usage), StandardCharsets.UTF_8);
        if (stat != null) {
            Files.writeString(dir.resolve("memory.stat"), stat, StandardCharsets.UTF_8);
        }
        Path self = temp.resolve("self.cgroup");
        Files.writeString(self, "4:memory:/docker/c1\n");
        return self;
    }

    private CgroupProbe.MemoryReading read(Path self) {
        return CgroupProbe.readMemory(self, temp.resolve("cgroup"), temp.resolve("meminfo"));
    }

    @Test
    void v2SubtractsInactiveFile() throws Exception {
        Path self = v2(4 * GIB, 39 * GIB / 10, "anon 1000\ninactive_file " + (3 * GIB) + "\nactive_file 5\n");
        CgroupProbe.MemoryReading m = read(self);
        assertEquals("cgroup_v2", m.ramSource());
        assertEquals(0.9, m.usedGb(), 0.01);
    }

    @Test
    void v1SubtractsTotalInactiveFile() throws Exception {
        Path self = v1(4 * GIB, 39 * GIB / 10, "cache 7\ntotal_inactive_file " + (3 * GIB) + "\ninactive_file 5\n");
        CgroupProbe.MemoryReading m = read(self);
        assertEquals("cgroup_v1", m.ramSource());
        assertEquals(0.9, m.usedGb(), 0.01);
    }

    @Test
    void inactiveLargerThanUsageClampsToZero() throws Exception {
        Path self = v2(4 * GIB, GIB, "inactive_file " + (2 * GIB) + "\n");
        assertEquals(0.0, read(self).usedGb(), 0.0001);
    }

    @Test
    void missingStatKeepsRaw() throws Exception {
        Path self = v2(4 * GIB, 3 * GIB, null);
        assertEquals(3.0, read(self).usedGb(), 0.01);
    }
}
