package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.ArrayList;
import java.util.List;

public final class StatusProjection {

    private StatusProjection() {
    }

    /**
     * The one status every reader shows. Unreviewed crashes make it critical; an empty rollup makes it degraded with
     * the no_rollup_history reason (G5-3); low-TPS minutes or a high MSPT p95 make it degraded with a reason each;
     * otherwise healthy. Only live inputs count. The last report's health word is not one of them (maintainer,
     * 21 Nov: old reports are not used). Open issues feed the count and the worst open severity only.
     */
    public static Status of(StatusInputs in) {
        List<Status.Reason> reasons = new ArrayList<>();
        String grade = grade(in, reasons);
        String status = switch (grade) {
            case "critical" -> "critical";
            case "degraded" -> "warning";
            default -> "ok";
        };
        return new Status(status, grade, gradeWord(grade), reasons, in.openIssues().size(), in.unreviewedCrashes(),
                needsYou(in), issuesBadge(in), in.unreviewedCrashGroups(), worstSeverity(in.openIssues()), in.now());
    }

    /** Every open row, info included, and not the crash pointer card: crash reports live on the Crashes page. */
    static int issuesBadge(StatusInputs in) {
        return in.openIssues().size();
    }

    /** Critical and warning rows still open, plus the one crash pointer card the Issues page shows. Info rows are notes, not asks. */
    static int needsYou(StatusInputs in) {
        int n = 0;
        for (JsonObject row : in.openIssues()) {
            if (!row.has("severity") || row.get("severity").isJsonNull()) {
                continue;
            }
            String sev = row.get("severity").getAsString().toLowerCase(java.util.Locale.ROOT);
            if ("critical".equals(sev) || "warning".equals(sev)) {
                n++;
            }
        }
        return in.unreviewedCrashes() > 0 ? n + 1 : n;
    }

    private static String grade(StatusInputs in, List<Status.Reason> reasons) {
        if (in.unreviewedCrashes() > 0) {
            reasons.add(new Status.Reason("unreviewed_crashes", "critical",
                    RulebookText.say("text.common.status_reason_unreviewed_crashes",
                            RulebookText.values("count", in.unreviewedCrashes())),
                    "crashes"));
            return "critical";
        }
        if (in.rollupEmpty()) {
            reasons.add(new Status.Reason("no_rollup_history", "warning",
                    RulebookText.say("text.common.status_reason_no_rollup_history", RulebookText.values()),
                    "insights"));
            return "degraded";
        }
        StatusLimits limits = in.limits();
        boolean lowTps = in.lowTpsMinutes24h() >= limits.lowTpsMinutesThreshold24h();
        boolean msptHigh = in.msptP95h24() != null && in.msptP95h24() > limits.msptWarn();
        if (lowTps) {
            reasons.add(new Status.Reason("low_tps_24h", "warning",
                    RulebookText.say("text.common.status_reason_low_tps_24h",
                            RulebookText.values("count", in.lowTpsMinutes24h())),
                    "insights"));
        }
        if (msptHigh) {
            reasons.add(new Status.Reason("mspt_p95_24h", "warning",
                    RulebookText.say("text.common.status_reason_mspt_p95_24h",
                            RulebookText.values("ms", Math.round(in.msptP95h24()))),
                    "insights"));
        }
        return lowTps || msptHigh ? "degraded" : "healthy";
    }

    private static String gradeWord(String grade) {
        return switch (grade) {
            case "critical" -> "Critical";
            case "degraded" -> "Degraded";
            default -> "Healthy";
        };
    }

    private static String worstSeverity(List<JsonObject> open) {
        String worst = null;
        int rank = 0;
        for (JsonObject row : open) {
            if (!row.has("severity") || row.get("severity").isJsonNull()) {
                continue;
            }
            String sev = row.get("severity").getAsString().toLowerCase(java.util.Locale.ROOT);
            int r = "critical".equals(sev) ? 3 : "warning".equals(sev) ? 2 : "info".equals(sev) ? 1 : 0;
            if (r > rank) {
                rank = r;
                worst = sev;
            }
        }
        return worst;
    }

    public static String wordForStatus(String status) {
        if ("critical".equals(status)) {
            return "Critical";
        }
        if ("warning".equals(status)) {
            return "Degraded";
        }
        return "Healthy";
    }
}
