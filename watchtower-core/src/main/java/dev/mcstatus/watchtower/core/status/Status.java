package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.List;

/**
 * The one answer to "is the server okay?" that every reader shows. Built by {@link StatusProjection#of}.
 *
 * @param status                {@code ok}, {@code warning} or {@code critical}
 * @param grade                 {@code healthy}, {@code degraded} or {@code critical}
 * @param gradeWord             {@code Healthy}, {@code Degraded} or {@code Critical}
 * @param reasons               why the grade is not healthy, in the order Overview lists them
 * @param openIssueCount        open {@code issues_live} rows; reviewed rows do not count
 * @param unreviewedCrashes     unreviewed crash files, as {@link CrashReviewProjection} counts them
 * @param needsYouCount         what the Issues page counts as needing the owner: open critical and warning rows, plus one for the crash pointer card when any crash is unreviewed; info rows are not counted
 * @param issuesBadgeCount     every open row, info included, without the crash pointer card: what the Issues badge shows, since crash reports live on the Crashes page only
 * @param unreviewedCrashGroups unreviewed crash groups; null means unknown: the ops cache did not store it, or the report's own crash count was the higher one
 * @param worstOpenSeverity     {@code critical}, {@code warning}, {@code info}, or null when nothing is open
 * @param computedAt            when the status was worked out
 */
public record Status(
        String status,
        String grade,
        String gradeWord,
        List<Reason> reasons,
        int openIssueCount,
        int unreviewedCrashes,
        int needsYouCount,
        int issuesBadgeCount,
        Integer unreviewedCrashGroups,
        String worstOpenSeverity,
        Instant computedAt) {

    public Status {
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
    }

    /** One reason, the same four fields as Overview's {@code scorecard.grade_reasons} rows. */
    public record Reason(String code, String severity, String message, String tab) {
    }

    /** The {@code status} block as the wire carries it, snake_case. A group count or severity that is null is left out. */
    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("status", status);
        o.addProperty("grade", grade);
        o.addProperty("grade_word", gradeWord);
        JsonArray arr = new JsonArray();
        for (Reason r : reasons) {
            JsonObject ro = new JsonObject();
            ro.addProperty("code", r.code());
            ro.addProperty("severity", r.severity());
            ro.addProperty("message", r.message());
            ro.addProperty("tab", r.tab());
            arr.add(ro);
        }
        o.add("reasons", arr);
        o.addProperty("open_issue_count", openIssueCount);
        o.addProperty("unreviewed_crashes", unreviewedCrashes);
        o.addProperty("needs_you_count", needsYouCount);
        o.addProperty("issues_badge_count", issuesBadgeCount);
        if (unreviewedCrashGroups != null) {
            o.addProperty("unreviewed_crash_groups", unreviewedCrashGroups);
        }
        if (worstOpenSeverity != null) {
            o.addProperty("worst_open_severity", worstOpenSeverity);
        }
        if (computedAt != null) {
            o.addProperty("computed_at", computedAt.toString());
        }
        return o;
    }
}
