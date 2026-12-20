package dev.mcstatus.watchtower.core.status;

/**
 * The one rule for "no performance history yet" (the {@code no_rollup_history} status reason). The stamp
 * ({@link StatusInputs}) and the request-time scorecard ({@code ScorecardBuilder}) both call it, on both storage
 * engines, so they cannot disagree.
 *
 * <p>A server has history when the rollups hold any minute in the widest window we read (7 days). A restart after a
 * quiet day has no samples in the last 24 hours yet and is not "no history"; only a server with nothing in the
 * whole window is. When only the 24-hour count is known (an older cache), that count decides.
 */
public final class RollupHistory {

    private RollupHistory() {
    }

    /**
     * @param sampleMinutes24h minutes of rollup samples in the last 24 hours, or null when not known
     * @param sampleMinutes7d  minutes of rollup samples in the last 7 days, or null when not known
     * @return true when there is no history; true as well when neither count is known
     */
    public static boolean isEmpty(Integer sampleMinutes24h, Integer sampleMinutes7d) {
        if (sampleMinutes7d != null) {
            return sampleMinutes7d == 0 && (sampleMinutes24h == null || sampleMinutes24h == 0);
        }
        return sampleMinutes24h == null || sampleMinutes24h == 0;
    }
}
