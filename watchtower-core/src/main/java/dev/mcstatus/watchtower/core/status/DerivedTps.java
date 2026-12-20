package dev.mcstatus.watchtower.core.status;

/** TPS worked out from a tick time. The server cannot run above 20. */
public final class DerivedTps {
    private DerivedTps() {
    }

    public static double fromMspt(double mspt) {
        if (Double.isNaN(mspt)) {
            return Double.NaN;
        }
        return Math.min(20.0, 1000.0 / Math.max(mspt, 0.001));
    }
}
