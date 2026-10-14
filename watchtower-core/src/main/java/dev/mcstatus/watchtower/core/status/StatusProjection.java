package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public final class StatusProjection {

    private StatusProjection() {
    }

    public record Result(String status, String grade, String gradeWord) {
    }

    public static Result project(JsonArray issues, int unreviewedCrashes, boolean rollupEmpty) {
        boolean critical = unreviewedCrashes > 0;
        boolean warning = false;
        if (issues != null) {
            for (JsonElement el : issues) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject issue = el.getAsJsonObject();
                if (!issue.has("severity") || issue.get("severity").isJsonNull()) {
                    continue;
                }
                String severity = issue.get("severity").getAsString();
                if ("critical".equals(severity)) {
                    critical = true;
                } else if ("warning".equals(severity)) {
                    warning = true;
                }
            }
        }
        if (critical) {
            return new Result("critical", "critical", "Critical");
        }
        if (warning || rollupEmpty) {
            return new Result("warning", "degraded", "Degraded");
        }
        return new Result("ok", "healthy", "Healthy");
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
