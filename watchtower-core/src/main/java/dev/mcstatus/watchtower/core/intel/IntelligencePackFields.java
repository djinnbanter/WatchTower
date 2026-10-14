package dev.mcstatus.watchtower.core.intel;

import java.util.Set;

public final class IntelligencePackFields {

    public static final Set<String> COLLECTED = Set.of(
            "log.line",
            "crash.text",
            "world.item_entities",
            "world.entity_count",
            "mod.id",
            "ops.issue_id");

    public static final Set<String> KNOWN_SWITCHES = Set.of(
            "WORLD_PRESSURE_ENABLED",
            "CLIENT_ON_SERVER_ISSUES_ENABLED",
            "JOIN_CLINIC_ENABLED",
            "SILENT_FAIL_DETECT_ENABLED",
            "EXTERNAL_KILL_DETECT_ENABLED",
            "WORLD_RISK_ENABLED",
            "DISK_IO_PROBE_ENABLED",
            "BACKUP_VERIFY_ENABLED",
            "LOG_STALE_ENABLED",
            "MOD_ISSUES_ENABLED");

    private IntelligencePackFields() {}
}
