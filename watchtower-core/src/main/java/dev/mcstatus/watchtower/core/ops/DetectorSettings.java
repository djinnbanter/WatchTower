package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.report.ReportConfig;

public record DetectorSettings(
        boolean clientOnServer,
        boolean externalKill,
        boolean silentFail,
        boolean worldPressure,
        boolean joinClinic,
        boolean worldRisk) {

    public static DetectorSettings allOn() {
        return new DetectorSettings(true, true, true, true, true, true);
    }

    public DetectorSettings withWorldPressure(boolean enabled) {
        return new DetectorSettings(clientOnServer, externalKill, silentFail, enabled, joinClinic, worldRisk);
    }

    public static DetectorSettings from(ReportConfig config) {
        return new DetectorSettings(
                config.clientOnServerIssuesEnabled(),
                config.externalKillDetectEnabled(),
                config.silentFailDetectEnabled(),
                config.worldPressureEnabled(),
                config.joinClinicEnabled(),
                config.worldRiskEnabled());
    }
}
