package dev.mcstatus.watchtower.core;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WatchtowerFilesTest {

    @Test
    void oneServerRootYieldsTheRuntimeSet() {
        Path server = Path.of("servers", "homestead");
        Path root = server.resolve("watchtower").normalize();
        assertEquals(root, WatchtowerFiles.root(server));
        assertEquals(root, WatchtowerFiles.reportDir(server));
        assertEquals(root.resolve(".bundle").normalize(), WatchtowerFiles.bundleDir(server));
        assertEquals(root.resolve("ops-cache.json").normalize(), WatchtowerFiles.opsCache(server));
        assertEquals(root.resolve(".watchtower-state.json").normalize(), WatchtowerFiles.state(server));
        assertEquals(root.resolve("live-history.json").normalize(), WatchtowerFiles.liveHistory(server));
        assertEquals(root.resolve("live-history-tail.jsonl").normalize(), WatchtowerFiles.liveHistoryTail(server));
        assertEquals(root.resolve("performance-rollups.json").normalize(), WatchtowerFiles.performanceRollups(server));
        assertEquals(root.resolve("snapshot.json").normalize(), WatchtowerFiles.snapshot(server));
        assertEquals(root.resolve("platform.json").normalize(), WatchtowerFiles.platform(server));
        assertEquals(root.resolve("incidents").normalize(), WatchtowerFiles.incidentsDir(server));
        assertEquals(root.resolve("dashboard-auth.json").normalize(), WatchtowerFiles.dashboardAuth(server));
        assertEquals(root.resolve("audit-log.jsonl").normalize(), WatchtowerFiles.auditLog(server));
        assertEquals(root.resolve(".auth-key").normalize(), WatchtowerFiles.authKey(server));
        assertEquals(root.resolve("spark-upload").normalize(), WatchtowerFiles.sparkUploadDir(server));
        assertEquals(root.resolve("hangs").normalize(), WatchtowerFiles.hangsDir(server));
        assertEquals(root.resolve("restore-verify").normalize(), WatchtowerFiles.restoreVerifyDir(server));
        assertEquals(root.resolve("forensics-cache.json").normalize(), WatchtowerFiles.forensicsCache(server));
        assertEquals(root.resolve("modrinth-cache.json").normalize(), WatchtowerFiles.modrinthCache(server));
        assertEquals(root.resolve("modrinth-status.json").normalize(), WatchtowerFiles.modrinthStatus(server));
        assertEquals(root.resolve("discovery-status.json").normalize(), WatchtowerFiles.discoveryStatus(server));
        assertEquals(root.resolve("watchtower.conf").normalize(), WatchtowerFiles.conf(server));
        assertEquals(root.resolve("config-backups").normalize(), WatchtowerFiles.configBackupsDir(server));
        assertEquals(root.resolve("mod-staging").normalize(), WatchtowerFiles.modStagingDir(server));
        assertEquals(root.resolve("mod-backups").normalize(), WatchtowerFiles.modBackupsDir(server));
        assertEquals("watchtower/hangs/hang-x.txt", WatchtowerFiles.relativeHangDump("hang-x.txt"));
    }
}
