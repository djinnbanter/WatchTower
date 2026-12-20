package dev.mcstatus.watchtower.core.panel;

/**
 * Resolved panel environment for report staging.
 */
public record PanelInfo(
        String panelId,
        String panelRoot,
        boolean panelRunning,
        boolean hasPanelDaemon,
        boolean lifecycleSupported,
        boolean panelRunningKnown
) {
    /** Panel state where the running check was made. */
    public PanelInfo(String panelId, String panelRoot, boolean panelRunning, boolean hasPanelDaemon, boolean lifecycleSupported) {
        this(panelId, panelRoot, panelRunning, hasPanelDaemon, lifecycleSupported, true);
    }

    public static PanelInfo unknown() {
        return new PanelInfo("unknown", null, false, false, false);
    }

    public static PanelInfo nativeLinux() {
        return new PanelInfo("none", null, false, false, false);
    }

    public static PanelInfo fromMatch(PanelMatch match, ProcessChecks.Tri running) {
        return new PanelInfo(
                match.panelId(),
                match.panelRoot(),
                running == ProcessChecks.Tri.YES,
                match.hasPanelDaemon(),
                match.lifecycleSupported(),
                running != ProcessChecks.Tri.UNKNOWN
        );
    }
}
