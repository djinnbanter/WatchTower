package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditStore;
import dev.mcstatus.watchtower.core.audit.JsonAuditStore;
import dev.mcstatus.watchtower.core.collect.JsonSnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStore;
import dev.mcstatus.watchtower.core.incident.IncidentStore;
import dev.mcstatus.watchtower.core.incident.JsonIncidentStore;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.JsonReportStore;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.report.StateStore;

import java.nio.file.Path;

/**
 * The JSON store each unbound handle slot forwards to: the engine a world has before any SQLite store is
 * installed. It names only the JSON engine, and the ops store comes from {@link OpsStores}, the one home of the
 * ops-cache path.
 */
final class JsonDefaultStores implements SwappableStores.JsonDefaults {

    @Override
    public OpsStore ops(Path dir) {
        return OpsStores.jsonForServer(dir);
    }

    @Override
    public StateStore state(Path dir) {
        return new JsonStateStore(WatchtowerFiles.state(dir));
    }

    @Override
    public AuditStore audit(Path dir) {
        return new JsonAuditStore(WatchtowerFiles.auditLog(dir));
    }

    @Override
    public IncidentStore incidents(Path dir) {
        return new JsonIncidentStore(WatchtowerFiles.incidentsDir(dir));
    }

    @Override
    public ReportStore reports(Path dir) {
        return new JsonReportStore(WatchtowerFiles.reportDir(dir));
    }

    @Override
    public SnapshotStore snapshots(Path dir) {
        return new JsonSnapshotStore(WatchtowerFiles.root(dir));
    }

    @Override
    public RollupSource rollups(Path dir) {
        return MetricsStores.fileSource(WatchtowerFiles.performanceRollups(dir));
    }
}
