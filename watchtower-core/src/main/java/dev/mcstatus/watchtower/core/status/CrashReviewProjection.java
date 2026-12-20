package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;

public final class CrashReviewProjection {

    private CrashReviewProjection() {
    }

    public static boolean reviewed(JsonObject acks, String file) {
        if (file == null || file.isBlank()) {
            return false;
        }
        if (acks == null) {
            return false;
        }
        return StateManager.isCrashAcked(acks, file);
    }

    public static int unreviewedFiles(Iterable<String> files, JsonObject acks) {
        int n = 0;
        if (files == null) {
            return 0;
        }
        for (String file : files) {
            if (!reviewed(acks, file)) {
                n++;
            }
        }
        return n;
    }

    public static int unreviewedGroups(Iterable<? extends Iterable<String>> groups, JsonObject acks) {
        int n = 0;
        if (groups == null) {
            return 0;
        }
        for (Iterable<String> group : groups) {
            if (unreviewedFiles(group, acks) > 0) {
                n++;
            }
        }
        return n;
    }
}
