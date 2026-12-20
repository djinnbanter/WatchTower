package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.panel.HostMemorySteps;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;

/**
 * Which live checks run. {@code backupSuppressLocalMissing} is the report's BACKUP_SUPPRESS_LOCAL_MISSING switch: with
 * it on (the shipped default), a local backup that is not found stays quiet while a fresh external backup exists.
 * {@code hostMemorySteps} is the memory steps for the setup the owner runs on, worded when the pass runs. Null means
 * no setup was supplied (a default pass), which adds no lines; the unknown line comes only from {@link #from}, when the
 * report config names no known setup. It is read from the current conf on every pass, so a new choice shows on the next one.
 */
public record DetectorSettings(
        boolean clientOnServer,
        boolean externalKill,
        boolean silentFail,
        boolean worldPressure,
        boolean joinClinic,
        boolean worldRisk,
        boolean backupSuppressLocalMissing,
        String hostMemorySteps) {

    /** The seven switches, with no setup known. */
    public DetectorSettings(boolean clientOnServer, boolean externalKill, boolean silentFail,
                            boolean worldPressure, boolean joinClinic, boolean worldRisk,
                            boolean backupSuppressLocalMissing) {
        this(clientOnServer, externalKill, silentFail, worldPressure, joinClinic, worldRisk,
                backupSuppressLocalMissing, null);
    }

    /** The six check switches, with the backup switch at its shipped value (on). */
    public DetectorSettings(boolean clientOnServer, boolean externalKill, boolean silentFail,
                            boolean worldPressure, boolean joinClinic, boolean worldRisk) {
        this(clientOnServer, externalKill, silentFail, worldPressure, joinClinic, worldRisk, true);
    }

    public static DetectorSettings allOn() {
        return new DetectorSettings(true, true, true, true, true, true, true);
    }

    public DetectorSettings withWorldPressure(boolean enabled) {
        return new DetectorSettings(clientOnServer, externalKill, silentFail, enabled, joinClinic, worldRisk,
                backupSuppressLocalMissing, hostMemorySteps);
    }

    /** The same settings with the local not-found suppression set as given. */
    public DetectorSettings withBackupSuppressLocalMissing(boolean suppress) {
        return new DetectorSettings(clientOnServer, externalKill, silentFail, worldPressure, joinClinic, worldRisk,
                suppress, hostMemorySteps);
    }

    /** The same settings with the memory steps for the owner's setup (lines joined with a newline). */
    public DetectorSettings withHostMemorySteps(String steps) {
        return new DetectorSettings(clientOnServer, externalKill, silentFail, worldPressure, joinClinic, worldRisk,
                backupSuppressLocalMissing, steps);
    }

    /** The host lines to show now: the ones given, or none when this pass was not given a setup. */
    public String hostMemoryStepsOrNone() {
        return hostMemorySteps == null ? "" : hostMemorySteps;
    }

    /** The same settings with the check behind this group conf key switched off; an unknown key changes nothing. */
    public DetectorSettings withGroupOff(String confKey) {
        return switch (confKey == null ? "" : confKey) {
            case "CLIENT_ON_SERVER_ISSUES_ENABLED" -> new DetectorSettings(false, externalKill, silentFail,
                    worldPressure, joinClinic, worldRisk, backupSuppressLocalMissing, hostMemorySteps);
            case "EXTERNAL_KILL_DETECT_ENABLED" -> new DetectorSettings(clientOnServer, false, silentFail,
                    worldPressure, joinClinic, worldRisk, backupSuppressLocalMissing, hostMemorySteps);
            case "SILENT_FAIL_DETECT_ENABLED" -> new DetectorSettings(clientOnServer, externalKill, false,
                    worldPressure, joinClinic, worldRisk, backupSuppressLocalMissing, hostMemorySteps);
            case "WORLD_PRESSURE_ENABLED" -> new DetectorSettings(clientOnServer, externalKill, silentFail,
                    false, joinClinic, worldRisk, backupSuppressLocalMissing, hostMemorySteps);
            case "JOIN_CLINIC_ENABLED" -> new DetectorSettings(clientOnServer, externalKill, silentFail,
                    worldPressure, false, worldRisk, backupSuppressLocalMissing, hostMemorySteps);
            case "WORLD_RISK_ENABLED" -> new DetectorSettings(clientOnServer, externalKill, silentFail,
                    worldPressure, joinClinic, false, backupSuppressLocalMissing, hostMemorySteps);
            default -> this;
        };
    }

    public static DetectorSettings from(ReportConfig config) {
        return new DetectorSettings(
                config.clientOnServerIssuesEnabled(),
                config.externalKillDetectEnabled(),
                config.silentFailDetectEnabled(),
                config.worldPressureEnabled(),
                config.joinClinicEnabled(),
                config.worldRiskEnabled(),
                config.backupSuppressLocalMissing(),
                HostMemorySteps.joined(config.hostId(), config.hostKind(), config.hostName()));
    }
}
